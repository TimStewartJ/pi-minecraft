package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.timstewart.piagent.SeenLog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * What the client has seen of the land while travelling, as a player remembers it: the biomes it passed through and
 * where, and where it saw blocks worth coming back for (logs by kind, ores, blocks that need a diamond pickaxe, snow,
 * ice, clay, sand, gravel, mud, moss, pumpkins, melons, sugar cane, bamboo, cactus). Each chunk is looked over once as it
 * loads, a little per tick, by its sections' palettes (a section without such a block is skipped unread). find_block
 * says from here where a block was last seen when none is in range; the survey names the biomes around and those seen
 * further off. Saved per server, dimension and world in {@code config/pi-agent-seen.json}. Client thread.
 */
final class Seen {
	/** A block kind's spots: one per 32 blocks, the 10 seen last. */
	static final SeenLog BLOCKS = new SeenLog(32, 10, 8);
	/** A biome's spots: one per 64 blocks, the 10 seen last. */
	static final SeenLog BIOMES = new SeenLog(64, 10, 8);
	private static final Set<String> MATERIALS = Set.of("snow", "snow_block", "powder_snow", "ice", "packed_ice", "blue_ice", "clay", "sand", "red_sand",
		"gravel", "mud", "moss_block", "pumpkin", "melon", "sugar_cane", "bamboo", "cactus");
	/** Time a tick may spend looking over newly loaded chunks. */
	private static final long BUDGET_NANOS = 1_000_000;
	private static final int MAX_QUEUE = 4096;
	private static final int SAVE_TICKS = 600;
	private static final int FEET_TICKS = 40;
	private static final int LOG_BATCH = 64;
	private static final int SETTLE_TICKS = 40;

	private static final LinkedHashSet<Long> queue = new LinkedHashSet<>();
	private static ClientLevel queuedLevel;
	private static Map<Block, String> notable;
	private static ClientLevel notableLevel;
	private static Path file;
	private static boolean dirty;
	private static int clock;
	private static int batchChunks;
	private static int lastArrival;
	private static long batchNanos;
	private static long batchSlowest;

	private Seen() {
	}

	static void load(Path path) {
		file = path;
		if (!Files.isRegularFile(path)) {
			return;
		}
		try {
			JsonObject json = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
			BLOCKS.load(json.has("blocks") ? json.getAsJsonObject("blocks") : new JsonObject());
			BIOMES.load(json.has("biomes") ? json.getAsJsonObject("biomes") : new JsonObject());
		} catch (Exception e) {
			PiAgentClient.LOG.warn("pi-agent seen: could not read {}", path, e);
		}
	}

	private static void save() {
		dirty = false;
		if (file == null) {
			return;
		}
		JsonObject json = new JsonObject();
		json.add("blocks", BLOCKS.toJson());
		json.add("biomes", BIOMES.toJson());
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Path temp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(temp, json.toString());
			Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		} catch (Exception e) {
			PiAgentClient.LOG.warn("pi-agent seen: could not save {}", file, e);
		}
	}

	/**
	 * Forgets everything seen, in every world, and empties the saved file (the harness's {@code forget}); the chunks loaded
	 * now are looked over again. Returns how many spots there were.
	 */
	static int forget(Minecraft mc) {
		int count = BLOCKS.clear() + BIOMES.clear();
		queue.clear();
		save();
		if (mc.level != null && mc.player != null) {
			queuedLevel = mc.level;
			int reach = mc.options.getEffectiveRenderDistance() + 2;
			ChunkPos at = mc.player.chunkPosition();
			for (int cx = at.x() - reach; cx <= at.x() + reach; cx++) {
				for (int cz = at.z() - reach; cz <= at.z() + reach; cz++) {
					if (loaded(mc.level, cx, cz)) {
						queue.add(ChunkPos.pack(cx, cz));
					}
				}
			}
		}
		return count;
	}

	/** Whether the client has a chunk's blocks (for one it does not, the level has an empty stand-in, and hasChunk says yes). */
	static boolean loaded(ClientLevel level, int cx, int cz) {
		return !(level.getChunk(cx, cz) instanceof EmptyLevelChunk);
	}

	/** A chunk arrived: looked over in the coming ticks. */
	static void chunkLoaded(ClientLevel level, LevelChunk chunk) {
		if (level != queuedLevel) {
			queue.clear();
			queuedLevel = level;
		}
		if (queue.size() < MAX_QUEUE) {
			queue.add(chunk.getPos().pack());
		}
		lastArrival = clock;
	}

	static void tick(Minecraft mc) {
		clock++;
		ClientLevel level = mc.level;
		LocalPlayer player = mc.player;
		if (dirty && clock % SAVE_TICKS == 0) {
			save();
		}
		if (level == null || player == null) {
			return;
		}
		long now = System.currentTimeMillis();
		String place = null;
		if (level == queuedLevel && !queue.isEmpty()) {
			place = Changes.place(level);
			long deadline = System.nanoTime() + BUDGET_NANOS;
			Iterator<Long> next = queue.iterator();
			while (next.hasNext() && System.nanoTime() < deadline) {
				long key = next.next();
				next.remove();
				if (loaded(level, ChunkPos.getX(key), ChunkPos.getZ(key))) {
					long started = System.nanoTime();
					lookOver(level, level.getChunk(ChunkPos.getX(key), ChunkPos.getZ(key)), place, now);
					long took = System.nanoTime() - started;
					batchChunks++;
					batchNanos += took;
					batchSlowest = Math.max(batchSlowest, took);
					dirty = true;
				}
			}
		}
		// once chunks stop arriving (after joining, a teleport, a journey): how long looking them over took
		if (batchChunks > 0 && queue.isEmpty() && clock - lastArrival > SETTLE_TICKS) {
			if (batchChunks >= LOG_BATCH) {
				PiAgentClient.LOG.info("pi-agent seen: looked over {} chunks in {} ms (slowest {} ms); remembering {} block and {} biome spots", batchChunks,
					String.format(Locale.ROOT, "%.1f", batchNanos / 1e6), String.format(Locale.ROOT, "%.2f", batchSlowest / 1e6), BLOCKS.size(), BIOMES.size());
			}
			batchChunks = 0;
			batchNanos = 0;
			batchSlowest = 0;
		}
		// the biome where it stands (under the ground too: a cave has its own)
		if (clock % FEET_TICKS == 0) {
			BlockPos feet = player.blockPosition();
			BIOMES.see(place != null ? place : Changes.place(level), biome(level.getChunkAt(feet), feet), feet.getX(), feet.getY(), feet.getZ(), now, null);
			dirty = true;
		}
	}

	/** The blocks worth remembering, by kind: logs, ores, blocks that need a diamond pickaxe, and some natural materials. */
	private static Map<Block, String> notable(ClientLevel level) {
		if (notable == null || notableLevel != level) {
			Map<Block, String> map = new IdentityHashMap<>();
			for (Block block : BuiltInRegistries.BLOCK) {
				Identifier id = BuiltInRegistries.BLOCK.getKey(block);
				String path = id.getPath();
				BlockState state = block.defaultBlockState();
				if (state.is(BlockTags.LOGS) || path.endsWith("_ore") || state.is(BlockTags.NEEDS_DIAMOND_TOOL)
					|| (id.getNamespace().equals("minecraft") && MATERIALS.contains(path))) {
					map.put(block, name(id));
				}
			}
			notable = map;
			notableLevel = level;
		}
		return notable;
	}

	private static String name(Identifier id) {
		return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
	}

	static String biome(ChunkAccess chunk, BlockPos pos) {
		return biomeName(chunk.getNoiseBiome(QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()), QuartPos.fromBlock(pos.getZ())));
	}

	private static String biomeName(Holder<Biome> holder) {
		return holder.unwrapKey().map(key -> name(key.identifier())).orElse("unknown");
	}

	/** One chunk: the highest block of each notable kind in it, and its biomes on the surface. */
	private static void lookOver(ClientLevel level, LevelChunk chunk, String place, long now) {
		Map<Block, String> kinds = notable(level);
		Map<String, BlockPos> found = new HashMap<>();
		LevelChunkSection[] sections = chunk.getSections();
		int baseX = chunk.getPos().getMinBlockX();
		int baseZ = chunk.getPos().getMinBlockZ();
		for (int index = sections.length - 1; index >= 0; index--) {
			LevelChunkSection section = sections[index];
			if (section == null || section.hasOnlyAir()) {
				continue;
			}
			// the palette says which kinds the section may hold, without reading its blocks
			Set<String> here = new HashSet<>();
			section.maybeHas(state -> {
				String kind = kinds.get(state.getBlock());
				if (kind != null && !found.containsKey(kind)) {
					here.add(kind);
				}
				return false;
			});
			if (here.isEmpty()) {
				continue;
			}
			int sectionY = level.getSectionYFromSectionIndex(index) << 4;
			search:
			for (int ly = 15; ly >= 0; ly--) {
				for (int lx = 0; lx < 16; lx++) {
					for (int lz = 0; lz < 16; lz++) {
						String kind = kinds.get(section.getBlockState(lx, ly, lz).getBlock());
						if (kind != null && here.remove(kind)) {
							found.put(kind, new BlockPos(baseX + lx, sectionY + ly, baseZ + lz));
							if (here.isEmpty()) {
								break search;
							}
						}
					}
				}
			}
		}
		BLOCKS.lookedOver(place, baseX, baseZ, baseX + 15, baseZ + 15, found.keySet());
		found.forEach((kind, pos) -> BLOCKS.see(place, kind, pos.getX(), pos.getY(), pos.getZ(), now, biome(chunk, pos)));
		for (int[] at : SAMPLES) {
			int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, at[0], at[1]);
			BlockPos pos = new BlockPos(baseX + at[0], y, baseZ + at[1]);
			BIOMES.see(place, biome(chunk, pos), pos.getX(), pos.getY(), pos.getZ(), now, null);
		}
	}

	/** Where in a chunk its surface biome is read: the middles of its quarters. */
	private static final int[][] SAMPLES = {{4, 4}, {12, 4}, {4, 12}, {12, 12}};

	/**
	 * For find_block that found nothing within {@code radius}: where the nearest block it asks for was last seen beyond
	 * that, the biome there and where that biome is nearest; or that none was seen. Null when it asks for no kind kept
	 * track of.
	 */
	static String note(ClientLevel level, LocalPlayer player, Predicate<BlockState> test, int radius) {
		Map<Block, String> kinds = notable(level);
		List<String> asked = new ArrayList<>();
		boolean all = true;
		for (Block block : BuiltInRegistries.BLOCK) {
			if (test.test(block.defaultBlockState())) {
				String kind = kinds.get(block);
				if (kind == null) {
					all = false;
				} else {
					asked.add(kind);
				}
			}
		}
		if (asked.isEmpty()) {
			return null;
		}
		String place = Changes.place(level);
		long now = System.currentTimeMillis();
		SeenLog.Found found;
		while ((found = BLOCKS.nearest(place, asked, player.getX(), player.getY(), player.getZ(), radius)) != null) {
			SeenLog.Spot spot = found.spot();
			BlockPos pos = new BlockPos(spot.x(), spot.y(), spot.z());
			// gone since (felled, dug, or no longer there): forgotten
			if (!loaded(level, pos.getX() >> 4, pos.getZ() >> 4) || test.test(level.getBlockState(pos))) {
				break;
			}
			BLOCKS.forget(place, found.kind(), spot);
			dirty = true;
		}
		if (found == null) {
			return all ? "none seen anywhere else so far" : null;
		}
		SeenLog.Spot spot = found.spot();
		StringBuilder text = new StringBuilder("last seen: ").append(SeenLog.describe(found.kind(), spot, player.getX(), player.getZ(), now));
		// where that biome lies nearer than the block, if it does
		if (spot.biome() != null) {
			BlockPos feet = player.blockPosition();
			SeenLog.Found biome = BIOMES.nearest(place, List.of(spot.biome()), player.getX(), player.getZ());
			if (spot.biome().equals(biome(level.getChunkAt(feet), feet))) {
				text.append("; you stand in ").append(spot.biome()).append(" now");
			} else if (biome != null && biome.spot().distance(player.getX(), player.getZ()) < spot.distance(player.getX(), player.getZ()) - 32) {
				text.append("; ").append(spot.biome()).append(" nearest seen at ").append(biome.spot().x()).append(' ').append(biome.spot().z()).append(" (")
					.append(SeenLog.away(biome.spot(), player.getX(), player.getZ())).append(", ").append(SeenLog.ago(now - biome.spot().at())).append(')');
			}
		}
		return text.toString();
	}

	/**
	 * The biomes as far as the land is loaded (the view distance): the one where the player stands, each other's nearest
	 * part with its distance and direction, and biomes seen before further off (where, and when).
	 */
	static String biomes(Minecraft mc, ClientLevel level, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		String here = biome(level.getChunkAt(feet), feet);
		Map<String, double[]> nearest = new HashMap<>();
		int reach = mc.options.getEffectiveRenderDistance() + 1;
		ChunkPos at = player.chunkPosition();
		for (int cx = at.x() - reach; cx <= at.x() + reach; cx++) {
			for (int cz = at.z() - reach; cz <= at.z() + reach; cz++) {
				if (!loaded(level, cx, cz)) {
					continue;
				}
				LevelChunk chunk = level.getChunk(cx, cz);
				for (int[] sample : SAMPLES) {
					int x = (cx << 4) + sample[0];
					int z = (cz << 4) + sample[1];
					BlockPos pos = new BlockPos(x, chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), z);
					double distance = Math.hypot(x + 0.5 - player.getX(), z + 0.5 - player.getZ());
					double[] best = nearest.computeIfAbsent(biome(chunk, pos), key -> new double[] {Double.MAX_VALUE, 0, 0});
					if (distance < best[0]) {
						best[0] = distance;
						best[1] = x + 0.5 - player.getX();
						best[2] = z + 0.5 - player.getZ();
					}
				}
			}
		}
		StringBuilder text = new StringBuilder("here ").append(here);
		List<Map.Entry<String, double[]>> around = nearest.entrySet().stream().filter(entry -> !entry.getKey().equals(here))
			.sorted(Comparator.comparingDouble(entry -> entry.getValue()[0])).limit(12).toList();
		if (!around.isEmpty()) {
			text.append("; within ").append(reach * 16).append(" blocks: ");
			text.append(String.join(", ", around.stream().map(entry -> String.format(Locale.ROOT, "%s %d %s", entry.getKey(),
				Math.round(entry.getValue()[0]), SeenLog.compass(entry.getValue()[1], entry.getValue()[2]))).toList()));
		}
		String place = Changes.place(level);
		long now = System.currentTimeMillis();
		List<SeenLog.Found> further = new ArrayList<>();
		for (String biome : BIOMES.kinds(place)) {
			if (!biome.equals(here) && !nearest.containsKey(biome)) {
				SeenLog.Found found = BIOMES.nearest(place, List.of(biome), player.getX(), player.getZ());
				if (found != null) {
					further.add(found);
				}
			}
		}
		further.sort(Comparator.comparingDouble(found -> found.spot().distance(player.getX(), player.getZ())));
		if (!further.isEmpty()) {
			text.append("; seen further off: ");
			text.append(String.join(", ", further.stream().limit(8).map(found -> String.format(Locale.ROOT, "%s at %d %d (%s, %s)", found.kind(),
				found.spot().x(), found.spot().z(), SeenLog.away(found.spot(), player.getX(), player.getZ()), SeenLog.ago(now - found.spot().at()))).toList()));
		}
		return text.toString();
	}
}
