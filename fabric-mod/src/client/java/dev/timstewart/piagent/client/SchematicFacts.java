package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a schematic file holds and takes to build, the way a player reads one in a schematic viewer: its size as set
 * down (turned, mirrored), the items its blocks are placed with against what is carried, what no item places, and
 * optionally a map of one layer.
 */
final class SchematicFacts {
	private static final int MAP_MAX = 64;
	private static final String MAP_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

	private SchematicFacts() {
	}

	static ActionResult info(LocalPlayer player, AgentAction.SchematicInfo info) {
		Schematic schematic;
		try {
			schematic = Plan.loadSchematic(info.schematic());
		} catch (IllegalArgumentException e) {
			return ActionResult.fail(info.type(), e.getMessage());
		}
		boolean clearAir = info.schematic().clearAir();
		Map<Item, Integer> needed = new LinkedHashMap<>();
		Map<String, Integer> leftOut = new TreeMap<>();
		int blocks = 0, air = 0, nothing = 0, several = 0;
		int[] perLayer = new int[schematic.sizeY];
		for (int y = 0; y < schematic.sizeY; y++) {
			for (int z = 0; z < schematic.sizeZ; z++) {
				for (int x = 0; x < schematic.sizeX; x++) {
					BlockState state = schematic.at(x, y, z);
					if (state == null) {
						nothing++;
						continue;
					}
					if (state.isAir()) {
						air++;
						continue;
					}
					if (Schematic.target(state) == null) {
						leftOut.merge(Schematic.name(state.getBlock()), 1, Integer::sum);
						continue;
					}
					blocks++;
					perLayer[y]++;
					Item item = Schematic.item(state);
					if (item != null) {
						needed.merge(item, 1, Integer::sum);
					}
					if (Schematic.several(state)) {
						several++;
					}
				}
			}
		}
		List<Map.Entry<Item, Integer>> sorted = new ArrayList<>(needed.entrySet());
		sorted.sort((a, b) -> b.getValue() - a.getValue());
		JsonObject need = new JsonObject();
		JsonObject carried = new JsonObject();
		JsonObject missing = new JsonObject();
		List<String> needText = new ArrayList<>();
		List<String> missingText = new ArrayList<>();
		for (Map.Entry<Item, Integer> entry : sorted) {
			String id = Inventories.id(entry.getKey()).replace("minecraft:", "");
			int have = Inventories.count(player, entry.getKey());
			need.addProperty(id, entry.getValue());
			needText.add(entry.getValue() + " " + id);
			if (have > 0) {
				carried.addProperty(id, have);
			}
			if (have < entry.getValue()) {
				missing.addProperty(id, entry.getValue() - have);
				missingText.add((entry.getValue() - have) + " " + id);
			}
		}

		JsonObject data = new JsonObject();
		data.addProperty("format", schematic.format);
		JsonObject size = new JsonObject();
		size.addProperty("x", schematic.sizeX);
		size.addProperty("y", schematic.sizeY);
		size.addProperty("z", schematic.sizeZ);
		data.add("size", size);
		data.addProperty("rotate", Math.floorMod(info.schematic().rotate(), 360));
		if (info.schematic().mirror() != null) {
			data.addProperty("mirror", info.schematic().mirror());
		}
		if (info.at() != null) {
			JsonObject footprint = new JsonObject();
			footprint.add("from", info.at().toJson());
			footprint.add("to", new AgentAction.IntPos(info.at().x() + schematic.sizeX - 1, info.at().y() + schematic.sizeY - 1, info.at().z() + schematic.sizeZ - 1).toJson());
			data.add("box", footprint);
		}
		data.addProperty("blocks", blocks);
		data.addProperty("airSpots", air);
		data.addProperty("emptySpots", nothing);
		data.add("needed", need);
		data.add("carried", carried);
		data.add("missing", missing);
		if (!leftOut.isEmpty()) {
			JsonObject json = new JsonObject();
			leftOut.forEach(json::addProperty);
			data.add("notPlaceable", json);
		}
		if (!schematic.unknown.isEmpty()) {
			JsonObject json = new JsonObject();
			new TreeMap<>(schematic.unknown).forEach(json::addProperty);
			data.add("unknownBlocks", json);
		}
		if (several > 0) {
			data.addProperty("severalPerSpot", several);
		}
		if (schematic.blockEntities > 0) {
			data.addProperty("blockEntities", schematic.blockEntities);
		}
		if (schematic.entities > 0) {
			data.addProperty("entities", schematic.entities);
		}
		JsonArray layers = new JsonArray();
		for (int y = 0; y < schematic.sizeY; y++) {
			JsonObject layer = new JsonObject();
			layer.addProperty("layer", y);
			if (info.at() != null) {
				layer.addProperty("y", info.at().y() + y);
			}
			layer.addProperty("blocks", perLayer[y]);
			layers.add(layer);
		}
		data.add("layers", layers);
		if (info.layer() != null) {
			if (info.layer() >= schematic.sizeY) {
				return ActionResult.fail(info.type(), "layer " + info.layer() + " is above the top layer (" + (schematic.sizeY - 1) + ")");
			}
			data.add("map", layerMap(schematic, info.layer()));
		}

		StringBuilder message = new StringBuilder();
		message.append(schematic.format).append(", ").append(schematic.sizeX).append(" x ").append(schematic.sizeY).append(" x ").append(schematic.sizeZ)
			.append(" (x east, y up, z south)");
		if (info.at() != null) {
			message.append(" from ").append(info.at().x()).append(' ').append(info.at().y()).append(' ').append(info.at().z()).append(" to ")
				.append(info.at().x() + schematic.sizeX - 1).append(' ').append(info.at().y() + schematic.sizeY - 1).append(' ').append(info.at().z() + schematic.sizeZ - 1);
		}
		message.append(": ").append(blocks).append(" blocks to place");
		if (air > 0) {
			message.append(", ").append(air).append(" air spots ").append(clearAir ? "cleared" : "left as they are");
		}
		message.append("; needs ").append(needText.isEmpty() ? "nothing" : String.join(", ", needText));
		message.append(missingText.isEmpty() ? "; all carried" : "; missing " + String.join(", ", missingText));
		if (!leftOut.isEmpty()) {
			message.append("; not placed (no item places them): ")
				.append(String.join(", ", leftOut.entrySet().stream().map(entry -> entry.getValue() + " " + entry.getKey()).toList()));
		}
		if (!schematic.unknown.isEmpty()) {
			message.append("; unknown to this game, left out: ")
				.append(String.join(", ", schematic.unknown.entrySet().stream().map(entry -> entry.getValue() + " " + entry.getKey()).toList()));
		}
		if (several > 0) {
			message.append("; ").append(several).append(" spots hold more than one of their item (double slabs, candles) and are built with one");
		}
		if (schematic.blockEntities > 0 || schematic.entities > 0) {
			message.append("; not built: what ").append(schematic.blockEntities).append(" blocks hold (chest contents, sign text) and ")
				.append(schematic.entities).append(" entities");
		}
		int planSpots = blocks + (clearAir ? air : 0);
		data.addProperty("planSpots", planSpots);
		if (info.at() != null) {
			// where it would stand: its planned spots in the agent's protected areas that hold a block a build would have to
			// break, which it leaves as they are (an empty spot breaks nothing: it builds those, as place_block does)
			int ax = info.at().x(), ay = info.at().y(), az = info.at().z();
			net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
			List<Areas.Area> guards = Areas.protectedOverlapping(new net.minecraft.world.phys.AABB(ax, ay, az, ax + schematic.sizeX, ay + schematic.sizeY, az + schematic.sizeZ));
			Map<Areas.Area, Integer> guarded = new LinkedHashMap<>();
			if (!guards.isEmpty() && level != null) {
				for (int y = 0; y < schematic.sizeY; y++) {
					for (int z = 0; z < schematic.sizeZ; z++) {
						for (int x = 0; x < schematic.sizeX; x++) {
							BlockState state = schematic.at(x, y, z);
							boolean planned = state != null && (state.isAir() ? clearAir : Schematic.target(state) != null);
							net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(ax + x, ay + y, az + z);
							BlockState there = planned ? level.getBlockState(pos) : null;
							Areas.Area guard = there != null && !there.canBeReplaced() && !there.is(state.getBlock()) ? Areas.first(guards, pos) : null;
							if (guard != null) {
								guarded.merge(guard, 1, Integer::sum);
							}
						}
					}
				}
			}
			if (!guarded.isEmpty()) {
				JsonArray inside = Areas.insideJson(guarded);
				data.add("inProtectedAreas", inside);
				message.append("; ").append(Areas.describeInside(inside, "of its planned spots are"))
					.append(", holding a block a build would have to break there, which it leaves as they are");
			}
		}
		if (planSpots > Plan.MAX_SPOTS) {
			message.append("; as a plan it is ").append(planSpots).append(" spots, over the ").append(Plan.MAX_SPOTS).append(" one plan takes")
				.append(clearAir && blocks <= Plan.MAX_SPOTS ? " (air: leave plans only its blocks)" : "");
		}
		return ActionResult.ok(info.type(), message.toString(), data);
	}

	/**
	 * One layer seen from above: a row per z (north at the top), a character per x (west at the left); {@code .} air,
	 * space nothing, a letter per kind of block (the legend).
	 */
	private static JsonObject layerMap(Schematic schematic, int y) {
		Map<String, Character> legend = new LinkedHashMap<>();
		JsonArray rows = new JsonArray();
		int width = Math.min(schematic.sizeX, MAP_MAX);
		int depth = Math.min(schematic.sizeZ, MAP_MAX);
		for (int z = 0; z < depth; z++) {
			StringBuilder row = new StringBuilder();
			for (int x = 0; x < width; x++) {
				BlockState state = schematic.at(x, y, z);
				if (state == null) {
					row.append(' ');
				} else if (state.isAir()) {
					row.append('.');
				} else {
					String spec = Schematic.target(state);
					String key = spec == null ? BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath() : spec.replace("minecraft:", "");
					Character c = legend.get(key);
					if (c == null) {
						c = legend.size() < MAP_CHARS.length() ? MAP_CHARS.charAt(legend.size()) : '?';
						if (c != '?') {
							legend.put(key, c);
						}
					}
					row.append(c);
				}
			}
			rows.add(row.toString());
		}
		JsonObject map = new JsonObject();
		map.addProperty("layer", y);
		map.add("rows", rows);
		JsonObject key = new JsonObject();
		legend.forEach((name, c) -> key.addProperty(String.valueOf(c), name));
		map.add("legend", key);
		if (schematic.sizeX > width || schematic.sizeZ > depth) {
			map.addProperty("cut", "only the first " + width + " x " + depth + " spots are shown");
		}
		return map;
	}
}
