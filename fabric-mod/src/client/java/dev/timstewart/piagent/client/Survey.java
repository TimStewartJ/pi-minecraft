package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.animal.golem.AbstractGolem;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/**
 * survey_area: what is around, as facts. Blocks that are not terrain or wild plants (planks, glass, bricks, fences,
 * crops, torches, leaves that never decay, logs lying on their side: whether people put them there or the world
 * generated them as part of a ruin, a village or a mineshaft) grouped into structures with their extent, materials and
 * the kinds of block they contain; villagers, golems and animals with a name, an owner or a lead; and the natural
 * resources around. What any of it is, and what to leave alone, is the agent's call.
 */
final class Survey {
	/** Ground, stone, ores, plants and foliage: what a world generates by itself (logs are judged by how they lie). */
	private static final Set<String> NATURAL = Set.of("stone", "deepslate", "dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol",
		"mycelium", "gravel", "sand", "red_sand", "suspicious_sand", "suspicious_gravel", "clay", "andesite", "diorite", "granite", "tuff", "calcite",
		"netherrack", "snow_block", "snow", "powder_snow", "ice", "packed_ice", "blue_ice", "mud", "moss_block", "pale_moss_block", "dripstone_block",
		"pointed_dripstone", "sandstone", "red_sandstone", "soul_sand", "soul_soil", "basalt", "blackstone", "magma_block", "end_stone", "obsidian",
		"smooth_basalt", "amethyst_block", "budding_amethyst", "small_amethyst_bud", "medium_amethyst_bud", "large_amethyst_bud", "amethyst_cluster",
		"sculk", "sculk_vein", "sculk_sensor", "sculk_shrieker", "sculk_catalyst", "glowstone", "raw_iron_block", "raw_copper_block", "ancient_debris", "crimson_nylium", "warped_nylium", "bedrock",
		"short_grass", "tall_grass", "fern", "large_fern", "dead_bush", "seagrass", "tall_seagrass", "kelp", "kelp_plant", "sugar_cane", "cactus",
		"bamboo", "vine", "glow_lichen", "hanging_roots", "moss_carpet", "pale_moss_carpet", "big_dripleaf", "big_dripleaf_stem", "small_dripleaf",
		"spore_blossom", "sweet_berry_bush", "pumpkin", "melon", "brown_mushroom", "red_mushroom", "brown_mushroom_block", "red_mushroom_block",
		"mushroom_stem", "lily_pad", "cocoa", "leaf_litter", "bush", "short_dry_grass", "tall_dry_grass", "firefly_bush", "cobweb", "bee_nest",
		"crimson_roots", "warped_roots", "nether_sprouts", "weeping_vines", "weeping_vines_plant", "twisting_vines", "twisting_vines_plant",
		"nether_wart_block", "warped_wart_block", "shroomlight", "crimson_fungus", "warped_fungus", "chorus_plant", "chorus_flower", "dandelion",
		"poppy", "blue_orchid", "allium", "azure_bluet", "oxeye_daisy", "cornflower", "lily_of_the_valley", "sunflower", "lilac", "rose_bush",
		"peony", "pink_petals", "wildflowers", "open_eyeblossom", "closed_eyeblossom", "cactus_flower", "water", "lava", "bubble_column",
		"terracotta", "white_terracotta", "orange_terracotta", "yellow_terracotta", "brown_terracotta", "red_terracotta", "light_gray_terracotta",
		"cave_vines", "cave_vines_plant", "azalea", "flowering_azalea", "mangrove_roots", "muddy_mangrove_roots", "frogspawn", "sea_pickle",
		"tube_coral_block", "brain_coral_block", "bubble_coral_block", "fire_coral_block", "horn_coral_block", "creaking_heart", "pale_hanging_moss");

	private static final int MAX_MADE = 30_000;
	private static final int SMALL = 4;

	private Survey() {
	}

	static ActionResult run(ClientLevel level, LocalPlayer player, AgentAction.SurveyArea survey) {
		BlockPos center = player.blockPosition();
		int r = survey.radius();
		int h = survey.height();
		Set<Long> made = new HashSet<>();
		Map<String, Integer> resources = new LinkedHashMap<>();
		Map<String, int[]> exposure = new LinkedHashMap<>();
		Map<Long, int[]> faces = new HashMap<>();
		Map<Long, Map<String, Integer>> faceOres = new HashMap<>();
		List<BlockPos> water = new ArrayList<>();
		// floors where a monster could stand in the dark (block light 0): under cover (no open sky straight above) or open
		// above; and of them, those daylight hardly reaches (sky light 7 or less), where monsters spawn by day too
		List<Long> darkCovered = new ArrayList<>();
		List<Long> darkOpen = new ArrayList<>();
		List<Long> darkByDay = new ArrayList<>();
		// the top of a column lit only a little (block light 1 to 8): no night monsters, but a pillager patrol can appear there
		List<Long> dimOpen = new ArrayList<>();
		BlockPos.MutableBlockPos up = new BlockPos.MutableBlockPos();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int scanned = 0;
		for (int x = center.getX() - r; x <= center.getX() + r; x++) {
			for (int z = center.getZ() - r; z <= center.getZ() + r; z++) {
				if (!Loaded.column(level, x, z)) {
					continue;
				}
				for (int y = Math.max(level.getMinY(), center.getY() - h); y <= Math.min(level.getMaxY(), center.getY() + h); y++) {
					pos.set(x, y, z);
					BlockState state = level.getBlockState(pos);
					if (state.isAir()) {
						continue;
					}
					scanned++;
					up.set(x, y + 1, z);
					int light = level.getBrightness(LightLayer.BLOCK, up);
					if (light <= PATROL_LIGHT && (light == 0 ? darkCovered.size() + darkOpen.size() : dimOpen.size()) < MAX_DARK
						&& !level.getBlockState(up).isCollisionShapeFullBlock(level, up)
						&& SpawnPlacements.isSpawnPositionOk(EntityTypes.ZOMBIE, level, up)) {
						if (light > 0) {
							if (patrolSpot(level, up)) {
								dimOpen.add(up.asLong());
							}
						} else if (monsterFits(level, up)) {
							(level.canSeeSky(up) ? darkOpen : darkCovered).add(up.asLong());
							if (level.getBrightness(LightLayer.SKY, up) <= DAYLIGHT_SPAWN) {
								darkByDay.add(up.asLong());
							}
						}
					}
					String path = path(state);
					if (isMade(state, path)) {
						if (made.size() < MAX_MADE) {
							made.add(pos.asLong());
						}
					} else if (path.endsWith("_ore") || isLog(path) || path.equals("stone") || path.equals("deepslate")) {
						String kind = isLog(path) ? "logs (trees)" : path.endsWith("_ore") ? path : "stone/deepslate";
						resources.merge(kind, 1, Integer::sum);
						if (!isLog(path)) {
							// where it lies: in a cliff or on the surface, in a cave, or buried (dug down to)
							int open = Terrain.exposure(level, pos);
							exposure.computeIfAbsent(kind, key -> new int[3])[open]++;
							if (open > 0) {
								long cell = BlockPos.asLong(x >> 3, (y >> 3) * 2 + (open == 2 ? 1 : 0), z >> 3);
								int[] face = faces.computeIfAbsent(cell, key -> new int[5]);
								face[0]++;
								face[1] += x;
								face[2] += y;
								face[3] += z;
								face[4] = open;
								if (path.endsWith("_ore")) {
									faceOres.computeIfAbsent(cell, key -> new java.util.TreeMap<>()).merge(path, 1, Integer::sum);
								}
							}
						}
					} else if (path.equals("water") && state.getFluidState().isSource() && water.size() < 4096 && level.canSeeSky(pos.above())) {
						water.add(pos.immutable());
					}
				}
			}
		}
		absorbLogWalls(level, made);
		List<JsonObject> structures = new ArrayList<>();
		List<String> scattered = new ArrayList<>();
		int scatteredCount = 0;
		Set<Long> seen = new HashSet<>();
		for (long start : made) {
			if (!seen.add(start)) {
				continue;
			}
			List<BlockPos> cluster = cluster(start, made, seen);
			if (cluster.size() < SMALL) {
				scatteredCount += cluster.size();
				if (scattered.size() < 8) {
					BlockPos at = cluster.get(0);
					scattered.add(path(level.getBlockState(at)) + " at " + at.getX() + " " + at.getY() + " " + at.getZ());
				}
				continue;
			}
			structures.add(describe(level, player, cluster));
		}
		structures.sort(Comparator.comparingDouble(json -> json.get("distance").getAsDouble()));
		for (JsonObject json : structures.subList(0, Math.min(MAX_STRUCTURES, structures.size()))) {
			// dark floor in and on it (its top included): where monsters spawn at night, or by day too with no sky above
			JsonObject from = json.getAsJsonObject("from");
			JsonObject to = json.getAsJsonObject("to");
			AABB box = new AABB(from.get("x").getAsInt(), from.get("y").getAsInt(), from.get("z").getAsInt(),
				to.get("x").getAsInt() + 1, to.get("y").getAsInt() + 2, to.get("z").getAsInt() + 1);
			List<Long> covered = inside(darkCovered, box);
			List<Long> open = inside(darkOpen, box);
			List<Long> dim = inside(dimOpen, box);
			if (covered.size() + open.size() + dim.size() > 0) {
				// where they are too, not only how many: a count alone sent the bot building its way from roof to roof to
				// survey each again (live, Dobby 12-22: "5 open, locations unknown")
				JsonObject dark = new JsonObject();
				dark.addProperty("underCover", covered.size());
				dark.addProperty("openAbove", open.size());
				dark.addProperty("openAboveLight1To8", dim.size());
				where(dark, "underCoverAt", level, center, covered);
				where(dark, "openAboveAt", level, center, open);
				where(dark, "openAboveLight1To8At", level, center, dim);
				json.add("darkFloorSpots", dark);
			}
		}

		JsonObject data = new JsonObject();
		JsonObject at = new JsonObject();
		at.addProperty("x", center.getX());
		at.addProperty("y", center.getY());
		at.addProperty("z", center.getZ());
		data.add("center", at);
		data.addProperty("radius", r);
		data.addProperty("height", h);
		JsonArray list = new JsonArray();
		for (int i = 0; i < Math.min(structures.size(), MAX_STRUCTURES); i++) {
			structures.get(i).addProperty("id", i + 1);
			list.add(structures.get(i));
		}
		data.add("structures", list);
		if (structures.size() > MAX_STRUCTURES) {
			data.addProperty("moreStructures", structures.size() - MAX_STRUCTURES + " further away (survey a smaller radius around them for details)");
		}
		JsonObject loose = new JsonObject();
		loose.addProperty("blocks", scatteredCount);
		JsonArray examples = new JsonArray();
		scattered.forEach(examples::add);
		loose.add("examples", examples);
		data.add("scatteredPlacedBlocks", loose);
		data.add("living", living(level, player, r, h));
		JsonObject natural = new JsonObject();
		resources.forEach((kind, count) -> {
			int[] open = exposure.get(kind);
			if (open == null) {
				natural.addProperty(kind, count);
				return;
			}
			JsonObject json = new JsonObject();
			json.addProperty("total", count);
			json.addProperty("openToSky", open[2]);
			json.addProperty("inCaves", open[1]);
			json.addProperty("buried", open[0]);
			natural.add(kind, json);
		});
		data.add("naturalResources", natural);
		data.add("terrain", terrain(level, player, center, r, faces, faceOres, water));
		data.add("darkness", darkness(level, center, darkByDay, darkCovered.size() + darkOpen.size() >= MAX_DARK));
		// as far as the land is loaded, whatever the radius: a player sees the land's kind from afar
		data.addProperty("biomes", Seen.biomes(net.minecraft.client.Minecraft.getInstance(), level, player));
		data.add("areas", Areas.toJson());
		data.addProperty("blocksScanned", scanned);
		// what the client does not hold is not known: told, so that nothing found is not taken for nothing there
		Loaded.Coverage coverage = Loaded.Coverage.square(level, center, r);
		if (!coverage.complete()) {
			data.add("notLoaded", coverage.toJson());
		}
		return ActionResult.ok("survey_area", summary(structures, scatteredCount, data.getAsJsonObject("living"), r, data.getAsJsonObject("darkness"), coverage), data);
	}

	private static final int MAX_STRUCTURES = 12;
	private static final int MAX_DARK = 60_000;
	/** Sky light up to which monsters can spawn by day (the overworld's spawn light test draws 0 to 7). */
	private static final int DAYLIGHT_SPAWN = 7;
	/** Block light up to which a pillager patrol can appear, by day, on the topmost block (vanilla's PatrollingMonster rule). */
	private static final int PATROL_LIGHT = 8;

	/**
	 * A patrol appears only on top of a column (leaves aside), as vanilla's PatrolSpawner picks its spots. The space a
	 * lower-half slab fills is not that, though the block under the slab would hold a monster: a slab roof is safe at any
	 * light (live, Dobby 12-22: 209 of the castle's "dim roof spots" were its slab roof).
	 */
	private static boolean patrolSpot(ClientLevel level, BlockPos spot) {
		return spot.getY() == level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, spot.getX(), spot.getZ());
	}

	/** Room for the body of a monster: a zombie's (narrow and tall) or a spider's (wide and low), as vanilla's NaturalSpawner asks. */
	private static boolean monsterFits(ClientLevel level, BlockPos spot) {
		double x = spot.getX() + 0.5;
		double z = spot.getZ() + 0.5;
		return level.noCollision(EntityTypes.ZOMBIE.getSpawnAABB(x, spot.getY(), z)) || level.noCollision(EntityTypes.SPIDER.getSpawnAABB(x, spot.getY(), z));
	}

	/** How far a spot is from the middle of its group (count, sums of x, y, z), squared. */
	private static double offMiddle(int[] cell, long spot) {
		double dx = BlockPos.getX(spot) - cell[1] / (double) cell[0];
		double dy = BlockPos.getY(spot) - cell[2] / (double) cell[0];
		double dz = BlockPos.getZ(spot) - cell[3] / (double) cell[0];
		return dx * dx + dy * dy + dz * dz;
	}

	private static List<Long> inside(List<Long> spots, AABB box) {
		return spots.stream().filter(spot -> box.contains(BlockPos.getX(spot) + 0.5, BlockPos.getY(spot) + 0.5, BlockPos.getZ(spot) + 0.5)).toList();
	}

	/** Adds where these spots of a structure are: their connected groups, the nearest and the biggest, and how many more there are. */
	private static void where(JsonObject dark, String name, ClientLevel level, BlockPos center, List<Long> spots) {
		if (spots.isEmpty()) {
			return;
		}
		List<JsonObject> groups = groups(level, center, spots);
		List<JsonObject> shown = nearestAndBiggest(groups, 4);
		JsonArray list = new JsonArray();
		shown.forEach(group -> list.add(groupText(group)));
		if (groups.size() > shown.size()) {
			list.add((groups.size() - shown.size()) + " more groups (survey a smaller area for them)");
		}
		dark.add(name, list);
	}

	/** A group of floor in a few words: its spot nearest the middle, how many spots, and its extent. */
	private static String groupText(JsonObject group) {
		JsonObject at = group.getAsJsonObject("around");
		JsonObject from = group.getAsJsonObject("from");
		JsonObject to = group.getAsJsonObject("to");
		return at.get("x") + " " + at.get("y") + " " + at.get("z") + " (" + group.get("spots").getAsInt() + "; " + span(from, to, "x") + " "
			+ span(from, to, "y") + " " + span(from, to, "z") + ")";
	}

	/** Up to this many of the nearest groups and as many of the biggest others, nearest first: nearest alone left out a big room further off. */
	private static List<JsonObject> nearestAndBiggest(List<JsonObject> groups, int each) {
		List<JsonObject> shown = new ArrayList<>(groups.stream().sorted(Comparator.comparingDouble(item -> item.get("distance").getAsDouble())).limit(each).toList());
		groups.stream().sorted(Comparator.comparingInt((JsonObject item) -> -item.get("spots").getAsInt())).filter(item -> !shown.contains(item)).limit(each).forEach(shown::add);
		shown.sort(Comparator.comparingDouble(item -> item.get("distance").getAsDouble()));
		return shown;
	}

	/** A dark-floor group stops growing at this many spots (a vast cave becomes several groups, nearest part first). */
	private static final int MAX_GROUP = 1_024;

	/**
	 * Dark floor that daylight hardly reaches (block light 0, sky light 7 or less, room for a monster to stand: caves,
	 * tunnels, closed rooms), where monsters spawn by day as well as by night, in groups of connected floor (each named by
	 * its spot nearest the group's middle, with its extent): the nearest and the biggest; and how much of it is in spaces
	 * the bot dug. Floor dark only at night is counted on structures (their darkFloorSpots): all open land is dark at night.
	 */
	private static JsonObject darkness(ClientLevel level, BlockPos center, List<Long> spots, boolean capped) {
		List<JsonObject> groups = groups(level, center, spots);
		int dug = groups.stream().mapToInt(group -> group.has("whereYouDug") ? group.get("whereYouDug").getAsInt() : 0).sum();
		JsonObject json = new JsonObject();
		json.addProperty("darkByDay", spots.size());
		json.addProperty("darkByDayWhereYouDug", dug);
		json.addProperty("groups", groups.size());
		JsonArray list = new JsonArray();
		nearestAndBiggest(groups, 3).forEach(list::add);
		json.add("darkByDayAround", list);
		if (capped) {
			json.addProperty("capped", "counted up to " + MAX_DARK + " spots; survey a smaller area for the rest");
		}
		return json;
	}

	/** These floor spots in groups of connected floor, each with its spot nearest its middle, its size, extent and distance. */
	private static List<JsonObject> groups(ClientLevel level, BlockPos center, List<Long> spots) {
		// groups by connection, not by fixed 8-block cells: cells split one dark room into neighbouring "groups" at their
		// edges (live, Dobby 11-17: -1174 74 -112 and -1174 74 -113 listed as two groups). Floor spots touching side,
		// corner or one step up or down are one space; floods start nearest first, so a capped group is the near part.
		Set<Long> left = new HashSet<>(spots);
		List<Long> byDistance = new ArrayList<>(spots);
		byDistance.sort(Comparator.comparingDouble(spot -> BlockPos.of(spot).distSqr(center)));
		List<JsonObject> groups = new ArrayList<>();
		for (long start : byDistance) {
			if (!left.remove(start)) {
				continue;
			}
			List<Long> group = new ArrayList<>();
			ArrayDeque<Long> queue = new ArrayDeque<>();
			queue.add(start);
			while (!queue.isEmpty() && group.size() < MAX_GROUP) {
				long at = queue.poll();
				group.add(at);
				int x = BlockPos.getX(at);
				int y = BlockPos.getY(at);
				int z = BlockPos.getZ(at);
				for (int dx = -1; dx <= 1; dx++) {
					for (int dy = -1; dy <= 1; dy++) {
						for (int dz = -1; dz <= 1; dz++) {
							long next = BlockPos.asLong(x + dx, y + dy, z + dz);
							if (left.remove(next)) {
								queue.add(next);
							}
						}
					}
				}
			}
			// spots queued past the cap go back for the next group
			left.addAll(queue);
			int[] sum = new int[4];
			int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
			int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
			int mine = 0;
			for (long spot : group) {
				int x = BlockPos.getX(spot);
				int y = BlockPos.getY(spot);
				int z = BlockPos.getZ(spot);
				sum[0]++;
				sum[1] += x;
				sum[2] += y;
				sum[3] += z;
				minX = Math.min(minX, x);
				minY = Math.min(minY, y);
				minZ = Math.min(minZ, z);
				maxX = Math.max(maxX, x);
				maxY = Math.max(maxY, y);
				maxZ = Math.max(maxZ, z);
				if (Changes.dugOut(level, BlockPos.of(spot))) {
					mine++;
				}
			}
			// the group's spot: the dark floor spot nearest its middle (a real one: where a torch could stand)
			long best = group.get(0);
			for (long spot : group) {
				if (offMiddle(sum, spot) < offMiddle(sum, best)) {
					best = spot;
				}
			}
			BlockPos at = BlockPos.of(best);
			JsonObject item = new JsonObject();
			item.add("around", Terrain.json(at));
			item.addProperty("spots", group.size());
			if (mine > 0) {
				item.addProperty("whereYouDug", mine);
			}
			item.add("from", Terrain.json(new BlockPos(minX, minY, minZ)));
			item.add("to", Terrain.json(new BlockPos(maxX, maxY, maxZ)));
			item.addProperty("distance", Math.round(Math.sqrt(at.distSqr(center))));
			groups.add(item);
		}
		return groups;
	}

	/**
	 * The lie of the land: basins (where water would pool: craters, pits, hollows, valleys), rock showing in cliffs and caves (where stone and ore can be had without
	 * digging down), and open water.
	 */
	private static JsonObject terrain(ClientLevel level, LocalPlayer player, BlockPos center, int r, Map<Long, int[]> faces,
		Map<Long, Map<String, Integer>> faceOres, List<BlockPos> water) {
		JsonObject json = new JsonObject();
		JsonArray holes = new JsonArray();
		// measurements, not verdicts: whether a basin is a crater to fill or a natural hollow is for the agent
		List<Terrain.Hole> found = Terrain.holes(level, center.getX(), center.getY(), center.getZ(), Math.min(r, 48), 4);
		found.stream().limit(8).forEach(hole -> holes.add(hole.toJson()));
		json.add("basins", holes);
		if (found.size() > 8) {
			json.addProperty("moreBasins", found.size() - 8);
		}
		List<JsonObject> rock = new ArrayList<>();
		faces.forEach((cell, face) -> {
			if (face[0] < 6) {
				return;
			}
			BlockPos at = new BlockPos(face[1] / face[0], face[2] / face[0], face[3] / face[0]);
			JsonObject item = new JsonObject();
			item.add("around", Terrain.json(at));
			item.addProperty("where", face[4] == 2 ? "open to the sky (cliff, slope or surface)" : "in a cave");
			item.addProperty("exposedBlocks", face[0]);
			Map<String, Integer> ores = faceOres.get(cell);
			if (ores != null) {
				JsonObject o = new JsonObject();
				ores.forEach(o::addProperty);
				item.add("ores", o);
			}
			item.addProperty("distance", Math.round(Math.sqrt(at.distSqr(center))));
			rock.add(item);
		});
		rock.sort(Comparator.comparingDouble(item -> item.get("distance").getAsDouble()));
		JsonArray exposed = new JsonArray();
		rock.stream().limit(8).forEach(exposed::add);
		json.add("exposedRock", exposed);
		JsonArray pools = new JsonArray();
		Set<Long> cells = new HashSet<>();
		water.stream().sorted(Comparator.comparingDouble(pos -> pos.distSqr(center))).forEach(pos -> {
			if (pools.size() < 4 && cells.add(BlockPos.asLong(pos.getX() >> 3, 0, pos.getZ() >> 3))) {
				JsonObject item = Terrain.json(pos);
				item.addProperty("distance", Math.round(Math.sqrt(pos.distSqr(center))));
				pools.add(item);
			}
		});
		json.add("openWaterSources", pools);
		json.addProperty("openWaterSourceBlocks", water.size());
		return json;
	}

	private static String path(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
	}

	static boolean isMade(BlockState state) {
		return isMade(state, path(state));
	}

	/** A block that does not generate on its own, or a natural kind set the way people set it. */
	private static boolean isMade(BlockState state, String path) {
		if (path.endsWith("_leaves")) {
			return state.hasProperty(BlockStateProperties.PERSISTENT) && state.getValue(BlockStateProperties.PERSISTENT);
		}
		if (isLog(path) || path.endsWith("_wood") || path.endsWith("_hyphae")) {
			// trees grow upright; a log on its side or stripped is someone's
			return path.startsWith("stripped_") || path.endsWith("_wood") || path.endsWith("_hyphae")
				|| (state.getBlock() instanceof RotatedPillarBlock && state.getValue(RotatedPillarBlock.AXIS) != Direction.Axis.Y);
		}
		// infested blocks (silverfish) generate in mountain rock and strongholds, looking just like stone
		if (path.endsWith("_ore") || path.contains("coral") || path.endsWith("_tulip") || path.endsWith("_sapling") || path.startsWith("infested_")) {
			return false;
		}
		return !NATURAL.contains(path) && state.getFluidState().isEmpty();
	}

	private static boolean isLog(String path) {
		return path.endsWith("_log") || path.equals("crimson_stem") || path.equals("warped_stem") || path.equals("stripped_crimson_stem")
			|| path.equals("stripped_warped_stem");
	}

	/** Upright logs touching placed blocks are part of the build (log-frame houses), not trees. */
	private static void absorbLogWalls(ClientLevel level, Set<Long> made) {
		List<Long> added = new ArrayList<>();
		for (long packed : made) {
			BlockPos at = BlockPos.of(packed);
			for (Direction direction : Direction.values()) {
				BlockPos next = at.relative(direction);
				String path = path(level.getBlockState(next));
				if (isLog(path) && !path.startsWith("stripped_") && !made.contains(next.asLong())) {
					added.add(next.asLong());
				}
			}
		}
		made.addAll(added);
	}

	/** Placed blocks within two blocks of each other belong together (a doorway or a window does not split a house). */
	private static List<BlockPos> cluster(long start, Set<Long> made, Set<Long> seen) {
		List<BlockPos> out = new ArrayList<>();
		ArrayDeque<Long> queue = new ArrayDeque<>();
		queue.add(start);
		while (!queue.isEmpty()) {
			BlockPos at = BlockPos.of(queue.poll());
			out.add(at);
			for (int dx = -2; dx <= 2; dx++) {
				for (int dy = -2; dy <= 2; dy++) {
					for (int dz = -2; dz <= 2; dz++) {
						long next = BlockPos.asLong(at.getX() + dx, at.getY() + dy, at.getZ() + dz);
						if (made.contains(next) && seen.add(next)) {
							queue.add(next);
						}
					}
				}
			}
		}
		return out;
	}

	private static JsonObject describe(ClientLevel level, LocalPlayer player, List<BlockPos> blocks) {
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		Map<String, Integer> materials = new HashMap<>();
		Set<String> features = new LinkedHashSet<>();
		int lit = 0;
		for (BlockPos at : blocks) {
			minX = Math.min(minX, at.getX());
			minY = Math.min(minY, at.getY());
			minZ = Math.min(minZ, at.getZ());
			maxX = Math.max(maxX, at.getX());
			maxY = Math.max(maxY, at.getY());
			maxZ = Math.max(maxZ, at.getZ());
			String path = path(level.getBlockState(at));
			materials.merge(path, 1, Integer::sum);
			String feature = feature(path);
			if (feature != null) {
				features.add(feature);
			}
			if (path.contains("torch") || path.contains("lantern") || path.contains("campfire")) {
				lit++;
			}
		}
		JsonObject json = new JsonObject();
		json.addProperty("blocks", blocks.size());
		json.add("from", corner(minX, minY, minZ));
		json.add("to", corner(maxX, maxY, maxZ));
		AABB box = new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
		json.addProperty("distance", Math.round(Math.sqrt(box.distanceToSqr(player.position())) * 10) / 10.0);
		JsonObject top = new JsonObject();
		materials.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(5)
			.forEach(entry -> top.addProperty(entry.getKey(), entry.getValue()));
		json.add("materials", top);
		JsonArray signs = new JsonArray();
		features.forEach(signs::add);
		if (materials.keySet().stream().allMatch(path -> isLog(path) || path.endsWith("_wood"))) {
			signs.add("only logs, all lying on their side");
		}
		json.add("features", signs);
		BlockPos above = new BlockPos((minX + maxX) / 2, maxY + 1, (minZ + maxZ) / 2);
		json.addProperty("underground", level.getBrightness(LightLayer.SKY, above) == 0);
		json.addProperty("lightSources", lit);
		JsonArray in = new JsonArray();
		for (Areas.Area area : Areas.all()) {
			if (area.intersects(box)) {
				in.add(area.name() + " (" + area.kind().name().toLowerCase(java.util.Locale.ROOT) + ")");
			}
		}
		json.add("inAreas", in);
		return json;
	}

	private static String feature(String path) {
		if (path.endsWith("_door") || path.endsWith("_trapdoor")) {
			return "doors";
		}
		if (path.endsWith("_bed")) {
			return "beds";
		}
		if (path.equals("chest") || path.equals("barrel") || path.equals("trapped_chest") || path.endsWith("shulker_box")) {
			return "storage";
		}
		if (path.equals("crafting_table") || path.contains("furnace") || path.equals("smoker") || path.contains("anvil") || path.equals("enchanting_table")
			|| path.equals("brewing_stand") || path.endsWith("_table") || path.equals("loom") || path.equals("stonecutter") || path.equals("grindstone")
			|| path.equals("composter") || path.equals("lectern") || path.equals("cauldron")) {
			return "workstations";
		}
		if (path.equals("farmland") || path.equals("wheat") || path.equals("carrots") || path.equals("potatoes") || path.equals("beetroots")
			|| path.endsWith("_stem") && path.contains("melon") || path.contains("pumpkin_stem") || path.equals("nether_wart")) {
			return "crops";
		}
		if (path.contains("torch") || path.contains("lantern") || path.contains("campfire")) {
			return "lights";
		}
		if (path.endsWith("_fence") || path.endsWith("_fence_gate") || path.endsWith("_wall")) {
			return "fences or walls";
		}
		if (path.contains("glass")) {
			return "windows";
		}
		if (path.endsWith("_sign") || path.endsWith("_hanging_sign")) {
			return "signs";
		}
		if (path.contains("rail")) {
			return "rails";
		}
		if (path.equals("bell")) {
			return "a bell";
		}
		if (path.equals("spawner")) {
			return "a mob spawner";
		}
		if (path.equals("dirt_path")) {
			return "paths";
		}
		return null;
	}

	private static JsonObject corner(int x, int y, int z) {
		JsonObject json = new JsonObject();
		json.addProperty("x", x);
		json.addProperty("y", y);
		json.addProperty("z", z);
		return json;
	}

	/** Villagers, golems, players and animals that someone looks after (a name, an owner, a lead). */
	private static JsonObject living(ClientLevel level, LocalPlayer player, int r, int h) {
		JsonObject json = new JsonObject();
		int villagers = 0;
		int golems = 0;
		JsonArray cared = new JsonArray();
		JsonArray players = new JsonArray();
		AABB box = player.getBoundingBox().inflate(r, h, r);
		for (Entity entity : level.getEntities(player, box)) {
			if (entity instanceof AbstractVillager) {
				villagers++;
			} else if (entity instanceof AbstractGolem && !(entity instanceof net.minecraft.world.entity.monster.Shulker)) {
				golems++;
			} else if (entity instanceof Player other) {
				players.add(other.getGameProfile().name());
			}
			boolean owned = entity instanceof OwnableEntity ownable && ownable.getOwnerReference() != null;
			boolean leashed = entity instanceof Leashable leashable && leashable.isLeashed();
			if (owned || leashed || entity.hasCustomName()) {
				String what = EntityType.getKey(entity.getType()).getPath() + (entity.hasCustomName() ? " named " + entity.getCustomName().getString() : "")
					+ (owned ? " (tamed)" : "") + (leashed ? " (on a lead)" : "") + " at " + entity.blockPosition().toShortString();
				if (cared.size() < 10) {
					cared.add(what);
				}
			}
		}
		json.addProperty("villagers", villagers);
		json.addProperty("golems", golems);
		json.add("lookedAfterAnimals", cared);
		json.add("players", players);
		return json;
	}

	/** One axis of an extent: "-1179..-1173", or "74" when it is one block. */
	private static String span(JsonObject from, JsonObject to, String axis) {
		int a = from.get(axis).getAsInt();
		int b = to.get(axis).getAsInt();
		return a == b ? Integer.toString(a) : a + ".." + b;
	}

	/** " at [...]" with the groups listed under this name, or nothing. */
	private static String list(JsonObject dark, String name) {
		return dark.has(name) ? " at " + dark.getAsJsonArray(name).asList().stream().map(e -> e.getAsString()).toList() : "";
	}

	private static String summary(List<JsonObject> structures, int scattered, JsonObject living, int r, JsonObject darkness, Loaded.Coverage coverage) {
		StringBuilder text = new StringBuilder();
		String loaded = coverage.complete() ? "" : " where loaded";
		if (structures.isEmpty()) {
			text.append("no blocks other than terrain and wild plants within ").append(r).append(" blocks").append(loaded);
		} else {
			text.append(structures.size()).append(" structure").append(structures.size() == 1 ? "" : "s")
				.append(" (blocks other than terrain and wild plants, put there by people or generated with a ruin, village or mineshaft) within ")
				.append(r).append(" blocks").append(loaded).append(":");
			for (JsonObject json : structures.subList(0, Math.min(8, structures.size()))) {
				JsonObject from = json.getAsJsonObject("from");
				JsonObject to = json.getAsJsonObject("to");
				text.append("\n#").append(json.get("id").getAsInt()).append(": ").append(json.get("blocks").getAsInt()).append(" blocks from ")
					.append(from.get("x")).append(' ').append(from.get("y")).append(' ').append(from.get("z")).append(" to ")
					.append(to.get("x")).append(' ').append(to.get("y")).append(' ').append(to.get("z")).append(", ")
					.append(json.get("distance").getAsDouble()).append(" away");
				if (json.get("underground").getAsBoolean()) {
					text.append(", no sky light above it");
				}
				text.append("; ").append(json.getAsJsonObject("materials").entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
				if (!json.getAsJsonArray("features").isEmpty()) {
					text.append("; contains ").append(json.getAsJsonArray("features").asList().stream().map(e -> e.getAsString()).toList());
				}
				if (!json.getAsJsonArray("inAreas").isEmpty()) {
					text.append("; in your areas ").append(json.getAsJsonArray("inAreas").asList().stream().map(e -> e.getAsString()).toList());
				}
				if (json.has("darkFloorSpots")) {
					JsonObject dark = json.getAsJsonObject("darkFloorSpots");
					text.append("; dark floor spots (block light 0) in and on it: ").append(dark.get("underCover").getAsInt()).append(" under cover").append(list(dark, "underCoverAt"))
						.append(", ").append(dark.get("openAbove").getAsInt()).append(" open above").append(list(dark, "openAboveAt"));
					if (dark.get("openAboveLight1To8").getAsInt() > 0) {
						text.append("; open above with block light 1 to 8: ").append(dark.get("openAboveLight1To8").getAsInt()).append(list(dark, "openAboveLight1To8At"))
							.append(" (pillager patrols can appear by day on open floor with block light 0 to 8, never on lower-half slabs)");
					}
				}
			}
		}
		int dark = darkness.get("darkByDay").getAsInt();
		if (dark > 0) {
			int dug = darkness.get("darkByDayWhereYouDug").getAsInt();
			text.append("\n").append(dark).append(" dark floor spots daylight hardly reaches (block light 0, sky light 7 or less, room to stand: monsters spawn there by day too)")
				.append(dug > 0 ? ", " + dug + " of them where you dug" : "").append("; in ").append(darkness.get("groups").getAsInt())
				.append(" connected group(s), the nearest and the biggest (spot nearest its middle, spots, extent): ")
				.append(darkness.getAsJsonArray("darkByDayAround").asList().stream().map(e -> groupText(e.getAsJsonObject())).toList());
		}
		if (scattered > 0) {
			text.append("\n").append(scattered).append(" scattered single blocks of that kind (a torch, a lone block...)");
		}
		int villagers = living.get("villagers").getAsInt();
		if (villagers > 0) {
			text.append("\n").append(villagers).append(" villagers");
		}
		if (!living.getAsJsonArray("lookedAfterAnimals").isEmpty()) {
			text.append("\nanimals with a name, an owner or a lead: ").append(living.getAsJsonArray("lookedAfterAnimals").asList().stream().map(e -> e.getAsString()).toList());
		}
		if (!coverage.complete()) {
			text.append("\n").append(coverage.note("within " + r + " blocks"));
		}
		return text.toString();
	}
}
