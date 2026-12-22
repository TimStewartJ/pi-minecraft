package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Where the player's weight rests, so it breaks and steps the way a careful player does: it does not take the block
 * from under its own feet over a drop, it is held at the edge of one rather than walking off (whoever moves it), and it
 * does not jump at such an edge (in the air nothing holds it). A motor skill
 * for every task, not a judgement: whether to go down into a hole is the agent's call (a way down, a pillar), falling
 * into it by accident is not. Water breaks any fall. Client thread.
 */
public final class Footing {
	/** The furthest a player falls without being hurt: more than three blocks costs health. */
	static final int SAFE_DROP = 3;
	/** How far down a landing is looked for; a drop with nothing under it within this counts as this far. */
	private static final int SEARCH = 32;
	/** How far ahead of the feet the last straight step into reach is looked at for a ledge. */
	private static final double[] LOOK_AHEAD = {0.5, 0.8};

	private Footing() {
	}

	/** A step off an edge the agent asked for (move_to with stepIn): the edge holding lets go while it is set. */
	private static volatile boolean lettingGo;

	static void letGo(boolean on) {
		lettingGo = on;
	}

	/** How far a body in this box would fall before it stands on something: 0 when it would land in water. */
	static double fallDepth(ClientLevel level, AABB box) {
		Landing landing = landing(level, box, Set.of());
		return landing.water() ? 0 : box.minY - landing.top();
	}

	/** Where a fall onto these columns would end: the top of what it lands on, and whether that is water or a ladder it is held by. */
	private record Landing(double top, boolean water, boolean ladder) {
	}

	/**
	 * How many blocks the player would fall if {@code pos} were broken now: 0 when that does not take away what it
	 * stands (or is about to land) on, or it would land in water. Gravel or sand resting on the block go with it.
	 */
	static int dropIfBroken(ClientLevel level, LocalPlayer player, BlockPos pos) {
		return dropIfBroken(level, player.getBoundingBox(), pos);
	}

	static int dropIfBroken(ClientLevel level, AABB box, BlockPos pos) {
		Set<BlockPos> gone = new HashSet<>();
		gone.add(pos);
		for (BlockPos above = pos.above(); level.getBlockState(above).getBlock() instanceof FallingBlock; above = above.above()) {
			gone.add(above);
		}
		Landing now = landing(level, box, Set.of());
		Landing after = landing(level, box, gone);
		if (after.top() >= now.top() || after.water()) {
			return 0;
		}
		return (int)Math.round(box.minY - after.top());
	}

	/** How far a straight step toward {@code target} drops (0 for level ground, a step down or a wall); only when on the ground. */
	static int dropAhead(ClientLevel level, LocalPlayer player, Vec3 target) {
		Vec3 flat = target.subtract(player.position()).multiply(1, 0, 1);
		if (!player.onGround() || player.isInWater() || flat.lengthSqr() < 1.0e-6) {
			return 0;
		}
		flat = flat.normalize();
		int worst = 0;
		for (double ahead : LOOK_AHEAD) {
			Vec3 at = player.position().add(flat.scale(ahead));
			BlockPos feet = BlockPos.containing(at.x, player.getY() + 0.01, at.z);
			if (!level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()) {
				// a wall or a step up: the walk stops or climbs, it does not fall
				return worst;
			}
			Landing landing = landing(level, new AABB(at.x - 0.01, player.getY(), at.z - 0.01, at.x + 0.01, player.getY() + 1, at.z + 0.01), Set.of());
			if (!landing.water()) {
				worst = Math.max(worst, (int)Math.round(player.getY() - landing.top()));
			}
		}
		return worst;
	}

	/**
	 * Whether walking straight toward {@code target} runs into a wall: something solid at the height of the head (one
	 * above the feet) on the way there. A block at the feet alone is a step it jumps up.
	 */
	static boolean wallAhead(ClientLevel level, LocalPlayer player, Vec3 target) {
		Vec3 from = player.position();
		Vec3 flat = target.subtract(from).multiply(1, 0, 1);
		double length = flat.length();
		int head = BlockPos.containing(from.x, from.y + 0.01, from.z).getY() + 1;
		for (double along = 0.3; along < length; along += 0.25) {
			Vec3 at = from.add(flat.scale(along / length));
			BlockPos pos = BlockPos.containing(at.x, head, at.z);
			if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Where the player can stand to break {@code pos} without it giving way: room for feet and head, solid ground that
	 * does not go with the block, and the block within {@code reach} of the eyes. Nearest first (pathfinding picks the
	 * one it can get to).
	 */
	static List<BlockPos> standingSpots(ClientLevel level, LocalPlayer player, BlockPos pos, double reach) {
		Vec3 center = Vec3.atCenterOf(pos);
		double eyeHeight = player.getEyeHeight();
		double halfWidth = player.getBbWidth() / 2;
		int range = (int)Math.ceil(reach) + 1;
		List<BlockPos> spots = new ArrayList<>();
		for (BlockPos spot : BlockPos.betweenClosed(pos.offset(-range, -range - 1, -range), pos.offset(range, range, range))) {
			if (spot.equals(pos) || !Pocket.canStand(level, spot)
				|| Vec3.atBottomCenterOf(spot).add(0, eyeHeight, 0).distanceTo(center) > reach) {
				continue;
			}
			AABB box = new AABB(spot.getX() + 0.5 - halfWidth, spot.getY(), spot.getZ() + 0.5 - halfWidth, spot.getX() + 0.5 + halfWidth, spot.getY() + 1.8,
				spot.getZ() + 0.5 + halfWidth);
			if (dropIfBroken(level, box, pos) <= SAFE_DROP) {
				spots.add(spot.immutable());
			}
		}
		BlockPos feet = player.blockPosition();
		spots.sort(java.util.Comparator.comparingDouble(spot -> spot.distSqr(feet)));
		return spots.size() > 64 ? spots.subList(0, 64) : spots;
	}

	/**
	 * A spot one step from where the player stands that it can step to and stand in clear of {@code keepClear}, with that
	 * block still within {@code reach} of the eyes: room for feet and head, solid ground under it, no fluid, at most one
	 * block up (with room to jump) or {@link #SAFE_DROP} down, and a diagonal only when both sides of the corner are open.
	 * Level and straight steps first; null when there is none.
	 */
	static BlockPos stepAside(ClientLevel level, LocalPlayer player, BlockPos keepClear, double reach) {
		BlockPos feet = player.blockPosition();
		double halfWidth = player.getBbWidth() / 2;
		double eyeHeight = player.getEyeHeight();
		AABB clear = new AABB(keepClear);
		Vec3 center = Vec3.atCenterOf(keepClear);
		BlockPos best = null;
		int bestCost = Integer.MAX_VALUE;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				boolean diagonal = dx != 0 && dz != 0;
				if (diagonal && !(open(level, feet.offset(dx, 0, 0)) && open(level, feet.offset(dx, 1, 0)) && open(level, feet.offset(0, 0, dz))
					&& open(level, feet.offset(0, 1, dz)))) {
					continue;
				}
				for (int dy = 1; dy >= -SAFE_DROP; dy--) {
					BlockPos spot = feet.offset(dx, dy, dz);
					if (!Pocket.canStand(level, spot) || !dry(level, spot) || !dry(level, spot.above())) {
						continue;
					}
					if (dy == 1 && !open(level, feet.above(2))) {
						continue;
					}
					boolean way = true;
					for (int y = dy + 1; y <= 1 && way; y++) {
						// the column it steps or drops into, from its feet and head down to the spot
						way = open(level, feet.offset(dx, y, dz));
					}
					if (!way) {
						continue;
					}
					AABB box = new AABB(spot.getX() + 0.5 - halfWidth, spot.getY(), spot.getZ() + 0.5 - halfWidth, spot.getX() + 0.5 + halfWidth,
						spot.getY() + player.getBbHeight(), spot.getZ() + 0.5 + halfWidth);
					if (box.intersects(clear) || Vec3.atBottomCenterOf(spot).add(0, eyeHeight, 0).distanceTo(center) > reach) {
						continue;
					}
					int cost = Math.abs(dy) * 2 + (diagonal ? 1 : 0);
					if (cost < bestCost) {
						best = spot.immutable();
						bestCost = cost;
					}
				}
			}
		}
		return best;
	}

	/** Nothing to bump into and no fluid. */
	private static boolean open(ClientLevel level, BlockPos pos) {
		return Pocket.free(level, pos) && dry(level, pos);
	}

	private static boolean dry(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getFluidState().isEmpty();
	}

	/** What a refused break tells the agent. */
	static String standingOn(ClientLevel level, BlockPos pos, int drop) {
		return standingOn(level, pos, drop, "there is nowhere safe within reach to break it from");
	}

	/** What a refused break tells the agent, with why it could not break it from somewhere else. */
	static String standingOn(ClientLevel level, BlockPos pos, int drop, String elsewhere) {
		return "would drop " + drop + " blocks: it stands on " + BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath() + " at "
			+ pos.toShortString() + " and " + elsewhere + "; it can be reached from the side or from below";
	}

	/**
	 * The break guard: every break, whoever drives it, is refused when it would drop the player more than
	 * {@link #SAFE_DROP} blocks (tasks check first and say why; this catches the rest).
	 */
	static boolean mayBreak(BlockPos pos) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || player.getAbilities().flying || player.getAbilities().invulnerable) {
			return true;
		}
		int drop = dropIfBroken(mc.level, player, pos);
		if (drop <= SAFE_DROP) {
			return true;
		}
		if (!pos.equals(lastRefused)) {
			lastRefused = pos.immutable();
			PiAgentClient.LOG.info("pi-agent: not breaking {}: it would drop the player {} blocks", pos.toShortString(), drop);
		}
		return false;
	}

	private static BlockPos lastRefused;

	static void forget() {
		lastRefused = null;
	}

	/**
	 * Whether the game should hold the player at the edge it is walking toward, as sneaking does: on the ground, and
	 * where this tick's movement (or the next) would carry it, walls stopping it, there is more than three blocks of drop
	 * below, not water, or lava (no careful player walks into it, however shallow). Pathfinding, a straight walk, a hit's
	 * knockback: none takes it over such an edge; drops it can take (a step down, a three-block fall) and jumps are
	 * untouched (the motor skills' own jumps ask {@link #safeToJump}). Called from the movement code ({@code EdgeGuardMixin}).
	 */
	public static boolean holdAtEdge(LocalPlayer player) {
		Minecraft mc = Minecraft.getInstance();
		if (lettingGo || mc.level == null || player != mc.player || !player.onGround() || player.isInWater() || player.getAbilities().flying) {
			return false;
		}
		Vec3 motion = player.getDeltaMovement();
		if (motion.x * motion.x + motion.z * motion.z < 1.0e-6) {
			return false;
		}
		AABB box = player.getBoundingBox();
		if (overLava(mc.level, box)) {
			// already over it (knocked there): stepping on is the way off it
			return false;
		}
		for (int ticks = 1; ticks <= 2; ticks++) {
			// where the move really takes it: pressed against a wall at the edge it slides along the edge, and the ground
			// under the wall (which the bare motion would reach into) is no landing for it
			Vec3 step = Entity.collideBoundingBox(player, new Vec3(motion.x * ticks, 0, motion.z * ticks), box, mc.level, List.of());
			AABB moved = box.move(step.x, 0, step.z);
			Landing landing = landing(mc.level, moved, Set.of());
			if (!landing.water() && box.minY - landing.top() > SAFE_DROP || overLava(mc.level, moved)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The way the player pushes this tick (as {@code travel} takes it: sideways and ahead of where it looks), changed where
	 * it would carry it over the top of a ladder and down the far side. A ladder holds only what falls through its own
	 * block: stepping onto one from beside its top a player slows down at the edge, and in the air and then on the ladder
	 * pushes back against its drift until it hangs still. Called from the movement code ({@code EdgeGuardMixin}).
	 */
	public static Vec3 steer(LocalPlayer player, Vec3 input) {
		Minecraft mc = Minecraft.getInstance();
		if (lettingGo || mc.level == null || player != mc.player || player.isInWater() || player.isInLava() || player.isPassenger()
			|| player.getAbilities().flying || player.isFallFlying()) {
			return input;
		}
		Vec3 motion = player.getDeltaMovement();
		if (player.onGround() || player.onClimbable()) {
			jumping = false;
		} else if (motion.y > 0) {
			jumping = true;
		}
		Vec3 drift = new Vec3(motion.x, 0, motion.z);
		if (jumping || drift.lengthSqr() < 1.0e-6) {
			// a jump goes where it was meant to: over a ladder too
			return input;
		}
		AABB box = player.getBoundingBox();
		if (player.onGround()) {
			for (int ticks = 1; ticks <= 2; ticks++) {
				if (missesLadder(mc.level, box.move(drift.x * ticks, 0, drift.z * ticks), new Vec3(drift.x, 0, drift.z), AIR_PUSH)) {
					return input.scale(SLOW_STEP);
				}
			}
			return input;
		}
		if (!missesLadder(mc.level, box, motion, 0)) {
			return input;
		}
		// as much as a movement key changes the speed by in the air, straight against the drift (pathfinding turns the body
		// for its own steps, so which key that is depends on more than where the player looks)
		player.setDeltaMovement(motion.subtract(drift.scale(Math.min(1, AIR_PUSH / drift.length()))));
		return new Vec3(0, input.y, 0);
	}

	/**
	 * Whether the player holds on to the ladder (or vine) it hangs on instead of sliding down it, as sneaking does: while
	 * nothing moves it (Dobby, 2026-12-22: arrived at a ladder's top to put a torch up, twelve blocks down again by the
	 * time it did). Called from the movement code ({@code LadderHoldMixin}).
	 */
	public static boolean holdOn(LocalPlayer player) {
		Minecraft mc = Minecraft.getInstance();
		ActionRunner runner = PiAgentClient.runner();
		return !lettingGo && runner != null && player == mc.player && !player.onGround() && !player.isInWater() && !player.isInLava() && runner.keepsStill(mc);
	}

	/** In the air from a jump (or thrown up), not from a step off something. */
	private static boolean jumping;

	/** What a push in the air changes the speed by each tick. */
	private static final double AIR_PUSH = 0.02;
	/** The part of a full step a careful one is (sneaking pace). */
	private static final double SLOW_STEP = 0.3;
	/** How near the side of the ladder's block it may come before it counts as over it. */
	private static final double LADDER_MARGIN = 0.1;

	/** How much of the body's side counts as nothing when telling what holds it. */
	private static final double SLIVER = 0.1;

	/**
	 * Whether a body falling toward a ladder under its middle, moving like this and pushing back by {@code brake} a tick,
	 * leaves the ladder's block, on the way down to it or sliding on once it hangs there, over more than a safe drop.
	 */
	private static boolean missesLadder(ClientLevel level, AABB body, Vec3 motion, double brake) {
		// a corner of the body just over the ladder's plate, or over what is beyond it, is not standing on it: it slips off
		AABB box = body.inflate(-SLIVER, 0, -SLIVER);
		Landing under = landing(level, box, Set.of());
		if (!under.ladder() || body.minY - under.top() > SAFE_DROP) {
			return false;
		}
		int cellX = (int)Math.floor((box.minX + box.maxX) / 2);
		int cellZ = (int)Math.floor((box.minZ + box.maxZ) / 2);
		Vec3 side = new Vec3(motion.x, 0, motion.z);
		AABB at = box;
		for (int tick = 0; tick < 40 && side.lengthSqr() > 1.0e-6; tick++) {
			double speed = side.length();
			side = speed <= brake ? Vec3.ZERO : side.scale((speed - brake) / speed);
			at = at.move(side);
			side = side.scale(0.91);
			double x = (at.minX + at.maxX) / 2 + Math.signum(motion.x) * LADDER_MARGIN;
			double z = (at.minZ + at.maxZ) / 2 + Math.signum(motion.z) * LADDER_MARGIN;
			if ((int)Math.floor(x) != cellX || (int)Math.floor(z) != cellZ) {
				double halfX = (at.maxX - at.minX) / 2;
				double halfZ = (at.maxZ - at.minZ) / 2;
				Landing beyond = landing(level, new AABB(x - halfX, box.minY, z - halfZ, x + halfX, box.maxY, z + halfZ), Set.of());
				return !beyond.water() && box.minY - beyond.top() > SAFE_DROP;
			}
		}
		return false;
	}

	/**
	 * Whether a fall from this box would end in lava: under its footprint, within {@link #SAFE_DROP} + 1 blocks, the
	 * highest thing below is lava rather than ground or water to stand or swim on.
	 */
	public static boolean overLava(ClientLevel level, AABB box) {
		int fromY = (int)Math.floor(box.minY - 1.0e-4);
		double lavaTop = Double.NEGATIVE_INFINITY;
		double groundTop = Double.NEGATIVE_INFINITY;
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int x = (int)Math.floor(box.minX); x <= (int)Math.floor(box.maxX - 1.0e-7); x++) {
			for (int z = (int)Math.floor(box.minZ); z <= (int)Math.floor(box.maxZ - 1.0e-7); z++) {
				for (int y = fromY; y >= fromY - SAFE_DROP; y--) {
					at.set(x, y, z);
					BlockState state = level.getBlockState(at);
					if (state.getFluidState().is(FluidTags.LAVA)) {
						lavaTop = Math.max(lavaTop, y + state.getFluidState().getHeight(level, at));
						break;
					}
					VoxelShape shape = state.getCollisionShape(level, at);
					if (!state.getFluidState().isEmpty() || !shape.isEmpty()) {
						groundTop = Math.max(groundTop, shape.isEmpty() ? y + state.getFluidState().getHeight(level, at) : y + shape.max(Direction.Axis.Y));
						break;
					}
				}
			}
		}
		return lavaTop > Double.NEGATIVE_INFINITY && lavaTop > groundTop;
	}

	/**
	 * Whether a jump now, heading toward {@code toward}, comes down within {@link #SAFE_DROP} blocks of where it took off.
	 * Off the ground nothing holds the player at an edge, so a jump made there (bumping into a wall while held at the edge
	 * of a drop, with the push toward the drop still in it) carries it over. Where a jump can carry it: what it is moving
	 * at now as the air slows it, a sprint jump's push, and a block toward where it is headed. A column it cannot enter at
	 * its feet (a wall, a step up) stops it or is landed on; any other with no ground or water within three blocks below
	 * makes the jump unsafe.
	 */
	static boolean safeToJump(ClientLevel level, LocalPlayer player, Vec3 toward) {
		if (!player.onGround() || player.isInWater() || player.getAbilities().flying) {
			return true;
		}
		Vec3 motion = player.getDeltaMovement().multiply(1, 0, 1);
		if (player.isSprinting()) {
			float yaw = player.getYRot() * Mth.DEG_TO_RAD;
			motion = motion.add(-Mth.sin(yaw) * 0.2, 0, Mth.cos(yaw) * 0.2);
		}
		Vec3 drift = motion.scale(AIR_DRIFT_TICKS);
		Vec3 ahead = toward.multiply(1, 0, 1);
		ahead = ahead.lengthSqr() < 1.0e-6 ? Vec3.ZERO : ahead.normalize();
		AABB reach = player.getBoundingBox().expandTowards(drift.x, 0, drift.z).expandTowards(ahead.x, 0, ahead.z);
		double feet = player.getY();
		int feetY = (int)Math.floor(feet + 0.01);
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int x = (int)Math.floor(reach.minX); x <= (int)Math.floor(reach.maxX - 1.0e-7); x++) {
			for (int z = (int)Math.floor(reach.minZ); z <= (int)Math.floor(reach.maxZ - 1.0e-7); z++) {
				at.set(x, feetY, z);
				if (!level.getBlockState(at).getCollisionShape(level, at).isEmpty()) {
					continue;
				}
				Landing landing = landing(level, new AABB(x + 0.5 - 0.01, feet, z + 0.5 - 0.01, x + 0.5 + 0.01, feet + 1, z + 0.5 + 0.01), Set.of());
				if (!landing.water() && feet - landing.top() > SAFE_DROP) {
					return false;
				}
			}
		}
		return true;
	}

	/** Ticks of a jump's sideways drift counted: the air slows it by 9% a tick and it is back at take-off height in about twelve. */
	private static final double AIR_DRIFT_TICKS = 8;

	/**
	 * The highest landing under the box's footprint, skipping {@code gone}; a long way down when there is none. Only what
	 * is really under the box holds it: a ladder, a trapdoor or a pane beside the feet is a thin plate at one side of its
	 * block (Dobby, 2026-12-22: the foothold dug from under its feet for the ladder beside it, fifteen blocks down).
	 */
	private static Landing landing(ClientLevel level, AABB box, Set<BlockPos> gone) {
		int fromY = (int)Math.floor(box.minY - 1.0e-4);
		Landing best = new Landing(box.minY - SEARCH, false, false);
		int middleX = (int)Math.floor((box.minX + box.maxX) / 2);
		int middleZ = (int)Math.floor((box.minZ + box.maxZ) / 2);
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int x = (int)Math.floor(box.minX); x <= (int)Math.floor(box.maxX - 1.0e-7); x++) {
			for (int z = (int)Math.floor(box.minZ); z <= (int)Math.floor(box.maxZ - 1.0e-7); z++) {
				for (int y = fromY; y > fromY - SEARCH; y--) {
					at.set(x, y, z);
					if (gone.contains(at)) {
						continue;
					}
					BlockState state = level.getBlockState(at);
					if (state.getFluidState().is(FluidTags.WATER)) {
						Landing water = new Landing(y + state.getFluidState().getHeight(level, at), true, false);
						best = water.top() > best.top() ? water : best;
						break;
					}
					double top = topUnder(state.getCollisionShape(level, at), at, box);
					// falling down through a ladder's cell, it is held by the ladder
					boolean ladder = x == middleX && z == middleZ && top < y + 1.0 && state.is(BlockTags.CLIMBABLE);
					if (ladder) {
						top = y + 1.0;
					}
					if (top > Double.NEGATIVE_INFINITY) {
						top = Math.min(box.minY, top);
						// solid ground beats water or a ladder at the same height
						best = top > best.top() || (top == best.top() && !ladder && (best.water() || best.ladder())) ? new Landing(top, false, ladder) : best;
						break;
					}
				}
			}
		}
		return best;
	}

	/** The top of the parts of a block's shape that are under the box; negative infinity when none is. */
	private static double topUnder(VoxelShape shape, BlockPos at, AABB box) {
		double[] top = {Double.NEGATIVE_INFINITY};
		if (!shape.isEmpty()) {
			shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) -> {
				if (at.getX() + maxX > box.minX + 1.0e-7 && at.getX() + minX < box.maxX - 1.0e-7 && at.getZ() + maxZ > box.minZ + 1.0e-7
					&& at.getZ() + minZ < box.maxZ - 1.0e-7) {
					top[0] = Math.max(top[0], at.getY() + maxY);
				}
			});
		}
		return top[0];
	}
}
