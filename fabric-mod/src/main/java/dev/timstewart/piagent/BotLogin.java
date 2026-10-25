package dev.timstewart.piagent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The client half of the bot login (server half: the pi-bot-login server mod in {@code server-mod/}). An online-mode
 * server running that mod lets one reserved offline name in without Mojang authentication, but only after the client
 * answers a fresh random challenge with {@link #proof}. The secrets live in {@code config/pi-agent-login.json}, one per
 * server address: {@code {"servers": {"mc.example.org": "<secret>"}}}. The client answers only the server the
 * secret belongs to, so another server cannot collect answers to relay.
 */
public final class BotLogin {
	public static final String CHANNEL_NAMESPACE = "pi_bot_login";
	public static final String CHANNEL_PATH = "proof";
	public static final int MIN_SECRET_LENGTH = 32;
	private static final int DEFAULT_PORT = 25565;

	private BotLogin() {}

	/** HMAC-SHA256(secret, "pi-bot-login-v1" 0 lowercase(name) 0 nonce). Must match the server mod's Proof. */
	public static byte[] proof(String secret, String name, byte[] nonce) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			mac.update("pi-bot-login-v1".getBytes(StandardCharsets.UTF_8));
			mac.update((byte) 0);
			mac.update(name.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
			mac.update((byte) 0);
			return mac.doFinal(nonce);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The secret for the server this client connected to (the address as typed, e.g. {@code mc.example.org}). */
	public static Optional<String> secretFor(Path file, String serverAddress) throws IOException {
		if (serverAddress == null || !Files.isRegularFile(file)) {
			return Optional.empty();
		}
		JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
		Map<String, String> secrets = new HashMap<>();
		if (json.has("servers")) {
			for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("servers").entrySet()) {
				String secret = entry.getValue().getAsString();
				if (secret.length() < MIN_SECRET_LENGTH) {
					throw new IOException("bot login secret for " + entry.getKey() + " is shorter than " + MIN_SECRET_LENGTH + " characters");
				}
				secrets.put(normalize(entry.getKey()), secret);
			}
		}
		return Optional.ofNullable(secrets.get(normalize(serverAddress)));
	}

	/** host:port in lower case, with Minecraft's default port when none is given. */
	static String normalize(String address) {
		String value = address.trim().toLowerCase(Locale.ROOT);
		int colon = value.lastIndexOf(':');
		boolean hasPort = colon > 0 && colon < value.length() - 1 && value.substring(colon + 1).chars().allMatch(Character::isDigit)
			&& (value.indexOf(':') == colon || value.startsWith("["));
		return hasPort ? value : value + ":" + DEFAULT_PORT;
	}
}
