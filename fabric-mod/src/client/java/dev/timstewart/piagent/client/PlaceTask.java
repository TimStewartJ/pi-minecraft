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
	private int phaseTicks;
	private int stayedTicks;

	PlaceTask(ActionRunner runner, AgentAction.PlaceBlock action) {
		this.action = action;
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
		InteractionResult result = BlockUse.use(mc, player, reference, face);
		if (result instanceof InteractionResult.Fail) {
			return ActionResult.fail(action.type(), "placing was refused (the spot may be obstructed or protected)");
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
		return ActionResult.ok(action.type(), "placed " + name(state) + " at " + target.toShortString(), data);
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	private static String name(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keyShift.setDown(false);
		reach.stop(mc);
	}
}
