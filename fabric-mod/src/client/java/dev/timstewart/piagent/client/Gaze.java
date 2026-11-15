package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Keeps the eyes off endermen's heads, as a player does: a look that meets an enderman's eyes (from up to 64 blocks
 * away, in sight, without a carved pumpkin on) angers it, and it comes for the player. Last thing every tick, after
 * whatever turned the head (walking, a look at someone, a fight with another mob, idling where the last action left
 * it), a look that meets the eyes of a calm enderman is tipped up or down, the least it takes, until it meets none. The
 * way it faces (and walks) stays as it was. Left alone: an aim on a block within reach (the work in hand), an item in use
 * other than a shield (a bow drawn), and, while the guardian fights, endermen that are angry already.
 */
final class Gaze {
	/** An enderman looks for players staring at it this far away (its follow range). */
	static final double RANGE = 64;
	/** The game's stare test: the look and the way to its eyes closer than {@code 1 - CONE / distance} (as cosines). */
	private static final double CONE = 0.025;
	/** Kept this many times further off than that: the server judges the last look it was sent, rotations travel in 1.4 degree steps, and the enderman moves. */
	private static final double WIDEN = 4;

	private Gaze() {
	}

	static void tick(Minecraft mc) {
		if (mc.player != null && mc.level != null && mc.gameMode != null) {
			Guardian guardian = PiAgentClient.guardian();
			avert(mc.level, mc.player, guardian == null || !guardian.active());
		}
	}

	/**
	 * Tips the look off any calm enderman's eyes it meets (and, {@code angryToo}, an angry one's: looked at, an angry
	 * enderman stands frozen, and comes on as soon as the player looks away); returns the enderman it looked away from, or
	 * null if it met none. While the guardian fights, it looks where it must.
	 */
	static Enderman avert(ClientLevel level, LocalPlayer player, boolean angryToo) {
		if (!player.isAlive() || player.isSpectator() || player.isCreative() || !LivingEntity.PLAYER_NOT_WEARING_DISGUISE_ITEM.test(player)
			|| player.isUsingItem() && !player.getUseItem().is(Items.SHIELD)) {
			return null;
		}
		List<Enderman> watching = new ArrayList<>();
		for (Enderman enderman : level.getEntitiesOfClass(Enderman.class, player.getBoundingBox().inflate(RANGE), e -> e.isAlive() && (angryToo || !e.isCreepy()))) {
			if (enderman.distanceTo(player) <= RANGE && player.hasLineOfSight(enderman, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, enderman.getEyeY())) {
				watching.add(enderman);
			}
		}
		if (watching.isEmpty()) {
			return null;
		}
		float yaw = player.getYRot();
		float pitch = player.getXRot();
		Enderman met = meets(player, watching, yaw, pitch);
		if (met == null || player.pick(player.blockInteractionRange(), 1.0F, false).getType() == HitResult.Type.BLOCK) {
			return null;
		}
		float best = 90;
		for (int tilt = 1; tilt <= 180; tilt++) {
			// down first: a player keeping out of trouble looks at the ground
			float down = Math.min(90, pitch + tilt);
			if (meets(player, watching, yaw, down) == null) {
				best = down;
				break;
			}
			float up = Math.max(-90, pitch - tilt);
			if (meets(player, watching, yaw, up) == null) {
				best = up;
				break;
			}
		}
		player.setXRot(best);
		return met;
	}

	/** The first of these endermen whose eyes a look this way meets, by the game's test made wider. */
	static Enderman meets(LocalPlayer player, List<Enderman> endermen, float yaw, float pitch) {
		Vec3 look = Vec3.directionFromRotation(pitch, yaw);
		for (Enderman enderman : endermen) {
			Vec3 to = new Vec3(enderman.getX() - player.getX(), enderman.getEyeY() - player.getEyeY(), enderman.getZ() - player.getZ());
			double distance = to.length();
			if (distance > 1.0e-3 && look.dot(to.scale(1 / distance)) > 1 - WIDEN * CONE / distance) {
				return enderman;
			}
		}
		return null;
	}
}
