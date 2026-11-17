package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;

/**
 * What the body does by itself besides fighting, each the agent's choice (set with reflex_policy, shown in the status):
 * put down carried torches in the dark while mining or where it dug its own way, plant a sapling or seed back where it felled a tree or harvested a
 * crop, and take away its own leftover pillars and footholds when idle.
 */
final class Habits {
	static volatile boolean torches = true;
	static volatile boolean replant = true;
	static volatile boolean cleanUpWhenIdle = true;
	/** Eat by itself at this food level or less (0: never); below 7 a player can no longer sprint. */
	static volatile int eatAtFood = 6;
	/** The combat reflex fights a monster going for another player nearby as if it came for this one. */
	static volatile boolean defendPlayers = true;
	/** Shut the doors and gates it walks through. */
	static volatile boolean closeDoors = true;
	/**
	 * Stop the action running when something other than a fight (a fall, drowning, fire, a cactus...) has hurt the player
	 * during it and health is at this or less (0: never); the result says what hurt it.
	 */
	static volatile int stopWhenHurtAtHealth = 8;

	private Habits() {
	}

	static void reset() {
		torches = true;
		replant = true;
		cleanUpWhenIdle = true;
		eatAtFood = 6;
		defendPlayers = true;
		closeDoors = true;
		stopWhenHurtAtHealth = 8;
	}

	static JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("torches", torches);
		json.addProperty("replant", replant);
		json.addProperty("cleanUpWhenIdle", cleanUpWhenIdle);
		json.addProperty("eatAtFood", eatAtFood);
		json.addProperty("defendPlayers", defendPlayers);
		json.addProperty("closeDoors", closeDoors);
		json.addProperty("stopWhenHurtAtHealth", stopWhenHurtAtHealth);
		return json;
	}
}
