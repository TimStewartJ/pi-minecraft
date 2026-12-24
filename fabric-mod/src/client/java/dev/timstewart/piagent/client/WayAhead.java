package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.Locale;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Where a walk that did not get there stopped, for its result: the position, how far it is from where the walk started
 * and from the goal, and what is in the way on the straight line toward the goal as far as a player would look (a wall,
 * a drop, lava, the goal far up or down). Facts only; what to do about them is the agent's call.
 */
final class WayAhead {
	/** Blocks looked ahead toward the goal. */
	private static final int LOOK = 6;
	/** Deepest drop measured; deeper ones are "more than" this. */
	private static final int DEEPEST = 24;

	private WayAhead() {
	}

	/** {@code position}, {@code distanceMoved}, {@code distanceLeft} and, when it can tell, {@code inTheWay}. */
	static JsonObject progress(ClientLevel level, LocalPlayer player, Vec3 start, Vec3 goal) {
		JsonObject json = new JsonObject();
		json.add("position", ActionRunner.vec(player.position()));
		json.addProperty("distanceMoved", Math.round(player.position().distanceTo(start) * 10) / 10.0);
		json.addProperty("distanceLeft", Math.round(player.position().distanceTo(goal) * 10) / 10.0);
		String blocked = inTheWay(level, player, goal);
		if (blocked != null) {
			json.addProperty("inTheWay", blocked);
		}
		return json;
	}

	/** "stopped at 12 64 -3, 18 blocks from where it started and 12 from the goal; toward the goal: stone in the way at 13 64 -3". */
	static String describe(JsonObject progress) {
		JsonObject at = progress.getAsJsonObject("position");
		String text = String.format(Locale.ROOT, "stopped at %d %d %d, %.0f blocks from where it started and %.0f from the goal",
			Mth.floor(at.get("x").getAsDouble()), Mth.floor(at.get("y").getAsDouble()), Mth.floor(at.get("z").getAsDouble()),
			progress.get("distanceMoved").getAsDouble(), progress.get("distanceLeft").getAsDouble());
		return progress.has("inTheWay") ? text + "; toward the goal: " + progress.get("inTheWay").getAsString() : text;
	}

	/** What stops a walk along the straight line from the player toward {@code goal}; null when that way looks walkable. */
	static String inTheWay(ClientLevel level, LocalPlayer player, Vec3 goal) {
		Vec3 from = player.position();
		Vec3 flat = new Vec3(goal.x - from.x, 0, goal.z - from.z);
		double length = flat.length();
		int y = Mth.floor(from.y + 0.01);
		if (length >= 1) {
			Vec3 dir = flat.scale(1 / length);
			int lastX = player.blockPosition().getX();
			int lastZ = player.blockPosition().getZ();
			for (double step = 0.5; step <= Math.min(LOOK, length + 0.5); step += 0.5) {
				Vec3 at = from.add(dir.scale(step));
				BlockPos feet = BlockPos.containing(at.x, y, at.z);
				if (feet.getX() == lastX && feet.getZ() == lastZ) {
					continue;
				}
				lastX = feet.getX();
				lastZ = feet.getZ();
				for (BlockPos pos : new BlockPos[] {feet, feet.above()}) {
					String hazard = hazard(level, pos);
					if (hazard != null) {
						return hazard + " at " + where(pos);
					}
				}
				if (solid(level, feet)) {
					if (!solid(level, feet.above()) && !solid(level, feet.above(2)) && !solid(level, player.blockPosition().above(2))) {
						// a step up
						y++;
						continue;
					}
					return name(level, feet) + " in the way at " + where(feet) + " (" + height(level, player, feet) + yours(level, feet) + lowerBeside(level, player, feet, dir) + ")";
				}
				if (solid(level, feet.above())) {
					return name(level, feet.above()) + " at head height at " + where(feet.above()) + (Changes.placedByBot(level, feet.above()) ? " (placed by you)" : "");
				}
				int drop = 0;
				BlockPos below = feet.below();
				while (drop <= DEEPEST && !solid(level, below) && level.getBlockState(below).getFluidState().isEmpty()) {
					drop++;
					below = below.below();
				}
				String hazard = hazard(level, below);
				if (hazard != null) {
					return hazard + (drop > 0 ? " " + drop + " blocks down" : "") + " at " + where(below);
				}
				if (drop > Footing.SAFE_DROP) {
					return (drop > DEEPEST ? "a drop of more than " + DEEPEST + " blocks" : "a " + drop + "-block drop") + " at " + where(feet);
				}
				y -= drop;
			}
		}
		if (length < LOOK) {
			double rise = goal.y - from.y;
			if (rise > 1.5) {
				return "the goal is " + Math.round(rise) + " blocks up";
			}
			if (rise < -Footing.SAFE_DROP - 0.5) {
				return "the goal is " + Math.round(-rise) + " blocks down";
			}
		}
		return null;
	}

	private static boolean solid(ClientLevel level, BlockPos pos) {
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	/** Deepest look for ground under a goal with nothing to stand on. */
	private static final int GROUND_LOOK = 24;

	/**
	 * What keeps a body from standing in the goal spot itself, for a walk to that exact spot: "; the goal spot: ..."
	 * (solid, something at head height, nothing to stand on), or "" when it is a spot to stand in.
	 */
	static String goalSpot(ClientLevel level, BlockPos goal) {
		if (!Loaded.at(level, goal)) {
			return "";
		}
		if (solid(level, goal)) {
			BlockPos top = goal.above();
			return "; the goal spot: " + mine(level, goal) + " at " + where(goal) + " fills it"
				+ (!solid(level, top) && !solid(level, top.above()) ? " (standing on it is " + where(top) + ")" : "");
		}
		if (solid(level, goal.above())) {
			return "; the goal spot: " + mine(level, goal.above()) + " at head height, at " + where(goal.above());
		}
		if (!level.getBlockState(goal).getFluidState().isEmpty()) {
			return "";
		}
		int depth = 1;
		BlockPos below = goal.below();
		while (depth <= GROUND_LOOK && !solid(level, below) && level.getBlockState(below).getFluidState().isEmpty()) {
			depth++;
			below = below.below();
		}
		if (depth == 1) {
			return "";
		}
		String under = depth > GROUND_LOOK ? "no ground within " + GROUND_LOOK + " blocks under it"
			: (solid(level, below) ? mine(level, below) : name(level, below)) + " " + depth + " blocks under it, at " + where(below);
		return "; the goal spot: nothing to stand on (" + under + ")";
	}

	/** Blocks searched for a nearer spot when there is no walkable path, and how far from the feet. */
	private static final int NEAR_CELLS = 6000;
	private static final int NEAR_RADIUS = 24;
	private static final int NEAR_HEIGHT = 12;

	/**
	 * The spot nearest {@code goal} that the player can walk to from where it stands (level steps, a step up with room
	 * over its head, a drop of up to {@link Footing#SAFE_DROP}, through a door or gate that opens by hand, never to stop in
	 * one; nothing broken or placed), when it is at least a block nearer than where it stands; else null.
	 */
	static BlockPos nearestWalkable(ClientLevel level, LocalPlayer player, BlockPos goal) {
		BlockPos start = player.blockPosition();
		Vec3 target = Vec3.atBottomCenterOf(goal);
		double here = Vec3.atBottomCenterOf(start).distanceTo(target);
		java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
		java.util.Set<BlockPos> seen = new java.util.HashSet<>();
		open.add(start);
		seen.add(start);
		BlockPos best = null;
		double bestDistance = here - 1;
		while (!open.isEmpty() && seen.size() < NEAR_CELLS) {
			BlockPos at = open.poll();
			for (net.minecraft.core.Direction side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
				BlockPos beside = at.relative(side);
				boolean doorway = Loaded.at(level, beside) && Doors.through(level, beside, side);
				if (!doorway && Doors.opensByHand(level.getBlockState(at)) && !Doors.through(level, at, side)) {
					continue;
				}
				BlockPos next = doorway ? beside : step(level, at, beside);
				if (next == null || Math.abs(next.getX() - start.getX()) > NEAR_RADIUS || Math.abs(next.getZ() - start.getZ()) > NEAR_RADIUS
					|| Math.abs(next.getY() - start.getY()) > NEAR_HEIGHT || !seen.add(next)) {
					continue;
				}
				open.add(next);
				if (Doors.opensByHand(level.getBlockState(next))) {
					continue;
				}
				double distance = Vec3.atBottomCenterOf(next).distanceTo(target);
				if (distance <= bestDistance) {
					best = next;
					bestDistance = distance - 1e-6;
				}
			}
		}
		return best;
	}

	/** Where a walking step from {@code from} toward the column {@code side} lands: level, one up or down a safe drop; null if none. */
	static BlockPos step(ClientLevel level, BlockPos from, BlockPos side) {
		if (!Loaded.at(level, side)) {
			return null;
		}
		if (standable(level, side)) {
			return side;
		}
		if (solid(level, side) && !solid(level, from.above(2)) && standable(level, side.above())) {
			return side.above();
		}
		if (solid(level, side) || solid(level, side.above()) || !level.getBlockState(side).getFluidState().isEmpty()) {
			return null;
		}
		for (int down = 1; down <= Footing.SAFE_DROP; down++) {
			BlockPos landing = side.below(down);
			if (standable(level, landing)) {
				return landing;
			}
			if (solid(level, landing) || !level.getBlockState(landing).getFluidState().isEmpty()) {
				return null;
			}
		}
		return null;
	}

	/** Room for feet and head, out of any fluid, on a full-height floor that does not hurt. */
	static boolean standable(ClientLevel level, BlockPos feet) {
		if (solid(level, feet) || solid(level, feet.above()) || !level.getBlockState(feet).getFluidState().isEmpty()
			|| !level.getBlockState(feet.above()).getFluidState().isEmpty() || hazard(level, feet) != null) {
			return false;
		}
		BlockPos floor = feet.below();
		net.minecraft.world.phys.shapes.VoxelShape shape = level.getBlockState(floor).getCollisionShape(level, floor);
		return !shape.isEmpty() && shape.max(net.minecraft.core.Direction.Axis.Y) <= 1.0 && hazard(level, floor) == null;
	}

	/** A block's name, and that the bot put it there itself when it did (its own scaffolding, a step it left). */
	private static String mine(ClientLevel level, BlockPos pos) {
		return name(level, pos) + (Changes.placedByBot(level, pos) ? " (placed by you)" : "");
	}

	/** Tallest wall measured; taller ones are "or more". */
	private static final int TALLEST = 8;
	/** Columns looked at either side of where the way meets a wall, for a lower place in it. */
	private static final int ALONG = 3;

	/** Solid blocks standing one on another from {@code base} up, at most {@link #TALLEST}. */
	private static int columnHeight(ClientLevel level, BlockPos base) {
		int high = 0;
		while (high < TALLEST && solid(level, base.above(high))) {
			high++;
		}
		return high;
	}

	/** "4 blocks high"; for one block, what leaves no room to jump onto it. */
	private static String height(ClientLevel level, LocalPlayer player, BlockPos feet) {
		int high = columnHeight(level, feet);
		if (high == 1) {
			BlockPos low = solid(level, feet.above(2)) ? feet.above(2) : player.blockPosition().above(2);
			return "1 block high, with " + name(level, low) + " at " + where(low) + " leaving no room to jump up";
		}
		return high >= TALLEST ? TALLEST + " or more blocks high" : high + " blocks high";
	}

	/** "; 1 high 2 blocks to the north, at 10 64 -5": the nearest lower place in the wall either side of the way; "" if none. */
	private static String lowerBeside(ClientLevel level, LocalPlayer player, BlockPos feet, Vec3 dir) {
		int here = columnHeight(level, feet);
		for (int k = 1; k <= ALONG; k++) {
			for (int side : new int[] {1, -1}) {
				BlockPos at = feet.offset((int)Math.round(-dir.z * k * side), 0, (int)Math.round(dir.x * k * side));
				int high = columnHeight(level, at);
				if (high >= here) {
					continue;
				}
				String way = k + (k == 1 ? " block" : " blocks") + " to the " + compass(at.getX() - feet.getX(), at.getZ() - feet.getZ()) + ", at " + where(at);
				return high == 0 ? "; a gap in it " + way : "; " + high + " high " + way;
			}
		}
		return "";
	}

	/** ", placed by you": the bot put some of the column in the way there itself (its own scaffolding, steps it left). */
	private static String yours(ClientLevel level, BlockPos base) {
		int own = 0;
		int high = columnHeight(level, base);
		for (int up = 0; up < high; up++) {
			if (Changes.placedByBot(level, base.above(up))) {
				own++;
			}
		}
		return own == 0 ? "" : own == high ? ", placed by you" : ", " + own + " of them placed by you";
	}

	private static String compass(int dx, int dz) {
		String ns = dz < 0 ? "north" : dz > 0 ? "south" : "";
		String ew = dx > 0 ? "east" : dx < 0 ? "west" : "";
		return ns.isEmpty() || ew.isEmpty() ? ns + ew : ns + "-" + ew;
	}

	private static String hazard(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (state.getFluidState().is(FluidTags.LAVA)) {
			return "lava";
		}
		String id = name(level, pos);
		return id.equals("fire") || id.equals("soul_fire") || id.equals("magma_block") || id.equals("powder_snow") ? id.replace('_', ' ') : null;
	}

	private static String name(ClientLevel level, BlockPos pos) {
		return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath();
	}

	private static String where(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}
}
