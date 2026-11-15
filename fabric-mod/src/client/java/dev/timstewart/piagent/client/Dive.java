package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Getting to a spot under water for move_to (a lake or sea bed, a sunken ship or room, something lying on the bottom),
 * as a player does: walk to open water over it, or, digging allowed, onto the ice (or whatever lid) over it and break a
 * hole; go in and swim down to it the way the water goes, sneaking to sink and jumping to rise. Started with the head
 * under water and a goal out of it, it first swims up to the nearest air the way the water goes, then the walk takes
 * over. Pathfinding (Baritone) only swims along the top of water, so neither is a path it finds. How long the air lasts
 * is a fact for the result; when to come up is the agent's call (the guardian's air escape still stands). Client thread.
 */
final class Dive {
	enum Status { RUNNING, ARRIVED, SURFACED, FAILED }

	private enum Phase { PLAN, WALK, OPEN, IN, SWIM, SURFACE }

	/** How far (blocks across, either way) from the goal open water or a lid to break is looked for, and how deep. */
	private static final int RADIUS = 24;
	private static final int DEPTH = 64;
	private static final int NODES = 40_000;
	private static final int ENTRY_NODES = 150_000;
	/** A lid is broken rather than swimming further under it to open water only when that saves more than this many cells. */
	private static final int LID_SAVES = 4;
	private static final int OPEN_TICKS = 300;
	private static final int IN_TICKS = 80;
	private static final int SURFACE_TICKS = 300;
	/** Dry ground this near (blocks across) when it comes up is climbed out on to. */
	private static final int CLIMB_RADIUS = 3;
	/** No real movement swimming for this long: stuck. */
	private static final int STUCK_TICKS = 80;
	/** At the goal afloat, not getting any lower for this long: there. */
	private static final int SETTLE_TICKS = 20;

	private final ActionRunner runner;
	private final BlockPos target;
	private final double range;
	private final boolean dig;
	private final BlockPos stand;
	private Phase phase;
	private int phaseTicks;
	/** Where it goes in: open water (a cell with air over it), or the lid it breaks (null when neither). */
	private BlockPos entry;
	private BlockPos lid;
	private boolean lidDigging;
	/** What the lid it broke was (null: none broken), and whether it turned to water. */
	private String broken;
	private boolean brokenMelts;
	private List<BlockPos> route;
	/** Up at the top: climbing out on to dry ground right by it (the route then the way there). */
	private boolean climbed;
	private Vec3 progressAt;
	private int stillTicks;
	private String failure;
	private JsonObject arrival;

	private Dive(ActionRunner runner, BlockPos target, double range, boolean dig, Phase phase, ClientLevel level) {
		this.runner = runner;
		this.target = target;
		this.range = range;
		this.dig = dig;
		this.stand = standCell(level, target);
		this.phase = phase;
	}

	/** A dive to a goal under water. */
	static Dive down(ActionRunner runner, ClientLevel level, BlockPos target, double range, boolean dig) {
		return new Dive(runner, target, range, dig, Phase.PLAN, level);
	}

	/** Up to the nearest air from under water, before walking to a goal out of it. */
	static Dive up(ActionRunner runner, ClientLevel level, BlockPos target) {
		return new Dive(runner, target, 0, false, Phase.SURFACE, level);
	}

	/**
	 * Whether a goal is under water where walking cannot get: the cell the body would be in (the goal's own, or the one
	 * over it when the goal is solid, the bed) is water with water or something solid over it, and so is every cell up
	 * from there within the goal's range (a goal just under the top is reached floating on it).
	 */
	static boolean underWater(ClientLevel level, BlockPos target, double range) {
		BlockPos cell = standCell(level, target);
		for (int up = 0; up <= Math.max(0, (int)Math.floor(range)); up++) {
			if (!submerged(level, cell.above(up))) {
				return false;
			}
		}
		return true;
	}

	/** The cell the body would be in for a goal: the goal's own, or the one over it when the goal is solid. */
	private static BlockPos standCell(ClientLevel level, BlockPos target) {
		return passable(level, target) ? target : target.above();
	}

	/** Water the body can be in with no air at the top of the cell: water or something solid over it. */
	private static boolean submerged(ClientLevel level, BlockPos pos) {
		return water(level, pos) && passable(level, pos) && (water(level, pos.above()) || !passable(level, pos.above()));
	}

	private static boolean water(ClientLevel level, BlockPos pos) {
		return level.getFluidState(pos).is(FluidTags.WATER);
	}

	/** Nothing solid in the cell, and no lava or fire. */
	private static boolean passable(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getCollisionShape(level, pos).isEmpty() && !state.getFluidState().is(FluidTags.LAVA) && !(state.getBlock() instanceof BaseFireBlock);
	}

	/** Open air: nothing solid and no fluid. */
	private static boolean air(ClientLevel level, BlockPos pos) {
		return passable(level, pos) && level.getFluidState(pos).isEmpty();
	}

	/** Whether the feet in this cell are at the goal: within its range of it, or (range under one) in the very cell. */
	private boolean inGoal(BlockPos feet) {
		return range < 1 ? feet.equals(stand) : feet.distSqr(target) <= range * range;
	}

	Status tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		ClientLevel level = mc.level;
		return switch (phase) {
			case PLAN -> plan(mc, player, level);
			case WALK -> walk(mc, player);
			case OPEN -> open(mc, player, level);
			case IN -> in(mc, player);
			case SWIM -> swim(mc, player, level);
			case SURFACE -> surface(mc, player, level);
		};
	}

	private Status plan(Minecraft mc, LocalPlayer player, ClientLevel level) {
		if (player.isInWater()) {
			route = route(level, feet(player));
			if (route != null) {
				return next(Phase.SWIM);
			}
		}
		findEntry(level);
		Navigator nav = runner.navigator();
		String at = at(stand);
		if (entry == null && lid == null) {
			return fail("the goal is under water, with no open water to go in at within " + RADIUS + " blocks of it and nothing over the water there it could break through");
		}
		if (entry == null && !dig) {
			return fail("the goal is under water; no open water to go in at within " + RADIUS + " blocks of it, " + name(level.getBlockState(lid)) + " over the water at "
				+ at(lid) + " (dig: true breaks through it)");
		}
		if (nav == null) {
			return fail("getting to the water over " + at + " needs pathfinding (Baritone), which is not installed");
		}
		if (entry != null) {
			lid = null;
			nav.goTo(entry, 0);
		} else {
			nav.goTo(lid.above(), 0);
		}
		return next(Phase.WALK);
	}

	/**
	 * Where to go in: the nearest open water (a water cell with air over it) the body can swim to the goal from, or a lid
	 * over the water to break (one block, breakable and not protected, air over it) when that saves more than
	 * {@link #LID_SAVES} cells of swimming. Ice is the lid of choice: broken over water it turns to water, so the hole
	 * can be climbed out of again; any other lid leaves the water's top more than a block below the rim, and is taken only
	 * when there is neither open water nor ice.
	 */
	private void findEntry(ClientLevel level) {
		Map<BlockPos, Integer> distance = new HashMap<>();
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		distance.put(stand, 0);
		queue.add(stand);
		int entryDistance = -1;
		int iceDistance = -1;
		BlockPos ice = null;
		BlockPos other = null;
		while (!queue.isEmpty() && distance.size() < ENTRY_NODES) {
			BlockPos at = queue.poll();
			int d = distance.get(at);
			if (entryDistance >= 0 && d > entryDistance + LID_SAVES || iceDistance >= 0 && d > iceDistance + LID_SAVES) {
				break;
			}
			BlockPos over = at.above();
			if (entryDistance < 0 && air(level, over)) {
				entry = at;
				entryDistance = d;
			} else if (breakable(level, over) && air(level, over.above())) {
				if (ice == null && level.getBlockState(over).getBlock() instanceof IceBlock) {
					ice = over;
					iceDistance = d;
				} else if (other == null) {
					other = over;
				}
			}
			for (Direction direction : new Direction[] {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN}) {
				BlockPos next = at.relative(direction);
				if (distance.containsKey(next) || Math.abs(next.getX() - stand.getX()) > RADIUS || Math.abs(next.getZ() - stand.getZ()) > RADIUS
					|| Math.abs(next.getY() - stand.getY()) > DEPTH || !water(level, next) || !passable(level, next)) {
					continue;
				}
				distance.put(next, d + 1);
				queue.add(next);
			}
		}
		if (ice != null && (entry == null || entryDistance > iceDistance + LID_SAVES)) {
			entry = null;
			lid = ice;
		} else if (entry == null) {
			lid = other;
		}
	}

	/** A block in the way that the body could break: solid, not unbreakable, not in a protected area. */
	private static boolean breakable(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return !state.getCollisionShape(level, pos).isEmpty() && state.getDestroySpeed(level, pos) >= 0 && state.getFluidState().isEmpty() && Areas.protecting(pos) == null;
	}

	private Status walk(Minecraft mc, LocalPlayer player) {
		Navigator.State state = runner.navigator().poll();
		if (state.phase() == Navigator.Phase.FAILED) {
			return fail("could not get " + (lid != null ? "onto the " + name(mc.level.getBlockState(lid)) + " over the water at " + at(lid) : "to the open water at " + at(entry))
				+ " to go in: " + state.message());
		}
		if (state.phase() != Navigator.Phase.DONE) {
			return Status.RUNNING;
		}
		return next(lid != null ? Phase.OPEN : Phase.IN);
	}

	/** Breaks the lid it stands on, looking at it, with the best tool carried; it drops into the water. */
	private Status open(Minecraft mc, LocalPlayer player, ClientLevel level) {
		BlockState state = level.getBlockState(lid);
		if (state.getCollisionShape(level, lid).isEmpty()) {
			lidDigging = false;
			return next(Phase.IN);
		}
		if (phaseTicks > OPEN_TICKS) {
			mc.gameMode.stopDestroyBlock();
			lidDigging = false;
			return fail("did not get through the " + name(state) + " at " + at(lid) + " in " + OPEN_TICKS / 20 + " s");
		}
		if (!Reach.inReach(player, lid)) {
			return fail("the " + name(state) + " at " + at(lid) + " is out of reach from " + at(player.blockPosition()));
		}
		ActionRunner.releaseMovement(mc);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(lid));
		if (!lidDigging) {
			int tool = Inventories.bestTool(player, state);
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			}
			broken = name(state);
			brokenMelts = state.getBlock() instanceof IceBlock;
			mc.gameMode.startDestroyBlock(lid, Direction.UP);
			lidDigging = true;
		} else {
			mc.gameMode.continueDestroyBlock(lid, Direction.UP);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		return Status.RUNNING;
	}

	/** Into the water: a step toward the middle of the open water or the hole (water breaks the drop, so no edge holds it). */
	private Status in(Minecraft mc, LocalPlayer player) {
		if (player.isInWater()) {
			ActionRunner.releaseMovement(mc);
			Footing.letGo(false);
			route = route(mc.level, feet(player));
			return route == null ? fail("no way through the water from " + at(feet(player)) + " to " + at(stand)) : next(Phase.SWIM);
		}
		if (phaseTicks > IN_TICKS) {
			Footing.letGo(false);
			return fail("did not get into the water at " + at(lid != null ? lid : entry) + " (stopped at " + at(player.blockPosition()) + ")");
		}
		BlockPos hole = lid != null ? lid : entry;
		Footing.letGo(true);
		ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(hole), 0.1);
		return Status.RUNNING;
	}

	private Status swim(Minecraft mc, LocalPlayer player, ClientLevel level) {
		BlockPos feet = feet(player);
		// in range but afloat: on down to the cell itself (a spot on the bottom is somewhere to stand), unless that gets nowhere
		if (feet.equals(stand) || inGoal(feet) && (player.onGround() || stillTicks > SETTLE_TICKS)) {
			release(mc);
			arrival = report(level, player);
			return Status.ARRIVED;
		}
		if (route == null || phaseTicks % 10 == 0) {
			List<BlockPos> again = route(level, feet);
			if (again == null && route == null) {
				release(mc);
				return fail("no way through the water from " + at(feet) + " to " + at(stand));
			}
			if (again != null) {
				route = again;
			}
		}
		if (progressAt == null || player.position().distanceTo(progressAt) > 0.3) {
			progressAt = player.position();
			stillTicks = 0;
		} else if (++stillTicks > STUCK_TICKS) {
			release(mc);
			return fail("stuck at " + at(feet) + " swimming toward " + at(stand));
		}
		steer(mc, player, waypoint(player, route));
		return Status.RUNNING;
	}

	/**
	 * Up the way the water goes to the nearest air, afloat at the top, and out on to dry ground when there is some right
	 * by it (a hole in ice it came down through: the climb out of a pool's top, which pathfinding does not take); then the
	 * walk takes over.
	 */
	private Status surface(Minecraft mc, LocalPlayer player, ClientLevel level) {
		BlockPos feet = feet(player);
		boolean afloat = !player.isUnderWater() && (!water(level, feet) || !water(level, feet.above()));
		if (phaseTicks > SURFACE_TICKS || climbed && player.onGround() && !player.isInWater()) {
			release(mc);
			return Status.SURFACED;
		}
		if (afloat || climbed) {
			if (!climbed) {
				climbed = true;
				route = Guardian.escapeRoute(level, player, CLIMB_RADIUS);
			}
			if (route == null || route.size() < 2) {
				release(mc);
				return Status.SURFACED;
			}
			BlockPos next = waypoint(player, route);
			Vec3 to = Vec3.atBottomCenterOf(next);
			float yaw = (float)(Mth.atan2(to.z - player.getZ(), to.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
			player.setYRot(yaw);
			player.setYHeadRot(yaw);
			player.setXRot(0);
			mc.options.keyShift.setDown(false);
			mc.options.keyUp.setDown(true);
			mc.options.keyJump.setDown(player.isInWater() || player.horizontalCollision && player.onGround());
			return Status.RUNNING;
		}
		if (!player.isUnderWater()) {
			// head out, the body still down in the water: up on to the top
			mc.options.keyUp.setDown(false);
			mc.options.keyShift.setDown(false);
			mc.options.keyJump.setDown(true);
			return Status.RUNNING;
		}
		if (route == null || phaseTicks % 5 == 0) {
			route = Guardian.airRoute(level, player);
		}
		if (route == null) {
			release(mc);
			return Status.SURFACED;
		}
		// the route is the head's: the feet follow a cell lower
		List<BlockPos> feetRoute = new ArrayList<>();
		for (BlockPos head : route) {
			feetRoute.add(head.below());
		}
		steer(mc, player, waypoint(player, feetRoute));
		return Status.RUNNING;
	}

	/** The cell to head for: the one after the route's cell nearest the feet. */
	private static BlockPos waypoint(LocalPlayer player, List<BlockPos> route) {
		BlockPos feet = feet(player);
		int nearest = 0;
		for (int i = 1; i < route.size(); i++) {
			if (route.get(i).distSqr(feet) <= route.get(nearest).distSqr(feet)) {
				nearest = i;
			}
		}
		return route.get(Math.min(nearest + 1, route.size() - 1));
	}

	/** Toward the bottom middle of a cell: forward across, sneaking to go down, jumping to go up, as a player swims. */
	private static void steer(Minecraft mc, LocalPlayer player, BlockPos next) {
		Vec3 to = Vec3.atBottomCenterOf(next);
		double dx = to.x - player.getX();
		double dz = to.z - player.getZ();
		double across = Math.sqrt(dx * dx + dz * dz);
		double dy = to.y - player.getY();
		if (across > 0.15) {
			float yaw = (float)(Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
			player.setYRot(yaw);
			player.setYHeadRot(yaw);
		}
		player.setXRot((float)Mth.clamp(-Mth.atan2(dy, Math.max(across, 0.01)) * Mth.RAD_TO_DEG, -60, 60));
		mc.options.keyUp.setDown(across > 0.15);
		// up a ledge in the way on the bottom, or rising to a cell above
		mc.options.keyJump.setDown(dy > 0.05 || (player.horizontalCollision && across > 0.15));
		mc.options.keyShift.setDown(dy < -0.3 && !player.onGround());
		mc.options.keySprint.setDown(false);
	}

	/**
	 * The way through the water from the feet's cell to a cell at the goal, cell by cell: each a cell the body fits in
	 * (nothing solid there or over it), water, or the open air over the water where the way starts.
	 */
	private List<BlockPos> route(ClientLevel level, BlockPos start) {
		List<BlockPos> exact = route(level, start, true);
		return exact != null ? exact : route(level, start, false);
	}

	private record Node(BlockPos pos, int f) {
	}

	/** The way to the goal's own cell ({@code exact}), or to any cell at the goal: the shortest, searched toward the goal. */
	private List<BlockPos> route(ClientLevel level, BlockPos start, boolean exact) {
		Map<BlockPos, BlockPos> from = new HashMap<>();
		Map<BlockPos, Integer> cost = new HashMap<>();
		java.util.PriorityQueue<Node> queue = new java.util.PriorityQueue<>(java.util.Comparator.comparingInt(Node::f));
		from.put(start, start);
		cost.put(start, 0);
		queue.add(new Node(start, start.distManhattan(stand)));
		java.util.Set<BlockPos> done = new java.util.HashSet<>();
		while (!queue.isEmpty() && from.size() < NODES) {
			BlockPos at = queue.poll().pos();
			if (!done.add(at)) {
				continue;
			}
			if (exact ? at.equals(stand) : inGoal(at)) {
				List<BlockPos> route = new ArrayList<>();
				for (BlockPos step = at; !step.equals(start); step = from.get(step)) {
					route.add(0, step);
				}
				route.add(0, start);
				return route;
			}
			int next = cost.get(at) + 1;
			for (Direction direction : Direction.values()) {
				BlockPos to = at.relative(direction);
				if (done.contains(to) || cost.containsKey(to) && cost.get(to) <= next || Math.abs(to.getX() - start.getX()) > 2 * RADIUS
					|| Math.abs(to.getZ() - start.getZ()) > 2 * RADIUS || Math.abs(to.getY() - start.getY()) > DEPTH || !water(level, to) || !passable(level, to)
					|| !passable(level, to.above())) {
					continue;
				}
				from.put(to, at);
				cost.put(to, next);
				queue.add(new Node(to, next + to.distManhattan(stand)));
			}
		}
		return null;
	}

	/** Where it is, how deep under what, and the air left, for the result. */
	private JsonObject report(ClientLevel level, LocalPlayer player) {
		JsonObject data = new JsonObject();
		BlockPos head = BlockPos.containing(player.getEyePosition());
		int depth = 0;
		BlockPos top = head;
		while (water(level, top) && depth < DEPTH) {
			top = top.above();
			depth++;
		}
		boolean underWater = player.isUnderWater();
		data.addProperty("underWater", underWater);
		data.addProperty("depth", depth);
		String over = air(level, top) ? "the surface" : name(level.getBlockState(top)) + " at y " + top.getY();
		data.addProperty("over", over);
		double air = Math.max(0, player.getAirSupply()) / 20.0;
		data.addProperty("air", Math.round(air * 10) / 10.0);
		data.addProperty("maxAir", player.getMaxAirSupply() / 20.0);
		StringBuilder message = new StringBuilder(underWater ? "under water" : "in water, head out of it");
		if (underWater) {
			message.append(String.format(Locale.ROOT, ", %d blocks below %s", depth, over));
		}
		if (broken != null) {
			data.add("opened", block(lid));
			message.append("; broke the ").append(broken).append(" at ").append(at(lid)).append(" to go in");
			if (!brokenMelts) {
				data.addProperty("holeClimbable", false);
				message.append(" (no water came into the hole: the water's top is more than a block below its rim, no climbing out there without a block to step on)");
			}
		}
		message.append(String.format(Locale.ROOT, "; air %.0f of %.0f s", air, player.getMaxAirSupply() / 20.0));
		data.addProperty("note", message.toString());
		return data;
	}

	/** The result data on arrival (position and distance are the caller's), its {@code note} what to say. */
	JsonObject arrival() {
		return arrival;
	}

	String failure() {
		return failure;
	}

	void stop(Minecraft mc) {
		release(mc);
		Footing.letGo(false);
		if (lidDigging && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
			lidDigging = false;
		}
	}

	private static void release(Minecraft mc) {
		ActionRunner.releaseMovement(mc);
		mc.options.keyShift.setDown(false);
		mc.options.keySprint.setDown(false);
	}

	private Status next(Phase next) {
		phase = next;
		phaseTicks = 0;
		return Status.RUNNING;
	}

	private Status fail(String why) {
		failure = why;
		return Status.FAILED;
	}

	private static BlockPos feet(LocalPlayer player) {
		return BlockPos.containing(player.getX(), player.getY() + 0.1, player.getZ());
	}

	private static String name(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
	}

	private static String at(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static JsonObject block(BlockPos pos) {
		JsonObject json = new JsonObject();
		json.addProperty("x", pos.getX());
		json.addProperty("y", pos.getY());
		json.addProperty("z", pos.getZ());
		return json;
	}
}
