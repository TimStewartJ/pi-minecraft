package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;

/**
 * Putting the world back: {@code undo} turns the change ledger into a build that takes away what the bot put down and
 * fills what it dug with what was there (or, when it does not carry that, the same kind of ground: dirt where grass
 * was, cobblestone where stone was); {@code fill_holes} turns the shape of the land into a build that fills holes and
 * craters up to the ground around them. Both run as a {@link BuildTask}, so they climb, order blocks for support and
 * report like a build.
 */
final class Restore {
	static final int MAX_BLOCKS = 512;
	private static final int DEFAULT_RADIUS = 16;

	/** A build to run, the spots it may break to put things back, and what to add to its report. */
	record Plan(List<AgentAction.BuildEntry> entries, Set<BlockPos> mayClear, JsonObject extra, String note) {
	}

	private Restore() {
	}

	/** The box an action names: from/to, or a radius around the player, or null for "anywhere" (with a job). */
	static AABB box(AgentAction.IntPos from, AgentAction.IntPos to, int radius, LocalPlayer player, boolean anywhereAllowed) {
		if (from != null && to != null) {
			return new AABB(Math.min(from.x(), to.x()), Math.min(from.y(), to.y()), Math.min(from.z(), to.z()),
				Math.max(from.x(), to.x()) + 1, Math.max(from.y(), to.y()) + 1, Math.max(from.z(), to.z()) + 1);
		}
		if (radius > 0 || !anywhereAllowed) {
			int r = radius > 0 ? radius : DEFAULT_RADIUS;
			return new AABB(player.blockPosition()).inflate(r);
		}
		return null;
	}

	// ---- undo -------------------------------------------------------------------------------------------------------

	static Object undo(ClientLevel level, LocalPlayer player, AgentAction.Undo undo) {
		boolean hasJob = undo.job() != null && !undo.job().isBlank();
		AABB box = box(undo.from(), undo.to(), undo.radius(), player, hasJob);
		List<Changes.Entry> list = Changes.within(level, box, undo.job());
		Map<Item, Integer> left = new HashMap<>();
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			var stack = player.getInventory().getItem(slot);
			if (!stack.isEmpty()) {
				left.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		List<AgentAction.BuildEntry> entries = new ArrayList<>();
		Set<BlockPos> mayClear = new HashSet<>();
		Map<String, Integer> lacking = new java.util.TreeMap<>();
		Map<String, Integer> substituted = new java.util.TreeMap<>();
		int trees = 0;
		int trampled = 0;
		int over = 0;
		for (Changes.Entry entry : list) {
			Changes.Kind kind = entry.kind();
			if ((undo.what().equals("dug") && kind == Changes.Kind.PLACED) || (undo.what().equals("placed") && kind != Changes.Kind.PLACED)) {
				continue;
			}
			if (entries.size() >= MAX_BLOCKS) {
				over++;
				continue;
			}
			AgentAction.IntPos at = new AgentAction.IntPos(entry.pos.getX(), entry.pos.getY(), entry.pos.getZ());
			if (kind == Changes.Kind.PLACED) {
				entries.add(new AgentAction.BuildEntry(at, "minecraft:air"));
				continue;
			}
			Block original = Changes.block(entry.original);
			if (entry.cause.equals("trampled")) {
				trampled++;
				continue;
			}
			if (original.defaultBlockState().is(BlockTags.LOGS) || original.defaultBlockState().is(BlockTags.LEAVES)) {
				trees++;
				continue;
			}
			String state = null;
			for (Item item : substitutes(original)) {
				if (left.getOrDefault(item, 0) > 0) {
					left.merge(item, -1, Integer::sum);
					boolean same = item == original.asItem();
					state = same ? entry.original : BuiltInRegistries.BLOCK.getKey(((BlockItem) item).getBlock()).toString();
					if (!same) {
						substituted.merge(entry.originalBlock().replace("minecraft:", "") + " -> " + Inventories.id(item).replace("minecraft:", ""), 1, Integer::sum);
					}
					break;
				}
			}
			if (state == null) {
				List<Item> options = substitutes(original);
				lacking.merge(options.isEmpty() ? entry.originalBlock().replace("minecraft:", "")
					: String.join(" or ", options.stream().limit(2).map(item -> Inventories.id(item).replace("minecraft:", "")).toList()), 1, Integer::sum);
				continue;
			}
			if (kind == Changes.Kind.REPLACED) {
				mayClear.add(entry.pos);
			}
			entries.add(new AgentAction.BuildEntry(at, state));
		}
		JsonObject extra = new JsonObject();
		extra.addProperty("changedSpots", list.size());
		if (!substituted.isEmpty()) {
			JsonObject json = new JsonObject();
			substituted.forEach(json::addProperty);
			extra.add("substituted", json);
		}
		List<String> notes = new ArrayList<>();
		if (!lacking.isEmpty()) {
			JsonObject json = new JsonObject();
			lacking.forEach(json::addProperty);
			extra.add("notCarried", json);
			notes.add(lacking.values().stream().mapToInt(Integer::intValue).sum() + " spots not put back for lack of " + String.join(", ", lacking.keySet()));
		}
		if (trees > 0) {
			extra.addProperty("treeSpots", trees);
			notes.add(trees + " spots were trees (left as they are: plant a sapling to grow one back)");
		}
		if (trampled > 0) {
			extra.addProperty("trampledFarmland", trampled);
			notes.add(trampled + " trampled farmland (till it with a hoe)");
		}
		if (over > 0) {
			extra.addProperty("more", over);
			notes.add(over + " more beyond " + MAX_BLOCKS + " (undo again after)");
		}
		if (entries.isEmpty()) {
			String why = list.isEmpty() ? "nothing the bot changed is left " + (box == null ? "in job " + undo.job() : "there")
				: "nothing to put back" + (notes.isEmpty() ? "" : ": " + String.join("; ", notes));
			return list.isEmpty() || undo.preview() ? ActionResult.ok(undo.type(), why, extra) : ActionResult.fail(undo.type(), why, extra);
		}
		return new Plan(entries, mayClear, extra, String.join("; ", notes));
	}

	/** What can go where {@code original} was, best first: itself, what it drops, the same kind of ground. */
	static List<Item> substitutes(Block original) {
		List<Item> items = new ArrayList<>();
		add(items, original.asItem());
		add(items, Drops.of(original));
		String path = BuiltInRegistries.BLOCK.getKey(original).getPath();
		for (Set<String> group : Changes.sameGroundGroups()) {
			if (group.contains(path)) {
				group.stream().sorted().forEach(name -> add(items, BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace(name))));
			}
		}
		if (path.endsWith("_ore")) {
			add(items, path.startsWith("deepslate_") ? Items.COBBLED_DEEPSLATE : path.startsWith("nether_") ? Items.NETHERRACK : Items.COBBLESTONE);
			add(items, Items.COBBLESTONE);
		}
		if (items.isEmpty() || path.equals("grass_block") || path.equals("farmland") || path.equals("dirt_path")) {
			add(items, Items.DIRT);
		}
		return items;
	}

	private static void add(List<Item> items, Item item) {
		if (item instanceof BlockItem && item != Items.AIR && !items.contains(item)) {
			items.add(item);
		}
	}

	// ---- fill holes -------------------------------------------------------------------------------------------------

	static Object fillHoles(ClientLevel level, LocalPlayer player, AgentAction.FillHoles fill) {
		AABB box = box(fill.from(), fill.to(), 0, player, false);
		int cx = (int) Math.floor((box.minX + box.maxX) / 2);
		int cz = (int) Math.floor((box.minZ + box.maxZ) / 2);
		int cy = (int) Math.floor(box.maxY);
		int radius = (int) Math.min(48, Math.ceil(Math.max(box.maxX - box.minX, box.maxZ - box.minZ) / 2) + 4);
		List<Terrain.Hole> all = Terrain.holes(level, cx, cy, cz, radius, 1);
		List<Terrain.Hole> holes = all.stream().filter(hole -> hole.volume() >= fill.minBlocks()).toList();
		List<Terrain.Hole> small = all.stream().filter(hole -> hole.volume() < fill.minBlocks() && hole.columns().stream()
			.anyMatch(column -> column[0] >= box.minX && column[0] < box.maxX && column[1] >= box.minZ && column[1] < box.maxZ)).toList();
		List<AgentAction.BuildEntry> entries = new ArrayList<>();
		Map<String, Integer> occupied = new LinkedHashMap<>();
		int over = 0;
		int filledHoles = 0;
		com.google.gson.JsonArray list = new com.google.gson.JsonArray();
		for (Terrain.Hole hole : holes) {
			boolean touched = false;
			for (int[] column : hole.columns()) {
				int x = column[0];
				int z = column[1];
				if (x < box.minX || x >= box.maxX || z < box.minZ || z >= box.maxZ) {
					continue;
				}
				for (int y = column[2] + 1; y <= column[3]; y++) {
					BlockPos pos = new BlockPos(x, y, z);
					if (!Terrain.empty(level.getBlockState(pos))) {
						continue;
					}
					if (entries.size() >= MAX_BLOCKS) {
						over++;
						continue;
					}
					touched = true;
					String block = fill.top() != null && y == column[3] ? fill.top() : fill.block();
					entries.add(new AgentAction.BuildEntry(new AgentAction.IntPos(x, y, z), block));
				}
			}
			if (touched) {
				filledHoles++;
				if (list.size() < 12) {
					list.add(hole.toJson());
				}
			}
		}
		JsonObject extra = new JsonObject();
		extra.addProperty("holes", filledHoles);
		extra.add("found", list);
		List<String> notes = new ArrayList<>();
		if (over > 0) {
			extra.addProperty("more", over);
			notes.add(over + " more blocks beyond " + MAX_BLOCKS + " (fill again after)");
		}
		if (!small.isEmpty()) {
			com.google.gson.JsonArray dips = new com.google.gson.JsonArray();
			small.stream().limit(8).forEach(hole -> dips.add(hole.toJson()));
			extra.add("smallerLeft", dips);
			notes.add(small.size() + " smaller dips left as they are (" + small.stream().mapToInt(Terrain.Hole::volume).sum()
				+ " blocks; under minBlocks " + fill.minBlocks() + ")");
		}
		String note = String.join("; ", notes);
		if (entries.isEmpty()) {
			return ActionResult.ok(fill.type(), "no holes " + (holes.isEmpty() ? "" : "with empty space ") + "in that area"
				+ (fill.minBlocks() > 1 ? " (holes of at least " + fill.minBlocks() + " blocks)" : "") + (note.isEmpty() ? "" : "; " + note), extra);
		}
		return new Plan(entries, Set.of(), extra, note);
	}

	/** Runs a plan's build under another action's name, adding the plan's report to the build's. */
	static final class Relabeled implements Task {
		private final String type;
		private final BuildTask build;
		private final Plan plan;

		Relabeled(String type, BuildTask build, Plan plan) {
			this.type = type;
			this.build = build;
			this.plan = plan;
		}

		@Override
		public ActionResult tick(Minecraft mc, LocalPlayer player) {
			ActionResult result = build.tick(mc, player);
			if (result == null) {
				return null;
			}
			JsonObject data = result.data() == null ? new JsonObject() : result.data();
			plan.extra().entrySet().forEach(entry -> data.add(entry.getKey(), entry.getValue()));
			String message = result.message() + (plan.note().isEmpty() ? "" : "; " + plan.note());
			return new ActionResult(result.ok(), type, message, data);
		}

		@Override
		public void stop(Minecraft mc) {
			build.stop(mc);
		}
	}

	static ActionResult start(ActionRunner runner, String type, Object planned, long timeoutMs, boolean onlyEmpty, boolean preview,
		java.util.function.Consumer<Task> run) {
		if (planned instanceof ActionResult result) {
			return result;
		}
		Plan plan = (Plan) planned;
		AgentAction.Build build = new AgentAction.Build(plan.entries(), timeoutMs, onlyEmpty, false, preview);
		run.accept(new Relabeled(type, new BuildTask(runner, build, plan.mayClear()), plan));
		return null;
	}

}
