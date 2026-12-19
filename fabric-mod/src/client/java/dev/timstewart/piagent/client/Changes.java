package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Everything the bot has changed in the world, as a net difference: for every spot it broke or placed a block in (or
 * trampled), what was there before and what is there now. Whoever drove the change is recorded too (the agent's
 * action, pathfinding, a reflex), and the job it happened in. A spot that is back to what it was (or to the same
 * kind of ground: dirt where grass was, cobblestone where stone was) is forgotten.
 * <p>
 * The agent sees its own mess here: holes it dug, blocks it left, farmland it trampled. A job ({@link #begin}) marks
 * where the agent means to work; {@link #review} reports what changed outside that, and what was left behind.
 * Saved per server and dimension in {@code config/pi-agent-changes.json}. Client thread.
 */
final class Changes {
	enum Kind { DUG, PLACED, REPLACED }

	static final class Entry {
		final String place;
		final BlockPos pos;
		final String original;
		String current;
		/** The job, cause and time of the latest change to the spot (a review asks what the job changed). */
		String job;
		String cause;
		long at;
		/** The world's game time when it was last changed (0: unknown); a world whose clock is behind it is another world. */
		long gameTime;
		/** Farmland trampled to dirt: only farmland again puts it back (dirt is not the same ground for a field). */
		boolean trampled;
		/** Only overlapping jobs need a second baseline. A round trip also restores the old attribution. */
		String jobWas;
		Entry prior;

		Entry(String place, BlockPos pos, String original, String current, String job, String cause, long at, long gameTime) {
			this.gameTime = gameTime;
			this.trampled = cause.equals("trampled");
			this.place = place;
			this.pos = pos;
			this.original = original;
			this.current = current;
			this.job = job;
			this.cause = cause;
			this.at = at;
		}

		Entry forJob() {
			if (jobWas == null) return this;
			Entry delta = new Entry(place, pos, jobWas, current, job, cause, at, gameTime);
			delta.trampled |= trampled && block(jobWas) == Blocks.FARMLAND;
			return delta;
		}

		boolean worldChanged() {
			return jobWas == null || !restored(this, current);
		}

		/** On restoring a job's baseline, keep the earlier observation, including its job and date. */
		Entry remaining() {
			if (!restored(forJob(), current)) return this;
			if (prior != null) {
				prior.current = current;
				return prior.remaining();
			}
			if (jobWas == null || restored(this, current)) return null;
			// Older ownership may have aged out, but the lifetime change has not.
			job = "";
			jobWas = null;
			return this;
		}

		Kind kind() {
			if (isEmpty(original)) {
				return Kind.PLACED;
			}
			return isEmpty(current) ? Kind.DUG : Kind.REPLACED;
		}

		String originalBlock() {
			int bracket = original.indexOf('[');
			return bracket < 0 ? original : original.substring(0, bracket);
		}

		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.add("position", Terrain.json(pos));
			json.addProperty("was", original.replace("minecraft:", ""));
			json.addProperty("now", current.replace("minecraft:", ""));
			json.addProperty("by", cause);
			if (!job.isEmpty()) {
				json.addProperty("job", job);
			}
			return json;
		}
	}

	/** A job: what it is called, the box it is meant to change, when it began and where, and the plan it works to (or null). */
	record Job(String name, AABB area, long startedAt, long startedGameTime, String place, Plan plan) {
		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("name", name);
			if (area != null) {
				json.add("area", Terrain.boxJson(area));
			}
			json.addProperty("startedAt", startedAt);
			json.addProperty("startedGameTime", startedGameTime);
			json.addProperty("place", place);
			if (plan != null) {
				json.add("plan", plan.toJson());
			}
			return json;
		}

		static Job fromJson(JsonObject json) {
			AABB area = null;
			if (json.has("area")) {
				JsonObject from = json.getAsJsonObject("area").getAsJsonObject("from");
				JsonObject to = json.getAsJsonObject("area").getAsJsonObject("to");
				area = new AABB(from.get("x").getAsInt(), from.get("y").getAsInt(), from.get("z").getAsInt(), to.get("x").getAsInt() + 1, to.get("y").getAsInt() + 1,
					to.get("z").getAsInt() + 1);
			}
			return new Job(json.get("name").getAsString(), area, json.get("startedAt").getAsLong(), json.get("startedGameTime").getAsLong(),
				json.has("place") ? json.get("place").getAsString() : "", json.has("plan") ? Plan.fromJson(json.getAsJsonObject("plan")) : null);
		}
	}

	private static final int MAX_ENTRIES = 20_000;
	private static final int SAVE_TICKS = 100;
	private static final Set<String> EMPTY = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air", "minecraft:water", "minecraft:lava",
		"minecraft:short_grass", "minecraft:tall_grass", "minecraft:fern", "minecraft:large_fern", "minecraft:snow", "minecraft:leaf_litter",
		"minecraft:short_dry_grass", "minecraft:tall_dry_grass", "minecraft:bush", "minecraft:dead_bush", "minecraft:vine", "minecraft:seagrass",
		"minecraft:tall_seagrass");
	/** Kinds of ground that count as the same when a hole is filled back in. */
	private static final List<Set<String>> SAME_GROUND = List.of(
		Set.of("dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol", "mycelium", "farmland", "dirt_path", "mud"),
		Set.of("stone", "cobblestone", "andesite", "diorite", "granite", "tuff", "mossy_cobblestone"),
		Set.of("deepslate", "cobbled_deepslate"),
		Set.of("sand", "red_sand", "sandstone"),
		Set.of("netherrack"), Set.of("gravel"), Set.of("clay"));

	private static final Map<Long, Entry> entries = new LinkedHashMap<>();
	private static Path file;
	private static boolean dirty;
	private static boolean jobDirty;
	private static int clock;
	private static Job job;
	private static String lastPlace = "";

	private Changes() {
	}

	/** The open job is kept beside the ledger, so it outlasts a restart of the client. */
	private static Path jobFile() {
		return file.resolveSibling("pi-agent-job.json");
	}

	static void load(Path path) {
		file = path;
		Path jobs = jobFile();
		if (Files.isRegularFile(jobs)) {
			try {
				JsonElement saved = JsonParser.parseString(Files.readString(jobs));
				job = saved.isJsonObject() && saved.getAsJsonObject().has("name") ? Job.fromJson(saved.getAsJsonObject()) : null;
			} catch (Exception e) {
				PiAgentClient.LOG.warn("pi-agent changes: could not read {}", jobs, e);
			}
		}
		if (!Files.isRegularFile(path)) {
			return;
		}
		try {
			for (JsonElement element : JsonParser.parseString(Files.readString(path)).getAsJsonArray()) {
				JsonObject json = element.getAsJsonObject();
				Entry entry = readEntry(json);
				if (json.has("prior")) entry.prior = readEntry(json.getAsJsonObject("prior"));
				entries.put(key(entry.place, entry.pos), entry);
			}
		} catch (Exception e) {
			PiAgentClient.LOG.warn("pi-agent changes: could not read {}", path, e);
		}
	}

	private static Entry readEntry(JsonObject json) {
		BlockPos pos = new BlockPos(json.get("x").getAsInt(), json.get("y").getAsInt(), json.get("z").getAsInt());
		Entry entry = new Entry(json.get("place").getAsString(), pos, json.get("was").getAsString(), json.get("now").getAsString(),
			json.has("job") ? json.get("job").getAsString() : "", json.get("by").getAsString(), json.get("at").getAsLong(),
			json.has("t") ? json.get("t").getAsLong() : 0);
		entry.trampled |= json.has("tr") && json.get("tr").getAsBoolean();
		entry.jobWas = json.has("jobWas") ? json.get("jobWas").getAsString() : null;
		return entry;
	}

	private static JsonObject writeEntry(Entry entry) {
		JsonObject json = Terrain.json(entry.pos);
		json.addProperty("place", entry.place);
		json.addProperty("was", entry.original);
		json.addProperty("now", entry.current);
		json.addProperty("job", entry.job);
		json.addProperty("by", entry.cause);
		json.addProperty("at", entry.at);
		json.addProperty("t", entry.gameTime);
		if (entry.trampled) json.addProperty("tr", true);
		if (entry.jobWas != null) json.addProperty("jobWas", entry.jobWas);
		return json;
	}

	/** The server, the dimension and the world itself (its hashed seed): a new world on the same address is another place. */
	static String place(ClientLevel level) {
		ServerData server = Minecraft.getInstance().getCurrentServer();
		long seed = ((dev.timstewart.piagent.client.mixin.BiomeManagerAccessor) level.getBiomeManager()).piAgent$seed();
		return (server == null ? "local" : server.ip) + "|" + level.dimension().identifier() + "|" + Long.toHexString(seed);
	}

	private static long key(String place, BlockPos pos) {
		return pos.asLong() * 31 + place.hashCode();
	}

	static boolean isEmpty(String state) {
		int bracket = state.indexOf('[');
		return EMPTY.contains(bracket < 0 ? state : state.substring(0, bracket));
	}

	/** A block state as Minecraft writes it: {@code minecraft:oak_stairs[facing=north,half=bottom]}. */
	static String stateString(BlockState state) {
		String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
		String properties = state.getValues().map(value -> value.property().getName() + "=" + value.valueName()).collect(Collectors.joining(","));
		return properties.isEmpty() ? id : id + "[" + properties + "]";
	}

	static Block block(String state) {
		int bracket = state.indexOf('[');
		Identifier id = Identifier.tryParse(bracket < 0 ? state : state.substring(0, bracket));
		return id == null ? Blocks.AIR : BuiltInRegistries.BLOCK.getOptional(id).orElse(Blocks.AIR);
	}

	static List<Set<String>> sameGroundGroups() {
		return SAME_GROUND;
	}

	private static boolean sameGround(String a, String b) {
		String x = block(a) == Blocks.AIR ? a : BuiltInRegistries.BLOCK.getKey(block(a)).getPath();
		String y = block(b) == Blocks.AIR ? b : BuiltInRegistries.BLOCK.getKey(block(b)).getPath();
		if (x.equals(y)) {
			return true;
		}
		return SAME_GROUND.stream().anyMatch(group -> group.contains(x) && group.contains(y));
	}

	/** Who is changing the world right now: the agent's running action, a reflex, or pathfinding. */
	static String cause() {
		Guardian guardian = PiAgentClient.guardian();
		if (guardian != null && guardian.active()) {
			return "combat reflex";
		}
		String action = PiAgentClient.runner().currentType();
		return action == null ? "reflex" : action;
	}

	/** A spot changed from {@code before} to {@code after} because of the bot. */
	static void record(ClientLevel level, BlockPos pos, String before, String after, String cause, Job owner) {
		String place = place(level);
		lastPlace = place;
		long key = key(place, pos);
		Entry entry = entries.get(key);
		// someone else changed the spot since (or the world was replaced): what the bot did there is gone, start afresh
		if (entry != null && (stale(level, entry) || block(entry.current) != block(before))) {
			entries.remove(key);
			entry = null;
		}
		String tag = owner == null ? "" : owner.name;
		if (entry == null) {
			entry = new Entry(place, pos.immutable(), before, after, tag, cause, System.currentTimeMillis(), level.getGameTime());
		} else {
			if (owner != null && (!tag.equals(entry.job) || entry.at < owner.startedAt)) {
				Entry old = entry;
				old.prior = null; // one previous attribution, not an unbounded stack of jobs
				entry = new Entry(place, pos.immutable(), old.original, after, tag, cause, 0, 0);
				entry.prior = old;
				entry.jobWas = before;
				entry.trampled |= old.trampled;
			} else if (owner == null) {
				entry.prior = null;
				entry.jobWas = null;
			}
			entry.current = after;
			entry.job = tag;
			entry.cause = cause;
			entry.at = System.currentTimeMillis();
			entry.gameTime = level.getGameTime();
			entry.trampled |= cause.equals("trampled");
		}
		Entry remaining = entry.remaining();
		if (remaining == null) entries.remove(key);
		else entries.put(key, remaining);
		while (entries.size() > MAX_ENTRIES) {
			entries.remove(entries.keySet().iterator().next());
		}
		dirty = true;
	}

	/** Whether the bot dug {@code pos} out of solid ground and it is still open (so filling it back in is a repair). */
	static boolean dugOut(ClientLevel level, BlockPos pos) {
		Entry entry = entries.get(key(place(level), pos));
		return entry != null && !stale(level, entry) && !isEmpty(entry.original) && isEmpty(entry.current);
	}

	/** Whether the block at {@code pos} is one the bot put where nothing was (its own, to take away again). */
	static boolean placedByBot(ClientLevel level, BlockPos pos) {
		Entry entry = entries.get(key(place(level), pos));
		return entry != null && !stale(level, entry) && entry.worldChanged() && entry.kind() == Kind.PLACED;
	}

	/** Net losses outside the plan relative to this worker, even on previously changed ground. */
	static List<Entry> brokenOutside(List<Entry> edits, java.util.function.Predicate<BlockPos> planned) {
		return edits.stream().filter(entry -> entry.kind() != Kind.PLACED && !planned.test(entry.pos)).toList();
	}

	/** Up to {@code max} of them: [{x, y, z, was, now}]. */
	static JsonArray entriesJson(List<Entry> list, int max) {
		JsonArray array = new JsonArray();
		list.stream().limit(max).forEach(entry -> {
			JsonObject json = Terrain.json(entry.pos);
			json.addProperty("was", entry.original.replace("minecraft:", ""));
			json.addProperty("now", entry.current.replace("minecraft:", ""));
			array.add(json);
		});
		return array;
	}

	/** "broke nothing outside the plan", or "broke 2 blocks outside the plan: oak_planks at x y z, ...". */
	static String describeBroken(List<Entry> list) {
		if (list.isEmpty()) {
			return "broke nothing outside the plan";
		}
		return "broke " + list.size() + " block" + (list.size() == 1 ? "" : "s") + " outside the plan: " + String.join(", ", list.stream().limit(5)
			.map(entry -> entry.originalBlock().replace("minecraft:", "") + " at " + entry.pos.getX() + " " + entry.pos.getY() + " " + entry.pos.getZ()).toList())
			+ (list.size() > 5 ? " and " + (list.size() - 5) + " more" : "") + " (before this action; minecraft_undo preview may show an older state)";
	}

	/** Noted in a world whose clock has since gone back: the world was replaced (reset, or a new one on the same address). */
	private static boolean stale(ClientLevel level, Entry entry) {
		return entry.gameTime > level.getGameTime() + STALE_SLACK_TICKS;
	}

	private static final long STALE_SLACK_TICKS = 200;

	/** Back to what it was, or to the same kind of ground (trampled farmland only counts once it is farmland again). */
	static boolean restored(Entry entry, String now) {
		if (entry.original.equals(now) || (isEmpty(entry.original) && isEmpty(now))) {
			return true;
		}
		if (entry.trampled) {
			return block(now) == Blocks.FARMLAND;
		}
		return !isEmpty(entry.original) && !isEmpty(now) && sameGround(entry.original, now);
	}

	/** Entries here (this server and dimension) whose spot still differs from what it was, refreshing what is there now. */
	static List<Entry> here(ClientLevel level) {
		return here(level, null);
	}

	private static List<Entry> here(ClientLevel level, String jobName) {
		String place = place(level);
		Job active = job(level);
		boolean scoped = jobName != null && !jobName.isBlank();
		long since = scoped && active != null && active.name.equalsIgnoreCase(jobName) ? active.startedAt : 0;
		List<Entry> list = new ArrayList<>();
		List<Long> gone = new ArrayList<>();
		for (Map.Entry<Long, Entry> item : entries.entrySet()) {
			Entry entry = item.getValue();
			if (!entry.place.equals(place)) {
				continue;
			}
			if (stale(level, entry)) {
				gone.add(item.getKey());
				continue;
			}
			// A concurrent survey must not refresh the ledger to a predicted edit before record sees its old state.
			if (level.isLoaded(entry.pos) && !WorldEdits.confirming(entry.pos)) {
				String now = stateString(level.getBlockState(entry.pos));
				if (!now.equals(entry.current)) {
					entry.current = now;
					dirty = true;
					entry = entry.remaining();
					if (entry == null) {
						gone.add(item.getKey());
						continue;
					}
					item.setValue(entry);
				}
			}
			if (scoped) {
				if (entry.job.equalsIgnoreCase(jobName) && entry.at >= since) list.add(entry.forJob());
			} else if (entry.worldChanged()) {
				list.add(entry);
			}
		}
		gone.forEach(entries::remove);
		return list;
	}

	static void tick() {
		clock++;
		if ((dirty || jobDirty) && clock % SAVE_TICKS == 0) {
			save();
		}
	}

	/** The open job changed (its plan's stuck spots): saved with the next save. */
	static void jobChanged() {
		jobDirty = true;
	}

	/**
	 * Forgets every change and the open job, in every world, and empties the saved ledger and job (the harness's
	 * {@code forget}). Returns how many changed spots it held.
	 */
	static int forget() {
		int count = entries.size();
		entries.clear();
		job = null;
		lastPlace = "";
		dirty = true;
		jobDirty = true;
		save();
		return count;
	}

	private static void saveJob() {
		jobDirty = false;
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Path target = jobFile();
			Path temp = target.resolveSibling(target.getFileName() + ".tmp");
			Files.writeString(temp, job == null ? "{}" : job.toJson().toString());
			Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		} catch (Exception e) {
			PiAgentClient.LOG.warn("pi-agent changes: could not save the job", e);
		}
	}

	private static void save() {
		if (file != null && jobDirty) {
			saveJob();
		}
		if (!dirty) {
			return;
		}
		dirty = false;
		if (file == null) {
			return;
		}
		JsonArray array = new JsonArray();
		for (Entry entry : entries.values()) {
			JsonObject json = writeEntry(entry);
			if (entry.prior != null) json.add("prior", writeEntry(entry.prior));
			array.add(json);
		}
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Path temp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(temp, array.toString());
			Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		} catch (Exception e) {
			PiAgentClient.LOG.warn("pi-agent changes: could not save {}", file, e);
		}
	}

	// ---- jobs ------------------------------------------------------------------------------------------------------

	static Job job() {
		return job;
	}

	/**
	 * The open job, if it belongs to this world: one saved in another world (another server or seed, or a world whose
	 * clock has gone back since it began: a replaced one) is over and dropped.
	 */
	static Job job(ClientLevel level) {
		Job current = job;
		if (current == null || level == null) {
			return current;
		}
		String[] then = current.place.split("\\|");
		String[] now = place(level).split("\\|");
		boolean otherWorld = then.length == 3 && now.length == 3 && (!then[0].equals(now[0]) || !then[2].equals(now[2]));
		if (otherWorld || current.startedGameTime > level.getGameTime() + STALE_SLACK_TICKS) {
			PiAgentClient.LOG.info("pi-agent changes: the job {} began in another world; dropped", current.name);
			job = null;
			if (file != null) {
				saveJob();
			}
		}
		return job;
	}

	/**
	 * Starts a job: changes from now on are tagged with it; {@code area} (may be null; the plan's bounds when there is a
	 * plan) is where the work is meant to happen, {@code plan} (may be null) what it should end as.
	 */
	static JsonObject begin(ClientLevel level, String name, AABB area, Plan plan) {
		JsonObject previous = job(level) == null ? null : review(level, true);
		if (area == null && plan != null) {
			area = plan.bounds();
		}
		job = new Job(name, area, System.currentTimeMillis(), level.getGameTime(), place(level), plan);
		JsonObject json = new JsonObject();
		json.addProperty("job", name);
		if (area != null) {
			json.add("area", Terrain.boxJson(area));
		}
		if (plan != null) {
			json.add("progress", plan.progress(level, Minecraft.getInstance().player == null ? null : Minecraft.getInstance().player.blockPosition()));
		}
		if (previous != null) {
			json.add("previousJobReview", previous);
		}
		if (file != null) {
			saveJob();
		}
		return json;
	}

	/**
	 * What the current job changed and left behind: changes inside its area (counts) and outside it (clusters), blocks
	 * the bot put down for itself during the job and left (older ones nearby only counted, with the nearest), farmland
	 * it trampled, logs left floating where it felled, items lying around, and an unfinished build. With {@code end},
	 * the job is over.
	 */
	static JsonObject review(ClientLevel level, boolean end) {
		JsonObject json = new JsonObject();
		Job current = job(level);
		if (current == null) {
			json.addProperty("job", "none");
			json.addProperty("message", "no job is running; changes are listed by minecraft_changes");
			return json;
		}
		json.addProperty("job", current.name);
		long seconds = (System.currentTimeMillis() - current.startedAt) / 1000;
		json.addProperty("seconds", seconds);
		List<Entry> mine = here(level, current.name);
		AABB area = current.area;
		List<Entry> inside = area == null ? mine : mine.stream().filter(entry -> in(area, entry)).toList();
		List<Entry> outside = area == null ? List.of() : mine.stream().filter(entry -> !in(area, entry)).toList();
		if (area != null) {
			json.add("area", Terrain.boxJson(area));
			json.add("inside", counts(inside));
			json.add("outside", clusters(outside));
		} else {
			json.add("changed", clusters(mine));
		}
		List<String> problems = new ArrayList<>();
		if (!outside.isEmpty()) {
			problems.add(outside.size() + " blocks changed outside the job's area");
		}
		long dugOutside = outside.stream().filter(entry -> entry.kind() == Kind.DUG).count();
		Litter litter = PiAgentClient.litter();
		if (litter != null && Minecraft.getInstance().player != null) {
			LocalPlayer player = Minecraft.getInstance().player;
			List<Litter.Entry> nearby = litter.here(level, player).stream().filter(entry -> entry.pos().distSqr(player.blockPosition()) < 96 * 96).toList();
			// only what was put down during this job is its own: every review listing all the leftovers nearby as "it
			// put down" said the same 16 blocks for five jobs, one of them 50 blocks away (live, Dobby 11-17)
			List<Litter.Entry> left = nearby.stream().filter(entry -> current.name.equals(entry.job()) && entry.at() >= current.startedAt).toList();
			if (!left.isEmpty()) {
				JsonArray list = new JsonArray();
				left.stream().limit(8).forEach(entry -> list.add(entry.toJson(player)));
				json.add("leftForItself", list);
				problems.add(left.size() + " blocks this job put down only for itself are still standing");
			}
			if (left.size() < nearby.size()) {
				Litter.Entry nearest = nearby.stream().filter(entry -> !left.contains(entry)).findFirst().orElseThrow();
				JsonObject older = new JsonObject();
				older.addProperty("count", nearby.size() - left.size());
				older.add("nearest", nearest.toJson(player));
				json.add("leftForItselfBeforeThisJob", older);
			}
		}
		List<Entry> trampled = mine.stream().filter(entry -> entry.trampled).toList();
		if (!trampled.isEmpty()) {
			JsonArray list = new JsonArray();
			trampled.stream().limit(12).forEach(entry -> list.add(Terrain.json(entry.pos)));
			json.add("trampledFarmland", list);
			problems.add(trampled.size() + " farmland trampled to dirt (till it again with a hoe; replant what was on it)");
		}
		JsonArray floating = floatingLogs(level, mine);
		if (!floating.isEmpty()) {
			json.add("floatingLogs", floating);
			problems.add("logs left hanging above where trees were felled");
		}
		JsonObject items = itemsAround(level, mine, area);
		if (items.size() > 0) {
			json.add("itemsLying", items);
			problems.add("items lying on the ground around the work");
		}
		JsonObject unfinished = BuildTask.lastUnfinished();
		if (unfinished != null && unfinished.get("at").getAsLong() >= current.startedAt) {
			json.add("unfinishedBuild", unfinished);
			problems.add("a build stopped before it was done (its blocks stand half-built: finish it or minecraft_undo them)");
		}
		if (dugOutside > 0) {
			json.addProperty("note", "minecraft_undo with this job name previews or restores this job's changes; without it the baseline can be older");
		}
		JsonArray list = new JsonArray();
		problems.forEach(list::add);
		json.add("problems", list);
		json.addProperty("tidy", problems.isEmpty());
		if (current.plan != null) {
			current.plan.changed();
			json.add("progress", current.plan.progress(level, Minecraft.getInstance().player == null ? null : Minecraft.getInstance().player.blockPosition()));
		}
		if (end) {
			job = null;
			if (file != null) {
				saveJob();
			}
		}
		return json;
	}

	static JsonObject counts(List<Entry> list) {
		JsonObject json = new JsonObject();
		Map<Kind, Long> byKind = list.stream().collect(Collectors.groupingBy(Entry::kind, Collectors.counting()));
		byKind.forEach((kind, count) -> json.addProperty(kind.name().toLowerCase(java.util.Locale.ROOT), count));
		return json;
	}

	/** Changes grouped into places (spots within two blocks of each other): where, how big, what was dug and placed. */
	static JsonArray clusters(List<Entry> list) {
		Map<BlockPos, Entry> byPos = new HashMap<>();
		list.forEach(entry -> byPos.put(entry.pos, entry));
		Set<BlockPos> seen = new HashSet<>();
		List<JsonObject> out = new ArrayList<>();
		for (Entry start : list) {
			if (!seen.add(start.pos)) {
				continue;
			}
			List<Entry> group = new ArrayList<>();
			ArrayDeque<BlockPos> queue = new ArrayDeque<>();
			queue.add(start.pos);
			while (!queue.isEmpty()) {
				BlockPos at = queue.poll();
				group.add(byPos.get(at));
				for (BlockPos next : BlockPos.betweenClosed(at.offset(-2, -2, -2), at.offset(2, 2, 2))) {
					if (byPos.containsKey(next) && seen.add(next.immutable())) {
						queue.add(next.immutable());
					}
				}
			}
			out.add(cluster(group));
		}
		out.sort(Comparator.comparingInt((JsonObject json) -> -json.get("blocks").getAsInt()));
		JsonArray array = new JsonArray();
		out.stream().limit(20).forEach(array::add);
		return array;
	}

	private static JsonObject cluster(List<Entry> group) {
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		Map<String, Integer> dug = new LinkedHashMap<>();
		Map<String, Integer> placed = new LinkedHashMap<>();
		Set<String> causes = new java.util.TreeSet<>();
		for (Entry entry : group) {
			BlockPos p = entry.pos;
			minX = Math.min(minX, p.getX());
			minY = Math.min(minY, p.getY());
			minZ = Math.min(minZ, p.getZ());
			maxX = Math.max(maxX, p.getX());
			maxY = Math.max(maxY, p.getY());
			maxZ = Math.max(maxZ, p.getZ());
			if (entry.kind() != Kind.PLACED) {
				dug.merge(entry.originalBlock().replace("minecraft:", ""), 1, Integer::sum);
			}
			if (entry.kind() != Kind.DUG) {
				placed.merge(entry.current.replaceAll("\\[.*", "").replace("minecraft:", ""), 1, Integer::sum);
			}
			causes.add(entry.cause);
		}
		JsonObject json = new JsonObject();
		json.addProperty("blocks", group.size());
		json.add("from", Terrain.json(new BlockPos(minX, minY, minZ)));
		json.add("to", Terrain.json(new BlockPos(maxX, maxY, maxZ)));
		if (!dug.isEmpty()) {
			JsonObject d = new JsonObject();
			dug.forEach(d::addProperty);
			json.add("removed", d);
		}
		if (!placed.isEmpty()) {
			JsonObject p = new JsonObject();
			placed.forEach(p::addProperty);
			json.add("put", p);
		}
		JsonArray by = new JsonArray();
		causes.forEach(by::add);
		json.add("by", by);
		return json;
	}

	/** Logs still standing next to logs this job took, with nothing holding them up: half-felled trees. */
	private static JsonArray floatingLogs(ClientLevel level, List<Entry> mine) {
		JsonArray out = new JsonArray();
		Set<BlockPos> checked = new HashSet<>();
		for (Entry entry : mine) {
			if (!block(entry.original).defaultBlockState().is(BlockTags.LOGS)) {
				continue;
			}
			for (BlockPos near : BlockPos.betweenClosed(entry.pos.offset(-2, -2, -2), entry.pos.offset(2, 2, 2))) {
				if (checked.contains(near) || !level.getBlockState(near).is(BlockTags.LOGS)) {
					continue;
				}
				Set<BlockPos> tree = connectedLogs(level, near.immutable());
				checked.addAll(tree);
				boolean grounded = tree.stream().anyMatch(pos -> {
					BlockState below = level.getBlockState(pos.below());
					return !below.isAir() && !below.is(BlockTags.LOGS) && !below.is(BlockTags.LEAVES) && below.getFluidState().isEmpty();
				});
				if (!grounded && out.size() < 6) {
					AABB box = AABB.encapsulatingFullBlocks(tree.iterator().next(), tree.iterator().next());
					for (BlockPos pos : tree) {
						box = box.minmax(new AABB(pos));
					}
					JsonObject json = Terrain.boxJson(box);
					json.addProperty("logs", tree.size());
					out.add(json);
				}
			}
		}
		return out;
	}

	private static Set<BlockPos> connectedLogs(ClientLevel level, BlockPos start) {
		Set<BlockPos> seen = new HashSet<>();
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		queue.add(start);
		seen.add(start);
		while (!queue.isEmpty() && seen.size() < 200) {
			BlockPos at = queue.poll();
			for (BlockPos next : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
				if (!seen.contains(next) && level.getBlockState(next).is(BlockTags.LOGS)) {
					seen.add(next.immutable());
					queue.add(next.immutable());
				}
			}
		}
		return seen;
	}

	private static JsonObject itemsAround(ClientLevel level, List<Entry> mine, AABB area) {
		AABB box = area;
		for (Entry entry : mine) {
			box = box == null ? new AABB(entry.pos) : box.minmax(new AABB(entry.pos));
		}
		JsonObject json = new JsonObject();
		if (box == null) {
			return json;
		}
		Housekeeping housekeeping = PiAgentClient.housekeeping();
		Map<String, Integer> counts = new java.util.TreeMap<>();
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box.inflate(6), ItemEntity::isAlive)) {
			if (housekeeping != null && housekeeping.recentlyThrown(item)) {
				continue;
			}
			counts.merge(Inventories.id(item.getItem().getItem()).replace("minecraft:", ""), item.getItem().getCount(), Integer::sum);
		}
		counts.forEach(json::addProperty);
		return json;
	}

	/** {@code changes} for the status: how many spots here differ from before the bot (as last seen), and the current job. */
	static JsonObject status(ClientLevel level) {
		JsonObject json = new JsonObject();
		String place = place(level);
		List<Entry> list = entries.values().stream().filter(entry -> entry.place.equals(place) && entry.worldChanged()).toList();
		json.addProperty("spots", list.size());
		json.add("byKind", counts(list));
		Job current = job(level);
		if (current != null) {
			json.addProperty("job", current.name);
			if (current.plan != null) {
				json.add("progress", current.plan.brief(level, Minecraft.getInstance().player == null ? null : Minecraft.getInstance().player.blockPosition()));
			}
		}
		return json;
	}

	/** Boxes already include the whole last block. Inflating them admits neighbors on the low faces. */
	private static boolean in(AABB box, Entry entry) {
		return box.contains(net.minecraft.world.phys.Vec3.atCenterOf(entry.pos));
	}

	/** Spots changed within a box (all of them when null), optionally of one job. */
	static List<Entry> within(ClientLevel level, AABB box, String jobName) {
		return here(level, jobName).stream().filter(entry -> box == null || in(box, entry)).toList();
	}

}
