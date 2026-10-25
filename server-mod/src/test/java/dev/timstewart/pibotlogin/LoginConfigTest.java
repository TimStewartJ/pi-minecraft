package dev.timstewart.pibotlogin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginConfigTest {
	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	@TempDir
	Path dir;

	@Test
	void proofMatchesTheSharedVector() {
		byte[] nonce = new byte[32];
		for (int i = 0; i < nonce.length; i++) {
			nonce[i] = (byte) i;
		}
		// the same vector is pinned in the client mod's BotLoginTest (computed independently with Python's hmac)
		assertEquals("3a355b61706c0bc0344df0f3f1d4c4495fe16a6fc67d24e735a8f243164bbc44", HexFormat.of().formatHex(Proof.compute(SECRET, "Dobby", nonce)));
		assertEquals(HexFormat.of().formatHex(Proof.compute(SECRET, "dobby", nonce)), HexFormat.of().formatHex(Proof.compute(SECRET, "DOBBY", nonce)));
	}

	@Test
	void missingFileDisables() throws IOException {
		assertFalse(LoginConfig.load(dir.resolve("none.json")).enabled());
		assertFalse(LoginConfig.DISABLED.isBotName("Dobby"));
	}

	@Test
	void readsNameAddressesAndPlayerLimit() throws IOException {
		Path file = dir.resolve(LoginConfig.FILE_NAME);
		Files.writeString(file, "{\"botName\": \"Dobby\", \"secret\": \"" + SECRET + "\", \"allowedAddresses\": [\"100.64.0.5\"], \"bypassPlayerLimit\": false}");
		LoginConfig config = LoginConfig.load(file);
		assertTrue(config.isBotName("dobby"));
		assertFalse(config.isBotName("Dobby2"));
		assertTrue(config.addressAllowed("100.64.0.5"));
		assertFalse(config.addressAllowed("127.0.0.1"));
		assertFalse(config.bypassPlayerLimit());

		Files.writeString(file, "{\"botName\": \"Dobby\", \"secret\": \"" + SECRET + "\"}");
		LoginConfig open = LoginConfig.load(file);
		assertTrue(open.addressAllowed("203.0.113.9"));
		assertTrue(open.bypassPlayerLimit());
	}

	@Test
	void refusesWeakOrInvalidConfig() throws IOException {
		Path file = dir.resolve(LoginConfig.FILE_NAME);
		Files.writeString(file, "{\"botName\": \"Dobby\", \"secret\": \"short\"}");
		assertThrows(IOException.class, () -> LoginConfig.load(file));
		Files.writeString(file, "{\"botName\": \"no spaces\", \"secret\": \"" + SECRET + "\"}");
		assertThrows(IOException.class, () -> LoginConfig.load(file));
	}
}
