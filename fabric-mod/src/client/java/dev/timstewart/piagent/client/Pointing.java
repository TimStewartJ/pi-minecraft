package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Where a player stands and what their eyes point at, as the bot's client sees them: the facts behind "this chest",
 * "that tree" and "here" when they speak. Nothing is decided from it here. Client thread.
 */
final class Pointing {
	/** How far along a player's line of sight to look for what they point at. */
	static final double REACH = 64;

	private Pointing() {
	}

	/**
	 * The speaker as seen from {@code self}, found by id or else by name (disguised chat, such as /say or a server's chat
	 * plugin, carries only the name); null when the client does not have them (too far, another dimension, the server).
	 */
	static JsonObject ofSpeaker(ClientLevel level, Entity self, UUID id, String name) {
		if (level == null) {
			return null;
		}
		Player player = id != null ? level.getPlayerByUUID(id) : null;
		if (player == null && name != null) {
			player = level.players().stream().filter(p -> p.getGameProfile().name().equalsIgnoreCase(name)).findFirst().orElse(null);
		}
		return player == null || player == self ? null : describe(level, player, self);
	}

	static JsonObject describe(Level level, Player player, Entity self) {
		Vec3 eye = player.getEyePosition();
		float pitch = player.getXRot();
		float yaw = player.getYHeadRot();
		Vec3 dir = Vec3.directionFromRotation(pitch, yaw);
		BlockHitResult block = level.clip(new ClipContext(eye, eye.add(dir.scale(REACH)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		boolean hitBlock = block.getType() == HitResult.Type.BLOCK;
		double blockDistance = hitBlock ? eye.distanceTo(block.getLocation()) : REACH;

		Entity entity = null;
		double entityDistance = blockDistance;
		Vec3 end = eye.add(dir.scale(blockDistance));
		AABB sweep = new AABB(eye, end).inflate(1);
		for (Entity candidate : level.getEntities(player, sweep, e -> e.isPickable() && !e.isSpectator() && e.isAlive())) {
			Optional<Vec3> hit = candidate.getBoundingBox().inflate(Math.max(0.1, candidate.getPickRadius())).clip(eye, end);
			if (hit.isPresent() && eye.distanceTo(hit.get()) < entityDistance) {
				entityDistance = eye.distanceTo(hit.get());
				entity = candidate;
			}
		}

		JsonObject json = new JsonObject();
		json.add("position", Terrain.json(player.blockPosition()));
		json.addProperty("facing", Views.compass(dir.x, dir.z));
		json.addProperty("yaw", Math.round(Mth.wrapDegrees(yaw)));
		json.addProperty("pitch", Math.round(pitch));
		if (self != null) {
			json.addProperty("distance", round(self.distanceTo(player)));
		}
		if (hitBlock) {
			JsonObject at = new JsonObject();
			at.addProperty("block", BuiltInRegistries.BLOCK.getKey(level.getBlockState(block.getBlockPos()).getBlock()).toString());
			at.add("position", Terrain.json(block.getBlockPos()));
			at.addProperty("face", block.getDirection().getName());
			at.addProperty("distance", round(blockDistance));
			json.add("lookingAt", at);
		}
		if (entity != null) {
			JsonObject at = new JsonObject();
			at.addProperty("type", EntityType.getKey(entity.getType()).toString());
			if (entity instanceof Player other) {
				at.addProperty("name", other.getGameProfile().name());
			} else if (entity.hasCustomName()) {
				at.addProperty("name", entity.getCustomName().getString());
			}
			if (entity == self) {
				at.addProperty("you", true);
			}
			at.add("position", Terrain.json(entity.blockPosition()));
			at.addProperty("distance", round(entityDistance));
			json.add("lookingAtEntity", at);
		}
		return json;
	}

	private static double round(double value) {
		return Math.round(value * 10) / 10.0;
	}
}
