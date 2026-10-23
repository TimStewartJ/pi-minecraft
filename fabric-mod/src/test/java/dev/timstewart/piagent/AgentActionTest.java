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
			() -> AgentAction.parse(json("{\"type\":\"api_call\",\"path\":\"chat\"}")));
		assertEquals("api_call", e.type());
		assertThrows(AgentAction.UnsupportedActionException.class, () -> AgentAction.parse(json("{\"type\":\"build_dock\"}")));
	}

	@Test
	void parsesItemActionsAndNormalizesItemNames() {
		AgentAction.EquipItem equip = assertInstanceOf(AgentAction.EquipItem.class, AgentAction.parse(json("{\"type\":\"equip_item\",\"item\":\"Iron Helmet\",\"destination\":\"head\"}")));
		assertEquals("minecraft:iron_helmet", equip.item());
		assertEquals("head", equip.destination());
		assertEquals("hand", ((AgentAction.EquipItem)AgentAction.parse(json("{\"type\":\"equip_item\",\"item\":\"stick\"}"))).destination());
		assertEquals("off-hand", ((AgentAction.EquipItem)AgentAction.parse(json("{\"type\":\"equip_item\",\"item\":\"shield\",\"destination\":\"offhand\"}"))).destination());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"equip_item\",\"item\":\"stick\",\"destination\":\"back\"}")));

		AgentAction.PlaceBlock place = assertInstanceOf(AgentAction.PlaceBlock.class,
			AgentAction.parse(json("{\"type\":\"place_block\",\"position\":{\"x\":1.5,\"y\":64,\"z\":-2.5},\"item\":\"oak_planks\"}")));
		assertEquals(new AgentAction.IntPos(1, 64, -3), place.position());
		assertEquals("minecraft:oak_planks", place.item());
		assertEquals(45_000, place.timeoutMs());
		assertEquals(null, ((AgentAction.PlaceBlock)AgentAction.parse(json("{\"type\":\"place_block\",\"position\":{\"x\":0,\"y\":0,\"z\":0}}"))).item());

		AgentAction.DropItem drop = assertInstanceOf(AgentAction.DropItem.class, AgentAction.parse(json("{\"type\":\"drop_item\",\"item\":\"dirt\",\"count\":3}")));
		assertEquals(3, drop.count());
		assertEquals(null, ((AgentAction.DropItem)AgentAction.parse(json("{\"type\":\"drop_item\",\"item\":\"dirt\"}"))).count());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"drop_item\",\"item\":\"dirt\",\"count\":0}")));
		assertEquals(null, ((AgentAction.DropInventory)AgentAction.parse(json("{\"type\":\"drop_inventory\"}"))).item());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"drop_item\",\"item\":\"bad item!\"}")));
	}

	@Test
	void parsesContainerCraftingAndSurvivalActions() {
		AgentAction.ContainerAction deposit = assertInstanceOf(AgentAction.ContainerAction.class,
			AgentAction.parse(json("{\"type\":\"deposit_item\",\"position\":{\"x\":1,\"y\":2,\"z\":3},\"item\":\"cobblestone\",\"count\":10}")));
		assertEquals("deposit_item", deposit.type());
		assertEquals(10, deposit.count());
		AgentAction.ContainerAction contents = assertInstanceOf(AgentAction.ContainerAction.class,
			AgentAction.parse(json("{\"type\":\"container_contents\",\"position\":{\"x\":1,\"y\":2,\"z\":3}}")));
		assertEquals(null, contents.item());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"withdraw_item\",\"position\":{\"x\":1,\"y\":2,\"z\":3}}")));
		assertEquals(8, ((AgentAction.FindContainer)AgentAction.parse(json("{\"type\":\"find_container\"}"))).count());

		AgentAction.CraftItem craft = assertInstanceOf(AgentAction.CraftItem.class, AgentAction.parse(json("{\"type\":\"craft_item\",\"item\":\"oak_planks\",\"count\":8}")));
		assertEquals(8, craft.count());
		assertEquals(null, craft.useCraftingTable());
		assertEquals(Boolean.FALSE, ((AgentAction.CraftItem)AgentAction.parse(json("{\"type\":\"craft_item\",\"item\":\"stick\",\"useCraftingTable\":false}"))).useCraftingTable());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"craft_item\",\"item\":\"stick\",\"useCraftingTable\":\"yes\"}")));

		AgentAction.AttackEntity attack = assertInstanceOf(AgentAction.AttackEntity.class, AgentAction.parse(json("{\"type\":\"attack_entity\",\"entityId\":42}")));
		assertEquals(42, attack.entityId());
		assertEquals(0, attack.maxHits());
		assertEquals(true, attack.chase());
		assertEquals(false, ((AgentAction.AttackEntity)AgentAction.parse(json("{\"type\":\"attack_entity\",\"entityId\":1,\"maxHits\":3,\"chase\":false}"))).chase());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"attack_entity\"}")));

		assertEquals(null, ((AgentAction.Eat)AgentAction.parse(json("{\"type\":\"eat\"}"))).item());
		AgentAction.Retreat retreat = assertInstanceOf(AgentAction.Retreat.class, AgentAction.parse(json("{\"type\":\"retreat\",\"from\":{\"x\":0.5,\"y\":64,\"z\":-3.25}}")));
		assertEquals(new AgentAction.Pos(0.5, 64, -3.25), retreat.from());
		assertEquals(12, retreat.distance());
	}

	@Test
	void lookAtNeedsExactlyOneTargetAndConnectNeedsAnAddress() {
		AgentAction.LookAt look = assertInstanceOf(AgentAction.LookAt.class, AgentAction.parse(json("{\"type\":\"look_at\",\"username\":\"Alex\"}")));
		assertEquals("Alex", look.username());
		assertInstanceOf(AgentAction.LookAt.class, AgentAction.parse(json("{\"type\":\"look_at\",\"entityId\":7}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"look_at\"}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"look_at\",\"username\":\"Alex\",\"entityId\":7}")));

		assertEquals("example.org:25570", ((AgentAction.Connect)AgentAction.parse(json("{\"type\":\"connect\",\"server\":\"example.org:25570\"}"))).server());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"connect\",\"server\":\"a b\"}")));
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
