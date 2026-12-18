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
		assertEquals(false, move.stepIn());
		assertEquals(true, ((AgentAction.MoveTo) AgentAction.parse(json("{\"type\":\"move_to\",\"position\":{\"x\":1,\"y\":2,\"z\":3},\"stepIn\":true}"))).stepIn());
	}

	@Test
	void directActionsAreOptInAndCannotStartAPickupOrAnApproach() {
		String format = "{\"type\":\"%s\",\"position\":{\"x\":1,\"y\":2,\"z\":3}%s}";
		for (String name : new String[] {"move_to", "dig_block", "activate_block"}) {
			assertEquals(false, AgentAction.parse(json(format.formatted(name, ""))).direct());
			AgentAction direct = AgentAction.parse(json(format.formatted(name + "_direct", "")));
			assertEquals(true, direct.direct());
			assertEquals(name, direct.type());
		}
		for (String option : new String[] {"dig", "stepIn"}) {
			assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json(format.formatted("move_to_direct", ",\"" + option + "\":true"))));
		}
		assertEquals(false, ((AgentAction.DigBlock)AgentAction.parse(json(format.formatted("dig_block_direct", ",\"pickup\":true")))).pickup());
	}

	@Test
	void parsesCancel() {
		assertInstanceOf(AgentAction.Cancel.class, AgentAction.parse(json("{\"type\":\"cancel\"}")));
	}

	@Test
	void lookupTakesAnIdOrATag() {
		assertEquals("minecraft:iron_ingot", assertInstanceOf(AgentAction.Lookup.class, AgentAction.parse(json("{\"type\":\"lookup\",\"name\":\" Iron Ingot\"}"))).name());
		assertEquals("#minecraft:planks", ((AgentAction.Lookup) AgentAction.parse(json("{\"type\":\"lookup\",\"name\":\"#planks\"}"))).name());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"lookup\",\"name\":\"iron ingot!\"}")));
	}

	@Test
	void parsesPlanPartsForBuildAndJob() {
		AgentAction.PlanBuild plan = assertInstanceOf(AgentAction.PlanBuild.class, AgentAction.parse(json("{\"type\":\"build\",\"parts\":["
			+ "{\"from\":{\"x\":0,\"y\":60,\"z\":0},\"to\":{\"x\":4,\"y\":62,\"z\":4},\"block\":\"air\",\"only\":\"Andesite, #logs\"},"
			+ "{\"from\":{\"x\":0,\"y\":62,\"z\":0},\"to\":{\"x\":4,\"y\":62,\"z\":4},\"keep\":true},{\"x\":1.5,\"y\":61,\"z\":2,\"block\":\"stone\"}]}")));
		assertEquals(3, plan.parts().size());
		assertEquals(new AgentAction.PlanPart(new AgentAction.IntPos(0, 60, 0), new AgentAction.IntPos(4, 62, 4), "minecraft:air", "solid", "andesite,#logs", false),
			plan.parts().get(0));
		assertEquals(null, plan.parts().get(1).block());
		assertEquals(new AgentAction.IntPos(1, 61, 2), plan.parts().get(2).to());
		assertEquals(64, plan.limit());
		AgentAction.PlanBuild job = assertInstanceOf(AgentAction.PlanBuild.class, AgentAction.parse(json("{\"type\":\"build\",\"job\":true,\"limit\":20}")));
		assertEquals(20, job.limit());
		assertInstanceOf(AgentAction.Build.class, AgentAction.parse(json("{\"type\":\"build\",\"blocks\":[{\"x\":0,\"y\":0,\"z\":0,\"block\":\"stone\"}]}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"build\",\"parts\":[{\"x\":0,\"y\":0,\"z\":0}]}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"build\",\"job\":true,\"parts\":[{\"x\":0,\"y\":0,\"z\":0,\"block\":\"air\"}]}")));
		AgentAction.Job begin = assertInstanceOf(AgentAction.Job.class, AgentAction.parse(json("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"cellar\","
			+ "\"plan\":[{\"from\":{\"x\":0,\"y\":60,\"z\":0},\"to\":{\"x\":4,\"y\":62,\"z\":4},\"block\":\"air\"}]}")));
		assertEquals(1, begin.plan().size());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"job\",\"mode\":\"review\",\"plan\":[{\"x\":0,\"y\":0,\"z\":0,\"block\":\"air\"}]}")));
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
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"find_block\",\"block\":\"oak_log\",\"radius\":600}")));

		AgentAction.CollectBlock collect = assertInstanceOf(AgentAction.CollectBlock.class,
			AgentAction.parse(json("{\"type\":\"collect_block\",\"block\":\"minecraft:oak_log\",\"count\":3}")));
		assertEquals(3, collect.count());
		assertEquals(120_000, collect.timeoutMs());
		assertEquals(null, collect.until());
		assertEquals("minecraft:flint", ((AgentAction.CollectBlock)AgentAction.parse(json("{\"type\":\"collect_block\",\"block\":\"gravel\",\"until\":\"Flint\"}"))).until());
		assertEquals("#minecraft:saplings", ((AgentAction.CollectBlock)AgentAction.parse(json("{\"type\":\"collect_block\",\"block\":\"#leaves\",\"until\":\"#saplings\"}"))).until());
		assertInstanceOf(AgentAction.Disconnect.class, AgentAction.parse(json("{\"type\":\"disconnect\"}")));
		assertInstanceOf(AgentAction.Forget.class, AgentAction.parse(json("{\"type\":\"forget\"}")));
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

	@Test
	void parsesItemUseTradeFishSmeltAndBuild() {
		AgentAction.ActivateBlock till = assertInstanceOf(AgentAction.ActivateBlock.class,
			AgentAction.parse(json("{\"type\":\"activate_block\",\"position\":{\"x\":1,\"y\":2,\"z\":3},\"item\":\"wooden_hoe\",\"face\":\"UP\"}")));
		assertEquals("minecraft:wooden_hoe", till.item());
		assertEquals("up", till.face());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"activate_block\",\"position\":{\"x\":1,\"y\":2,\"z\":3},\"face\":\"left\"}")));

		AgentAction.UseItem use = assertInstanceOf(AgentAction.UseItem.class,
			AgentAction.parse(json("{\"type\":\"use_item\",\"item\":\"bow\",\"entityId\":7,\"holdTicks\":25}")));
		assertEquals(7, use.entityId());
		assertEquals(25, use.holdTicks());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"use_item\",\"entityId\":7,\"block\":{\"x\":0,\"y\":0,\"z\":0}}")));

		AgentAction.InteractEntity shear = assertInstanceOf(AgentAction.InteractEntity.class,
			AgentAction.parse(json("{\"type\":\"interact_entity\",\"entityId\":4,\"item\":\"shears\"}")));
		assertEquals("minecraft:shears", shear.item());
		AgentAction.Trade list = assertInstanceOf(AgentAction.Trade.class, AgentAction.parse(json("{\"type\":\"trade\",\"entityId\":4}")));
		assertEquals(null, list.offer());
		assertEquals(1, list.times());
		assertEquals(3, assertInstanceOf(AgentAction.Fish.class, AgentAction.parse(json("{\"type\":\"fish\",\"count\":3}"))).count());

		AgentAction.Smelt smelt = assertInstanceOf(AgentAction.Smelt.class,
			AgentAction.parse(json("{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":3,\"wait\":false}")));
		assertEquals(null, smelt.position());
		assertEquals(false, smelt.waitForResult());

		AgentAction.Build build = assertInstanceOf(AgentAction.Build.class, AgentAction.parse(json(
			"{\"type\":\"build\",\"blocks\":[{\"x\":0,\"y\":64,\"z\":0,\"block\":\"cobblestone\"},{\"x\":1,\"y\":64,\"z\":0,\"block\":\"air\"},{\"x\":0,\"y\":64,\"z\":0,\"block\":\"oak_planks\"}]}")));
		assertEquals(2, build.blocks().size());
		assertEquals("minecraft:air", build.blocks().get(0).block());
		assertEquals("minecraft:oak_planks", build.blocks().get(1).block());
		AgentAction.Build stairs = assertInstanceOf(AgentAction.Build.class, AgentAction.parse(json(
			"{\"type\":\"build\",\"blocks\":[{\"x\":0,\"y\":64,\"z\":0,\"block\":\"Oak Stairs[facing=north, half=top]\"}]}")));
		assertEquals("minecraft:oak_stairs[facing=north,half=top]", stairs.blocks().get(0).block());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"build\",\"blocks\":[{\"x\":0,\"y\":0,\"z\":0,\"block\":\"stairs[facing]\"}]}")));
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"build\",\"blocks\":[]}")));
	}

	@Test
	void parsesBlockTagsAndLists() {
		assertEquals("#minecraft:logs", ((AgentAction.FindBlock)AgentAction.parse(json("{\"type\":\"find_block\",\"block\":\"#logs\"}"))).block());
		assertEquals("minecraft:coal_ore,#minecraft:iron_ores",
			((AgentAction.FindBlock)AgentAction.parse(json("{\"type\":\"find_block\",\"block\":\"coal_ore, #minecraft:iron_ores\"}"))).block());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"find_block\",\"block\":\"##\"}")));
	}

	@Test
	void parsesInventoryPolicyAndTidy() {
		AgentAction.InventoryPolicy policy = assertInstanceOf(AgentAction.InventoryPolicy.class, AgentAction.parse(json(
			"{\"type\":\"inventory_policy\",\"rules\":[{\"match\":\"cobblestone\",\"carry\":\"all\"}],\"tidyAt\":4,\"autoTidy\":false}")));
		assertEquals(1, policy.rules().size());
		assertEquals(4, policy.tidyAt());
		assertEquals(false, policy.autoTidy());
		assertEquals(false, policy.reset());
		AgentAction.InventoryPolicy view = assertInstanceOf(AgentAction.InventoryPolicy.class, AgentAction.parse(json("{\"type\":\"inventory_policy\"}")));
		assertEquals(null, view.rules());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"inventory_policy\",\"rules\":\"dirt\"}")));

		AgentAction.TidyInventory tidy = assertInstanceOf(AgentAction.TidyInventory.class, AgentAction.parse(json(
			"{\"type\":\"tidy_inventory\",\"chest\":{\"x\":1,\"y\":64,\"z\":2},\"keep\":[\"Oak Planks\",\"#logs\",\"@tools\"]}")));
		assertEquals(new AgentAction.IntPos(1, 64, 2), tidy.chest());
		assertEquals(java.util.List.of("oak_planks", "#logs", "@tools"), tidy.keep());
		AgentAction.TidyInventory here = assertInstanceOf(AgentAction.TidyInventory.class, AgentAction.parse(json("{\"type\":\"tidy_inventory\",\"keep\":\"dirt, sand\"}")));
		assertEquals(null, here.chest());
		assertEquals(java.util.List.of("dirt", "sand"), here.keep());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"tidy_inventory\",\"keep\":[\"bad item!\"]}")));
	}

	@Test
	void parsesPickUpAndCleanUp() {
		AgentAction.PickUpItems pick = assertInstanceOf(AgentAction.PickUpItems.class, AgentAction.parse(json(
			"{\"type\":\"pick_up_items\",\"position\":{\"x\":10.5,\"y\":64,\"z\":-3.2},\"items\":[\"Iron Pickaxe\",\"@armor\"]}")));
		assertEquals(new AgentAction.IntPos(10, 64, -4), pick.position());
		assertEquals(8, pick.radius());
		assertEquals(java.util.List.of("iron_pickaxe", "@armor"), pick.items());
		assertEquals(60_000, pick.timeoutMs());
		AgentAction.PickUpItems here = assertInstanceOf(AgentAction.PickUpItems.class, AgentAction.parse(json("{\"type\":\"pick_up_items\",\"radius\":20}")));
		assertEquals(null, here.position());
		assertEquals(java.util.List.of(), here.items());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"pick_up_items\",\"radius\":100}")));

		AgentAction.CleanUp clean = assertInstanceOf(AgentAction.CleanUp.class, AgentAction.parse(json("{\"type\":\"clean_up\"}")));
		assertEquals(32, clean.radius());
		assertThrows(IllegalArgumentException.class, () -> AgentAction.parse(json("{\"type\":\"clean_up\",\"radius\":0}")));
	}}
