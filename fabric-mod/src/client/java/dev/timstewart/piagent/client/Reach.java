package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Gets the player within reach of a block, one tick at a time: Baritone's "get to block" goal when it is installed,
 * then (or without Baritone) a short straight-line walk until the block's center is inside reach.
 */
final class Reach {
	enum Status { RUNNING, IN_REACH, FAILED }

	private final ActionRunner runner;
	private final BlockPos target;
	private boolean navStarted;
	private boolean navDone;
	private String failure;

	Reach(ActionRunner runner, BlockPos target) {
		this.runner = runner;
		this.target = target;
	}

	/** Eye-to-center distance a player can safely interact at (vanilla reach minus a margin). */
	static double reach(LocalPlayer player) {
		return player.blockInteractionRange() - ActionRunner.REACH_MARGIN;
	}

	static boolean inReach(LocalPlayer player, BlockPos pos) {
		return player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= reach(player);
	}

	Status tick(Minecraft mc, LocalPlayer player) {
		if (inReach(player, target)) {
			stop(mc);
			return Status.IN_REACH;
		}
		Vec3 center = Vec3.atCenterOf(target);
		Vec3 eye = player.getEyePosition();
		double reach = reach(player);
		Navigator nav = runner.navigator();
		if (nav != null && !navDone) {
			if (!navStarted) {
				navStarted = true;
				nav.goToReach(target);
				return Status.RUNNING;
			}
			Navigator.State state = nav.poll();
			if (state.phase() == Navigator.Phase.FAILED) {
				failure = "could not reach " + target.toShortString() + ": " + state.message();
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
		ActionRunner.walkToward(mc, player, center, Math.sqrt(reach * reach - dy * dy));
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
