package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.GlobalPos;

/**
 * Where and when the player last died, for {@code lastDeath} in the status: what it carried lies there, and dropped
 * items vanish after 5 minutes of the area being loaded (6000 game ticks). The position is the one the server sends
 * with the respawn (as for the recovery compass); the time is counted in game ticks seen since. Client thread.
 */
final class Deaths {
	/** Game ticks a dropped item lasts while its chunk is loaded. */
	static final int ITEM_LIFETIME_TICKS = 6_000;

	private static boolean wasDead;
	private static long diedAtGameTime = -1;
	private static GlobalPos fallback;

	private Deaths() {
	}

	/**
	 * Forgets when and where it saw itself die (the harness's {@code forget}). The server's own record of the last death
	 * (sent with every respawn) is the world's, not the client's, and stays.
	 */
	static void forget() {
		diedAtGameTime = -1;
		fallback = null;
	}

	static void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null) {
			return;
		}
		boolean dead = player.isDeadOrDying();
		if (dead && !wasDead) {
			diedAtGameTime = mc.level.getGameTime();
			fallback = GlobalPos.of(mc.level.dimension(), player.blockPosition());
		}
		wasDead = dead;
	}

	static JsonObject status(Minecraft mc, LocalPlayer player) {
		Optional<GlobalPos> where = player.getLastDeathLocation().or(() -> Optional.ofNullable(fallback));
		if (where.isEmpty()) {
			return null;
		}
		JsonObject json = new JsonObject();
		GlobalPos pos = where.get();
		json.add("position", new AgentAction.IntPos(pos.pos().getX(), pos.pos().getY(), pos.pos().getZ()).toJson());
		json.addProperty("dimension", pos.dimension().identifier().toString());
		boolean here = mc.level != null && mc.level.dimension().equals(pos.dimension());
		if (here) {
			json.addProperty("distance", Math.round(Math.sqrt(player.blockPosition().distSqr(pos.pos()))));
		}
		if (diedAtGameTime >= 0 && mc.level != null) {
			long ticks = Math.max(0, mc.level.getGameTime() - diedAtGameTime);
			json.addProperty("secondsAgo", ticks / 20);
			// game time runs on whether or not the spot stays loaded, so this is the soonest they can be gone
			json.addProperty("itemsLastAtLeastSeconds", Math.max(0, (ITEM_LIFETIME_TICKS - ticks) / 20));
		}
		return json;
	}
}
