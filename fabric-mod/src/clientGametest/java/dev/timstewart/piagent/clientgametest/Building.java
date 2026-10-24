package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/** Furnaces, building whole structures in one action, and finding blocks by tag. */
final class Building {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Building() {
	}

	/** Three raw iron and a coal in a furnace: three ingots out; dirt does not smelt and comes back. */
	static void smelt(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.RAW_IRON, 3), new ItemStack(Items.COAL, 1), new ItemStack(Items.DIRT, 2));
		BlockPos furnace = s.area.offset(4, 0, 1);
		s.setBlocks(Blocks.FURNACE, furnace);
		Api.Response smelted = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":3,\"timeoutMs\":90000}");
		Check.that(smelted.ok() && smelted.data().get("smelted").getAsInt() == 3, "smelt 3 raw iron: %s", smelted.json());
		Check.equal("iron ingots", s.serverCount(Items.IRON_INGOT), 3);
		Check.equal("raw iron left", s.serverCount(Items.RAW_IRON), 0);
		Check.equal("coal left", s.serverCount(Items.COAL), 0);
		Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "the furnace was left open");

		Api.Response dirt = s.api.act("{\"type\":\"smelt\",\"item\":\"dirt\",\"count\":1,\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", furnace.getX(), furnace.getY(), furnace.getZ());
		Check.that(!dirt.ok() && dirt.message().contains("does not smelt"), "smelting dirt: %s", dirt.json());
		Check.equal("dirt back in the inventory", s.serverCount(Items.DIRT), 2);

		Api.Response none = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_gold\"}");
		Check.that(!none.ok() && none.message().contains("no minecraft:raw_gold"), "smelting what it does not carry: %s", none.json());
	}

	/** A hut in one action: plank walls with a doorway, a roof, a dirt block in a wall's spot replaced, all from the ground. */
	static void buildHut(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 16), new ItemStack(Items.STONE_SHOVEL));
		BlockPos corner = s.area.offset(3, 0, -2);
		s.setBlocks(Blocks.DIRT, corner.offset(2, 0, 0));
		List<int[]> blocks = new ArrayList<>();
		List<BlockPos> planks = new ArrayList<>();
		List<BlockPos> doorway = List.of(corner.offset(0, 0, 2), corner.offset(0, 1, 2));
		for (int y = 0; y <= 3; y++) {
			for (int x = 0; x <= 4; x++) {
				for (int z = 0; z <= 4; z++) {
					boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
					BlockPos pos = corner.offset(x, y, z);
					if ((y == 3 || wall) && !doorway.contains(pos)) {
						planks.add(pos);
					}
				}
			}
		}
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":240000,\"blocks\":[");
		for (BlockPos pos : planks) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"oak_planks\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		for (BlockPos pos : doorway) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"air\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString().replace("%", "%%"));
		Check.that(built.ok() && built.data().get("skipped").getAsInt() == 0, "build the hut: %s", built.json());
		Check.equal("planks placed", missing(s, planks, Blocks.OAK_PLANKS), List.of());
		Check.equal("doorway left open", missing(s, doorway, Blocks.AIR), List.of());
		Check.equal("planks left over", s.serverCount(Items.OAK_PLANKS), 80 - planks.size());
		Check.equal("items left lying around", itemsAround(s, corner, 10), 0);

		Api.Response short_ = s.api.act("{\"type\":\"build\",\"blocks\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"stone_bricks\"}]}", corner.getX() - 3, GROUND, corner.getZ());
		Check.that(!short_.ok() && short_.message().contains("not enough materials"), "building without the materials: %s", short_.json());
	}

	/** A floating lantern post: a block 4 up with nothing under it needs a scaffold column, taken away afterwards. */
	static void buildFloating(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.GLASS, 2), new ItemStack(Items.DIRT, 8));
		BlockPos high = s.area.offset(4, 3, 0);
		BlockPos side = high.east();
		Api.Response built = s.api.act("{\"type\":\"build\",\"blocks\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"glass\"},{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"glass\"}]}",
			high.getX(), high.getY(), high.getZ(), side.getX(), side.getY(), side.getZ());
		Check.that(built.ok() && built.data().get("placed").getAsInt() == 2, "build floating glass: %s", built.json());
		Check.equal("glass placed", missing(s, List.of(high, side), Blocks.GLASS), List.of());
		List<BlockPos> column = new ArrayList<>();
		for (int dy = 0; dy < 3; dy++) {
			column.add(s.area.offset(4, dy, 0));
			column.add(s.area.offset(5, dy, 0));
		}
		Check.equal("scaffolding taken down", missing(s, column, Blocks.AIR), List.of());
		Check.equal("dirt carried again", s.serverCount(Items.DIRT), 8);
	}

	/** A cobblestone tower 8 high: the top is out of reach from the ground, so it pillars up beside it and comes back down. */
	static void buildTower(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 8), new ItemStack(Items.DIRT, 16));
		List<BlockPos> tower = new ArrayList<>();
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[");
		for (int dy = 0; dy < 8; dy++) {
			BlockPos pos = s.area.offset(4, dy, 0);
			tower.add(pos);
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"cobblestone\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString().replace("%", "%%"));
		Check.that(built.ok() && built.data().get("placed").getAsInt() == 8, "build the tower: %s", built.json());
		Check.equal("tower blocks placed", missing(s, tower, Blocks.COBBLESTONE), List.of());
		Check.that(s.serverCount(Items.DIRT) == 16, "dirt carried afterwards %d, not 16 (the pillar did not come down): %s", s.serverCount(Items.DIRT), built.json());
		int dirtLeft = s.server.computeOnServer(srv -> {
			int found = 0;
			for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-2, 0, -4), s.area.offset(8, 12, 4))) {
				if (srv.overworld().getBlockState(pos).is(Blocks.DIRT)) {
					found++;
				}
			}
			return found;
		});
		Check.equal("pillar blocks left standing", dirtLeft, 0);
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
	}

	/** find_block and collect_block by block tag and by list. */
	static void findByTag(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos oak = s.area.offset(3, 0, 0);
		BlockPos birch = s.area.offset(6, 0, 2);
		BlockPos gold = s.area.offset(-4, 0, 0);
		s.setBlocks(Blocks.OAK_LOG, oak);
		s.setBlocks(Blocks.BIRCH_LOG, birch);
		s.setBlocks(Blocks.GOLD_BLOCK, gold);
		Api.Response logs = s.api.act("{\"type\":\"find_block\",\"block\":\"#logs\",\"radius\":16,\"count\":5}");
		Check.that(logs.ok(), "find #logs: %s", logs.json());
		JsonArray found = logs.data().getAsJsonArray("blocks");
		Check.equal("logs found", found.size(), 2);
		Check.that(PiAgentClientGameTests.Scenarios.samePos(found.get(0).getAsJsonObject(), oak), "nearest log first: %s", found);
		Api.Response list = s.api.act("{\"type\":\"find_block\",\"block\":\"gold_block, birch_log\",\"radius\":16,\"count\":5}");
		Check.equal("gold and birch found", list.data().getAsJsonArray("blocks").size(), 2);
		Api.Response unknown = s.api.act("{\"type\":\"find_block\",\"block\":\"#not_a_tag\"}");
		Check.that(!unknown.ok() && unknown.message().contains("not_a_tag"), "unknown tag: %s", unknown.json());

		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		s.setBlocks(Blocks.COAL_ORE, s.area.offset(-3, 0, 3));
		s.setBlocks(Blocks.DEEPSLATE_COAL_ORE, s.area.offset(-3, 0, -3));
		Api.Response ore = s.api.act("{\"type\":\"collect_block\",\"block\":\"#coal_ores\",\"count\":2,\"radius\":16,\"timeoutMs\":60000}");
		Check.that(ore.ok() && ore.data().get("collected").getAsInt() == 2, "collect #coal_ores: %s", ore.json());
		Check.equal("coal from both ores", s.serverCount(Items.COAL), 2);
	}

	/** The positions that do not hold {@code block} on the server, relative to nothing (absolute). */
	static List<String> missing(PiAgentClientGameTests.Scenarios s, List<BlockPos> positions, Block block) {
		return s.server.computeOnServer(srv -> positions.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(block))
			.map(pos -> pos.toShortString() + "=" + srv.overworld().getBlockState(pos).getBlock()).toList());
	}

	private static int itemsAround(PiAgentClientGameTests.Scenarios s, BlockPos pos, double radius) {
		s.ctx.waitTicks(3);
		return s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(radius), ItemEntity::isAlive).size());
	}
}
