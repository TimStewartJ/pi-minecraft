package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * retreat: sprint away from a point, with Baritone's run-away goal when installed (it finds a walkable way out),
 * otherwise straight away from it. Ends well once far enough, or when its time is up (both count as success: the
 * watchdog asks for a few seconds of distance, not a destination).
 */
final class RetreatTask implements Task {
	private final ActionRunner runner;
	private final AgentAction.Retreat action;
	private final Vec3 from;
	/** Ends (successfully) a little before the action's timeout, in real time. */
	private final long endNanos;
	private Vec3 start;
	private boolean useNav;
	private int ticks;

	RetreatTask(ActionRunner runner, AgentAction.Retreat action) {
		this.runner = runner;
		this.action = action;
		this.from = new Vec3(action.from().x(), action.from().y(), action.from().z());
		this.endNanos = System.nanoTime() + Math.max(50, action.timeoutMs() - 100) * 1_000_000L;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (ticks++ == 0) {
			start = player.position();
			Navigator nav = runner.navigator();
			if (nav != null) {
				nav.runAway(BlockPos.containing(from), action.distance());
				useNav = true;
			}
		}
		mc.options.keySprint.setDown(true);
		double distance = horizontal(player.position(), from);
		if (distance >= action.distance() || System.nanoTime() - endNanos > 0) {
			return done(player, distance);
		}
		if (useNav) {
			Navigator.State state = runner.navigator().poll();
			if (state.phase() == Navigator.Phase.DONE) {
				return done(player, distance);
			}
			if (state.phase() == Navigator.Phase.FAILED) {
				useNav = false;
			}
			return null;
		}
		Vec3 away = player.position().subtract(from).multiply(1, 0, 1);
		if (away.lengthSqr() < 1.0e-4) {
			away = new Vec3(1, 0, 0);
		}
		ActionRunner.walkToward(mc, player, player.position().add(away.normalize().scale(8)), 0.1);
		return null;
	}

	private ActionResult done(LocalPlayer player, double distance) {
		JsonObject data = new JsonObject();
		data.addProperty("distanceFromThreat", distance);
		data.addProperty("moved", player.position().distanceTo(start));
		data.add("position", ActionRunner.vec(player.position()));
		return ActionResult.ok(action.type(), String.format("retreated to %.1f blocks away", distance), data);
	}

	private static double horizontal(Vec3 a, Vec3 b) {
		double dx = a.x - b.x;
		double dz = a.z - b.z;
		return Math.sqrt(dx * dx + dz * dz);
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keySprint.setDown(false);
		if (useNav && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		ActionRunner.releaseMovement(mc);
	}
}
