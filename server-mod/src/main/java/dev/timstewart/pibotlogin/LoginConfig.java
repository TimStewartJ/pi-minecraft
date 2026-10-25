package dev.timstewart.pibotlogin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * config/pi-bot-login.json:
 * <pre>{"botName": "Dobby", "secret": "<at least 32 characters>", "allowedAddresses": ["100.64.0.5"], "bypassPlayerLimit": true}</pre>
 * An empty or missing allowedAddresses list accepts the bot from any address. A missing file, a bad name or a short
 * secret disables the bot login: every player then authenticates with Mojang as on a vanilla server.
 */
public record LoginConfig(String botName, String secret, List<String> allowedAddresses, boolean bypassPlayerLimit) {
	public static final String FILE_NAME = "pi-bot-login.json";
	public static final int MIN_SECRET_LENGTH = 32;
	public static final LoginConfig DISABLED = new LoginConfig("", "", List.of(), false);
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

	public boolean enabled() {
		return NAME.matcher(botName).matches() && secret.length() >= MIN_SECRET_LENGTH;
	}

	public boolean isBotName(String name) {
		return enabled() && botName.equalsIgnoreCase(name);
	}

	/** Whether the bot may use the bypass from this address (the IP as text, e.g. 100.64.0.5). */
	public boolean addressAllowed(String host) {
		return allowedAddresses.isEmpty() || allowedAddresses.contains(host);
	}

	public static LoginConfig load(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			return DISABLED;
		}
		JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
		String name = json.has("botName") ? json.get("botName").getAsString().trim() : "";
		String secret = json.has("secret") ? json.get("secret").getAsString() : "";
		List<String> addresses = new ArrayList<>();
		if (json.has("allowedAddresses")) {
			json.getAsJsonArray("allowedAddresses").forEach(element -> addresses.add(element.getAsString().trim()));
		}
		boolean bypassPlayerLimit = !json.has("bypassPlayerLimit") || json.get("bypassPlayerLimit").getAsBoolean();
		LoginConfig config = new LoginConfig(name, secret, List.copyOf(addresses), bypassPlayerLimit);
		if (!config.enabled()) {
			throw new IOException(file + " needs a botName (3-16 letters, digits or _) and a secret of at least " + MIN_SECRET_LENGTH + " characters");
		}
		return config;
	}
}
