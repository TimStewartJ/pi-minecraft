package dev.timstewart.piagent.clientgametest;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Digging and felling trees without leaving a mess: drops picked up, whole trees taken, scaffolding removed. */
final class Gathering {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Gathering() {
	}

	/** Talking and looking things up while walking: answered at once, and the walk carries on. */
	static void chatMidAction(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos far = s.area.offset(30, 0, 0);
		var walk = s.api.actLater("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}", far.getX(), far.getY(), far.getZ());
		s.ctx.waitTicks(10);
		Check.that(s.api.act("{\"type\":\"chat\",\"message\":\"on my way\"}").ok(), "chat while walking");
		Check.that(s.api.act("{\"type\":\"find_block\",\"block\":\"minecraft:grass_block\",\"radius\":8}").ok(), "find_block while walking");
		Api.Response walked = s.api.await(walk);
		Check.that(walked.ok(), "the walk did not carry on: %s", walked.json());
	}

	/** go_to_player for a player out of sight: walks to where they were last seen and says so. */
	static void goToLastSeen(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		double bx = s.area.getX() + 12.5;
		double bz = s.area.getZ() + 0.5;
		s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", bx, GROUND, bz));
		s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
		s.ctx.waitTicks(5);
		// far beyond what the client loads
		s.server.runOnServer(srv -> srv.getPlayerList().getPlayerByName("Buddy").teleportTo(srv.overworld(), bx + 400, GROUND, bz, java.util.Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.level.players().stream().noneMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
		Api.Response went = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Buddy\",\"timeoutMs\":30000}");
		Check.that(!went.ok() && went.message().contains("went to where they were last seen"), "go to a player out of sight: %s", went.json());
		double distance = s.ctx.computeOnClient(mc -> Math.hypot(mc.player.getX() - bx, mc.player.getZ() - bz));
		Check.that(distance <= 3.5, "ended %.1f blocks from where Buddy was last seen", distance);
		Api.Response nobody = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Nobody\"}");
		Check.that(!nobody.ok() && nobody.message().contains("has not been seen"), "go to a player never seen: %s", nobody.json());
	}

	/** Boxed in by leaves (a tree canopy): walking out breaks leaves, as a player would, and nothing else. */
	static void walkOutOfLeaves(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		java.util.List<BlockPos> leaves = new java.util.ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = 0; dy <= 2; dy++) {
					if ((dx != 0 || dz != 0 || dy == 2)) {
						leaves.add(s.area.offset(dx, dy, dz));
					}
				}
			}
		}
		BlockState leaf = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
		s.server.runOnServer(srv -> leaves.forEach(pos -> srv.overworld().setBlockAndUpdate(pos, leaf)));
		leaves.forEach(pos -> s.waitForBlock(pos, Blocks.OAK_LEAVES));
		List<BlockPos> wall = s.buildWall(5);
		Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":60000}",
			s.area.getX() + 9, GROUND, s.area.getZ());
		Check.that(walked.ok(), "walk out of the leaves: %s", walked.json());
		s.checkWallIntact(wall);
	}

	/** A recipe the recipe book has not unlocked (a chest): crafted by hand, each plank clicked into the 3x3 grid. */
	static void craftByHand(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.command("recipe take %s minecraft:chest", PiAgentClientGameTests.NPC);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 10));
		s.ctx.waitTicks(10);
		BlockPos tableAt = s.area.offset(3, 0, 1);
		s.setBlocks(Blocks.CRAFTING_TABLE, tableAt);
		Api.Response chest = s.api.act("{\"type\":\"craft_item\",\"item\":\"chest\"}");
		Check.that(chest.ok() && chest.data().get("byHand").getAsBoolean() && chest.data().get("usedCraftingTable").getAsBoolean(), "craft a chest by hand: %s", chest.json());
		Check.equal("chests on the server", s.serverCount(Items.CHEST), 1);
		Check.equal("planks left", s.serverCount(Items.OAK_PLANKS), 2);
		Api.Response another = s.api.act("{\"type\":\"craft_item\",\"item\":\"chest\"}");
		Check.that(!another.ok() && another.message().contains("missing ingredients"), "a second chest from 2 planks: %s", another.json());
	}

	/** collect_block on ore counts what mining it yields (coal), not the ore block. */
	static void collectOre(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		s.setBlocks(Blocks.COAL_ORE, s.area.offset(4, 0, 0), s.area.offset(4, 1, 0), s.area.offset(5, 0, 1));
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:coal_ore\",\"count\":3,\"radius\":16,\"timeoutMs\":60000}");
		Check.that(got.ok() && got.data().get("collected").getAsInt() == 3 && got.data().get("item").getAsString().equals("minecraft:coal"),
			"collect coal ore: %s", got.json());
		Check.equal("coal carried", s.serverCount(Items.COAL), 3);
	}

	/**
	 * Iron ore buried nine blocks under the stone hill the bot stands on, right below its feet, and another six down a few
	 * steps away. A player digs down to each by a stair, never a shaft straight down that it cannot walk back up (Dobby
	 * 11-13: collect_block left it at the bottom of a 1x1 shaft nine deep, and it dug a stair out by hand). collect_block
	 * takes each ore, and afterwards the bot walks, without digging, back up to where it began.
	 */
	static void collectBelowWalkBack(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		BlockPos c = s.area.offset(2, 0, 0);
		s.fill(Blocks.STONE, c.offset(-9, 0, -9), c.offset(9, 9, 9));
		BlockPos below = c.offset(0, 1, 0);
		BlockPos aside = c.offset(-5, 4, 4);
		s.setBlocks(Blocks.IRON_ORE, below, aside);
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.BREAD, 8));
		BlockPos top = c.offset(0, 9, 0);
		for (BlockPos ore : List.of(below, aside)) {
			s.standOn(top);
			Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"iron_ore\",\"count\":1,\"radius\":16,\"positions\":[%s],\"timeoutMs\":180000}",
				PiAgentClientGameTests.Scenarios.posJson(ore));
			PiAgentClientGameTests.LOG.info("collect-below-walk-back: {}", got.json());
			Check.that(got.ok() && got.data().get("collected").getAsInt() == 1 && s.serverAir(ore), "collect the buried ore at %s: %s", ore.subtract(c).toShortString(), got.json());
			Api.Response back = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":60000}", PiAgentClientGameTests.Scenarios.posJson(top.above()));
			Check.that(back.ok(), "walk back up to where it began (collect: %s): %s", got.message(), back.json());
		}
		s.fill(Blocks.AIR, c.offset(-9, 0, -9), c.offset(9, 9, 9));
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * Iron ore nine blocks into rock from the end of a tunnel (a stair behind leads up into the open), the pickaxe on the
	 * hotbar nearly worn out and two fresh ones further in the pockets (the shape of Dobby 11-14 #1596: "no way there" for
	 * every ore, and #1654: timed out with none). Baritone digs with hotbar tools only and passes over worn ones, so it
	 * reckoned the stone dug by hand and found no way; a fresh pickaxe goes on the hotbar first, and every ore is collected.
	 */
	static void collectOreWornPickaxe(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(26);
		BlockPos c = s.area;
		s.fill(Blocks.STONE, c.offset(-14, 0, -8), c.offset(16, 12, 8));
		BlockPos feet = c.offset(0, 3, 0);
		s.fill(Blocks.AIR, feet, feet.offset(4, 1, 0));
		for (int k = 1; k <= 9; k++) {
			s.fill(Blocks.AIR, feet.offset(4 + k, k, 0), feet.offset(4 + k, k + 2, 0));
		}
		List<BlockPos> ore = new java.util.ArrayList<>(List.of(feet.offset(-9, 0, -4)));
		for (int dy = -1; dy >= -2; dy--) {
			for (int dx = -9; dx >= -10; dx--) {
				for (int dz = -4; dz >= -5; dz--) {
					ore.add(feet.offset(dx, dy, dz));
				}
			}
		}
		s.setBlocks(Blocks.IRON_ORE, ore.toArray(BlockPos[]::new));
		s.command("kill @e[type=minecraft:item]");
		s.standOn(feet.below());
		s.server.runOnServer(srv -> {
			var inventory = PiAgentClientGameTests.Scenarios.npc(srv).getInventory();
			inventory.clearContent();
			inventory.setItem(0, new ItemStack(Items.BREAD, 8));
			inventory.setItem(4, new ItemStack(Items.DIRT, 64));
			inventory.setItem(5, new ItemStack(Items.IRON_SWORD));
			inventory.setItem(6, new ItemStack(Items.COBBLESTONE, 34));
			ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
			worn.setDamageValue(worn.getMaxDamage() - 8);
			inventory.setItem(8, worn);
			inventory.setItem(10, new ItemStack(Items.IRON_PICKAXE));
			inventory.setItem(11, new ItemStack(Items.IRON_PICKAXE));
		});
		s.ctx.waitFor(mc -> mc.player.getInventory().getItem(11).is(Items.IRON_PICKAXE) && mc.player.getInventory().getItem(8).isDamaged(), 100);
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"iron_ore\",\"count\":9,\"radius\":32,\"positions\":[%s],\"timeoutMs\":120000}",
			String.join(",", ore.stream().map(PiAgentClientGameTests.Scenarios::posJson).toList()));
		PiAgentClientGameTests.LOG.info("collect-ore-worn-pickaxe: {}", got.json());
		Check.that(got.ok() && got.data().get("collected").getAsInt() == 9, "collect the ore through rock with the hotbar pickaxe worn: %s", got.json());
		Check.equal("pickaxes still carried", s.serverCount(Items.IRON_PICKAXE), 3);
		// a drop it says it could not get to still lies there (one picked up later, walking on, is not lost)
		int lying = itemsNear(s, ore.get(0), 6, Items.RAW_IRON);
		int lost = got.data().has("brokeWithoutPickingUp") ? got.data().get("brokeWithoutPickingUp").getAsInt() : 0;
		Check.that(lost <= lying && !(lost == 0 && got.message().contains("could not get to")), "says %d drops were left, with %d raw iron lying near the ore: %s", lost, lying, got.json());
		s.fill(Blocks.AIR, c.offset(-14, 0, -8), c.offset(16, 12, 8));
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * Iron ore in the top of a stone block with a shaft under it seven deep: its drop falls down the shaft, out of walking
	 * reach, and is left lying there (the result says so). Then the same again with more iron ore at the bottom of the
	 * shaft, after it in the list: digging down to that one, the bot picks up the drop it had left on the way, so the
	 * result does not count it as one it could not get to (it said so in a test run that collected all 9 of 9).
	 */
	static void collectLostDropPickedUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		BlockPos c = s.area;
		s.fill(Blocks.STONE, c.offset(-6, 0, -6), c.offset(6, 8, 6));
		BlockPos left = c.offset(-3, 8, 0);
		s.fill(Blocks.AIR, c.offset(-3, 1, 0), c.offset(-3, 7, 0));
		s.setBlocks(Blocks.IRON_ORE, left);
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.BREAD, 8));
		s.standOn(c.offset(0, 8, 0));
		Api.Response once = s.api.act("{\"type\":\"collect_block\",\"block\":\"iron_ore\",\"count\":1,\"radius\":16,\"positions\":[%s],\"timeoutMs\":60000}",
			PiAgentClientGameTests.Scenarios.posJson(left));
		PiAgentClientGameTests.LOG.info("collect-lost-drop-picked-up left: {}", once.json());
		int lying = itemsNear(s, left, 8, Items.RAW_IRON);
		// (now and then it catches the drop as it pops up, before it falls: then nothing is left and none is said to be)
		int lost = once.data().has("brokeWithoutPickingUp") ? once.data().get("brokeWithoutPickingUp").getAsInt() : 0;
		Check.that(lost == lying && once.message().contains("could not get to") == (lying > 0) && lost + once.data().get("collected").getAsInt() == 1,
			"the drop down the shaft is not said to be left (%d lying): %s", lying, once.json());

		s.command("kill @e[type=minecraft:item]");
		BlockPos top = c.offset(3, 8, 0);
		BlockPos bottom = c.offset(3, 1, 0);
		s.fill(Blocks.AIR, c.offset(3, 2, 0), c.offset(3, 7, 0));
		s.setBlocks(Blocks.IRON_ORE, top, bottom);
		s.standOn(c.offset(0, 8, 0));
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"iron_ore\",\"count\":2,\"radius\":16,\"positions\":[%s,%s],\"timeoutMs\":120000}",
			PiAgentClientGameTests.Scenarios.posJson(top), PiAgentClientGameTests.Scenarios.posJson(bottom));
		PiAgentClientGameTests.LOG.info("collect-lost-drop-picked-up: {}", got.json());
		lying = itemsNear(s, bottom, 8, Items.RAW_IRON);
		Check.that(got.ok() && got.data().get("collected").getAsInt() == 2 && lying == 0, "collect both ores (%d raw iron lying): %s", lying, got.json());
		Check.that(!got.data().has("brokeWithoutPickingUp") && !got.message().contains("could not get to"), "a drop it picked up is said to be left: %s", got.json());
		s.fill(Blocks.AIR, c.offset(-6, 0, -6), c.offset(6, 8, 6));
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * Shut in by stone: walking alone says there is no way and breaks nothing; allowed to dig, it digs its way out. Shut
	 * in by planks the agent protects, it breaks none of them even allowed to dig, and says so.
	 */
	static void digOutWhenAllowed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 8));
		List<BlockPos> stone = box(s.area);
		s.setBlocks(Blocks.STONE, stone.toArray(BlockPos[]::new));
		Api.Response walk = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":30000}",
			s.area.getX() + 8, GROUND, s.area.getZ());
		Check.that(!walk.ok() && walk.message().contains("dig: true"), "walking out of a stone box without digging: %s", walk.json());
		Check.equal("stone broken without dig", s.server.computeOnServer(srv -> stone.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(Blocks.STONE)).count()), 0L);
		Api.Response out = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":90000,\"dig\":true}",
			s.area.getX() + 8, GROUND, s.area.getZ());
		Check.that(out.ok(), "dig out of a stone box: %s", out.json());

		s.goToArea();
		// a building: walls, roof and a floor, which the agent protects
		List<BlockPos> planks = new java.util.ArrayList<>(box(s.area));
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				planks.add(s.area.offset(dx, -1, dz));
			}
		}
		s.server.runOnServer(srv -> stone.forEach(pos -> srv.overworld().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState())));
		s.setBlocks(Blocks.OAK_PLANKS, planks.toArray(BlockPos[]::new));
		Api.Response protect = s.api.act("{\"type\":\"area_policy\",\"areas\":[{\"name\":\"hut\",\"kind\":\"protect\",\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d}}]}",
			s.area.getX() - 1, GROUND - 1, s.area.getZ() - 1, s.area.getX() + 1, GROUND + 2, s.area.getZ() + 1);
		Check.that(protect.ok(), "protect the hut: %s", protect.json());
		Api.Response stuck = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":60000,\"dig\":true}",
			s.area.getX() + 8, GROUND, s.area.getZ());
		java.util.List<String> changed = s.server.computeOnServer(srv -> planks.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS))
			.map(pos -> pos.subtract(s.area).toShortString() + "=" + srv.overworld().getBlockState(pos).getBlock()).toList());
		Check.that(changed.isEmpty(), "protected planks broken or replaced: %s (move: %s)", changed, stuck.json());
		Check.that(!stuck.ok() && stuck.message().contains("protected"), "got out of a protected plank box, or did not say why: %s", stuck.json());
	}

	/** Walls two high around a spot and a roof over it. */
	private static List<BlockPos> box(BlockPos at) {
		List<BlockPos> blocks = new java.util.ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = 0; dy <= 2; dy++) {
					if (dx != 0 || dz != 0 || dy == 2) {
						blocks.add(at.offset(dx, dy, dz));
					}
				}
			}
		}
		return blocks;
	}

	/** dig_block picks up what the block dropped (unless told not to). */
	static void digPicksUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		BlockPos block = s.area.offset(3, 1, 1);
		s.setBlocks(Blocks.DIRT, block);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", block.getX(), block.getY(), block.getZ());
		Check.that(dug.ok() && dug.data().has("pickedUp") && dug.data().get("pickedUp").getAsBoolean(), "dig and pick up: %s", dug.json());
		Check.equal("dirt carried after digging", s.serverCount(Items.DIRT), 1);
		Check.equal("dirt items left lying", itemsNear(s, block, 6, Items.DIRT), 0);

		BlockPos other = s.area.offset(-3, 1, 0);
		s.setBlocks(Blocks.DIRT, other);
		Api.Response left = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"pickup\":false}", other.getX(), other.getY(), other.getZ());
		Check.that(left.ok() && !left.data().has("pickedUp"), "dig without picking up: %s", left.json());
	}

	/** One request for one log takes the whole oak (no floating top), picks the logs up and plants a sapling there. */
	static void fellOak(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.OAK_SAPLING, 2));
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, 2);
			tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:oak_log\",\"count\":1,\"radius\":16,\"timeoutMs\":120000}");
			Check.that(collected.ok() && collected.data().get("trees").getAsInt() == 1, "fell the oak: %s", collected.json());
			Check.equal("oak logs left standing", logsLeft(s, base, 5, Blocks.OAK_LOG), 0);
			Check.equal("oak logs carried", s.serverCount(Items.OAK_LOG), 5);
			Check.equal("oak logs left lying", itemsNear(s, base, 12, Items.OAK_LOG), 0);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(base).is(Blocks.OAK_SAPLING)), "no sapling planted where the oak stood: %s", collected.json());
		});
	}

	/**
	 * Blocks broken by hand that a tool kind not carried breaks faster are a fact in the result, as the build worker says
	 * it (benches: 81% of logs and planks broken with no axe carried): an oak felled with only a pickaxe, a plank dug
	 * with it; with an axe carried, or a dirt block (well under a second by hand), nothing is said.
	 */
	static void handBreaking(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, 2);
			tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5);
			Api.Response felled = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:oak_log\",\"count\":1,\"radius\":16,\"timeoutMs\":120000}");
			Check.that(felled.ok() && felled.data().has("brokenByHand"), "fell the oak by hand: %s", felled.json());
			com.google.gson.JsonObject byHand = felled.data().getAsJsonObject("brokenByHand");
			Check.equal("logs broken by hand", byHand.get("count").getAsInt(), 5);
			Check.equal("seconds each", byHand.get("secondsEach").getAsInt(), 3);
			Check.that(felled.message().contains("broke 5 by hand, about 3 s each (oak_log; an axe breaks them faster)"), "felled: %s", felled.message());
		});
		BlockPos plank = s.area.offset(-3, 1, 1);
		s.setBlocks(Blocks.OAK_PLANKS, plank);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", plank.getX(), plank.getY(), plank.getZ());
		Check.that(dug.ok() && dug.message().contains("broke 1 by hand, about 3 s (oak_planks; an axe breaks it faster)"), "plank by hand: %s", dug.json());
		BlockPos dirt = s.area.offset(-3, 1, -1);
		s.setBlocks(Blocks.DIRT, dirt);
		Api.Response quick = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", dirt.getX(), dirt.getY(), dirt.getZ());
		Check.that(quick.ok() && !quick.data().has("brokenByHand"), "dirt by hand is quick: %s", quick.json());
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.WOODEN_AXE));
		s.setBlocks(Blocks.OAK_PLANKS, plank);
		Api.Response axed = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", plank.getX(), plank.getY(), plank.getZ());
		Check.that(axed.ok() && !axed.data().has("brokenByHand") && !axed.message().contains("by hand"), "plank with an axe: %s", axed.json());
		s.giveOnly();
	}

	/**
	 * A dig that runs out of time says how far it got and how long breaking takes at that speed (benches: obsidian dug
	 * where the water had made it, "timed out after 30000 ms" and nothing more).
	 */
	static void digTimeoutSaysWhy(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos block = s.area.offset(2, 0, 0);
		s.setBlocks(Blocks.OBSIDIAN, block);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":4000}", block.getX(), block.getY(), block.getZ());
		Check.that(!dug.ok() && dug.message().startsWith("timed out after 4000 ms breaking obsidian at " + block.toShortString() + ": with a bare hand it takes about 250 s"),
			"dig out of time: %s", dug.json());
		s.setBlocks(Blocks.AIR, block);
	}

	/** A birch too tall to reach from the ground: pillar up the trunk's spot with dirt, then take the pillar down. */
	static void fellTallBirch(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 16));
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, -2);
			int height = 11;
			tree(s, base, Blocks.BIRCH_LOG, Blocks.BIRCH_LEAVES, height);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:birch_log\",\"count\":2,\"radius\":16,\"timeoutMs\":180000}");
			Check.that(collected.ok() && !collected.data().has("leftOutOfReach"), "fell the tall birch: %s", collected.json());
			Check.equal("birch logs left standing", logsLeft(s, base, height, Blocks.BIRCH_LOG), 0);
			Check.equal("birch logs carried", s.serverCount(Items.BIRCH_LOG), height);
			int scaffold = s.server.computeOnServer(srv -> {
				int found = 0;
				for (int dy = 0; dy <= height; dy++) {
					if (srv.overworld().getBlockState(base.above(dy)).is(Blocks.DIRT)) {
						found++;
					}
				}
				return found;
			});
			Check.equal("pillar blocks left in the trunk's spot", scaffold, 0);
			Check.equal("dirt carried afterwards (the pillar came back)", s.serverCount(Items.DIRT), 16);
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
		});
	}

	/** Felling an oak on a forest floor of leaf litter: the litter is walked over and left alone, not hoovered up. */
	static void fellOakOnLitter(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.DIRT, 16));
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, 2);
			List<BlockPos> litter = new java.util.ArrayList<>();
			for (int dx = -5; dx <= 9; dx++) {
				for (int dz = -5; dz <= 8; dz++) {
					BlockPos pos = s.area.offset(dx, 0, dz);
					if (!pos.equals(base) && !(dx == 0 && dz == 0)) {
						litter.add(pos);
					}
				}
			}
			s.server.runOnServer(srv -> litter.forEach(pos -> srv.overworld().setBlockAndUpdate(pos, Blocks.LEAF_LITTER.defaultBlockState()
				.setValue(((net.minecraft.world.level.block.LeafLitterBlock)Blocks.LEAF_LITTER).getSegmentAmountProperty(), 4))));
			s.waitForBlock(litter.get(0), Blocks.LEAF_LITTER);
			tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"#logs\",\"count\":3,\"radius\":16,\"timeoutMs\":120000}");
			Check.that(collected.ok(), "fell the oak: %s", collected.json());
			int carried = s.serverCount(Items.LEAF_LITTER);
			long left = s.server.computeOnServer(srv -> litter.stream().filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.LEAF_LITTER)).count());
			Check.that(carried == 0, "picked up %d leaf litter (%d of %d litter blocks left): %s", carried, left, litter.size(), collected.json());
		});
	}
	/**
	 * A tall spruce on a rise one block above the ground the NPC stands on, near enough that its lowest logs are in reach
	 * from there, and nothing carried (no axe, nothing to climb on but the logs it cuts): it gets onto the trunk's spot, climbs and takes
	 * the whole tree, leaving no log hanging, and comes back down with every log.
	 */
	static void fellTreeOnRise(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		s.giveOnly();
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(2, 1, 2);
			s.fill(Blocks.DIRT, base.offset(-1, -1, -1), base.offset(1, -1, 1));
			int height = 10;
			tree(s, base, Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES, height);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:spruce_log\",\"count\":2,\"radius\":16,\"timeoutMs\":180000}");
			Check.that(collected.ok() && !collected.data().has("leftOutOfReach"), "fell the spruce on the rise: %s", collected.json());
			Check.equal("spruce logs left standing", logsLeft(s, base, height + 1, Blocks.SPRUCE_LOG), 0);
			Check.equal("spruce logs carried", s.serverCount(Items.SPRUCE_LOG), height);
			Check.equal("spruce logs left lying", itemsNear(s, base, 12, Items.SPRUCE_LOG), 0);
		});
	}

	/**
	 * collect_block with until: gravel broken until a flint is carried (gravel drops flint only now and then), and
	 * whatever each broken block dropped, gravel or flint, picked up.
	 */
	static void collectUntil(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		// 64 gravel: the chance that none of them gives flint is about 1 in 800
		BlockPos from = s.area.offset(2, -1, -4);
		BlockPos to = s.area.offset(9, -1, 3);
		s.fill(Blocks.GRAVEL, from, to);
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"gravel\",\"until\":\"flint\",\"count\":1,\"radius\":16,\"timeoutMs\":240000}");
		Check.that(got.ok() && got.data().get("item").getAsString().equals("minecraft:flint") && got.data().get("collected").getAsInt() >= 1,
			"gravel until a flint: %s", got.json());
		int flint = s.serverCount(Items.FLINT);
		int gravel = s.serverCount(Items.GRAVEL);
		long broken = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(from, to).filter(pos -> !srv.overworld().getBlockState(pos).is(Blocks.GRAVEL)).count());
		Check.that(flint >= 1, "no flint carried: %s", got.json());
		Check.equal("gravel and flint carried, one for each gravel broken", (long)(flint + gravel), broken);
		Check.equal("gravel left lying", itemsNear(s, s.area.offset(5, 0, 0), 14, Items.GRAVEL), 0);
		Check.equal("flint left lying", itemsNear(s, s.area.offset(5, 0, 0), 14, Items.FLINT), 0);
		Api.Response unknown = s.api.act("{\"type\":\"collect_block\",\"block\":\"gravel\",\"until\":\"not_an_item\"}");
		Check.that(!unknown.ok() && unknown.message().contains("until"), "until an unknown item: %s", unknown.json());
	}

	/**
	 * Coal ore on the edge of a stone ledge two blocks high, broken from the ground: its coal lands on top of the ledge,
	 * where no walkable path goes, and collect_block breaks a way up to it rather than leaving it lying.
	 */
	static void collectFetchesDrops(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		s.fill(Blocks.STONE, s.area.offset(3, 0, -1), s.area.offset(5, 1, 1));
		BlockPos ore = s.area.offset(3, 2, 0);
		s.setBlocks(Blocks.COAL_ORE, ore);
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"coal_ore\",\"positions\":[%s],\"timeoutMs\":60000}",
			PiAgentClientGameTests.Scenarios.posJson(ore));
		Check.that(got.ok() && got.data().get("collected").getAsInt() == 1 && !got.data().has("brokeWithoutPickingUp"), "collect the coal on the ledge: %s", got.json());
		Check.equal("coal carried", s.serverCount(Items.COAL), 1);
		Check.equal("coal left lying", itemsNear(s, ore, 8, Items.COAL), 0);
	}

	/** A tree of fixed shape: a trunk and a canopy of natural (decaying, not player-placed) leaves. */
	static void tree(PiAgentClientGameTests.Scenarios s, BlockPos base, Block log, Block leaves, int height) {
		int top = base.getY() + height - 1;
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			BlockState leaf = leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 1);
			for (int y = base.getY(); y <= top; y++) {
				level.setBlockAndUpdate(new BlockPos(base.getX(), y, base.getZ()), log.defaultBlockState());
			}
			for (int y = top - 2; y <= top + 1; y++) {
				int r = y >= top ? 1 : 2;
				for (int dx = -r; dx <= r; dx++) {
					for (int dz = -r; dz <= r; dz++) {
						boolean corner = Math.abs(dx) == r && Math.abs(dz) == r;
						BlockPos pos = new BlockPos(base.getX() + dx, y, base.getZ() + dz);
						if ((corner && (r == 2 || y == top + 1)) || !level.getBlockState(pos).isAir()) {
							continue;
						}
						level.setBlockAndUpdate(pos, leaf);
					}
				}
			}
		});
		s.waitForBlock(base, log);
		s.waitForBlock(new BlockPos(base.getX(), top, base.getZ()), log);
		s.waitForBlock(new BlockPos(base.getX(), top + 1, base.getZ()), leaves);
	}

	/** No leaf decay or sapling growth while a test runs. */
	static void withoutRandomTicks(PiAgentClientGameTests.Scenarios s, Runnable body) {
		s.command("gamerule random_tick_speed 0");
		try {
			body.run();
		} finally {
			s.command("gamerule random_tick_speed 3");
		}
	}

	static int logsLeft(PiAgentClientGameTests.Scenarios s, BlockPos base, int height, Block log) {
		return s.server.computeOnServer(srv -> {
			int left = 0;
			for (int dy = 0; dy < height; dy++) {
				if (srv.overworld().getBlockState(base.above(dy)).is(log)) {
					left++;
				}
			}
			return left;
		});
	}

	static int itemsNear(PiAgentClientGameTests.Scenarios s, BlockPos pos, double radius, Item item) {
		s.ctx.waitTicks(3);
		return s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(radius),
			entity -> entity.isAlive() && entity.getItem().is(item)).stream().mapToInt(entity -> entity.getItem().getCount()).sum());
	}
}
