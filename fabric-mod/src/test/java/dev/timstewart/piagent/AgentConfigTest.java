package dev.timstewart.piagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentConfigTest {
	@TempDir
	Path dir;

	@Test
	void firstLoadWritesDefaultsAndALongRandomToken() throws Exception {
		Path file = dir.resolve("config/pi-agent.json");
		AgentConfig first = AgentConfig.load(file);
		assertTrue(Files.isRegularFile(file));
		assertEquals(AgentConfig.HOST, first.host());
		assertEquals(AgentConfig.DEFAULT_PORT, first.port());
		assertEquals(64, first.token().length());

		AgentConfig again = AgentConfig.load(file);
		assertEquals(first.token(), again.token());
		assertNotEquals(first.token(), AgentConfig.load(dir.resolve("other.json")).token());
	}

	@Test
	void keepsConfiguredPortAndToken() throws Exception {
		Path file = dir.resolve("pi-agent.json");
		Files.writeString(file, "{\"port\": 4000, \"token\": \"0123456789abcdef0123\"}");
		AgentConfig config = AgentConfig.load(file);
		assertEquals(4000, config.port());
		assertEquals("0123456789abcdef0123", config.token());
	}

	@Test
	void carefulUnlessTurnedOff() throws Exception {
		Path file = dir.resolve("pi-agent.json");
		Files.writeString(file, "{\"port\": 4000, \"token\": \"0123456789abcdef0123\"}");
		assertTrue(AgentConfig.load(file).careful());
		Files.writeString(file, "{\"port\": 4000, \"token\": \"0123456789abcdef0123\", \"careful\": false}");
		assertEquals(false, AgentConfig.load(file).careful());
	}
}
