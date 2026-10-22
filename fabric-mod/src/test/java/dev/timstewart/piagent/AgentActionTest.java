package dev.timstewart.piagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class AgentActionTest {
	private static JsonObject json(String text) {
		return JsonParser.parseString(text).getAsJsonObject();
	}

	@Test
	void parsesDigBlockAndFloorsCoordinates() {
		AgentAction action = AgentAction.parse(json("{\"type\":\"dig_block\",\"position\":{\"x\":3.7,\"y\":-60,\"z\":-0.2},\"timeoutMs\":1000}"));
		AgentAction.DigBlock dig = assertInstanceOf(AgentAction.DigBlock.class, action);
		assertEquals(new AgentAction.IntPos(3, -60, -1), dig.position());
		assertEquals(1000, dig.timeoutMs());
	}

	@Test
	void moveToDefaultsRangeAndTimeout() {
		AgentAction.MoveTo move = assertInstanceOf(AgentAction.MoveTo.class,
			AgentAction.parse(json("{\"type\":\"move_to\",\"position\":{\"x\":1,\"y\":2,\"z\":3}}")));
		assertEquals(1.0, move.range());
		assertEquals(AgentAction.DEFAULT_TIMEOUT_MS, move.timeoutMs());
	}

	@Test
	void parsesCancel() {
		assertInstanceOf(AgentAction.Cancel.class, AgentAction.parse(json("{\"type\":\"cancel\"}")));
	}

	@Test
	void rejectsUnsupportedTypesByName() {
		AgentAction.UnsupportedActionException e = assertThrows(AgentAction.UnsupportedActionException.class,
			() -> AgentAction.parse(json("{\"type\":\"craft_item\",\"item\":\"oak_planks\"}")));
		assertEquals("craft_item", e.type());
	}

	@Test
	void rejectsMalformedRequests() {
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"dig_block\"}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"dig_block\",\"position\":{\"x\":\"a\",\"y\":0,\"z\":0}}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"dig_block\",\"position\":{\"x\":1e9,\"y\":0,\"z\":0}}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"dig_block\",\"position\":{\"x\":0,\"y\":0,\"z\":0},\"timeoutMs\":0}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"move_to\",\"position\":{\"x\":0,\"y\":0,\"z\":0},\"range\":100}")));
	}
}
