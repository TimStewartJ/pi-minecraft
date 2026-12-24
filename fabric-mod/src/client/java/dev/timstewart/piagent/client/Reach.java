package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Gets the player within reach of a block, one tick at a time: Baritone's "get to block" goal when it is installed,
 * then (or without Baritone) a short straight-line walk until the block's center is inside reach.
 */
final class Reach {
	enum Status { RUNNING, IN_REACH, FAILED }

	private final ActionRunner runner;
	private final BlockPos target;
	/** Feet within this many blocks of the block, level with it, as well as within reach (a bed needs that); 0 for reach only. */
	private final double feetRange;
	private boolean navStarted;
	private boolean navDone;
	private boolean triedNear;
	/** It was within reach in an open door or gate, and walks on to right beside the block instead. */
	private boolean leavingDoorway;
	/** How long to wait for the doors it came through to be shut ({@link Doors}) before what keeps it from shutting them. */
	private static final int DOORS_TICKS = 30;
	private boolean shutDoors;
	private int doorsTicks;
	private String failure;

	Reach(ActionRunner runner, BlockPos target) {
		this(runner, target, 0);
	}

	Reach(ActionRunner runner, BlockPos target, double feetRange) {
		this.runner = runner;
		this.target = target;
		this.feetRange = feetRange;
	}

	/**
	 * For a bed or a screen (a chest, a furnace, a crafting table), which it may lie in or keep open for minutes: in reach
	 * only once the doors and gates it came through are shut behind it, or it waited {@link #DOORS_TICKS} for that.
	 */
	Reach shuttingDoors() {
		shutDoors = true;
		return this;
	}

	boolean closeEnough(LocalPlayer player) {
		if (feetRange <= 0) {
			return true;
		}
		double dx = player.getX() - (target.getX() + 0.5);
		double dz = player.getZ() - (target.getZ() + 0.5);
		return Math.sqrt(dx * dx + dz * dz) <= feetRange && Math.abs(player.getY() - target.getY()) <= 1.5;
	}

	/** Feet within this distance of a block: from there a player's eyes are within reach of it (standing under a ceiling block four up). */
	private static final double NEAR_RANGE = 4;

	/** Eye-to-center distance a player can safely interact at (vanilla reach minus a margin). */
	static double reach(LocalPlayer player) {
		return player.blockInteractionRange() - ActionRunner.REACH_MARGIN;
	}

	/**
	 * The block in the way of seeing {@code pos} from the eyes, or null when some part of it can be seen (its middle or
	 * a face). A player can only break, place on or use the block under the crosshair, so the body keeps to that too.
	 */
	static BlockPos blockingSight(net.minecraft.client.multiplayer.ClientLevel level, LocalPlayer player, BlockPos pos) {
		return blockingSight(level, player, player.getEyePosition(), pos);
	}

	/** As {@link #blockingSight(net.minecraft.client.multiplayer.ClientLevel, LocalPlayer, BlockPos)}, from eyes at {@code eye} (a spot it might stand on). */
	static BlockPos blockingSight(net.minecraft.client.multiplayer.ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos pos) {
		Vec3 center = Vec3.atCenterOf(pos);
		BlockPos first = null;
		java.util.List<Vec3> points = new java.util.ArrayList<>();
		points.add(center);
		for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
			points.add(center.add(direction.getStepX() * 0.45, direction.getStepY() * 0.45, direction.getStepZ() * 0.45));
		}
		for (Vec3 point : points) {
			net.minecraft.world.phys.BlockHitResult hit = level.clip(new net.minecraft.world.level.ClipContext(eye, point,
				net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player));
			if (hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS || hit.getBlockPos().equals(pos)) {
				return null;
			}
			if (first == null) {
				first = hit.getBlockPos().immutable();
			}
		}
		return first;
	}

	private static final double[] AIM = {0.5, 0.1, 0.9};

	/** From here the crosshair must actually hit the outline, even on a thin or partly screened block. */
	static BlockHitResult directHit(ClientLevel level, LocalPlayer player, BlockPos target, Direction face) {
		Vec3 eye = player.getEyePosition();
		double range = player.blockInteractionRange();
		if (eye.distanceTo(Vec3.atCenterOf(target)) > range + 1) return null;
		var shape = level.getBlockState(target).getShape(level, target);
		for (var box : shape.toAabbs()) {
			for (double x : AIM) for (double y : AIM) for (double z : AIM) {
				Vec3 point = new Vec3(target.getX() + box.minX + x * (box.maxX - box.minX),
					target.getY() + box.minY + y * (box.maxY - box.minY), target.getZ() + box.minZ + z * (box.maxZ - box.minZ));
				Vec3 end = eye.add(point.subtract(eye).normalize().scale(range));
				BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
				if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target) && (face == null || hit.getDirection() == face)) {
					return hit;
				}
			}
		}
		return null;
	}

	static String directMiss(ClientLevel level, LocalPlayer player, BlockPos pos, Direction face) {
		BlockPos blocker = player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) > player.blockInteractionRange() + 1 ? null : blockingSight(level, player, pos);
		return String.format(java.util.Locale.ROOT, "direct: no visible hit on %s%s from %s (center %.2f from eyes, reach to surface %.1f)%s",
			pos.toShortString(), face == null ? "" : " face " + face.getName(), player.blockPosition().toShortString(),
			player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)), player.blockInteractionRange(), blocker == null ? "" : "; blocked at " + blocker.toShortString());
	}

	static boolean inReach(LocalPlayer player, BlockPos pos) {
		return player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= reach(player);
	}

	/**
	 * Where a walk to within reach of {@code pos} left the body, for a failure: "from 12 64 -3, the block 6 above the feet
	 * and 6.2 from the eyes (reach 4.3)".
	 */
	static String shortBy(LocalPlayer player, BlockPos pos) {
		BlockPos feet = player.blockPosition();
		int dy = pos.getY() - feet.getY();
		String level = dy == 0 ? "level with the feet" : Math.abs(dy) + (dy > 0 ? " above" : " below") + " the feet";
		return String.format(java.util.Locale.ROOT, "from %d %d %d, the block %s and %.1f from the eyes (reach %.1f)", feet.getX(), feet.getY(), feet.getZ(), level,
			player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)), reach(player));
	}

	/** Within the game's own interaction range (no margin): a break already going on can go on from here. */
	static boolean withinRange(LocalPlayer player, BlockPos pos) {
		return player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= player.blockInteractionRange();
	}

	Status tick(Minecraft mc, LocalPlayer player) {
		if (inReach(player, target) && closeEnough(player)) {
			// not from in a doorway while there is a spot further on: the door stays open for as long as it stands there
			if (runner.navigator() == null || navDone || !Doors.inDoorway(mc.level, player)) {
				stop(mc);
				if (shutDoors && !Doors.openBehind(mc.level, player).isEmpty() && doorsTicks++ < DOORS_TICKS) {
					Inventories.closeContainer(player);
					return Status.RUNNING;
				}
				return Status.IN_REACH;
			}
			if (!leavingDoorway) {
				leavingDoorway = true;
				navStarted = true;
				runner.navigator().goToReach(target);
				return Status.RUNNING;
			}
			if (runner.navigator().poll().phase() != Navigator.Phase.RUNNING) {
				navDone = true;
			}
			return Status.RUNNING;
		}
		Vec3 center = Vec3.atCenterOf(target);
		Vec3 eye = player.getEyePosition();
		double reach = reach(player);
		Navigator nav = runner.navigator();
		if (nav != null && !navDone) {
			if (!navStarted) {
				navStarted = true;
				if (feetRange > 0) {
					nav.goTo(target, feetRange);
				} else {
					nav.goToReach(target);
				}
				return Status.RUNNING;
			}
			Navigator.State state = nav.poll();
			if (state.phase() == Navigator.Phase.FAILED) {
				if (!triedNear) {
					// nowhere to stand right next to it (a block in a ceiling, up a wall): somewhere within arm's length
					// will do, as a player stands under a roof and reaches up
					triedNear = true;
					nav.goTo(target, NEAR_RANGE);
					return Status.RUNNING;
				}
				failure = "could not reach " + target.toShortString() + " " + shortBy(player, target) + ": " + state.message();
				navStarted = false;
				return Status.FAILED;
			}
			if (state.phase() == Navigator.Phase.DONE) {
				navStarted = false;
				navDone = true;
			}
			return Status.RUNNING;
		}
		double dy = center.y - eye.y;
		if (Math.abs(dy) > reach) {
			failure = target.toShortString() + " is out of vertical reach" + (nav == null ? " and pathfinding is not installed" : "");
			return Status.FAILED;
		}
		double range = feetRange > 0 ? feetRange : Math.sqrt(reach * reach - dy * dy);
		int drop = Math.hypot(center.x - player.getX(), center.z - player.getZ()) > range ? Footing.dropAhead(mc.level, player, center) : 0;
		if (drop > Footing.SAFE_DROP) {
			failure = "cannot get within reach of " + target.toShortString() + " without stepping off a drop of " + drop + " blocks";
			return Status.FAILED;
		}
		ActionRunner.walkToward(mc, player, center, range);
		return Status.RUNNING;
	}

	String failure() {
		return failure;
	}

	void stop(Minecraft mc) {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
			navStarted = false;
		}
		ActionRunner.releaseMovement(mc);
	}
}
