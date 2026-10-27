package dev.timstewart.piagent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Where the agent API listens and the token a caller must present. The host is always loopback: the API controls a
 * player, so it is never reachable from another machine. Missing values are written back to the file on first load;
 * the system properties {@code piagent.port} and {@code piagent.token} override the file (tests use port 0).
 * {@code autoRespawn} presses Respawn after death; {@code autoReconnect} rejoins the last server after a kick or a lost
 * connection (never after the agent's own disconnect). Both default to true ({@code piagent.autoReconnect} overrides).
 * {@code guardian} turns on the combat reflex (default true; {@code piagent.guardian} overrides).
 */
public record AgentConfig(String host, int port, String token, boolean autoRespawn, boolean autoReconnect, boolean guardian) {
	public static final String HOST = "127.0.0.1";
	public static final int DEFAULT_PORT = 3335;
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static AgentConfig load(Path file) throws IOException {
		JsonObject json = Files.isRegularFile(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
		boolean changed = false;
		if (!json.has("port")) {
			json.addProperty("port", DEFAULT_PORT);
			changed = true;
		}
		if (!json.has("token") || json.get("token").getAsString().isBlank()) {
			json.addProperty("token", newToken());
			changed = true;
		}
		if (changed) {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Files.writeString(file, GSON.toJson(json));
		}
		int port = Integer.getInteger("piagent.port", json.get("port").getAsInt());
		String token = System.getProperty("piagent.token", json.get("token").getAsString());
		if (port < 0 || port > 65535) {
			throw new IOException("pi-agent port out of range: " + port);
		}
		if (token.length() < 16) {
			throw new IOException("pi-agent token is shorter than 16 characters");
		}
		boolean autoRespawn = !json.has("autoRespawn") || json.get("autoRespawn").getAsBoolean();
		boolean autoReconnect = Boolean.parseBoolean(System.getProperty("piagent.autoReconnect",
			String.valueOf(!json.has("autoReconnect") || json.get("autoReconnect").getAsBoolean())));
		boolean guardian = Boolean.parseBoolean(System.getProperty("piagent.guardian",
			String.valueOf(!json.has("guardian") || json.get("guardian").getAsBoolean())));
		return new AgentConfig(HOST, port, token, autoRespawn, autoReconnect, guardian);
	}

	static String newToken() {
		byte[] bytes = new byte[32];
		new SecureRandom().nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}
}
