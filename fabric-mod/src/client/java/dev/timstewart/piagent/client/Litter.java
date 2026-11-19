package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.block.Block;

/**
 * The blocks the bot put down only for itself and left standing: an escape pillar it had to leave, a tree-felling
 * pillar it could not take down, leftover scaffolding. A player would not leave these in someone's world, so neither
 * does the bot: {@code clean_up} ({@link CleanUpTask}) takes them away, and a reflex does it once the
 * bot has been idle for a while with nothing hostile around and the blocks close by. Status reports what is left.
 * <p>
 * An entry is forgotten once its block is no longer there (someone else took it, or it was dug up). Entries are kept
 * per server and dimension, and saved ({@code config/pi-agent-litter.json}) so a restarted client still knows what it
 * owes the world. Client thread.
 */
final class Litter {
	/**
	 * {@code place}: the server (or "local") and the dimension, so leftovers on one server never match another's.
	 * {@code job}: the job open when it was put down (null for none, or for an entry saved before jobs were recorded);
	 * {@code at}: when (epoch ms; 0 when not known), so a job's review tells its own leftovers from older ones.
	 */
	record Entry(String place, BlockPos pos, Block block, String why, String job, long at) {
		JsonObject toJson(LocalPlayer player) {
			JsonObject json = new JsonObject();
			json.add("position", new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ()).toJson());
			json.addProperty("block", BuiltInRegistries.BLOCK.getKey(block).toString());
			json.addProperty("why", why);
			if (player != null) {
				json.addProperty("distance", Math.round(Math.sqrt(player.blockPosition().distSqr(pos)) * 10) / 10.0);
			}
			return json;
		}
	}

	/** Idle this long (ticks) before the reflex tidies up. */
	private static final int IDLE_TICKS = 200;
	/** The reflex only goes this far for leftovers; further ones wait for clean_up. */
	static final int REFLEX_RADIUS = 24;
	private static final int CHECK_TICKS = 20;
	/** After a clean-up that left something, the reflex waits this long before trying again. */
	private static final int RETRY_TICKS = 2_400;
	private static final double HOSTILE_RADIUS = 16;

	private final ActionRunner runner;
	private final java.nio.file.Path file;
	private final List<Entry> entries = new ArrayList<>();
	private int clock;
	private int idleTicks;
	private int retryAt;

	Litter(ActionRunner runner, java.nio.file.Path file) {
		this.runner = runner;
		this.file = file;
		load();
	}

	private static String place(ClientLevel level) {
		return Changes.place(level);
	}

	void add(ClientLevel level, BlockPos pos, Block block, String why) {
		String place = place(level);
		entries.removeIf(entry -> entry.pos.equals(pos) && entry.place.equals(place));
		Changes.Job job = Changes.job(level);
		entries.add(new Entry(place, pos.immutable(), block, why, job == null ? null : job.name(), System.currentTimeMillis()));
		save();
	}

	/** Entries here (this server and dimension) whose block is still there, nearest first (forgetting gone ones). */
	List<Entry> here(ClientLevel level, LocalPlayer player) {
		String place = place(level);
		if (entries.removeIf(entry -> entry.place.equals(place) && level.isLoaded(entry.pos) && !level.getBlockState(entry.pos).is(entry.block))) {
			save();
		}
		return entries.stream().filter(entry -> entry.place.equals(place))
			.sorted(Comparator.comparingDouble(entry -> entry.pos.distSqr(player.blockPosition()))).toList();
	}

	boolean isEntry(ClientLevel level, BlockPos pos) {
		String place = place(level);
		return entries.stream().anyMatch(entry -> entry.pos.equals(pos) && entry.place.equals(place));
	}

	void forget(BlockPos pos) {
		if (entries.removeIf(entry -> entry.pos.equals(pos))) {
			save();
		}
	}

	/** Forgets every leftover, in every world, and empties the saved list (the harness's {@code forget}). Returns how many. */
	int forgetAll() {
		int count = entries.size();
		entries.clear();
		idleTicks = 0;
		retryAt = 0;
		save();
		return count;
	}

	private void load() {
		if (file == null || !java.nio.file.Files.isRegularFile(file)) {
			return;
		}
		try {
			for (com.google.gson.JsonElement element : com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonArray()) {
				JsonObject json = element.getAsJsonObject();
				net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(json.get("block").getAsString());
				Block block = id == null ? null : BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
				if (block != null) {
					// a list saved before the job and time were recorded has neither: such an entry belongs to no job
					entries.add(new Entry(json.get("place").getAsString(), new BlockPos(json.get("x").getAsInt(), json.get("y").getAsInt(), json.get("z").getAsInt()),
						block, json.get("why").getAsString(), json.has("job") ? json.get("job").getAsString() : null, json.has("at") ? json.get("at").getAsLong() : 0));
				}
			}
		} catch (Exception e) {
			PiAgentClient.LOG.warn("pi-agent litter: could not read {}", file, e);
		}
	}

	private void save() {
		if (file == null) {
			return;
		}
		JsonArray array = new JsonArray();
		for (Entry entry : entries) {
			JsonObject json = new JsonObject();
			json.addProperty("place", entry.place);
			json.addProperty("x", entry.pos.getX());
			json.addProperty("y", entry.pos.getY());
			json.addProperty("z", entry.pos.getZ());
			json.addProperty("block", BuiltInRegistries.BLOCK.getKey(entry.block).toString());
			json.addProperty("why", entry.why);
			if (entry.job != null) {
				json.addProperty("job", entry.job);
			}
			json.addProperty("at", entry.at);
			array.add(json);
		}
		try {
			java.nio.file.Files.createDirectories(file.toAbsolutePath().getParent());
			java.nio.file.Files.writeString(file, array.toString());
		} catch (java.io.IOException e) {
			PiAgentClient.LOG.warn("pi-agent litter: could not save {}", file, e);
		}
	}

	/**
	 * Entries as the columns they stand in (a pillar is one, however tall), in the order the first of each comes: where each
	 * runs from and to, how high, of what and why, and {@code text} saying so.
	 */
	static JsonArray columns(List<Entry> entries) {
		java.util.Map<Long, List<Entry>> byColumn = new java.util.LinkedHashMap<>();
		for (Entry entry : entries) {
			byColumn.computeIfAbsent(BlockPos.asLong(entry.pos.getX(), 0, entry.pos.getZ()), key -> new ArrayList<>()).add(entry);
		}
		JsonArray columns = new JsonArray();
		for (List<Entry> column : byColumn.values()) {
			List<Entry> sorted = column.stream().sorted(Comparator.comparingInt(entry -> entry.pos.getY())).toList();
			int start = 0;
			for (int i = 1; i <= sorted.size(); i++) {
				if (i < sorted.size() && sorted.get(i).pos.getY() == sorted.get(i - 1).pos.getY() + 1) {
					continue;
				}
				Entry bottom = sorted.get(start);
				Entry top = sorted.get(i - 1);
				int height = i - start;
				JsonObject json = new JsonObject();
				json.add("from", new AgentAction.IntPos(bottom.pos.getX(), bottom.pos.getY(), bottom.pos.getZ()).toJson());
				json.add("to", new AgentAction.IntPos(top.pos.getX(), top.pos.getY(), top.pos.getZ()).toJson());
				json.addProperty("height", height);
				json.addProperty("block", BuiltInRegistries.BLOCK.getKey(top.block).getPath());
				json.addProperty("why", top.why);
				json.addProperty("text", (height == 1 ? "1 block at " + bottom.pos.toShortString()
					: "a column " + height + " high at " + bottom.pos.getX() + ", " + bottom.pos.getY() + ".." + top.pos.getY() + ", " + bottom.pos.getZ())
					+ " (" + BuiltInRegistries.BLOCK.getKey(top.block).getPath() + ", " + top.why + ")");
				columns.add(json);
				start = i;
			}
		}
		return columns;
	}

	/** {@code litter} for the status: how many are left, and the nearest few. */
	JsonObject status(ClientLevel level, LocalPlayer player) {
		List<Entry> left = here(level, player);
		JsonObject json = new JsonObject();
		json.addProperty("count", left.size());
		JsonArray nearest = new JsonArray();
		left.stream().limit(3).forEach(entry -> nearest.add(entry.toJson(player)));
		json.add("nearest", nearest);
		return json;
	}

	/** The reflex: idle, safe, leftovers close by: clean them up as the bot's own action. */
	void tick(Minecraft mc) {
		clock++;
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.gameMode == null || player.isDeadOrDying()) {
			idleTicks = 0;
			return;
		}
		boolean idle = runner.currentType() == null && runner.following() == null
			&& (PiAgentClient.guardian() == null || !PiAgentClient.guardian().active());
		idleTicks = idle ? idleTicks + 1 : 0;
		if (!Habits.cleanUpWhenIdle || idleTicks < IDLE_TICKS || clock % CHECK_TICKS != 0 || clock < retryAt || entries.isEmpty()) {
			return;
		}
		List<Entry> near = here(mc.level, player).stream().filter(entry -> entry.pos.distSqr(player.blockPosition()) <= REFLEX_RADIUS * REFLEX_RADIUS).toList();
		if (near.isEmpty() || hostileNear(mc.level, player)) {
			return;
		}
		PiAgentClient.LOG.info("pi-agent litter: tidying up {} block(s) left standing nearby", near.size());
		idleTicks = 0;
		retryAt = clock + RETRY_TICKS;
		runner.startReflex(new AgentAction.CleanUp(REFLEX_RADIUS, 60_000));
	}

	static boolean hostileNear(ClientLevel level, LocalPlayer player) {
		return !level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(HOSTILE_RADIUS), mob -> mob instanceof Enemy && mob.isAlive()).isEmpty();
	}
}
