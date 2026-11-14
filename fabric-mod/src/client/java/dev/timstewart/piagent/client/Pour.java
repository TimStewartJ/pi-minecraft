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
 * overworld (further where it runs fast), water 7, and wherever it can fall it starts again lower down. The player
 * stands where that spread cannot reach it and the face can be aimed at, when there is such a spot within reach, and
 * afterwards says where the liquid went. Whether and where to pour is the agent's call; this is how to stand. Client
 * thread.
 */
final class Pour {
	/** Cells looked at for the spread, how far down it is followed and how far across. */
	private static final int MAX_CELLS = 4096;
	private static final int MAX_DROP = 24;
	private static final int MAX_ACROSS = 20;
	/** Ticks spent centering on the spot after pathfinding gets there. */
	private static final int CENTER_TICKS = 20;

	private enum Stage { PLAN, WALK, CENTER, READY }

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

	/** Whether from these eyes the use key's aim at the face's middle meets that face of the target first, within reach. */
	private boolean aims(ClientLevel level, LocalPlayer player, Vec3 eye) {
		Vec3 aim = BlockUse.faceCenter(target, face);
		if (eye.distanceTo(aim) > Reach.reach(player) || eye.distanceTo(Vec3.atCenterOf(target)) > Reach.reach(player)
			|| eye.subtract(aim).dot(face.getUnitVec3()) <= 0.01) {
			return false;
		}
		Vec3 end = eye.add(aim.subtract(eye).normalize().scale(player.blockInteractionRange()));
		BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target) && hit.getDirection() == face;
	}

	/** Spots to stand on clear of the spread from which the face can be aimed at: those a step clear of it first, then nearest. */
	private List<BlockPos> spots(ClientLevel level, LocalPlayer player) {
		Set<BlockPos> wet = spread(level);
		double eyeHeight = player.getEyeHeight(Pose.STANDING);
		int range = (int)Math.ceil(Reach.reach(player)) + 1;
		List<BlockPos> found = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(target.offset(-range, -range - 1, -range), target.offset(range, range, range))) {
			if (!Pocket.canStand(level, pos) || !level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.above()).isEmpty()
				|| !clear(wet, boxAt(player, pos), false) || !aims(level, player, Vec3.atBottomCenterOf(pos).add(0, eyeHeight, 0))) {
				continue;
			}
			found.add(pos.immutable());
		}
		BlockPos feet = player.blockPosition();
		found.sort(Comparator.<BlockPos>comparingInt(pos -> clear(wet, boxAt(player, pos), true) ? 0 : 1).thenComparingDouble(pos -> pos.distSqr(feet)));
		return found.size() > 64 ? found.subList(0, 64) : found;
	}

	/**
	 * Gets the body to a spot clear of where the liquid can spread, from which the face is in reach and in sight. True
	 * once it is ready to click (there, or already fine where it stood, or there is no such spot: then the ordinary walk
	 * into reach goes on and the result says so).
	 */
	boolean placeBody(Minecraft mc, LocalPlayer player, ActionRunner runner) {
		ClientLevel level = mc.level;
		switch (stage) {
			case PLAN -> {
				Set<BlockPos> wet = spread(level);
				if (clear(wet, player.getBoundingBox(), true) && aims(level, player, player.getEyePosition())) {
					stage = Stage.READY;
					return true;
				}
				List<BlockPos> spots = spots(level, player);
				if (spots.isEmpty()) {
					stance = "found no spot within reach outside where the " + name + " can spread, so it poured from where it could reach";
					stage = Stage.READY;
					return true;
				}
				// fine where it stands (only right beside the spread) when no spot within reach is a step clear of it either
				boolean fineHere = clear(wet, player.getBoundingBox(), false) && aims(level, player, player.getEyePosition());
				if (fineHere && !clear(wet, boxAt(player, spots.get(0)), true)) {
					stage = Stage.READY;
					return true;
				}
				spot = spots.get(0);
				Navigator nav = runner.navigator();
				if (nav != null) {
					nav.goToAny(spots);
					navStarted = true;
				}
				stage = Stage.WALK;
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
						stance = "could not get to a spot outside where the " + name + " can spread (" + state.message() + ")";
						stage = Stage.READY;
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
					stance = "stood at " + spot.getX() + " " + spot.getY() + " " + spot.getZ() + (clear(spread(level), player.getBoundingBox(), false)
						? ", outside where the " + name + " can spread" : "");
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

	/** Remembers the sources of this liquid around the target before the click, to tell where the new one went. */
	void beforeClick(ClientLevel level) {
		sourcesBefore = new HashSet<>();
		for (BlockPos pos : BlockPos.betweenClosed(target.offset(-3, -3, -3), target.offset(3, 3, 3))) {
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
			for (BlockPos pos : BlockPos.betweenClosed(target.offset(-3, -3, -3), target.offset(3, 3, 3))) {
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
