package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/**
 * Plans as finish lines: a job carries a plan (parts: boxes and spots, later ones winning, {@code only} and {@code keep}),
 * build works toward it a limited number of spots per call (removals top layer down through collect_block's digging,
 * then placements), and the job's progress is measured from the world in its review and the status.
 */
final class Planning {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Planning() {
	}

	private static String pos(BlockPos pos) {
		return "{\"x\":%d,\"y\":%d,\"z\":%d}".formatted(pos.getX(), pos.getY(), pos.getZ());
	}

	private static String box(BlockPos from, BlockPos to, String rest) {
		return "{\"from\":%s,\"to\":%s,%s}".formatted(pos(from), pos(to), rest);
	}

	private static List<BlockPos> between(BlockPos a, BlockPos b) {
		List<BlockPos> list = new ArrayList<>();
		BlockPos.betweenClosed(a, b).forEach(pos -> list.add(pos.immutable()));
		return list;
	}

	private static List<BlockPos> notOf(PiAgentClientGameTests.Scenarios s, List<BlockPos> spots, Block block) {
		return s.server.computeOnServer(srv -> spots.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(block)).toList());
	}

	/**
	 * A wall the bot built itself, in an area it protects, is no scaffolding: shut in behind it, a plan for a block outside
	 * does not break out through it (live, Dobby 2026-12-23: after leaves on a tree its build went through three blocks of
	 * the castle it had built, 22 blocks off, inside a protected area). Without the area it may, and does.
	 */
	static void ownBuildProtected(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos c = s.area;
		BlockPos target = c.offset(-6, 0, 0);
		List<BlockPos> own = List.of(c.offset(-2, 0, 0), c.offset(-2, 1, 0));
		s.command("fill %d %d %d %d %d %d minecraft:bedrock hollow", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 2, GROUND, c.getZ(), c.getX() - 2, GROUND + 1, c.getZ());
		// buried: only to such a block does the work dig its way
		s.command("fill %d %d %d %d %d %d minecraft:stone", target.getX() - 1, GROUND, target.getZ() - 1, target.getX() + 1, GROUND + 1, target.getZ() + 1);
		s.command("setblock %d %d %d minecraft:dirt", target.getX(), target.getY(), target.getZ());
		s.waitForBlock(target, Blocks.DIRT);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 2), new ItemStack(Items.IRON_AXE), new ItemStack(Items.IRON_PICKAXE));
		try {
			for (BlockPos pos : own) {
				Api.Response put = s.api.act("{\"type\":\"place_block\",\"position\":%s,\"item\":\"oak_planks\"}", pos(pos));
				Check.that(put.ok(), "shut the gap: %s", put.json());
			}
			s.ctx.waitTicks(10);
			for (boolean guarded : new boolean[] {true, false}) {
				Api.Response area = s.api.act(guarded ? "{\"type\":\"area_policy\",\"areas\":[{\"name\":\"home\",\"kind\":\"protect\",\"from\":%s,\"to\":%s}]}" : "{\"type\":\"area_policy\",\"areas\":[]}",
					pos(c.offset(-2, -1, -2)), pos(c.offset(2, 3, 2)));
				Check.that(area.ok(), "areas: %s", area.json());
				Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":[%s],\"timeoutMs\":20000}", box(target, target, "\"block\":\"air\""));
				PiAgentClientGameTests.LOG.info("own build, {}: {}", guarded ? "protected" : "not protected", built.message());
				if (guarded) {
					Check.equal("its own wall broken in its protected area", notOf(s, own, Blocks.OAK_PLANKS), List.of());
				} else {
					Check.that(built.ok(), "not a plan it can work: %s", built.json());
					Check.equal("the block outside still there with nothing protected", notOf(s, List.of(target), Blocks.AIR), List.of());
				}
			}
		} finally {
			s.api.act("{\"type\":\"area_policy\",\"areas\":[]}");
			s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 7, GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
			s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND - 1, c.getZ() + 2);
		}
	}

	/**
	 * A cellar dug into a mound of dirt as a job with a plan: an air box with the ground above it kept, and a doorway in
	 * from the side. The job's progress starts at 0 of 31 in its answer and the status, the plan is saved with the job,
	 * build job: true works toward it (20 spots a call) until it is done: the room and doorway are air, the kept ground
	 * stands untouched, the dirt was picked up, and the review and the status say 31 of 31.
	 */
	static void cellarWithKeptGround(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos c = s.area.offset(8, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", c.getX() - 3, GROUND, c.getZ() - 3, c.getX() + 3, GROUND + 2, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 3, GROUND + 3, c.getZ() - 3, c.getX() + 3, GROUND + 3, c.getZ() + 3);
		s.command("kill @e[type=minecraft:item]");
		s.waitForBlock(c.offset(3, 3, 3), Blocks.GRASS_BLOCK);
		s.giveOnly(new ItemStack(Items.IRON_SHOVEL));
		List<BlockPos> room = between(c.offset(-1, 0, -1), c.offset(1, 2, 1));
		List<BlockPos> roof = between(c.offset(-1, 3, -1), c.offset(1, 3, 1));
		List<BlockPos> door = between(c.offset(-3, 0, 0), c.offset(-2, 1, 0));
		String plan = "[" + box(c.offset(-1, 0, -1), c.offset(1, 3, 1), "\"block\":\"air\"") + "," + box(c.offset(-1, 3, -1), c.offset(1, 3, 1), "\"keep\":true") + ","
			+ box(c.offset(-3, 0, 0), c.offset(-2, 1, 0), "\"block\":\"air\"") + "]";
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"cellar\",\"plan\":%s}", plan);
		Check.that(begin.ok() && begin.data().getAsJsonObject("progress").get("total").getAsInt() == 31
			&& begin.data().getAsJsonObject("progress").get("done").getAsInt() == 0 && begin.message().contains("0 of 31 as planned"), "begin the job with its plan: %s", begin.json());
		JsonObject status = s.api.get("/status").json().getAsJsonObject("changes");
		Check.that(status != null && status.getAsJsonObject("progress").get("total").getAsInt() == 31, "the status has the job's progress: %s", status);
		Path saved = FabricLoader.getInstance().getConfigDir().resolve("pi-agent-job.json");
		try {
			String text = Files.readString(saved);
			Check.that(text.contains("\"cellar\"") && text.contains("\"runs\""), "the job and its plan are saved: %s", text);
		} catch (java.io.IOException e) {
			throw new AssertionError("the job was not saved to " + saved, e);
		}

		int left = 31;
		for (int call = 0; call < 4 && left > 0; call++) {
			Api.Response built = s.api.act("{\"type\":\"build\",\"job\":true,\"limit\":20,\"timeoutMs\":300000}");
			PiAgentClientGameTests.LOG.info("plan-cellar call {}: {}", call + 1, built.message());
			Check.that(built.ok() && built.data().get("removed").getAsInt() > 0, "work toward the job's plan: %s", built.json());
			Check.that(built.data().get("removed").getAsInt() <= 20 + 4, "more than the limit in one call: %s", built.json());
			left = built.data().getAsJsonObject("progress").get("left").getAsInt();
		}
		Check.equal("spots left", left, 0);
		Check.equal("room not dug", notOf(s, room, Blocks.AIR), List.of());
		Check.equal("doorway not dug", notOf(s, door, Blocks.AIR), List.of());
		Check.equal("kept ground broken", notOf(s, roof, Blocks.GRASS_BLOCK), List.of());
		int dirt = s.serverCount(Items.DIRT);
		Check.that(dirt >= 27, "the dirt was not picked up: %d of 31", dirt);

		Api.Response review = s.api.act("{\"type\":\"job\",\"mode\":\"review\"}");
		Check.that(review.ok() && review.data().getAsJsonObject("progress").get("done").getAsInt() == 31 && review.message().contains("31 of 31 as planned"),
			"the review has the job's progress: %s", review.json());
		JsonObject after = s.api.get("/status").json().getAsJsonObject("changes").getAsJsonObject("progress");
		Check.that(after.get("done").getAsInt() == 31 && after.get("left").getAsInt() == 0 && !after.has("leftLowestY"), "the status after: %s", after);
		Api.Response again = s.api.act("{\"type\":\"build\",\"job\":true}");
		Check.that(again.ok() && again.data().get("removed").getAsInt() == 0 && again.message().contains("all done"), "a finished plan: %s", again.json());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		Api.Response none = s.api.act("{\"type\":\"build\",\"job\":true}");
		Check.that(!none.ok() && none.message().contains("no job is open"), "no job: %s", none.json());

		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 5, GROUND, c.getZ() - 5, c.getX() + 5, GROUND + 5, c.getZ() + 5);
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * A stone block with andesite in its sides: a plan of air with only andesite takes every andesite and nothing else
	 * (and picks it up).
	 */
	static void onlyRule(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos c = s.area.offset(6, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() - 1, GROUND, c.getZ() - 1, c.getX() + 1, GROUND + 1, c.getZ() + 1);
		// in the bottom course: what they drop lands on the ground beside the block, not on top of it out of reach
		List<BlockPos> andesite = List.of(c.offset(-1, 0, 0), c.offset(1, 0, 1), c.offset(0, 0, -1), c.offset(1, 0, -1));
		s.setBlocks(Blocks.ANDESITE, andesite.toArray(BlockPos[]::new));
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		List<BlockPos> stone = new ArrayList<>(between(c.offset(-1, 0, -1), c.offset(1, 1, 1)));
		stone.removeAll(andesite);
		String part = box(c.offset(-1, 0, -1), c.offset(1, 1, 1), "\"block\":\"air\",\"only\":\"andesite\"");
		Api.Response preview = s.api.act("{\"type\":\"build\",\"preview\":true,\"parts\":[%s]}", part);
		Check.that(preview.ok() && preview.data().getAsJsonObject("progress").get("total").getAsInt() == 4 && preview.message().contains("to remove 4 (4 andesite)"),
			"preview: %s", preview.json());
		Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":[%s],\"timeoutMs\":120000}", part);
		Check.that(built.ok() && built.data().get("removed").getAsInt() == 4 && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0,
			"take the andesite: %s", built.json());
		Check.equal("andesite left", notOf(s, andesite, Blocks.AIR), List.of());
		Check.equal("stone broken", notOf(s, stone, Blocks.STONE), List.of());
		int carried = s.serverCount(Items.ANDESITE);
		int lying = built.data().has("itemsLying") && built.data().getAsJsonObject("itemsLying").has("andesite")
			? built.data().getAsJsonObject("itemsLying").get("andesite").getAsInt() : 0;
		// a drop can land on top of the block, out of reach: the answer says so
		Check.that(carried >= 3 && carried + lying >= 4, "andesite picked up %d, said to be lying %d: %s", carried, lying, built.json());
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 2, GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * The ground of a real quarry (a benchmark's, where it fell 7 blocks working the plan): a 10 by 10 box five deep from
	 * the grass down, with a natural hollow in it going three further down. Layers from the top, rows north to south,
	 * columns west to east: A grass, B dirt, C stone, D coal ore, . air.
	 */
	private static final String[][] QUARRY = {
		{"AAAABBBBBB", "AAA.ABBBBB", "AA...BBBBB", "A.....BBBB", "A......BBB", "AA....BBBB", "ABA..BBBBB", "BBBA.BBBBB", "BBBBBBBBBB", "BBBBBBBBBB"},
		{"BBBBBBBBBC", "BBBA.BBBBB", "BBA..BBBBB", "BA.....BBB", "BA.....BBB", "BBA...BBBB", "BBBA..BBBB", "BBBB.BBBBB", "BBBBBBBBBB", "BBBBBBBBBC"},
		{"BBBBBBBBCC", "BBBB.BBBBC", "BBB...BBBC", "BBA....BBC", "BBA.....BB", "BBB....BBB", "BBBB..BBBC", "BBBBA.BBBC", "BBBBBBBCCC", "BBBBBBCCCC"},
		{"BBBBCCCCCC", "BBBBA.CCCC", "BBBA...CCC", "BBB.....CC", "BBB.....CC", "BBBA...CCC", "BCBBA.CCCC", "CCCBBACCCC", "CCCCCCCCCC", "CCCCCCCCCC"},
		{"CCCCCCCCCC", "CCCBB..CCC", "CCBB....CC", "CBBA.....C", "CBBA....CC", "CCBBA..CCC", "CCCBBA.CCC", "CCCCBBCCCC", "CCCCCCCCCC", "CCCCCCCDCC"},
		// the hollow below the quarry's floor
		{"CCCCCCCCCC", "CCCCC..CCC", "CCCC....CC", "CCCCC....C", "CCCCA...CC", "CCCCC..CCC", "CCCCCC.CCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC"},
		{"CCCCCCCCCC", "CCCCCCCCCC", "CCCCC..CCC", "CCCCC..CCC", "CCCCC..CCC", "CCCCC..CCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC"},
		{"CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCC..CCC", "CCCCC..CCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC", "CCCCCCCCCC"},
	};

	/**
	 * Digging out that quarry's top three layers as a job (an air box from the grass down) from its rim, 64 spots a build
	 * call: the bot works from the rim and inside, the hollow open below, never falls more than three blocks (no fall
	 * damage, no long drop seen on the server) and the plan gets done.
	 */
	static void quarryNoFall(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos q = s.area.offset(-4, 0, -5);
		int top = GROUND + QUARRY.length - 1;
		s.command("fill %d %d %d %d %d %d minecraft:stone", q.getX() - 6, GROUND, q.getZ() - 5, q.getX() + 14, top - 3, q.getZ() + 14);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", q.getX() - 6, top - 2, q.getZ() - 5, q.getX() + 14, top - 1, q.getZ() + 14);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", q.getX() - 6, top, q.getZ() - 5, q.getX() + 14, top, q.getZ() + 14);
		s.server.runOnServer(srv -> {
			for (int layer = 0; layer < QUARRY.length; layer++) {
				for (int row = 0; row < 10; row++) {
					for (int col = 0; col < 10; col++) {
						Block block = switch (QUARRY[layer][row].charAt(col)) {
							case 'A' -> Blocks.GRASS_BLOCK;
							case 'B' -> Blocks.DIRT;
							case 'D' -> Blocks.COAL_ORE;
							case '.' -> Blocks.AIR;
							default -> Blocks.STONE;
						};
						srv.overworld().setBlock(q.offset(col, top - layer - GROUND, row), block.defaultBlockState(), 2);
					}
				}
			}
		});
		s.command("kill @e[type=minecraft:item]");
		s.waitForBlock(q.offset(7, top - GROUND - 4, 9), Blocks.COAL_ORE);
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.IRON_SHOVEL), new ItemStack(Items.TORCH, 32),
			new ItemStack(Items.BREAD, 16));
		Check.that(s.api.act("{\"type\":\"inventory_policy\",\"rules\":[{\"match\":\"dirt, cobblestone, coal\",\"carry\":\"all\"}]}").ok(), "carry what it digs");
		s.standOn(q.offset(-4, top - GROUND, 5));
		String plan = "[" + box(q.offset(0, top - GROUND - 2, 0), q.offset(9, top - GROUND, 9), "\"block\":\"air\",\"only\":\"stone,dirt,grass_block,coal_ore\"") + "]";
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"quarry\",\"plan\":%s}", plan);
		Check.that(begin.ok(), "begin the quarry job: %s", begin.json());
		long after = s.lastEventSeq();
		List<String> falls = new ArrayList<>();
		int left = begin.data().getAsJsonObject("progress").get("total").getAsInt();
		for (int call = 1; call <= 8 && left > 0 && falls.isEmpty(); call++) {
			double[] fallen = {0};
			CompletableFuture<HttpResponse<String>> pending = s.api.actLater("{\"type\":\"build\",\"job\":true,\"limit\":64,\"timeoutMs\":300000}");
			while (!pending.isDone()) {
				fallen[0] = Math.max(fallen[0], s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
				s.ctx.waitTick();
			}
			Api.Response built = s.api.await(pending);
			PiAgentClientGameTests.LOG.info("plan-quarry call {}: {}", call, built.message());
			if (fallen[0] > 3.5) {
				falls.add(String.format(Locale.ROOT, "call %d fell %.1f blocks: %s", call, fallen[0], built.message()));
			}
			Check.that(built.ok() || !falls.isEmpty(), "work the quarry: %s", built.json());
			left = built.data().getAsJsonObject("progress").get("left").getAsInt();
		}
		JsonObject hurt = s.findEvent(after, "hurt");
		if (hurt != null) {
			falls.add("hurt: " + hurt);
		}
		Check.that(falls.isEmpty(), "fell digging the quarry: %s", String.join("; ", falls));
		Check.equal("quarry spots left", left, 0);
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * The fall in that quarry, every time: a job's spot over a two-wide hole eight deep, dug from its rim beside a wall
	 * two high, with what earlier digging dropped lying behind the wall. Going for it the bot walks into the wall at the
	 * hole's edge, held there with its push toward the hole; a jump up the wall would carry it over (before, it jumped
	 * and fell), and the edge holding must count the wall stopping it (pressed into the wall it walked off). It must
	 * stay on the rim, unhurt, with the spot dug and the job done.
	 */
	static void rimNoFall(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(8);
		BlockPos c = s.area.offset(3, 0, 0);
		int feet = GROUND + 8;
		s.fill(Blocks.STONE, c.offset(-3, 0, -4), c.offset(5, 7, 4));
		s.fill(Blocks.AIR, c.offset(-1, 0, 0), c.offset(0, 7, 2));
		s.fill(Blocks.STONE, c.offset(-1, 8, -1), c.offset(2, 9, -1));
		BlockPos spot = c.offset(0, 6, 1);
		s.setBlocks(Blocks.DIRT, spot);
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.IRON_SHOVEL));
		s.standOn(c.offset(1, 7, 0));
		s.command("summon minecraft:item %.2f %d %.2f {Item:{id:\"minecraft:dirt\",count:1},Motion:[0.0,0.0,0.0]}", c.getX() - 1.5, feet, c.getZ() - 1.4);
		AABB around = new AABB(c.getX() - 4, c.getY(), c.getZ() - 4, c.getX() + 5, c.getY() + 12, c.getZ() + 5);
		s.ctx.waitFor(mc -> !mc.level.getEntitiesOfClass(ItemEntity.class, around).isEmpty(), 100);
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"rim\",\"plan\":[%s]}", box(spot, spot, "\"block\":\"air\""));
		Check.that(begin.ok(), "begin the job: %s", begin.json());
		long after = s.lastEventSeq();
		double[] lowest = {Double.MAX_VALUE};
		Api.Response built = s.actWatchingY(lowest, "{\"type\":\"build\",\"job\":true,\"timeoutMs\":60000}");
		Check.that(lowest[0] > feet - 0.5, "fell into the hole (lowest y %.1f, rim at %d): %s", lowest[0], feet, built.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt on the rim: %s; %s", hurt, built.json());
		Check.that(built.ok() && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0 && s.serverAir(spot), "dig the job's spot: %s", built.json());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * What a quarry leaves once its lower layers are dug: a pit nine across and seven deep with a way down cut into its
	 * north wall, and left in it a bridge strip three long hanging over the middle of the pit at the top layer, and two
	 * blocks stuck to the east wall low down. The strip's middle block is out of reach from the rims and the steps (four
	 * across and more) and from the pit floor (five up); the wall blocks are out of reach from the rim. A player goes down to the floor for the wall blocks and
	 * puts a block or two under itself there to reach the strip, then takes them away. The job's spots all get dug, the
	 * bot never falls more than three blocks and is not hurt, and no foothold is left standing.
	 */
	static void pitReach(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos c = s.area.offset(-2, 0, -3);
		s.fill(Blocks.STONE, c.offset(-4, 0, -4), c.offset(12, 6, 12));
		s.fill(Blocks.AIR, c, c.offset(8, 6, 8));
		// the way down: steps one block apart along the north side
		for (int i = 0; i <= 6; i++) {
			s.fill(Blocks.AIR, c.offset(i, 6 - i, -1), c.offset(i, 6, -1));
		}
		List<BlockPos> strip = List.of(c.offset(3, 6, 4), c.offset(4, 6, 4), c.offset(5, 6, 4));
		List<BlockPos> wall = List.of(c.offset(8, 1, 6), c.offset(8, 2, 6));
		List<BlockPos> spots = new ArrayList<>(strip);
		spots.addAll(wall);
		s.setBlocks(Blocks.STONE, spots.toArray(BlockPos[]::new));
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.COBBLESTONE, 16), new ItemStack(Items.BREAD, 8));
		s.standOn(c.offset(-2, 6, 4));
		String plan = "[" + box(c, c.offset(8, 6, 8), "\"block\":\"air\",\"only\":\"stone\"") + "]";
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"pit\",\"plan\":%s}", plan);
		Check.that(begin.ok() && begin.data().getAsJsonObject("progress").get("total").getAsInt() == spots.size(), "begin the pit job: %s", begin.json());
		long after = s.lastEventSeq();
		double[] fallen = {0};
		CompletableFuture<HttpResponse<String>> pending = s.api.actLater("{\"type\":\"build\",\"job\":true,\"timeoutMs\":240000}");
		while (!pending.isDone()) {
			fallen[0] = Math.max(fallen[0], s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("plan-pit-reach: {}", built.json());
		Check.that(fallen[0] <= 3.5, "fell %.1f blocks: %s", fallen[0], built.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt in the pit: %s; %s", hurt, built.json());
		Check.that(built.ok() && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0, "dig every spot: %s", built.json());
		Check.equal("spots not dug", notOf(s, spots, Blocks.AIR), List.of());
		List<BlockPos> inPit = between(c, c.offset(8, 6, 8));
		Check.equal("footholds left in the pit", notOf(s, inPit, Blocks.AIR), List.of());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * A narrow ledge in a pit eight deep: two blocks of the job's stone one above the other against the west wall, the
	 * top of the ledge three below the rim and the pit floor four below the lower block. Going for the top block the bot
	 * drops the safe three from the rim onto the ledge, breaks the block under its feet and lands on the lower one, from
	 * which every way down is a drop of four or more (before: it gave up on it, "would drop 4 blocks"). A player gets
	 * down without the fall (digs a step down beside it, or puts a carried block down as a step) and breaks the rest from
	 * below. Both spots get dug, the bot never falls more than three blocks and is not hurt, and no foothold is left in
	 * the pit.
	 */
	static void ledgeDown(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos c = s.area.offset(-3, 0, -3);
		s.fill(Blocks.STONE, c.offset(-4, 0, -4), c.offset(10, 8, 10));
		s.fill(Blocks.AIR, c.offset(0, 1, 0), c.offset(6, 8, 6));
		BlockPos upper = c.offset(0, 5, 3);
		BlockPos lower = c.offset(0, 4, 3);
		List<BlockPos> spots = List.of(upper, lower);
		s.setBlocks(Blocks.STONE, spots.toArray(BlockPos[]::new));
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.COBBLESTONE, 16), new ItemStack(Items.BREAD, 8));
		s.standOn(c.offset(-3, 8, 3));
		String plan = "[" + box(c.offset(0, 1, 0), c.offset(6, 8, 6), "\"block\":\"air\",\"only\":\"stone\"") + "]";
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"ledge\",\"plan\":%s}", plan);
		Check.that(begin.ok() && begin.data().getAsJsonObject("progress").get("total").getAsInt() == spots.size(), "begin the ledge job: %s", begin.json());
		long after = s.lastEventSeq();
		double[] fallen = {0};
		CompletableFuture<HttpResponse<String>> pending = s.api.actLater("{\"type\":\"build\",\"job\":true,\"timeoutMs\":180000}");
		while (!pending.isDone()) {
			fallen[0] = Math.max(fallen[0], s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("plan-ledge-down: {}", built.json());
		Check.that(fallen[0] <= 3.5, "fell %.1f blocks: %s", fallen[0], built.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt getting off the ledge: %s; %s", hurt, built.json());
		Check.that(built.ok() && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0, "dig every spot: %s", built.json());
		Check.equal("spots not dug", notOf(s, spots, Blocks.AIR), List.of());
		Check.equal("footholds left in the pit", notOf(s, between(c.offset(0, 1, 0), c.offset(6, 8, 6)), Blocks.AIR), List.of());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.command("kill @e[type=minecraft:item]");
	}

	/** Holes in the grass: a floor plan of stone with only air fills the holes and leaves the grass. */
	static void floorOnlyAir(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos c = s.area.offset(5, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND - 1, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ() - 3, c.getX() + 3, GROUND + 3, c.getZ() + 3);
		List<BlockPos> holes = List.of(c.offset(0, -1, 0), c.offset(1, -1, 0), c.offset(-2, -1, 2), c.offset(2, -1, -1));
		s.setBlocks(Blocks.AIR, holes.toArray(BlockPos[]::new));
		s.giveOnly(new ItemStack(Items.STONE, 8));
		List<BlockPos> grass = new ArrayList<>(between(c.offset(-2, -1, -2), c.offset(2, -1, 2)));
		grass.removeAll(holes);
		String part = box(c.offset(-2, -1, -2), c.offset(2, -1, 2), "\"block\":\"stone\",\"only\":\"air\"");
		Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":[%s],\"timeoutMs\":120000}", part);
		Check.that(built.ok() && built.data().get("placed").getAsInt() == 4 && built.data().get("removed").getAsInt() == 0
			&& built.data().getAsJsonObject("progress").get("total").getAsInt() == 4, "fill the holes: %s", built.json());
		Check.equal("holes not filled", notOf(s, holes, Blocks.STONE), List.of());
		Check.equal("grass changed", notOf(s, grass, Blocks.GRASS_BLOCK), List.of());
		Check.equal("stone left", s.serverCount(Items.STONE), 4);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND - 1, c.getZ() + 3);
	}
}
