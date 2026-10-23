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
	void parsesChatAndRefusesCommandsAndForbiddenCharacters() {
		AgentAction.Chat chat = assertInstanceOf(AgentAction.Chat.class, AgentAction.parse(json("{\"type\":\"chat\",\"message\":\"  hi there \"}")));
		assertEquals("hi there", chat.message());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"chat\",\"message\":\"/op me\"}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"chat\",\"message\":\"   \"}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"chat\",\"message\":\"\\u00a7cred\"}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"chat\",\"message\":\"" + "x".repeat(257) + "\"}")));
	}

	@Test
	void parsesPlayerAndBlockActionsWithDefaults() {
		AgentAction.GoToPlayer go = assertInstanceOf(AgentAction.GoToPlayer.class, AgentAction.parse(json("{\"type\":\"go_to_player\",\"username\":\"Steve_1\"}")));
		assertEquals(2.0, go.range());
		assertInstanceOf(AgentAction.FollowPlayer.class, AgentAction.parse(json("{\"type\":\"follow_player\",\"username\":\"Steve\",\"range\":3}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"go_to_player\",\"username\":\"not a name\"}")));

		AgentAction.FindBlock find = assertInstanceOf(AgentAction.FindBlock.class, AgentAction.parse(json("{\"type\":\"find_block\",\"block\":\"Oak_Log\"}")));
		assertEquals("minecraft:oak_log", find.block());
		assertEquals(32, find.radius());
		assertEquals(1, find.count());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"find_block\",\"block\":\"oak_log\",\"radius\":500}")));

		AgentAction.CollectBlock collect = assertInstanceOf(AgentAction.CollectBlock.class,
			AgentAction.parse(json("{\"type\":\"collect_block\",\"block\":\"minecraft:oak_log\",\"count\":3}")));
		assertEquals(3, collect.count());
		assertEquals(120_000, collect.timeoutMs());
		assertInstanceOf(AgentAction.Disconnect.class, AgentAction.parse(json("{\"type\":\"disconnect\"}")));
	}

	@Test
	void parsesObserveLimitsAndClampsThem() {
		ObserveRequest request = ObserveRequest.parse(json("{\"radius\":500,\"maxBlocks\":5}"));
		assertEquals(64, request.radius());
		assertEquals(5, request.maxBlocks());
		assertEquals(ObserveRequest.DEFAULT.maxEntities(), request.maxEntities());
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
