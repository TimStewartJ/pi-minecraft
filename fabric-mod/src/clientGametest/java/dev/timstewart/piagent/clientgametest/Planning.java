package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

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
