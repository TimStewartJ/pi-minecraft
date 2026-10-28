package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * place_block: hold the block, walk into reach, then sneak and right-click a solid neighbor's face so the block appears
 * at the target (sneaking means a chest or crafting table next to the target is not opened instead). Done once the
 * block has stayed for {@link ActionRunner#CONFIRM_TICKS} ticks, so a placement the server undid is not reported as done.
 */
final class PlaceTask implements Task {
	private static final Direction[] REFERENCE_ORDER = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
	private static final int SNEAK_TICKS = 2;
	private static final int CONFIRM_LIMIT_TICKS = 30;

	private enum Phase { PREPARE, APPROACH, SNEAK, CONFIRM }

	private final AgentAction.PlaceBlock action;
	private final BlockPos target;
	private final Reach reach;
	private Phase phase = Phase.PREPARE;
	private Item item;
	private BlockPos reference;
	private Direction face;
	/** The state wanted (for build: stairs facing, log axis, slab half...), or null for whatever placing gives. */
	private final Placement.Wanted wanted;
	private Placement placement;
	private int phaseTicks;
	private int stayedTicks;

	PlaceTask(ActionRunner runner, AgentAction.PlaceBlock action) {
		this(runner, action, null);
	}

	PlaceTask(ActionRunner runner, AgentAction.PlaceBlock action, Placement.Wanted wanted) {
		this.action = action;
		this.wanted = wanted;
		this.target = new BlockPos(action.position().x(), action.position().y(), action.position().z());
		this.reach = new Reach(runner, target);
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		return switch (phase) {
			case PREPARE -> prepare(mc, player);
			case APPROACH -> approach(mc, player);
			case SNEAK -> sneakAndPlace(mc, player);
			case CONFIRM -> confirm(mc, player);
		};
	}

	private ActionResult prepare(Minecraft mc, LocalPlayer player) {
		BlockState existing = mc.level.getBlockState(target);
		if (!existing.canBeReplaced()) {
			return ActionResult.fail(action.type(), "the target " + target.toShortString() + " is occupied by " + name(existing));
		}
		if (action.item() != null) {
			Optional<Item> resolved = Inventories.resolveItem(action.item());
			if (resolved.isEmpty()) {
				return ActionResult.fail(action.type(), "unknown item " + action.item());
			}
			item = resolved.get();
			if (!Inventories.holdInMainHand(mc, player, item)) {
				return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " in the inventory");
			}
		} else {
			item = player.getMainHandItem().getItem();
		}
		if (!(item instanceof BlockItem)) {
			return ActionResult.fail(action.type(), player.getMainHandItem().isEmpty()
				? "nothing in hand to place; name the block item to place"
				: Inventories.id(item) + " is not a block that can be placed");
		}
		for (Direction direction : REFERENCE_ORDER) {
			BlockPos neighbor = target.relative(direction);
			if (!mc.level.getBlockState(neighbor).canBeReplaced()) {
				reference = neighbor;
				face = direction.getOpposite();
				break;
			}
		}
		if (reference == null) {
			return ActionResult.fail(action.type(), "nothing solid next to " + target.toShortString() + " to place against");
		}
		if (wanted != null && Placement.plan(mc.level, player, target, (BlockItem)item, wanted) == null) {
			return ActionResult.fail(action.type(), Inventories.id(item) + " cannot be placed at " + target.toShortString() + " (no room for it, or nothing it can stand on)");
		}
		next(Phase.APPROACH);
		return null;
	}

	private ActionResult approach(Minecraft mc, LocalPlayer player) {
		return switch (reach.tick(mc, player)) {
			case RUNNING -> null;
			case FAILED -> ActionResult.fail(action.type(), reach.failure());
			case IN_REACH -> {
				if (player.getBoundingBox().intersects(new AABB(target))) {
					yield ActionResult.fail(action.type(), "the NPC is standing where the block would go (" + target.toShortString() + "); move first");
				}
				mc.options.keyShift.setDown(true);
				next(Phase.SNEAK);
				yield null;
			}
		};
	}

	private ActionResult sneakAndPlace(Minecraft mc, LocalPlayer player) {
		if (phaseTicks < SNEAK_TICKS) {
			return null;
		}
		if (!player.getMainHandItem().is(item) && !Inventories.holdInMainHand(mc, player, item)) {
			return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " left to place");
		}
		InteractionResult result;
		if (wanted != null) {
			// planned from where the player stands now: some blocks (doors, beds) look at their surroundings
			placement = Placement.plan(mc.level, player, target, (BlockItem)item, wanted);
			if (placement == null) {
				return ActionResult.fail(action.type(), Inventories.id(item) + " cannot be placed at " + target.toShortString());
			}
			result = BlockUse.use(mc, player, placement);
		} else {
			result = BlockUse.use(mc, player, reference, face);
		}
		if (result instanceof InteractionResult.Fail) {
			return ActionResult.fail(action.type(), "placing was refused" + refusedBecause(mc, target));
		}
		next(Phase.CONFIRM);
		return null;
	}

	private ActionResult confirm(Minecraft mc, LocalPlayer player) {
		BlockState state = mc.level.getBlockState(target);
		if (state.canBeReplaced()) {
			stayedTicks = 0;
			if (phaseTicks > CONFIRM_LIMIT_TICKS) {
				return ActionResult.fail(action.type(), "the server did not place the block at " + target.toShortString());
			}
			return null;
		}
		if (++stayedTicks < ActionRunner.CONFIRM_TICKS) {
			return null;
		}
		JsonObject data = new JsonObject();
		data.add("placed", Observer.block(mc.level, target));
		data.addProperty("item", Inventories.id(item));
		data.addProperty("remaining", Inventories.count(player, item));
		if (wanted != null && wanted.oriented()) {
			data.addProperty("asWanted", wanted.matches(state));
		}
		return ActionResult.ok(action.type(), "placed " + name(state) + " at " + target.toShortString(), data);
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	private static String name(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
	}

	/** What a refused placement at {@code target} most likely ran into, as a player would see it. */
	private static String refusedBecause(Minecraft mc, BlockPos target) {
		java.util.List<String> in = mc.level.getEntities((net.minecraft.world.entity.Entity)null, new net.minecraft.world.phys.AABB(target),
				entity -> entity.isAlive() && entity.blocksBuilding).stream()
			.map(entity -> entity instanceof net.minecraft.world.entity.player.Player player ? player.getGameProfile().name()
				: net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath())
			.distinct().toList();
		if (!in.isEmpty()) {
			return ": " + String.join(", ", in) + " " + (in.size() == 1 ? "is" : "are") + " in the way at " + target.toShortString();
		}
		if (Areas.protecting(target) != null) {
			return ": " + target.toShortString() + " is in a protected area";
		}
		net.minecraft.world.level.block.state.BlockState there = mc.level.getBlockState(target);
		if (!there.canBeReplaced()) {
			return ": " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(there.getBlock()).getPath() + " is already at " + target.toShortString();
		}
		return " (the server would not have it there; the block may need something to stand on, or room around it)";
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keyShift.setDown(false);
		reach.stop(mc);
	}
}
