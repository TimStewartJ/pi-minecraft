package dev.timstewart.piagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BotLoginTest {
	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	@TempDir
	Path dir;

	@Test
	void proofMatchesTheSharedVector() {
		byte[] nonce = new byte[32];
		for (int i = 0; i < nonce.length; i++) {
			nonce[i] = (byte) i;
		}
		// the same vector is pinned in the server mod's ProofTest (computed independently with Python's hmac)
		assertEquals("3a355b61706c0bc0344df0f3f1d4c4495fe16a6fc67d24e735a8f243164bbc44", HexFormat.of().formatHex(BotLogin.proof(SECRET, "Dobby", nonce)));
	}

	@Test
	void secretsAreMatchedByServerAddress() throws IOException {
		Path file = dir.resolve("pi-agent-login.json");
		Files.writeString(file, "{\"servers\": {\"Mc.Example.org\": \"" + SECRET + "\", \"127.0.0.1:25610\": \"" + SECRET.toUpperCase() + "\"}}");
		assertEquals(Optional.of(SECRET), BotLogin.secretFor(file, "mc.example.org"));
		assertEquals(Optional.of(SECRET), BotLogin.secretFor(file, "mc.example.org:25565"));
		assertEquals(Optional.of(SECRET.toUpperCase()), BotLogin.secretFor(file, "127.0.0.1:25610"));
		assertTrue(BotLogin.secretFor(file, "127.0.0.1").isEmpty());
		assertTrue(BotLogin.secretFor(file, "mc.example.org:25566").isEmpty());
		assertTrue(BotLogin.secretFor(file, "evil.example.org").isEmpty());
		assertTrue(BotLogin.secretFor(file, null).isEmpty());
		assertTrue(BotLogin.secretFor(dir.resolve("missing.json"), "mc.example.org").isEmpty());
	}

	@Test
	void rejectsShortSecrets() throws IOException {
		Path file = dir.resolve("pi-agent-login.json");
		Files.writeString(file, "{\"servers\": {\"a.example\": \"short\"}}");
		assertThrows(IOException.class, () -> BotLogin.secretFor(file, "a.example"));
	}
}
