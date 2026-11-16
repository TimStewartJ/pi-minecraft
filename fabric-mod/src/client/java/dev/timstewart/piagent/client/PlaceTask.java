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
import net.minecraft.world.phys.Vec3;

/**
 * place_block: hold the block, walk into reach, then sneak and right-click a solid neighbor's face so the block appears
 * at the target (sneaking means a chest or crafting table next to the target is not opened instead). Standing where the
 * block would go, it first steps to a safe spot beside it ({@link Footing#stepAside}), as a player does. Done once the
 * block has stayed for {@link ActionRunner#CONFIRM_TICKS} ticks, so a placement the server undid is not reported as done.
 */
final class PlaceTask implements Task {
	private static final Direction[] REFERENCE_ORDER = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
	private static final int SNEAK_TICKS = 2;
	private static final int CONFIRM_LIMIT_TICKS = 30;
	private static final int STEP_LIMIT_TICKS = 40;

	private enum Phase { PREPARE, APPROACH, STEP_ASIDE, SNEAK, CONFIRM }

	private final AgentAction.PlaceBlock action;
	private final BlockPos target;
	private final Reach reach;
	/** Whether standing in the way is solved by stepping aside here; a build steps aside itself, off the spots it still fills. */
	private final boolean stepAside;
	private BlockPos stepTo;
	private Phase phase = Phase.PREPARE;
	private Item item;
	private BlockPos reference;
	private Direction face;
	/** The state wanted (for build: stairs facing, log axis, slab half...), or null for whatever placing gives. */
	private final Placement.Wanted wanted;
	private Placement placement;
	private int phaseTicks;
	private int stayedTicks;
	/** Ticks in a row the target has been empty since the click. */
	private int emptyTicks;
	/** Before the click: how many of the item were carried, the entities near the target and the blocks of its kind there. */
	private int countBefore = -1;
	private final java.util.Set<Integer> entitiesBefore = new java.util.HashSet<>();
	private final java.util.Set<BlockPos> sameBefore = new java.util.HashSet<>();
	/** The item was used up but nothing stayed at the target this many ticks after: the block went somewhere, or became something. */
	private static final int GONE_TICKS = 10;

	PlaceTask(ActionRunner runner, AgentAction.PlaceBlock action) {
		this(runner, action, null, true);
	}

	PlaceTask(ActionRunner runner, AgentAction.PlaceBlock action, Placement.Wanted wanted, boolean stepAside) {
		this.action = action;
		this.wanted = wanted;
		this.stepAside = stepAside;
		this.target = new BlockPos(action.position().x(), action.position().y(), action.position().z());
		this.reach = new Reach(runner, target);
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		return switch (phase) {
			case PREPARE -> prepare(mc, player);
			case APPROACH -> approach(mc, player);
			case STEP_ASIDE -> stepAside(mc, player);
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
					if (!stepAside) {
						yield ActionResult.fail(action.type(), "the NPC is standing where the block would go (" + target.toShortString() + "); move first");
					}
					stepTo = Footing.stepAside(mc.level, player, target, Reach.reach(player));
					if (stepTo == null) {
						yield ActionResult.fail(action.type(), "the NPC is standing where the block would go (" + target.toShortString()
							+ ") and there is no safe spot next to it to step to (no room, a drop of more than " + Footing.SAFE_DROP + " blocks, or fluid); move first");
					}
					next(Phase.STEP_ASIDE);
					yield null;
				}
				mc.options.keyShift.setDown(true);
				next(Phase.SNEAK);
				yield null;
			}
		};
	}

	/** Out of the target's way: walk to the spot beside it, then place from there. */
	private ActionResult stepAside(Minecraft mc, LocalPlayer player) {
		Vec3 to = Vec3.atBottomCenterOf(stepTo);
		boolean there = ActionRunner.walkToward(mc, player, to, 0.2) && player.onGround();
		if (!there) {
			int drop = Footing.dropAhead(mc.level, player, to);
			if (drop > Footing.SAFE_DROP || phaseTicks > STEP_LIMIT_TICKS) {
				ActionRunner.releaseMovement(mc);
				return ActionResult.fail(action.type(), "the NPC is standing where the block would go (" + target.toShortString() + ") and could not step aside to "
					+ stepTo.toShortString() + (drop > Footing.SAFE_DROP ? " without a drop of " + drop + " blocks" : ""));
			}
			return null;
		}
		ActionRunner.releaseMovement(mc);
		if (player.getBoundingBox().intersects(new AABB(target)) || !Reach.inReach(player, target)) {
			return ActionResult.fail(action.type(), "the NPC is standing where the block would go (" + target.toShortString() + ") and stepping aside to "
				+ stepTo.toShortString() + " did not clear it");
		}
		mc.options.keyShift.setDown(true);
		next(Phase.SNEAK);
		return null;
	}

	private ActionResult sneakAndPlace(Minecraft mc, LocalPlayer player) {
		if (phaseTicks < SNEAK_TICKS) {
			return null;
		}
		if (!player.getMainHandItem().is(item) && !Inventories.holdInMainHand(mc, player, item)) {
			return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " left to place");
		}
		InteractionResult result;
		remember(mc, player);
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
			if (++emptyTicks >= GONE_TICKS && countBefore >= 0 && Inventories.count(player, item) < countBefore) {
				return didNotStay(mc, state);
			}
			if (phaseTicks > CONFIRM_LIMIT_TICKS) {
				return ActionResult.fail(action.type(), "the server did not place the block at " + target.toShortString());
			}
			return null;
		}
		emptyTicks = 0;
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

	/** What is around the target just before the click, to tell afterwards where a block that did not stay went. */
	private void remember(Minecraft mc, LocalPlayer player) {
		countBefore = Inventories.count(player, item);
		entitiesBefore.clear();
		for (net.minecraft.world.entity.Entity entity : mc.level.getEntities((net.minecraft.world.entity.Entity)null, around(), entity -> true)) {
			entitiesBefore.add(entity.getId());
		}
		sameBefore.clear();
		if (item instanceof BlockItem blockItem) {
			for (BlockPos pos : BlockPos.betweenClosed(target.offset(-2, -8, -2), target.offset(2, 2, 2))) {
				if (mc.level.getBlockState(pos).is(blockItem.getBlock())) {
					sameBefore.add(pos.immutable());
				}
			}
		}
	}

	private AABB around() {
		return new AABB(target).inflate(2, 3, 2);
	}

	/**
	 * The item was used up and the target stayed empty (snow-golem 2026-11-16: the pumpkin that completed a snow golem
	 * was reported as "the server did not place the block", 2 runs of 2): what became of it, as a player would see.
	 */
	private ActionResult didNotStay(Minecraft mc, BlockState now) {
		String id = Inventories.id(item);
		String at = target.toShortString();
		JsonObject data = new JsonObject();
		data.addProperty("item", id);
		for (net.minecraft.world.entity.Entity entity : mc.level.getEntities((net.minecraft.world.entity.Entity)null, around(),
			entity -> !entitiesBefore.contains(entity.getId()) && entity instanceof net.minecraft.world.entity.LivingEntity && !(entity instanceof net.minecraft.world.entity.player.Player))) {
			String kind = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
			data.addProperty("became", kind);
			data.addProperty("entityId", entity.getId());
			return ActionResult.ok(action.type(), "placed " + id + " at " + at + "; it did not stay a block: together with the blocks it completed, it became a " + kind
				+ " (entity " + entity.getId() + ", at " + entity.blockPosition().toShortString() + ")", data);
		}
		boolean falling = !mc.level.getEntitiesOfClass(net.minecraft.world.entity.item.FallingBlockEntity.class, around().expandTowards(0, -8, 0),
			entity -> !entitiesBefore.contains(entity.getId())).isEmpty();
		if (item instanceof BlockItem blockItem) {
			for (BlockPos pos : BlockPos.betweenClosed(target.offset(-2, -8, -2), target.offset(2, 2, 2))) {
				if (mc.level.getBlockState(pos).is(blockItem.getBlock()) && !sameBefore.contains(pos)) {
					BlockPos went = pos.immutable();
					data.add("placed", Observer.block(mc.level, went));
					boolean fell = blockItem.getBlock() instanceof net.minecraft.world.level.block.FallingBlock && went.getX() == target.getX() && went.getZ() == target.getZ() && went.getY() < target.getY();
					return ActionResult.fail(action.type(), fell ? "placed " + id + " at " + at + ", but nothing held it up: it fell to " + went.toShortString()
						: "the " + id + " went to " + went.toShortString() + ", not " + at, data);
				}
			}
		}
		if (falling) {
			return ActionResult.fail(action.type(), "placed " + id + " at " + at + ", but nothing held it up: it is falling", data);
		}
		return ActionResult.fail(action.type(), "one " + id + " was used, but " + at + " holds " + name(now) + " now", data);
	}

	/**
	 * A free spot next to the player (not where it stands), to put a block down for a while; null if none. A spot with
	 * solid ground first; else, as a player at the bottom of a shaft or on a pillar does, any free spot in reach with
	 * something solid beside it to place against (beside the head, over it, beside the block it stands on).
	 */
	static BlockPos spotBeside(Minecraft mc, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		for (int radius = 1; radius <= 2; radius++) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					for (int dy = 0; dy >= -1; dy--) {
						BlockPos pos = feet.offset(dx, dy, dz);
						if ((dx == 0 && dz == 0) || player.getBoundingBox().intersects(new AABB(pos)) || !inSight(mc, player, pos)) {
							continue;
						}
						if (mc.level.getBlockState(pos).canBeReplaced() && mc.level.getBlockState(pos).getFluidState().isEmpty()
							&& !mc.level.getBlockState(pos.below()).canBeReplaced()) {
							return pos;
						}
					}
				}
			}
		}
		double reach = player.blockInteractionRange() - ActionRunner.REACH_MARGIN;
		for (int radius = 0; radius <= 2; radius++) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
						continue;
					}
					for (int dy : new int[] {1, 2, 0, -1}) {
						BlockPos pos = feet.offset(dx, dy, dz);
						BlockState state = mc.level.getBlockState(pos);
						if (player.getBoundingBox().intersects(new AABB(pos)) || !state.canBeReplaced() || !state.getFluidState().isEmpty()
							|| player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) > reach || !inSight(mc, player, pos)) {
							continue;
						}
						for (Direction direction : Direction.values()) {
							BlockState beside = mc.level.getBlockState(pos.relative(direction));
							if (!beside.canBeReplaced() && beside.getFluidState().isEmpty()) {
								return pos;
							}
						}
					}
				}
			}
		}
		return null;
	}

	/** Ticks a caller of {@link #spotBeside} waits for the body to land before looking for the spot anyway. */
	static final int LAND_LIMIT_TICKS = 40;

	/**
	 * Whether the body is in the air (mid-jump or falling): {@link #spotBeside} judges from where it stands, and mid-jump its
	 * head is in the spot over it, so a player lands before putting a block down beside itself.
	 */
	static boolean airborne(LocalPlayer player) {
		return !player.onGround() && !player.isInWater() && !player.isInLava() && !player.onClimbable() && !player.getAbilities().flying
			&& !player.isPassenger() && !player.isFallFlying();
	}

	/** Whether nothing stands between the eyes and the middle of {@code pos} (a player puts a block only where it can see). */
	private static boolean inSight(Minecraft mc, LocalPlayer player, BlockPos pos) {
		return mc.level.clip(new net.minecraft.world.level.ClipContext(player.getEyePosition(), Vec3.atCenterOf(pos), net.minecraft.world.level.ClipContext.Block.COLLIDER,
			net.minecraft.world.level.ClipContext.Fluid.NONE, player)).getType() == net.minecraft.world.phys.HitResult.Type.MISS;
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
