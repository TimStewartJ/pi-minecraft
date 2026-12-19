package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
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
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Digging and felling trees without leaving a mess: drops picked up, whole trees taken, scaffolding removed. */
final class Gathering {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Gathering() {
	}

	/**
	 * Where a block was seen: a dark oak log in a patch of dark forest 150 blocks south, out of sight from the area, is
	 * seen on a trip past it; back at the area find_block finds none within 48 and says where it was last seen, and in
	 * which biome, and the survey names the dark forest seen further off. 80 blocks off, a search of all the loaded land
	 * finds it and the survey has the dark forest in view. The harness's forget clears the memory.
	 */
	static void findBlockRemembers(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos log = s.area.offset(0, 0, 150);
		int cx = log.getX() >> 4;
		int cz = log.getZ() >> 4;
		// the biome at a block is read with the game's fuzzy zoom, from the 4-block cells around it: with the log on the
		// edge of its chunk (an area x a multiple of 16) a cell of the next chunk could answer, so the dark forest goes
		// 8 blocks either side of it in x (z and y are inside the chunk's cells)
		int fromX = log.getX() - 8;
		int toX = log.getX() + 8;
		// earlier scenarios' trees are remembered too: start from nothing seen
		Check.that(s.api.act("{\"type\":\"forget\"}").ok(), "forget before");
		try {
			// the server has the far chunk without the bot coming near it: no sight of it yet
			s.command("forceload add %d %d %d %d", fromX, cz << 4, toX, (cz << 4) + 15);
			s.command("fillbiome %d %d %d %d %d %d minecraft:dark_forest", fromX, GROUND - 4, cz << 4, toX, GROUND + 3, (cz << 4) + 15);
			s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(log, Blocks.DARK_OAK_LOG.defaultBlockState()));
			String biome = s.server.computeOnServer(srv -> srv.overworld().getBiome(log).unwrapKey().map(key -> key.identifier().getPath()).orElse("?"));
			Check.equal("the biome there", biome, "dark_forest");
			Check.that(s.ctx.computeOnClient(mc -> mc.level.getChunk(cx, cz) instanceof EmptyLevelChunk), "the log's chunk is loaded from the area");

			s.standOn(log.offset(3, -1, 3));
			s.waitForBlock(log, Blocks.DARK_OAK_LOG);
			s.ctx.waitTicks(40);
			s.goToArea();
			s.ctx.waitFor(mc -> mc.level.getChunk(cx, cz) instanceof EmptyLevelChunk, 200);

			Api.Response none = s.api.act("{\"type\":\"find_block\",\"block\":\"dark_oak_log\",\"radius\":48}");
			PiAgentClientGameTests.LOG.info("find_block from the area: {}", none.message());
			Check.that(none.ok() && none.data().getAsJsonArray("blocks").isEmpty(), "nothing within 48: %s", none.json());
			String where = "last seen: dark_oak_log at %d %d %d (150 blocks south, ".formatted(log.getX(), log.getY(), log.getZ());
			Check.that(none.message().contains(where) && none.message().contains("in dark_forest)"), "the remembered log: %s", none.message());
			Api.Response tag = s.api.act("{\"type\":\"find_block\",\"block\":\"#logs\",\"radius\":48}");
			Check.that(tag.message().contains("last seen: dark_oak_log at"), "the remembered log by tag: %s", tag.message());
			String further = s.api.act("{\"type\":\"survey_area\",\"radius\":8,\"height\":4}").data().get("biomes").getAsString();
			PiAgentClientGameTests.LOG.info("biomes from the area: {}", further);
			Check.that(further.startsWith("here plains") && further.matches(".*seen further off: [^;]*dark_forest at -?\\d+ -?\\d+ \\(1[45]\\d blocks south.*"), "the dark forest seen further off: %s", further);

			// 80 blocks off: in the loaded land, out of a radius of 48
			s.standOn(log.offset(0, -1, -80));
			s.waitForBlock(log, Blocks.DARK_OAK_LOG);
			Api.Response loaded = s.api.act("{\"type\":\"find_block\",\"block\":\"dark_oak_log\",\"radius\":512}");
			Check.that(loaded.ok() && loaded.data().getAsJsonArray("blocks").size() == 1 && loaded.message().contains("(all the loaded land)"),
				"the whole loaded land: %s", loaded.json());
			String inView = s.api.act("{\"type\":\"survey_area\",\"radius\":8,\"height\":4}").data().get("biomes").getAsString();
			PiAgentClientGameTests.LOG.info("biomes 80 blocks off: {}", inView);
			Check.that(inView.matches("here plains; within \\d+ blocks: [^;]*dark_forest 7\\d south.*"), "the dark forest in view: %s", inView);

			s.goToArea();
			s.ctx.waitFor(mc -> mc.level.getChunk(cx, cz) instanceof EmptyLevelChunk, 200);
			Api.Response forgot = s.api.act("{\"type\":\"forget\"}");
			Check.that(forgot.ok() && forgot.data().get("seen").getAsInt() > 0, "forget: %s", forgot.json());
			s.ctx.waitTicks(20);
			Api.Response after = s.api.act("{\"type\":\"find_block\",\"block\":\"dark_oak_log\",\"radius\":48}");
			Check.that(!after.message().contains("at %d %d %d".formatted(log.getX(), log.getY(), log.getZ())), "after forget: %s", after.message());
		} finally {
			s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(log, Blocks.AIR.defaultBlockState()));
			s.command("fillbiome %d %d %d %d %d %d minecraft:plains", fromX, GROUND - 4, cz << 4, toX, GROUND + 3, (cz << 4) + 15);
			s.command("forceload remove %d %d %d %d", fromX, cz << 4, toX, (cz << 4) + 15);
		}
	}

	/**
	 * Natural land (-Pnatural=true runs the suite on a normal world; on the superflat this is skipped): a trip of 1,200
	 * blocks east in hops of 150 and back. The survey names the biome here and others around or seen on the way, and
	 * find_block for blocks not near says where they were last seen. What it said goes to the log, and the client logs how
	 * long looking over each hop's chunks took.
	 */
	static void seenOnNaturalLand(PiAgentClientGameTests.Scenarios s) {
		if (s.server.computeOnServer(srv -> srv.overworld().getChunkSource().getGenerator() instanceof net.minecraft.world.level.levelgen.FlatLevelSource)) {
			PiAgentClientGameTests.LOG.info("seen-on-natural-land: the superflat, skipped (run with -Pnatural=true)");
			return;
		}
		BlockPos start = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).blockPosition());
		for (int hop = 1; hop <= 8; hop++) {
			toSurface(s, start.getX() + 150 * hop, start.getZ());
		}
		toSurface(s, start.getX(), start.getZ());
		String biomes = s.api.act("{\"type\":\"survey_area\",\"radius\":8,\"height\":4}").data().get("biomes").getAsString();
		PiAgentClientGameTests.LOG.info("seen-on-natural-land: biomes: {}", biomes);
		Check.that(biomes.contains("within") || biomes.contains("seen further off"), "no other biome around or seen: %s", biomes);
		int remembered = 0;
		for (String block : List.of("#logs", "dark_oak_log", "spruce_log", "birch_log", "acacia_log", "sand", "red_sand", "snow", "clay", "gravel", "#ores", "mud")) {
			Api.Response found = s.api.act("{\"type\":\"find_block\",\"block\":\"%s\",\"radius\":24}", block);
			PiAgentClientGameTests.LOG.info("seen-on-natural-land: find_block {}: {}", block, found.message());
			remembered += found.message().contains("last seen:") ? 1 : 0;
		}
		Check.that(remembered > 0, "nothing remembered beyond 24 blocks");
	}

	/** Teleports the NPC onto dry land at (x, z), or the first dry land south of it, and waits until the client has the land around. */
	private static void toSurface(PiAgentClientGameTests.Scenarios s, int x, int startZ) {
		BlockPos to = s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			for (int z = startZ; ; z += 16) {
				level.getChunk(x >> 4, z >> 4);
				BlockPos top = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z));
				if (level.getBlockState(top.below()).getFluidState().isEmpty() || z > startZ + 640) {
					return top;
				}
			}
		});
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), to.getX() + 0.5, to.getY(), to.getZ() + 0.5, java.util.Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.player.position().distanceToSqr(to.getX() + 0.5, mc.player.getY(), to.getZ() + 0.5) < 16 && aroundLoaded(mc, to.getX() >> 4, to.getZ() >> 4), 1200);
		s.ctx.waitTicks(100);
	}

	private static boolean aroundLoaded(net.minecraft.client.Minecraft mc, int cx, int cz) {
		for (int dx = -4; dx <= 4; dx++) {
			for (int dz = -4; dz <= 4; dz++) {
				if (mc.level.getChunk(cx + dx, cz + dz) instanceof EmptyLevelChunk) {
					return false;
				}
			}
		}
		return true;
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

	/**
	 * A room 7 wide and 3 high at the bottom of a block of stone {@code height} high (a cave under a hill), and the top of
	 * the stone: allowed to dig, carrying {@code kit}, it gets from the room's floor to the top ({@code up}) or from the top
	 * down into the room, further than one search reaches digging.
	 */
	static void digFar(PiAgentClientGameTests.Scenarios s, boolean up, int height, ItemStack... kit) {
		s.goToArea();
		s.clearAround(10);
		s.fill(Blocks.STONE, s.area.offset(-8, 0, -8), s.area.offset(8, height - 1, 8));
		s.fill(Blocks.AIR, s.area.offset(-3, 0, -3), s.area.offset(3, 2, 3));
		try {
			s.giveOnly(kit);
			BlockPos top = s.area.offset(2, height, 1);
			BlockPos floor = s.area.offset(-2, 0, -1);
			s.standOn((up ? floor : top).below());
			BlockPos goal = up ? top : floor;
			Api.Response moved = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"dig\":true,\"timeoutMs\":300000}",
				PiAgentClientGameTests.Scenarios.posJson(goal));
			PiAgentClientGameTests.LOG.info("dig {} {} blocks: {}", up ? "up" : "down", height, moved.json());
			Vec3 at = s.ctx.computeOnClient(mc -> mc.player.position());
			Check.that(moved.ok() && at.distanceTo(Vec3.atBottomCenterOf(goal)) < 2.5, "did not dig %s to %s (at %s): %s", up ? "up" : "down",
				goal.toShortString(), at, moved.json());
		} finally {
			s.command("fill %d %d %d %d %d %d minecraft:air", s.area.getX() - 8, PiAgentClientGameTests.GROUND, s.area.getZ() - 8, s.area.getX() + 8,
				PiAgentClientGameTests.GROUND + height + 2, s.area.getZ() + 8);
			s.clearAround(10);
		}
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
	 * An oak whose leaves hang low, from one block over the ground (radius 2 round the trunk up to the top, as a bushy
	 * oak grows): no spot beside the trunk to stand on under them, and logs cut can come to rest on or among the leaves.
	 * The whole tree comes down and every log is picked up, none left lying.
	 */
	static void fellOakLowLeaves(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.OAK_SAPLING, 2));
		try {
			withoutRandomTicks(s, () -> {
				BlockPos base = s.area.offset(5, 0, 2);
				tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5, 1);
				Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:oak_log\",\"count\":1,\"radius\":16,\"timeoutMs\":120000}");
				PiAgentClientGameTests.LOG.info("fell the low-leaved oak: {}", collected.json());
				Check.that(collected.ok() && collected.data().get("trees").getAsInt() == 1, "fell the oak: %s", collected.json());
				Check.equal("oak logs left standing", logsLeft(s, base, 5, Blocks.OAK_LOG), 0);
				Check.equal("oak logs left lying", itemsNear(s, base, 12, Items.OAK_LOG), 0);
				Check.equal("oak logs carried", s.serverCount(Items.OAK_LOG), 5);
				Check.that(!collected.data().has("leftLying"), "logs left lying: %s", collected.json());
			});
		} finally {
			s.giveOnly();
			s.clearAround(10);
		}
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

	/**
	 * Water is no block to break: a dig aimed at it says so at once; and a block that leaves water in its place when it
	 * breaks has broken (benches: frozen-pond's ice, 3 runs of 3, and nether-from-scratch's gravel by a pond ran the dig
	 * out of time "breaking water ... about 150 s").
	 */
	static void digLiquid(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos water = s.area.offset(3, -2, 0);
		BlockPos ice = water.above();
		s.setBlocks(Blocks.WATER, water);
		s.setBlocks(Blocks.ICE, ice);
		String dig = "{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":20000}";
		Api.Response melted = s.api.act(dig, ice.getX(), ice.getY(), ice.getZ());
		Check.that(melted.ok() && melted.message().startsWith("broke minecraft:ice") && melted.message().contains("water took its place"), "dig the ice over water: %s", melted.json());
		long before = System.nanoTime();
		Api.Response wet = s.api.act(dig, ice.getX(), ice.getY(), ice.getZ());
		long seconds = (System.nanoTime() - before) / 1_000_000_000L;
		Check.that(!wet.ok() && wet.message().contains("water at " + ice.toShortString() + " is a liquid: it does not break") && seconds < 5,
			"dig the water (%d s): %s", seconds, wet.json());
		BlockPos gravel = s.area.offset(3, -1, 1);
		s.setBlocks(Blocks.GRAVEL, gravel);
		Api.Response flooded = s.api.act(dig, gravel.getX(), gravel.getY(), gravel.getZ());
		Check.that(flooded.ok() && flooded.message().startsWith("broke minecraft:gravel"), "dig the gravel beside the water: %s", flooded.json());
		s.clearAround(5);
		s.giveOnly();
	}

	/**
	 * A block something else puts straight back (a snow golem lays snow where it stands): it breaks once and says it
	 * came back and what stands there, instead of breaking it again and again (live 2026-11-16: the snow under a penned
	 * golem dug for 15 s, "timed out ... it takes about 0 s", 89 snowballs strewn about).
	 */
	static void digComesBack(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(6);
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		s.command("gamerule mob_griefing true");
		BlockPos spot = s.area.offset(2, 0, 0);
		List<BlockPos> pen = new java.util.ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx != 0 || dz != 0) {
					pen.add(spot.offset(dx, 0, dz));
				}
			}
		}
		try {
			s.setBlocks(Blocks.OAK_FENCE, pen.toArray(BlockPos[]::new));
			s.command("summon minecraft:snow_golem %d %d %d {PersistenceRequired:1b}", spot.getX(), spot.getY(), spot.getZ());
			s.waitForBlock(spot, Blocks.SNOW);
			String dig = "{\"type\":\"dig_block\",\"position\":" + PiAgentClientGameTests.Scenarios.posJson(spot) + ",\"timeoutMs\":15000%s}";
			long before = System.nanoTime();
			Api.Response dug = s.api.act(dig, ",\"pickup\":false");
			double seconds = (System.nanoTime() - before) / 1e9;
			PiAgentClientGameTests.LOG.info("dig the golem's snow ({} s): {}", seconds, dug.json());
			Check.that(dug.ok() && dug.message().contains("came back") && dug.message().contains("snow_golem") && seconds < 3,
				"dig the golem's snow (%.1f s): %s", seconds, dug.json());
			// picking up after: the drop can lie where it cannot be got to (in the pen), which takes its few seconds
			before = System.nanoTime();
			Api.Response again = s.api.act(dig, "");
			seconds = (System.nanoTime() - before) / 1e9;
			PiAgentClientGameTests.LOG.info("dig the golem's snow, picking up ({} s): {}", seconds, again.json());
			Check.that(again.ok() && again.message().contains("came back") && again.data().has("pickedUp") && seconds < 8,
				"dig the golem's snow and pick up (%.1f s): %s", seconds, again.json());
			int drops = itemsNear(s, spot, 4, Items.SNOWBALL) + s.serverCount(Items.SNOWBALL);
			Check.that(drops < 5, "snowballs from breaking it twice: %d", drops);
		} finally {
			s.command("kill @e[type=minecraft:snow_golem]");
			s.clearAround(6);
			s.giveOnly();
		}
	}

	/** Spots where the server refuses breaks (as a protection plugin does), and how many it refused. */
	private static final java.util.Set<BlockPos> REFUSED = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private static final java.util.concurrent.atomic.AtomicInteger REFUSALS = new java.util.concurrent.atomic.AtomicInteger();
	private static boolean refusing;

	/**
	 * A break the server refuses puts the block back with nothing dropped: that is no break, so it digs again (the
	 * refusal may pass) until its time is up, not saying the block came back.
	 */
	static void digServerRefuses(PiAgentClientGameTests.Scenarios s) {
		// Neighboring grass can turn the dirt into another block during the three-second refusal window.
		withoutRandomTicks(s, () -> assertRefusedDig(s));
	}

	private static void assertRefusedDig(PiAgentClientGameTests.Scenarios s) {
		if (!refusing) {
			refusing = true;
			net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
				if (REFUSED.contains(pos)) {
					REFUSALS.incrementAndGet();
					return false;
				}
				return true;
			});
		}
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		BlockPos block = s.area.offset(2, 0, 0);
		s.setBlocks(Blocks.DIRT, block);
		REFUSALS.set(0);
		REFUSED.add(block.immutable());
		try {
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":%s,\"timeoutMs\":3000}", PiAgentClientGameTests.Scenarios.posJson(block));
			PiAgentClientGameTests.LOG.info("dig a block the server refuses ({} refusals): {}", REFUSALS.get(), dug.json());
			Check.that(!dug.ok() && dug.message().startsWith("timed out after 3000 ms breaking dirt at " + block.toShortString())
				&& !dug.message().contains("came back") && !dug.message().contains("broke it"), "dig refused by the server: %s", dug.json());
			Check.that(REFUSALS.get() >= 2, "it did not dig again after the refusal (%d tries)", REFUSALS.get());
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(block).is(Blocks.DIRT)), "the refused dirt is gone");
			Check.equal("dirt dropped", itemsNear(s, block, 4, Items.DIRT), 0);
		} finally {
			REFUSED.clear();
			s.setBlocks(Blocks.AIR, block);
			s.giveOnly();
		}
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
	 * A dark oak as the game grows it (a trunk two wide, branches), an axe, dirt and four saplings: one request for a log
	 * takes the whole tree, and four saplings go in a square where the trunk stood (a dark oak grows from nothing less).
	 */
	static void fellDarkOak(PiAgentClientGameTests.Scenarios s) {
		BigTree tree = bigTree(s, Blocks.DARK_OAK_LOG, new ItemStack(Items.DARK_OAK_SAPLING, 4),
			base -> s.command("place feature minecraft:dark_oak %d %d %d", base.getX(), base.getY(), base.getZ()));
		Check.equal("saplings planted in the trunk's square", tree.saplingsInSquare(Blocks.DARK_OAK_SAPLING), 4);
		Check.equal("saplings planted", tree.result().data().get("replanted").getAsInt(), 4);
	}

	/**
	 * A jungle giant as the game grows it (a trunk two wide, up to some 30 high, branches out to the sides), an axe, dirt
	 * and four saplings: the whole tree comes down, every log is picked up, the pillar goes, and four saplings are planted
	 * in the trunk's square.
	 */
	static void fellMegaJungle(PiAgentClientGameTests.Scenarios s) {
		BigTree tree = bigTree(s, Blocks.JUNGLE_LOG, new ItemStack(Items.JUNGLE_SAPLING, 4),
			base -> s.command("place feature minecraft:mega_jungle_tree %d %d %d", base.getX(), base.getY(), base.getZ()));
		Check.equal("saplings planted in the trunk's square", tree.saplingsInSquare(Blocks.JUNGLE_SAPLING), 4);
	}

	/**
	 * A giant spruce as the game grows it (a trunk two wide, 13 to 29 high; the live bot left 66 logs of such trees
	 * hanging over 7 calls, 2026-11-16), an axe, dirt and four saplings: the whole tree comes down, every log is picked
	 * up, no scaffolding is left, it never falls or is hurt, and four saplings go in the trunk's square.
	 */
	static void fellMegaSpruce(PiAgentClientGameTests.Scenarios s) {
		BigTree tree = bigTree(s, Blocks.SPRUCE_LOG, new ItemStack(Items.SPRUCE_SAPLING, 4),
			base -> s.command("place feature minecraft:mega_spruce %d %d %d", base.getX(), base.getY(), base.getZ()));
		Check.equal("saplings planted in the trunk's square", tree.saplingsInSquare(Blocks.SPRUCE_SAPLING), 4);
	}

	/**
	 * As {@link #fellMegaSpruce}, the giant spruce one of the shortest the game grows (16 high or less, about 1 in 5; its
	 * needles hang down to the ground round the trunk): grown again until it is one.
	 */
	static void fellShortMegaSpruce(PiAgentClientGameTests.Scenarios s) {
		BigTree tree = bigTree(s, Blocks.SPRUCE_LOG, new ItemStack(Items.SPRUCE_SAPLING, 4), base -> {
			for (int tries = 0; ; tries++) {
				s.command("place feature minecraft:mega_spruce %d %d %d", base.getX(), base.getY(), base.getZ());
				s.waitForBlock(base, Blocks.SPRUCE_LOG);
				int height = s.server.computeOnServer(srv -> {
					int y = 0;
					while (srv.overworld().getBlockState(base.above(y)).is(Blocks.SPRUCE_LOG)) {
						y++;
					}
					return y;
				});
				if (height <= 16 || tries >= 40) {
					PiAgentClientGameTests.LOG.info("short giant spruce: {} high after {} tries", height, tries + 1);
					Check.that(height <= 16, "no giant spruce 16 high or less in %d tries", tries + 1);
					return;
				}
				s.command("fill %d %d %d %d %d %d minecraft:air", base.getX() - 14, GROUND, base.getZ() - 14, base.getX() + 14, GROUND + 20, base.getZ() + 14);
				s.command("fill %d %d %d %d %d %d minecraft:air", base.getX() - 14, GROUND + 21, base.getZ() - 14, base.getX() + 14, GROUND + 40, base.getZ() + 14);
				s.command("kill @e[type=minecraft:item]");
			}
		});
		Check.equal("saplings planted in the trunk's square", tree.saplingsInSquare(Blocks.SPRUCE_SAPLING), 4);
	}

	/**
	 * A spruce with one trunk 16 high and leaves down to its foot (as the game grows the tallest), standing on a hillside:
	 * its foot a block above where the NPC stands, the ground behind it two. With an axe and some dirt, the whole tree comes
	 * down from one pillar kept while logs are in reach, every log is picked up, no scaffolding is left, it never falls
	 * or is hurt (live 2026-11-16: hillside spruces left "8 logs up a tree (stuck)").
	 */
	static void fellTallSpruce(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		int radius = 14;
		int height = 16;
		BlockPos base = s.area.offset(5, 1, 1);
		BlockPos a = base.offset(-radius, -1, -radius);
		BlockPos b = base.offset(radius, height + 4, radius);
		s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), GROUND, a.getZ(), b.getX(), b.getY(), b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), GROUND - 1, a.getZ(), b.getX(), GROUND - 1, b.getZ());
		// the hill under the grass is stone, so any dirt in the box afterwards is the bot's
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", base.getX() - 1, GROUND, a.getZ(), b.getX(), GROUND, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:stone", base.getX() + 2, GROUND, a.getZ(), b.getX(), GROUND, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", base.getX() + 2, GROUND + 1, a.getZ(), b.getX(), GROUND + 1, b.getZ());
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.DIRT, 24), new ItemStack(Items.SPRUCE_SAPLING, 1));
		try {
			withoutRandomTicks(s, () -> {
				s.server.runOnServer(srv -> {
					var level = srv.overworld();
					BlockState leaf = Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 1);
					int top = base.getY() + height - 1;
					for (int y = base.getY(); y <= top; y++) {
						level.setBlockAndUpdate(new BlockPos(base.getX(), y, base.getZ()), Blocks.SPRUCE_LOG.defaultBlockState());
					}
					// a cone of rings, wider every other layer, from two over the foot to one over the top
					for (int y = base.getY() + 2; y <= top + 1; y++) {
						int r = y > top - 1 ? 1 : Math.min(3, 1 + (top - y) / 4) - ((top - y) % 2 == 0 ? 0 : 1);
						for (int dx = -r; dx <= r; dx++) {
							for (int dz = -r; dz <= r; dz++) {
								BlockPos pos = new BlockPos(base.getX() + dx, y, base.getZ() + dz);
								if (Math.abs(dx) + Math.abs(dz) <= r + 1 && level.getBlockState(pos).isAir()) {
									level.setBlockAndUpdate(pos, leaf);
								}
							}
						}
					}
				});
				s.waitForBlock(base, Blocks.SPRUCE_LOG);
				s.waitForBlock(base.above(height - 1), Blocks.SPRUCE_LOG);
				s.ctx.waitTicks(20);
				Felled felled = fellWatching(s, Blocks.SPRUCE_LOG, a, b, base, 180000);
				Check.equal("logs in the tree", felled.logs(), height);
				Check.that(s.ctx.computeOnClient(mc -> mc.player.onGround()), "not standing on the ground afterwards");
			});
		} finally {
			s.giveOnly();
			s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), GROUND, a.getZ(), b.getX(), b.getY(), b.getZ());
			s.clearAround(radius + 6);
		}
	}

	/**
	 * What an earlier felling left (live 2026-11-16: "left 8 logs up a tree (stuck)", a sapling planted under them, and
	 * the next calls on the tree "out of reach" in seconds): a spruce whose lowest four logs are gone, eight left hanging
	 * over a sapling in the trunk's spot. With an axe and some dirt, it climbs from the ground under them and takes them
	 * all, the sapling left growing, no scaffolding left.
	 */
	static void fellHangingSpruce(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		int radius = 10;
		s.clearAround(radius + 4);
		BlockPos foot = s.area.offset(4, 0, 2);
		BlockPos a = foot.offset(-radius, 0, -radius);
		BlockPos b = foot.offset(radius, 14, radius);
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.DIRT, 16));
		try {
			withoutRandomTicks(s, () -> {
				tree(s, foot, Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES, 12, 5);
				s.server.runOnServer(srv -> {
					for (int dy = 0; dy < 4; dy++) {
						srv.overworld().setBlockAndUpdate(foot.above(dy), Blocks.AIR.defaultBlockState());
					}
					srv.overworld().setBlockAndUpdate(foot, Blocks.SPRUCE_SAPLING.defaultBlockState());
				});
				s.waitForBlock(foot, Blocks.SPRUCE_SAPLING);
				s.waitForBlock(foot.above(3), Blocks.AIR);
				Felled felled = fellWatching(s, Blocks.SPRUCE_LOG, a, b, foot.above(4), 120000);
				Check.equal("logs hanging in the tree", felled.logs(), 8);
				Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(foot).is(Blocks.SPRUCE_SAPLING)), "the sapling under the tree is gone: %s",
					felled.result().json());
			});
		} finally {
			s.giveOnly();
			s.clearAround(radius + 4);
		}
	}

	/**
	 * A spruce 12 high felled with too little time for it (live 2026-11-16, a giant spruce: "left 27 logs up a tree (out
	 * of time)"), then asked again: the first result says how many logs are left up the tree, where they are and why,
	 * matching what stands there, and leaves no pillar; the second takes the rest (from beside the sapling the first
	 * plants under them, which takes the pillar's place).
	 */
	static void fellTreeInTwoCalls(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		int radius = 10;
		int height = 12;
		s.clearAround(radius + 4);
		BlockPos foot = s.area.offset(4, 0, 2);
		BlockPos a = foot.offset(-radius, 0, -radius);
		BlockPos b = foot.offset(radius, 14, radius);
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.DIRT, 16), new ItemStack(Items.SPRUCE_SAPLING, 1));
		try {
			withoutRandomTicks(s, () -> {
				tree(s, foot, Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES, height, 5);
				long before = s.lastEventSeq();
				Api.Response[] timed = new Api.Response[1];
				// The deadline is wall time: at the suite's 100 ticks/s the first call can fell all 12 logs before wind-down.
				s.atNormalSpeed(() -> timed[0] = s.api.act("{\"type\":\"collect_block\",\"block\":\"spruce_log\",\"count\":1,\"radius\":16,\"timeoutMs\":16000}"));
				Api.Response first = timed[0];
				PiAgentClientGameTests.LOG.info("fell-tree-in-two-calls, first: {}", first.json());
				List<BlockPos> up = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.SPRUCE_LOG))
					.map(BlockPos::immutable).toList());
				Check.that(!up.isEmpty() && first.ok(), "nothing left up the tree to ask again for: %s", first.json());
				int taken = height - up.size();
				Check.that(taken > 0, "nothing taken on the first call: %s", first.json());
				Check.equal("logs carried the first time", s.serverCount(Items.SPRUCE_LOG), taken);
				Check.equal("logs reported taken the first time", first.data().get("collected").getAsInt(), taken);
				int lowest = up.stream().mapToInt(BlockPos::getY).min().orElseThrow();
				int highest = up.stream().mapToInt(BlockPos::getY).max().orElseThrow();
				String at = foot.getX() + " " + (lowest == highest ? String.valueOf(lowest) : lowest + ".." + highest) + " " + foot.getZ();
				Check.that(first.data().has("leftOutOfReach") && first.data().get("leftOutOfReach").getAsInt() == up.size() && first.message().contains("left " + up.size() + " log")
					&& first.message().contains("up a tree at " + at + " (out of time)"), "does not say the %d logs left at %s: %s", up.size(), at, first.json());
				Check.equal("dirt left standing", s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.DIRT)).count()), 0L);
				JsonObject hurt = s.findEvent(before, "hurt");
				Check.that(hurt == null, "hurt on the first call: %s; %s", hurt, first.json());
				Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(foot).is(Blocks.SPRUCE_SAPLING)),
					"no sapling at the tree's foot after the first call: %s", first.json());
				Felled rest = fellWatching(s, Blocks.SPRUCE_LOG, a, b, foot, 120000);
				Check.equal("logs taken the second time", rest.logs(), up.size());
				Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(foot).is(Blocks.SPRUCE_SAPLING)),
					"the sapling under the tree is gone: %s", rest.result().json());
			});
		} finally {
			s.giveOnly();
			s.clearAround(radius + 4);
		}
	}

	/**
	 * A giant spruce 28 high (a trunk two wide; as tall as the game grows them) and only one sapling: the whole tree comes
	 * down from one pillar, and the result says that one was planted where four are needed for a tree like it.
	 */
	static void fellGiantSpruceOneSapling(PiAgentClientGameTests.Scenarios s) {
		int height = 28;
		BigTree tree = bigTree(s, Blocks.SPRUCE_LOG, new ItemStack(Items.SPRUCE_SAPLING, 1), base -> s.server.runOnServer(srv -> {
			var level = srv.overworld();
			BlockState leaf = Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 1);
			int top = base.getY() + height - 1;
			for (int y = top - 12; y <= top + 1; y++) {
				int r = y > top - 2 ? 1 : 2 + (top - 2 - y) / 4;
				for (int dx = -r; dx <= r + 1; dx++) {
					for (int dz = -r; dz <= r + 1; dz++) {
						level.setBlockAndUpdate(base.offset(dx, y - base.getY(), dz), leaf);
					}
				}
			}
			for (int y = base.getY(); y <= top; y++) {
				for (BlockPos column : List.of(base, base.east(), base.south(), base.south().east())) {
					level.setBlockAndUpdate(new BlockPos(column.getX(), y, column.getZ()), Blocks.SPRUCE_LOG.defaultBlockState());
				}
			}
		}));
		Check.equal("logs in the tree", tree.logs(), 4 * height);
		Check.equal("saplings planted", tree.result().data().get("replanted").getAsInt(), 1);
		Check.equal("saplings planted in the trunk's square", tree.saplingsInSquare(Blocks.SPRUCE_SAPLING), 1);
		Check.that(tree.result().message().contains("of the 4"), "does not say how many a tree like it grows from: %s", tree.result().json());
	}

	/**
	 * A jungle giant built block by block (a trunk two wide, 26 high, and two branches reaching 6 out to the east and west
	 * at 18 and 22 up, with leaves on their ends and the top): the branch ends are out of reach from a pillar in the
	 * trunk's spot, so they are cut from pillars put up under them; no log is left in the air or lying on the leaves.
	 */
	static void fellJungleBranches(PiAgentClientGameTests.Scenarios s) {
		int height = 26;
		BigTree tree = bigTree(s, Blocks.JUNGLE_LOG, new ItemStack(Items.JUNGLE_SAPLING, 4), base -> s.server.runOnServer(srv -> {
			var level = srv.overworld();
			BlockState leaf = Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 1);
			BlockState log = Blocks.JUNGLE_LOG.defaultBlockState();
			BlockState across = log.setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, net.minecraft.core.Direction.Axis.X);
			java.util.function.BiConsumer<BlockPos, Integer> blob = (center, r) -> {
				for (BlockPos pos : BlockPos.betweenClosed(center.offset(-r, -1, -r), center.offset(r, 1, r))) {
					if (level.getBlockState(pos).isAir()) {
						level.setBlockAndUpdate(pos, leaf);
					}
				}
			};
			for (int y = 0; y < height; y++) {
				for (BlockPos column : List.of(base, base.east(), base.south(), base.south().east())) {
					level.setBlockAndUpdate(column.above(y), log);
				}
			}
			for (int dx = 2; dx <= 7; dx++) {
				level.setBlockAndUpdate(base.offset(dx, 18, 0), across);
			}
			for (int dx = -1; dx >= -6; dx--) {
				level.setBlockAndUpdate(base.offset(dx, 22, 1), across);
			}
			blob.accept(base.offset(7, 19, 0), 2);
			blob.accept(base.offset(-6, 23, 1), 2);
			blob.accept(base.offset(0, height, 0), 3);
		}));
		Check.equal("logs in the tree", tree.logs(), 4 * height + 12);
		Check.equal("saplings planted in the trunk's square", tree.saplingsInSquare(Blocks.JUNGLE_SAPLING), 4);
	}

	record BigTree(PiAgentClientGameTests.Scenarios s, BlockPos base, int logs, Api.Response result) {
		int saplingsInSquare(Block sapling) {
			return s.server.computeOnServer(srv -> (int)java.util.stream.Stream.of(base, base.east(), base.south(), base.south().east())
				.filter(pos -> srv.overworld().getBlockState(pos).is(sapling)).count());
		}
	}

	/**
	 * A tree with a trunk two wide (its north-west trunk block at {@code base}), grown by {@code grow}, felled with one
	 * request for a log: the whole tree, every log carried, none left lying, its pillar taken down, back on the ground,
	 * never a fall of more than three blocks, not hurt.
	 */
	private static BigTree bigTree(PiAgentClientGameTests.Scenarios s, Block log, ItemStack saplings, java.util.function.Consumer<BlockPos> grow) {
		s.goToArea();
		int radius = 14;
		int high = 40;
		BlockPos base = s.area.offset(5, 0, 1);
		BlockPos a = base.offset(-radius, 0, -radius);
		BlockPos b = base.offset(radius, high, radius);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), GROUND - 1, a.getZ(), b.getX(), GROUND - 1, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), GROUND, a.getZ(), b.getX(), GROUND + high / 2, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), GROUND + high / 2 + 1, a.getZ(), b.getX(), GROUND + high, b.getZ());
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.DIRT, 48), saplings);
		BigTree[] tree = new BigTree[1];
		withoutRandomTicks(s, () -> {
			grow.accept(base);
			s.waitForBlock(base, log);
			s.waitForBlock(base.south().east(), log);
			s.ctx.waitTicks(20);
			Felled felled = fellWatching(s, log, a, b, base, 300000);
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
			tree[0] = new BigTree(s, base, felled.logs(), felled.result());
		});
		return tree[0];
	}

	record Felled(int logs, Api.Response result) {
	}

	/**
	 * One request for a log of the tree standing in the box from {@code a} to {@code b}: the whole tree comes down, every
	 * log carried, none left lying, no pillar (dirt) left standing, never a fall of more than three blocks, not hurt.
	 */
	private static Felled fellWatching(PiAgentClientGameTests.Scenarios s, Block log, BlockPos a, BlockPos b, BlockPos base, int timeoutMs) {
		java.util.function.ToIntFunction<net.minecraft.server.MinecraftServer> logsIn = srv -> (int)BlockPos.betweenClosedStream(a, b)
			.filter(pos -> srv.overworld().getBlockState(pos).is(log)).count();
		int logs = s.server.computeOnServer(logsIn::applyAsInt);
		int carried = s.serverCount(log.asItem());
		long after = s.lastEventSeq();
		double fallen = 0;
		var pending = s.api.actLater("{\"type\":\"collect_block\",\"block\":\"%s\",\"count\":1,\"radius\":16,\"timeoutMs\":%d}",
			net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(log), timeoutMs);
		while (!pending.isDone()) {
			fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			s.ctx.waitTick();
		}
		Api.Response collected = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("tree of {} {}: {}", logs, log, collected.json());
		List<String> standing = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(log))
			.map(pos -> pos.subtract(base).toShortString()).toList());
		Check.that(collected.ok() && collected.data().get("trees").getAsInt() == 1 && !collected.data().has("leftOutOfReach") && standing.isEmpty(),
			"fell the tree of %d logs (left standing at %s from the trunk's foot): %s", logs, standing, collected.json());
		List<String> lying = s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(base).inflate(20),
			entity -> entity.isAlive() && entity.getItem().is(log.asItem())).stream().map(entity -> entity.blockPosition().subtract(base).toShortString()).toList());
		Check.that(lying.isEmpty(), "logs left lying at %s (from the trunk): %s", lying, collected.json());
		Check.equal("logs carried", s.serverCount(log.asItem()) - carried, logs);
		Check.that(fallen <= 3.5, "fell %.1f blocks: %s", fallen, collected.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt: %s; %s", hurt, collected.json());
		List<String> dirt = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.DIRT))
			.map(pos -> pos.subtract(base).toShortString()).toList());
		Check.that(dirt.isEmpty(), "pillar blocks left standing at %s (from the trunk's foot): %s", dirt, collected.json());
		return new Felled(logs, collected);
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
		tree(s, base, log, leaves, height, height - 3);
	}

	/** As {@link #tree(PiAgentClientGameTests.Scenarios, BlockPos, Block, Block, int)}, with the leaves from {@code leavesFrom} over the trunk's foot. */
	static void tree(PiAgentClientGameTests.Scenarios s, BlockPos base, Block log, Block leaves, int height, int leavesFrom) {
		int top = base.getY() + height - 1;
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			BlockState leaf = leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 1);
			for (int y = base.getY(); y <= top; y++) {
				level.setBlockAndUpdate(new BlockPos(base.getX(), y, base.getZ()), log.defaultBlockState());
			}
			for (int y = base.getY() + leavesFrom; y <= top + 1; y++) {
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
