package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.LavaFluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Emptying a bucket of water or lava onto a block the way a careful player does. The liquid goes into the cell beside
 * the clicked face (water into a block that can hold it), and spreads from there: on level ground lava 3 blocks in the
 * overworld (further where it runs fast), water 7, and wherever it can fall it starts again lower down. The bucket
 * empties by the use key's ray from the eyes, into the cell beside the face that ray meets first, so the player stands
 * where that ray meets the asked face (aiming at its middle, else nearer an edge) and, for lava, where the cell is not
 * in or beside its own cells; outside where the spread can reach it when there is such a spot it can get to. With no
 * such spot it does not pour and says where the liquid would have gone; after pouring, where it went. Whether and
 * where to pour is the agent's call; this is how to stand and aim. Client thread.
 */
final class Pour {
	/** Cells looked at for the spread, how far down it is followed and how far across. */
	private static final int MAX_CELLS = 4096;
	private static final int MAX_DROP = 24;
	private static final int MAX_ACROSS = 20;
	/** Ticks spent centering on the spot after pathfinding gets there. */
	private static final int CENTER_TICKS = 20;
	/** Ticks the body may take at the click to come to rest before the aim is judged from where it is. */
	private static final int STEADY_TICKS = 10;

	private enum Stage { PLAN, WALK, CENTER, READY, FAILED }

	final FlowingFluid fluid;
	final BlockPos target;
	final Direction face;
	/** Where the source block should go. */
	final BlockPos cell;
	private final String name;
	private Set<BlockPos> wet;
	private Stage stage = Stage.PLAN;
	private BlockPos spot;
	private boolean navStarted;
	private int centerTicks;
	/** What it did about where to stand, for the result. */
	private String stance;
	private Set<BlockPos> sourcesBefore;
	/** Corners of the box around the target and the body looked through for the new source. */
	private BlockPos scanFrom;
	private BlockPos scanTo;
	/** No spot outside the spread to be had: any spot from which the aim is right will do. */
	private boolean anySpot;
	/** The aim was off at the click once and where to stand was planned again. */
	private boolean replanned;
	private int steadyTicks;
	private String failure;
	private JsonObject refusal;

	private Pour(FlowingFluid fluid, BlockPos target, Direction face, BlockPos cell) {
		this.fluid = fluid;
		this.target = target.immutable();
		this.face = face;
		this.cell = cell.immutable();
		this.name = fluid.isSame(Fluids.LAVA) ? "lava" : fluid.isSame(Fluids.WATER) ? "water" : BuiltInRegistries.FLUID.getKey(fluid).getPath();
	}

	/**
	 * The pour the held item makes clicking {@code face} of {@code target}, or null when it is not a bucket of a liquid.
	 * With no face named: the top when the liquid can go on it (emptying a bucket onto a block), else the face toward
	 * the player.
	 */
	static Pour of(ClientLevel level, LocalPlayer player, BlockPos target, Direction face) {
		ItemStack held = player.getMainHandItem();
		if (!(held.getItem() instanceof BucketItem bucket) || !(bucket.getContent() instanceof FlowingFluid fluid)) {
			return null;
		}
		BlockState clicked = level.getBlockState(target);
		if (clicked.getBlock() instanceof net.minecraft.world.level.block.AbstractCauldronBlock) {
			// a cauldron takes the bucket's liquid itself, wherever the ray goes
			return null;
		}
		boolean into = clicked.getBlock() instanceof LiquidBlockContainer && fluid.isSame(Fluids.WATER);
		if (face == null) {
			face = !into && takes(level, target.above(), fluid) ? Direction.UP : BlockUse.visibleFace(level, player, target);
		}
		return new Pour(fluid, target, face, into ? target : target.relative(face));
	}

	/** The fluid can be in this cell: open, something it washes away, or the same fluid not yet a source. */
	private static boolean takes(ClientLevel level, BlockPos pos, FlowingFluid fluid) {
		BlockState state = level.getBlockState(pos);
		FluidState there = state.getFluidState();
		if (!there.isEmpty()) {
			return there.getType().isSame(fluid) && !there.isSource();
		}
		return state.isAir() || state.canBeReplaced(fluid);
	}

	/** How many blocks it spreads across level ground from a source. */
	int levelSpread(ClientLevel level) {
		return 7 / dropOff(level);
	}

	private int dropOff(ClientLevel level) {
		return fluid instanceof LavaFluid lava ? lava.getDropOff(level) : 1;
	}

	/**
	 * Every cell the liquid can reach from {@link #cell}, as the game flows it: down first wherever it can fall (and
	 * spreading afresh where it lands), else out to the sides, one level less each block. It may not go every way the
	 * game would let it (the game prefers the way down a slope), so this is where it can go, not where it will.
	 */
	Set<BlockPos> spread(ClientLevel level) {
		if (wet != null) {
			return wet;
		}
		int drop = dropOff(level);
		Map<BlockPos, Integer> amount = new HashMap<>();
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		amount.put(cell, 8);
		queue.add(cell);
		Set<BlockPos> falling = new HashSet<>();
		while (!queue.isEmpty() && amount.size() < MAX_CELLS) {
			BlockPos at = queue.poll();
			int here = amount.get(at);
			BlockPos below = at.below();
			if (cell.getY() - below.getY() <= MAX_DROP && takes(level, below, fluid)) {
				// it falls: the column below fills, and spreads afresh where it lands
				if (falling.add(below.immutable())) {
					amount.put(below.immutable(), 8);
					queue.add(below.immutable());
				}
				continue;
			}
			int next = falling.contains(at) ? 7 : here - drop;
			if (next <= 0) {
				continue;
			}
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos side = at.relative(direction);
				if (Math.abs(side.getX() - cell.getX()) > MAX_ACROSS || Math.abs(side.getZ() - cell.getZ()) > MAX_ACROSS) {
					continue;
				}
				if (!falling.contains(side) && amount.getOrDefault(side, 0) < next && takes(level, side, fluid)) {
					amount.put(side.immutable(), next);
					queue.add(side.immutable());
				}
			}
		}
		wet = amount.keySet();
		return wet;
	}

	/** Whether the body with this box is clear of the spread; with {@code margin}, also of every cell beside it. */
	private static boolean clear(Set<BlockPos> wet, AABB box, boolean margin) {
		AABB around = margin ? box.inflate(0.6, 0, 0.6) : box;
		around = around.deflate(0.001);
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(around.minX, around.minY, around.minZ), BlockPos.containing(around.maxX, around.maxY, around.maxZ))) {
			if (wet.contains(pos)) {
				return false;
			}
		}
		return true;
	}

	private static AABB boxAt(LocalPlayer player, BlockPos spot) {
		double half = player.getBbWidth() / 2;
		return new AABB(spot.getX() + 0.5 - half, spot.getY(), spot.getZ() + 0.5 - half, spot.getX() + 0.5 + half, spot.getY() + player.getBbHeight(), spot.getZ() + 0.5 + half);
	}

	/**
	 * Where the bucket puts the liquid when used from these eyes looking at {@code point}: the game casts the use key's
	 * ray as far as the player reaches, and the liquid goes into the cell beside the face it meets first (water into
	 * a block that can hold it). The cell is null when the ray meets nothing.
	 */
	private record Landing(BlockHitResult hit, BlockPos cell) {
	}

	private Landing landing(ClientLevel level, LocalPlayer player, Vec3 eye, Vec3 point) {
		Vec3 end = eye.add(point.subtract(eye).normalize().scale(player.blockInteractionRange()));
		BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		if (hit.getType() != HitResult.Type.BLOCK) {
			return new Landing(hit, null);
		}
		BlockPos at = hit.getBlockPos().immutable();
		boolean into = level.getBlockState(at).getBlock() instanceof LiquidBlockContainer && fluid.isSame(Fluids.WATER);
		return new Landing(hit, into ? at : at.relative(hit.getDirection()));
	}

	/** Points on the face to aim at: its middle, then nearer its edges (a block in front of the middle may leave a corner open). */
	private List<Vec3> facePoints() {
		Vec3 center = BlockUse.faceCenter(target, face);
		Direction.Axis[] across = java.util.Arrays.stream(Direction.Axis.values()).filter(axis -> axis != face.getAxis()).toArray(Direction.Axis[]::new);
		List<Vec3> points = new ArrayList<>();
		points.add(center);
		for (int a = -1; a <= 1; a++) {
			for (int b = -1; b <= 1; b++) {
				if (a != 0 || b != 0) {
					points.add(center.add(offset(across[0], a * 0.3)).add(offset(across[1], b * 0.3)));
				}
			}
		}
		return points;
	}

	private static Vec3 offset(Direction.Axis axis, double by) {
		return new Vec3(axis.choose(by, 0, 0), axis.choose(0, by, 0), axis.choose(0, 0, by));
	}

	/**
	 * A point on the face to look at from these eyes so the bucket's ray meets the target first and the liquid goes
	 * into {@link #cell}, within reach; null when there is none.
	 */
	private Vec3 aimPoint(ClientLevel level, LocalPlayer player, Vec3 eye) {
		if (eye.distanceTo(Vec3.atCenterOf(target)) > Reach.reach(player)) {
			return null;
		}
		for (Vec3 point : facePoints()) {
			if (eye.distanceTo(point) > Reach.reach(player) || eye.subtract(point).dot(face.getUnitVec3()) <= 0.01) {
				continue;
			}
			Landing landing = landing(level, player, eye, point);
			if (landing.cell() != null && landing.hit().getBlockPos().equals(target) && landing.cell().equals(cell)) {
				return point;
			}
		}
		return null;
	}

	/**
	 * Whether lava in {@code pos} would be in the cells of a body with this box or right beside them (on its level,
	 * diagonally too, or a level above), from where it flows into them at once. Water is never in the way like that.
	 */
	private boolean besideBody(BlockPos pos, AABB box) {
		if (!fluid.isSame(Fluids.LAVA)) {
			return false;
		}
		AABB around = new AABB(box.minX - 1, box.minY, box.minZ - 1, box.maxX + 1, box.maxY + 1, box.maxZ + 1).deflate(0.001);
		return around.intersects(new AABB(pos));
	}

	/** Whether from where it stands now the bucket would put the liquid in {@link #cell}, not beside the body. */
	private boolean aimsFromHere(ClientLevel level, LocalPlayer player) {
		return !besideBody(cell, player.getBoundingBox()) && aimPoint(level, player, player.getEyePosition()) != null;
	}

	/**
	 * Spots to stand on from which the face can be aimed at with the liquid going into its cell, not beside the body:
	 * with {@code clearOfSpread}, only those outside where it can spread, a step clear of it first; then nearest.
	 */
	private List<BlockPos> spots(ClientLevel level, LocalPlayer player, boolean clearOfSpread) {
		Set<BlockPos> wet = spread(level);
		double eyeHeight = player.getEyeHeight(Pose.STANDING);
		int range = (int)Math.ceil(Reach.reach(player)) + 1;
		List<BlockPos> found = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(target.offset(-range, -range - 1, -range), target.offset(range, range, range))) {
			if (!Pocket.canStand(level, pos) || !level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.above()).isEmpty()
				|| (clearOfSpread && !clear(wet, boxAt(player, pos), false)) || besideBody(cell, boxAt(player, pos))
				|| aimPoint(level, player, Vec3.atBottomCenterOf(pos).add(0, eyeHeight, 0)) == null) {
				continue;
			}
			found.add(pos.immutable());
		}
		BlockPos feet = player.blockPosition();
		found.sort(Comparator.<BlockPos>comparingInt(pos -> clear(wet, boxAt(player, pos), true) ? 0 : clear(wet, boxAt(player, pos), false) ? 1 : 2)
			.thenComparingDouble(pos -> pos.distSqr(feet)));
		return found.size() > 64 ? found.subList(0, 64) : found;
	}

	/**
	 * Gets the body to a spot from which the bucket's ray meets the face, so the liquid goes into its cell and (lava)
	 * not into or beside the body: one outside where the liquid can spread when there is such a spot it can get to,
	 * else any such spot. True once it is ready to click, or once there is no such spot ({@link #failure()} says why).
	 */
	boolean placeBody(Minecraft mc, LocalPlayer player, ActionRunner runner) {
		ClientLevel level = mc.level;
		switch (stage) {
			case PLAN -> {
				Set<BlockPos> wet = spread(level);
				boolean aimsHere = aimsFromHere(level, player);
				if (aimsHere && clear(wet, player.getBoundingBox(), true)) {
					stage = Stage.READY;
					return true;
				}
				if (!anySpot) {
					List<BlockPos> spots = spots(level, player, true);
					if (!spots.isEmpty()) {
						// fine where it stands (only right beside the spread) when no spot within reach is a step clear of it either
						if (aimsHere && clear(wet, player.getBoundingBox(), false) && !clear(wet, boxAt(player, spots.get(0)), true)) {
							stage = Stage.READY;
							return true;
						}
						walk(runner, spots);
						return false;
					}
					anySpot = true;
					stance = "found no spot within reach outside where the " + name + " can spread";
				}
				if (aimsHere) {
					stance = join(stance, "poured from where it stood");
					stage = Stage.READY;
					return true;
				}
				List<BlockPos> spots = spots(level, player, false);
				if (spots.isEmpty()) {
					refuse(level, player, "there is no spot within reach from which the bucket's aim meets that face"
						+ (fluid.isSame(Fluids.LAVA) ? " with " + at(cell) + " clear of the body's cells and those beside them" : ""));
					return true;
				}
				walk(runner, spots);
				return false;
			}
			case WALK -> {
				Navigator nav = runner.navigator();
				if (navStarted) {
					Navigator.State state = nav.poll();
					if (state.phase() == Navigator.Phase.RUNNING) {
						return false;
					}
					navStarted = false;
					if (state.phase() == Navigator.Phase.FAILED) {
						if (!anySpot) {
							anySpot = true;
							stance = "could not get to a spot outside where the " + name + " can spread (" + state.message() + ")";
							stage = Stage.PLAN;
							return false;
						}
						refuse(level, player, "could not get to a spot from which the bucket's aim meets that face (" + state.message() + ")");
						return true;
					}
					spot = player.blockPosition();
				}
				stage = Stage.CENTER;
				centerTicks = 0;
				return false;
			}
			case CENTER -> {
				// the middle of the spot: an arrival at its edge can leave the body half over the next cell
				if (ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(spot), 0.15) || ++centerTicks >= CENTER_TICKS * (runner.navigator() == null ? 10 : 1)) {
					ActionRunner.releaseMovement(mc);
					stance = join(stance, "stood at " + at(spot) + (clear(spread(level), player.getBoundingBox(), false)
						? ", outside where the " + name + " can spread" : ""));
					stage = Stage.READY;
					return true;
				}
				return false;
			}
			default -> {
				return true;
			}
		}
	}

	private void walk(ActionRunner runner, List<BlockPos> spots) {
		spot = spots.get(0);
		Navigator nav = runner.navigator();
		if (nav != null) {
			nav.goToAny(spots);
			navStarted = true;
		}
		stage = Stage.WALK;
	}

	private static String join(String first, String then) {
		return first == null ? then : first + "; " + then;
	}

	/** Why it did not pour (null while it may), with {@link #refusalData()}. */
	String failure() {
		return failure;
	}

	JsonObject refusalData() {
		return refusal;
	}

	/**
	 * At the click: the point to look at, from where the body is now, for the bucket's ray to put the liquid into its
	 * cell. Null to wait a tick: while the body still moves or crouches (the server casts the ray from where it has the
	 * eyes), or when the aim from here is off and it plans where to stand again (once); after that {@link #failure()}.
	 */
	Vec3 aimAtClick(ClientLevel level, LocalPlayer player) {
		if (stage != Stage.READY) {
			return null;
		}
		boolean settling = player.getDeltaMovement().horizontalDistanceSqr() > 1.0E-4 || player.isCrouching() || !player.onGround();
		if (settling && ++steadyTicks < STEADY_TICKS) {
			return null;
		}
		Vec3 point = besideBody(cell, player.getBoundingBox()) ? null : aimPoint(level, player, player.getEyePosition());
		if (point != null) {
			return point;
		}
		if (!replanned) {
			replanned = true;
			steadyTicks = 0;
			anySpot = false;
			stance = "at the click the aim from " + at(player.blockPosition()) + " was off";
			stage = Stage.PLAN;
			return null;
		}
		refuse(level, player, null);
		return null;
	}

	/**
	 * Does not pour, and says why: where the bucket's ray from where the body stands meets a block first and so where
	 * the liquid would go, how that cell lies to the body, and {@code why} no other spot did.
	 */
	private void refuse(ClientLevel level, LocalPlayer player, String why) {
		stage = Stage.FAILED;
		Vec3 eye = player.getEyePosition();
		BlockPos feet = player.blockPosition();
		Landing landing = landing(level, player, eye, BlockUse.faceCenter(target, face));
		JsonObject data = new JsonObject();
		data.addProperty("fluid", name);
		data.add("aimedAt", pos(cell));
		data.add("standing", pos(feet));
		List<String> words = new ArrayList<>();
		String faceName = "the " + face.getName() + " face of " + at(target) + " (" + BuiltInRegistries.BLOCK.getKey(level.getBlockState(target).getBlock()).getPath() + ")";
		if (landing.cell() == null) {
			words.add("from " + at(feet) + " the bucket's aim at " + faceName + " meets nothing within reach");
			data.add("wouldGoTo", null);
		} else {
			BlockPos hit = landing.hit().getBlockPos();
			BlockPos into = landing.cell();
			String inBody = clear(Set.of(into), player.getBoundingBox(), false) ? besideBody(into, player.getBoundingBox()) ? ", beside the body" : "" : ", in the body's own cells";
			if (into.equals(cell)) {
				words.add("from " + at(feet) + " the bucket's aim at " + faceName + " puts the " + name + " in " + at(into) + inBody);
			} else {
				words.add("from " + at(feet) + " the bucket's aim at " + faceName + " first meets " + BuiltInRegistries.BLOCK.getKey(level.getBlockState(hit).getBlock()).getPath()
					+ " at " + at(hit) + " (its " + landing.hit().getDirection().getName() + " face), so the " + name + " would go into " + at(into) + inBody + ", not " + at(cell));
			}
			data.add("wouldGoTo", pos(into));
			JsonObject meets = new JsonObject();
			meets.add("block", Observer.block(level, hit));
			meets.addProperty("face", landing.hit().getDirection().getName());
			data.add("rayMeets", meets);
		}
		words.add(at(cell) + " holds " + BuiltInRegistries.BLOCK.getKey(level.getBlockState(cell).getBlock()).getPath());
		if (stance != null) {
			words.add(stance);
		}
		if (why != null) {
			words.add(why);
		}
		failure = "did not pour the " + name + ": " + String.join("; ", words);
		JsonObject wrapper = new JsonObject();
		wrapper.add("notPoured", data);
		refusal = wrapper;
	}

	/** Remembers the sources of this liquid around the target and the body before the click, to tell where the new one went. */
	void beforeClick(ClientLevel level, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		scanFrom = new BlockPos(Math.min(target.getX(), feet.getX()) - 3, Math.min(target.getY(), feet.getY()) - 3, Math.min(target.getZ(), feet.getZ()) - 3);
		scanTo = new BlockPos(Math.max(target.getX(), feet.getX()) + 3, Math.max(target.getY(), feet.getY()) + 4, Math.max(target.getZ(), feet.getZ()) + 3);
		sourcesBefore = new HashSet<>();
		for (BlockPos pos : BlockPos.betweenClosed(scanFrom, scanTo)) {
			FluidState state = level.getFluidState(pos);
			if (state.isSource() && state.getType().isSame(fluid)) {
				sourcesBefore.add(pos.immutable());
			}
		}
	}

	/** Where the liquid went and whether its spread can reach the body where it stands, added to {@code data}; the words for the message. */
	String report(ClientLevel level, LocalPlayer player, JsonObject data) {
		BlockPos source = null;
		FluidState at = level.getFluidState(cell);
		if (at.isSource() && at.getType().isSame(fluid) && (sourcesBefore == null || !sourcesBefore.contains(cell))) {
			source = cell;
		} else if (sourcesBefore != null) {
			double best = Double.MAX_VALUE;
			for (BlockPos pos : BlockPos.betweenClosed(scanFrom, scanTo)) {
				FluidState state = level.getFluidState(pos);
				if (state.isSource() && state.getType().isSame(fluid) && !sourcesBefore.contains(pos) && pos.distSqr(cell) < best) {
					source = pos.immutable();
					best = pos.distSqr(cell);
				}
			}
		}
		JsonObject poured = new JsonObject();
		poured.addProperty("fluid", name);
		poured.add("aimedAt", pos(cell));
		poured.addProperty("spreadsOnLevel", levelSpread(level));
		BlockPos feet = player.blockPosition();
		poured.add("standing", pos(feet));
		if (stance != null) {
			poured.addProperty("stance", stance);
		}
		List<String> words = new ArrayList<>();
		if (stance != null) {
			words.add(stance);
		}
		if (source == null) {
			words.add("no new " + name + " source can be seen where it was poured (" + at(cell) + ")");
			poured.add("source", null);
		} else {
			Pour from = source.equals(cell) ? this : new Pour(fluid, target, face, source);
			Set<BlockPos> wet = from.spread(level);
			boolean reaches = !clear(wet, player.getBoundingBox(), false);
			boolean beside = !reaches && !clear(wet, player.getBoundingBox(), true);
			poured.add("source", pos(source));
			poured.addProperty("distance", Math.round(Math.sqrt(source.distSqr(feet)) * 10) / 10.0);
			poured.addProperty("reachesYou", reaches);
			poured.addProperty("besideYou", beside);
			String where = source.equals(cell) ? "the " + name + " source is at " + at(source) : "the " + name + " source went to " + at(source) + ", not " + at(cell);
			words.add(where + ", " + Math.round(Math.sqrt(source.distSqr(feet))) + " blocks from you; " + name + " spreads up to " + levelSpread(level)
				+ " blocks across level ground here (further down any slope), and " + (reaches ? "its flow can reach where you stand (" + at(feet) + ")"
				: beside ? "its flow can reach the block beside where you stand (" + at(feet) + ")" : "its flow cannot reach where you stand (" + at(feet) + ")"));
		}
		data.add("poured", poured);
		return String.join("; ", words);
	}

	void stop(Minecraft mc, ActionRunner runner) {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
			navStarted = false;
		}
		ActionRunner.releaseMovement(mc);
	}

	private static String at(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static JsonObject pos(BlockPos pos) {
		return new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ()).toJson();
	}
}
