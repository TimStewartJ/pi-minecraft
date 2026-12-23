package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;

/**
 * The areas the agent has decided about, from what it saw ({@code survey_area}) or what players told it: {@code protect}
 * (someone's build, farm or garden: leave it as it is) and {@code mine} (a place where digging is welcome). The body
 * applies the agent's decisions where the agent cannot watch every block: pathfinding, mining and tree felling never
 * break a block inside a protected area (a guard on the game's own block breaking, whoever drives it), and
 * {@code collect_block} picks its blocks outside them (and, when asked, only inside a mine area). A {@code place} is only
 * a name for a spot or an area (the potato farm, the dig site): the body does nothing differently there.
 * <p>
 * What the agent does on purpose is its own call: {@code dig_block}, {@code place_block}, {@code build},
 * {@code activate_block} and the like are not stopped, nor is the combat reflex, nor taking away the bot's own
 * leftovers. Working to a plan, only the plan's own spots are on purpose: what lies on the way keeps to the areas, and
 * the plan's kept spots are guarded too. Nothing here says what kind of block may be broken: that is the agent's discernment.
 */
final class Areas {
	enum Kind { PROTECT, MINE, PLACE }

	record Area(String name, Kind kind, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String note) {
		boolean contains(BlockPos pos) {
			return pos.getX() >= minX && pos.getX() <= maxX && pos.getY() >= minY && pos.getY() <= maxY && pos.getZ() >= minZ && pos.getZ() <= maxZ;
		}

		boolean intersects(AABB box) {
			return box.intersects(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
		}

		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("name", name);
			json.addProperty("kind", kind.name().toLowerCase(Locale.ROOT));
			JsonObject from = new JsonObject();
			from.addProperty("x", minX);
			from.addProperty("y", minY);
			from.addProperty("z", minZ);
			JsonObject to = new JsonObject();
			to.addProperty("x", maxX);
			to.addProperty("y", maxY);
			to.addProperty("z", maxZ);
			json.add("from", from);
			json.add("to", to);
			if (note != null && !note.isBlank()) {
				json.addProperty("note", note);
			}
			return json;
		}
	}

	/** Actions the agent takes on purpose: what they break or place is its choice, protected area or not. */
	private static final Set<String> DELIBERATE = Set.of("dig_block", "place_block", "build", "activate_block", "use_item", "smelt", "interact_entity",
		"trade", "clean_up", "undo");

	private static volatile List<Area> areas = List.of();
	private static volatile boolean onlyMineInMineAreas;
	/** The latest block the guard kept something from breaking, and how many times, for reports. */
	private static volatile BlockPos lastRefused;
	private static volatile String lastRefusedArea;
	private static int refusals;

	private Areas() {
	}

	static List<Area> all() {
		return areas;
	}

	static boolean onlyMineInMineAreas() {
		return onlyMineInMineAreas;
	}

	/** Replaces the areas (the agent's whole list) from {@code area_policy}; null when fine, else what is wrong. */
	static String apply(JsonArray list, Boolean onlyMine) {
		List<Area> parsed = new ArrayList<>();
		if (list != null) {
			for (JsonElement element : list) {
				if (!element.isJsonObject()) {
					return "each area must be an object {name, kind, from, to}";
				}
				JsonObject json = element.getAsJsonObject();
				String name = json.has("name") ? json.get("name").getAsString().strip() : "";
				if (name.isEmpty()) {
					return "an area needs a name";
				}
				Kind kind;
				try {
					kind = Kind.valueOf(json.has("kind") ? json.get("kind").getAsString().strip().toUpperCase(Locale.ROOT) : "");
				} catch (IllegalArgumentException e) {
					return "area " + name + ": kind must be protect, mine or place";
				}
				if (!json.has("from") || !json.has("to") || !json.get("from").isJsonObject() || !json.get("to").isJsonObject()) {
					return "area " + name + " needs from and to corners {x, y, z}";
				}
				JsonObject from = json.getAsJsonObject("from");
				JsonObject to = json.getAsJsonObject("to");
				int x1 = from.get("x").getAsInt(), y1 = from.get("y").getAsInt(), z1 = from.get("z").getAsInt();
				int x2 = to.get("x").getAsInt(), y2 = to.get("y").getAsInt(), z2 = to.get("z").getAsInt();
				parsed.add(new Area(name, kind, Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2), Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2),
					json.has("note") ? json.get("note").getAsString() : null));
			}
		}
		areas = List.copyOf(parsed);
		if (onlyMine != null) {
			onlyMineInMineAreas = onlyMine;
		}
		return null;
	}

	static Area protecting(BlockPos pos) {
		for (Area area : areas) {
			if (area.kind == Kind.PROTECT && area.contains(pos)) {
				return area;
			}
		}
		return null;
	}

	static Area mineArea(String name) {
		for (Area area : areas) {
			if (area.kind == Kind.MINE && area.name.equalsIgnoreCase(name.strip())) {
				return area;
			}
		}
		return null;
	}

	static List<Area> mineAreas() {
		return areas.stream().filter(area -> area.kind == Kind.MINE).toList();
	}

	static boolean anyProtectedNear(AABB box) {
		return areas.stream().anyMatch(area -> area.kind == Kind.PROTECT && area.intersects(box));
	}

	/** The protected areas overlapping the box, in the agent's order (the first holding a spot is the one that guards it). */
	static List<Area> protectedOverlapping(AABB box) {
		return areas.stream().filter(area -> area.kind == Kind.PROTECT && area.intersects(box)).toList();
	}

	/** The first of {@code guards} holding the spot, or null. */
	static Area first(List<Area> guards, BlockPos pos) {
		for (Area area : guards) {
			if (area.contains(pos)) {
				return area;
			}
		}
		return null;
	}

	/**
	 * Spots counted per protected area ({@link #insideJson}), for a report: "3 {@code what} inside your protected area
	 * NAME (x y z to x y z)", the next areas as ", 2 inside your protected area NAME (…)".
	 */
	static String describeInside(JsonArray inside, String what) {
		List<String> parts = new ArrayList<>();
		for (JsonElement element : inside) {
			JsonObject area = element.getAsJsonObject();
			JsonObject from = area.getAsJsonObject("from");
			JsonObject to = area.getAsJsonObject("to");
			parts.add(area.get("spots").getAsInt() + (parts.isEmpty() ? " " + what : "") + " inside your protected area " + area.get("name").getAsString() + " ("
				+ from.get("x").getAsInt() + " " + from.get("y").getAsInt() + " " + from.get("z").getAsInt() + " to "
				+ to.get("x").getAsInt() + " " + to.get("y").getAsInt() + " " + to.get("z").getAsInt() + ")");
		}
		return String.join(", ", parts);
	}

	/** Spots counted per protected area: [{name, from, to, spots}]. */
	static JsonArray insideJson(java.util.Map<Area, Integer> counts) {
		JsonArray array = new JsonArray();
		counts.forEach((area, count) -> {
			JsonObject json = area.toJson();
			json.remove("kind");
			json.remove("note");
			json.addProperty("spots", count);
			array.add(json);
		});
		return array;
	}

	/**
	 * The guard, asked before the game breaks a block: no when it lies in a protected area and nothing deliberate is
	 * going on (the agent's own dig, place or build, the combat reflex, or one of the bot's own leftovers).
	 */
	static boolean mayBreak(BlockPos pos) {
		Area area = protecting(pos);
		Predicate<BlockPos> keep = planKeep;
		boolean kept = keep != null && keep.test(pos);
		if (area == null && !kept) {
			return true;
		}
		Guardian guardian = PiAgentClient.guardian();
		if (guardian != null && guardian.active()) {
			return true;
		}
		String action = PiAgentClient.runner().currentType();
		// working to a plan, only the plan's own spots are deliberate: what lies on the way keeps the areas' rules
		if (keep == null && action != null && DELIBERATE.contains(action)) {
			return true;
		}
		Litter litter = PiAgentClient.litter();
		Minecraft mc = Minecraft.getInstance();
		if (litter != null && mc.level != null && litter.isEntry(mc.level, pos)) {
			return true;
		}
		WorldEdits.Batch edits = PiAgentClient.runner().edits();
		if (keep != null && edits != null && edits.placed(pos)) {
			// the scaffolding and footholds of this very action (older ones are on the litter list); not whatever it once
			// placed: that is also what it built and protects (live, Dobby 12-23: three blocks of its own castle)
			return true;
		}
		String where = area != null ? "the protected area " + area.name : "a part of the plan to keep";
		if (!pos.equals(lastRefused)) {
			PiAgentClient.LOG.info("pi-agent areas: kept {} from breaking {} ({})", action == null ? "pathfinding" : action, pos.toShortString(), where);
		}
		lastRefused = pos.immutable();
		lastRefusedArea = where;
		refusals++;
		return false;
	}

	/** While a plan is worked: the spots it keeps as they are; null when none is. */
	private static volatile Predicate<BlockPos> planKeep;

	/**
	 * A plan is being worked ({@code keep}: the spots it keeps), or no longer (null): meanwhile breaking on the way keeps
	 * to protected areas and the kept spots, though the work itself is deliberate.
	 */
	static void workingToPlan(Predicate<BlockPos> keep) {
		planKeep = keep;
	}

	/** How many breaks the guard has refused so far (tasks compare before and after). */
	static int refusals() {
		return refusals;
	}

	/** "a block at x y z in protected area NAME", for a task's report. */
	static String lastRefusal() {
		return lastRefused == null ? "" : "a block at " + lastRefused.toShortString() + " in " + lastRefusedArea;
	}

	/** Forgets the last break it refused (the harness's {@code forget}); the areas are the agent's settings and stay. */
	static void forget() {
		lastRefused = null;
		lastRefusedArea = null;
	}

	/** {@code areas} for the status: counts, the rule, and the area the bot stands in, if any. */
	static JsonObject status(BlockPos at) {
		JsonObject json = new JsonObject();
		json.addProperty("protect", areas.stream().filter(area -> area.kind == Kind.PROTECT).count());
		json.addProperty("mine", areas.stream().filter(area -> area.kind == Kind.MINE).count());
		json.addProperty("place", areas.stream().filter(area -> area.kind == Kind.PLACE).count());
		json.addProperty("onlyMineInMineAreas", onlyMineInMineAreas);
		if (at != null) {
			for (Area area : areas) {
				if (area.contains(at)) {
					json.addProperty("standingIn", area.name + " (" + area.kind.name().toLowerCase(Locale.ROOT) + ")");
					break;
				}
			}
		}
		return json;
	}

	static JsonArray toJson() {
		JsonArray array = new JsonArray();
		areas.forEach(area -> array.add(area.toJson()));
		return array;
	}
}
