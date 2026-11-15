package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Filling an empty bucket (or a bottle) from a source the way a player does: the item's own ray from the eyes goes as
 * far as the player reaches and takes the first source it meets, so the player stands wherever a point of the source's
 * surface is in that reach and sight (on the shore of a pool, across a gap, below a ledge looking up at its side), not
 * necessarily beside its block, which may be in the middle of the pool or up on a wall. With no such spot to stand on
 * it says why for the nearest spot there is. Client thread.
 */
final class Fill {
	/** Blocks around the source looked through for spots to stand on. */
	private static final int ACROSS = 6;
	private static final int BELOW = 6;
	private static final int ABOVE = 5;
	/** Reach kept back when choosing a spot: the body may stand a little off its middle. */
	private static final double MARGIN = 0.2;
	private static final int MAX_SPOTS = 64;
	private static final int CENTER_TICKS = 20;

	private enum Stage { PLAN, WALK, CENTER, READY, FAILED }

	private final BlockPos target;
	private final String name;
	private Stage stage = Stage.PLAN;
	private BlockPos spot;
	private int spots;
	private boolean navStarted;
	private int centerTicks;
	private boolean replanned;
	private String failure;

	private Fill(BlockPos target, String name) {
		this.target = target.immutable();
		this.name = name;
	}

	/** The fill the held item makes on {@code target}, or null when it is not an empty bucket or bottle on a source. */
	static Fill of(ClientLevel level, BlockPos target, Item held) {
		FluidState fluid = level.getFluidState(target);
		if ((held != Items.BUCKET && held != Items.GLASS_BOTTLE) || fluid.isEmpty() || !fluid.isSource()) {
			return null;
		}
		return new Fill(target, BuiltInRegistries.FLUID.getKey(fluid.getType()).getPath());
	}

	private static Vec3 eyeAt(LocalPlayer player, BlockPos feet) {
		return Vec3.atBottomCenterOf(feet).add(0, player.getEyeHeight(Pose.STANDING), 0);
	}

	private static boolean dryStand(ClientLevel level, BlockPos pos) {
		return Pocket.canStand(level, pos) && level.getFluidState(pos).isEmpty() && level.getFluidState(pos.above()).isEmpty();
	}

	/** Spots to stand on from which a point of the surface is in reach and sight, nearest the feet first. */
	private List<BlockPos> spots(ClientLevel level, LocalPlayer player) {
		double range = player.blockInteractionRange() - MARGIN;
		List<BlockPos> found = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(target.offset(-ACROSS, -BELOW, -ACROSS), target.offset(ACROSS, ABOVE, ACROSS))) {
			if (dryStand(level, pos) && BlockUse.sourceAim(level, player, eyeAt(player, pos), target, range) != null) {
				found.add(pos.immutable());
			}
		}
		BlockPos feet = player.blockPosition();
		found.sort(Comparator.comparingDouble(pos -> pos.distSqr(feet)));
		return found.size() > MAX_SPOTS ? found.subList(0, MAX_SPOTS) : found;
	}

	/** True once the body stands where the surface is in reach and sight, or once there is no such spot ({@link #failure()}). */
	boolean placeBody(Minecraft mc, LocalPlayer player, ActionRunner runner) {
		ClientLevel level = mc.level;
		switch (stage) {
			case PLAN -> {
				if (BlockUse.sourceAim(level, player, target) != null) {
					stage = Stage.READY;
					return true;
				}
				List<BlockPos> found = spots(level, player);
				if (found.isEmpty()) {
					refuse(level, player, null);
					return true;
				}
				spots = found.size();
				spot = found.get(0);
				Navigator nav = runner.navigator();
				if (nav != null) {
					nav.goToAny(found);
					navStarted = true;
				}
				stage = Stage.WALK;
				return false;
			}
			case WALK -> {
				if (navStarted) {
					Navigator.State state = runner.navigator().poll();
					if (state.phase() == Navigator.Phase.RUNNING) {
						return false;
					}
					navStarted = false;
					if (state.phase() == Navigator.Phase.FAILED) {
						refuse(level, player, "could not get to any of the " + spots + " spots from which it is (the nearest " + at(spot) + "): " + state.message());
						return true;
					}
					spot = player.blockPosition();
				}
				stage = Stage.CENTER;
				centerTicks = 0;
				return false;
			}
			case CENTER -> {
				// the middle of the spot: an arrival at its edge can leave the eyes further off
				if (ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(spot), 0.15) || ++centerTicks >= CENTER_TICKS * (runner.navigator() == null ? 10 : 1)) {
					ActionRunner.releaseMovement(mc);
					if (BlockUse.sourceAim(level, player, target) != null) {
						stage = Stage.READY;
						return true;
					}
					if (!replanned) {
						replanned = true;
						stage = Stage.PLAN;
						return false;
					}
					refuse(level, player, null);
					return true;
				}
				return false;
			}
			default -> {
				return true;
			}
		}
	}

	/**
	 * Fails, saying why: from where the body stands, and from the spot to stand on nearest the surface, how far the
	 * surface is from the eyes and what the line to it meets first.
	 */
	private void refuse(ClientLevel level, LocalPlayer player, String why) {
		stage = Stage.FAILED;
		double reach = player.blockInteractionRange();
		List<String> words = new ArrayList<>();
		words.add("from " + at(player.blockPosition()) + " " + sight(level, player, player.getEyePosition(), reach));
		if (why != null) {
			words.add(why);
		} else {
			BlockPos nearest = null;
			double best = Double.MAX_VALUE;
			for (BlockPos pos : BlockPos.betweenClosed(target.offset(-ACROSS, -BELOW, -ACROSS), target.offset(ACROSS, ABOVE, ACROSS))) {
				if (!pos.equals(player.blockPosition()) && dryStand(level, pos)) {
					double distance = nearestSurface(level, eyeAt(player, pos)).distanceTo(eyeAt(player, pos));
					if (distance < best) {
						best = distance;
						nearest = pos.immutable();
					}
				}
			}
			words.add(nearest == null ? "there is no other spot to stand on within " + ACROSS + " blocks of it"
				: "from no spot to stand on within " + ACROSS + " blocks of it is it in reach and sight; the nearest, " + at(nearest) + ": "
					+ sight(level, player, eyeAt(player, nearest), reach));
		}
		failure = "could not fill from the " + name + " source at " + at(target) + " (the item takes the first source its ray from the eyes meets within "
			+ String.format(java.util.Locale.ROOT, "%.1f", reach) + " blocks): " + String.join("; ", words);
	}

	/** How the surface lies from these eyes: how far its nearest point is, and what the line to it meets first. */
	private String sight(ClientLevel level, LocalPlayer player, Vec3 eye, double reach) {
		Vec3 point = nearestSurface(level, eye);
		double distance = eye.distanceTo(point);
		String far = String.format(java.util.Locale.ROOT, "the surface is %.1f blocks from the eyes", distance);
		if (distance > reach) {
			return far + ", out of reach";
		}
		BlockHitResult hit = BlockUse.sourceRay(level, player, eye, point.add(point.subtract(eye).normalize().scale(0.1)));
		if (hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(target)) {
			return far + ", in reach";
		}
		BlockPos in = hit.getBlockPos();
		String what = level.getFluidState(in).isSource() && level.getBlockState(in).getCollisionShape(level, in).isEmpty()
			? BuiltInRegistries.FLUID.getKey(level.getFluidState(in).getType()).getPath() + " source"
			: BuiltInRegistries.BLOCK.getKey(level.getBlockState(in).getBlock()).getPath();
		return far + ", but the line to it meets " + what + " at " + at(in) + " first";
	}

	private Vec3 nearestSurface(ClientLevel level, Vec3 eye) {
		return BlockUse.surfacePoints(level, target).stream().min(Comparator.comparingDouble(eye::distanceTo)).orElseThrow();
	}

	String failure() {
		return failure;
	}

	void stop(Minecraft mc, ActionRunner runner) {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
			navStarted = false;
		}
		ActionRunner.releaseMovement(mc);
	}

	private static String at(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}
}
