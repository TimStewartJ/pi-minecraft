package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Base64;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/**
 * {@code map}: a top-down picture of the surroundings, the way a map item draws them (each column's top block in its
 * map colour, shaded darker where the land falls away to the north and lighter where it rises), north up, with a
 * coordinate grid and the agent's own marks: protected and mine areas, named places, spots the bot changed, basins, its leftovers,
 * players and itself. Mode {@code height} colours the land by height instead. Exact facts come with it as text: the
 * picture is for the shape of things, the numbers for coordinates.
 */
final class MapImage {
	private static final int MARGIN_LEFT = 26;
	private static final int MARGIN_TOP = 9;
	private static final int ABOVE = 24;
	private static final int BELOW = 40;

	private static final int GRID = 0x30000000;
	private static final int LABEL = 0xFFE8E8E8;
	private static final int BACKGROUND = 0xFF202020;
	private static final int UNKNOWN = 0xFF101010;
	private static final int NOTHING = 0xFF2A3A4A;
	private static final int PROTECT = 0xFF3080FF;
	private static final int MINE = 0xFFFFD020;
	private static final int PLACE = 0xFF40E060;
	private static final int DUG = 0xFFFF8020;
	private static final int PLACED = 0xFF20E0E0;
	private static final int HOLE = 0xFFE020E0;
	private static final int LITTER = 0xFFFF2020;
	private static final int PLAYER = 0xFFFFFFFF;
	private static final int SELF = 0xFFFF2020;

	private final Canvas canvas;
	private final int width;
	private final int height;
	private final int scale;
	private final int minX;
	private final int minZ;
	private final int size;

	private MapImage(int minX, int minZ, int size, int scale) {
		this.minX = minX;
		this.minZ = minZ;
		this.size = size;
		this.scale = scale;
		this.width = MARGIN_LEFT + size * scale;
		this.height = MARGIN_TOP + size * scale;
		this.canvas = new Canvas(width, height, BACKGROUND);
	}

	static ActionResult render(ClientLevel level, LocalPlayer player, AgentAction.MapImage action) {
		long started = System.nanoTime();
		int radius = action.radius();
		int size = radius * 2 + 1;
		int scale = radius <= 24 ? 8 : radius <= 40 ? 6 : 4;
		BlockPos center = player.blockPosition();
		MapImage map = new MapImage(center.getX() - radius, center.getZ() - radius, size, scale);
		int[] top = new int[size * size];
		BlockState[] states = new BlockState[size * size];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		// ground: what lies under trees, plants and snow layers
		boolean ground = action.mode().equals("ground");
		int lowest = Integer.MAX_VALUE;
		int highest = Integer.MIN_VALUE;
		// columns the client does not hold stay unknown; held ones with no block in the range are open air
		boolean[] held = new boolean[size * size];
		for (int dx = 0; dx < size; dx++) {
			for (int dz = 0; dz < size; dz++) {
				int x = map.minX + dx;
				int z = map.minZ + dz;
				int i = dx * size + dz;
				top[i] = Integer.MIN_VALUE;
				if (!Loaded.column(level, x, z)) {
					continue;
				}
				held[i] = true;
				for (int y = center.getY() + ABOVE; y >= center.getY() - BELOW; y--) {
					pos.set(x, y, z);
					BlockState state = level.getBlockState(pos);
					if (!state.isAir() && state.getMapColor(level, pos) != MapColor.NONE && (!ground || (Terrain.standsOn(state) && !state.is(net.minecraft.tags.BlockTags.LOGS)))) {
						top[i] = y;
						states[i] = state;
						lowest = Math.min(lowest, y);
						highest = Math.max(highest, y);
						break;
					}
				}
			}
		}
		boolean heightMode = action.mode().equals("height");
		for (int dx = 0; dx < size; dx++) {
			for (int dz = 0; dz < size; dz++) {
				int i = dx * size + dz;
				int color;
				if (top[i] == Integer.MIN_VALUE) {
					color = held[i] ? NOTHING : UNKNOWN;
				} else if (heightMode) {
					color = heightColor(top[i], lowest, highest);
				} else {
					pos.set(map.minX + dx, top[i], map.minZ + dz);
					int north = dz > 0 ? top[i - 1] : top[i];
					MapColor.Brightness brightness = north == Integer.MIN_VALUE || north == top[i] ? MapColor.Brightness.NORMAL
						: top[i] > north ? MapColor.Brightness.HIGH : MapColor.Brightness.LOW;
					if (!states[i].getFluidState().isEmpty()) {
						brightness = MapColor.Brightness.NORMAL;
					}
					color = 0xFF000000 | states[i].getMapColor(level, pos).calculateARGBColor(brightness);
				}
				map.fillBlock(dx, dz, color);
			}
		}
		map.grid();
		JsonObject data = new JsonObject();
		JsonArray marks = new JsonArray();
		for (Areas.Area area : Areas.all()) {
			int color = switch (area.kind()) {
				case PROTECT -> PROTECT;
				case MINE -> MINE;
				case PLACE -> PLACE;
			};
			map.outline(area.minX(), area.minZ(), area.maxX(), area.maxZ(), color);
		}
		List<Changes.Entry> changes = Changes.here(level);
		int changedHere = 0;
		for (Changes.Entry entry : changes) {
			if (map.inside(entry.pos.getX(), entry.pos.getZ())) {
				changedHere++;
				map.dot(entry.pos.getX(), entry.pos.getZ(), entry.kind() == Changes.Kind.PLACED ? PLACED : DUG);
			}
		}
		List<Terrain.Hole> holes = Terrain.holes(level, center.getX(), center.getY(), center.getZ(), Math.min(radius, 48), 4);
		JsonArray holeList = new JsonArray();
		for (Terrain.Hole hole : holes) {
			for (int[] column : hole.columns()) {
				// faint where the basin may drain beyond the view (a valley rather than a pit)
				map.tint(column[0], column[1], hole.spillAtEdge() ? (HOLE & 0xFFFFFF) | 0x40000000 : HOLE);
			}
			if (holeList.size() < 10) {
				holeList.add(hole.toJson());
			}
		}
		Litter litter = PiAgentClient.litter();
		if (litter != null) {
			for (Litter.Entry entry : litter.here(level, player)) {
				if (map.inside(entry.pos().getX(), entry.pos().getZ())) {
					map.cross(entry.pos().getX(), entry.pos().getZ(), LITTER);
				}
			}
		}
		JsonArray players = new JsonArray();
		for (AbstractClientPlayer other : level.players()) {
			if (other == player || !map.inside(other.getBlockX(), other.getBlockZ())) {
				continue;
			}
			map.marker(other.getBlockX(), other.getBlockZ(), PLAYER);
			JsonObject json = new JsonObject();
			json.addProperty("name", other.getGameProfile().name());
			json.add("position", Terrain.json(other.blockPosition()));
			players.add(json);
		}
		map.marker(center.getX(), center.getZ(), SELF);
		JsonObject bounds = new JsonObject();
		bounds.add("northWest", xz(map.minX, map.minZ));
		bounds.add("southEast", xz(map.minX + size - 1, map.minZ + size - 1));
		data.add("bounds", bounds);
		data.addProperty("pixelsPerBlock", scale);
		data.addProperty("north", "up (towards -z); east is right (+x)");
		data.addProperty("grid", "lines every 8 blocks, labelled every 16 (x along the top, z down the left)");
		JsonObject legend = new JsonObject();
		legend.addProperty("red square", "you");
		legend.addProperty("white squares", "players");
		legend.addProperty("blue outline", "protected areas");
		legend.addProperty("yellow outline", "mine areas");
		legend.addProperty("orange dots", "spots you dug or replaced that are still different");
		legend.addProperty("cyan dots", "blocks you placed that are still there");
		legend.addProperty("magenta tint", "basins: low ground water would pool in (a crater, pit, hollow; faint where it may drain beyond the view)");
		legend.addProperty("red crosses", "blocks you put down for yourself and left");
		legend.addProperty("black", "not loaded: the client holds nothing there, not seen from here (not empty ground)");
		legend.addProperty("slate blue", "no block from " + ABOVE + " above you to " + BELOW + " below (open air or a deep drop)");
		if (ground) {
			legend.addProperty("ground mode", "trees, plants and snow layers left out: the ground under them");
		}
		data.add("legend", legend);
		data.addProperty("mode", action.mode());
		if (lowest != Integer.MAX_VALUE) {
			JsonObject heights = new JsonObject();
			heights.addProperty("lowest", lowest);
			heights.addProperty("highest", highest);
			heights.addProperty("you", center.getY());
			data.add("heights", heights);
		}
		Loaded.Coverage coverage = Loaded.Coverage.square(level, center, radius);
		if (!coverage.complete()) {
			data.add("notLoaded", coverage.toJson());
		}
		data.add("basins", holeList);
		data.addProperty("changedSpots", changedHere);
		data.add("players", players);
		data.add("marks", marks);
		data.addProperty("mimeType", "image/png");
		data.addProperty("image", Base64.getEncoder().encodeToString(map.png()));
		data.addProperty("renderMs", Math.round((System.nanoTime() - started) / 100_000.0) / 10.0);
		return ActionResult.ok(action.type(), "map of " + size + "x" + size + " blocks around " + center.toShortString() + " (" + action.mode() + ", north up, "
			+ scale + " px per block): " + holes.size() + " basins, " + changedHere + " changed spots, " + players.size() + " players"
			+ (coverage.complete() ? "" : "; black: " + coverage.note("in the map")), data);
	}

	private static JsonObject xz(int x, int z) {
		JsonObject json = new JsonObject();
		json.addProperty("x", x);
		json.addProperty("z", z);
		return json;
	}

	private static int heightColor(int y, int lowest, int highest) {
		double t = highest == lowest ? 0.5 : (double) (y - lowest) / (highest - lowest);
		// blue (low) through green to red (high)
		int r = (int) (255 * Math.max(0, Math.min(1, 2 * t - 0.5)));
		int g = (int) (255 * Math.max(0, 1 - Math.abs(2 * t - 1)));
		int b = (int) (255 * Math.max(0, Math.min(1, 1.5 - 2 * t)));
		return 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	// ---- drawing ----------------------------------------------------------------------------------------------------

	private boolean inside(int x, int z) {
		return x >= minX && z >= minZ && x < minX + size && z < minZ + size;
	}

	private int px(int x) {
		return MARGIN_LEFT + (x - minX) * scale;
	}

	private int pz(int z) {
		return MARGIN_TOP + (z - minZ) * scale;
	}

	private void set(int x, int y, int color) {
		canvas.set(x, y, color);
	}

	private void fillBlock(int dx, int dz, int color) {
		int x0 = MARGIN_LEFT + dx * scale;
		int y0 = MARGIN_TOP + dz * scale;
		for (int x = 0; x < scale; x++) {
			for (int y = 0; y < scale; y++) {
				set(x0 + x, y0 + y, color);
			}
		}
	}

	private void grid() {
		for (int x = minX; x < minX + size; x++) {
			if (Math.floorMod(x, 8) == 0) {
				for (int y = MARGIN_TOP; y < height; y++) {
					set(px(x), y, Math.floorMod(x, 16) == 0 ? GRID * 2 : GRID);
				}
				if (Math.floorMod(x, 16) == 0) {
					text(Integer.toString(x), px(x) - 2, 1);
				}
			}
		}
		for (int z = minZ; z < minZ + size; z++) {
			if (Math.floorMod(z, 8) == 0) {
				for (int x = MARGIN_LEFT; x < width; x++) {
					set(x, pz(z), Math.floorMod(z, 16) == 0 ? GRID * 2 : GRID);
				}
				if (Math.floorMod(z, 16) == 0) {
					text(Integer.toString(z), 1, pz(z) - 2);
				}
			}
		}
	}

	private void outline(int x1, int z1, int x2, int z2, int color) {
		int left = px(Math.max(minX, x1));
		int right = px(Math.min(minX + size - 1, x2)) + scale - 1;
		int topEdge = pz(Math.max(minZ, z1));
		int bottom = pz(Math.min(minZ + size - 1, z2)) + scale - 1;
		if (left > right || topEdge > bottom) {
			return;
		}
		for (int t = 0; t < 2; t++) {
			for (int x = left; x <= right; x++) {
				if (z1 >= minZ) {
					set(x, topEdge + t, color);
				}
				if (z2 < minZ + size) {
					set(x, bottom - t, color);
				}
			}
			for (int y = topEdge; y <= bottom; y++) {
				if (x1 >= minX) {
					set(left + t, y, color);
				}
				if (x2 < minX + size) {
					set(right - t, y, color);
				}
			}
		}
	}

	private void dot(int x, int z, int color) {
		int inset = Math.max(1, scale / 4);
		for (int a = inset; a < scale - inset; a++) {
			for (int b = inset; b < scale - inset; b++) {
				set(px(x) + a, pz(z) + b, color);
			}
		}
	}

	private void tint(int x, int z, int color) {
		if (!inside(x, z)) {
			return;
		}
		for (int a = 0; a < scale; a++) {
			for (int b = 0; b < scale; b++) {
				set(px(x) + a, pz(z) + b, (color >>> 24) == 0xFF ? (color & 0xFFFFFF) | 0x70000000 : color);
			}
		}
	}

	private void cross(int x, int z, int color) {
		for (int a = 0; a < scale; a++) {
			set(px(x) + a, pz(z) + a, color);
			set(px(x) + scale - 1 - a, pz(z) + a, color);
		}
	}

	private void marker(int x, int z, int color) {
		int pad = Math.max(1, scale / 2);
		for (int a = -pad; a < scale + pad; a++) {
			for (int b = -pad; b < scale + pad; b++) {
				boolean border = a == -pad || b == -pad || a == scale + pad - 1 || b == scale + pad - 1;
				set(px(x) + a, pz(z) + b, border ? 0xFF000000 : color);
			}
		}
	}

	private void text(String text, int x, int y) {
		canvas.text(text, x, y, LABEL);
	}
	private byte[] png() {
		return canvas.png();
	}
}
