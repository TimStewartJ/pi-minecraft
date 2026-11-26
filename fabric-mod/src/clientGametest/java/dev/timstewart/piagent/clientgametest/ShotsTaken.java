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
	/**
	 * {@code mode}: what the guardian (the client's combat reflex) was doing as the shot struck ("pillar", "flee", ...);
	 * {@code late}: the shield was raised but had not yet been up its block delay, so it could not block.
	 */
	record Shot(boolean blocked, boolean raised, double feetAboveGround, String mode, boolean late) {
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

	/** The guardian's shieldUp flag (what its log calls the shield up), read through reflection like {@link #guardianMode}. */
	static String guardianShield() {
		try {
			Class<?> client = Class.forName("dev.timstewart.piagent.client.PiAgentClient");
			java.lang.reflect.Method get = client.getDeclaredMethod("guardian");
			get.setAccessible(true);
			Object guardian = get.invoke(null);
			if (guardian == null) {
				return "none";
			}
			java.lang.reflect.Field up = guardian.getClass().getDeclaredField("shieldUp");
			up.setAccessible(true);
			String state = (boolean)up.get(guardian) ? "up" : "down";
			java.util.function.Function<String, Object> field = name -> {
				try {
					java.lang.reflect.Field f = guardian.getClass().getDeclaredField(name);
					f.setAccessible(true);
					return f.get(guardian);
				} catch (ReflectiveOperationException e) {
					return null;
				}
			};
			// where in its getting away it was: a break-out run, standing its ground, up where it cannot step off, eating
			if (field.apply("ticks") instanceof Integer ticks && field.apply("runUntil") instanceof Integer runUntil && ticks < runUntil) {
				state += ", breaking out";
			}
			state += field.apply("standAt") != null ? ", standing" : "";
			state += Boolean.TRUE.equals(field.apply("stuckUp")) ? ", stuck up" : "";
			state += field.apply("eat") != null ? ", eating" : "";
			return state;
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
				// the shield as the server counts it: in use for how many ticks, against the block delay its blocks_attacks sets (a
				// shield blocks only once it has been up that long); and the client's own count and the guardian's word for it
				boolean using = player.isUsingItem() && !player.getUseItem().isEmpty();
				var blocks = using ? player.getUseItem().get(net.minecraft.core.component.DataComponents.BLOCKS_ATTACKS) : null;
				Shot shot = new Shot(raised && angle <= 90, raised, player.getY() - PiAgentClientGameTests.GROUND, guardianMode(),
					blocks != null && player.getTicksUsingItem() < blocks.blockDelayTicks());
				var client = net.minecraft.client.Minecraft.getInstance().player;
				PiAgentClientGameTests.LOG.info("shot at the NPC, shield as the server counts it: {}; client: {} (guardian says {}); {} {}{}",
					!using ? "not in use" : String.format(java.util.Locale.ROOT, "%s in use %d ticks of a %d-tick delay", player.getUseItem().getItem(),
						player.getTicksUsingItem(), blocks == null ? -1 : blocks.blockDelayTicks()),
					client == null ? "?" : client.isUsingItem() ? "in use " + client.getTicksUsingItem() + " ticks" : "not in use", guardianShield(),
					player.onGround() ? "on the ground" : "in the air", player.isSprinting() ? " at a sprint" : "", player.isShiftKeyDown() ? " crouched" : "");
				synchronized (ShotsTaken.class) {
					shots.add(shot);
				}
				// where it flew in from (against its flight), off the way the head faces: a shot that strikes the side of the body counts
				// as from where it strikes, not from where it was loosed
				Vec3 flight = source.getDirectEntity().getDeltaMovement().scale(-1);
				double flownFrom = flight.horizontalDistanceSqr() < 1e-6 ? Double.NaN
					: Math.toDegrees(Math.acos(Mth.clamp(new Vec3(flight.x, 0, flight.z).normalize().dot(Vec3.directionFromRotation(0, player.getYHeadRot())), -1, 1)));
				// where it struck, from the middle of the body: ahead, to the right, up (blocks); its speed; the shooter's distance
				Vec3 head = Vec3.directionFromRotation(0, player.getYHeadRot());
				Vec3 rel = from == null ? Vec3.ZERO : from.subtract(player.getBoundingBox().getCenter());
				String struck = String.format(java.util.Locale.ROOT, "struck at %.2f ahead %.2f right %.2f up, %.2f a tick, from %.1f off", rel.dot(head),
					rel.x * -head.z + rel.z * head.x, rel.y, flight.length(), source.getEntity() == null ? Double.NaN : source.getEntity().distanceTo(player));
				PiAgentClientGameTests.LOG.info("shot at the NPC: {} ({} off the way it faces, flown in from {} off, body turned {} off the head; shield {}), {} above the ground, guardian {}; {}",
					shot.blocked() ? "blocked" : "got through", Math.round(angle), Math.round(flownFrom), Math.round(Math.abs(Mth.wrapDegrees(player.getYRot() - player.getYHeadRot()))),
					raised ? "up" : player.isUsingItem() ? "rising" : "down", String.format("%.1f", shot.feetAboveGround()), shot.mode(), struck);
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
