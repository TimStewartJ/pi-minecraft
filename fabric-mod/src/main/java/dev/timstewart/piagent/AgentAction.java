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

	/**
	 * Walk to within {@code range} blocks of the block. Uses Baritone's pathfinding when it is installed (walking only:
	 * no breaking or placing blocks on the way), else a straight line.
	 */
	record MoveTo(IntPos position, double range, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "move_to";
		}
	}

	/** Walk into reach of the block (pathfinding when Baritone is installed), then break it with what is in hand. */
	record DigBlock(IntPos position, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "dig_block";
		}
	}

	/** Send a public chat message. Slash commands are refused: the agent never runs commands. */
	record Chat(String message) implements AgentAction {
		@Override
		public String type() {
			return "chat";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** Walk (pathfinding) to within {@code range} blocks of a player that is currently visible. */
	record GoToPlayer(String username, double range, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "go_to_player";
		}
	}

	/** Keep following a visible player at about {@code range} blocks until cancelled or superseded. Answers at once. */
	record FollowPlayer(String username, double range) implements AgentAction {
		@Override
		public String type() {
			return "follow_player";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** Nearest loaded blocks of one type within {@code radius} blocks, nearest first. */
	record FindBlock(String block, int radius, int count) implements AgentAction {
		@Override
		public String type() {
			return "find_block";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/** Mine {@code count} blocks of one type (pathfinding to them and picking up the drops). */
	record CollectBlock(String block, int count, int radius, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "collect_block";
		}
	}

	/** Leave the server cleanly (the client keeps running at the title screen). */
	record Disconnect() implements AgentAction {
		@Override
		public String type() {
			return "disconnect";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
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
			case "move_to" -> new MoveTo(IntPos.parse(json, "position"), range(json, 1.0), timeout(json));
			case "dig_block" -> new DigBlock(IntPos.parse(json, "position"), timeout(json));
			case "chat" -> new Chat(chatMessage(json));
			case "go_to_player" -> new GoToPlayer(username(json), range(json, 2.0), timeout(json));
			case "follow_player" -> new FollowPlayer(username(json), range(json, 2.0));
			case "find_block" -> new FindBlock(blockName(json), intField(json, "radius", 32, 1, 128), intField(json, "count", 1, 1, 64));
			case "collect_block" -> new CollectBlock(blockName(json), intField(json, "count", 1, 1, 64), intField(json, "radius", 32, 1, 128), timeout(json, 120_000));
			case "disconnect" -> new Disconnect();
			case "cancel" -> new Cancel();
			default -> throw new UnsupportedActionException(type);
		};
	}

	/** Longest chat message a vanilla client may send. */
	int MAX_CHAT_LENGTH = 256;

	private static String chatMessage(JsonObject json) {
		String message = stringField(json, "message").strip();
		if (message.isEmpty()) {
			throw new IllegalArgumentException("message must not be empty");
		}
		if (message.startsWith("/")) {
			throw new IllegalArgumentException("slash commands are not allowed; the agent only sends normal chat");
		}
		if (message.length() > MAX_CHAT_LENGTH) {
			throw new IllegalArgumentException("message is longer than " + MAX_CHAT_LENGTH + " characters");
		}
		for (int i = 0; i < message.length(); i++) {
			char c = message.charAt(i);
			// the same characters vanilla's StringUtil.isAllowedChatCharacter rejects; the server kicks for them
			if (c == '\u00a7' || c < ' ' || c == 127) {
				throw new IllegalArgumentException("message contains a character chat does not allow");
			}
		}
		return message;
	}

	private static String username(JsonObject json) {
		String name = stringField(json, "username").strip();
		if (!name.matches("[A-Za-z0-9_]{1,16}")) {
			throw new IllegalArgumentException("username must be a Minecraft player name");
		}
		return name;
	}

	private static String blockName(JsonObject json) {
		String name = stringField(json, "block").strip().toLowerCase(java.util.Locale.ROOT);
		if (!name.matches("([a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
			throw new IllegalArgumentException("block must be a block id such as oak_log or minecraft:oak_log");
		}
		return name.contains(":") ? name : "minecraft:" + name;
	}

	private static String stringField(JsonObject json, String field) {
		JsonElement element = json.get(field);
		if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
			throw new IllegalArgumentException(field + " must be a string");
		}
		return element.getAsString();
	}

	private static int intField(JsonObject json, String field, int fallback, int min, int max) {
		JsonElement element = json.get(field);
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			throw new IllegalArgumentException(field + " must be a number");
		}
		double value = element.getAsDouble();
		if (!Double.isFinite(value) || value < min || value > max) {
			throw new IllegalArgumentException(field + " must be between " + min + " and " + max);
		}
		return (int)Math.round(value);
	}

	private static double range(JsonObject json, double fallback) {
		JsonElement element = json.get("range");
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		double range = element.getAsDouble();
		if (!Double.isFinite(range) || range < 0.5 || range > 64) {
			throw new IllegalArgumentException("range must be between 0.5 and 64");
		}
		return range;
	}

	private static long timeout(JsonObject json) {
		return timeout(json, DEFAULT_TIMEOUT_MS);
	}

	private static long timeout(JsonObject json, long fallback) {
		JsonElement element = json.get("timeoutMs");
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		long timeout = element.getAsLong();
		if (timeout < 1 || timeout > MAX_TIMEOUT_MS) {
			throw new IllegalArgumentException("timeoutMs must be between 1 and " + MAX_TIMEOUT_MS);
		}
		return timeout;
	}
}
