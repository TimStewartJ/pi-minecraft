package dev.timstewart.piagent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * An action request in the same JSON shape as the TypeScript {@code MinecraftAction} union ({@code src/protocol/types.ts}).
 * This build supports a subset; any other known or unknown type is rejected with {@link UnsupportedActionException}.
 */
public sealed interface AgentAction {
	long DEFAULT_TIMEOUT_MS = 30_000;
	long MAX_TIMEOUT_MS = 300_000;

	String type();

	long timeoutMs();

	record IntPos(int x, int y, int z) {
		static IntPos parse(JsonObject json, String field) {
			JsonElement element = json.get(field);
			if (element == null || !element.isJsonObject()) {
				throw new IllegalArgumentException(field + " must be an object {x, y, z}");
			}
			JsonObject pos = element.getAsJsonObject();
			return new IntPos(coordinate(pos, "x", field), coordinate(pos, "y", field), coordinate(pos, "z", field));
		}

		private static int coordinate(JsonObject pos, String axis, String field) {
			JsonElement value = pos.get(axis);
			if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
				throw new IllegalArgumentException(field + "." + axis + " must be a number");
			}
			double d = value.getAsDouble();
			if (!Double.isFinite(d) || Math.abs(d) > 30_000_000) {
				throw new IllegalArgumentException(field + "." + axis + " is out of range");
			}
			return (int)Math.floor(d);
		}

		public JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("x", x);
			json.addProperty("y", y);
			json.addProperty("z", z);
			return json;
		}
	}

	/** Walk in a straight line until within {@code range} blocks horizontally of the block's centre. No pathfinding yet. */
	record MoveTo(IntPos position, double range, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "move_to";
		}
	}

	/** Walk into reach of the block (straight line), then break it with whatever is in hand, as a player would. */
	record DigBlock(IntPos position, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "dig_block";
		}
	}

	/** Stop the running action and release every key it holds. */
	record Cancel() implements AgentAction {
		@Override
		public String type() {
			return "cancel";
		}

		@Override
		public long timeoutMs() {
			return 0;
		}
	}

	final class UnsupportedActionException extends RuntimeException {
		private final String type;

		public UnsupportedActionException(String type) {
			super("action '" + type + "' is not supported by this build of the pi-agent mod");
			this.type = type;
		}

		public String type() {
			return type;
		}
	}

	static AgentAction parse(JsonObject json) {
		JsonElement typeElement = json.get("type");
		if (typeElement == null || !typeElement.isJsonPrimitive() || !typeElement.getAsJsonPrimitive().isString()) {
			throw new IllegalArgumentException("type must be a string");
		}
		String type = typeElement.getAsString();
		return switch (type) {
			case "move_to" -> new MoveTo(IntPos.parse(json, "position"), range(json), timeout(json));
			case "dig_block" -> new DigBlock(IntPos.parse(json, "position"), timeout(json));
			case "cancel" -> new Cancel();
			default -> throw new UnsupportedActionException(type);
		};
	}

	private static double range(JsonObject json) {
		JsonElement element = json.get("range");
		if (element == null || element.isJsonNull()) {
			return 1.0;
		}
		double range = element.getAsDouble();
		if (!Double.isFinite(range) || range < 0.5 || range > 64) {
			throw new IllegalArgumentException("range must be between 0.5 and 64");
		}
		return range;
	}

	private static long timeout(JsonObject json) {
		JsonElement element = json.get("timeoutMs");
		if (element == null || element.isJsonNull()) {
			return DEFAULT_TIMEOUT_MS;
		}
		long timeout = element.getAsLong();
		if (timeout < 1 || timeout > MAX_TIMEOUT_MS) {
			throw new IllegalArgumentException("timeoutMs must be between 1 and " + MAX_TIMEOUT_MS);
		}
		return timeout;
	}
}
