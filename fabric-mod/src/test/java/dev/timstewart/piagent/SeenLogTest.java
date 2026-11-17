package dev.timstewart.piagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SeenLogTest {
	private static final String HERE = "local|minecraft:overworld|1";
	private static final String NETHER = "local|minecraft:the_nether|1";
	private static final long MIN = 60_000;

	@Test
	void aSightingNearARememberedSpotReplacesItAndTheOldestGoesPastTheLimit() {
		SeenLog log = new SeenLog(32, 3, 8);
		log.see(HERE, "dark_oak_log", 0, 70, 0, 1, "dark_forest");
		log.see(HERE, "dark_oak_log", 20, 71, 0, 2, "dark_forest");
		assertEquals(List.of(new SeenLog.Spot(20, 71, 0, 2, "dark_forest")), log.spots(HERE, "dark_oak_log"));
		log.see(HERE, "dark_oak_log", 100, 70, 0, 3, null);
		log.see(HERE, "dark_oak_log", 200, 70, 0, 4, null);
		log.see(HERE, "dark_oak_log", 300, 70, 0, 5, null);
		assertEquals(List.of(100, 200, 300), log.spots(HERE, "dark_oak_log").stream().map(SeenLog.Spot::x).toList());
	}

	@Test
	void keepsPlacesApartAndForgetsTheLeastRecentlyUsed() {
		SeenLog log = new SeenLog(32, 10, 2);
		log.see(HERE, "snow", 0, 64, 0, 1, null);
		log.see(NETHER, "gravel", 0, 30, 0, 1, null);
		assertNull(log.nearest(NETHER, List.of("snow"), 0, 0));
		log.see(HERE, "snow", 100, 64, 0, 2, null);
		log.see("server|minecraft:overworld|2", "sand", 0, 64, 0, 3, null);
		assertEquals(Set.of(), log.kinds(NETHER));
		assertEquals(2, log.spots(HERE, "snow").size());
	}

	@Test
	void theNearestSpotBeyondTheSearchedRadiusOfAnyKindAsked() {
		SeenLog log = new SeenLog(32, 10, 8);
		log.see(HERE, "dark_oak_log", 30, 64, 0, 1, null);
		log.see(HERE, "dark_oak_log", -150, 64, 0, 1, null);
		log.see(HERE, "oak_log", 0, 64, 90, 1, null);
		log.see(HERE, "birch_log", 0, 64, 60, 1, null);
		SeenLog.Found dark = log.nearest(HERE, List.of("dark_oak_log"), 0, 64, 0, 48);
		assertEquals(-150, dark.spot().x());
		assertEquals("birch_log", log.nearest(HERE, List.of("oak_log", "birch_log", "dark_oak_log"), 0, 64, 0, 48).kind());
		// a deep ore close by on the map lies outside the searched sphere
		log.see(HERE, "diamond_ore", 10, -50, 0, 1, null);
		assertEquals(-50, log.nearest(HERE, List.of("diamond_ore"), 0, 64, 0, 48).spot().y());
	}

	@Test
	void aChunkLookedOverWithoutAKindForgetsItsSpotsThere() {
		SeenLog log = new SeenLog(32, 10, 8);
		log.see(HERE, "oak_log", 5, 64, 5, 1, null);
		log.see(HERE, "clay", 6, 60, 6, 1, null);
		log.see(HERE, "oak_log", 100, 64, 100, 1, null);
		assertTrue(log.lookedOver(HERE, 0, 0, 15, 15, Set.of("clay")));
		assertEquals(List.of(100), log.spots(HERE, "oak_log").stream().map(SeenLog.Spot::x).toList());
		assertEquals(1, log.spots(HERE, "clay").size());
		log.forget(HERE, "clay", log.spots(HERE, "clay").get(0));
		assertEquals(Set.of("oak_log"), log.kinds(HERE));
	}

	@Test
	void outlivesARestartAndForgetsEverything() {
		SeenLog log = new SeenLog(32, 10, 8);
		log.see(HERE, "dark_oak_log", -2190, 70, -132, 5, "dark_forest");
		log.see(NETHER, "gravel", 0, 30, 0, 6, null);
		SeenLog again = new SeenLog(32, 10, 8);
		again.load(com.google.gson.JsonParser.parseString(log.toJson().toString()).getAsJsonObject());
		assertEquals(log.spots(HERE, "dark_oak_log"), again.spots(HERE, "dark_oak_log"));
		assertEquals(log.spots(NETHER, "gravel"), again.spots(NETHER, "gravel"));
		assertEquals(2, again.clear());
		assertEquals(0, again.size());
		assertEquals("{}", again.toJson().toString());
	}

	@Test
	void saysWhereAndWhenAsAPlayerWould() {
		SeenLog.Spot spot = new SeenLog.Spot(-2190, 70, -132, 0, "dark_forest");
		assertEquals("dark_oak_log at -2190 70 -132 (1001 blocks west, 2 h ago, in dark_forest)",
			SeenLog.describe("dark_oak_log", spot, -1190, -100, 125 * MIN));
		assertEquals("snow at 10 64 -600 (600 blocks north, 12 min ago)",
			SeenLog.describe("snow", new SeenLog.Spot(10, 64, -600, 0, null), 10, 0, 12 * MIN + 5_000));
		assertEquals("north-east", SeenLog.compass(10, -10));
		assertEquals("south", SeenLog.compass(0, 5));
		assertEquals("40 s ago", SeenLog.ago(40_000));
		assertEquals("3 days ago", SeenLog.ago(3 * 24 * 60 * MIN));
		assertEquals("here", SeenLog.away(spot, -2190, -132));
		assertEquals("1 block east", SeenLog.away(spot, -2191, -132));
	}
}
