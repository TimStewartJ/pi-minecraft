package dev.timstewart.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Where things were seen, as a player remembers them: for each kind (a block, a biome) a few spots with when it was seen
 * there (and the biome there), per place (server, dimension and world). Bounded: spots of a kind stay at least
 * {@code spacing} blocks apart (a sighting near a remembered spot replaces it), the least recently seen goes first
 * past {@code maxSpots}, and the least recently used place past {@code maxPlaces}. No game classes, so it is tested on
 * its own; the client feeds it as chunks load.
 */
public final class SeenLog {
	public record Spot(int x, int y, int z, long at, String biome) {
		public double distance(double fromX, double fromZ) {
			return Math.hypot(x - fromX, z - fromZ);
		}
	}

	/** A remembered spot and the kind seen there. */
	public record Found(String kind, Spot spot) {
	}

	private static final String[] COMPASS = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};

	private final int spacing;
	private final int maxSpots;
	private final int maxPlaces;
	/** Access order: the least recently used place is first. Each kind's spots are oldest first. */
	private final LinkedHashMap<String, Map<String, List<Spot>>> places = new LinkedHashMap<>(16, 0.75f, true);

	public SeenLog(int spacing, int maxSpots, int maxPlaces) {
		this.spacing = spacing;
		this.maxSpots = maxSpots;
		this.maxPlaces = maxPlaces;
	}

	/** Notes a kind seen at a spot. */
	public void see(String place, String kind, int x, int y, int z, long at, String biome) {
		List<Spot> spots = places.computeIfAbsent(place, key -> new LinkedHashMap<>()).computeIfAbsent(kind, key -> new ArrayList<>());
		spots.removeIf(spot -> spot.distance(x, z) < spacing);
		spots.add(new Spot(x, y, z, at, biome));
		while (spots.size() > maxSpots) {
			spots.remove(0);
		}
		while (places.size() > maxPlaces) {
			places.remove(places.keySet().iterator().next());
		}
	}

	/**
	 * A box (a chunk) was looked over and held only {@code present} of the kinds: remembered spots of other kinds inside
	 * it are gone. Returns whether any were.
	 */
	public boolean lookedOver(String place, int minX, int minZ, int maxX, int maxZ, Set<String> present) {
		Map<String, List<Spot>> kinds = places.get(place);
		if (kinds == null) {
			return false;
		}
		boolean changed = false;
		for (var entry : kinds.entrySet()) {
			if (!present.contains(entry.getKey())) {
				changed |= entry.getValue().removeIf(spot -> spot.x >= minX && spot.x <= maxX && spot.z >= minZ && spot.z <= maxZ);
			}
		}
		if (changed) {
			kinds.values().removeIf(List::isEmpty);
		}
		return changed;
	}

	/** Forgets one spot of a kind (it is no longer there). */
	public void forget(String place, String kind, Spot spot) {
		Map<String, List<Spot>> kinds = places.get(place);
		if (kinds != null && kinds.containsKey(kind)) {
			kinds.get(kind).remove(spot);
			kinds.values().removeIf(List::isEmpty);
		}
	}

	public List<Spot> spots(String place, String kind) {
		Map<String, List<Spot>> kinds = places.get(place);
		return kinds == null ? List.of() : List.copyOf(kinds.getOrDefault(kind, List.of()));
	}

	public Set<String> kinds(String place) {
		Map<String, List<Spot>> kinds = places.get(place);
		return kinds == null ? Set.of() : Set.copyOf(kinds.keySet());
	}

	/** The remembered spot of any of the kinds nearest to (x, z) across the land; null if none. */
	public Found nearest(String place, Collection<String> kinds, double x, double z) {
		return nearest(place, kinds, spot -> spot.distance(x, z), -1);
	}

	/** The remembered spot of any of the kinds nearest to (x, y, z) that lies further than {@code beyond}; null if none. */
	public Found nearest(String place, Collection<String> kinds, double x, double y, double z, double beyond) {
		return nearest(place, kinds, spot -> Math.sqrt(Math.pow(spot.x - x, 2) + Math.pow(spot.y - y, 2) + Math.pow(spot.z - z, 2)), beyond);
	}

	private Found nearest(String place, Collection<String> kinds, java.util.function.ToDoubleFunction<Spot> measure, double beyond) {
		Found best = null;
		double bestDistance = Double.MAX_VALUE;
		for (String kind : kinds) {
			for (Spot spot : spots(place, kind)) {
				double distance = measure.applyAsDouble(spot);
				if (distance > beyond && distance < bestDistance) {
					best = new Found(kind, spot);
					bestDistance = distance;
				}
			}
		}
		return best;
	}

	/** Forgets everything, in every place. Returns how many spots there were. */
	public int clear() {
		int count = size();
		places.clear();
		return count;
	}

	public int size() {
		return places.values().stream().mapToInt(kinds -> kinds.values().stream().mapToInt(List::size).sum()).sum();
	}

	/** {@code {place: {kind: [[x, y, z, at, biome?], ...]}}}, least recently used place first. */
	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		places.forEach((place, kinds) -> {
			JsonObject byKind = new JsonObject();
			kinds.forEach((kind, spots) -> {
				JsonArray array = new JsonArray();
				for (Spot spot : spots) {
					JsonArray item = new JsonArray();
					item.add(spot.x);
					item.add(spot.y);
					item.add(spot.z);
					item.add(spot.at);
					if (spot.biome != null) {
						item.add(spot.biome);
					}
					array.add(item);
				}
				byKind.add(kind, array);
			});
			json.add(place, byKind);
		});
		return json;
	}

	public void load(JsonObject json) {
		places.clear();
		for (var place : json.entrySet()) {
			for (var kind : place.getValue().getAsJsonObject().entrySet()) {
				for (JsonElement element : kind.getValue().getAsJsonArray()) {
					JsonArray item = element.getAsJsonArray();
					see(place.getKey(), kind.getKey(), item.get(0).getAsInt(), item.get(1).getAsInt(), item.get(2).getAsInt(), item.get(3).getAsLong(),
						item.size() > 4 ? item.get(4).getAsString() : null);
				}
			}
		}
	}

	// ---- how a player says it ----------------------------------------------------------------------------------------

	/** The compass direction of a step (dx east, dz south): north, north-east, ... */
	public static String compass(double dx, double dz) {
		double angle = Math.toDegrees(Math.atan2(dx, -dz));
		return COMPASS[(int) Math.floorMod(Math.round(angle / 45), 8)];
	}

	/** How long ago: "40 s ago", "12 min ago", "3 h ago", "2 days ago". */
	public static String ago(long millis) {
		long seconds = Math.max(0, millis / 1000);
		if (seconds < 60) {
			return seconds + " s ago";
		}
		if (seconds < 120 * 60) {
			return seconds / 60 + " min ago";
		}
		if (seconds < 48 * 3600) {
			return seconds / 3600 + " h ago";
		}
		return seconds / 86_400 + " days ago";
	}

	/** "{@code what} at x y z (N blocks west, 12 min ago, in biome)", seen from (fromX, fromZ) at {@code now}. */
	public static String describe(String what, Spot spot, double fromX, double fromZ, long now) {
		return String.format(Locale.ROOT, "%s at %d %d %d (%s, %s%s)", what, spot.x, spot.y, spot.z, away(spot, fromX, fromZ), ago(now - spot.at),
			spot.biome == null ? "" : ", in " + spot.biome);
	}

	/** "N blocks west" (horizontal), or "here". */
	public static String away(Spot spot, double fromX, double fromZ) {
		long distance = Math.round(spot.distance(fromX, fromZ));
		return distance < 1 ? "here" : distance + (distance == 1 ? " block " : " blocks ") + compass(spot.x - fromX, spot.z - fromZ);
	}
}
