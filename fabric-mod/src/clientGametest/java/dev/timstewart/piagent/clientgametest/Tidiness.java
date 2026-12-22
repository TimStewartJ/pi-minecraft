package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WallTorchBlock;

/**
 * Judging what may be dug (the survey, the agent's areas) and leaving no mess: pillars and leftovers taken away, things
 * got back after dying, worn tools, torches and beds.
 */
final class Tidiness {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Tidiness() {
	}

	/**
	 * The survey finds a plank house (its extent, storage and light) and a named cow. Once the house is protected (as
	 * the agent would, having seen it), collecting stone takes the stone outside and leaves the stone inside the house
	 * and the house itself alone; digging one of its blocks on purpose still works.
	 */
	static void surveyAndAreas(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos a = s.area.offset(5, 0, -2);
		BlockPos b = s.area.offset(9, 3, 2);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.waitForBlock(b, Blocks.OAK_PLANKS);
		BlockPos inside = s.area.offset(7, 1, 0);
		s.setBlocks(Blocks.STONE, inside);
		s.setBlocks(Blocks.CHEST, s.area.offset(6, 1, 1));
		s.setBlocks(Blocks.TORCH, s.area.offset(8, 1, 1));
		BlockPos open = s.area.offset(-4, 0, 4);
		s.setBlocks(Blocks.STONE, open);
		java.util.UUID cowId = s.spawn(EntityTypes.COW, -3, -3, null);
		s.server.runOnServer(srv -> srv.overworld().getEntity(cowId).setCustomName(Component.literal("Daisy")));
		s.waitForClientEntity("minecraft:cow");
		// a fallen tree: logs on their side, which is how one generates
		s.command("fill %d %d %d %d %d %d minecraft:oak_log[axis=x]", s.area.getX() - 9, GROUND, s.area.getZ() - 8, s.area.getX() - 5, GROUND, s.area.getZ() - 8);
		s.waitForBlock(s.area.offset(-5, 0, -8), Blocks.OAK_LOG);
		// silverfish stone, as generated in mountain rock: terrain, not a structure
		s.command("fill %d %d %d %d %d %d minecraft:infested_stone", s.area.getX() + 3, GROUND - 3, s.area.getZ() - 9, s.area.getX() + 4, GROUND - 2, s.area.getZ() - 8);

		Api.Response survey = s.api.act("{\"type\":\"survey_area\",\"radius\":16,\"height\":8}");
		Check.that(survey.ok() && survey.data().getAsJsonArray("structures").size() == 2, "survey: %s", survey.json());
		JsonObject house = null;
		JsonObject fallen = null;
		for (var element : survey.data().getAsJsonArray("structures")) {
			JsonObject structure = element.getAsJsonObject();
			if (structure.getAsJsonObject("from").get("x").getAsInt() == a.getX()) {
				house = structure;
			} else {
				fallen = structure;
			}
		}
		Check.notNull(house, "no structure where the house is: %s", survey.json());
		Check.that(fallen != null && fallen.getAsJsonArray("features").toString().contains("lying on their side"), "the logs-on-their-side fact is not reported: %s", fallen);
		JsonObject from = house.getAsJsonObject("from");
		JsonObject to = house.getAsJsonObject("to");
		Check.that(from.get("x").getAsInt() == a.getX() && to.get("x").getAsInt() == b.getX() && to.get("y").getAsInt() == b.getY(), "house extent: %s", house);
		String features = house.getAsJsonArray("features").toString();
		Check.that(features.contains("storage") && features.contains("lights"), "house features: %s", house);
		Check.that(survey.message().contains("Daisy"), "the named cow is not reported: %s", survey.message());

		// a named place is only a name: the open stone in it is still mined
		Api.Response protect = s.api.act("{\"type\":\"area_policy\",\"areas\":[{\"name\":\"house\",\"kind\":\"protect\",\"from\":%s,\"to\":%s},"
			+ "{\"name\":\"stone_spot\",\"kind\":\"place\",\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d}}]}",
			from, to, open.getX(), open.getY(), open.getZ(), open.getX(), open.getY(), open.getZ());
		Check.that(protect.ok(), "protect the house: %s", protect.json());
		JsonObject areas = s.api.get("/status").json().getAsJsonObject("areas");
		Check.that(areas.get("protect").getAsInt() == 1 && areas.get("place").getAsInt() == 1, "status areas: %s", areas);

		Api.Response mined = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":2,\"radius\":16,\"timeoutMs\":60000}");
		Check.that(mined.ok() && mined.data().get("collected").getAsInt() == 1, "collect stone around a protected house: %s", mined.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(open).isAir()), "the open stone was not mined: %s", mined.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(inside).is(Blocks.STONE)), "the stone in the house was mined");
		long walls = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS)).count());
		Check.equal("house planks", walls, 5L * 4 * 5 - 3L * 2 * 3);

		// on purpose, the agent may still take a block of it (a player asked, say)
		BlockPos wall = s.area.offset(5, 1, 0);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", wall.getX(), wall.getY(), wall.getZ());
		Check.that(dug.ok() && s.server.computeOnServer(srv -> srv.overworld().getBlockState(wall).isAir()), "deliberate dig in a protected area: %s", dug.json());
	}

	/** With a mine area named, collecting keeps to it; with "only mine in mine areas" set, also when none is named. */
	static void mineArea(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos near = s.area.offset(2, 0, 0);
		BlockPos q1 = s.area.offset(-8, 0, 3);
		BlockPos q2 = s.area.offset(-9, 0, 5);
		BlockPos q3 = s.area.offset(-10, 0, 3);
		s.setBlocks(Blocks.STONE, near, q1, q2, q3);
		Api.Response set = s.api.act("{\"type\":\"area_policy\",\"areas\":[{\"name\":\"quarry\",\"kind\":\"mine\",\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d}}]}",
			s.area.getX() - 12, GROUND - 4, s.area.getZ() + 1, s.area.getX() - 6, GROUND + 4, s.area.getZ() + 7);
		Check.that(set.ok(), "set the quarry: %s", set.json());
		Api.Response unknown = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"area\":\"garden\"}");
		Check.that(!unknown.ok() && unknown.message().contains("quarry"), "an unknown mine area: %s", unknown.json());

		Api.Response two = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":2,\"radius\":20,\"area\":\"quarry\",\"timeoutMs\":60000}");
		Check.that(two.ok() && two.data().get("collected").getAsInt() == 2, "collect in the quarry: %s", two.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(near).is(Blocks.STONE)), "the stone outside the quarry was mined");

		Api.Response only = s.api.act("{\"type\":\"area_policy\",\"areas\":[{\"name\":\"quarry\",\"kind\":\"mine\",\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d}}],\"onlyMineInMineAreas\":true}",
			s.area.getX() - 12, GROUND - 4, s.area.getZ() + 1, s.area.getX() - 6, GROUND + 4, s.area.getZ() + 7);
		Check.that(only.ok(), "only mine in mine areas: %s", only.json());
		Api.Response rest = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":3,\"radius\":20,\"timeoutMs\":60000}");
		Check.that(rest.ok() && rest.data().get("collected").getAsInt() == 1, "collect with only mine areas: %s", rest.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(near).is(Blocks.STONE)), "the stone outside the quarry was mined");
		long left = s.server.computeOnServer(srv -> java.util.stream.Stream.of(q1, q2, q3).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.STONE)).count());
		Check.equal("quarry stone left", left, 0L);
	}
	/**
	 * Pillared up away from three zombies; once they are gone (killed by the test), the bot comes back down by itself
	 * and takes the pillar away, picking the dirt up again.
	 */
	static void pillarCleanedUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 16));
		s.combatNight();
		long after = s.lastEventSeq();
		s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
		s.spawn(EntityTypes.ZOMBIE, -5, 4, null);
		s.spawn(EntityTypes.ZOMBIE, 0, -6, null);
		JsonObject ended = s.waitForGuardianEnd(after, 600);
		Check.equal("outcome", ended.get("outcome").getAsString(), "sheltered");
		BlockPos base = s.ctx.computeOnClient(mc -> mc.player.blockPosition()).below(3);
		JsonObject listed = s.api.get("/status").json().getAsJsonObject("litter");
		Check.that(listed != null && listed.getAsJsonArray("nearest").get(0).getAsJsonObject().get("distance").getAsDouble() < 5,
			"the pillar is not listed as litter: %s", listed);
		s.command("kill @e[type=minecraft:zombie]");
		s.ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() < GROUND + 0.5, 2400);
		List<String> left = s.server.computeOnServer(srv -> java.util.stream.IntStream.range(0, 3).mapToObj(base::above)
			.filter(pos -> !srv.overworld().getBlockState(pos).isAir()).map(BlockPos::toShortString).toList());
		s.ctx.waitTicks(100);
		Check.that(left.isEmpty(), "pillar blocks left standing at %s", left);
		Check.that(s.serverCount(Items.DIRT) >= 15, "dirt not picked up again: %d", s.serverCount(Items.DIRT));
		// leftovers of earlier scenarios far away stay listed; none may be left here
		JsonObject litter = s.api.get("/status").json().getAsJsonObject("litter");
		boolean near = litter != null && litter.getAsJsonArray("nearest").asList().stream().anyMatch(entry -> entry.getAsJsonObject().get("distance").getAsDouble() < 24);
		Check.that(!near, "litter still listed here: %s", litter);
	}

	/** Dies carrying things; status says where; pick_up_items there gets them back. */
	static void pickUpAfterDeath(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.COBBLESTONE, 20), new ItemStack(Items.BREAD, 3));
		// respawn a short walk away (the world spawn is far from the scenario areas)
		s.command("spawnpoint %s %d %d %d", PiAgentClientGameTests.NPC, s.area.getX() + 12, GROUND, s.area.getZ());
		s.command("kill %s", PiAgentClientGameTests.NPC);
		s.ctx.waitFor(mc -> mc.player != null && mc.player.isDeadOrDying(), 200);
		s.ctx.waitFor(mc -> mc.player != null && !mc.player.isDeadOrDying() && mc.gui.screen() == null, 400);
		s.ctx.waitTicks(20);
		JsonObject death = s.api.get("/status").json().getAsJsonObject("lastDeath");
		Check.notNull(death, "no lastDeath in the status");
		JsonObject at = death.getAsJsonObject("position");
		Check.that(Math.abs(at.get("x").getAsInt() - s.area.getX()) <= 1 && Math.abs(at.get("z").getAsInt() - s.area.getZ()) <= 1, "lastDeath is not where it died: %s", death);
		Api.Response picked = s.api.act("{\"type\":\"pick_up_items\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":120000}",
			at.get("x").getAsInt(), at.get("y").getAsInt(), at.get("z").getAsInt());
		Check.that(picked.ok(), "pick up after death: %s", picked.json());
		Check.equal("pickaxe back", s.serverCount(Items.IRON_PICKAXE), 1);
		Check.equal("cobblestone back", s.serverCount(Items.COBBLESTONE), 20);
		Check.equal("bread back", s.serverCount(Items.BREAD), 3);
	}

	/** A stone pickaxe with 5 uses left counts as worn out: collecting stone stops at once and says what tool it needs. */
	static void wornToolStops(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		ItemStack worn = new ItemStack(Items.STONE_PICKAXE);
		worn.setDamageValue(worn.getMaxDamage() - 5);
		s.giveOnly(worn);
		s.setBlocks(Blocks.STONE, s.area.offset(3, 0, 0), s.area.offset(3, 1, 0));
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":2,\"radius\":16,\"timeoutMs\":30000}");
		Check.that(!got.ok() && got.data().has("needTool"), "collect with a worn pickaxe: %s", got.json());
		Check.equal("tool needed", got.data().get("needTool").getAsString(), "pickaxe");
		Check.equal("worn tool", got.data().get("worn").getAsString(), "minecraft:stone_pickaxe");
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(s.area.offset(3, 0, 0)).is(Blocks.STONE)), "it mined anyway");
	}

	/**
	 * Digging one block with the only pickaxe down to its last use. Held, it mines the block and the drop is there, so
	 * the result must not say it dropped nothing (Dobby 2026-12-22 set out to craft a slab he already had). Not held,
	 * it is spared: the block is broken by hand and the result says nothing dropped.
	 */
	static void wornToolDropTold(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		ItemStack last = new ItemStack(Items.STONE_PICKAXE);
		last.setDamageValue(last.getMaxDamage() - 1);
		s.giveOnly(last.copy());
		BlockPos held = s.area.offset(2, 0, 0);
		s.setBlocks(Blocks.STONE_BRICK_SLAB, held);
		Check.that(s.api.act("{\"type\":\"equip_item\",\"item\":\"stone_pickaxe\",\"destination\":\"hand\",\"timeoutMs\":10000}").ok(), "hold the stone pickaxe");
		Api.Response got = dig(s, held);
		Check.that(got.ok() && !got.message().contains("dropped nothing") && !got.message().contains("by hand"), "dug with the held worn pickaxe: %s", got.json());
		Check.equal("slab picked up", s.serverCount(Items.STONE_BRICK_SLAB), 1);

		s.giveOnly(new ItemStack(Items.STICK), last.copy());
		BlockPos spared = s.area.offset(2, 0, 2);
		s.setBlocks(Blocks.STONE_BRICK_SLAB, spared);
		Check.that(s.api.act("{\"type\":\"equip_item\",\"item\":\"stick\",\"destination\":\"hand\",\"timeoutMs\":10000}").ok(), "hold the stick");
		Api.Response byHand = dig(s, spared);
		Check.that(byHand.ok() && byHand.message().contains("dropped nothing"), "dug by hand: %s", byHand.json());
		Check.equal("no slab by hand", s.serverCount(Items.STONE_BRICK_SLAB), 0);
		Check.equal("pickaxe spared", s.serverCount(Items.STONE_PICKAXE), 1);
	}

	/**
	 * A sword cuts leaves a little faster than a hand, at two uses a block: Dobby, 2026-12-22, wore his only iron sword out
	 * clearing leaves around spruces. Held or carried, it is left alone for leaves, by one dig and by a whole felling.
	 */
	static void swordSparedOnLeaves(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.STONE_AXE));
		BlockPos leaf = s.area.offset(2, 0, 0);
		s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(leaf, Blocks.SPRUCE_LEAVES.defaultBlockState()
			.setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true)));
		s.waitForBlock(leaf, Blocks.SPRUCE_LEAVES);
		Check.that(s.api.act("{\"type\":\"equip_item\",\"item\":\"iron_sword\",\"destination\":\"hand\",\"timeoutMs\":10000}").ok(), "hold the sword");
		Api.Response one = dig(s, leaf);
		Check.that(one.ok(), "dig the leaves: %s", one.json());
		Check.equal("sword wear from one leaf block", wear(s, Items.IRON_SWORD), 0);
		Gathering.tree(s, s.area.offset(4, 0, 2), Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES, 7, 1);
		Api.Response felled = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:spruce_log\",\"count\":1,\"radius\":16,\"timeoutMs\":120000}");
		Check.that(felled.ok() && s.serverCount(Items.SPRUCE_LOG) == 7, "fell the spruce: %s", felled.json());
		Check.equal("sword wear from a felling", wear(s, Items.IRON_SWORD), 0);
		Check.that(wear(s, Items.STONE_AXE) > 0, "the axe did not cut the logs");
	}

	/**
	 * What a player sees on the bar under a tool and hears when it breaks: the uses left are in the inventory, and the
	 * result of the action a pickaxe broke in says so, once (Dobby, 2026-12-22, looked for a sword and an axe that had
	 * worn out, told only that they were no longer there).
	 */
	static void toolWearTold(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		ItemStack last = new ItemStack(Items.STONE_PICKAXE);
		last.setDamageValue(last.getMaxDamage() - 1);
		s.giveOnly(last, new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BREAD, 3));
		Check.that(s.api.act("{\"type\":\"equip_item\",\"item\":\"stone_pickaxe\",\"destination\":\"hand\",\"timeoutMs\":10000}").ok(), "hold the stone pickaxe");
		for (com.google.gson.JsonElement element : s.api.post("/observe", "{\"radius\":4,\"maxBlocks\":1,\"maxEntities\":0}").json().getAsJsonArray("inventory")) {
			JsonObject item = element.getAsJsonObject();
			String name = item.get("name").getAsString();
			if (name.equals("minecraft:bread")) {
				Check.that(!item.has("usesLeft"), "bread has uses: %s", item);
			} else {
				Check.that(item.has("usesLeft") && item.get("usesLeft").getAsInt() == (name.equals("minecraft:stone_pickaxe") ? 1 : item.get("usesNew").getAsInt())
					&& item.get("usesNew").getAsInt() > 100, "uses left: %s", item);
			}
		}
		s.setBlocks(Blocks.STONE, s.area.offset(2, 0, 0), s.area.offset(2, 0, 2));
		Api.Response broke = dig(s, s.area.offset(2, 0, 0));
		Check.equal("pickaxes left", s.serverCount(Items.STONE_PICKAXE), 0);
		Check.that(broke.ok() && broke.message().contains("stone_pickaxe wore out and broke") && broke.data().has("wornOut"), "the pickaxe broke unsaid: %s", broke.json());
		Api.Response next = dig(s, s.area.offset(2, 0, 2));
		Check.that(next.ok() && !next.message().contains("wore out"), "said twice: %s", next.json());
	}

	private static int wear(PiAgentClientGameTests.Scenarios s, net.minecraft.world.item.Item item) {
		return s.server.computeOnServer(srv -> {
			var inventory = PiAgentClientGameTests.Scenarios.npc(srv).getInventory();
			for (int i = 0; i < inventory.getContainerSize(); i++) {
				if (inventory.getItem(i).is(item)) {
					return inventory.getItem(i).getDamageValue();
				}
			}
			return -1;
		});
	}
	/**
	 * Taking down a ladder tower (a post, a ladder up it and two footholds beside its top), as one build of air: Dobby,
	 * 2026-12-22, stepped off the last foothold for the ladder top beside it, went over it and fell fifteen blocks.
	 */
	static void ladderTowerCleared(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos o = s.area.offset(4, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", o.getX(), o.getY(), o.getZ(), o.getX(), o.getY() + 18, o.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:ladder[facing=east]", o.getX() + 1, o.getY(), o.getZ(), o.getX() + 1, o.getY() + 18, o.getZ());
		s.setBlocks(Blocks.SPRUCE_PLANKS, o.offset(0, 15, 1), o.offset(1, 15, 1));
		s.waitForBlock(o.offset(1, 18, 0), Blocks.LADDER);
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.DIRT, 18));
		Api.Response got = s.api.act("{\"type\":\"build\",\"timeoutMs\":240000,\"limit\":64,\"parts\":[%s,%s]}",
			air(o, o.offset(1, 18, 0)), air(o.offset(0, 15, 1), o.offset(1, 15, 1)));
		float health = s.server.computeOnServer(srv -> srv.getPlayerList().getPlayers().get(0).getHealth());
		Check.that(health >= 20, "hurt taking the tower down (health %.0f): %s", health, got.json());
		long left = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(o, o.offset(1, 18, 1)).filter(pos -> !srv.overworld().getBlockState(pos).isAir()).count());
		Check.that(got.ok() && left == 0, "%d blocks of the tower left: %s", left, got.json());
	}

	/**
	 * Taking out the foothold it stands on, fifteen up beside the top of a ladder, from a row of spots across the foothold:
	 * by the ladder's plate or clear of it, it steps onto the ladder and never past it.
	 */
	static void footholdBesideLadder(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos o = s.area.offset(4, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", o.getX(), o.getY(), o.getZ(), o.getX(), o.getY() + 14, o.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:ladder[facing=east]", o.getX() + 1, o.getY(), o.getZ(), o.getX() + 1, o.getY() + 14, o.getZ());
		s.waitForBlock(o.offset(1, 14, 0), Blocks.LADDER);
		BlockPos foothold = o.offset(1, 15, 1);
		s.giveOnly(new ItemStack(Items.STONE_AXE));
		List<String> hurt = new ArrayList<>();
		for (int hundredths = 40; hundredths <= 60; hundredths += 2) {
			s.setBlocks(Blocks.SPRUCE_PLANKS, foothold);
			s.command("effect give @a minecraft:instant_health 1 10");
			s.command("tp @a %.2f %d %.2f", foothold.getX() + hundredths / 100.0, foothold.getY() + 1, foothold.getZ() + 0.3);
			s.ctx.waitTicks(15);
			Api.Response got = s.api.act("{\"type\":\"build\",\"timeoutMs\":60000,\"limit\":64,\"parts\":[%s]}", air(foothold, foothold));
			float health = s.server.computeOnServer(srv -> srv.getPlayerList().getPlayers().get(0).getHealth());
			if (!got.ok() || health < 20) {
				hurt.add("0.%d (health %.0f, %s)".formatted(hundredths, health, got.message().replaceAll("^.*?(fell \\d+ blocks|stopped[^(]*).*$", "$1")));
			}
		}
		Check.equal("starts across the foothold it was hurt from", hurt, List.of());
	}

	/**
	 * Along a walkway one wide, fifteen up, onto a ladder at its end and down it, from each side the ladder's top can be
	 * come at (along the wall it hangs on, both ways, and straight at the wall): never over it and down past it.
	 */
	static void ladderFromWalkway(PiAgentClientGameTests.Scenarios s) {
		int[][] ways = {{0, 1}, {0, -1}, {1, 0}};
		for (int[] way : ways) {
			s.goToArea();
			BlockPos o = s.area.offset(0, 0, 0);
			s.command("fill %d %d %d %d %d %d minecraft:air", o.getX() - 8, o.getY(), o.getZ() - 8, o.getX() + 8, o.getY() + 18, o.getZ() + 8);
			// a wall one wide with a ladder on its east side, from the ground up to the walkway's floor
			s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", o.getX(), o.getY(), o.getZ(), o.getX(), o.getY() + 14, o.getZ());
			s.command("fill %d %d %d %d %d %d minecraft:ladder[facing=east]", o.getX() + 1, o.getY(), o.getZ(), o.getX() + 1, o.getY() + 14, o.getZ());
			BlockPos near = o.offset(1 + way[0], 14, way[1]);
			BlockPos far = o.offset(1 + 7 * way[0], 14, 7 * way[1]);
			s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", near.getX(), near.getY(), near.getZ(), far.getX(), far.getY(), far.getZ());
			s.waitForBlock(far, Blocks.SPRUCE_PLANKS);
			s.waitForBlock(o.offset(1, 14, 0), Blocks.LADDER);
			s.command("tp @a %.1f %d %.1f", far.getX() + 0.5, far.getY() + 1, far.getZ() + 0.5);
			s.ctx.waitTicks(20);
			Api.Response got = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":2,\"timeoutMs\":40000}", o.getX() + 1, o.getY(), o.getZ());
			float health = s.server.computeOnServer(srv -> srv.getPlayerList().getPlayers().get(0).getHealth());
			Check.that(got.ok() && health >= 20, "down the ladder from the walkway %d,%d (health %.0f): %s", way[0], way[1], health, got.json());
		}
		s.command("fill %d %d %d %d %d %d minecraft:air", s.area.getX() - 8, s.area.getY(), s.area.getZ() - 8, s.area.getX() + 8, s.area.getY() + 18, s.area.getZ() + 8);
	}

	/**
	 * Up a ladder to a spot on it and there it stays, as a player holding sneak does, while nothing moves it and while it
	 * breaks and places a block from it (Dobby, 2026-12-22: up twelve blocks to light a roof, and by the next call back at
	 * the bottom); told to go down, it goes down.
	 */
	static void ladderHoldsStill(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos o = s.area.offset(0, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:air", o.getX() - 4, o.getY(), o.getZ() - 4, o.getX() + 4, o.getY() + 14, o.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", o.getX(), o.getY(), o.getZ(), o.getX(), o.getY() + 11, o.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:ladder[facing=east]", o.getX() + 1, o.getY(), o.getZ(), o.getX() + 1, o.getY() + 11, o.getZ());
		// what it breaks and puts back from up there: beside the wall, at eye height
		BlockPos dirt = o.offset(0, 10, 1);
		s.command("setblock %d %d %d minecraft:dirt", dirt.getX(), dirt.getY(), dirt.getZ());
		s.waitForBlock(dirt, Blocks.DIRT);
		s.waitForBlock(o.offset(1, 11, 0), Blocks.LADDER);
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 4));
		s.command("tp @a %.1f %d %.1f", o.getX() + 3.5, o.getY(), o.getZ() + 0.5);
		s.ctx.waitTicks(20);
		Api.Response up = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":0.5,\"timeoutMs\":30000}", o.getX() + 1, o.getY() + 9, o.getZ());
		Check.that(up.ok(), "up the ladder: %s", up.json());
		double[] at = new double[4];
		at[0] = height(s);
		s.ctx.waitTicks(100);
		at[1] = height(s);
		Check.that(at[0] >= o.getY() + 8.5 && at[0] - at[1] < 0.6, "it slid down the ladder from %.1f to %.1f with nothing moving it", at[0] - o.getY(), at[1] - o.getY());
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"pickup\":false,\"timeoutMs\":20000}", dirt.getX(), dirt.getY(), dirt.getZ());
		at[2] = height(s);
		Api.Response placed = s.api.act("{\"type\":\"place_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"cobblestone\",\"timeoutMs\":20000}", dirt.getX(), dirt.getY(), dirt.getZ());
		s.ctx.waitTicks(40);
		at[3] = height(s);
		Check.that(dug.ok() && placed.ok() && at[1] - at[2] < 0.6 && at[2] - at[3] < 0.6, "breaking and placing from the ladder, heights %.1f %.1f %.1f: %s %s",
			at[1] - o.getY(), at[2] - o.getY(), at[3] - o.getY(), dug.json(), placed.json());
		Api.Response down = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":30000}", o.getX() + 3, o.getY(), o.getZ());
		float health = s.server.computeOnServer(srv -> srv.getPlayerList().getPlayers().get(0).getHealth());
		Check.that(down.ok() && height(s) < o.getY() + 1 && health >= 20, "down the ladder again (health %.0f): %s", health, down.json());
		s.command("fill %d %d %d %d %d %d minecraft:air", o.getX() - 4, o.getY(), o.getZ() - 4, o.getX() + 4, o.getY() + 14, o.getZ() + 4);
	}

	private static double height(PiAgentClientGameTests.Scenarios s) {
		return s.server.computeOnServer(srv -> srv.getPlayerList().getPlayers().get(0).getY());
	}
	private static String air(BlockPos from, BlockPos to) {
		return "{\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d},\"block\":\"air\"}".formatted(
			from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ());
	}

	private static Api.Response dig(PiAgentClientGameTests.Scenarios s, BlockPos pos) {
		return s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"pickup\":true,\"timeoutMs\":30000}", pos.getX(), pos.getY(), pos.getZ());
	}

	/** In a dark stone room (no sky, no light), mining with torches carried puts torches down. */
	static void torchWhileMining(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = darkStoneRoom(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.TORCH, 8));
		s.setBlocks(Blocks.COAL_ORE, c.offset(3, 0, 3), c.offset(-3, 0, 3), c.offset(-3, 0, -3));
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"coal_ore\",\"count\":3,\"radius\":8,\"timeoutMs\":60000}");
		Check.that(got.ok(), "mine coal in the dark: %s", got.json());
		int torches = s.serverCount(Items.TORCH);
		Check.that(torches < 8, "no torch was put down (still %d)", torches);
		long placed = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-3, 0, -3), c.offset(3, 2, 3))
			.filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.TORCH)).count());
		Check.that(placed >= 1, "no torch in the room");
		clearDarkStoneRoom(s, c);
	}

	/**
	 * A way dug through rock by a build's clearing (not mining), deeper than it reaches from where it starts: the build
	 * digs on along the way it opens, and where the dug way is dark the torch habit puts carried torches down in it.
	 */
	static void torchWhileDiggingAWay(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = darkStoneRoom(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.TORCH, 8));
		Api.Response built = s.api.act("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[%s]}", tunnel(c));
		Check.that(built.ok() && built.data().get("cleared").getAsInt() >= 2 * TUNNEL, "dig the way: %s", built.json());
		long lit = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(4, 0, 0), c.offset(4 + TUNNEL - 1, 1, 0))
			.filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.TORCH)).count());
		Check.that(lit >= 1, "no torch in the dug way (torches carried: %d)", s.serverCount(Items.TORCH));
		long solid = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(4, 0, 0), c.offset(4 + TUNNEL - 1, 1, 0))
			.filter(pos -> !srv.overworld().getBlockState(pos).isAir() && !srv.overworld().getBlockState(pos).is(Blocks.TORCH)).count());
		Check.equal("spots of the way still not clear", solid, 0L);
		clearDarkStoneRoom(s, c);
	}

	/**
	 * A room dug into dark rock by a job (its plan worked by build job:true): the torch habit lights the dug room, a
	 * torch standing in a dug spot counts as dug (not cleared again and again), and every spot of the plan gets done.
	 */
	static void torchWhileJobDigs(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = darkStoneRoom(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.TORCH, 8));
		BlockPos from = c.offset(4, 0, -1);
		BlockPos to = c.offset(4 + TUNNEL - 1, 1, 1);
		String plan = "[{\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d},\"block\":\"air\"}]".formatted(
			from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"dark-room\",\"plan\":%s}", plan).ok(), "begin the job");
		try {
			int left = -1;
			long started = System.currentTimeMillis();
			for (int call = 0; call < 3 && left != 0; call++) {
				Api.Response built = s.api.act("{\"type\":\"build\",\"job\":true,\"timeoutMs\":150000}");
				PiAgentClientGameTests.LOG.info("torch-while-job-digs call {}: {}", call + 1, built.message());
				Check.that(built.ok(), "work the job: %s", built.json());
				left = built.data().getAsJsonObject("progress").get("left").getAsInt();
			}
			Check.equal("spots left", left, 0);
			long seconds = (System.currentTimeMillis() - started) / 1000;
			Check.that(seconds < 150, "the job took %d s (a torch dug out and put back over and over?)", seconds);
			long lit = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(from, to)
				.filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.TORCH)).count());
			Check.that(lit >= 1, "no torch in the dug room (torches carried: %d)", s.serverCount(Items.TORCH));
			long solid = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(from, to)
				.filter(pos -> !srv.overworld().getBlockState(pos).isAir() && !srv.overworld().getBlockState(pos).is(Blocks.TORCH)).count());
			Check.equal("spots of the room still not dug", solid, 0L);
		} finally {
			s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
		}
		clearDarkStoneRoom(s, c);
	}

	/**
	 * The survey's dark floor: the closed room and a way dug out of it (habit off, so it stays dark) are counted as dark
	 * by day, the dug part as where it dug; a closed plank shed outside counts its dark floor under cover and on its roof.
	 */
	static void surveyDarkFloor(PiAgentClientGameTests.Scenarios s) {
		// the shed first, so the room's light refresh covers its roof too
		s.goToArea();
		BlockPos a = s.area.offset(-12, 0, -2);
		BlockPos b = s.area.offset(-8, 3, 2);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.waitForBlock(b, Blocks.OAK_PLANKS);
		// a doorway in its west wall: sky light comes in through it, yet the floor inside is still under cover
		s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), a.getY() + 1, a.getZ() + 2, a.getX(), a.getY() + 2, a.getZ() + 2);
		BlockPos c = darkStoneRoom(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.TORCH, 8));
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"torches\":false}").ok(), "habit off");
		try {
			Api.Response built = s.api.act("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[%s]}", tunnel(c));
			Check.that(built.ok(), "dig the way: %s", built.json());
			Check.equal("torches carried", s.serverCount(Items.TORCH), 8);
			// back in the room, so the shed is well within the survey
			s.goToArea();
			s.ctx.waitTicks(20);
			Api.Response survey = s.api.act("{\"type\":\"survey_area\",\"radius\":20,\"height\":6}");
			Check.that(survey.ok(), "survey: %s", survey.json());
			JsonObject dark = survey.data().getAsJsonObject("darkness");
			// the room's 7x7 floor and the way's floor (the habit is off: nothing lights them)
			Check.that(dark.get("darkByDay").getAsInt() >= 49 + TUNNEL - 2, "dark floor by day: %s", dark);
			Check.that(dark.get("darkByDayWhereYouDug").getAsInt() >= TUNNEL - 1, "dark floor where it dug: %s", dark);
			Check.that(!dark.getAsJsonArray("darkByDayAround").isEmpty(), "groups: %s", dark);
			// each group names a real spot of dark floor: room to stand, firm below
			for (var element : dark.getAsJsonArray("darkByDayAround")) {
				JsonObject around = element.getAsJsonObject().getAsJsonObject("around");
				BlockPos spot = new BlockPos(around.get("x").getAsInt(), around.get("y").getAsInt(), around.get("z").getAsInt());
				boolean floor = s.server.computeOnServer(srv -> srv.overworld().getBlockState(spot).isAir() && srv.overworld().getBlockState(spot.above()).isAir()
					&& srv.overworld().getBlockState(spot.below()).isSolidRender());
				Check.that(floor, "group spot %s is not open floor: %s", spot.toShortString(), dark);
			}
			Check.that(survey.message().contains("dark floor spots daylight hardly reaches") && survey.message().contains("where you dug"), "summary: %s", survey.message());
			JsonObject shed = null;
			for (var element : survey.data().getAsJsonArray("structures")) {
				if (element.getAsJsonObject().getAsJsonObject("from").get("x").getAsInt() == a.getX()) {
					shed = element.getAsJsonObject();
				}
			}
			Check.notNull(shed, "no structure where the shed is: %s", survey.json());
			JsonObject floor = shed.getAsJsonObject("darkFloorSpots");
			// inside: a 3x3 floor and the doorway under cover; on the roof: 5x5 open above
			Check.that(floor != null && floor.get("underCover").getAsInt() == 10 && floor.get("openAbove").getAsInt() == 25, "the shed's dark floor: %s", shed);
			// and where they are: the roof is one group of 25 around its middle, the inside another
			String roof = "%d %d %d (25; %d..%d %d %d..%d)".formatted(a.getX() + 2, b.getY() + 1, a.getZ() + 2, a.getX(), b.getX(), b.getY() + 1, a.getZ(), b.getZ());
			Check.that(floor.getAsJsonArray("openAboveAt").size() == 1 && floor.getAsJsonArray("openAboveAt").get(0).getAsString().equals(roof), "where the roof is dark (%s): %s", roof, floor);
			Check.that(floor.getAsJsonArray("underCoverAt").size() == 1 && floor.getAsJsonArray("underCoverAt").get(0).getAsString().contains("(10; "), "where it is dark inside: %s", floor);
			Check.that(survey.message().contains("25 open above at [" + roof + "]"), "the roof in the summary: %s", survey.message());
			// a torch on one corner of the roof: none of it is dark any more, but the far corner's 6 spots have light 6 to 8,
			// where a patrol can still appear
			s.setBlocks(Blocks.TORCH, a.offset(0, 4, 0));
			BlockPos far = b.above();
			s.ctx.waitFor(mc -> mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, far) == 6, 1200);
			Api.Response lit = s.api.act("{\"type\":\"survey_area\",\"radius\":20,\"height\":6}");
			JsonObject after = null;
			for (var element : lit.data().getAsJsonArray("structures")) {
				if (element.getAsJsonObject().getAsJsonObject("from").get("x").getAsInt() == a.getX()) {
					after = element.getAsJsonObject().getAsJsonObject("darkFloorSpots");
				}
			}
			Check.that(after != null && after.get("openAbove").getAsInt() == 0 && !after.has("openAboveAt") && after.get("openAboveLight1To8").getAsInt() == 6
				&& after.getAsJsonArray("openAboveLight1To8At").size() == 1, "the roof with a torch on one corner: %s", lit.json());
			Check.that(lit.message().contains("open above with block light 1 to 8: 6 at ["), "the dim roof in the summary: %s", lit.message());
			// lower-half slabs over the roof: nothing can appear on them (no full top), nor in the space they fill, lit or not
			// (live, Dobby 12-22: 209 of the castle's "dim roof spots" were its slab roof, and he went to light it)
			s.command("fill %d %d %d %d %d %d minecraft:cobblestone_slab[type=bottom] replace minecraft:air", a.getX(), b.getY() + 1, a.getZ(), b.getX(), b.getY() + 1, b.getZ());
			s.waitForBlock(b.above(), Blocks.COBBLESTONE_SLAB);
			for (Block corner : new Block[] {Blocks.TORCH, Blocks.COBBLESTONE_SLAB}) {
				s.setBlocks(corner, a.offset(0, 4, 0));
				s.ctx.waitFor(mc -> mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, far) == (corner == Blocks.TORCH ? 6 : 0), 1200);
				Api.Response slabs = s.api.act("{\"type\":\"survey_area\",\"radius\":20,\"height\":6}");
				JsonObject under = null;
				for (var element : slabs.data().getAsJsonArray("structures")) {
					if (element.getAsJsonObject().getAsJsonObject("from").get("x").getAsInt() == a.getX()) {
						under = element.getAsJsonObject().getAsJsonObject("darkFloorSpots");
					}
				}
				// (the torch's light falls in through the doorway: then no spot is left at all; without it the floor inside is dark)
				boolean inside = under != null && under.get("underCover").getAsInt() == 10;
				Check.that(inside == (corner != Blocks.TORCH) && (under == null || under.get("openAbove").getAsInt() == 0 && under.get("openAboveLight1To8").getAsInt() == 0),
					"the roof under slabs, %s on its corner: %s", corner, slabs.json());
			}
			s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), b.getY() + 1, a.getZ(), b.getX(), b.getY() + 1, b.getZ());
			s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		} finally {
			s.api.act("{\"type\":\"reflex_policy\",\"torches\":true}");
		}
		clearDarkStoneRoom(s, c);
	}

	/** Deeper than it reaches from the room: the build digs on along the way it opens. */
	private static final int TUNNEL = 9;

	/** A way two high east out of the room: through its wall and on into solid rock beyond it. */
	private static String tunnel(BlockPos c) {
		List<String> blocks = new ArrayList<>();
		for (int i = 0; i < TUNNEL; i++) {
			for (int y = 0; y < 2; y++) {
				blocks.add("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"air\"}".formatted(c.getX() + 4 + i, GROUND + y, c.getZ()));
			}
		}
		return String.join(",", blocks);
	}

	/**
	 * A closed stone room around the test area (no sky light, no block light) with solid rock east of it, the bot inside
	 * on a floor the client sees as dark. Returns the room's middle.
	 */
	private static BlockPos darkStoneRoom(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos c = s.area;
		// a closed stone room: no sky light, no block light; and rock to dig into east of it
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() + 5, GROUND - 1, c.getZ() - 2, c.getX() + 4 + TUNNEL + 2, GROUND + 3, c.getZ() + 2);
		s.command("fill %d %d %d %d %d %d minecraft:stone hollow", c.getX() - 4, GROUND - 1, c.getZ() - 4, c.getX() + 4, GROUND + 3, c.getZ() + 4);
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(4, 3, 4)).is(Blocks.STONE) && mc.level.getBlockState(c.offset(4 + TUNNEL + 2, 3, 2)).is(Blocks.STONE), 1200);
		s.goToArea();
		waitForDarkOnClient(s, () -> s.goToArea());
		return c;
	}

	/**
	 * Waits until the client sees no sky light where the bot stands (a roof put up by command), going far away and back
	 * ({@code back}) if its light map keeps the sky.
	 */
	private static void waitForDarkOnClient(PiAgentClientGameTests.Scenarios s, Runnable back) {
		BlockPos c = s.area;
		// the client's light engine catches up with the new roof over a few ticks
		java.util.function.Predicate<net.minecraft.client.Minecraft> dark = mc -> mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, mc.player.blockPosition()) == 0;
		try {
			s.ctx.waitFor(dark, 200);
		} catch (AssertionError stale) {
			// the client's light map sometimes keeps the sky over a roof put up by command (the server's is right):
			// going far away and back gets the chunks, and their light, sent afresh
			BlockPos away = c.offset(2000, 0, 0);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), away.getX() + 0.5, GROUND, away.getZ() + 0.5, java.util.Set.of(), 0, 0, true));
			s.ctx.waitFor(mc -> mc.player.getX() > away.getX(), 200);
			s.ctx.waitTicks(100);
			back.run();
		}
		try {
			s.ctx.waitFor(dark, 1200);
		} catch (AssertionError e) {
			String client = s.ctx.computeOnClient(mc -> mc.player.blockPosition().toShortString() + " sky " + mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, mc.player.blockPosition())
				+ " roof " + mc.level.getBlockState(mc.player.blockPosition().atY(GROUND + 3)) + " canSeeSky " + mc.level.canSeeSky(mc.player.blockPosition()));
			String server = s.server.computeOnServer(srv -> {
				net.minecraft.server.level.ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				return npc.blockPosition().toShortString() + " sky " + srv.overworld().getBrightness(net.minecraft.world.level.LightLayer.SKY, npc.blockPosition());
			});
			throw new AssertionError("the room is not dark on the client: client " + client + "; server " + server, e);
		}
	}

	private static void clearDarkStoneRoom(PiAgentClientGameTests.Scenarios s, BlockPos c) {
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 4, GROUND, c.getZ() - 4, c.getX() + 4 + TUNNEL + 2, GROUND + 3, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 4, GROUND - 1, c.getZ() - 4, c.getX() + 4 + TUNNEL + 2, GROUND - 1, c.getZ() + 4);
	}

	/**
	 * A closed L-shaped tunnel two high whose legs cross 8-block lines in x and z is one group of dark floor, with every
	 * spot of its floor and its extent (live, Dobby 11-17: fixed 8-block cells split one dark room into neighbouring
	 * groups, and a bigger room further off was left out of the four listed).
	 */
	static void surveyDarkGroups(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		// the corner sits 4 blocks short of an 8-block line in x and z, so each leg crosses one
		int x0 = (s.area.getX() & ~7) + 4;
		int z0 = (s.area.getZ() & ~7) + 4;
		int legX = 10;
		int legZ = 7;
		BlockPos corner = new BlockPos(x0, GROUND, z0);
		BlockPos endX = corner.offset(legX - 1, 0, 0);
		BlockPos endZ = corner.offset(0, 0, legZ - 1);
		s.command("fill %d %d %d %d %d %d minecraft:stone", x0 - 1, GROUND - 1, z0 - 1, endX.getX() + 1, GROUND + 2, endZ.getZ() + 1);
		s.command("fill %d %d %d %d %d %d minecraft:air", x0, GROUND, z0, endX.getX(), GROUND + 1, z0);
		s.command("fill %d %d %d %d %d %d minecraft:air", x0, GROUND, z0, x0, GROUND + 1, endZ.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(endX).isAir() && mc.level.getBlockState(endZ.above()).isAir()
			&& mc.level.getBlockState(endX.offset(1, 2, 1)).is(Blocks.STONE), 1200);
		Runnable in = () -> {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), corner.getX() + 0.5, GROUND, corner.getZ() + 0.5, java.util.Set.of(), 0, 0, true));
			s.ctx.waitFor(mc -> mc.player.blockPosition().equals(corner), 200);
		};
		in.run();
		try {
			waitForDarkOnClient(s, in);
			s.ctx.waitTicks(20);
			Api.Response survey = s.api.act("{\"type\":\"survey_area\",\"radius\":14,\"height\":4}");
			Check.that(survey.ok(), "survey: %s", survey.json());
			JsonObject dark = survey.data().getAsJsonObject("darkness");
			List<JsonObject> inTunnel = new ArrayList<>();
			for (var element : dark.getAsJsonArray("darkByDayAround")) {
				JsonObject around = element.getAsJsonObject().getAsJsonObject("around");
				int x = around.get("x").getAsInt();
				int z = around.get("z").getAsInt();
				if (x >= x0 && x <= endX.getX() && z >= z0 && z <= endZ.getZ() && around.get("y").getAsInt() == GROUND) {
					inTunnel.add(element.getAsJsonObject());
				}
			}
			Check.that(inTunnel.size() == 1, "the tunnel is not one group: %s", dark);
			JsonObject group = inTunnel.get(0);
			Check.equal("the group's spots", group.get("spots").getAsInt(), legX + legZ - 1);
			JsonObject from = group.getAsJsonObject("from");
			JsonObject to = group.getAsJsonObject("to");
			Check.that(from.get("x").getAsInt() == x0 && from.get("z").getAsInt() == z0 && to.get("x").getAsInt() == endX.getX() && to.get("z").getAsInt() == endZ.getZ(),
				"the group's extent: %s", group);
			String extent = x0 + ".." + endX.getX() + " " + GROUND + " " + z0 + ".." + endZ.getZ();
			Check.that(survey.message().contains("(" + (legX + legZ - 1) + "; " + extent + ")"), "summary: %s", survey.message());
		} finally {
			s.command("fill %d %d %d %d %d %d minecraft:air", x0 - 1, GROUND, z0 - 1, endX.getX() + 1, GROUND + 2, endZ.getZ() + 1);
			s.command("fill %d %d %d %d %d %d minecraft:grass_block", x0 - 1, GROUND - 1, z0 - 1, endX.getX() + 1, GROUND - 1, endZ.getZ() + 1);
			s.goToArea();
		}
	}

	/**
	 * Standing on a foothold it put down over the shaft into a flooded cave: clean_up takes it away from solid ground
	 * beside it rather than digging it out from under its feet and falling into the water, and leaves the dirt that
	 * fell down the shaft where it is.
	 */
	static void cleanUpOverFloodedShaft(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		Hazards.floodedCave(s);
		BlockPos plug = s.area.offset(0, 10, 0);
		s.setBlocks(Blocks.DIRT, plug);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), plug.getX() + 0.5, plug.getY() + 1, plug.getZ() + 0.5, java.util.Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.player.blockPosition().equals(plug.above()) && mc.level.getBlockState(plug).is(Blocks.DIRT), 200);
		s.ctx.runOnClient(mc -> {
			try {
				java.lang.reflect.Method get = Class.forName("dev.timstewart.piagent.client.PiAgentClient").getDeclaredMethod("litter");
				get.setAccessible(true);
				Object litter = get.invoke(null);
				java.lang.reflect.Method add = litter.getClass().getDeclaredMethod("add", net.minecraft.client.multiplayer.ClientLevel.class, BlockPos.class,
					net.minecraft.world.level.block.Block.class, String.class);
				add.setAccessible(true);
				add.invoke(litter, mc.level, plug, Blocks.DIRT, "pathfinding foothold");
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		});
		int deaths = s.deaths();
		Api.Response cleaned = s.api.act("{\"type\":\"clean_up\",\"radius\":8,\"timeoutMs\":40000}");
		Check.that(cleaned.ok(), "clean up the foothold: %s", cleaned.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(plug).isAir()), "the foothold is still there");
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(y > plug.getY() + 0.5, "fell down the shaft: y %.2f", y);
		Check.equal("deaths", s.deaths(), deaths);
		Hazards.clearFloodedCave(s);
	}

	/** A torch on the floor and one on a wall; a bed put down and taken back up. */
	static void torchAndBed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.TORCH, 4), new ItemStack(Items.BED.pick(net.minecraft.world.item.DyeColor.RED)));
		BlockPos floor = s.area.offset(2, 0, 2);
		s.placeAndCheck(floor, Blocks.TORCH);
		// against a wall with nothing under it: a wall torch
		BlockPos wall = s.area.offset(-3, 1, 0);
		s.setBlocks(Blocks.STONE, wall);
		BlockPos side = wall.east();
		Api.Response onWall = s.place(side, "torch");
		Check.that(onWall.ok(), "torch on a wall: %s", onWall.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(side).getBlock() instanceof WallTorchBlock), "no wall torch at %s", side);

		BlockPos bed = s.area.offset(0, 0, 4);
		Api.Response placed = s.place(bed, "red_bed");
		Check.that(placed.ok(), "place a bed: %s", placed.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(bed).is(Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED))), "no bed at %s", bed);
		Api.Response taken = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", bed.getX(), bed.getY(), bed.getZ());
		Check.that(taken.ok(), "take the bed back: %s", taken.json());
		Check.equal("bed carried again", s.serverCount(Items.BED.pick(net.minecraft.world.item.DyeColor.RED)), 1);
	}

	/**
	 * A bed by day says why not (the game's own words); after dark the NPC lies down, the status says it is asleep and
	 * dark, and a walk gets it out of bed first.
	 */
	static void sleepInBed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		// within arm's reach but not within the game's 3 blocks for getting into a bed: the body walks closer first
		BlockPos foot = s.area.offset(5, 0, 0);
		BlockPos head = foot.east();
		s.command("setblock %d %d %d minecraft:red_bed[facing=east,part=foot]", foot.getX(), foot.getY(), foot.getZ());
		s.command("setblock %d %d %d minecraft:red_bed[facing=east,part=head]", head.getX(), head.getY(), head.getZ());
		s.waitForBlock(head, Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED));
		s.command("time set 1000");
		s.ctx.waitFor(mc -> mc.level.isBrightOutside(), 100);
		JsonObject day = s.api.get("/status").json().getAsJsonObject("time");
		Check.that(day != null && !day.get("dark").getAsBoolean(), "status time by day: %s", day);

		String bed = "{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}".formatted(foot.getX(), foot.getY(), foot.getZ());
		Api.Response refused = s.api.act(bed);
		Check.that(!refused.ok() && refused.message().contains("did not lie down") && !refused.message().contains("no reason"), "a bed by day: %s", refused.json());
		// the time, to know when to come back (benches: beds tried again and again at dusk, time 11864 to 12376)
		Check.that(refused.message().contains("(it is not dark yet: time 1") && refused.message().contains(" of 24000; in clear weather it gets dark at 12542, about "),
			"a bed by day says the time: %s", refused.json());
		// and how long that is, at the game's tick rate (the tests run faster than 20 a second)
		java.util.regex.Matcher wait = java.util.regex.Pattern.compile("time (\\d+) of 24000;.* about (\\d+) s from now\\)").matcher(refused.message());
		float rate = s.ctx.computeOnClient(mc -> mc.level.tickRateManager().tickrate());
		Check.that(wait.find() && Math.abs(Long.parseLong(wait.group(2)) - (12542 - Long.parseLong(wait.group(1))) / rate) <= 1,
			"a bed by day says the wait in seconds (rate %s): %s", rate, refused.json());

		s.command("time set 13000");
		s.ctx.waitFor(mc -> mc.level.isDarkOutside(), 100);
		Check.that(s.api.get("/status").json().getAsJsonObject("time").get("dark").getAsBoolean(), "status time after dark: %s", s.api.get("/status").json());
		long beforeSleep = s.lastEventSeq();
		Api.Response slept = s.api.act(bed);
		Check.that(slept.ok() && slept.message().contains("asleep"), "a bed after dark: %s", slept.json());
		// alone on the server, the bot is all it takes: the server says so, in the result and as an event
		Check.that(slept.message().contains("enough players are asleep for the night to pass"), "the server's word on sleeping: %s", slept.json());
		JsonObject notice = s.findEvent(beforeSleep, "sleep_status");
		Check.that(notice != null && notice.get("enough").getAsBoolean() && notice.get("active").getAsInt() == 1, "sleep_status event: %s", notice);
		Check.that(s.api.get("/status").json().get("sleeping").getAsBoolean(), "status says asleep: %s", s.api.get("/status").json());

		Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":20000}", s.area.getX() - 3, GROUND, s.area.getZ());
		Check.that(walked.ok(), "walk away from the bed: %s", walked.json());
		Check.that(!s.api.get("/status").json().get("sleeping").getAsBoolean(), "still asleep after walking: %s", s.api.get("/status").json());

		// a server where sleeping never skips the night says nothing; the result says that too
		s.command("gamerule players_sleeping_percentage 101");
		s.command("time set 13000");
		s.ctx.waitFor(mc -> mc.level.isDarkOutside(), 100);
		try {
			Api.Response never = s.api.act(bed);
			Check.that(never.ok() && never.message().contains("sleeping never skips the night"), "a bed where sleep never skips the night: %s", never.json());
			Check.that(s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":20000}", s.area.getX() - 3, GROUND, s.area.getZ()).ok(), "walk away again");
		} finally {
			s.command("gamerule players_sleeping_percentage 100");
		}
		s.command("time set 1000");
		s.setBlocks(Blocks.AIR, head, foot);
	}

	/**
	 * The bed it slept in is its respawn point: the status says where; digging it up says in the dig's result that it
	 * would now come back to life at the world spawn, and a bed it slept in that someone else breaks is told as an event.
	 */
	static void spawnBedGone(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos foot = s.area.offset(2, 0, 0);
		BlockPos head = foot.east();
		BlockPos foot2 = s.area.offset(-3, 0, 3);
		BlockPos head2 = foot2.east();
		try {
			sleepIn(s, foot, head);
			JsonObject bed = Check.notNull(s.api.get("/status").json().getAsJsonObject("spawnBed"), "no spawnBed in the status: %s", s.api.get("/status").json());
			Check.that(at(bed.getAsJsonObject("position"), head) && bed.get("slept").getAsBoolean() && !bed.has("gone"), "spawnBed: %s", bed);
			long beforeDig = s.lastEventSeq();
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":30000}", foot.getX(), foot.getY(), foot.getZ());
			Check.that(dug.ok() && dug.message().contains("the bed you last slept in (%d %d %d) is gone: if you die you come back to life at the world spawn".formatted(head.getX(), head.getY(), head.getZ())),
				"digging up the bed it slept in: %s", dug.json());
			Check.that(s.api.get("/status").json().getAsJsonObject("spawnBed").get("gone").getAsBoolean(), "spawnBed after digging it up: %s", s.api.get("/status").json());
			Check.that(s.findEvent(beforeDig, "spawn_bed_gone") == null, "told twice: %s", s.findEvent(beforeDig, "spawn_bed_gone"));

			// another bed slept in, broken by something else: an event says so
			sleepIn(s, foot2, head2);
			long before = s.lastEventSeq();
			s.setBlocks(Blocks.AIR, head2, foot2);
			JsonObject gone = null;
			for (int i = 0; i < 40 && gone == null; i++) {
				gone = s.findEvent(before, "spawn_bed_gone");
				s.ctx.waitTicks(5);
			}
			Check.that(gone != null && at(gone.getAsJsonObject("position"), head2) && !gone.has("byYou") && gone.has("worldSpawn"), "spawn_bed_gone event: %s", gone);

			// a bed still standing after a trip to the Nether and back is not gone (it was told gone on arrival, the
			// chunk read as loaded before its blocks came: nether-from-scratch, 2026-11-14)
			sleepIn(s, foot, head);
			long trip = s.lastEventSeq();
			s.command("execute in minecraft:the_nether run tp @p 0 120 0");
			s.ctx.waitFor(mc -> mc.level != null && mc.level.dimension() == net.minecraft.world.level.Level.NETHER, 200);
			s.ctx.waitTicks(40);
			s.command("execute in minecraft:overworld run tp @p %d %d %d".formatted(head.getX(), head.getY(), head.getZ() + 3));
			s.ctx.waitFor(mc -> mc.level != null && mc.level.dimension() == net.minecraft.world.level.Level.OVERWORLD, 200);
			s.ctx.waitTicks(200);
			Check.that(s.findEvent(trip, "spawn_bed_gone") == null, "bed told gone after the trip: %s", s.findEvent(trip, "spawn_bed_gone"));
			JsonObject after = s.api.get("/status").json().getAsJsonObject("spawnBed");
			Check.that(after != null && !after.has("gone"), "spawnBed after the trip: %s", after);

			// a bed left 200 blocks behind, out of the client's view, and come back to is not gone (dobby 11-15..17: 25 of 25
			// told gone were false, each as the body walked 60-150 blocks off; it slept there again and died back there)
			long away = s.lastEventSeq();
			farAndBack(s, head, null);
			Check.that(s.findEvent(away, "spawn_bed_gone") == null, "bed told gone after going 200 blocks off: %s", s.findEvent(away, "spawn_bed_gone"));
			JsonObject back = s.api.get("/status").json().getAsJsonObject("spawnBed");
			Check.that(back != null && !back.has("gone"), "spawnBed after going 200 blocks off: %s", back);

			// broken by something else while near: told
			long near = s.lastEventSeq();
			s.setBlocks(Blocks.AIR, head, foot);
			JsonObject broken = waitForEvent(s, near, "spawn_bed_gone");
			Check.that(broken != null && at(broken.getAsJsonObject("position"), head), "spawn_bed_gone for a bed broken nearby: %s", broken);

			// broken while it was out of view: told once it is back in view and plainly not there
			sleepIn(s, foot, head);
			long unseen = s.lastEventSeq();
			farAndBack(s, head, () -> s.server.runOnServer(srv -> {
				srv.overworld().setBlock(head, Blocks.AIR.defaultBlockState(), 2 | 16);
				srv.overworld().setBlock(foot, Blocks.AIR.defaultBlockState(), 2 | 16);
			}));
			JsonObject found = waitForEvent(s, unseen, "spawn_bed_gone");
			Check.that(found != null && at(found.getAsJsonObject("position"), head), "spawn_bed_gone for a bed broken while out of view, once back: %s", found);
		} finally {
			// back by the beds first: a block of a chunk the client does not hold reads as void air, not air
			s.goToArea();
			s.command("time set 1000");
			s.setBlocks(Blocks.AIR, head, foot, head2, foot2);
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/**
	 * The harness's forget between benchmark runs: after a fight, a dig in a job, a night in a bed, a hurt and a player
	 * seen, the client remembers none of it (no last fight, no changes or job, no respawn bed, no sighting; the saved
	 * ledger, job and litter list are empty), while its settings stay, and it acts and keeps its ledger as before.
	 */
	static void forget(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.WOODEN_SWORD), new ItemStack(Items.IRON_SHOVEL));
		BlockPos hole = s.area.offset(3, -1, -3);
		BlockPos foot = s.area.offset(-3, 0, 3);
		BlockPos head = foot.east();
		BlockPos later = s.area.offset(-3, -1, -3);
		try {
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":5}").ok(), "a reflex setting");
			Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"before\"}").ok(), "begin a job");
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", hole.getX(), hole.getY(), hole.getZ());
			Check.that(dug.ok(), "dig: %s", dug.json());

			s.combatNight();
			long after = s.lastEventSeq();
			java.util.UUID zombie = s.spawn(EntityTypes.ZOMBIE, 7, 1, null);
			JsonObject ended = s.waitForGuardianEnd(after, 1200);
			Check.that(!s.alive(zombie) && ended.get("outcome").getAsString().equals("won"), "the fight: %s", ended);

			sleepIn(s, foot, head);
			float health = s.npcHealth();
			s.command("damage %s 2 minecraft:cactus", PiAgentClientGameTests.NPC);
			s.ctx.waitFor(mc -> mc.player.getHealth() < health, 100);

			s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", s.area.getX() + 6.5, GROUND, s.area.getZ() + 0.5));
			s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
			s.ctx.waitTicks(5);
			s.server.runOnServer(srv -> FakePlayers.remove(srv, "Buddy"));
			s.ctx.waitFor(mc -> mc.level.players().stream().noneMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);

			JsonObject before = s.api.get("/status").json();
			Check.that(before.getAsJsonObject("guardian").has("last"), "a last fight before: %s", before.get("guardian"));
			Check.that(before.has("spawnBed") && before.has("changes"), "a bed and changes before: %s", before);

			Api.Response forgot = s.api.act("{\"type\":\"forget\"}");
			Check.that(forgot.ok(), "forget: %s", forgot.json());
			JsonObject data = forgot.data();
			Check.that(data.get("changes").getAsInt() >= 1 && data.get("lastFight").getAsBoolean() && data.get("spawnBed").getAsBoolean()
				&& data.get("sightings").getAsInt() >= 1 && data.get("hurts").getAsInt() >= 1, "what it forgot: %s", forgot.json());

			JsonObject status = s.api.get("/status").json();
			JsonObject guardian = status.getAsJsonObject("guardian");
			Check.that(!guardian.has("last"), "no last fight after forget: %s", guardian);
			Check.that(guardian.getAsJsonObject("limits").get("fleeAtHealth").getAsInt() == 5, "the reflex setting stays: %s", guardian);
			Check.that(!status.has("changes") && !status.has("spawnBed") && !status.has("litter"), "nothing remembered in the status: %s", status);
			Api.Response changes = s.api.act("{\"type\":\"changes\"}");
			Check.that(changes.ok() && changes.data().get("spots").getAsInt() == 0, "no changes listed: %s", changes.json());
			Api.Response review = s.api.act("{\"type\":\"job\",\"mode\":\"review\"}");
			Check.that(review.ok() && review.data().get("job").getAsString().equals("none"), "no job: %s", review.json());
			Api.Response unseen = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Buddy\"}");
			Check.that(!unseen.ok() && unseen.message().contains("has not been seen"), "no sighting: %s", unseen.json());
			java.nio.file.Path config = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
			for (String[] saved : new String[][] {{"pi-agent-changes.json", "[]"}, {"pi-agent-litter.json", "[]"}, {"pi-agent-job.json", "{}"}}) {
				String text = java.nio.file.Files.readString(config.resolve(saved[0])).trim();
				Check.equal(saved[0], text, saved[1]);
			}

			// it acts as before, and what it changes from now on is in the ledger
			Api.Response dugAgain = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", later.getX(), later.getY(), later.getZ());
			Check.that(dugAgain.ok(), "dig after forget: %s", dugAgain.json());
			s.ctx.waitTicks(10);
			Api.Response now = s.api.act("{\"type\":\"changes\"}");
			Check.that(now.ok() && now.data().get("spots").getAsInt() == 1, "the new dig in the ledger: %s", now.json());
		} catch (java.io.IOException e) {
			throw new AssertionError("could not read the saved files", e);
		} finally {
			s.server.runOnServer(srv -> FakePlayers.remove(srv, "Buddy"));
			s.command("time set 1000");
			s.setBlocks(Blocks.AIR, head, foot);
			s.setBlocks(Blocks.GRASS_BLOCK, hole, later);
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/** Puts a bed down, lies in it after dark, and gets up again by walking off. */
	private static void sleepIn(PiAgentClientGameTests.Scenarios s, BlockPos foot, BlockPos head) {
		s.command("setblock %d %d %d minecraft:red_bed[facing=east,part=foot]", foot.getX(), foot.getY(), foot.getZ());
		s.command("setblock %d %d %d minecraft:red_bed[facing=east,part=head]", head.getX(), head.getY(), head.getZ());
		s.waitForBlock(head, Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED));
		s.command("time set 13000");
		s.ctx.waitFor(mc -> mc.level.isDarkOutside(), 100);
		Api.Response slept = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", foot.getX(), foot.getY(), foot.getZ());
		Check.that(slept.ok() && slept.message().contains("asleep"), "sleep in the bed at %s: %s", foot, slept.json());
		Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":20000}", s.area.getX(), GROUND, s.area.getZ() - 2);
		Check.that(walked.ok(), "walk away from the bed: %s", walked.json());
	}

	/**
	 * Goes 200 blocks east of {@code bed}, out of the client's view (it drops the bed's chunk), runs {@code whileAway}
	 * there, waits 200 ticks (nothing is told about a bed out of view), and comes back beside it until its chunk is in again.
	 */
	private static void farAndBack(PiAgentClientGameTests.Scenarios s, BlockPos bed, Runnable whileAway) {
		long before = s.lastEventSeq();
		s.command("tp @p %d %d %d", bed.getX() + 200, GROUND, bed.getZ());
		s.ctx.waitFor(mc -> !mc.level.getChunkSource().hasChunk(bed.getX() >> 4, bed.getZ() >> 4), 600);
		if (whileAway != null) {
			whileAway.run();
		}
		s.ctx.waitTicks(200);
		Check.that(s.findEvent(before, "spawn_bed_gone") == null, "a bed out of view told gone: %s", s.findEvent(before, "spawn_bed_gone"));
		s.command("tp @p %d %d %d", bed.getX(), GROUND, bed.getZ() + 3);
		s.ctx.waitFor(mc -> mc.level.getChunkSource().hasChunk(bed.getX() >> 4, bed.getZ() >> 4) && mc.player.blockPosition().distManhattan(bed.offset(0, 0, 3)) <= 1, 600);
		s.ctx.waitTicks(200);
	}

	private static JsonObject waitForEvent(PiAgentClientGameTests.Scenarios s, long after, String type) {
		JsonObject event = null;
		for (int i = 0; i < 40 && event == null; i++) {
			event = s.findEvent(after, type);
			s.ctx.waitTicks(5);
		}
		return event;
	}

	private static boolean at(JsonObject position, BlockPos pos) {
		return position != null && position.get("x").getAsInt() == pos.getX() && position.get("y").getAsInt() == pos.getY() && position.get("z").getAsInt() == pos.getZ();
	}
}
