package dev.timstewart.piagent.clientgametest;

import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;

/**
 * The shots that reach the NPC, as the server sees them: whether the shield took each (raised long enough, and the
 * point the shot strikes within 90 degrees of the way the head faces, as the game counts it), and whether the NPC
 * stood up off the ground then (on a pillar). Each is logged with the shield's state.
 */
final class ShotsTaken {
	/** {@code mode}: what the guardian (the client's combat reflex) was doing as the shot struck ("pillar", "flee", ...). */
	record Shot(boolean blocked, boolean raised, double feetAboveGround, String mode) {
	}

	/** The guardian's mode now (client and server run in one process here), read through reflection: the test is in another package. */
	static String guardianMode() {
		try {
			Class<?> client = Class.forName("dev.timstewart.piagent.client.PiAgentClient");
			java.lang.reflect.Method get = client.getDeclaredMethod("guardian");
			get.setAccessible(true);
			Object guardian = get.invoke(null);
			if (guardian == null) {
				return "none";
			}
			java.lang.reflect.Field mode = guardian.getClass().getDeclaredField("mode");
			mode.setAccessible(true);
			return String.valueOf(mode.get(guardian)).toLowerCase(java.util.Locale.ROOT);
		} catch (ReflectiveOperationException e) {
			return "unknown";
		}
	}

	private static final List<Shot> shots = new ArrayList<>();
	private static boolean registered;

	/** Starts counting afresh. */
	static synchronized void start() {
		shots.clear();
		if (registered) {
			return;
		}
		registered = true;
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			if (entity instanceof ServerPlayer player && player.getGameProfile().name().equals(PiAgentClientGameTests.NPC) && source.getDirectEntity() instanceof Projectile) {
				Vec3 from = source.getSourcePosition();
				double angle = 180;
				if (from != null) {
					Vec3 to = from.subtract(player.position());
					to = new Vec3(to.x, 0, to.z).normalize();
					angle = Math.toDegrees(Math.acos(Mth.clamp(to.dot(Vec3.directionFromRotation(0, player.getYHeadRot())), -1, 1)));
				}
				boolean raised = player.getItemBlockingWith() != null;
				Shot shot = new Shot(raised && angle <= 90, raised, player.getY() - PiAgentClientGameTests.GROUND, guardianMode());
				synchronized (ShotsTaken.class) {
					shots.add(shot);
				}
				PiAgentClientGameTests.LOG.info("shot at the NPC: {} ({} off the way it faces, shield {}), {} above the ground, guardian {}", shot.blocked() ? "blocked" : "got through",
					Math.round(angle), raised ? "up" : player.isUsingItem() ? "rising" : "down", String.format("%.1f", shot.feetAboveGround()), shot.mode());
			}
			return true;
		});
	}

	static synchronized List<Shot> shots() {
		return List.copyOf(shots);
	}

	private ShotsTaken() {
	}
}
