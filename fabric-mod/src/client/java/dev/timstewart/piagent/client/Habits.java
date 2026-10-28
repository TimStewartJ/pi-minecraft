package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;

/**
 * What the body does by itself besides fighting, each the agent's choice (set with reflex_policy, shown in the status):
 * put down carried torches while mining in the dark, plant a sapling or seed back where it felled a tree or harvested a
 * crop, and take away its own leftover pillars and footholds when idle.
 */
final class Habits {
	static volatile boolean torches = true;
	static volatile boolean replant = true;
	static volatile boolean cleanUpWhenIdle = true;

	private Habits() {
	}

	static void reset() {
		torches = true;
		replant = true;
		cleanUpWhenIdle = true;
	}

	static JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("torches", torches);
		json.addProperty("replant", replant);
		json.addProperty("cleanUpWhenIdle", cleanUpWhenIdle);
		return json;
	}
}
