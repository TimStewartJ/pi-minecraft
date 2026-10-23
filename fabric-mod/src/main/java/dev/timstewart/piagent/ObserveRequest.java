package dev.timstewart.piagent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Limits for {@code POST /observe}, shaped like the TypeScript {@code ObservationRequest}. */
public record ObserveRequest(int radius, int maxBlocks, int maxEntities, int maxPlayers) {
	public static final ObserveRequest DEFAULT = new ObserveRequest(16, 24, 16, 16);

	public static ObserveRequest parse(JsonObject json) {
		return new ObserveRequest(
			field(json, "radius", DEFAULT.radius, 1, 64),
			field(json, "maxBlocks", DEFAULT.maxBlocks, 0, 256),
			field(json, "maxEntities", DEFAULT.maxEntities, 0, 128),
			field(json, "maxPlayers", DEFAULT.maxPlayers, 0, 128));
	}

	private static int field(JsonObject json, String name, int fallback, int min, int max) {
		JsonElement element = json == null ? null : json.get(name);
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			throw new IllegalArgumentException(name + " must be a number");
		}
		return (int)Math.max(min, Math.min(max, Math.round(element.getAsDouble())));
	}
}
