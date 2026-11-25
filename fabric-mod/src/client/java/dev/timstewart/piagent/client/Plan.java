package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * A plan made from parts ({@link AgentAction.PlanPart}): for every spot in its bounds, the block it should end as, or
 * nothing (not part of the plan, or kept as it is). Parts apply in order and a later one wins per spot; a part with
 * {@code only} applies only where the block there matched when the plan was made, so the plan is fixed then (a spot
 * left out stays out after it changes). Held compactly (one code per spot of the bounds) so a job can carry a plan of
 * many thousand spots, and measured against the world on demand: {@link #progress}. Client thread.
 */
final class Plan {
	/** Most spots the plan's bounds may hold, and most spots in the plan. */
	static final long MAX_VOLUME = 1L << 21;
	static final int MAX_SPOTS = 1 << 17;
	private static final short NONE = 0;
	private static final short KEEP = 1;
	private static final long METER_MS = 1_000;
	private static final int LAYERS_SHOWN = 12;

	final String place;
	final int minX;
	final int minY;
	final int minZ;
	final int sizeX;
	final int sizeY;
	final int sizeZ;
	/** Per spot: {@link #NONE}, {@link #KEEP}, or 2 + the index of its target. */
	private final short[] codes;
	private final List<String> targets;
	private final Block[] blocks;
	/** Per target: the second spot of a block placed once over two (a door's upper half, a bed's head), never placed itself. */
	private final boolean[] companions;
	final int total;
	final long frozenAt;
	final int doneAtFreeze;
	/** Spots of {@code only} parts that lay in unloaded chunks when the plan was made (left out). */
	final int leftOut;
	/** The worker's gave-up spots and why, kept with the plan. */
	final Map<BlockPos, String> stuck = new LinkedHashMap<>();
	private JsonObject meter;
	private long meterAt;

	private Plan(String place, int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, short[] codes, List<String> targets, long frozenAt,
		int doneAtFreeze, int leftOut, ClientLevel level) {
		this.place = place;
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		this.sizeX = sizeX;
		this.sizeY = sizeY;
		this.sizeZ = sizeZ;
		this.codes = codes;
		this.targets = List.copyOf(targets);
		this.blocks = new Block[targets.size()];
		this.companions = new boolean[targets.size()];
		for (int i = 0; i < blocks.length; i++) {
			blocks[i] = Changes.block(targets.get(i));
			companions[i] = companion(targets.get(i));
		}
		int count = 0;
		for (short code : codes) {
			if (code > KEEP) {
				count++;
			}
		}
		this.total = count;
		this.frozenAt = frozenAt;
		this.leftOut = leftOut;
		this.doneAtFreeze = doneAtFreeze >= 0 ? doneAtFreeze : level == null ? 0 : countDone(level);
	}

	/** The plan the parts make in the world as it is now; throws with what is wrong. */
	static Plan freeze(ClientLevel level, List<AgentAction.PlanPart> parts) {
		if (parts.isEmpty()) {
			throw new IllegalArgumentException("a plan needs at least one part");
		}
		Map<AgentAction.PlanPart, Schematic> schematics = new java.util.IdentityHashMap<>();
		List<AgentAction.PlanPart> resolved = new ArrayList<>();
		for (AgentAction.PlanPart part : parts) {
			if (part.schematic() == null) {
				resolved.add(part);
				continue;
			}
			Schematic schematic = loadSchematic(part.schematic());
			AgentAction.IntPos to = new AgentAction.IntPos(part.from().x() + schematic.sizeX - 1, part.from().y() + schematic.sizeY - 1,
				part.from().z() + schematic.sizeZ - 1);
			AgentAction.PlanPart sized = new AgentAction.PlanPart(part.from(), to, null, "solid", part.only(), false, part.schematic());
			schematics.put(sized, schematic);
			resolved.add(sized);
		}
		parts = resolved;
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (AgentAction.PlanPart part : parts) {
			minX = Math.min(minX, Math.min(part.from().x(), part.to().x()));
			minY = Math.min(minY, Math.min(part.from().y(), part.to().y()));
			minZ = Math.min(minZ, Math.min(part.from().z(), part.to().z()));
			maxX = Math.max(maxX, Math.max(part.from().x(), part.to().x()));
			maxY = Math.max(maxY, Math.max(part.from().y(), part.to().y()));
			maxZ = Math.max(maxZ, Math.max(part.from().z(), part.to().z()));
		}
		long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
		if (volume > MAX_VOLUME) {
			throw new IllegalArgumentException("the plan's parts span " + volume + " spots (" + (maxX - minX + 1) + " x " + (maxY - minY + 1) + " x "
				+ (maxZ - minZ + 1) + "); at most " + MAX_VOLUME + ": make it smaller or several jobs");
		}
		int sizeX = maxX - minX + 1, sizeY = maxY - minY + 1, sizeZ = maxZ - minZ + 1;
		short[] codes = new short[(int) volume];
		List<String> targets = new ArrayList<>();
		Map<String, Integer> index = new HashMap<>();
		int leftOut = 0;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (AgentAction.PlanPart part : parts) {
			Predicate<BlockState> only = part.only() == null ? null : matcher(part.only());
			Schematic schematic = schematics.get(part);
			if (schematic != null) {
				short[] byPalette = new short[schematic.palette.size()];
				for (int i = 0; i < byPalette.length; i++) {
					BlockState state = schematic.palette.get(i);
					String spec = Schematic.target(state);
					if (spec == null || (state.isAir() && !part.schematic().clearAir())) {
						byPalette[i] = NONE;
					} else {
						byPalette[i] = (short) (2 + index.computeIfAbsent(spec, key -> {
							targets.add(key);
							return targets.size() - 1;
						}));
					}
				}
				for (int y = 0; y < schematic.sizeY; y++) {
					for (int z = 0; z < schematic.sizeZ; z++) {
						for (int x = 0; x < schematic.sizeX; x++) {
							int cell = schematic.cells[schematic.index(x, y, z)];
							if (cell == Schematic.NOTHING || byPalette[cell] == NONE) {
								continue;
							}
							int wx = part.from().x() + x, wy = part.from().y() + y, wz = part.from().z() + z;
							if (only != null) {
								pos.set(wx, wy, wz);
								if (!level.isLoaded(pos)) {
									leftOut++;
									continue;
								}
								if (!only.test(level.getBlockState(pos))) {
									continue;
								}
							}
							codes[((wy - minY) * sizeZ + (wz - minZ)) * sizeX + (wx - minX)] = byPalette[cell];
						}
					}
				}
				continue;
			}
			short code = part.keep() ? KEEP : (short) (2 + index.computeIfAbsent(target(part.block()), key -> {
				targets.add(key);
				return targets.size() - 1;
			}));
			int x0 = Math.min(part.from().x(), part.to().x()), x1 = Math.max(part.from().x(), part.to().x());
			int y0 = Math.min(part.from().y(), part.to().y()), y1 = Math.max(part.from().y(), part.to().y());
			int z0 = Math.min(part.from().z(), part.to().z()), z1 = Math.max(part.from().z(), part.to().z());
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					for (int x = x0; x <= x1; x++) {
						boolean side = x == x0 || x == x1 || z == z0 || z == z1;
						boolean cap = y == y0 || y == y1;
						if ((part.fill().equals("hollow") && !side && !cap) || (part.fill().equals("walls") && !side)) {
							continue;
						}
						if (only != null) {
							pos.set(x, y, z);
							if (!level.isLoaded(pos)) {
								leftOut++;
								continue;
							}
							if (!only.test(level.getBlockState(pos))) {
								continue;
							}
						}
						codes[((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX)] = code;
					}
				}
			}
		}
		Plan plan = new Plan(Changes.place(level), minX, minY, minZ, sizeX, sizeY, sizeZ, codes, targets, System.currentTimeMillis(), -1, leftOut, level);
		if (plan.total > MAX_SPOTS) {
			boolean clearing = schematics.keySet().stream().anyMatch(part -> part.schematic().clearAir());
			throw new IllegalArgumentException("the plan has " + plan.total + " spots; at most " + MAX_SPOTS + ": make it smaller or several jobs"
				+ (clearing ? " (a schematic with air: leave plans only its blocks)" : ""));
		}
		return plan;
	}

	/** A schematic part's file, read and turned as the part says; throws with what is wrong. */
	static Schematic loadSchematic(AgentAction.SchematicRef ref) {
		try {
			return Schematic.load(java.nio.file.Path.of(ref.path())).transformed(ref.rotate(), ref.mirror());
		} catch (java.io.IOException | java.nio.file.InvalidPathException e) {
			throw new IllegalArgumentException("schematic " + ref.path().replaceAll("^.*[\\\\/]", "") + ": " + e.getMessage());
		}
	}

	/** A part's target as a block state string ({@code minecraft:air} for anything air); throws when it cannot be placed. */
	private static String target(String block) {
		Placement.Wanted wanted;
		try {
			wanted = Placement.Wanted.parse(block);
		} catch (CommandSyntaxException e) {
			throw new IllegalArgumentException("bad block " + block + ": " + e.getMessage());
		}
		if (wanted.state().isAir()) {
			return "minecraft:air";
		}
		if (wanted.state().getBlock().asItem() == Items.AIR) {
			throw new IllegalArgumentException(block + " has no item to place it with");
		}
		return block;
	}

	/** A target naming the upper half of a two-high block or the head of a bed: placing the other half fills it. */
	private static boolean companion(String target) {
		if (target.indexOf('[') < 0) {
			return false;
		}
		try {
			Placement.Wanted wanted = Placement.Wanted.parse(target);
			return wanted.properties().get(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)
				== net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER
				|| wanted.properties().get(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART)
				== net.minecraft.world.level.block.state.properties.BedPart.HEAD;
		} catch (CommandSyntaxException | RuntimeException e) {
			return false;
		}
	}

	/** {@code only}: what a spot must hold for the part to apply there; {@code air} counts cave air too. */
	static Predicate<BlockState> matcher(String spec) {
		Optional<BlockMatcher> matcher = BlockMatcher.parse(spec);
		if (matcher.isEmpty()) {
			throw new IllegalArgumentException("unknown block or tag in only: " + spec);
		}
		boolean air = java.util.Arrays.stream(spec.split(",")).anyMatch(name -> name.equals("air") || name.equals("minecraft:air"));
		Predicate<BlockState> test = matcher.get().predicate();
		return air ? test.or(BlockState::isAir) : test;
	}

	private int index(int x, int y, int z) {
		int dx = x - minX, dy = y - minY, dz = z - minZ;
		if (dx < 0 || dy < 0 || dz < 0 || dx >= sizeX || dy >= sizeY || dz >= sizeZ) {
			return -1;
		}
		return (dy * sizeZ + dz) * sizeX + dx;
	}

	private short code(BlockPos pos) {
		int i = index(pos.getX(), pos.getY(), pos.getZ());
		return i < 0 ? NONE : codes[i];
	}

	/** In a {@code keep} part (and not planned by a later one). */
	boolean kept(BlockPos pos) {
		return code(pos) == KEEP;
	}

	/** The block the spot should end as ({@code minecraft:air}: removed), or null when it is not part of the plan. */
	String target(BlockPos pos) {
		short code = code(pos);
		return code > KEEP ? targets.get(code - 2) : null;
	}

	AABB bounds() {
		return new AABB(minX, minY, minZ, minX + sizeX, minY + sizeY, minZ + sizeZ);
	}

	/**
	 * Whether a spot holds what the plan wants: for removal, air or something replaceable that is not a fluid (grass,
	 * snow), or a torch (a light put down in the dug space, as a player lights a room it digs out, is not something left
	 * to clear); for a block, that block (in whatever state placing gave it, as a build accepts once placed).
	 */
	private boolean done(BlockState state, short code) {
		Block block = blocks[code - 2];
		if (block == Blocks.AIR) {
			return state.isAir() || (state.canBeReplaced() && state.getFluidState().isEmpty()) || state.getBlock() instanceof net.minecraft.world.level.block.BaseTorchBlock;
		}
		return state.is(block);
	}

	boolean done(ClientLevel level, BlockPos pos) {
		short code = code(pos);
		return code <= KEEP || done(level.getBlockState(pos), code);
	}

	/**
	 * Whether a spot has nothing left to break: a removal done, or a spot for a block that holds that block or nothing in
	 * the way of placing it.
	 */
	boolean cleared(ClientLevel level, BlockPos pos) {
		short code = code(pos);
		if (code <= KEEP) {
			return true;
		}
		BlockState state = level.getBlockState(pos);
		return done(state, code) || (blocks[code - 2] != Blocks.AIR && !inTheWay(state));
	}

	/** Something that has to be broken before a block can be placed there (not air, a plant or snow, or a fluid). */
	private static boolean inTheWay(BlockState state) {
		return !state.canBeReplaced();
	}

	/** Spots for a block holding another block, which has to go first. */
	int inTheWay(ClientLevel level) {
		int count = 0;
		if (!place.equals(Changes.place(level))) {
			return count;
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < codes.length; i++) {
			short code = codes[i];
			if (code > KEEP && blocks[code - 2] != Blocks.AIR) {
				at(i, pos);
				BlockState state = level.isLoaded(pos) ? level.getBlockState(pos) : null;
				if (state != null && !done(state, code) && inTheWay(state)) {
					count++;
				}
			}
		}
		return count;
	}

	boolean removal(BlockPos pos) {
		short code = code(pos);
		return code > KEEP && blocks[code - 2] == Blocks.AIR;
	}

	/**
	 * Spots of the plan, loaded and not yet as planned: removals (with the spots for a block that hold another block,
	 * which has to be broken first), or placements.
	 */
	List<BlockPos> left(ClientLevel level, boolean removals) {
		List<BlockPos> list = new ArrayList<>();
		if (!place.equals(Changes.place(level))) {
			return list;
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < codes.length; i++) {
			short code = codes[i];
			if (code <= KEEP) {
				continue;
			}
			boolean removal = blocks[code - 2] == Blocks.AIR;
			if (removal && !removals) {
				continue;
			}
			at(i, pos);
			if (!level.isLoaded(pos)) {
				continue;
			}
			BlockState state = level.getBlockState(pos);
			if (!removals && companions[code - 2]) {
				// filled by placing its other half
				continue;
			}
			if (!done(state, code) && (!removals || removal || inTheWay(state))) {
				list.add(pos.immutable());
			}
		}
		return list;
	}

	/** How many spots are as planned now, removals and placements. */
	int[] doneByKind(ClientLevel level) {
		int[] done = new int[2];
		if (!place.equals(Changes.place(level))) {
			return done;
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < codes.length; i++) {
			short code = codes[i];
			if (code > KEEP) {
				at(i, pos);
				if (level.isLoaded(pos) && done(level.getBlockState(pos), code)) {
					done[blocks[code - 2] == Blocks.AIR ? 0 : 1]++;
				}
			}
		}
		return done;
	}

	private int countDone(ClientLevel level) {
		int[] done = doneByKind(level);
		return done[0] + done[1];
	}

	private void at(int i, BlockPos.MutableBlockPos pos) {
		int dx = i % sizeX;
		int rest = i / sizeX;
		pos.set(minX + dx, minY + rest / sizeZ, minZ + rest % sizeZ);
	}

	/** The meter is read again (after the worker changed things). */
	void changed() {
		meter = null;
	}

	/**
	 * The plan measured against the world: {@code total}, {@code done}, {@code left}, {@code unloaded} (in chunks not
	 * loaded, neither), {@code byLayer} (spots left per layer, top down), {@code leftLowestY}, {@code nearestLeft},
	 * {@code fluid} (planned spots holding water or lava), {@code inProtectedAreas} (spots left inside the agent's protected
	 * areas that hold a block the work would have to break, per area: the worker leaves them; empty ones it builds),
	 * {@code stuck} (spots the worker gave up on, and why) and
	 * {@code ratePerHour} (spots done since the plan was made). Read at most once a second.
	 */
	JsonObject progress(ClientLevel level, BlockPos from) {
		long now = System.currentTimeMillis();
		if (meter != null && now - meterAt < METER_MS) {
			return meter;
		}
		JsonObject json = new JsonObject();
		json.addProperty("total", total);
		if (!place.equals(Changes.place(level))) {
			json.addProperty("done", 0);
			json.addProperty("left", 0);
			json.addProperty("unloaded", total);
			json.addProperty("elsewhere", "the plan is in another dimension or world (" + place.replaceAll("\\|[0-9a-f]+$", "") + ")");
			return json;
		}
		int done = 0, left = 0, unloaded = 0, fluids = 0;
		int[] layers = new int[sizeY];
		List<Areas.Area> guards = Areas.protectedOverlapping(bounds());
		Map<Areas.Area, Integer> guarded = new LinkedHashMap<>();
		BlockPos[] nearest = new BlockPos[3];
		long[] nearestDist = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE};
		JsonArray fluidAt = new JsonArray();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < codes.length; i++) {
			short code = codes[i];
			if (code <= KEEP) {
				continue;
			}
			at(i, pos);
			if (!level.isLoaded(pos)) {
				unloaded++;
				continue;
			}
			BlockState state = level.getBlockState(pos);
			if (done(state, code)) {
				done++;
				continue;
			}
			left++;
			layers[pos.getY() - minY]++;
			Areas.Area guard = guards.isEmpty() || state.canBeReplaced() ? null : Areas.first(guards, pos);
			if (guard != null) {
				guarded.merge(guard, 1, Integer::sum);
			}
			if (!state.getFluidState().isEmpty()) {
				fluids++;
				if (fluidAt.size() < 3) {
					JsonObject at = Terrain.json(pos);
					at.addProperty("fluid", BuiltInRegistries.FLUID.getKey(state.getFluidState().getType()).getPath().replace("flowing_", ""));
					at.addProperty("source", state.getFluidState().isSource());
					fluidAt.add(at);
				}
			}
			long distance = from == null ? 0 : (long) pos.distSqr(from);
			for (int k = 0; k < 3; k++) {
				if (distance < nearestDist[k]) {
					for (int m = 2; m > k; m--) {
						nearestDist[m] = nearestDist[m - 1];
						nearest[m] = nearest[m - 1];
					}
					nearestDist[k] = distance;
					nearest[k] = pos.immutable();
					break;
				}
			}
		}
		json.addProperty("done", done);
		json.addProperty("left", left);
		json.addProperty("unloaded", unloaded);
		JsonArray byLayer = new JsonArray();
		int lowest = Integer.MIN_VALUE;
		int layersLeft = 0;
		for (int dy = sizeY - 1; dy >= 0; dy--) {
			if (layers[dy] == 0) {
				continue;
			}
			layersLeft++;
			lowest = minY + dy;
			if (byLayer.size() < LAYERS_SHOWN) {
				JsonObject layer = new JsonObject();
				layer.addProperty("y", minY + dy);
				layer.addProperty("left", layers[dy]);
				byLayer.add(layer);
			}
		}
		json.add("byLayer", byLayer);
		if (layersLeft > byLayer.size()) {
			json.addProperty("moreLayers", layersLeft - byLayer.size());
		}
		if (lowest != Integer.MIN_VALUE) {
			json.addProperty("leftLowestY", lowest);
		}
		JsonArray near = new JsonArray();
		for (BlockPos spot : nearest) {
			if (spot != null) {
				JsonObject at = Terrain.json(spot);
				at.addProperty("now", BuiltInRegistries.BLOCK.getKey(level.getBlockState(spot).getBlock()).getPath());
				at.addProperty("want", target(spot).replace("minecraft:", ""));
				near.add(at);
			}
		}
		json.add("nearestLeft", near);
		if (fluids > 0) {
			JsonObject fluid = new JsonObject();
			fluid.addProperty("count", fluids);
			fluid.add("at", fluidAt);
			json.add("fluid", fluid);
		}
		if (!guarded.isEmpty()) {
			// spots left that lie in the agent's protected areas: the worker leaves them as they are
			json.add("inProtectedAreas", Areas.insideJson(guarded));
		}
		JsonArray stuckNow = new JsonArray();
		int stuckLeft = 0;
		for (Map.Entry<BlockPos, String> entry : stuck.entrySet()) {
			if (level.isLoaded(entry.getKey()) && done(level, entry.getKey())) {
				continue;
			}
			stuckLeft++;
			if (stuckNow.size() < 6) {
				JsonObject at = Terrain.json(entry.getKey());
				at.addProperty("reason", entry.getValue());
				stuckNow.add(at);
			}
		}
		if (stuckLeft > 0) {
			json.add("stuck", stuckNow);
			json.addProperty("stuckCount", stuckLeft);
		}
		if (leftOut > 0) {
			json.addProperty("leftOutUnloaded", leftOut);
		}
		double hours = (now - frozenAt) / 3_600_000.0;
		if (hours >= 1.0 / 60) {
			json.addProperty("ratePerHour", Math.max(0, Math.round((done - doneAtFreeze) / hours)));
		}
		meter = json;
		meterAt = now;
		return json;
	}

	/** {@code done}, {@code total}, {@code left} and {@code leftLowestY} of {@link #progress}, for the status. */
	JsonObject brief(ClientLevel level, BlockPos from) {
		JsonObject progress = progress(level, from);
		JsonObject json = new JsonObject();
		for (String field : new String[] {"done", "total", "left", "leftLowestY", "inProtectedAreas"}) {
			if (progress.has(field)) {
				json.add(field, progress.get(field));
			}
		}
		return json;
	}

	/** "182 of 500 as planned (318 left, lowest layer left y54)". */
	static String summary(JsonObject progress) {
		if (progress.has("elsewhere")) {
			return progress.get("total").getAsInt() + " spots planned; " + progress.get("elsewhere").getAsString();
		}
		int left = progress.get("left").getAsInt();
		int unloaded = progress.get("unloaded").getAsInt();
		String text = progress.get("done").getAsInt() + " of " + progress.get("total").getAsInt() + " as planned";
		List<String> notes = new ArrayList<>();
		if (left > 0) {
			notes.add(left + " left" + (progress.has("leftLowestY") ? ", lowest layer left y" + progress.get("leftLowestY").getAsInt() : "")
				+ (progress.has("inProtectedAreas") ? "; " + Areas.describeInside(progress.getAsJsonArray("inProtectedAreas"), "of them")
					+ ", holding a block the work would have to break there, which it leaves as they are" : ""));
		}
		if (unloaded > 0) {
			notes.add(unloaded + " in chunks not loaded");
		}
		if (left == 0 && unloaded == 0) {
			notes.add("all done");
		}
		return text + " (" + String.join(", ", notes) + ")";
	}

	// ---- saving ----------------------------------------------------------------------------------------------------

	JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("place", place);
		JsonArray min = new JsonArray();
		min.add(minX);
		min.add(minY);
		min.add(minZ);
		json.add("min", min);
		JsonArray size = new JsonArray();
		size.add(sizeX);
		size.add(sizeY);
		size.add(sizeZ);
		json.add("size", size);
		JsonArray list = new JsonArray();
		targets.forEach(list::add);
		json.add("targets", list);
		// run-length: code, how many, code, how many...
		JsonArray runs = new JsonArray();
		for (int i = 0; i < codes.length;) {
			int j = i;
			while (j < codes.length && codes[j] == codes[i]) {
				j++;
			}
			runs.add(codes[i]);
			runs.add(j - i);
			i = j;
		}
		json.add("runs", runs);
		json.addProperty("frozenAt", frozenAt);
		json.addProperty("doneAtFreeze", doneAtFreeze);
		json.addProperty("leftOut", leftOut);
		JsonArray stuckList = new JsonArray();
		stuck.forEach((pos, reason) -> {
			JsonObject at = Terrain.json(pos);
			at.addProperty("reason", reason);
			stuckList.add(at);
		});
		json.add("stuck", stuckList);
		return json;
	}

	static Plan fromJson(JsonObject json) {
		JsonArray min = json.getAsJsonArray("min");
		JsonArray size = json.getAsJsonArray("size");
		int sizeX = size.get(0).getAsInt(), sizeY = size.get(1).getAsInt(), sizeZ = size.get(2).getAsInt();
		long volume = (long) sizeX * sizeY * sizeZ;
		if (volume <= 0 || volume > MAX_VOLUME) {
			throw new IllegalArgumentException("bad plan size");
		}
		short[] codes = new short[(int) volume];
		JsonArray runs = json.getAsJsonArray("runs");
		int at = 0;
		for (int i = 0; i + 1 < runs.size(); i += 2) {
			short code = runs.get(i).getAsShort();
			int count = runs.get(i + 1).getAsInt();
			java.util.Arrays.fill(codes, at, Math.min(codes.length, at + count), code);
			at += count;
		}
		List<String> targets = new ArrayList<>();
		json.getAsJsonArray("targets").forEach(element -> targets.add(element.getAsString()));
		Plan plan = new Plan(json.get("place").getAsString(), min.get(0).getAsInt(), min.get(1).getAsInt(), min.get(2).getAsInt(), sizeX, sizeY, sizeZ, codes,
			targets, json.get("frozenAt").getAsLong(), json.get("doneAtFreeze").getAsInt(), json.has("leftOut") ? json.get("leftOut").getAsInt() : 0, null);
		if (json.has("stuck")) {
			for (JsonElement element : json.getAsJsonArray("stuck")) {
				JsonObject spot = element.getAsJsonObject();
				plan.stuck.put(new BlockPos(spot.get("x").getAsInt(), spot.get("y").getAsInt(), spot.get("z").getAsInt()), spot.get("reason").getAsString());
			}
		}
		return plan;
	}

	/** A fluid block where a removal is planned: nothing to dig, the water or lava is what is left. */
	static boolean onlyFluid(BlockState state) {
		return state.getBlock() instanceof LiquidBlock;
	}
}
