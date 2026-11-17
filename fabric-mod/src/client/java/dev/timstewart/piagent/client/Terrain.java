package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * The shape of the land, read from the blocks the client has loaded: how high the ground is in each column, where it
 * dips (holes and craters: what water would pool in), and how exposed a block is (open to the sky, to a cave, or buried).
 * Facts for the agent and for actions that follow or fill the ground.
 */
final class Terrain {
	/** How far above and below a reference height the ground is looked for. */
	static final int SEARCH = 24;

	private Terrain() {
	}

	static JsonObject json(BlockPos pos) {
		JsonObject json = new JsonObject();
		json.addProperty("x", pos.getX());
		json.addProperty("y", pos.getY());
		json.addProperty("z", pos.getZ());
		return json;
	}

	static JsonObject boxJson(AABB box) {
		JsonObject json = new JsonObject();
		json.add("from", json(BlockPos.containing(box.minX, box.minY, box.minZ)));
		json.add("to", json(BlockPos.containing(box.maxX - 0.5, box.maxY - 0.5, box.maxZ - 0.5)));
		return json;
	}

	/** Ground a fence or wall stands on: the first block from above that stops movement, ignoring leaves and fences. */
	static boolean standsOn(BlockState state) {
		if (!state.getFluidState().isEmpty()) {
			// water and lava are level ground for this: a pond is not a hole
			return true;
		}
		if (state.isAir() || state.canBeReplaced() || state.is(BlockTags.LEAVES)) {
			return false;
		}
		if (state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS) || state.is(BlockTags.FENCE_GATES)) {
			return false;
		}
		return state.isSolid();
	}

	/** The natural ground: like {@link #standsOn}, but trees and anything people built do not count (a house is not a hill). */
	static boolean natural(ClientLevel level, BlockPos pos, BlockState state) {
		if (!standsOn(state) || state.is(BlockTags.LOGS)) {
			return false;
		}
		return !Survey.isMade(state);
	}

	/** Height of the ground (the top ground block's y) in a column, looked for from {@code fromY} down; MIN_VALUE if none. */
	static int groundY(ClientLevel level, int x, int z, int fromY, boolean naturalOnly) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int bottom = Math.max(level.getMinY(), fromY - 2 * SEARCH);
		for (int y = Math.min(level.getMaxY(), fromY); y >= bottom; y--) {
			pos.set(x, y, z);
			BlockState state = level.getBlockState(pos);
			if (naturalOnly ? natural(level, pos, state) : standsOn(state)) {
				return y;
			}
		}
		return Integer.MIN_VALUE;
	}

	/**
	 * 2 open to the sky (a side touches sky-lit air), 1 open to a cave (dark air), 0 buried. A side in a chunk the client
	 * does not hold (void air) is not known to be open.
	 */
	static int exposure(ClientLevel level, BlockPos pos) {
		int best = 0;
		for (Direction direction : Direction.values()) {
			BlockPos next = pos.relative(direction);
			BlockState state = level.getBlockState(next);
			if (Loaded.unread(level, next, state)) {
				continue;
			}
			if (state.isAir() || (state.canBeReplaced() && state.getFluidState().isEmpty())) {
				if (level.getBrightness(LightLayer.SKY, next) > 0) {
					return 2;
				}
				best = 1;
			}
		}
		return best;
	}

	/**
	 * A basin: columns where the ground lies below the level water would pool to (a crater, a pit, a natural hollow or a
	 * valley; which it is, is for whoever looks). {@code spill} is where the water would run out, and {@code spillAtEdge}
	 * says that spot is at the edge of the area looked at, so the ground may well drain further out (a valley, not a pit).
	 */
	record Hole(List<int[]> columns, int minX, int minZ, int maxX, int maxZ, int bottom, int rim, int volume, int deepest, int spillX, int spillZ,
		int spillY, boolean spillAtEdge) {
		/** Each column: x, z, ground y, level to fill to. */
		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.add("from", json(new BlockPos(minX, bottom + 1, minZ)));
			json.add("to", json(new BlockPos(maxX, rim, maxZ)));
			json.addProperty("columns", columns.size());
			json.addProperty("deepest", deepest);
			json.addProperty("blocksBelowWaterLevel", volume);
			json.addProperty("waterLevelY", rim);
			json.add("spillsAt", json(new BlockPos(spillX, spillY, spillZ)));
			if (spillAtEdge) {
				json.addProperty("spillsAtEdgeOfView", true);
			}
			return json;
		}
	}

	/**
	 * Holes and craters within a square around {@code centerX, centerZ} (radius up to 48): the natural ground height of
	 * every column, filled the way water would fill it (priority flood from the edge), and the dips grouped. Builds and
	 * trees are ignored; water counts as ground (a pond is not a hole). Holes with fewer than {@code minBlocks} missing
	 * blocks are left out (natural ground is never quite even).
	 */
	static List<Hole> holes(ClientLevel level, int centerX, int centerY, int centerZ, int radius, int minBlocks) {
		int size = radius * 2 + 1;
		int[] height = new int[size * size];
		boolean[] known = new boolean[size * size];
		for (int dx = 0; dx < size; dx++) {
			for (int dz = 0; dz < size; dz++) {
				int x = centerX - radius + dx;
				int z = centerZ - radius + dz;
				int i = dx * size + dz;
				if (!Loaded.column(level, x, z)) {
					continue;
				}
				int y = groundY(level, x, z, centerY + SEARCH, true);
				if (y != Integer.MIN_VALUE) {
					height[i] = y;
					known[i] = true;
				}
			}
		}
		int[] filled = new int[size * size];
		boolean[] done = new boolean[size * size];
		PriorityQueue<int[]> queue = new PriorityQueue<>((a, b) -> Integer.compare(a[1], b[1]));
		for (int dx = 0; dx < size; dx++) {
			for (int dz = 0; dz < size; dz++) {
				int i = dx * size + dz;
				boolean edge = dx == 0 || dz == 0 || dx == size - 1 || dz == size - 1;
				if (known[i] && (edge || hasUnknownNeighbour(known, dx, dz, size))) {
					filled[i] = height[i];
					done[i] = true;
					queue.add(new int[] {i, filled[i]});
				}
			}
		}
		while (!queue.isEmpty()) {
			int[] cell = queue.poll();
			int dx = cell[0] / size;
			int dz = cell[0] % size;
			for (int[] step : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
				int nx = dx + step[0];
				int nz = dz + step[1];
				if (nx < 0 || nz < 0 || nx >= size || nz >= size) {
					continue;
				}
				int n = nx * size + nz;
				if (done[n] || !known[n]) {
					continue;
				}
				done[n] = true;
				filled[n] = Math.max(height[n], cell[1]);
				queue.add(new int[] {n, filled[n]});
			}
		}
		List<Hole> holes = new ArrayList<>();
		boolean[] seen = new boolean[size * size];
		for (int start = 0; start < size * size; start++) {
			if (seen[start] || !known[start] || filled[start] <= height[start]) {
				continue;
			}
			List<int[]> columns = new ArrayList<>();
			java.util.ArrayDeque<Integer> stack = new java.util.ArrayDeque<>();
			stack.add(start);
			seen[start] = true;
			int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
			int bottom = Integer.MAX_VALUE, rim = Integer.MIN_VALUE, volume = 0, deepest = 0;
			int spill = -1;
			while (!stack.isEmpty()) {
				int i = stack.poll();
				int dx = i / size;
				int dz = i % size;
				int x = centerX - radius + dx;
				int z = centerZ - radius + dz;
				columns.add(new int[] {x, z, height[i], filled[i]});
				minX = Math.min(minX, x);
				maxX = Math.max(maxX, x);
				minZ = Math.min(minZ, z);
				maxZ = Math.max(maxZ, z);
				bottom = Math.min(bottom, height[i]);
				rim = Math.max(rim, filled[i]);
				volume += filled[i] - height[i];
				deepest = Math.max(deepest, filled[i] - height[i]);
				for (int[] step : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
					int nx = dx + step[0];
					int nz = dz + step[1];
					if (nx < 0 || nz < 0 || nx >= size || nz >= size) {
						continue;
					}
					int n = nx * size + nz;
					if (!known[n]) {
						continue;
					}
					if (filled[n] > height[n]) {
						if (!seen[n]) {
							seen[n] = true;
							stack.add(n);
						}
					} else if (spill < 0 || height[n] < height[spill]) {
						// the lowest ground around the basin: where it would overflow
						spill = n;
					}
				}
			}
			if (volume >= minBlocks) {
				int sx = spill < 0 ? minX : centerX - radius + spill / size;
				int sz = spill < 0 ? minZ : centerZ - radius + spill % size;
				int sy = spill < 0 ? rim : height[spill];
				boolean edge = spill < 0 || spill / size <= 1 || spill % size <= 1 || spill / size >= size - 2 || spill % size >= size - 2
					|| hasUnknownNeighbour(known, spill / size, spill % size, size);
				holes.add(new Hole(columns, minX, minZ, maxX, maxZ, bottom, rim, volume, deepest, sx, sz, sy, edge));
			}
		}
		holes.sort((a, b) -> Integer.compare(b.volume(), a.volume()));
		return holes;
	}

	private static boolean hasUnknownNeighbour(boolean[] known, int dx, int dz, int size) {
		for (int[] step : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
			int nx = dx + step[0];
			int nz = dz + step[1];
			if (nx >= 0 && nz >= 0 && nx < size && nz < size && !known[nx * size + nz]) {
				return true;
			}
		}
		return false;
	}

	/** Whether a spot can take a block without anything being broken: air, a fluid, or a plant that gets replaced. */
	static boolean empty(BlockState state) {
		return state.isAir() || state.canBeReplaced();
	}
}
