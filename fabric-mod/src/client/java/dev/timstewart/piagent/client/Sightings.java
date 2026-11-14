package dev.timstewart.piagent.client;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Where the client last saw each other player. A player further away than the client loads (about 100 blocks) is not
 * visible at all; going to where they were last seen is what a player would do. Client thread only.
 */
final class Sightings {
	/** Older sightings are not worth walking to. */
	static final long MAX_AGE_MS = 15 * 60_000L;

	record Sighting(Vec3 position, long atMillis, String dimension) {
		long ageSeconds() {
			return (System.currentTimeMillis() - atMillis) / 1000;
		}

		String describe() {
			return String.format(Locale.ROOT, "%.0f %.0f %.0f, %d s ago", position.x, position.y, position.z, ageSeconds());
		}
	}

	private static final Map<String, Sighting> LAST = new HashMap<>();

	private Sightings() {
	}

	/** Forgets every sighting (the harness's {@code forget}). Returns how many there were. */
	static int forget() {
		int count = LAST.size();
		LAST.clear();
		return count;
	}

	static void tick(Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			return;
		}
		String dimension = mc.level.dimension().identifier().toString();
		long now = System.currentTimeMillis();
		for (AbstractClientPlayer other : mc.level.players()) {
			if (other != mc.player && other.isAlive()) {
				LAST.put(other.getGameProfile().name().toLowerCase(Locale.ROOT), new Sighting(other.position(), now, dimension));
			}
		}
	}

	/** The last sighting of a player in the current dimension, if recent enough; else null. */
	static Sighting last(Minecraft mc, String name) {
		Sighting sighting = LAST.get(name.toLowerCase(Locale.ROOT));
		if (sighting == null || mc.level == null || System.currentTimeMillis() - sighting.atMillis() > MAX_AGE_MS
			|| !sighting.dimension().equals(mc.level.dimension().identifier().toString())) {
			return null;
		}
		return sighting;
	}
}
