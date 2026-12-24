package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * The bot sees and mends what it changes: the change ledger (dug, placed, trampled) with jobs and their review, undo,
 * filling holes, builds that follow the ground or only fill, how a block lies (exposed or buried) and collecting the
 * open ones first, felling a tall tree with nothing but its logs to climb on, and the map picture.
 */
final class Mess {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Mess() {
	}

	private static String pos(BlockPos pos) {
		return "{\"x\":%d,\"y\":%d,\"z\":%d}".formatted(pos.getX(), pos.getY(), pos.getZ());
	}

	/** The test world outlives a run: put this scenario's patch of superflat back first (grass, dirt, air above). */
	private static void freshGround(PiAgentClientGameTests.Scenarios s) {
		BlockPos a = s.area.offset(-14, 0, -14);
		BlockPos b = s.area.offset(14, 0, 14);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", a.getX(), GROUND - 3, a.getZ(), b.getX(), GROUND - 2, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), GROUND - 1, a.getZ(), b.getX(), GROUND - 1, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), GROUND, a.getZ(), b.getX(), GROUND + 14, b.getZ());
		s.command("kill @e[type=minecraft:item]");
	}

	private static Block serverBlock(PiAgentClientGameTests.Scenarios s, BlockPos pos) {
		return s.server.computeOnServer(srv -> srv.overworld().getBlockState(pos).getBlock());
	}

	/**
	 * Digging two blocks of a pit and putting a block down go into the ledger, tagged with the job; the job's review
	 * points out the block placed outside its area; undo fills the pit (dirt for the grass it carries no grass for) and
	 * takes the block away, after which nothing is listed.
	 */
	static void ledgerAndUndo(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.IRON_SHOVEL), new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.COBBLESTONE, 4), new ItemStack(Items.DIRT, 4));
		BlockPos top = s.area.offset(4, -1, 0);
		BlockPos below = s.area.offset(4, -2, 0);
		BlockPos placed = s.area.offset(2, 0, 2);
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"pit\",\"from\":%s,\"to\":%s}", pos(s.area.offset(3, -3, -1)), pos(s.area.offset(5, 0, 1)));
		Check.that(begin.ok(), "begin the job: %s", begin.json());
		for (BlockPos dig : List.of(top, below)) {
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":%s}", pos(dig));
			Check.that(dug.ok(), "dig %s: %s", dig, dug.json());
		}
		s.placeAndCheck(placed, Blocks.COBBLESTONE);
		s.ctx.waitTicks(10);

		// the ledger outlives a test run (the world does not), so keep to this job
		Api.Response changes = s.api.act("{\"type\":\"changes\",\"radius\":10,\"job\":\"pit\"}");
		Check.that(changes.ok() && changes.data().get("spots").getAsInt() == 3, "the ledger: %s", changes.json());
		JsonObject kinds = changes.data().getAsJsonObject("byKind");
		Check.that(kinds.get("dug").getAsInt() == 2 && kinds.get("placed").getAsInt() == 1, "dug and placed: %s", changes.json());
		JsonObject status = s.api.get("/status").json().getAsJsonObject("changes");
		Check.that(status != null && status.get("job").getAsString().equals("pit"), "status changes: %s", status);

		Api.Response review = s.api.act("{\"type\":\"job\",\"mode\":\"review\"}");
		Check.that(review.ok() && review.data().getAsJsonArray("outside").size() == 1 && !review.data().get("tidy").getAsBoolean(),
			"the review points at the block outside the area: %s", review.json());

		Api.Response preview = s.api.act("{\"type\":\"undo\",\"radius\":10,\"job\":\"pit\",\"preview\":true}");
		Check.that(preview.ok() && preview.message().contains("preview"), "undo preview: %s", preview.json());
		Check.equal("the preview changed nothing", serverBlock(s, placed), Blocks.COBBLESTONE);

		Api.Response undo = s.api.act("{\"type\":\"undo\",\"radius\":10,\"job\":\"pit\",\"timeoutMs\":90000}");
		Check.that(undo.ok(), "undo: %s", undo.json());
		Check.that(undo.data().has("substituted"), "undo says the grass became dirt: %s", undo.json());
		Check.equal("the pit's bottom", serverBlock(s, below), Blocks.DIRT);
		Check.that(Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK).contains(serverBlock(s, top)), "the pit's top is %s", serverBlock(s, top));
		Check.equal("the placed block", serverBlock(s, placed), Blocks.AIR);
		s.ctx.waitTicks(10);
		Api.Response after = s.api.act("{\"type\":\"changes\",\"radius\":10,\"job\":\"pit\"}");
		Check.that(after.ok() && after.data().get("spots").getAsInt() == 0, "nothing listed after the undo: %s", after.json());
		Api.Response finish = s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
		Check.that(finish.ok() && finish.data().getAsJsonArray("outside").isEmpty(), "finish: %s", finish.json());
	}

	/** A single-cell review/undo must not swallow nearby work or miss wall-mounted variants. */
	static void ledgerBoxEdges(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.STONE_BRICKS, 8), new ItemStack(Items.TORCH, 2));
		BlockPos base = s.area.offset(2, 0, -1);
		BlockPos light = base.above();
		BlockPos wall = s.area.offset(2, 2, 1);
		s.setBlocks(Blocks.STONE, wall);
		s.waitForBlock(wall, Blocks.STONE);
		String box = "\"from\":%s,\"to\":%s".formatted(pos(light), pos(light));
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"light\",%s}", box).ok(), "begin light job");
		Api.Response use = s.api.act("{\"type\":\"activate_block_direct\",\"item\":\"torch\",\"position\":%s,\"face\":\"west\"}", pos(wall));
		Check.that(use.ok() && serverBlock(s, wall.west()) == Blocks.WALL_TORCH, "wall light placed: %s", use.json());
		List<BlockPos> neighbors = List.of(base, base.west(), base.north(), base.east(), base.south());
		for (BlockPos p : neighbors) s.placeAndCheck(p, Blocks.STONE_BRICKS);
		s.placeAndCheck(light, Blocks.TORCH);
		s.ctx.waitTicks(10);
		Api.Response report = s.api.act("{\"type\":\"job\",\"mode\":\"review\"}");
		Api.Response preview = s.api.act("{\"type\":\"undo\",%s,\"preview\":true}", box);
		Api.Response mounted = s.api.act("{\"type\":\"changes\",\"job\":\"light\",\"from\":%s,\"to\":%s}", pos(wall.west()), pos(wall.west()));
		int outside = report.data().getAsJsonArray("outside").asList().stream().mapToInt(t -> t.getAsJsonObject().get("blocks").getAsInt()).sum();
		Check.that(report.data().getAsJsonObject("inside").get("placed").getAsInt() == 1 && outside == 6
			&& preview.data().get("changedSpots").getAsInt() == 1 && mounted.data().getAsJsonArray("list").toString().contains("wall_torch"),
			"one standing light inside, five bricks and a wall light outside; review %s, undo %s, wall %s", report.json(), preview.json(), mounted.json());
		Check.that(s.api.act("{\"type\":\"undo\",%s}", box).ok(), "undo one light");
		Check.equal("only the standing light removed", serverBlock(s, light), Blocks.AIR);
		for (BlockPos p : neighbors) Check.equal("kept " + p, serverBlock(s, p), Blocks.STONE_BRICKS);
		Check.equal("kept the wall light", serverBlock(s, wall.west()), Blocks.WALL_TORCH);
		s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
	}

	/** History at a spot is not damage by this build or job. A real loss of an earlier placement is. */
	static void ledgerReusedSpots(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.IRON_SHOVEL), new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.DIRT, 16),
			new ItemStack(Items.STONE_BRICKS, 8));
		BlockPos scaffold = s.area.offset(2, 0, 0);
		BlockPos target = scaffold.above(2);
		BlockPos marker = s.area.offset(-2, 0, 1);
		s.setBlocks(Blocks.SNOW_BLOCK, scaffold);
		s.waitForBlock(scaffold, Blocks.SNOW_BLOCK);
		Check.that(s.api.act("{\"type\":\"dig_block\",\"position\":%s}", pos(scaffold)).ok(), "clear the old snow");
		s.placeAndCheck(marker, Blocks.STONE_BRICKS);
		s.ctx.waitTicks(10);
		Check.equal("air before the job", serverBlock(s, scaffold), Blocks.AIR);
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"span\",\"from\":%s,\"to\":%s}", pos(target), pos(target)).ok(), "begin job");
		Api.Response built = s.api.act("{\"type\":\"build\",\"blocks\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"stone_bricks\"}]}",
			target.getX(), target.getY(), target.getZ());
		s.ctx.waitTicks(10);
		Check.equal("beam placed", serverBlock(s, target), Blocks.STONE_BRICKS);
		Check.equal("lower support gone", serverBlock(s, scaffold), Blocks.AIR);
		Check.equal("upper support gone", serverBlock(s, scaffold.above()), Blocks.AIR);
		Api.Response clean = s.api.act("{\"type\":\"job\",\"mode\":\"review\"}");
		Check.that(s.api.act("{\"type\":\"dig_block\",\"position\":%s}", pos(marker)).ok(), "remove the earlier marker");
		s.ctx.waitTicks(10);
		Check.equal("marker actually missing", serverBlock(s, marker), Blocks.AIR);
		Api.Response damage = s.api.act("{\"type\":\"changes\",\"job\":\"span\",\"from\":%s,\"to\":%s}", pos(marker), pos(marker));
		Check.that(built.ok() && built.data().get("brokenOutsidePlan").getAsInt() == 0 && clean.data().getAsJsonArray("outside").isEmpty()
			&& damage.data().get("spots").getAsInt() == 1 && damage.data().getAsJsonObject("byKind").has("dug"),
			"server: support air before and after, earlier brick missing; build %s, review %s, marker %s", built.json(), clean.json(), damage.json());
		Api.Response undo = s.api.act("{\"type\":\"undo\",\"job\":\"span\",\"what\":\"dug\"}");
		Check.that(undo.ok(), "job undo: %s", undo.json());
		s.ctx.waitTicks(10);
		Check.equal("older marker restored", serverBlock(s, marker), Blocks.STONE_BRICKS);
		Check.equal("older excavation left alone", serverBlock(s, scaffold), Blocks.AIR);
		Api.Response global = s.api.act("{\"type\":\"changes\",\"from\":%s,\"to\":%s}", pos(scaffold), pos(scaffold));
		Check.that(global.data().getAsJsonArray("list").toString().contains("snow_block"), "global history retained: %s", global.json());
		Api.Response finish = s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
		Check.that(finish.data().getAsJsonArray("outside").isEmpty(), "no damage after repair: %s", finish.json());
		Api.Response closed = s.api.act("{\"type\":\"changes\",\"job\":\"span\",\"radius\":10}");
		Check.that(closed.data().get("spots").getAsInt() == 1, "only the new beam belongs to the finished job: %s", closed.json());

		// Positive control: digging to the buried block must break the earlier brick that covers it.
		BlockPos buried = marker.below();
		s.fill(Blocks.BEDROCK, buried.offset(-1, -1, -1), buried.offset(1, 0, 1));
		s.setBlocks(Blocks.STONE, buried);
		s.waitForBlock(buried, Blocks.STONE);
		Api.Response excavated = s.api.act("{\"type\":\"build\",\"parts\":[{\"from\":%s,\"to\":%s,\"block\":\"air\"}]}", pos(buried), pos(buried));
		Check.that(excavated.ok() && serverBlock(s, buried) == Blocks.AIR && serverBlock(s, marker) == Blocks.AIR,
			"the worker broke through the earlier brick: %s", excavated.json());
		Check.that(excavated.data().get("brokenOutsidePlan").getAsInt() == 1
			&& excavated.data().getAsJsonArray("brokenOutsidePlanAt").get(0).getAsJsonObject().get("was").getAsString().equals("stone_bricks"),
			"real loss reported even when it brings the lifetime change back to zero: %s", excavated.json());
	}

	/**
	 * Two holes (a 3x3 pit three deep, a shallow ragged one) and a pond: building the holes' boxes with onlyEmpty
	 * (the agent's own way to fill a hole) previews what it needs, then fills them level with the ground, leaving the pond
	 * and putting nothing above the ground.
	 */
	static void fillHoles(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.DIRT, 48));
		BlockPos a = s.area.offset(4, -1, -1);
		BlockPos b = s.area.offset(6, -3, 1);
		s.command("fill %d %d %d %d %d %d minecraft:air", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:air", s.area.getX() - 5, GROUND - 1, s.area.getZ() + 3, s.area.getX() - 4, GROUND - 1, s.area.getZ() + 5);
		BlockPos deep = s.area.offset(-5, -2, 4);
		s.setBlocks(Blocks.AIR, deep);
		BlockPos pond = s.area.offset(-5, -1, -4);
		s.setBlocks(Blocks.WATER, pond, s.area.offset(-4, -1, -4));
		s.waitForBlock(b, Blocks.AIR);
		// the agent's way to fill a hole: build the box of it, up to the ground's height, only where nothing is
		String boxes = "[{\"from\":%s,\"to\":%s,\"block\":\"dirt\"},{\"from\":%s,\"to\":%s,\"block\":\"dirt\"}]".formatted(
			pos(s.area.offset(3, -3, -2)), pos(s.area.offset(7, -1, 2)), pos(s.area.offset(-6, -2, 2)), pos(s.area.offset(-3, -1, 6)));
		String blocks = boxBlocks(boxes);

		Api.Response preview = s.api.act("{\"type\":\"build\",\"onlyEmpty\":true,\"preview\":true,\"blocks\":%s}", blocks);
		Check.that(preview.ok() && preview.data().getAsJsonObject("place").get("dirt").getAsInt() == 27 + 6 + 1, "preview: %s", preview.json());

		Api.Response filled = s.api.act("{\"type\":\"build\",\"onlyEmpty\":true,\"timeoutMs\":150000,\"blocks\":%s}", blocks);
		Check.that(filled.ok(), "fill: %s", filled.json());
		List<BlockPos> holes = new ArrayList<>();
		BlockPos.betweenClosed(a, b).forEach(p -> holes.add(p.immutable()));
		BlockPos.betweenClosed(s.area.offset(-5, -1, 3), s.area.offset(-4, -1, 5)).forEach(p -> holes.add(p.immutable()));
		holes.add(deep);
		List<String> open = s.server.computeOnServer(srv -> holes.stream().filter(p -> srv.overworld().getBlockState(p).isAir()).map(BlockPos::toShortString).toList());
		Check.that(open.isEmpty(), "still open: %s", open);
		Check.equal("the pond", serverBlock(s, pond), Blocks.WATER);
		long above = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(s.area.offset(-8, 0, -8), s.area.offset(8, 0, 8))
			.filter(p -> !srv.overworld().getBlockState(p).isAir()).count());
		Check.equal("blocks put above the ground", above, 0L);
	}

	/** Every block of the boxes, as the build tool's planner expands them (solid fill). */
	private static String boxBlocks(String boxes) {
		StringBuilder out = new StringBuilder("[");
		for (var element : com.google.gson.JsonParser.parseString(boxes).getAsJsonArray()) {
			JsonObject box = element.getAsJsonObject();
			JsonObject from = box.getAsJsonObject("from");
			JsonObject to = box.getAsJsonObject("to");
			for (int x = from.get("x").getAsInt(); x <= to.get("x").getAsInt(); x++) {
				for (int y = from.get("y").getAsInt(); y <= to.get("y").getAsInt(); y++) {
					for (int z = from.get("z").getAsInt(); z <= to.get("z").getAsInt(); z++) {
						out.append(out.length() > 1 ? "," : "").append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"}".formatted(x, y, z, box.get("block").getAsString()));
					}
				}
			}
		}
		return out.append("]").toString();
	}

	/**
	 * A fence given at one height along terraces sits on the ground of each step (followGround); a dirt pad with
	 * onlyEmpty goes round the stone in its middle, which a preview without it says it would break.
	 */
	static void followGroundAndOnlyEmpty(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.OAK_FENCE, 8), new ItemStack(Items.DIRT, 16));
		s.setBlocks(Blocks.STONE, s.area.offset(4, 0, 3), s.area.offset(5, 0, 3), s.area.offset(6, 0, 3), s.area.offset(7, 0, 3),
			s.area.offset(6, 1, 3), s.area.offset(7, 1, 3));
		StringBuilder fence = new StringBuilder();
		for (int dx = 2; dx <= 8; dx++) {
			fence.append(fence.isEmpty() ? "" : ",").append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"oak_fence\"}".formatted(s.area.getX() + dx, GROUND, s.area.getZ() + 3));
		}
		Api.Response built = s.api.act("{\"type\":\"build\",\"followGround\":true,\"timeoutMs\":90000,\"blocks\":[%s]}", fence);
		Check.that(built.ok(), "fence along the steps: %s", built.json());
		int[] heights = {0, 0, 1, 1, 2, 2, 0};
		for (int i = 0; i < heights.length; i++) {
			BlockPos at = s.area.offset(2 + i, heights[i], 3);
			Check.equal("fence at " + at.toShortString(), serverBlock(s, at), Blocks.OAK_FENCE);
		}
		Check.equal("the steps", serverBlock(s, s.area.offset(7, 1, 3)), Blocks.STONE);

		BlockPos stone = s.area.offset(-5, 0, -5);
		s.setBlocks(Blocks.STONE, stone);
		String pad = "{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"dirt\"}";
		StringBuilder blocks = new StringBuilder();
		for (int dx = -6; dx <= -4; dx++) {
			for (int dz = -6; dz <= -4; dz++) {
				blocks.append(blocks.isEmpty() ? "" : ",").append(pad.formatted(s.area.getX() + dx, GROUND, s.area.getZ() + dz));
			}
		}
		Api.Response preview = s.api.act("{\"type\":\"build\",\"preview\":true,\"blocks\":[%s]}", blocks);
		Check.that(preview.ok() && preview.data().getAsJsonObject("wouldBreak").get("stone").getAsInt() == 1, "the preview says it would break the stone: %s", preview.json());
		Check.equal("the preview changed nothing", serverBlock(s, s.area.offset(-6, 0, -6)), Blocks.AIR);
		Api.Response filled = s.api.act("{\"type\":\"build\",\"onlyEmpty\":true,\"timeoutMs\":90000,\"blocks\":[%s]}", blocks);
		Check.that(filled.ok(), "only empty: %s", filled.json());
		Check.equal("the stone in the pad", serverBlock(s, stone), Blocks.STONE);
		long dirt = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(s.area.offset(-6, 0, -6), s.area.offset(-4, 0, -4))
			.filter(p -> srv.overworld().getBlockState(p).is(Blocks.DIRT) || srv.overworld().getBlockState(p).is(Blocks.GRASS_BLOCK)).count());
		Check.that(dirt == 8, "dirt placed round it: %d of 8 (%s)", dirt, filled.json());
	}

	/**
	 * Stone buried under the grass close by and stone lying open further off: find_block says which is which (and
	 * filters to the open one), collecting takes the open one, and a pond's water is a source open to the sky.
	 */
	static void exposedFirst(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos buried = s.area.offset(2, -2, 0);
		BlockPos open = s.area.offset(9, 0, 0);
		BlockPos water = s.area.offset(-3, -1, -3);
		s.setBlocks(Blocks.STONE, buried, open);
		s.setBlocks(Blocks.WATER, water);

		Api.Response both = s.api.act("{\"type\":\"find_block\",\"block\":\"stone\",\"count\":2,\"radius\":16}");
		JsonArray found = both.data().getAsJsonArray("blocks");
		Check.that(both.ok() && found.size() == 2, "find stone: %s", both.json());
		Check.equal("the near stone", found.get(0).getAsJsonObject().get("exposed").getAsString(), "buried");
		Check.equal("the far stone", found.get(1).getAsJsonObject().get("exposed").getAsString(), "sky");
		Api.Response exposed = s.api.act("{\"type\":\"find_block\",\"block\":\"stone\",\"count\":2,\"radius\":16,\"exposed\":true}");
		Check.that(exposed.ok() && exposed.data().getAsJsonArray("blocks").size() == 1
			&& exposed.data().getAsJsonArray("blocks").get(0).getAsJsonObject().getAsJsonObject("position").get("x").getAsInt() == open.getX(),
			"only the open stone: %s", exposed.json());
		Api.Response source = s.api.act("{\"type\":\"find_block\",\"block\":\"water\",\"radius\":16,\"source\":true}");
		JsonObject pond = source.data().getAsJsonArray("blocks").get(0).getAsJsonObject();
		Check.that(pond.get("source").getAsBoolean() && pond.get("openToSky").getAsBoolean(), "the pond: %s", source.json());

		Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":1,\"radius\":16,\"timeoutMs\":60000}");
		Check.that(collected.ok(), "collect: %s", collected.json());
		Check.equal("the open stone", serverBlock(s, open), Blocks.AIR);
		Check.equal("the buried stone", serverBlock(s, buried), Blocks.STONE);
	}

	/** Landing on farmland from a height tramples it, and the ledger says so. */
	static void trampledFarmland(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		BlockPos field = s.area.offset(3, -1, 0);
		// no random ticks: dry farmland turns to dirt by itself now and then
		Gathering.withoutRandomTicks(s, () -> {
			s.setBlocks(Blocks.FARMLAND, field);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), field.getX() + 0.5, GROUND + 3, field.getZ() + 0.5,
				Set.of(), 0, 0, true));
			s.server.waitFor(srv -> srv.overworld().getBlockState(field).is(Blocks.DIRT), 200);
			s.ctx.waitTicks(20);
		});
		Api.Response changes = s.api.act("{\"type\":\"changes\",\"radius\":8}");
		Check.that(changes.ok() && changes.data().getAsJsonArray("list").toString().contains("trampled"), "trampled farmland: %s", changes.json());
	}

	/** The map: a PNG of the right size with the holes and the bot's own changes counted beside it; height mode too. */
	static void mapImage(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.command("fill %d %d %d %d %d %d minecraft:air", s.area.getX() + 3, GROUND - 1, s.area.getZ() + 3, s.area.getX() + 5, GROUND - 2, s.area.getZ() + 5);
		s.waitForBlock(s.area.offset(5, -2, 5), Blocks.AIR);
		Api.Response map = s.api.act("{\"type\":\"map\",\"radius\":16}");
		Check.that(map.ok() && map.data().getAsJsonArray("basins").size() == 1, "map: %s", map.message());
		JsonObject basin = map.data().getAsJsonArray("basins").get(0).getAsJsonObject();
		Check.that(basin.get("waterLevelY").getAsInt() == GROUND - 1 && basin.has("spillsAt") && !basin.has("spillsAtEdgeOfView"), "the pit as a basin: %s", basin);
		byte[] png = Base64.getDecoder().decode(map.data().get("image").getAsString());
		Check.that(png[1] == 'P' && png[2] == 'N' && png[3] == 'G', "not a PNG");
		int width = ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16) | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
		Check.equal("image width", width, 26 + 33 * 8);
		try {
			java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
			Check.that(image != null && image.getHeight() == 9 + 33 * 8, "the PNG does not decode: %s", image);
		} catch (java.io.IOException e) {
			throw new AssertionError("the PNG does not decode", e);
		}
		Api.Response height = s.api.act("{\"type\":\"map\",\"radius\":24,\"mode\":\"height\"}");
		Check.that(height.ok() && height.data().has("heights"), "height map: %s", height.message());

		// looking at a gold block: the point in the middle of the picture is on it
		BlockPos gold = s.area.offset(-6, 1, -2);
		s.setBlocks(Blocks.GOLD_BLOCK, gold);
		Api.Response look = s.api.act("{\"type\":\"view\",\"mode\":\"look\",\"at\":%s}", pos(gold));
		Check.that(look.ok() && look.data().getAsJsonArray("points").size() == 15, "look: %s", look.message());
		JsonObject middle = look.data().getAsJsonArray("points").get(7).getAsJsonObject();
		Check.that(middle.get("sees").getAsString().equals("gold_block"), "the middle of the view is not the gold block: %s", middle);
		Check.equal("looking", look.data().getAsJsonObject("facing").get("towards").getAsString(), "west");
		decodes(look, 384, 216);
		// cut through the pit along x: its columns are two lower than the grass around
		Api.Response slice = s.api.act("{\"type\":\"view\",\"mode\":\"slice\",\"from\":%s,\"to\":%s}", pos(s.area.offset(0, 0, 4)), pos(s.area.offset(8, 0, 4)));
		Check.that(slice.ok() && slice.data().getAsJsonArray("columns").size() == 9, "slice: %s", slice.message());
		var columns = slice.data().getAsJsonArray("columns");
		Check.equal("grass beside the pit", columns.get(1).getAsJsonObject().get("topBlockY").getAsInt(), GROUND - 1);
		Check.equal("the pit's floor", columns.get(4).getAsJsonObject().get("topBlockY").getAsInt(), GROUND - 3);
		Check.equal("seen from", slice.data().get("seenFromThe").getAsString(), "south");
		// the pit's heights as numbers: its middle two lower than the grass
		Api.Response heights = s.api.act("{\"type\":\"view\",\"mode\":\"heights\",\"from\":%s,\"to\":%s}", pos(s.area.offset(2, 0, 2)), pos(s.area.offset(6, 0, 6)));
		Check.that(heights.ok() && heights.data().get("lowest").getAsInt() == GROUND - 3 && heights.data().get("highest").getAsInt() == GROUND - 1, "heights: %s", heights.json());
		String[] rows = heights.data().get("grid").getAsString().split("\n");
		Check.that(rows.length == 6 && rows[3].trim().split("\\s+")[3].equals("0") && rows[1].trim().split("\\s+")[3].equals("2")
			&& !heights.data().get("grid").getAsString().contains("*"), "grid: %s", heights.data().get("grid").getAsString());
		// every block of a box with its exact state: a stair facing west on a top slab
		BlockPos stair = s.area.offset(-3, 1, -3);
		s.command("setblock %d %d %d minecraft:spruce_slab[type=top]", stair.getX(), stair.getY() - 1, stair.getZ());
		s.command("setblock %d %d %d minecraft:spruce_stairs[facing=west]", stair.getX(), stair.getY(), stair.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(stair).is(Blocks.SPRUCE_STAIRS), 100);
		Api.Response blocks = s.api.act("{\"type\":\"view\",\"mode\":\"blocks\",\"from\":%s,\"to\":%s}", pos(stair.offset(-1, -1, -1)), pos(stair.offset(1, 0, 1)));
		String legend = blocks.ok() ? blocks.data().getAsJsonObject("legend").toString() : "";
		Check.that(legend.contains("spruce_stairs[facing=west,half=bottom,shape=straight]") && legend.contains("spruce_slab[type=top]"), "blocks: %s", blocks.json());
		String grid = blocks.data().get("grid").getAsString();
		Check.that(grid.indexOf("y " + stair.getY()) < grid.indexOf("y " + (stair.getY() - 1)) && grid.contains(".A."), "blocks grid: %s", grid);
		s.command("fill %d %d %d %d %d %d minecraft:air", stair.getX(), stair.getY() - 1, stair.getZ(), stair.getX(), stair.getY(), stair.getZ());
	}

	/**
	 * What the client does not hold is not known, and is not told as empty ground: with the server's view at 2 chunks the
	 * bot goes 64 blocks off a box of planks, whose chunk the client then no longer holds. The map draws it black and says
	 * how much is not loaded, and observe notes it. survey_area made while a chunk has not come yet (dropped on the
	 * client, as just after arriving somewhere) says so instead of "no blocks other than terrain". Back there, all is seen.
	 */
	static void notLoadedIsUnknown(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		BlockPos from = s.area.offset(4, 0, 4);
		BlockPos to = s.area.offset(6, 2, 6);
		s.fill(Blocks.OAK_PLANKS, from, to);
		net.minecraft.world.level.ChunkPos box = net.minecraft.world.level.ChunkPos.containing(from);
		int view = s.server.computeOnServer(srv -> srv.getPlayerList().getViewDistance());
		BlockPos off = s.area.offset(0, 0, 64);
		// every claim checked, the failures told together
		List<String> wrong = new ArrayList<>();
		List<String> told = new ArrayList<>();
		try {
			s.server.runOnServer(srv -> srv.getPlayerList().setViewDistance(2));
			teleport(s, off);
			s.ctx.waitFor(mc -> !mc.level.getChunkSource().hasChunk(box.x(), box.z()) && mc.level.getChunkSource().hasChunk(off.getX() >> 4, off.getZ() >> 4), 600);
			s.ctx.waitTicks(10);

			Api.Response map = s.api.act("{\"type\":\"map\",\"radius\":64}");
			told.add("map: " + map.message());
			if (!map.ok() || !map.data().has("notLoaded") || !map.message().contains("not loaded")) {
				wrong.add("the map does not say what is not loaded: " + map.message() + " / " + (map.ok() ? map.data().get("notLoaded") : null));
			}
			JsonObject northWest = map.data().getAsJsonObject("bounds").getAsJsonObject("northWest");
			int scale = map.data().get("pixelsPerBlock").getAsInt();
			try {
				java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(map.data().get("image").getAsString())));
				int x = 26 + (from.getX() + 1 - northWest.get("x").getAsInt()) * scale + scale / 2;
				int y = 9 + (from.getZ() + 1 - northWest.get("z").getAsInt()) * scale + scale / 2;
				if (image.getRGB(x, y) != 0xFF101010) {
					wrong.add("the map where the planks are is not black (not loaded) but " + Integer.toHexString(image.getRGB(x, y)));
				}
			} catch (java.io.IOException e) {
				throw new AssertionError("the map does not decode", e);
			}

			Api.Response observed = s.api.post("/observe", "{\"radius\":64,\"maxBlocks\":8,\"maxEntities\":0}");
			JsonArray notes = observed.json().getAsJsonArray("notes");
			told.add("observe: " + notes);
			if (notes == null || !notes.toString().contains("not loaded")) {
				wrong.add("observe does not note what is not loaded: " + observed.json().get("notes"));
			}
		} finally {
			s.server.runOnServer(srv -> srv.getPlayerList().setViewDistance(view));
		}

		BlockPos near = s.area.offset(0, 0, 20);
		teleport(s, near);
		s.ctx.waitFor(mc -> mc.level.getChunkSource().hasChunk(box.x(), box.z()) && mc.level.getBlockState(from).is(Blocks.OAK_PLANKS), 600);
		s.ctx.runOnClient(mc -> mc.level.getChunkSource().drop(box));
		Api.Response survey = s.api.act("{\"type\":\"survey_area\",\"radius\":24,\"height\":6}");
		if (!survey.ok() || !survey.message().contains("not loaded") || !survey.data().has("notLoaded")) {
			wrong.add("the survey does not say what is not loaded: " + survey.message());
		}

		// the server sends the chunk again only once the bot has been out of view of it
		teleport(s, s.area.offset(0, 0, 400));
		s.ctx.waitFor(mc -> mc.level.getChunkSource().hasChunk(s.area.getX() >> 4, (s.area.getZ() + 400) >> 4), 600);
		s.goToArea();
		Api.Response back = s.api.act("{\"type\":\"survey_area\",\"radius\":16,\"height\":6}");
		Check.that(back.ok() && back.data().getAsJsonArray("structures").size() == 1 && !back.data().has("notLoaded"), "the survey back there: %s", back.message());
		PiAgentClientGameTests.LOG.info("not-loaded-is-unknown: {} / survey: {}", told, survey.message());
		Check.that(wrong.isEmpty(), "%s", String.join("\n", wrong));
	}

	private static void teleport(PiAgentClientGameTests.Scenarios s, BlockPos to) {
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), to.getX() + 0.5, GROUND, to.getZ() + 0.5, Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.player.position().distanceToSqr(to.getX() + 0.5, GROUND, to.getZ() + 0.5) < 0.01, 600);
	}

	private static void decodes(Api.Response response, int width, int height) {
		try {
			java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(response.data().get("image").getAsString())));
			Check.that(image != null && image.getWidth() == width && image.getHeight() == height, "the picture is %s", image);
		} catch (java.io.IOException e) {
			throw new AssertionError("the picture does not decode", e);
		}
	}

	/**
	 * A stone set in the far face of a dirt cube, the bot on the near side: in reach, but out of sight. Digging it (or
	 * collecting it) walks round to where it can be seen, as a player must, rather than breaking it through the dirt,
	 * and the cobblestone ends up carried with the cube untouched.
	 */
	static void digInSight(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos a = s.area.offset(3, 0, -1);
		BlockPos b = s.area.offset(5, 2, 1);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		BlockPos stone = s.area.offset(3, 1, 0);
		s.setBlocks(Blocks.STONE, stone);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 7.5, GROUND, s.area.getZ() + 0.5, Set.of(), 90, 0, true));
		s.ctx.waitFor(mc -> mc.player.getX() > s.area.getX() + 7, 100);
		s.ctx.waitTicks(10);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":%s,\"timeoutMs\":40000}", pos(stone));
		Check.that(dug.ok() && dug.data().get("pickedUp").getAsBoolean(), "dig the stone in sight: %s", dug.json());
		long dirt = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(p -> srv.overworld().getBlockState(p).is(Blocks.DIRT)).count());
		Check.equal("the cube's dirt", dirt, 26L);
		Check.equal("cobblestone carried", s.serverCount(Items.COBBLESTONE), 1);
	}

	/**
	 * Coal lying at the bottom of a one-wide shaft two deep, the bot on the rim a block above it (out of pickup range):
	 * picking it up drops into the shaft as a player would and climbs out again.
	 */
	static void dropInShaft(PiAgentClientGameTests.Scenarios s) {
		dropBelow(s, "shaft");
	}

	/**
	 * Coal sealed in a one-block pocket under the ground, or at the bottom of a hole capped by a block at head height
	 * (as it dug in the field): nowhere to stand near it, so it opens the one block in the way and gets it.
	 */
	static void dropInPocket(PiAgentClientGameTests.Scenarios s) {
		dropBelow(s, "pocket");
		dropBelow(s, "capped");
	}

	private static void dropBelow(PiAgentClientGameTests.Scenarios s, String shape) {
		boolean sealed = !shape.equals("shaft");
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos a = s.area.offset(0, -4, -3);
		BlockPos b = s.area.offset(6, -1, 3);
		s.command("fill %d %d %d %d %d %d minecraft:stone", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		BlockPos bottom = s.area.offset(3, shape.equals("capped") ? -1 : -2, 0);
		BlockPos lid = shape.equals("capped") ? bottom.above(2) : bottom.above();
		s.setBlocks(Blocks.AIR, shape.equals("pocket") ? new BlockPos[] {bottom} : new BlockPos[] {bottom, bottom.above()});
		if (shape.equals("capped")) {
			s.setBlocks(Blocks.STONE, lid);
		}
		s.command("summon minecraft:item %.2f %d %.2f {Item:{id:\"minecraft:coal\",count:1},Motion:[0.0,0.0,0.0]}", bottom.getX() + 0.3, bottom.getY(), bottom.getZ() + 0.7);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 4.3, GROUND, s.area.getZ() + 1.3, Set.of(), 90, 0, true));
		s.ctx.waitFor(mc -> mc.player.getX() > s.area.getX() + 4, 100);
		s.ctx.waitTicks(20);
		Api.Response picked = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":4,\"items\":[\"coal\"],\"timeoutMs\":40000}", pos(bottom));
		Check.that(picked.ok() && picked.data().get("left").getAsInt() == 0, "pick up the coal below: %s", picked.json());
		Check.equal("coal carried", s.serverCount(Items.COAL), 1);
		if (sealed) {
			Check.equal("the block in the way opened", serverBlock(s, lid), Blocks.AIR);
			long dug = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b.above(2)).filter(p -> p.getY() < GROUND && srv.overworld().getBlockState(p).isAir()).count());
			// the pocket and its lid; the capped hole's cap is above the ground
			Check.equal("blocks open below the ground", dug, shape.equals("pocket") ? 2L : 1L);
		}
	}

	/**
	 * Coal on top of a two-high block of stone, out of reach from the ground around it: walking only, pick_up_items
	 * says there is no walkable way (and points at dig); with dig it climbs or digs up and gets it.
	 */
	static void dropOnLedge(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 16));
		BlockPos a = s.area.offset(3, 0, -1);
		BlockPos b = s.area.offset(5, 1, 1);
		s.command("fill %d %d %d %d %d %d minecraft:stone", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		BlockPos top = s.area.offset(4, 2, 0);
		s.command("summon minecraft:item %.2f %d %.2f {Item:{id:\"minecraft:coal\",count:1},Motion:[0.0,0.0,0.0]}", top.getX() + 0.5, top.getY(), top.getZ() + 0.5);
		s.ctx.waitTicks(20);
		Api.Response walking = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":2,\"items\":[\"coal\"],\"timeoutMs\":20000}", pos(top));
		Check.that(!walking.ok() && walking.message().contains("dig"), "walking only, no way up (and dig named): %s", walking.json());
		Api.Response digging = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":2,\"items\":[\"coal\"],\"dig\":true,\"timeoutMs\":40000}", pos(top));
		Check.that(digging.ok() && digging.data().get("left").getAsInt() == 0, "with dig, up and got it: %s", digging.json());
		Check.equal("coal carried", s.serverCount(Items.COAL), 1);
	}

	private static void summonItem(PiAgentClientGameTests.Scenarios s, String item, int count, double x, double y, double z) {
		s.command("summon minecraft:item %.2f %.2f %.2f {Item:{id:\"minecraft:%s\",count:%d},Motion:[0.0,0.0,0.0]}", x, y, z, item, count);
	}

	/** Blocks other than air between two corners, server side. */
	private static long solid(PiAgentClientGameTests.Scenarios s, BlockPos a, BlockPos b) {
		return s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(p -> !srv.overworld().getBlockState(p).isAir()).count());
	}

	/**
	 * Coal at the edge of a one-deep hole, the bot on the rim right over it (its feet on the block beside, the coal out of
	 * pickup range below): it steps down into the hole. Then coal under a boulder at the end of a one-deep trench (a
	 * shallow pocket too low to stand in): it steps down into the trench and takes it from beside. Walking only, nothing
	 * broken or put down.
	 */
	static void dropInHole(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 8));
		BlockPos hole = s.area.offset(3, -1, 0);
		BlockPos[] trench = {s.area.offset(3, -1, 4), s.area.offset(4, -1, 4)};
		BlockPos pocket = s.area.offset(5, -1, 4);
		s.setBlocks(Blocks.AIR, hole, trench[0], trench[1], pocket);
		s.setBlocks(Blocks.STONE, pocket.above());
		BlockPos a = s.area.offset(-6, -3, -6);
		BlockPos b = s.area.offset(10, 6, 10);
		long before = solid(s, a, b);
		summonItem(s, "coal", 1, hole.getX() + 0.85, hole.getY(), hole.getZ() + 0.5);
		s.ctx.waitTicks(10);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), hole.getX() + 0.85, GROUND, hole.getZ() + 0.5, Set.of(), 90, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && Math.abs(mc.player.getX() - (hole.getX() + 0.85)) < 0.01 && mc.player.getY() >= GROUND, 100);
		s.ctx.waitTicks(10);
		Check.equal("coal carried before (out of range on the rim)", s.serverCount(Items.COAL), 0);
		Api.Response inHole = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":3,\"items\":[\"coal\"],\"timeoutMs\":30000}", pos(hole));
		Check.that(inHole.ok() && inHole.data().get("left").getAsInt() == 0, "pick up the coal in the hole: %s", inHole.json());
		Check.equal("coal carried", s.serverCount(Items.COAL), 1);

		summonItem(s, "charcoal", 1, pocket.getX() + 0.5, pocket.getY(), pocket.getZ() + 0.5);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 7.5, GROUND, s.area.getZ() + 4.5, Set.of(), 90, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && mc.player.getX() > s.area.getX() + 7, 100);
		s.ctx.waitTicks(10);
		Api.Response underBoulder = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":3,\"items\":[\"charcoal\"],\"timeoutMs\":30000}", pos(pocket));
		Check.that(underBoulder.ok() && underBoulder.data().get("left").getAsInt() == 0, "pick up the charcoal under the boulder: %s", underBoulder.json());
		Check.equal("charcoal carried", s.serverCount(Items.CHARCOAL), 1);
		Check.equal("blocks (nothing broken or put down)", solid(s, a, b), before);
	}

	/** Coal in the middle of a one-high platform, three wide: walking only, it jumps up and gets it; nothing broken or put down. */
	static void dropOnLowLedge(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 8));
		s.fill(Blocks.STONE, s.area.offset(3, 0, -1), s.area.offset(5, 0, 1));
		BlockPos a = s.area.offset(-6, -3, -6);
		BlockPos b = s.area.offset(10, 6, 10);
		long before = solid(s, a, b);
		BlockPos top = s.area.offset(4, 1, 0);
		summonItem(s, "coal", 1, top.getX() + 0.5, top.getY(), top.getZ() + 0.5);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 2.6, GROUND, s.area.getZ() + 0.5, Set.of(), 270, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && mc.player.getX() > s.area.getX() + 2.5, 100);
		s.ctx.waitTicks(10);
		Api.Response picked = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":2,\"items\":[\"coal\"],\"timeoutMs\":30000}", pos(top));
		Check.that(picked.ok() && picked.data().get("left").getAsInt() == 0, "pick up the coal a step up: %s", picked.json());
		Check.equal("coal carried", s.serverCount(Items.COAL), 1);
		Check.equal("blocks (nothing broken or put down)", solid(s, a, b), before);
	}

	/**
	 * Iron resting on a canopy of leaves two blocks over the ground, out of reach from below. Walking only: it says
	 * they lie on leaves (and that dig: true breaks a way), and leaves every leaf. With dig: it stands under them and
	 * breaks the leaf they rest on (one block), and picks them up when they land; no climbing.
	 */
	static void dropOnLeaves(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly();
		BlockPos from = s.area.offset(3, 2, -1);
		BlockPos to = s.area.offset(5, 2, 1);
		s.command("fill %d %d %d %d %d %d minecraft:oak_leaves[persistent=true]", from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ());
		s.waitForBlock(from, Blocks.OAK_LEAVES);
		s.waitForBlock(to, Blocks.OAK_LEAVES);
		BlockPos top = s.area.offset(4, 3, 0);
		summonItem(s, "iron_ingot", 3, top.getX() + 0.5, top.getY(), top.getZ() + 0.5);
		s.ctx.waitTicks(20);
		Api.Response walking = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":3,\"items\":[\"iron_ingot\"],\"timeoutMs\":30000}", pos(top));
		PiAgentClientGameTests.LOG.info("on leaves, walking only: {}", walking.json());
		Check.that(!walking.ok() && walking.message().contains("on leaves") && walking.message().contains("dig: true"), "walking only, on leaves (and dig named): %s", walking.json());
		Check.equal("leaves after walking only", solid(s, from, to), 9L);
		Check.equal("iron carried after walking only", s.serverCount(Items.IRON_INGOT), 0);
		Api.Response digging = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":3,\"items\":[\"iron_ingot\"],\"dig\":true,\"timeoutMs\":30000}", pos(top));
		PiAgentClientGameTests.LOG.info("on leaves, dig: {}", digging.json());
		Check.that(digging.ok() && digging.data().get("left").getAsInt() == 0, "with dig, broke the leaf under them: %s", digging.json());
		Check.equal("iron carried", s.serverCount(Items.IRON_INGOT), 3);
		Check.equal("leaves left (only the one under the iron broken)", solid(s, from, to), 8L);
		Check.equal("blocks put down", solid(s, s.area.offset(-6, 0, -6), s.area.offset(10, 1, 10)), 0L);
	}

	/**
	 * Down a one-wide shaft it dug itself (three deep, too deep to jump out of), it climbs out on carried dirt: the dirt fills its own hole back in, so it is
	 * not listed as something to take away again (taking it away would open the shaft once more).
	 */
	static void climbOutOfOwnShaft(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 16));
		// the test world's ground is three blocks over bedrock
		BlockPos a = s.area.offset(-2, -3, -2);
		BlockPos b = s.area.offset(2, -1, 2);
		s.command("fill %d %d %d %d %d %d minecraft:stone", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 0.5, GROUND, s.area.getZ() + 0.5, Set.of(), 0, 0, true));
		s.ctx.waitTicks(20);
		for (int depth = 1; depth <= 3; depth++) {
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":%s,\"timeoutMs\":20000}", pos(s.area.offset(0, -depth, 0)));
			Check.that(dug.ok(), "dig down %d: %s", depth, dug.json());
			s.ctx.waitTicks(10);
		}
		BlockPos out = s.area.offset(3, 0, 0);
		Api.Response climbed = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"dig\":true,\"timeoutMs\":60000}", pos(out));
		Check.that(climbed.ok(), "climb out with dig: %s", climbed.json());
		long refilled = s.server.computeOnServer(srv -> java.util.stream.IntStream.rangeClosed(1, 3).filter(d -> srv.overworld().getBlockState(s.area.offset(0, -d, 0)).is(Blocks.DIRT)).count());
		Check.that(refilled > 0, "it did not climb out on dirt in its shaft (nothing to check)");
		JsonObject litter = s.api.get("/status").json().getAsJsonObject("litter");
		boolean near = litter != null && litter.getAsJsonArray("nearest").asList().stream().anyMatch(entry -> entry.getAsJsonObject().get("distance").getAsDouble() < 8);
		Check.that(!near, "the dirt it climbed on in its own shaft is listed as litter: %s", litter);
	}

	/**
	 * A job's review counts as its own only the blocks put down for itself during it: a pillar left by an earlier job
	 * ten blocks away is listed apart, as older (live, Dobby 11-17: five reviews, one 50 blocks away, all said the same
	 * 16 blocks were "put down only for itself" by them).
	 */
	static void reviewOwnLeftovers(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 4));
		// the idle clean-up would take the leftovers away mid-test
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"cleanUpWhenIdle\":false}").ok(), "habit off");
		BlockPos pillar = s.area.offset(-6, 0, 0);
		BlockPos foothold = s.area.offset(4, 0, -1);
		BlockPos placed = s.area.offset(4, 0, 1);
		try {
			Api.Response a = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"pillar_a\",\"from\":%s,\"to\":%s}", pos(pillar.offset(-1, 0, -1)), pos(pillar.offset(1, 3, 1)));
			Check.that(a.ok(), "begin job A: %s", a.json());
			for (int y = 0; y < 3; y++) {
				s.setBlocks(Blocks.DIRT, pillar.above(y));
				addLitter(s, pillar.above(y), Blocks.DIRT, "escape pillar");
			}
			Api.Response finishA = s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
			Check.that(finishA.ok() && finishA.data().getAsJsonArray("leftForItself").size() == 3, "job A's review lists its pillar: %s", finishA.json());

			Api.Response b = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"floor_b\",\"from\":%s,\"to\":%s}", pos(placed.offset(-2, 0, -2)), pos(placed.offset(2, 2, 2)));
			Check.that(b.ok(), "begin job B: %s", b.json());
			s.placeAndCheck(placed, Blocks.COBBLESTONE);
			Api.Response review = s.api.act("{\"type\":\"job\",\"mode\":\"review\"}");
			JsonObject older = review.data().getAsJsonObject("leftForItselfBeforeThisJob");
			Check.that(review.ok() && !review.data().has("leftForItself") && !review.data().getAsJsonArray("problems").toString().contains("for itself"),
				"job B's review counts A's pillar as its own: %s", review.json());
			Check.that(older != null && older.get("count").getAsInt() >= 3, "A's pillar is not listed as older: %s", review.json());

			// one put down for itself during B is B's own
			s.setBlocks(Blocks.DIRT, foothold);
			addLitter(s, foothold, Blocks.DIRT, "pathfinding foothold");
			Api.Response finishB = s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
			JsonArray own = finishB.data().getAsJsonArray("leftForItself");
			Check.that(finishB.ok() && own != null && own.size() == 1 && own.get(0).getAsJsonObject().getAsJsonObject("position").get("x").getAsInt() == foothold.getX()
				&& finishB.data().getAsJsonArray("problems").toString().contains("1 blocks this job put down only for itself"), "job B's own foothold: %s", finishB.json());
		} finally {
			s.api.act("{\"type\":\"reflex_policy\",\"cleanUpWhenIdle\":true}");
			s.command("fill %d %d %d %d %d %d minecraft:air", pillar.getX(), GROUND, pillar.getZ(), pillar.getX(), GROUND + 2, pillar.getZ());
			s.setBlocks(Blocks.AIR, foothold, placed);
		}
	}

	/**
	 * A pillar of its own 10 blocks off and the idle clean-up reflex on its way to it: carried 100 blocks away then
	 * (teleported here; a respawn, a portal or a current does the same), it leaves that pillar for later rather than walk
	 * all the way back to it: within 1 s the clean-up has ended, it stays where it was put, and the pillar is still listed
	 * as its own (not forgotten as taken away). Before: the clean-up walked back ('Path goes for 99.0 blocks'), and the
	 * harness's goToArea had to cancel it (9111a66).
	 */
	static void cleanUpLeftBehind(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly();
		BlockPos pillar = s.area.offset(10, 0, 0);
		BlockPos away = s.area.offset(0, 0, 100);
		try {
			for (int y = 0; y < 4; y++) {
				s.setBlocks(Blocks.DIRT, pillar.above(y));
				addLitter(s, pillar.above(y), Blocks.DIRT, "escape pillar");
			}
			boolean started = false;
			for (int t = 0; t < 1200 && !started; t += 2) {
				s.ctx.waitTicks(2);
				com.google.gson.JsonElement running = s.api.get("/status").json().get("currentAction");
				started = running != null && !running.isJsonNull() && running.getAsString().equals("clean_up");
			}
			Check.that(started, "the idle clean-up never started on the pillar 10 blocks off");
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), away.getX() + 0.5, GROUND, away.getZ() + 0.5, Set.of(), 0, 0, true));
			s.ctx.waitFor(mc -> mc.player.position().distanceToSqr(away.getX() + 0.5, GROUND, away.getZ() + 0.5) < 0.01, 200);
			double farthest = 0;
			String action = null;
			for (int t = 0; t < 200; t += 5) {
				s.ctx.waitTicks(5);
				farthest = Math.max(farthest, s.ctx.computeOnClient(mc -> Math.sqrt(mc.player.position().distanceToSqr(away.getX() + 0.5, GROUND, away.getZ() + 0.5))));
				if (t == 20) {
					com.google.gson.JsonElement running = s.api.get("/status").json().get("currentAction");
					action = running == null || running.isJsonNull() ? null : running.getAsString();
				}
			}
			PiAgentClientGameTests.LOG.info("clean-up left behind: running 1 s after {}, farthest from where it was put {}", action, String.format("%.1f", farthest));
			Check.that(!"clean_up".equals(action), "still cleaning up 1 s after being carried 100 blocks away from the pillar");
			Check.that(farthest < 2, "walked %.1f blocks off from where it was put, back toward the pillar 100 blocks away", farthest);
			JsonObject litter = s.api.get("/status").json().getAsJsonObject("litter");
			Check.that(litter != null && litter.get("count").getAsInt() >= 4, "the pillar left behind is no longer listed as its own: %s", litter);
		} finally {
			s.command("fill %d %d %d %d %d %d minecraft:air", pillar.getX(), GROUND, pillar.getZ(), pillar.getX(), GROUND + 3, pillar.getZ());
		}
	}

	/** Lists a block as put down only for itself, as the bot's own placing code does (the test sets the block). */
	private static void addLitter(PiAgentClientGameTests.Scenarios s, BlockPos pos, Block block, String why) {
		s.ctx.runOnClient(mc -> {
			try {
				java.lang.reflect.Method get = Class.forName("dev.timstewart.piagent.client.PiAgentClient").getDeclaredMethod("litter");
				get.setAccessible(true);
				Object litter = get.invoke(null);
				java.lang.reflect.Method add = litter.getClass().getDeclaredMethod("add", net.minecraft.client.multiplayer.ClientLevel.class, BlockPos.class, Block.class, String.class);
				add.setAccessible(true);
				add.invoke(litter, mc.level, pos, block, why);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		});
	}

	/**
	 * A stone on top of a bedrock column six high: no walking or breaking way up, and climbing is the agent's call, so
	 * collect_block gives up on it and says why.
	 */
	static void collectSaysWhy(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos column = s.area.offset(4, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:bedrock", column.getX(), column.getY(), column.getZ(), column.getX(), column.getY() + 5, column.getZ());
		BlockPos top = column.above(6);
		s.setBlocks(Blocks.STONE, top);
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"positions\":[%s],\"timeoutMs\":60000}", pos(top));
		Check.that(!got.ok() && got.message().contains("gave up on " + top.toShortString()) && got.message().contains("on foot and breaking through only"), "say why it gave up: %s", got.json());
		Check.that(got.data().getAsJsonObject("skippedBecause").has(top.toShortString()), "skippedBecause: %s", got.json());
		Check.equal("the stone up there", serverBlock(s, top), Blocks.STONE);
		s.command("fill %d %d %d %d %d %d minecraft:air", column.getX(), column.getY(), column.getZ(), column.getX(), column.getY() + 6, column.getZ());
	}

	/** Placing a block where a cow stands is refused, and the refusal names the cow. */
	static void placeSaysWhy(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.DIRT, 4));
		BlockPos spot = s.area.offset(2, 0, 0);
		s.command("summon minecraft:cow %d %d %d {NoAI:1b}", spot.getX(), spot.getY(), spot.getZ());
		s.ctx.waitFor(mc -> !mc.level.getEntitiesOfClass(net.minecraft.world.entity.animal.cow.Cow.class, new net.minecraft.world.phys.AABB(spot)).isEmpty(), 100);
		Api.Response placed = s.api.act("{\"type\":\"place_block\",\"position\":%s,\"item\":\"dirt\",\"timeoutMs\":20000}", pos(spot));
		Check.that(!placed.ok() && placed.message().contains("cow"), "the refusal names the cow: %s", placed.json());
		s.command("kill @e[type=minecraft:cow]");
	}

	/**
	 * A 3x3 recipe with no crafting table near but one carried: it is put down beside the NPC, used, and taken back, so
	 * it stays carried and none is left standing.
	 */
	static void craftWithCarriedTable(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 3), new ItemStack(Items.STICK, 2), new ItemStack(Items.CRAFTING_TABLE));
		s.ctx.waitTicks(20);
		Api.Response pickaxe = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\",\"radius\":8,\"timeoutMs\":60000}");
		Check.that(pickaxe.ok() && pickaxe.data().get("usedCraftingTable").getAsBoolean() && pickaxe.data().get("placedCarriedCraftingTable").getAsBoolean()
			&& pickaxe.data().get("craftingTableTakenBack").getAsBoolean() && pickaxe.message().contains("took it back"),
			"craft with the carried table: %s", pickaxe.json());
		Check.equal("pickaxes on the server", s.serverCount(Items.WOODEN_PICKAXE), 1);
		Check.equal("crafting table back in the inventory", s.serverCount(Items.CRAFTING_TABLE), 1);
		Check.equal("crafting tables left standing", tablesAround(s), 0);
		Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "the crafting table was left open");

		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 3), new ItemStack(Items.STICK, 2));
		s.ctx.waitTicks(10);
		Api.Response none = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\",\"radius\":8}");
		Check.that(!none.ok() && none.message().contains("none within"), "no table near and none carried: %s", none.json());
	}

	private static int tablesAround(PiAgentClientGameTests.Scenarios s) {
		return s.server.computeOnServer(srv -> {
			int found = 0;
			for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-6, -2, -6), s.area.offset(6, 3, 6))) {
				if (srv.overworld().getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
					found++;
				}
			}
			return found;
		});
	}

	/**
	 * Placing a block where the NPC stands (feet, then head) steps it aside to safe ground first; with nowhere safe to
	 * step (on a pillar above a long drop, or walled in) it refuses and says why, without moving.
	 */
	static void placeStepsAside(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.DIRT, 8));
		BlockPos feet = s.area;
		Api.Response atFeet = s.api.act("{\"type\":\"place_block\",\"position\":%s,\"item\":\"dirt\",\"timeoutMs\":20000}", pos(feet));
		Check.that(atFeet.ok(), "place where the feet are: %s", atFeet.json());
		// grass spreads onto placed dirt now and then before the look
		Check.that(List.of(Blocks.DIRT, Blocks.GRASS_BLOCK).contains(serverBlock(s, feet)), "the block at the feet: %s", serverBlock(s, feet));
		BlockPos stood = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).blockPosition());
		Check.that(!stood.equals(feet) && stood.getY() >= GROUND - 1 && stood.getY() <= GROUND + 1, "stepped aside to %s", stood.toShortString());

		freshGround(s);
		s.goToArea();
		BlockPos head = s.area.above();
		// something beside the head's spot to place against
		s.setBlocks(Blocks.STONE, s.area.east(), head.east());
		Api.Response atHead = s.api.act("{\"type\":\"place_block\",\"position\":%s,\"item\":\"dirt\",\"timeoutMs\":20000}", pos(head));
		Check.that(atHead.ok(), "place where the head is: %s", atHead.json());
		Check.equal("the block at the head", serverBlock(s, head), Blocks.DIRT);

		// a pillar five blocks above the ground: every step off it is a fall of more than three blocks
		freshGround(s);
		BlockPos top = s.area.above(5);
		s.command("fill %d %d %d %d %d %d minecraft:stone", s.area.getX(), GROUND, s.area.getZ(), s.area.getX(), GROUND + 4, s.area.getZ());
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), top.getX() + 0.5, top.getY(), top.getZ() + 0.5, Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && mc.player.blockPosition().equals(top), 200);
		Api.Response onPillar = s.api.act("{\"type\":\"place_block\",\"position\":%s,\"item\":\"dirt\",\"timeoutMs\":20000}", pos(top));
		Check.that(!onPillar.ok() && onPillar.message().contains("standing where the block would go") && onPillar.message().contains("no safe spot"),
			"on a pillar over a drop: %s", onPillar.json());
		Check.that(s.ctx.computeOnClient(mc -> mc.player.blockPosition().equals(top)), "it left the pillar");

		// walled in three blocks high: no room to step anywhere
		freshGround(s);
		s.command("fill %d %d %d %d %d %d minecraft:stone", s.area.getX() - 1, GROUND, s.area.getZ() - 1, s.area.getX() + 1, GROUND + 2, s.area.getZ() + 1);
		s.command("setblock %d %d %d minecraft:air", s.area.getX(), GROUND, s.area.getZ());
		s.command("setblock %d %d %d minecraft:air", s.area.getX(), GROUND + 1, s.area.getZ());
		s.goToArea();
		Api.Response walled = s.api.act("{\"type\":\"place_block\",\"position\":%s,\"item\":\"dirt\",\"timeoutMs\":20000}", pos(feet));
		Check.that(!walled.ok() && walled.message().contains("no safe spot"), "walled in: %s", walled.json());
		freshGround(s);
	}

	/** The agent picks the block: the far stone it named is mined, the nearer one left. */
	static void chosenBlocks(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		BlockPos near = s.area.offset(2, 0, 0);
		BlockPos far = s.area.offset(7, 0, 3);
		s.setBlocks(Blocks.STONE, near, far);
		Api.Response wrong = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"positions\":[%s]}", pos(s.area.offset(5, 0, 5)));
		Check.that(!wrong.ok() && wrong.message().contains("stone at"), "a position without that block: %s", wrong.json());
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"positions\":[%s],\"timeoutMs\":60000}", pos(far));
		Check.that(got.ok() && got.data().get("collected").getAsInt() == 1, "collect the chosen stone: %s", got.json());
		Check.equal("the chosen stone", serverBlock(s, far), Blocks.AIR);
		Check.equal("the other stone", serverBlock(s, near), Blocks.STONE);
	}

	/** A tall birch felled with nothing to climb on but the birch logs it cuts: the whole tree comes down, the pillar too. */
	static void fellWithLogs(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		freshGround(s);
		s.giveOnly(new ItemStack(Items.STONE_AXE));
		Gathering.withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, -2);
			int height = 11;
			Gathering.tree(s, base, Blocks.BIRCH_LOG, Blocks.BIRCH_LEAVES, height);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:birch_log\",\"count\":2,\"radius\":16,\"timeoutMs\":180000}");
			Check.that(collected.ok() && !collected.data().has("leftOutOfReach"), "fell the tall birch: %s", collected.json());
			Check.equal("birch logs left standing", Gathering.logsLeft(s, base, height, Blocks.BIRCH_LOG), 0);
			Check.equal("birch logs carried", s.serverCount(Items.BIRCH_LOG), height);
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
		});
	}
}
