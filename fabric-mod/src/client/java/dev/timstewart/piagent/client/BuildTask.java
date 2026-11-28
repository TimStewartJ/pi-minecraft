package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * build: place (and clear) many blocks in one action, the way a player builds, so the agent can plan a structure and
 * hand it over at once instead of one block per call.
 * <ul>
 * <li>Spots marked {@code air} are cleared first, top down (natural terrain, plants and the like; never containers). One
 * out of reach from anywhere it can walk to (hanging over a hole, up on a roof) is broken from a pillar put up beside it;
 * up there it goes on to the others it can see within reach, stepping off onto what is walkable at that height (the
 * blocks it would walk back over to the pillar last), and picks up what lies up there before it comes down.</li>
 * <li>Blocks are placed bottom up, nearest first, each once it has something to be placed against. A block with
 * nothing under or beside it gets temporary scaffold blocks (of what is carried, the kind that breaks fastest with the
 * tools carried): one or two bridged out to it from the side of a block near it, else a column from the ground, else
 * (no ground within six under it) a step of its own pillar two to four under it in a column beside it, from whose side
 * the temporary blocks go up under it. One put up from a pillar is put up from up there, the column a block after
 * another, and taken down from up there at the end. A block too high to reach from the ground is placed from a pillar
 * the player builds under itself; up there it steps off onto a floor (at that height or a few blocks higher, climbing
 * on) from which more of the build is in reach, works from there and holds back the blocks that would cut off its
 * walkable way back onto the pillar until it is on it again. A spot for a bottom slab or the like is stood in until it
 * gets its block. One far below where it stands that it cannot walk down to (up on a roof, a wall top) it steps down
 * to on carried blocks ({@link StepDown}), which stay as scaffolding. Up high on a floor with a way down on foot (a
 * ladder, a short drop) and no pillar, a block that would cut spots of the floor off from that way is placed from its
 * side (not walled out on the eave); on a floor with no way down at all (none seen from the floor, and a walk off it by
 * pathfinding found none), what is out of reach from it is skipped at once, saying so. A climb that put nothing in or
 * out is not made again from the same spot for the same block; after three such climbs for a block, or three running
 * with no other spot to climb from that gets it in reach, what they were for is skipped, saying where they were from.</li>
 * <li>Natural terrain or plants in the way of a block are dug out; anything else in the way is reported.</li>
 * <li>Afterwards scaffolding and pillars are taken down again and the drops around the build are picked up (one lying where
 * no body fits, as under a block of the build, from a spot within pickup reach of it).</li>
 * <li>Its walks break no leaves, logs or ores the plan does not break itself; a block the feet stood in when a climb began
 * (a slab, a stair, a path) is the pillar's foot and stays. The answer says what it placed, what it skipped (where and
 * why) and what it broke outside the plan (from the change ledger: its own scaffolding taken down again is no change).</li>
 * </ul>
 * Fails up front, building nothing, when the inventory lacks the materials (spots already right need none). Block
 * orientation (stairs, logs) follows how the player happens to face; place those singly if it matters.
 */
final class BuildTask implements Task {
	private static final int MAX_ATTEMPTS = 2;
	private static final int MAX_SCAFFOLD_DEPTH = 6;
	/**
	 * A bound on a pillar against climbing on for nothing, not the height of work: a climb stops once higher cannot help
	 * (more than two over the block), when the blocks to climb on run out or the head hits something. At twelve the feet
	 * could never get onto a floor twelve or more over where it stood, the castle's upper floors between their walls (game
	 * test, floor twelve up over a pit: 15 climbs from the ground, 7 planks skipped "too high to reach, and no room to climb").
	 */
	private static final int MAX_PILLAR = 40;
	private static final int DIG_LIMIT_TICKS = 200;
	private static final int CLIMB_STALL_TICKS = 40;
	private static final int SWEEP_LIMIT_TICKS = 200;
	/** Stop starting new blocks this long before the timeout, so scaffolding is always taken down. */
	private static final long WIND_DOWN_NANOS = 15_000_000_000L;
	/**
	 * And no later than taking down what stands of its own takes, plus this: a tall pillar of planks by hand is three seconds
	 * a block (live Dobby 2026-11-17: a pillar 15 high at -1193, 73..87, -110 still standing when a 90 s build timed out,
	 * the 15 s kept for coming down a fifth of what it took).
	 */
	private static final long TAKE_DOWN_MARGIN_NANOS = 5_000_000_000L;
	/** Ticks each block of its own takes coming down besides breaking it: the drop onto the next one, settling, aiming. */
	private static final int TAKE_DOWN_EXTRA_TICKS = 10;
	/** And each one off the pillar: walking up to it. */
	private static final int TAKE_DOWN_WALK_TICKS = 30;
	private static final long SWEEP_END_NANOS = 1_000_000_000L;
	/** Blocks that may be dug out of the way of a block being placed. */
	private static final Set<String> CLEARABLE_SUFFIXES = Set.of("_leaves", "_sapling", "_flower", "_tulip", "_ore", "_mushroom");
	private static final Set<String> CLEARABLE = Set.of("dirt", "grass_block", "coarse_dirt", "podzol", "mycelium", "rooted_dirt", "mud", "sand",
		"red_sand", "gravel", "clay", "stone", "deepslate", "andesite", "diorite", "granite", "tuff", "calcite", "netherrack", "snow", "snow_block",
		"short_grass", "tall_grass", "fern", "large_fern", "dead_bush", "dandelion", "poppy", "cornflower", "azure_bluet", "oxeye_daisy",
		"allium", "blue_orchid", "lily_of_the_valley", "sweet_berry_bush", "vine", "moss_block", "moss_carpet", "cobweb", "sugar_cane", "cactus");

	private record Target(BlockPos pos, Block block, Item item, Placement.Wanted wanted) {
		Target(BlockPos pos, Block block, Item item) {
			this(pos, block, item, null);
		}

		boolean clear() {
			return block == Blocks.AIR;
		}

		/** The spot holds this block (in the named state; once placed, a state placing could not give is accepted). */
		boolean done(BlockState state, boolean tried) {
			if (!state.is(block)) {
				return false;
			}
			return wanted == null || tried || wanted.matches(state);
		}
	}

	private enum Step { NEXT, PLACE, DIG, STEP_AWAY, RISE, GO_CLIMB, CLIMB, DESCEND, EXIT, SWEEP, STEP_DOWN }

	private static final int EXIT_LIMIT_TICKS = 400;
	private static final int MAX_EXITS = 2;

	private static final int GO_CLIMB_LIMIT_TICKS = 400;

	private final ActionRunner runner;
	private final AgentAction.Build action;
	private final long windDownAt;
	private final long startNanos;
	private final long deadlineNanos;
	/** Out of time: what was still to place was given up, and what it put up for itself is coming down. */
	private boolean windingDown;
	private final List<Target> pending = new ArrayList<>();
	private final Map<BlockPos, Integer> attempts = new HashMap<>();
	/**
	 * Blocks wanted a way round they cannot be put now, waiting for a block of the build beside them (a torch for its wall):
	 * the height they are placed at in the bottom-up order, that of the block they wait for.
	 */
	private final Map<BlockPos, Integer> waiting = new HashMap<>();
	private final Map<String, Integer> skipped = new LinkedHashMap<>();
	private final JsonArray skippedList = new JsonArray();
	/** Scaffold blocks placed under unsupported blocks, to take down at the end. */
	private final List<BlockPos> scaffold = new ArrayList<>();
	/** The pillar the player stands on, bottom first. */
	private final List<BlockPos> pillar = new ArrayList<>();
	/** Ticks on the ground since the last pillar block went. */
	private int landedTicks;
	private static final int LANDED_TICKS = 5;
	private final Set<BlockPos> targetSpots = new HashSet<>();
	/** Second spots of two-block items (a door's upper half, a bed's head): filled when the item is placed. */
	private final Set<BlockPos> companions = new HashSet<>();
	private AABB area;
	private Step step = Step.NEXT;
	private int stepTicks;
	private Target current;
	private PlaceTask placeTask;
	private Reach digReach;
	private BlockPos digging;
	private boolean digStarted;
	private Vec3 stepAwayTo;
	private boolean stepAwayNav;
	private int exits;
	private boolean exiting;
	private boolean exitNav;
	private BlockPos exitSpot;
	private final List<BlockPos> exitGap = new ArrayList<>();
	/** Blocks of the build taken out to get out, to put back. */
	private final List<BlockPos> dug = new ArrayList<>();
	/** Every target of the plan by spot. */
	private final Map<BlockPos, Target> planned = new HashMap<>();
	/** Spots to clear it found no way to yet, put after the other clearing until that opens a way (then tried again). */
	private final Set<BlockPos> deferred = new HashSet<>();
	/** Where to stand to place the current block (then climb, with {@link #climbAfter}, when it is too high from there). */
	private BlockPos climbSpot;
	private boolean climbNav;
	private boolean climbAfter;
	private int placed;
	private int cleared;
	private int alreadyThere;
	private int climbStall;
	/** Where the player stood when the climb started: the pillar's first block goes there. */
	private BlockPos climbBase;
	private boolean prepared;
	private boolean finished;
	private int ticks;

	BuildTask(ActionRunner runner, AgentAction.Build action) {
		this(runner, action, Set.of());
	}

	/** {@code mayClear}: spots whose block may be broken to put the planned one there (undo replaces what the bot put down). */
	BuildTask(ActionRunner runner, AgentAction.Build action, Set<BlockPos> mayClear) {
		this.runner = runner;
		this.action = action;
		this.mayClear = mayClear;
		this.stepDown = new StepDown(runner);
		long timeout = Math.max(1, action.timeoutMs()) * 1_000_000L;
		long now = System.nanoTime();
		this.startNanos = now;
		this.windDownAt = now + Math.max(timeout / 2, timeout - WIND_DOWN_NANOS);
		this.deadlineNanos = now + timeout;
	}

	/**
	 * Time to stop starting anything new: past the wind-down, or what is left is no more than taking down what stands of
	 * its own (with {@code more} pillar blocks yet to go up under the feet) takes, with a margin.
	 */
	private boolean outOfTime(ClientLevel level, LocalPlayer player, int more) {
		long now = System.nanoTime();
		if (now - windDownAt > 0) {
			return true;
		}
		double ticks = takeDownTicks(level, player);
		if (more > 0) {
			Item item = scaffoldItem(player);
			if (item instanceof net.minecraft.world.item.BlockItem block) {
				ticks += more * (Inventories.breakTicks(player, block.getBlock().defaultBlockState()) + TAKE_DOWN_EXTRA_TICKS);
			}
		}
		// breaking goes by the game's ticks, the timeout by the clock: a tick as long as they have taken so far in this build
		double nanosPerTick = this.ticks < 40 ? 50_000_000.0 : Math.min(250_000_000.0, Math.max(10_000_000.0, (now - startNanos) / (double) this.ticks));
		return ticks > 0 && deadlineNanos - now < TAKE_DOWN_MARGIN_NANOS + (long) (ticks * nanosPerTick);
	}

	/** Ticks taking down the pillar and scaffolding of its own that stand would take with the best tool carried. */
	private double takeDownTicks(ClientLevel level, LocalPlayer player) {
		double ticks = 0;
		Set<BlockPos> counted = new HashSet<>();
		for (BlockPos pos : java.util.stream.Stream.concat(pillar.stream(), scaffold.stream()).toList()) {
			BlockState state = level.getBlockState(pos);
			if (!counted.add(pos) || state.isAir() || pos.equals(adoptedBase)) {
				continue;
			}
			ticks += Inventories.breakTicks(player, state) + TAKE_DOWN_EXTRA_TICKS + (pillar.contains(pos) ? 0 : TAKE_DOWN_WALK_TICKS);
		}
		return ticks;
	}

	/** Out of time: what is still to place is given up, so what it put up for itself comes down before the timeout. */
	private void windDown(ClientLevel level, LocalPlayer player) {
		if (!windingDown) {
			PiAgentClient.LOG.info("pi-agent build: out of time with {} still to do; taking down {} of its own (about {} s)", pending.size(),
				pillar.size() + scaffold.size(), Math.round(takeDownTicks(level, player) / 20));
		}
		windingDown = true;
		for (Target target : pending) {
			skip(target, "out of time");
		}
		pending.clear();
	}

	private final Set<BlockPos> mayClear;
	private int keptExisting;

	/** The latest build that stopped with blocks still to place: when, where, how many (for a job's review). */
	private static volatile JsonObject lastUnfinished;

	static JsonObject lastUnfinished() {
		return lastUnfinished;
	}

	static void forget() {
		lastUnfinished = null;
	}

	/** Ticks spent in each step, and breaking, for the log when it ends (where the time of a build goes). */
	private final int[] ticksIn = new int[Step.values().length];
	private int breakingTicks;
	private int climbs;
	private boolean timesLogged;
	/** The block of the plan the scaffolding being put up ({@link #current} with no block) is for. */
	private Target supporting;
	/** Scaffolding it could not put up (said apart from the plan's blocks), and why the last could not. */
	private final JsonArray scaffoldNotPut = new JsonArray();
	private String lastScaffoldFailure;
	/**
	 * Climbs since a block last went in or out (of the plan or scaffolding), and where each started: after
	 * {@link #MAX_IDLE_CLIMBS} what they were for is given up rather than climbed for again (live, 2026-11-16: the same
	 * climb eight times in 114 s, nothing placed).
	 */
	private int idleClimbs;
	private final List<String> idleClimbsFrom = new ArrayList<>();
	private static final int MAX_IDLE_CLIMBS = 3;
	/**
	 * Climbs from the ground that put nothing in or out, by the spot they were for: where each started. One is not made
	 * again from there for it in this build (live, 2026-11-16: the same climb from -1166, 67, -126 for -1169, 74, -129
	 * eight times in 114 s, nothing placed); after {@link #MAX_IDLE_CLIMBS} of them for a spot it is given up.
	 */
	private final Map<BlockPos, Set<BlockPos>> idleFrom = new HashMap<>();
	/** The climb from the ground going on: where it started, the spot it was for, and whether a block went in or out since. */
	private BlockPos climbFrom;
	private BlockPos climbFor;
	private boolean climbGotSomewhere;

	/** A block went in or out: climbing is getting somewhere. */
	private void progressed() {
		idleClimbs = 0;
		idleClimbsFrom.clear();
		climbGotSomewhere = true;
		floors.clear();
	}

	/** Off the pillar again: a climb that put nothing in or out is remembered with where it started and what for. */
	private void climbEnded() {
		if (climbFrom != null && !climbGotSomewhere) {
			idleFrom.computeIfAbsent(climbFor, key -> new HashSet<>()).add(climbFrom);
			PiAgentClient.LOG.info("pi-agent build: the climb at {} for {} put nothing in or out; not again from there for it", climbFrom.toShortString(),
				climbFor.toShortString());
		}
		climbFrom = null;
		bridge.clear();
		bridgePut = 0;
	}

	private void logTimes(String how) {
		if (timesLogged) {
			return;
		}
		timesLogged = true;
		StringBuilder line = new StringBuilder();
		for (Step each : Step.values()) {
			if (ticksIn[each.ordinal()] > 0) {
				line.append(each.name().toLowerCase(java.util.Locale.ROOT)).append(' ').append(ticksIn[each.ordinal()]).append(", ");
			}
		}
		PiAgentClient.LOG.info("pi-agent build {} after ticks: {}breaking {}; climbs {}, placed {}, cleared {}, skipped {}", how, line, breakingTicks, climbs, placed, cleared,
			skippedList.size());
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		ticks++;
		stepTicks++;
		ticksIn[step.ordinal()]++;
		if (!prepared) {
			if (runner.navigator() != null && !action.preview()) {
				runner.navigator().allowDigOut(false);
			}
			ActionResult failure = prepare(mc, player);
			if (failure != null) {
				return failure;
			}
			prepared = true;
			startedAt = System.currentTimeMillis();
			if (runner.navigator() != null && !action.preview()) {
				keptBefore = runner.navigator().keptWhole();
				keptOnWalks = keptOnTheWay(planBreaks(mc.level));
				runner.navigator().keepWhole(keptOnWalks);
			}
		}
		return switch (step) {
			case NEXT -> next(mc, player);
			case PLACE -> tickPlace(mc, player);
			case DIG -> tickDig(mc, player);
			case STEP_AWAY -> tickStepAway(mc, player);
			case RISE -> tickRise(mc, player);
			case GO_CLIMB -> tickGoClimb(mc, player);
			case CLIMB -> tickClimb(mc, player);
			case DESCEND -> tickDescend(mc, player);
			case EXIT -> tickExit(mc, player);
			case SWEEP -> tickSweep(mc, player);
			case STEP_DOWN -> tickStepDown(mc, player);
		};
	}

	// ---- planning ---------------------------------------------------------------------------------------------------

	private ActionResult prepare(Minecraft mc, LocalPlayer player) {
		Map<Item, Integer> needed = new LinkedHashMap<>();
		Map<BlockPos, Target> plan = new LinkedHashMap<>();
		int baseY = action.blocks().stream().mapToInt(entry -> entry.position().y()).min().orElse(0);
		Map<Long, Integer> ground = new HashMap<>();
		int noGround = 0;
		for (AgentAction.BuildEntry entry : action.blocks()) {
			BlockPos pos = new BlockPos(entry.position().x(), entry.position().y(), entry.position().z());
			if (action.followGround()) {
				// the lowest block of the plan goes right on top of the ground in each column
				int x = pos.getX();
				int z = pos.getZ();
				int top = ground.computeIfAbsent(BlockPos.asLong(x, 0, z),
					key -> Terrain.groundY(mc.level, x, z, Math.max(baseY, player.getBlockY()) + Terrain.SEARCH, false));
				if (top == Integer.MIN_VALUE) {
					noGround++;
					continue;
				}
				pos = new BlockPos(x, top + 1 + (pos.getY() - baseY), z);
			}
			Placement.Wanted wanted;
			try {
				wanted = Placement.Wanted.parse(entry.block());
			} catch (CommandSyntaxException e) {
				return ActionResult.fail(action.type(), "bad block " + entry.block() + ": " + e.getMessage());
			}
			Block block = wanted.state().getBlock();
			boolean clear = block == Blocks.AIR || block == Blocks.CAVE_AIR;
			Item item = clear ? Items.AIR : block.asItem();
			if (!clear && item == Items.AIR) {
				return ActionResult.fail(action.type(), entry.block() + " has no item to place it with");
			}
			BlockState there = mc.level.getBlockState(pos);
			if (action.onlyEmpty() && !clear && !Terrain.empty(there) && !there.is(block)) {
				// filling: what is there stays
				keptExisting++;
				continue;
			}
			plan.put(pos, new Target(pos, clear ? Blocks.AIR : block, item, clear || !wanted.oriented() ? null : wanted));
		}
		if (plan.isEmpty()) {
			JsonObject data = new JsonObject();
			data.addProperty("keptExisting", keptExisting);
			String why = noGround > 0 ? "no ground found under " + noGround + " columns" : "every spot is already taken (only empty spots are filled)";
			return action.preview() ? ActionResult.ok(action.type(), "nothing to do: " + why, data) : ActionResult.fail(action.type(), "nothing to build: " + why, data);
		}
		pairTwoBlockItems(plan);
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
		double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
		for (Target target : plan.values()) {
			BlockPos pos = target.pos();
			pending.add(target);
			planned.put(pos, target);
			targetSpots.add(pos);
			minX = Math.min(minX, pos.getX());
			minY = Math.min(minY, pos.getY());
			minZ = Math.min(minZ, pos.getZ());
			maxX = Math.max(maxX, pos.getX() + 1);
			maxY = Math.max(maxY, pos.getY() + 1);
			maxZ = Math.max(maxZ, pos.getZ() + 1);
			if (!target.clear() && !target.done(mc.level.getBlockState(pos), false)) {
				needed.merge(target.item(), 1, Integer::sum);
			}
		}
		targetSpots.addAll(companions);
		area = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
		if (action.preview()) {
			return preview(mc, player, needed);
		}
		JsonObject missing = new JsonObject();
		List<String> short_ = new ArrayList<>();
		needed.forEach((item, count) -> {
			int have = Inventories.count(player, item);
			if (have < count) {
				missing.addProperty(Inventories.id(item), count - have);
				short_.add((count - have) + " " + Inventories.id(item).replace("minecraft:", ""));
			}
		});
		if (!short_.isEmpty()) {
			JsonObject data = new JsonObject();
			data.add("missing", missing);
			JsonObject need = new JsonObject();
			needed.forEach((item, count) -> need.addProperty(Inventories.id(item), count));
			data.add("needed", need);
			return ActionResult.fail(action.type(), "not enough materials: missing " + String.join(", ", short_) + " (nothing was built)", data);
		}
		return null;
	}

	/**
	 * What the build would do, doing nothing: blocks to place, existing blocks it would break (to clear spots or to put
	 * something else there), materials needed and missing, and the footprint.
	 */
	private ActionResult preview(Minecraft mc, LocalPlayer player, Map<Item, Integer> needed) {
		Map<String, Integer> place = new java.util.TreeMap<>();
		Map<String, Integer> remove = new java.util.TreeMap<>();
		Map<String, Integer> blockedBy = new java.util.TreeMap<>();
		int already = 0;
		for (Target target : pending) {
			BlockState state = mc.level.getBlockState(target.pos());
			String there = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
			if (target.clear()) {
				if (!Terrain.empty(state)) {
					remove.merge(there, 1, Integer::sum);
				}
				continue;
			}
			if (target.done(state, false)) {
				already++;
				continue;
			}
			place.merge(BuiltInRegistries.BLOCK.getKey(target.block()).getPath(), 1, Integer::sum);
			if (!Terrain.empty(state)) {
				if (clearable(state) || mayClear.contains(target.pos())) {
					remove.merge(there, 1, Integer::sum);
				} else {
					blockedBy.merge(there, 1, Integer::sum);
				}
			}
		}
		JsonObject data = new JsonObject();
		data.add("place", counts(place));
		data.add("wouldBreak", counts(remove));
		if (!blockedBy.isEmpty()) {
			data.add("blockedBy", counts(blockedBy));
		}
		data.addProperty("alreadyThere", already);
		data.addProperty("keptExisting", keptExisting);
		JsonObject need = new JsonObject();
		JsonObject missing = new JsonObject();
		needed.forEach((item, count) -> {
			need.addProperty(Inventories.id(item), count);
			int have = Inventories.count(player, item);
			if (have < count) {
				missing.addProperty(Inventories.id(item), count - have);
			}
		});
		data.add("needs", need);
		data.add("missing", missing);
		data.add("footprint", Terrain.boxJson(area));
		int breaks = remove.values().stream().mapToInt(Integer::intValue).sum();
		String message = "preview: would place " + place.values().stream().mapToInt(Integer::intValue).sum() + " blocks" + (breaks > 0 ? " and break " + breaks + " " + remove : "")
			+ (already > 0 ? ", " + already + " already right" : "") + (keptExisting > 0 ? ", " + keptExisting + " spots kept (not empty)" : "")
			+ (missing.size() > 0 ? "; missing " + missing : "") + (blockedBy.isEmpty() ? "" : "; blocked by " + blockedBy);
		return ActionResult.ok(action.type(), message, data);
	}

	private static JsonObject counts(Map<String, Integer> map) {
		JsonObject json = new JsonObject();
		map.forEach(json::addProperty);
		return json;
	}

	/**
	 * Doors, tall flowers and beds take two spots but are placed once. An upper half (named, or the same door right above
	 * a door) is dropped from the plan and its spot kept free for it; of two halves of a bed side by side the first is the
	 * foot, and the bed is placed facing the other.
	 */
	private void pairTwoBlockItems(Map<BlockPos, Target> plan) {
		for (Target target : List.copyOf(plan.values())) {
			if (target.clear() || !plan.containsKey(target.pos())) {
				continue;
			}
			BlockState state = target.block().defaultBlockState();
			if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
				Target above = plan.get(target.pos().above());
				boolean upperNamed = target.wanted() != null && target.wanted().properties().get(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
				if (upperNamed) {
					plan.remove(target.pos());
					companions.add(target.pos());
				} else if (above != null && above.block() == target.block()) {
					plan.remove(above.pos());
					companions.add(above.pos());
				} else {
					companions.add(target.pos().above());
				}
			} else if (state.hasProperty(BlockStateProperties.BED_PART)) {
				Direction facing = target.wanted() != null && target.wanted().properties().containsKey(BlockStateProperties.HORIZONTAL_FACING)
					? (Direction)target.wanted().properties().get(BlockStateProperties.HORIZONTAL_FACING) : null;
				Direction toHead = null;
				for (Direction direction : Direction.Plane.HORIZONTAL) {
					Target other = plan.get(target.pos().relative(direction));
					if (other != null && other.block() == target.block() && (facing == null || facing == direction)) {
						toHead = direction;
						break;
					}
				}
				if (toHead != null) {
					plan.remove(target.pos().relative(toHead));
					companions.add(target.pos().relative(toHead));
					if (facing == null) {
						Map<net.minecraft.world.level.block.state.properties.Property<?>, Comparable<?>> properties = new HashMap<>();
						if (target.wanted() != null) {
							properties.putAll(target.wanted().properties());
						}
						properties.put(BlockStateProperties.HORIZONTAL_FACING, toHead);
						plan.put(target.pos(), new Target(target.pos(), target.block(), target.item(),
							new Placement.Wanted(state.setValue(BlockStateProperties.HORIZONTAL_FACING, toHead), Map.copyOf(properties))));
					}
				}
			}
		}
	}
	private ActionResult next(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		if (!pending.isEmpty() && outOfTime(level, player, 0)) {
			windDown(level, player);
		}
		// drop what is already right
		pending.removeIf(target -> {
			BlockState state = level.getBlockState(target.pos());
			boolean done = target.clear() ? state.canBeReplaced() && state.getFluidState().isEmpty() || state.isAir() : target.done(state, attempts.containsKey(target.pos()));
			if (done && !attempts.containsKey(target.pos())) {
				alreadyThere++;
			}
			if (done && !target.clear()) {
				// the plan's block now, whoever put it there (scaffolding of an earlier build of the same block, cut short)
				planBlockIn(target.pos());
			}
			return done;
		});
		if (pillar.isEmpty() && !pending.isEmpty() && !standingAt(level, player).equals(prunedAt) && stranded(level, player)) {
			// stuck up on a floor with no way down: what no spot of it gets in reach of is said at once, not walked for
			prunedAt = standingAt(level, player);
			Set<BlockPos> floor = floorHere(level, player);
			String why = strandedWhy(level, player);
			for (Target target : List.copyOf(pending)) {
				if (!target.clear() && !Reach.inReach(player, target.pos()) && onThisFloor(level, player, target.pos(), floor) == null) {
					skip(target, why);
					pending.remove(target);
				}
			}
		}
		if (pending.isEmpty()) {
			if (!pillar.isEmpty()) {
				BlockPos up = scaffoldInReach(level, player);
				if (up != null) {
					// scaffolding put up from up here comes down from up here: from the ground it may be out of reach (on a
					// floor over its head, out over a drop) and it would be left standing
					current = null;
					startDig(up);
					return null;
				}
				return comeDown(mc, player);
			}
			if (!scaffold.isEmpty()) {
				BlockPos top = scaffold.stream().max(Comparator.comparingInt(BlockPos::getY)).orElseThrow();
				if (!level.getBlockState(top).isAir()) {
					startDig(top);
					return null;
				}
				scaffold.remove(top);
				return null;
			}
			if (insideFootprint(player.blockPosition()) && exits < MAX_EXITS && !wayDownFromHere(level, player)) {
				return startExit(mc, player);
			}
			return go(Step.SWEEP);
		}
		// clear first (top down), then build (bottom up), nearest first; on a pillar only what is in reach from it
		Vec3 eye = player.getEyePosition();
		Comparator<Target> order = Comparator.<Target, Boolean>comparing(target -> !target.clear())
			.thenComparing(target -> deferred.contains(target.pos()))
			.thenComparingInt(target -> target.clear() ? -target.pos().getY() : waiting.getOrDefault(target.pos(), target.pos().getY()))
			.thenComparing(target -> waiting.containsKey(target.pos()))
			.thenComparingDouble(target -> Vec3.atCenterOf(target.pos()).distanceToSqr(eye));
		List<Target> candidates = new ArrayList<>(pending);
		candidates.sort(order);
		if (!pillar.isEmpty()) {
			boolean onPillar = onPillar(player);
			if (onPillar && player.getBlockY() > perchedAt) {
				// up here at a height it has not looked from yet: onto a floor at this height (or a few higher) from which more of
				// the build is in reach than from the pillar (the old roof inside new walls, the top of a roof whose rim it came
				// up for), before the blocks round it close the way, and work from there
				perchedAt = player.getBlockY();
				BlockPos perch = perch(level, player, candidates, !perchClimbed);
				if (perch != null && perch.getY() > player.getBlockY()) {
					// on up the pillar to that floor's height first
					current = candidates.stream().filter(target -> !target.clear()).min(Comparator.comparingDouble(target -> target.pos().distSqr(perch))).orElse(candidates.get(0));
					PiAgentClient.LOG.info("pi-agent build: up at {}: on up to {} to work from there", player.blockPosition().toShortString(), perch.toShortString());
					perchClimbY = perch.getY();
					perchClimbed = true;
					climbs++;
					climbStall = 0;
					return go(Step.CLIMB);
				}
				if (perch != null) {
					current = candidates.stream().filter(target -> !target.clear()).min(Comparator.comparingDouble(target -> target.pos().distSqr(perch))).orElse(candidates.get(0));
					climbSpot = perch;
					climbAfter = false;
					climbNav = false;
					fromPillar = true;
					toPerch = true;
					PiAgentClient.LOG.info("pi-agent build: up at {}: onto {} to work from there", player.blockPosition().toShortString(), perch.toShortString());
					return go(Step.GO_CLIMB);
				}
			}
			Target reachable = candidates.stream().filter(target -> Reach.inReach(player, target.pos()) && (target.clear()
					? breakableFromHere(level, player, target.pos()) && (onPillar || !wayBack(target.pos()))
					: supported(level, target.pos()) && (onPillar || !cutsWayBack(level, player, target.pos()))))
				.findFirst().orElse(null);
			if (reachable == null) {
				// the next block is above and near (in reach once higher): climb on rather than coming down and going up again
				double near = onPillar ? Reach.reach(player) - 0.8 : 2.5;
				Target above = candidates.stream().filter(target -> !target.clear() && supported(level, target.pos()) && target.pos().getY() > player.getY()
					&& Math.hypot(target.pos().getX() + 0.5 - player.getX(), target.pos().getZ() + 0.5 - player.getZ()) <= near
					&& (onPillar || !cutsWayBack(level, player, target.pos()))).findFirst().orElse(null);
				if (above == null && onPillar) {
					// blocks to break up as high as the feet or higher, near: on up to their height, to step off onto what is around them
					above = candidates.stream().filter(target -> target.clear() && target.pos().getY() >= player.getBlockY() && !climbedOnFor.contains(target.pos())
						&& Math.hypot(target.pos().getX() + 0.5 - player.getX(), target.pos().getZ() + 0.5 - player.getZ()) <= 6).findFirst().orElse(null);
					if (above != null) {
						climbedOnFor.add(above.pos());
					}
				}
				if (above != null && pillar.size() < MAX_PILLAR && scaffoldItem(player) != null && free(level, player.blockPosition().above(2))) {
					current = above;
					return startClimb(player);
				}
				// up here already: step off onto what is walkable at this height (a roof, the build's own top) and go on
				// from there, as a player does, rather than coming down and climbing again for each block
				for (Target target : candidates.subList(0, Math.min(24, candidates.size()))) {
					if (!target.clear() && (!supported(level, target.pos()) || !onPillar && cutsWayBack(level, player, target.pos())) || target.clear() && wayBack(target.pos())) {
						continue;
					}
					BlockPos spot = levelSpot(level, player, target.pos());
					if (spot != null) {
						current = target;
						climbSpot = spot;
						climbAfter = false;
						climbNav = false;
						fromPillar = true;
						return go(Step.GO_CLIMB);
					}
				}
				if (supportFromHere(level, player, candidates, onPillar)) {
					return null;
				}
				if (bridgeAlong(level, player, candidates, onPillar)) {
					return null;
				}
				BlockPos spare = scaffoldInReach(level, player);
				if (spare != null) {
					// leaving this height: scaffolding put up from up here that nothing still to place needs comes down from
					// here, where it is in reach (from the ground under a floor it is not, and it was left standing)
					current = null;
					startDig(spare);
					return null;
				}
				return comeDown(mc, player);
			}
			return begin(mc, player, reachable);
		}
		Target first = candidates.get(0);
		if (!first.clear()) {
			Target supportedTarget = candidates.stream().filter(target -> !target.clear() && supported(level, target.pos())).findFirst().orElse(null);
			if (supportedTarget == null) {
				// nothing has support yet: build a scaffold column under the lowest one
				Target lowest = candidates.get(0);
				BlockPos column = supportSpot(level, player, lowest.pos());
				if (column == null && scaffoldItem(player) != null) {
					StepUp up = stepUp(level, player, lowest.pos());
					if (up != null) {
						PiAgentClient.LOG.info("pi-agent build: nothing to bridge from near {} and no ground within {} under it: up a pillar at {} to a step beside {}",
							lowest.pos().toShortString(), MAX_SCAFFOLD_DEPTH, up.stand().toShortString(), up.first().toShortString());
						supporting = lowest;
						current = new Target(up.first(), null, scaffoldItem(player));
						climbSpot = up.stand();
						climbAfter = true;
						climbNav = false;
						climbStall = 0;
						return go(Step.GO_CLIMB);
					}
					skip(lowest, noSupportWhy());
					pending.remove(lowest);
					return null;
				}
				if (scaffoldItem(player) == null) {
					skip(lowest, "it needs scaffolding (nothing to place it against) and there is no dirt or cobblestone to spare");
					pending.remove(lowest);
					return null;
				}
				supporting = lowest;
				current = new Target(column, null, scaffoldItem(player));
				if (!Reach.inReach(player, column) && standSpot(level, player, column) == null) {
					// out in the air (bridged out from a wall's side): from a pillar beside it, as a block of the plan up high
					BlockPos from = climbSpot(level, player, column);
					if (from != null && column.getY() > from.getY() + 1) {
						climbSpot = from;
						climbAfter = true;
						climbNav = false;
						climbStall = 0;
						return go(Step.GO_CLIMB);
					}
				}
				placeTask = place(column, current.item());
				return go(Step.PLACE);
			}
			first = supportedTarget;
		}
		return begin(mc, player, first);
	}

	private ActionResult begin(Minecraft mc, LocalPlayer player, Target target) {
		current = target;
		if (attempts.merge(target.pos(), 1, Integer::sum) > MAX_ATTEMPTS + 3) {
			skip(target, "kept failing");
			pending.remove(target);
			return null;
		}
		BlockState state = mc.level.getBlockState(target.pos());
		if (!target.clear() && state.is(target.block()) && !target.done(state, false)) {
			// the right block the wrong way round (a stair facing elsewhere): take it out and place it again
			if (attempts.get(target.pos()) <= 1) {
				startDig(target.pos());
				return null;
			}
		}
		if (!target.clear() && target.block().defaultBlockState().hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
			BlockState above = mc.level.getBlockState(target.pos().above());
			if (!above.canBeReplaced() && clearable(above)) {
				// the upper half needs the spot above
				startDig(target.pos().above());
				return null;
			}
		}
		if (target.clear() || (!state.canBeReplaced() && !state.is(target.block()))) {
			if (!target.clear() && !clearable(state) && !mayClear.contains(target.pos()) && !scaffold.contains(target.pos())) {
				skip(target, "occupied by " + BuiltInRegistries.BLOCK.getKey(state.getBlock()));
				pending.remove(target);
				return null;
			}
			if (target.clear() && !clearable(state) && mc.level.getBlockEntity(target.pos()) != null) {
				skip(target, "will not break " + BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " (it holds things)");
				pending.remove(target);
				return null;
			}
			if (target.clear() && climbToBreak && pillar.isEmpty() && !Reach.inReach(player, target.pos()) && climbToClear(mc, player) == null) {
				// found out of reach on foot already: straight up beside it
				return null;
			}
			if (scaffold.remove(target.pos())) {
				// its own scaffolding in a spot of the build: taken away for what goes there
				stepDown.placed().remove(target.pos());
				stepBlocks.remove(target.pos());
			}
			startDig(target.pos());
			return null;
		}
		if (player.getBoundingBox().intersects(new AABB(target.pos()))) {
			return stepAway(mc, player, target.pos());
		}
		if (!target.clear() && !waiting.containsKey(target.pos())) {
			BlockPos beside = toWaitFor(mc.level, player, target);
			if (beside != null) {
				// once: after that block, at its height in the order
				waiting.put(target.pos(), Math.max(target.pos().getY(), beside.getY()));
				attempts.merge(target.pos(), -1, Integer::sum);
				return null;
			}
		}
		BlockPos support = supportFor(mc.level, player, target);
		if (support != null) {
			// the wanted way round needs something to click on that side: a temporary block, taken away afterwards
			current = new Target(support, null, scaffoldItem(player));
			placeTask = place(support, current.item());
			return go(Step.PLACE);
		}
		if (pillar.isEmpty()) {
			BlockPos side = sideOfWayDown(mc.level, player, target.pos());
			if (side != null && !side.equals(standingAt(mc.level, player))) {
				// up on a floor with a way down (a ladder, a short drop): this block would cut spots of the floor off from it, so
				// it goes in from the side of the way down, as a player stays inside walls going up round them, not out on the eave
				PiAgentClient.LOG.info("pi-agent build: {} would cut {} off from the way down: placing it from {}", target.pos().toShortString(),
					player.blockPosition().toShortString(), side.toShortString());
				climbSpot = side;
				climbAfter = false;
				climbNav = false;
				keepSide = true;
				return go(Step.GO_CLIMB);
			}
			if (side == null && !Reach.inReach(player, target.pos()) && stranded(mc.level, player)) {
				// up on a floor with no way down on foot or on carried blocks (an eave under a roof's rim, walled off): only
				// what is in reach from somewhere on this floor, rather than trying the walks down one after another
				FloorSpot spot = onThisFloor(mc.level, player, target.pos(), floorHere(mc.level, player));
				if (spot == null) {
					skip(target, strandedWhy(mc.level, player));
					pending.remove(target);
					return null;
				}
				climbSpot = spot.at();
				climbAfter = spot.climb();
				climbNav = false;
				climbStall = 0;
				keepSide = !spot.climb();
				return go(Step.GO_CLIMB);
			}
		}
		if (pillar.isEmpty() && !Reach.inReach(player, target.pos())) {
			// walk to a spot on the ground within reach of it; failing that (too high), stand beside it and pillar up.
			// Pathfinding's own "next to the block" goal cannot be met for a block up in the air, and it would build
			// its own pillar there and leave it standing.
			BlockPos spot = standSpot(mc.level, player, target.pos());
			boolean climb = spot == null;
			if (climb && scaffoldItem(player) != null) {
				spot = climbSpot(mc.level, player, target.pos());
				if (spot != null && target.pos().getY() <= spot.getY() + 1) {
					// not above it: climbing would not help
					spot = null;
				}
			}
			if (spot != null) {
				climbSpot = spot;
				climbAfter = climb;
				climbNav = false;
				climbStall = 0;
				return go(Step.GO_CLIMB);
			}
		}
		placeTask = place(target.pos(), target.item(), target.wanted());
		return go(Step.PLACE);
	}

	// ---- placing ----------------------------------------------------------------------------------------------------

	private PlaceTask place(BlockPos pos, Item item) {
		return place(pos, item, null);
	}

	private PlaceTask place(BlockPos pos, Item item, Placement.Wanted wanted) {
		return new PlaceTask(runner, new AgentAction.PlaceBlock(new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ()), Inventories.id(item), 30_000), wanted, false);
	}

	private ActionResult tickPlace(Minecraft mc, LocalPlayer player) {
		ActionResult result = placeTask.tick(mc, player);
		if (result == null) {
			return null;
		}
		placeTask.stop(mc);
		placeTask = null;
		boolean scaffolding = current.block() == null;
		if (result.ok()) {
			if (!bridge.contains(current.pos())) {
				// a bridge to work from is not yet a block in or out: the climb it is part of may still come to nothing
				progressed();
			}
			if (scaffolding) {
				scaffold.add(current.pos());
				putUpForItself(mc, current.pos());
			} else {
				placed++;
				planBlockIn(current.pos());
				pending.remove(current);
			}
			return go(Step.NEXT);
		}
		String why = result.message() == null ? "failed" : result.message();
		if (why.contains("standing where the block would go")) {
			return stepAway(mc, player, current.pos());
		}
		if ((why.contains("could not reach") || why.contains("out of vertical reach")) && pillar.size() < MAX_PILLAR && scaffoldItem(player) != null
			&& current.pos().getY() > player.getY() + 1) {
			// placing walked (pathfinding) for a spot in reach of it and found none
			noWalkFrom(mc.level, player, current.pos());
			if (pillar.isEmpty() && stranded(mc.level, player) && !scaffolding && fromThisFloor(mc.level, player)) {
				// no way down from up here, but somewhere on this floor has it in reach (or a column of it to climb in)
				return null;
			}
			if (pillar.isEmpty() && stranded(mc.level, player) && (scaffolding || !roomToClimb(mc.level, player.blockPosition(), current.pos()))) {
				// no way down from up here: not one walk down after another to pillar up from the ground
				Target gone = scaffolding ? pending.stream().filter(target -> !target.clear()).min(Comparator.comparingInt(target -> target.pos().getY())).orElse(null) : current;
				if (gone != null) {
					skip(gone, strandedWhy(mc.level, player));
					pending.remove(gone);
				}
				return go(Step.NEXT);
			}
			if (roomToClimb(mc.level, player.blockPosition(), current.pos())) {
				// too high to reach from the ground: pillar up underneath the player
				return startClimb(player);
			}
			// no room above (under eaves, under a roof of its own build): pillar up from a column that is open
			BlockPos from = climbSpot(mc.level, player, current.pos());
			if (from != null && current.pos().getY() > from.getY() + 1) {
				climbSpot = from;
				climbAfter = true;
				climbNav = false;
				climbStall = 0;
				return go(Step.GO_CLIMB);
			}
		}
		if (scaffolding) {
			// the scaffold itself would not go: give up on what needed it
			Target lowest = supporting != null && pending.contains(supporting) ? supporting
				: pending.stream().filter(target -> !target.clear()).min(Comparator.comparingInt(target -> target.pos().getY())).orElse(null);
			if (lowest != null) {
				skip(lowest, "could not build scaffolding to it: " + why);
				pending.remove(lowest);
			}
			return go(Step.NEXT);
		}
		if (attempts.getOrDefault(current.pos(), 0) >= MAX_ATTEMPTS) {
			skip(current, why);
			pending.remove(current);
		}
		return go(Step.NEXT);
	}

	private ActionResult stepAway(Minecraft mc, LocalPlayer player, BlockPos spot) {
		ClientLevel level = mc.level;
		BlockPos feet = player.blockPosition();
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos to = feet.relative(direction);
			if ((!targetSpots.contains(to) || lowAt(level, to)) && !to.equals(spot) && standable(level, to)) {
				stepAwayTo = Vec3.atBottomCenterOf(to);
				return go(Step.STEP_AWAY);
			}
		}
		// nothing free right next to it: walk to the nearest free spot a little further off
		BlockPos far = null;
		for (int radius = 2; radius <= 4 && far == null; radius++) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
						continue;
					}
					for (int dy = 1; dy >= -2; dy--) {
						BlockPos to = feet.offset(dx, dy, dz);
						if ((!targetSpots.contains(to) || lowAt(level, to)) && !to.equals(spot) && !targetSpots.contains(to.above()) && standable(level, to)
							&& (far == null || to.distSqr(feet) < far.distSqr(feet))) {
							far = to;
						}
					}
				}
			}
		}
		if (far != null && runner.navigator() != null) {
			stepAwayTo = Vec3.atBottomCenterOf(far);
			stepAwayNav = true;
			return go(Step.STEP_AWAY);
		}
		if (current.block() != null && !current.clear() && current.wanted() == null && spot.equals(feet) && Inventories.count(player, current.item()) > 0
			&& current.block().defaultBlockState().isCollisionShapeFullBlock(level, spot) && !free(level, spot.below()) && free(level, feet.above(2))) {
			// standing in a hole it is filling: climb out on the blocks that fill it, as a player would
			return go(Step.RISE);
		}
		if (current.block() != null) {
			skip(current, "the player is standing in the way and has nowhere to step");
			pending.remove(current);
		}
		return go(Step.NEXT);
	}

	/** Jump and put the current block under the feet: the spot the player stood in is filled and it stands on top. */
	private ActionResult tickRise(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		BlockPos spot = current.pos();
		if (level.getBlockState(spot).is(current.block())) {
			mc.options.keyJump.setDown(false);
			placed++;
			planBlockIn(spot);
			progressed();
			pending.remove(current);
			return go(Step.NEXT);
		}
		if (stepTicks > RISE_LIMIT_TICKS || Inventories.count(player, current.item()) == 0) {
			mc.options.keyJump.setDown(false);
			skip(current, "the player is standing in the way and could not climb out");
			pending.remove(current);
			return go(Step.NEXT);
		}
		if (!player.getMainHandItem().is(current.item())) {
			Inventories.holdInMainHand(mc, player, current.item());
		}
		ActionRunner.releaseMovement(mc);
		player.setXRot(90.0F);
		mc.options.keyJump.setDown(true);
		if (player.getY() >= spot.getY() + 1.05 && level.getBlockState(spot).canBeReplaced()) {
			BlockPos below = spot.below();
			Vec3 hit = new Vec3(below.getX() + 0.5, below.getY() + 1.0, below.getZ() + 0.5);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, below, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
		return null;
	}

	private static final int RISE_LIMIT_TICKS = 60;
	/** How far from the middle of its pillar, and how fast, it may be when it breaks the block underfoot. */
	private static final double CENTERED = 0.2;
	private static final double STILL = 0.03;

	private ActionResult tickStepAway(Minecraft mc, LocalPlayer player) {
		if (stepAwayNav) {
			Navigator nav = runner.navigator();
			if (stepTicks == 1) {
				nav.goTo(BlockPos.containing(stepAwayTo), 0);
				return null;
			}
			if (nav.poll().phase() != Navigator.Phase.RUNNING || stepTicks > 300) {
				nav.cancel();
				stepAwayNav = false;
				return go(Step.NEXT);
			}
			return null;
		}
		if (ActionRunner.walkToward(mc, player, stepAwayTo, 0.25) || stepTicks > 40) {
			ActionRunner.releaseMovement(mc);
			return go(Step.NEXT);
		}
		return null;
	}

	// ---- digging ----------------------------------------------------------------------------------------------------

	private void startDig(BlockPos pos) {
		digging = pos;
		digStarted = false;
		digReach = new Reach(runner, pos);
		go(Step.DIG);
	}

	private ActionResult tickDig(Minecraft mc, LocalPlayer player) {
		BlockState state = mc.level.getBlockState(digging);
		if (state.isAir() || (state.canBeReplaced() && !state.getFluidState().isEmpty())) {
			stopDigging(mc);
			if (current != null && current.clear() && current.pos().equals(digging)) {
				cleared++;
				progressed();
				// a way opened: spots it could not get to before may be in reach along it now
				deferred.clear();
				pending.remove(current);
			}
			return go(step == Step.DIG && exiting ? Step.EXIT : Step.NEXT);
		}
		if (stepTicks > DIG_LIMIT_TICKS) {
			stopDigging(mc);
			if (current != null && current.pos().equals(digging)) {
				skip(current, "could not break " + BuiltInRegistries.BLOCK.getKey(state.getBlock()));
				pending.remove(current);
			} else {
				leftStanding(mc, digging);
				scaffold.remove(digging);
				pillar.remove(digging);
			}
			return go(step == Step.DIG && exiting ? Step.EXIT : Step.NEXT);
		}
		if (footingNav) {
			// walking off the block it stood on, to break it from beside it
			if (runner.navigator().poll().phase() == Navigator.Phase.RUNNING) {
				return null;
			}
			runner.navigator().cancel();
			footingNav = false;
		}
		if (!digStarted || !Reach.inReach(player, digging)) {
			switch (digReach.tick(mc, player)) {
				case RUNNING -> {
					return null;
				}
				case FAILED -> {
					stopDigging(mc);
					if (current != null && current.pos().equals(digging)) {
						if (current.clear() && pending.stream().anyMatch(target -> target.clear() && target != current && !deferred.contains(target.pos()))) {
							// no way to it yet: other spots to clear first (the floor of a way two high, dug a column at a time
							// as a player digs a corridor), then this one again once one of them has opened the way
							deferred.add(current.pos());
							attempts.merge(current.pos(), -1, Integer::sum);
							return go(step == Step.DIG && exiting ? Step.EXIT : Step.NEXT);
						}
						String noClimb = current.clear() ? climbToClear(mc, player) : "";
						if (noClimb == null) {
							return null;
						}
						skip(current, digReach.failure() + noClimb);
						pending.remove(current);
					} else {
						leftStanding(mc, digging);
						scaffold.remove(digging);
					}
					return go(step == Step.DIG && exiting ? Step.EXIT : Step.NEXT);
				}
				case IN_REACH -> {
				}
			}
		}
		if (!digStarted && Footing.dropIfBroken(mc.level, player, digging) > Footing.SAFE_DROP) {
			return offTheBlock(mc, player);
		}
		dig(mc, player, digging, !digStarted);
		breakingTicks++;
		digStarted = true;
		return null;
	}

	/** Walking to a spot beside the block being broken, off it (it stood on it over a drop). */
	private boolean footingNav;
	/** The block it last walked off to break (once per block). */
	private BlockPos footingTried;

	/**
	 * Standing on the block to break over a drop deeper than is safe (the rim of a roof): once per block, to a spot from
	 * which breaking it leaves firm ground underfoot, as a player steps aside; with none it gets to, the block is passed
	 * over, saying why (the game would refuse the break anyway).
	 */
	private ActionResult offTheBlock(Minecraft mc, LocalPlayer player) {
		Navigator nav = runner.navigator();
		if (nav != null && !digging.equals(footingTried)) {
			footingTried = digging;
			BlockPos feet = player.blockPosition();
			List<BlockPos> spots = Footing.standingSpots(mc.level, player, digging, Reach.reach(player)).stream().filter(spot -> !spot.equals(feet)).toList();
			if (!spots.isEmpty()) {
				ActionRunner.releaseMovement(mc);
				nav.goToAny(spots);
				footingNav = true;
				return null;
			}
		}
		int drop = Footing.dropIfBroken(mc.level, player, digging);
		stopDigging(mc);
		if (current != null && current.pos().equals(digging)) {
			skip(current, Footing.standingOn(mc.level, digging, drop));
			pending.remove(current);
		} else {
			scaffold.remove(digging);
		}
		return go(step == Step.DIG && exiting ? Step.EXIT : Step.NEXT);
	}

	private static void dig(Minecraft mc, LocalPlayer player, BlockPos pos, boolean start) {
		BlockState state = mc.level.getBlockState(pos);
		Vec3 center = Vec3.atCenterOf(pos);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (start) {
			int tool = Inventories.bestTool(player, state);
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			} else {
				Inventories.sparePoorTool(player, state);
			}
			mc.gameMode.startDestroyBlock(pos, face);
		} else {
			mc.gameMode.continueDestroyBlock(pos, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	private void stopDigging(Minecraft mc) {
		if (digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		digStarted = false;
		if (digReach != null) {
			digReach.stop(mc);
		}
	}

	// ---- pillar -----------------------------------------------------------------------------------------------------

	/** Walk to the spot chosen for the current block, then place it (or climb first); if the walk fails, place the ordinary way. */
	private ActionResult tickGoClimb(Minecraft mc, LocalPlayer player) {
		if ((feetAt(player).equals(climbSpot) && player.onGround()) || (!climbAfter && !toPerch && !keepSide && Reach.inReach(player, current.pos()))) {
			fromPillar = false;
			ActionRunner.releaseMovement(mc);
			if (runner.navigator() != null) {
				runner.navigator().cancel();
			}
			if (toPerch) {
				return go(Step.NEXT);
			}
			if (climbAfter && (!Reach.inReach(player, current.pos()) || current.block() == null && !supported(mc.level, current.pos()))) {
				// a step's first block (nothing beside it yet) goes against the pillar's side: up to it even when in reach
				return startClimb(player);
			}
			return work();
		}
		Navigator nav = runner.navigator();
		Navigator.Phase phase = nav == null || !climbNav ? null : nav.poll().phase();
		if ((stepTicks > GO_CLIMB_LIMIT_TICKS || phase == Navigator.Phase.FAILED) && fromPillar) {
			unreachableFrom.put(climbSpot, mcPlayerY());
			fromPillar = false;
			ActionRunner.releaseMovement(mc);
			if (nav != null) {
				nav.cancel();
			}
			return go(Step.NEXT);
		}
		if (stepTicks > GO_CLIMB_LIMIT_TICKS || phase == Navigator.Phase.FAILED) {
			// a spot it cannot walk to (up on a roof, behind a wall): not chosen again in this build
			unreachableFrom.put(climbSpot, mcPlayerY());
			noWalkFrom(mc.level, player, climbSpot);
			ActionRunner.releaseMovement(mc);
			if (nav != null) {
				nav.cancel();
			}
			boolean onOwnStep = stepBlocks.contains(player.blockPosition().below());
			if (pillar.isEmpty() && stepDowns < MAX_STEP_DOWNS && (onOwnStep ? climbSpot.getY() < player.getBlockY()
				: player.getBlockY() - current.pos().getY() > Footing.SAFE_DROP && StepDown.wanted(player, climbSpot, scaffoldItem(player)))) {
				// every way down from up here is a longer drop than is safe (or it is on its way down on its own steps): down on
				// carried blocks, then walk again
				unreachableFrom.remove(climbSpot);
				stepDowns++;
				stepDown.begin(climbSpot);
				return go(Step.STEP_DOWN);
			}
			return walkFailed(mc, player);
		}
		if (nav != null && !climbNav) {
			climbNav = true;
			if (fromPillar) {
				nav.allowGapJumps(true);
			}
			nav.goTo(climbSpot, 0);
		} else if (nav == null || phase == Navigator.Phase.DONE) {
			ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(climbSpot), 0.2);
		}
		return null;
	}

	/**
	 * The spot the feet stand in, as the spots to stand on are counted: over a block lower than a full one (a bottom slab,
	 * a stair, a path) the one above it, though the player's block position is that block's.
	 */
	private static BlockPos feetAt(LocalPlayer player) {
		return BlockPos.containing(player.getX(), player.getY() + 0.5, player.getZ());
	}

	/**
	 * How high the top of what the feet stand on must be (of a block) for a jump from it to clear a block put under them:
	 * a jump rises about 1.25, and the block's top is a full block over that one's.
	 */
	private static final double LOWEST_TO_PILLAR_FROM = 0.8;

	/** The walk to the spot chosen for the current block failed: climb from elsewhere, or place the ordinary way. */
	private ActionResult walkFailed(Minecraft mc, LocalPlayer player) {
		if (pillar.isEmpty() && current.block() != null && !current.clear() && stranded(mc.level, player) && fromThisFloor(mc.level, player)) {
			// no way down from up here, but the spot it could not get to was not the only one: one on this floor has it in reach
			return null;
		}
		if (pillar.isEmpty() && !current.clear() && stranded(mc.level, player)) {
			// no way down from up here: the walks down to pillar up from the ground all fail the same way
			PiAgentClient.LOG.info("pi-agent build: could not get to {} to place {}; no way down from {}", climbSpot.toShortString(), current.pos().toShortString(),
				standingAt(mc.level, player).toShortString());
			if (current.block() != null) {
				skip(current, strandedWhy(mc.level, player));
				pending.remove(current);
			}
			return go(Step.NEXT);
		}
		BlockPos pillarFrom = scaffoldItem(player) == null ? null : climbSpot(mc.level, player, current.pos(), current.clear());
		if (pillarFrom != null && player.getBlockY() - pillarFrom.getY() > Footing.SAFE_DROP) {
			// on the ground far below: no more walkable than the spot that just failed
			pillarFrom = null;
		}
		PiAgentClient.LOG.info("pi-agent build: could not get to {} to place {}; {}", climbSpot.toShortString(), current.pos().toShortString(),
			pillarFrom == null ? "placing the ordinary way" : "pillaring up from " + pillarFrom.toShortString());
		if (pillarFrom != null && current.pos().getY() > pillarFrom.getY() + 1) {
			climbSpot = pillarFrom;
			climbAfter = true;
			climbNav = false;
			climbStall = 0;
			stepTicks = 0;
			return null;
		}
		return work();
	}

	private static final int MAX_STEP_DOWNS = 8;
	private final StepDown stepDown;
	private int stepDowns;

	/** Down a drop deeper than is safe on carried blocks (kept as scaffolding, taken down at the end), then the walk again. */
	private ActionResult tickStepDown(Minecraft mc, LocalPlayer player) {
		StepDown.Result result = stepDown.tick(mc, player, scaffoldItem(player));
		for (BlockPos pos : stepDown.placed()) {
			if (!stepBlocks.contains(pos)) {
				scaffold.add(pos);
				putUpForItself(mc, pos);
			}
		}
		scaffold.removeIf(pos -> stepBlocks.contains(pos) && !stepDown.placed().contains(pos));
		stepBlocks.clear();
		stepBlocks.addAll(stepDown.placed());
		return switch (result) {
			case RUNNING -> null;
			case STEPPED -> {
				climbNav = false;
				yield go(Step.GO_CLIMB);
			}
			case FAILED -> {
				PiAgentClient.LOG.info("pi-agent build: no step down toward {}: {}", climbSpot.toShortString(), stepDown.failure());
				stepDown.stop(mc);
				stepDowns = MAX_STEP_DOWNS;
				unreachableFrom.put(climbSpot, mcPlayerY());
				yield walkFailed(mc, player);
			}
		};
	}

	/** Blocks of the steps down that stand now (scaffolding). */
	private final Set<BlockPos> stepBlocks = new HashSet<>();

	/** Walking could not get to it from about this height (from up on a roof it may be a step away). */
	private boolean unreachable(BlockPos stand, LocalPlayer player) {
		Integer from = unreachableFrom.get(stand);
		return from != null && Math.abs(from - player.getBlockY()) < 2;
	}

	private static int mcPlayerY() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? 0 : player.getBlockY();
	}

	/** Walking from the top of its pillar to a spot at the same height (the step off). */
	private boolean fromPillar;
	private boolean descendNav;
	private int lastStepOffY = Integer.MIN_VALUE;

	/**
	 * A spot at the player's own height, walkable from where it stands up on its pillar (on a roof or on the build's own
	 * top, not on the pillar), from which the block is in reach; the nearest, or null.
	 */
	private BlockPos levelSpot(ClientLevel level, LocalPlayer player, BlockPos pos) {
		BlockPos feet = player.blockPosition();
		BlockPos best = null;
		double reach = Reach.reach(player) - 0.3;
		Target target = planned.get(pos);
		boolean breaking = target != null && target.clear();
		Set<BlockPos> walk = walkableFrom(level, feet, 6);
		for (int dx = -5; dx <= 5; dx++) {
			for (int dz = -5; dz <= 5; dz++) {
				BlockPos stand = feet.offset(dx, 0, dz);
				if ((dx == 0 && dz == 0) || !walk.contains(stand) || pillar.contains(stand.below())
					|| unreachable(stand, player) || stand.equals(pos) || stand.above().equals(pos) || placingAt(stand) && !lowAt(level, stand) || placingAt(stand.above())
					|| clearingAt(stand) || clearingAt(stand.below())) {
					continue;
				}
				Vec3 eye = new Vec3(stand.getX() + 0.5, stand.getY() + player.getEyeHeight(), stand.getZ() + 0.5);
				if (eye.distanceTo(Vec3.atCenterOf(pos)) > reach || (breaking && Reach.blockingSight(level, player, eye, pos) != null)) {
					continue;
				}
				if (best == null || stand.distSqr(feet) < best.distSqr(feet)) {
					best = stand;
				}
			}
		}
		return best;
	}

	/**
	 * The spots that a walk from {@code from} gets to over spots to stand on, one beside another, a step up or down or a
	 * jump over a gap of one at a time (not over a wider gap: up on a pillar, a floor across a gap of two is a jump there
	 * and none back; game test build-tower-courses on a plinth two high, before: over a gap of two onto a tower's top, 21
	 * up, and the pillar left standing), within {@code range} across and two up or down.
	 */
	private static Set<BlockPos> walkableFrom(ClientLevel level, BlockPos from, int range) {
		Set<BlockPos> seen = new HashSet<>();
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
		seen.add(from);
		queue.add(from);
		while (!queue.isEmpty()) {
			BlockPos at = queue.poll();
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos beside = at.relative(direction);
				if (Math.abs(beside.getX() - from.getX()) > range || Math.abs(beside.getZ() - from.getZ()) > range) {
					continue;
				}
				BlockPos next = null;
				if (standable(level, beside)) {
					next = beside;
				} else if (standable(level, beside.above()) && free(level, at.above(2))) {
					next = beside.above();
				} else if (free(level, beside) && free(level, beside.above()) && standable(level, beside.below())) {
					next = beside.below();
				} else if (free(level, beside) && free(level, beside.above()) && free(level, beside.above(2)) && standable(level, beside.relative(direction))) {
					// a gap of one at the same height: a jump either way (a roof's rim taken off between the pillar and the roof)
					next = beside.relative(direction);
				}
				if (next == null || Math.abs(next.getY() - from.getY()) > 2 || seen.contains(next)) {
					continue;
				}
				seen.add(next);
				queue.add(next);
			}
		}
		return seen;
	}

	/** Spots to stand on that walking could not get to in this build, with the height (feet y) it was tried from. */
	private final java.util.Map<BlockPos, Integer> unreachableFrom = new java.util.HashMap<>();

	/**
	 * Temporary blocks put out sideways from the top of the current pillar, at its height, to stand on (as a player bridges
	 * along a wall up high rather than coming down and climbing again a few blocks on): at most {@link #MAX_BRIDGE} a
	 * pillar, each put in from the pillar's top and taken down from there before the way down.
	 */
	private final List<BlockPos> bridge = new ArrayList<>();
	private int bridgePut;
	private static final int MAX_BRIDGE = 3;

	/**
	 * Up a pillar with nothing in reach and nowhere at this height to step off to: the next block of a bridge out from the
	 * pillar's top toward a block still to place, when at most the bridge's blocks left get it in reach from the bridge's end
	 * (back onto the pillar first to put it in, when off it). False when no block to place is got in reach that way.
	 */
	private boolean bridgeAlong(ClientLevel level, LocalPlayer player, List<Target> candidates, boolean onPillar) {
		Item item = scaffoldItem(player);
		int left = MAX_BRIDGE - bridgePut;
		if (left <= 0 || item == null || !player.onGround()) {
			return false;
		}
		BlockPos top = pillar.get(pillar.size() - 1);
		double reach = Reach.reach(player) - 0.3;
		for (Target target : candidates.subList(0, Math.min(24, candidates.size()))) {
			if (target.clear() || !supported(level, target.pos()) || heldForWayBack.contains(target.pos())) {
				continue;
			}
			List<BlockPos> path = bridgeTo(level, player, top, target.pos(), left, reach);
			BlockPos next = path == null ? null : path.stream().filter(pos -> !bridge.contains(pos)).findFirst().orElse(null);
			if (next == null) {
				continue;
			}
			current = target;
			if (!onPillar) {
				// on the bridge's end: back onto the pillar to put the next block of it in from there
				climbSpot = top.above();
				climbAfter = false;
				climbNav = false;
				fromPillar = true;
				toPerch = true;
				go(Step.GO_CLIMB);
				return true;
			}
			PiAgentClient.LOG.info("pi-agent build: up at {} for {}: a bridge of {} at {} to work from", player.blockPosition().toShortString(), target.pos().toShortString(),
				path.size(), next.toShortString());
			bridge.add(next);
			bridgePut++;
			current = new Target(next, null, item);
			placeTask = place(next, item);
			go(Step.PLACE);
			return true;
		}
		return false;
	}

	/**
	 * The shortest bridge out from the pillar's top {@code top} at its height (spots beside one another, the bridge's blocks
	 * that stand counting nothing, at most {@code left} new ones), from the far end of which {@code pos} is within
	 * {@code reach} of the eyes; null if none.
	 */
	private List<BlockPos> bridgeTo(ClientLevel level, LocalPlayer player, BlockPos top, BlockPos pos, int left, double reach) {
		Vec3 center = Vec3.atCenterOf(pos);
		Map<BlockPos, BlockPos> cameFrom = new HashMap<>();
		Map<BlockPos, Integer> cost = new HashMap<>();
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
		cost.put(top, 0);
		queue.add(top);
		while (!queue.isEmpty()) {
			BlockPos at = queue.poll();
			int here = cost.get(at);
			if (!at.equals(top) && new Vec3(at.getX() + 0.5, at.getY() + 1 + player.getEyeHeight(), at.getZ() + 0.5).distanceTo(center) <= reach) {
				List<BlockPos> path = new ArrayList<>();
				for (BlockPos back = at; !back.equals(top); back = cameFrom.get(back)) {
					path.add(0, back);
				}
				return path;
			}
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos next = at.relative(direction);
				if (cost.containsKey(next) || Math.abs(next.getX() - top.getX()) > MAX_BRIDGE || Math.abs(next.getZ() - top.getZ()) > MAX_BRIDGE) {
					continue;
				}
				boolean standing = bridge.contains(next) && !free(level, next);
				if (!standing && (here + 1 > left || !bridgeSpotOk(level, player, top, next))) {
					continue;
				}
				if (!free(level, next.above()) || !free(level, next.above(2)) || targetSpots.contains(next.above()) || targetSpots.contains(next.above(2))) {
					continue;
				}
				cameFrom.put(next, at);
				cost.put(next, standing ? here : here + 1);
				if (standing) {
					queue.addFirst(next);
				} else {
					queue.addLast(next);
				}
			}
		}
		return null;
	}

	/**
	 * A spot a block of the bridge may go in: one a temporary block may go in, in reach from the pillar's top, within the
	 * box picked up from afterwards, and every column within two of it (not the pillar's, not a wall at its height) open down
	 * to ground within a step of the pillar's foot: what falls when it is taken down scatters a block or two as it falls (game
	 * test build-tower-courses on a plinth two high: dirt from a bridge 18 up on the plinth's top, out of anyone's reach)
	 * and lands where the pick-up afterwards walks, not on a roof or a ledge out of the way.
	 */
	private boolean bridgeSpotOk(ClientLevel level, LocalPlayer player, BlockPos top, BlockPos spot) {
		if (!bridgeable(level, player, spot) || spot.getX() < area.minX - 3 || spot.getX() + 1 > area.maxX + 3 || spot.getZ() < area.minZ - 3 || spot.getZ() + 1 > area.maxZ + 3) {
			return false;
		}
		Vec3 eye = new Vec3(top.getX() + 0.5, top.getY() + 1 + player.getEyeHeight(), top.getZ() + 0.5);
		if (eye.distanceTo(Vec3.atCenterOf(spot)) > Reach.reach(player)) {
			return false;
		}
		int foot = pillar.get(0).getY();
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				BlockPos column = spot.offset(dx, 0, dz);
				if (column.getX() == top.getX() && column.getZ() == top.getZ() || !free(level, column) || !free(level, column.above())) {
					// its pillar, or a wall at this height: nothing falling from the spot comes to rest there
					continue;
				}
				// a drop falls a block or two aside as it goes down: wherever it comes to rest, the ground about as high as the
				// pillar's foot
				int y = spot.getY() - 1;
				while (y >= foot - 3 && free(level, column.atY(y)) && level.getFluidState(column.atY(y)).isEmpty()) {
					y--;
				}
				if (y < foot - 2 || y > foot || !level.getFluidState(column.atY(y)).isEmpty()) {
					return false;
				}
			}
		}
		return true;
	}

	/** Blocks of the bridge still standing, the furthest from the eyes first; those it cannot break from here go on the litter list. */
	private BlockPos bridgeLeft(Minecraft mc, LocalPlayer player) {
		BlockPos furthest = null;
		for (BlockPos pos : List.copyOf(bridge)) {
			if (free(mc.level, pos)) {
				continue;
			}
			if (!Reach.inReach(player, pos) || !breakableFromHere(mc.level, player, pos)) {
				leftStanding(mc, pos);
				bridge.remove(pos);
				continue;
			}
			if (furthest == null || Vec3.atCenterOf(pos).distanceToSqr(player.getEyePosition()) > Vec3.atCenterOf(furthest).distanceToSqr(player.getEyePosition())) {
				furthest = pos;
			}
		}
		return furthest;
	}

	/**
	 * The height (feet) on the current pillar it last looked for a floor to step off onto from (once at each height it
	 * climbs to: a pillar up for a roof's rim gets to where the roof's top is in reach a block or two higher than its first
	 * stop), and whether it climbed on up the pillar for one.
	 */
	private int perchedAt = Integer.MIN_VALUE;
	private boolean perchClimbed;
	/** Walking to such a floor (not stopping on the way when the block it is for comes into reach). */
	private boolean toPerch;

	/**
	 * A spot at the player's height up on its pillar, walkable from it (not on the pillar, not a spot of the build, not over a
	 * gap), from which at least twice as many of the blocks still to place are in reach as from the pillar, and at least
	 * {@link #PERCH_MIN} or, with fewer still to place, all of them (a few blocks of a course round a tower's floor are
	 * placed from the floor, not each from a pillar of its own: live, 2026-11-27, calls of 3 to 5 blocks 16 to 21 up): the
	 * most such, the nearest of equals; null if none.
	 */
	private BlockPos perch(ClientLevel level, LocalPlayer player, List<Target> candidates, boolean higher) {
		List<Target> placing = candidates.stream().filter(target -> !target.clear()).toList();
		if (placing.isEmpty()) {
			return null;
		}
		double reach = Reach.reach(player) - 0.3;
		int here = inReachFrom(level, player, player.getEyePosition(), placing, reach);
		BlockPos feet = player.blockPosition();
		BlockPos best = null;
		int bestCount = Math.max(Math.min(PERCH_MIN, placing.size()) - 1, 2 * here - 1);
		// up to a few blocks higher too (on up the pillar first): the top of a roof from a pillar that only reached its eaves
		int up = 0;
		while (higher && up < PERCH_CLIMB && pillar.size() + up < MAX_PILLAR && free(level, feet.above(up + 2)) && !targetSpots.contains(feet.above(up + 1))) {
			up++;
		}
		for (int dy = 0; dy <= up; dy++) {
			Set<BlockPos> walk = walkableFrom(level, feet.above(dy), 4);
			for (int dx = -4; dx <= 4; dx++) {
				for (int dz = -4; dz <= 4; dz++) {
					BlockPos stand = feet.offset(dx, dy, dz);
					if ((dx == 0 && dz == 0) || !walk.contains(stand) || pillar.contains(stand.below())
						|| unreachable(stand, player) || placingAt(stand) && !lowAt(level, stand) || placingAt(stand.above()) || clearingAt(stand) || clearingAt(stand.below())) {
						continue;
					}
					int count = inReachFrom(level, player, new Vec3(stand.getX() + 0.5, stand.getY() + player.getEyeHeight(), stand.getZ() + 0.5), placing, reach);
					if (count > bestCount || (count == bestCount && best != null && stand.distSqr(feet) < best.distSqr(feet))) {
						best = stand;
						bestCount = count;
					}
				}
			}
		}
		return best;
	}

	private static final int PERCH_MIN = 8;
	/** How much higher up its pillar it looks for a floor to work from. */
	private static final int PERCH_CLIMB = 5;
	/** Climbing on up the pillar to this height (feet) to step off onto a floor there; MIN_VALUE when not. */
	private int perchClimbY = Integer.MIN_VALUE;

	/** How many of the spots are within reach of eyes at {@code eye}, and in sight from there. */
	private static int inReachFrom(ClientLevel level, LocalPlayer player, Vec3 eye, List<Target> targets, double reach) {
		int count = 0;
		for (Target target : targets) {
			if (eye.distanceTo(Vec3.atCenterOf(target.pos())) <= reach && Reach.blockingSight(level, player, eye, target.pos()) == null) {
				count++;
			}
		}
		return count;
	}

	/**
	 * Off its pillar on a floor at the height of the pillar's top: placing this block (at the height of the feet or the
	 * head up there) would leave no walkable way back onto the pillar, so it is held back and placed from the pillar on
	 * the way down.
	 */
	private boolean cutsWayBack(ClientLevel level, LocalPlayer player, BlockPos pos) {
		if (pillar.isEmpty()) {
			return false;
		}
		BlockPos top = pillar.get(pillar.size() - 1).above();
		int y = top.getY();
		if ((pos.getY() != y && pos.getY() != y + 1) || player.getBlockY() != y) {
			return false;
		}
		BlockPos from = player.blockPosition();
		if (!wayTo(level, from, top, null)) {
			// no way back as it is: nothing to keep open
			return false;
		}
		boolean cuts = !wayTo(level, from, top, new BlockPos(pos.getX(), y, pos.getZ()));
		if (cuts) {
			heldForWayBack.add(pos);
		}
		return cuts;
	}

	/** Spots held back so as not to cut off the way back onto the pillar: placed from it on the way down. */
	private final Set<BlockPos> heldForWayBack = new HashSet<>();

	/** A walk on one level from {@code from} to {@code to} over spots one can stand on, not through {@code blocked}. */
	private boolean wayTo(ClientLevel level, BlockPos from, BlockPos to, BlockPos blocked) {
		Set<BlockPos> seen = new HashSet<>();
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
		queue.add(from);
		seen.add(from);
		while (!queue.isEmpty()) {
			BlockPos at = queue.poll();
			if (at.equals(to)) {
				return true;
			}
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos next = at.relative(direction);
				if (Math.abs(next.getX() - from.getX()) > WAY_BACK_RANGE || Math.abs(next.getZ() - from.getZ()) > WAY_BACK_RANGE || next.equals(blocked)
					|| !seen.add(next) || !(next.equals(to) || standable(level, next))) {
					continue;
				}
				queue.add(next);
			}
		}
		return false;
	}

	private static final int WAY_BACK_RANGE = 16;

	/** Walking to the spot chosen to place the current block from (keeping to the side of the way down), not stopping on the way once in reach. */
	private boolean keepSide;

	/**
	 * Up on a floor (an old roof getting walls, a storey) with a way down on foot (a ladder, a drop of no more than three),
	 * a block at the height of the feet or the head there that would cut spots of the floor off from that way: the spot to
	 * place it from on the side of the way down (where it stands, when that is such a spot in reach). Null when the block
	 * cuts nothing off, it is not up high on a floor with a way down, or no spot in reach is on that side.
	 */
	private BlockPos sideOfWayDown(ClientLevel level, LocalPlayer player, BlockPos pos) {
		BlockPos feet = standingAt(level, player);
		int y = feet.getY();
		if ((pos.getY() != y && pos.getY() != y + 1) || !upHigh(level, feet)) {
			return null;
		}
		Target target = planned.get(pos);
		if (target != null && !target.clear() && target.block().defaultBlockState().is(net.minecraft.tags.BlockTags.CLIMBABLE)) {
			// a ladder is a way through, not a wall
			return null;
		}
		BlockPos blocked = new BlockPos(pos.getX(), y, pos.getZ());
		Set<BlockPos> all = towardWayDown(level, feet, null);
		if (!all.contains(feet)) {
			return null;
		}
		Set<BlockPos> kept = towardWayDown(level, feet, blocked);
		if (all.stream().allMatch(spot -> spot.equals(blocked) || kept.contains(spot))) {
			return null;
		}
		if (kept.contains(feet) && Reach.inReach(player, pos)) {
			return feet;
		}
		BlockPos side = nearestInReach(level, player, kept, pos);
		if (side == null) {
			PiAgentClient.LOG.info("pi-agent build: {} would cut {} off from the way down, and no spot on its side has it in reach", pos.toShortString(), feet.toShortString());
		}
		return side;
	}

	/** Of these spots to stand on, the nearest from which {@code pos} is in reach (not in its column, not a spot of the build); null if none. */
	private BlockPos nearestInReach(ClientLevel level, LocalPlayer player, Set<BlockPos> spots, BlockPos pos) {
		double reach = Reach.reach(player) - 0.3;
		BlockPos feet = player.blockPosition();
		BlockPos best = null;
		for (BlockPos spot : spots) {
			if ((spot.getX() == pos.getX() && spot.getZ() == pos.getZ()) || placingAt(spot) && !lowAt(level, spot) || placingAt(spot.above()) || unreachable(spot, player)) {
				continue;
			}
			Vec3 eye = new Vec3(spot.getX() + 0.5, spot.getY() + player.getEyeHeight(), spot.getZ() + 0.5);
			if (eye.distanceTo(Vec3.atCenterOf(pos)) <= reach && (best == null || spot.distSqr(feet) < best.distSqr(feet))) {
				best = spot;
			}
		}
		return best;
	}

	/** The spots of the floor at {@code center}'s height (within {@link #WAY_BACK_RANGE}) from which a walk on it, not through {@code blocked}, gets to a way down. */
	private Set<BlockPos> towardWayDown(ClientLevel level, BlockPos center, BlockPos blocked) {
		List<BlockPos> exits = new ArrayList<>();
		for (int dx = -WAY_BACK_RANGE; dx <= WAY_BACK_RANGE; dx++) {
			for (int dz = -WAY_BACK_RANGE; dz <= WAY_BACK_RANGE; dz++) {
				BlockPos at = center.offset(dx, 0, dz);
				if (!at.equals(blocked) && passable(level, at) && wayDownFrom(level, at, blocked)) {
					exits.add(at);
				}
			}
		}
		return flood(level, center, exits, blocked);
	}

	/** The spots of one floor a walk from {@code starts} gets to (within {@link #WAY_BACK_RANGE} of {@code center}), not through {@code blocked}. */
	private static Set<BlockPos> flood(ClientLevel level, BlockPos center, List<BlockPos> starts, BlockPos blocked) {
		Set<BlockPos> seen = new HashSet<>(starts);
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>(starts);
		while (!queue.isEmpty()) {
			BlockPos at = queue.poll();
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos next = at.relative(direction);
				if (Math.abs(next.getX() - center.getX()) > WAY_BACK_RANGE || Math.abs(next.getZ() - center.getZ()) > WAY_BACK_RANGE || next.equals(blocked)
					|| seen.contains(next) || !passable(level, next)) {
					continue;
				}
				seen.add(next);
				queue.add(next);
			}
		}
		return seen;
	}

	private static boolean climbable(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).is(net.minecraft.tags.BlockTags.CLIMBABLE);
	}

	/** A spot of a floor a walk goes through: one to stand in, or a ladder's (in it, or over or under it with nothing else in the way). */
	private static boolean passable(ClientLevel level, BlockPos pos) {
		return standable(level, pos) || climbable(level, pos)
			|| free(level, pos) && (climbable(level, pos.below()) && (free(level, pos.above()) || climbable(level, pos.above())) || climbable(level, pos.above()));
	}

	/** A way down from this spot on foot: a ladder (or the like) in it, under it or beside it, or an open spot beside it with a floor one to three blocks down. */
	private static boolean wayDownFrom(ClientLevel level, BlockPos at, BlockPos blocked) {
		if (climbable(level, at) || climbable(level, at.below())) {
			return true;
		}
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos next = at.relative(direction);
			if (next.equals(blocked)) {
				continue;
			}
			if (climbable(level, next)) {
				return true;
			}
			if (!free(level, next) || !free(level, next.above())) {
				continue;
			}
			for (int down = 1; down <= Footing.SAFE_DROP + 1; down++) {
				if (!free(level, next.below(down))) {
					if (down > 1) {
						return true;
					}
					break;
				}
			}
		}
		return false;
	}

	/** Feet more than a safe drop over the natural ground under them (up on a roof, a wall, a storey). */
	private static boolean upHigh(ClientLevel level, BlockPos feet) {
		int ground = Terrain.groundY(level, feet.getX(), feet.getZ(), feet.getY() - 1, true);
		return ground == Integer.MIN_VALUE || feet.getY() - (ground + 1) > Footing.SAFE_DROP;
	}

	/**
	 * Up high in the build (a storey going up on a house) with a walkable way down from where it stands (the ladder inside):
	 * not shut in, though inside the build's outline; getting out through the wall would leave it on the eave outside.
	 */
	private boolean wayDownFromHere(ClientLevel level, LocalPlayer player) {
		BlockPos feet = standingAt(level, player);
		return upHigh(level, feet) && towardWayDown(level, feet, null).contains(feet);
	}

	/**
	 * Up high on a floor with no way down: the floor shows none ({@link #floorShowsNoWayDown}) and pathfinding found no
	 * walk off it either (or there is no pathfinding).
	 */
	private boolean stranded(ClientLevel level, LocalPlayer player) {
		BlockPos feet = standingAt(level, player);
		if (!floorShowsNoWayDown(level, player)) {
			return false;
		}
		// the floor shows no way down, but a walk may know one it does not (over a rim and down a stair, slabs, a ladder round
		// a corner): stuck only once pathfinding from this floor found no way either (live, 2026-11-17: skipped as "no way
		// down", and a move_to walked down 14 s later in 3 s)
		return runner.navigator() == null || noWalkDown.contains(feet);
	}

	/**
	 * Up high on a floor that shows no way down: none on foot from anywhere a walk on it gets to (a drop of three or less, a
	 * ladder), and no step down on carried blocks (no edge with something under it to put one against, or nothing carried).
	 */
	private boolean floorShowsNoWayDown(ClientLevel level, LocalPlayer player) {
		BlockPos feet = standingAt(level, player);
		if (!upHigh(level, feet) || flood(level, feet, List.of(feet), null).stream().anyMatch(spot -> wayDownFrom(level, spot, null))) {
			return false;
		}
		return scaffoldItem(player) == null || !stepDown.possible(level, player);
	}

	/**
	 * A walk by pathfinding to {@code to} failed: on a floor that shows no way down, that floor is one with none (until the
	 * build ends), and {@code to} is said as where it found no way to.
	 */
	private void noWalkFrom(ClientLevel level, LocalPlayer player, BlockPos to) {
		if (pillar.isEmpty() && runner.navigator() != null && floorShowsNoWayDown(level, player)) {
			noWalkDown.addAll(floorHere(level, player));
			noWalkTo = to;
		}
	}

	/** Spots of floors pathfinding found no way down from, and where to. */
	private final Set<BlockPos> noWalkDown = new HashSet<>();
	private BlockPos noWalkTo;

	/**
	 * Stranded ({@link #stranded}): a spot on this floor (the spots a walk on it gets to), to place {@code pos} from (in reach
	 * of it, or a column open above to pillar up in); null if none.
	 */
	private FloorSpot onThisFloor(ClientLevel level, LocalPlayer player, BlockPos pos, Set<BlockPos> floor) {
		BlockPos spot = nearestInReach(level, player, floor, pos);
		if (spot != null) {
			return new FloorSpot(spot, false);
		}
		BlockPos from = scaffoldItem(player) == null ? null : climbSpot(level, player, pos);
		if (from != null && floor.contains(from) && pos.getY() > from.getY() + 1) {
			return new FloorSpot(from, true);
		}
		return null;
	}

	private record FloorSpot(BlockPos at, boolean climb) {
	}

	/**
	 * Stuck on a floor with no way down, the walk or the reach for the current block having failed: to another spot on
	 * this floor it is in reach from (or a column of it to climb in), as a player looks round the floor it stands on
	 * before giving a block up (live, 2026-11-25: blocks skipped as "no way down", then placed by hand from the floor).
	 * At most {@link #MAX_FLOOR_TRIES} times a block; false when there is none.
	 */
	private boolean fromThisFloor(ClientLevel level, LocalPlayer player) {
		if (floorTries.merge(current.pos(), 1, Integer::sum) > MAX_FLOOR_TRIES) {
			return false;
		}
		FloorSpot spot = onThisFloor(level, player, current.pos(), floorHere(level, player));
		if (spot == null || !spot.climb() && spot.at().equals(standingAt(level, player))) {
			return false;
		}
		PiAgentClient.LOG.info("pi-agent build: no way down from {}: {} {} from {} on this floor", standingAt(level, player).toShortString(), spot.climb() ? "climbing for" : "placing",
			current.pos().toShortString(), spot.at().toShortString());
		climbSpot = spot.at();
		climbAfter = spot.climb();
		climbNav = false;
		climbStall = 0;
		go(Step.GO_CLIMB);
		keepSide = !spot.climb();
		return true;
	}

	private final Map<BlockPos, Integer> floorTries = new HashMap<>();
	private static final int MAX_FLOOR_TRIES = 2;

	/** Where it stood when it last set aside what a floor it is stuck on cannot reach. */
	private BlockPos prunedAt;

	/** The spots of the floor the player stands on that a walk on it gets to. */
	private static Set<BlockPos> floorHere(ClientLevel level, LocalPlayer player) {
		BlockPos feet = standingAt(level, player);
		return flood(level, feet, List.of(feet), null);
	}

	/** What was checked to find the player stuck up on its floor ({@link #stranded}), as the reason for what it cannot reach. */
	private String strandedWhy(ClientLevel level, LocalPlayer player) {
		BlockPos feet = standingAt(level, player);
		int ground = Terrain.groundY(level, feet.getX(), feet.getZ(), feet.getY() - 1, true);
		String walk = runner.navigator() == null ? "no pathfinding to look for a walk down"
			: "pathfinding found no walk " + (noWalkTo == null ? "off it" : "from it to " + noWalkTo.toShortString());
		return "out of reach: no way down found from the floor the player is on (" + walk + ", every edge a drop of more than " + Footing.SAFE_DROP + ", "
			+ (scaffoldItem(player) == null ? "no blocks carried to step down on" : "nothing under the edges to put a block against to step down on") + "), "
			+ (ground == Integer.MIN_VALUE ? "" : (feet.getY() - ground - 1) + " blocks up ") + "at " + feet.toShortString();
	}

	/** The spot the player stands in, or the one under it while it is in the air (a jump on the way). */
	private static BlockPos standingAt(ClientLevel level, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		for (int down = 0; down <= 2; down++) {
			if (passable(level, feet.below(down))) {
				return feet.below(down);
			}
		}
		return feet;
	}

	/** A spot of the build that gets a block (or the second half of one): not one to stand in. A spot cleared already is. */
	private boolean placingAt(BlockPos pos) {
		Target target = planned.get(pos);
		return targetSpots.contains(pos) && (target == null || !target.clear());
	}

	/**
	 * A spot of the build for a block no more than half a block high (a bottom slab, a carpet): stood in until it is
	 * placed, as on a roof getting a layer of slabs, and stood on afterwards.
	 */
	private boolean lowAt(ClientLevel level, BlockPos pos) {
		Target target = planned.get(pos);
		if (target == null || target.clear() || companions.contains(pos)) {
			return false;
		}
		BlockState state = target.wanted() != null ? target.wanted().state() : target.block().defaultBlockState();
		net.minecraft.world.phys.shapes.VoxelShape shape = state.getCollisionShape(level, pos);
		return !shape.isEmpty() && shape.max(Direction.Axis.Y) <= 0.5;
	}

	/** Feet fit here: nothing there with something under it, or a block no more than half high to stand on top of; room for the head. */
	private static boolean standable(ClientLevel level, BlockPos pos) {
		net.minecraft.world.phys.shapes.VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
		if (shape.isEmpty()) {
			return free(level, pos.above()) && !free(level, pos.below());
		}
		return shape.max(Direction.Axis.Y) <= 0.5 && free(level, pos.above()) && free(level, pos.above(2));
	}

	/** A block still to be cleared: not one to stand on. */
	private boolean clearingAt(BlockPos pos) {
		return pending.stream().anyMatch(target -> target.clear() && target.pos().equals(pos));
	}

	/**
	 * Whether something may be left at {@code pos} (a torch at the feet) without getting in the build's way: no block of
	 * the plan still to go there or to be cleared from it, and the build not climbing (its pillar goes where the feet are).
	 */
	@Override
	public boolean leavesFree(BlockPos pos) {
		if (!pillar.isEmpty() || step == Step.RISE || step == Step.GO_CLIMB || step == Step.CLIMB || step == Step.DESCEND || pos.equals(climbBase)) {
			return false;
		}
		return pending.stream().noneMatch(target -> target.pos().equals(pos)) && !companions.contains(pos);
	}

	/** In sight from where it stands, and breaking it leaves firm footing (not the block it stands on over a drop). */
	private static boolean breakableFromHere(ClientLevel level, LocalPlayer player, BlockPos pos) {
		return Reach.blockingSight(level, player, pos) == null && Footing.dropIfBroken(level, player, pos) <= Footing.SAFE_DROP;
	}

	/** Its spots to clear were found out of reach on foot already: it climbs to them rather than trying to walk first. */
	private boolean climbToBreak;

	/** Spots to clear it climbed on up its pillar for (once each). */
	private final Set<BlockPos> climbedOnFor = new HashSet<>();

	/** Standing on top of its pillar (not stepped off it). */
	private boolean onPillar(LocalPlayer player) {
		if (pillar.isEmpty()) {
			return false;
		}
		BlockPos top = pillar.get(pillar.size() - 1);
		return player.blockPosition().equals(top.above()) || player.blockPosition().equals(top);
	}

	/**
	 * Right beside the top of its pillar, about its height: what it walks over to get back onto the pillar from a roof
	 * it stepped off onto. Broken last, from the pillar, so it does not cut off its own way down.
	 */
	private boolean wayBack(BlockPos pos) {
		if (pillar.isEmpty()) {
			return false;
		}
		BlockPos top = pillar.get(pillar.size() - 1);
		return Math.abs(pos.getX() - top.getX()) <= 1 && Math.abs(pos.getZ() - top.getZ()) <= 1 && Math.abs(pos.getY() - top.getY()) <= 1 && !pillar.contains(pos);
	}

	BuildTask climbingToBreak() {
		climbToBreak = true;
		return this;
	}

	/** The ground spot nearest the player, clear of the build, from which a block is in reach; null if none within 4 blocks. */
	private BlockPos standSpot(ClientLevel level, LocalPlayer player, BlockPos pos) {
		Vec3 center = Vec3.atCenterOf(pos);
		double reach = Reach.reach(player) - 0.3;
		BlockPos best = null;
		for (int dx = -4; dx <= 4; dx++) {
			for (int dz = -4; dz <= 4; dz++) {
				for (int dy = 1; dy >= -16; dy--) {
					BlockPos stand = pos.offset(dx, dy, dz);
					if (!free(level, stand) || !free(level, stand.above()) || free(level, stand.below()) || (targetSpots.contains(stand.below()) && !onGround(level, stand.below()))) {
						// not standable, or up on the build itself (getting up there means climbing): look lower. A floor the
						// build laid on the ground is walked on like the ground
						continue;
					}
					if (sealedFloor(level, player, stand)) {
						// up on a floor no walk gets onto (a tower's top with no stair): getting up there means climbing, and a
						// walk tried first only finds that out (game test build-tower-courses: each call of a few blocks on a
						// tower's top began with a walk to its floor that failed)
						continue;
					}
					if (!targetSpots.contains(stand) && !targetSpots.contains(stand.above()) && !stand.equals(pos) && !stand.above().equals(pos) && !unreachable(stand, player)
						&& new Vec3(stand.getX() + 0.5, stand.getY() + player.getEyeHeight(), stand.getZ() + 0.5).distanceTo(center) <= reach
						&& level.getBlockState(stand.below()).getFluidState().isEmpty()
						&& (best == null || standScore(stand, player) < standScore(best, player))) {
						best = stand;
					}
					break;
				}
			}
		}
		return best;
	}

	/**
	 * For a block wanted in a state it cannot be put in now (a torch on the side of a wall not built yet): a block of the
	 * build beside it still to be placed, which may give it that state; null when it can be put as wanted now, or nothing
	 * of the build is still to come beside it.
	 */
	private BlockPos toWaitFor(ClientLevel level, LocalPlayer player, Target target) {
		if (target.wanted() == null || !(target.item() instanceof net.minecraft.world.item.BlockItem item)) {
			return null;
		}
		BlockPos coming = null;
		for (Direction direction : Direction.values()) {
			BlockPos spot = target.pos().relative(direction);
			if (targetSpots.contains(spot) && level.getBlockState(spot).canBeReplaced()
				&& pending.stream().anyMatch(other -> other.pos().equals(spot) && !other.clear() && !other.equals(target))) {
				coming = coming == null || spot.getY() > coming.getY() ? spot : coming;
			}
		}
		if (coming == null) {
			return null;
		}
		Placement now = Placement.plan(level, player, target.pos(), item, target.wanted());
		return now != null && now.matched() >= target.wanted().properties().size() ? null : coming;
	}

	/**
	 * For a block wanted in a state (a log on its side, a stair facing a way) that the blocks around it cannot give: a
	 * free spot next to it where a temporary block would let it be placed exactly as wanted; null if none is needed or
	 * none would help (then it is placed as near as it gets).
	 */
	private BlockPos supportFor(ClientLevel level, LocalPlayer player, Target target) {
		if (target.wanted() == null || !(target.item() instanceof net.minecraft.world.item.BlockItem item) || scaffoldItem(player) == null) {
			return null;
		}
		Placement now = Placement.plan(level, player, target.pos(), item, target.wanted());
		int wanted = target.wanted().properties().size();
		if (now != null && now.matched() >= wanted) {
			return null;
		}
		for (Direction direction : Direction.values()) {
			BlockPos spot = target.pos().relative(direction);
			if (targetSpots.contains(spot) || !level.getBlockState(spot).canBeReplaced() || !level.getBlockState(spot).getFluidState().isEmpty()
				|| player.getBoundingBox().intersects(new AABB(spot)) || !supported(level, spot)) {
				continue;
			}
			Placement with = Placement.plan(level, player, target.pos(), item, target.wanted(), spot);
			if (with != null && with.matched() >= wanted) {
				return spot;
			}
		}
		return null;
	}

	/**
	 * Up high on a floor that shows no way on or off on foot (no ladder, every edge a drop of more than a safe one) that the
	 * player is not on: a walk there from elsewhere fails, one gets onto it by climbing. Worked out once a floor (forgotten
	 * when a block goes in or out).
	 */
	private boolean sealedFloor(ClientLevel level, LocalPlayer player, BlockPos stand) {
		Set<BlockPos> region = floors.get(stand);
		if (region == null) {
			region = walkRegion(level, stand);
			boolean sealed = region.stream().allMatch(spot -> upHigh(level, spot) && !climbable(level, spot) && !climbable(level, spot.below()));
			Set<BlockPos> result = sealed ? region : Set.of();
			for (BlockPos spot : region) {
				floors.put(spot, result);
			}
			region = result;
		}
		return !region.isEmpty() && !region.contains(standingAt(level, player));
	}

	/**
	 * The spots a walk from {@code from} gets to, within {@link #WAY_BACK_RANGE} across: beside, a step up, or down a drop
	 * no deeper than a safe one.
	 */
	private static Set<BlockPos> walkRegion(ClientLevel level, BlockPos from) {
		Set<BlockPos> seen = new HashSet<>();
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
		seen.add(from);
		queue.add(from);
		while (!queue.isEmpty() && seen.size() < 4096) {
			BlockPos at = queue.poll();
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos beside = at.relative(direction);
				if (Math.abs(beside.getX() - from.getX()) > WAY_BACK_RANGE || Math.abs(beside.getZ() - from.getZ()) > WAY_BACK_RANGE) {
					continue;
				}
				BlockPos next = null;
				if (standable(level, beside)) {
					next = beside;
				} else if (standable(level, beside.above()) && free(level, at.above(2))) {
					next = beside.above();
				} else if (free(level, beside) && free(level, beside.above())) {
					for (int down = 1; down <= Footing.SAFE_DROP + 1 && next == null; down++) {
						BlockPos below = beside.below(down);
						if (standable(level, below)) {
							next = below;
						} else if (!free(level, below)) {
							break;
						}
					}
				}
				if (next != null && seen.add(next)) {
					queue.add(next);
				}
			}
		}
		return seen;
	}

	/** Floors worked out by {@link #sealedFloor}, by spot: the floor's spots when sealed, else empty. */
	private final Map<BlockPos, Set<BlockPos>> floors = new HashMap<>();

	/** Whether a block of the build rests on the ground (something solid under it that is not the build), so standing on it needs no climbing. */
	private boolean onGround(ClientLevel level, BlockPos pos) {
		return !free(level, pos.below()) && !targetSpots.contains(pos.below());
	}

	/** Nearer is better, and a spot outside the build's footprint far better: building from inside can shut the player in. */
	private double standScore(BlockPos stand, LocalPlayer player) {
		return stand.distSqr(player.blockPosition()) + (insideFootprint(stand) ? 1000 : 0);
	}

	/** Strictly inside the build's outline seen from above, within its height. */
	private boolean insideFootprint(BlockPos pos) {
		return pos.getX() > area.minX && pos.getX() + 1 < area.maxX && pos.getZ() > area.minZ && pos.getZ() + 1 < area.maxZ
			&& pos.getY() >= area.minY - 1 && pos.getY() < area.maxY;
	}

	/**
	 * A spot on the ground near a high block's column, clear of the build and open above, to pillar up from: right beside
	 * it if that column is clear, else one or two blocks further out (out from under eaves, as a player steps back from
	 * a wall to pillar up). Nearest to where it can walk (its own level) and to the block first; null if none.
	 */
	private BlockPos climbSpot(ClientLevel level, LocalPlayer player, BlockPos pos) {
		return climbSpot(level, player, pos, false);
	}

	/**
	 * {@code toBreak}: for a block to break rather than place, only spots it is above (so climbing helps) and near enough
	 * across that climbing gets it within reach.
	 */
	private BlockPos climbSpot(ClientLevel level, LocalPlayer player, BlockPos pos, boolean toBreak) {
		double across = Reach.reach(player) - 0.5;
		BlockPos best = null;
		double bestScore = Double.MAX_VALUE;
		// the other blocks still to place about as high nearby: of equals, the pillar that gets more of them in reach too (a
		// tower's corner climbed for from the side the rest of its course runs along)
		List<BlockPos> others = toBreak ? List.of() : pending.stream().filter(target -> !target.clear() && !target.pos().equals(pos)
			&& Math.abs(target.pos().getY() - pos.getY()) <= 2 && Math.hypot(target.pos().getX() - pos.getX(), target.pos().getZ() - pos.getZ()) <= 8).map(Target::pos).toList();
		// up to five out: the middle of a roof is reached by climbing up beside the eaves and stepping onto the roof
		for (int dx = -5; dx <= 5; dx++) {
			for (int dz = -5; dz <= 5; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				BlockPos column = pos.offset(dx, 0, dz);
				for (int dy = 0; dy <= MAX_PILLAR; dy++) {
					BlockPos stand = column.below(dy);
					if (!(free(level, stand) && free(level, stand.above()) && !free(level, stand.below()))) {
						continue;
					}
					if (level.getBlockState(stand.below()).getCollisionShape(level, stand.below()).max(Direction.Axis.Y) < LOWEST_TO_PILLAR_FROM) {
						// on a bottom slab or the like: a jump from it does not clear a block put under the feet
						break;
					}
					// open from the ground to above the block: room for the pillar and the head on top of it
					boolean clear = true;
					for (BlockPos up = stand; up.getY() <= pos.getY() + 1; up = up.above()) {
						clear &= !targetSpots.contains(up) && free(level, up);
					}
					if (toBreak && (stand.getY() + 1 >= pos.getY() || Math.hypot(dx, dz) > across)) {
						break;
					}
					if (clear && !unreachable(stand, player) && !targetSpots.contains(stand.below()) && !idleFrom.getOrDefault(pos, Set.of()).contains(stand)) {
						// a spot higher up than a step is no nearer: getting up there is climbing too (onto a roof the build put on);
						// one too far across for any height of its pillar to get the block in reach is a climb only to step off up
						// there, taken when no other gets it in reach (game test build-tower-courses on a plinth two high, before:
						// from four across a tower's corner, up four over the block and down again with nothing)
						double score = Math.abs(dx) + Math.abs(dz) + stepCost(stand.getY() - player.getBlockY()) + Math.sqrt(stand.distSqr(player.blockPosition())) / 4
							+ (stand.getY() > player.getBlockY() + 1 ? 50 : 0) + (Math.hypot(dx, dz) > Reach.reach(player) - 0.3 ? 20 : 0) - 0.5 * alsoInReach(column, others, player);
						if (score < bestScore) {
							best = stand;
							bestScore = score;
						}
					}
					break;
				}
			}
		}
		return best;
	}

	/**
	 * What a spot to pillar up from costs for being higher or lower than the feet: a step up or down is walked like flat
	 * ground (a column beside the wall on a plinth or a stub one up, rather than one two or three further out from which
	 * less of the work is in reach: live, 2026-11-27, pillars three and four out from a tower's ring, a block a climb);
	 * more is climbing (or a drop) of its own.
	 */
	private static double stepCost(int dy) {
		return Math.abs(dy) <= 1 ? Math.abs(dy) : 4 * Math.abs(dy);
	}

	/** How many of {@code others} a pillar in {@code column} gets within reach across (at some height of it). */
	private static int alsoInReach(BlockPos column, List<BlockPos> others, LocalPlayer player) {
		double across = Reach.reach(player) - 0.3;
		int count = 0;
		for (BlockPos other : others) {
			if (Math.hypot(other.getX() - column.getX(), other.getZ() - column.getZ()) <= across) {
				count++;
			}
		}
		return count;
	}

	/** In reach of the current target: place it, or break it when it is a spot to clear. */
	private ActionResult work() {
		if (current.clear()) {
			startDig(current.pos());
			return null;
		}
		placeTask = place(current.pos(), current.item(), current.wanted());
		return go(Step.PLACE);
	}

	/** Spots to clear it has climbed for already (once each). */
	private final Set<BlockPos> climbedFor = new HashSet<>();

	/**
	 * A spot to clear it could not get within reach of on foot: as a player does for a block hanging over a hole, go
	 * below it and put up a pillar beside it to break it from (taken down afterwards). Null when it is on its way; else
	 * why not, to add to the reason it is given up.
	 */
	private String climbToClear(Minecraft mc, LocalPlayer player) {
		if (!pillar.isEmpty() || !climbedFor.add(current.pos())) {
			return "";
		}
		if (scaffoldItem(player) == null) {
			return "; no dirt or cobblestone to climb on to it";
		}
		BlockPos spot = climbSpot(mc.level, player, current.pos(), true);
		if (spot == null) {
			return "; nowhere below it to climb up to it from";
		}
		climbSpot = spot;
		climbAfter = true;
		climbNav = false;
		climbStall = 0;
		go(Step.GO_CLIMB);
		return null;
	}

	private ActionResult startClimb(LocalPlayer player) {
		ClientLevel level = Minecraft.getInstance().level;
		BlockPos from = player.blockPosition();
		boolean again = pillar.isEmpty() && idleFrom.getOrDefault(current.pos(), Set.of()).contains(from);
		if (again || idleClimbs >= MAX_IDLE_CLIMBS) {
			BlockPos other = pillar.isEmpty() ? otherPerch(level, player, current.pos()) : null;
			if (other == null) {
				// one more would be another of the same: what the climbs were for is given up, saying where they were from
				giveUpClimbing(level);
				return go(Step.NEXT);
			}
			// not the same climb again, and not giving up a block another spot to climb from gets in reach (the climbs that
			// came to nothing may have been for other blocks)
			idleClimbs = 0;
			idleClimbsFrom.clear();
			if (!other.equals(from)) {
				PiAgentClient.LOG.info("pi-agent build: not climbing at {} for {} again: from {}", from.toShortString(), current.pos().toShortString(), other.toShortString());
				climbSpot = other;
				climbAfter = true;
				climbNav = false;
				climbStall = 0;
				return go(Step.GO_CLIMB);
			}
		}
		idleClimbs++;
		idleClimbsFrom.add(from.toShortString());
		climbs++;
		climbStall = 0;
		climbBase = from;
		if (pillar.isEmpty()) {
			adoptedBase = null;
			baseStoodIn = !free(level, from);
			perchedAt = Integer.MIN_VALUE;
			perchClimbed = false;
			climbFrom = from;
			climbFor = current.pos();
			climbGotSomewhere = false;
		}
		PiAgentClient.LOG.info("pi-agent build: climbing at {} for {}", climbBase.toShortString(), current.pos().toShortString());
		return go(Step.CLIMB);
	}

	/**
	 * A spot to pillar up from for {@code pos} that no climb for it has come to nothing from yet, and from which it is in
	 * reach across; null if none, or {@link #MAX_IDLE_CLIMBS} climbs for it came to nothing already.
	 */
	private BlockPos otherPerch(ClientLevel level, LocalPlayer player, BlockPos pos) {
		if (idleFrom.getOrDefault(pos, Set.of()).size() >= MAX_IDLE_CLIMBS || scaffoldItem(player) == null) {
			return null;
		}
		BlockPos spot = climbSpot(level, player, pos);
		if (spot == null || pos.getY() <= spot.getY() + 1 || Math.hypot(spot.getX() - pos.getX(), spot.getZ() - pos.getZ()) > Reach.reach(player) - 0.5) {
			return null;
		}
		return spot;
	}

	/**
	 * Climbs put nothing in or out ({@link #MAX_IDLE_CLIMBS} in a row, or one from where it would climb now for the same
	 * block), and no other spot to climb from gets it in reach: the block climbed for is skipped, or for scaffolding every
	 * block of the plan that still has nothing to be placed against, with where the climbs started.
	 */
	private void giveUpClimbing(ClientLevel level) {
		Set<BlockPos> tried = idleFrom.getOrDefault(current.pos(), Set.of());
		String climbed = idleClimbs >= MAX_IDLE_CLIMBS ? MAX_IDLE_CLIMBS + " climbs (from " + String.join("; ", idleClimbsFrom) + ")"
			: tried.size() + (tried.size() == 1 ? " climb" : " climbs") + " for it (from " + String.join("; ", tried.stream().map(BlockPos::toShortString).toList()) + ")";
		String elsewhere = tried.size() >= MAX_IDLE_CLIMBS ? "" : ", and no other spot to climb from gets it in reach";
		PiAgentClient.LOG.info("pi-agent build: {} for {} placed nothing{}; giving it up", climbed, current.pos().toShortString(), elsewhere);
		if (current.block() == null) {
			String why = "nothing to place it against, and " + climbed + " got none of its scaffolding up" + elsewhere
				+ (lastScaffoldFailure == null ? "" : " (" + lastScaffoldFailure + ")");
			for (Target target : List.copyOf(pending)) {
				if (!target.clear() && !supported(level, target.pos())) {
					skip(target, why);
					pending.remove(target);
				}
			}
		} else {
			skip(current, climbed + " got it neither placed nor in reach" + elsewhere);
			pending.remove(current);
		}
		idleClimbs = 0;
		idleClimbsFrom.clear();
	}

	/** Jump and place a scaffold block underfoot until the current target is in reach. */
	private ActionResult tickClimb(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		BlockPos feet = player.blockPosition();
		if (player.onGround() && outOfTime(level, player, 1)) {
			// one more block up would not come down again in the time left: no higher
			mc.options.keyJump.setDown(false);
			windDown(level, player);
			return go(Step.NEXT);
		}
		if (perchClimbY != Integer.MIN_VALUE) {
			if (player.onGround() && feet.getY() >= perchClimbY) {
				// as high as the floor to step off onto: look again from here
				mc.options.keyJump.setDown(false);
				perchClimbY = Integer.MIN_VALUE;
				perchedAt = Integer.MIN_VALUE;
				return go(Step.NEXT);
			}
		} else if (Reach.inReach(player, current.pos()) && player.onGround() && (current.block() != null || supported(level, current.pos()))
			&& (!current.clear() || breakableFromHere(level, player, current.pos()) || player.getBlockY() > current.pos().getY())) {
			// a block to break: once it is in sight too (up to above it), so it can step off from up there; a step's first
			// block of scaffolding once the pillar's top is beside it, to be put against
			mc.options.keyJump.setDown(false);
			return work();
		}
		if (perchClimbY == Integer.MIN_VALUE && current.clear() && player.onGround() && !pillar.isEmpty() && feet.getY() > current.pos().getY() + 1) {
			// above it and still not in reach: no higher; what is around is looked at again from here
			mc.options.keyJump.setDown(false);
			return go(Step.NEXT);
		}
		if (perchClimbY == Integer.MIN_VALUE && player.onGround() && feet.getY() >= current.pos().getY() && !pillar.isEmpty()
			&& (current.block() != null || supported(level, current.pos()))) {
			// as high as the block and still not in reach: step off onto what is walkable up here
			BlockPos spot = levelSpot(level, player, current.pos());
			if (lastStepOffY != feet.getY()) {
				lastStepOffY = feet.getY();
				PiAgentClient.LOG.info("pi-agent build: up at {} for {}: step off to {}", feet.toShortString(), current.pos().toShortString(), spot);
			}
			if (spot != null) {
				mc.options.keyJump.setDown(false);
				climbSpot = spot;
				climbAfter = false;
				climbNav = false;
				fromPillar = true;
				return go(Step.GO_CLIMB);
			}
		}
		if (perchClimbY == Integer.MIN_VALUE && !current.clear() && player.onGround() && !pillar.isEmpty() && feet.getY() > current.pos().getY() + 2) {
			// more than two over a block to place and still not in reach (too far across): higher only takes it further away
			mc.options.keyJump.setDown(false);
			return go(Step.NEXT);
		}
		if (!free(level, feet.above(2)) || pillar.size() >= MAX_PILLAR || ++climbStall > CLIMB_STALL_TICKS) {
			mc.options.keyJump.setDown(false);
			PiAgentClient.LOG.info("pi-agent build: no climb to {}: feet {} ({}), head room {}, pillar {}, stall {}, level spot {}", current.pos().toShortString(),
				feet.toShortString(), String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", player.getX(), player.getY(), player.getZ()), free(level, feet.above(2)), pillar.size(),
				climbStall, levelSpot(level, player, current.pos()));
			if (perchClimbY != Integer.MIN_VALUE) {
				// only on up to a floor to work from: from here instead
				perchClimbY = Integer.MIN_VALUE;
				return go(Step.NEXT);
			}
			skip(current, "too high to reach, and no room to climb");
			pending.remove(current);
			return go(Step.NEXT);
		}
		Item item = scaffoldItem(player);
		if (item == null) {
			mc.options.keyJump.setDown(false);
			if (perchClimbY != Integer.MIN_VALUE) {
				perchClimbY = Integer.MIN_VALUE;
				return go(Step.NEXT);
			}
			skip(current, "too high to reach, and no dirt or cobblestone to climb on");
			pending.remove(current);
			return go(Step.NEXT);
		}
		if (!player.getMainHandItem().is(item)) {
			Inventories.holdInMainHand(mc, player, item);
		}
		BlockPos under = pillar.isEmpty() ? climbBase : pillar.get(pillar.size() - 1).above();
		double off = Math.hypot(under.getX() + 0.5 - player.getX(), under.getZ() + 0.5 - player.getZ());
		if (!pillar.isEmpty() && player.onGround() && off > CENTERED) {
			// off the middle of its pillar (pushed toward a block beside it): back over the middle first, so the jump is
			// not held down by what overhangs beside the pillar (a roof's rim)
			mc.options.keyJump.setDown(false);
			ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(under), CENTERED / 2);
			return null;
		}
		ActionRunner.releaseMovement(mc);
		player.setXRot(90.0F);
		mc.options.keyJump.setDown(true);
		if (player.getY() >= under.getY() + 1.05 && level.getBlockState(under).canBeReplaced()) {
			BlockPos below = under.below();
			Vec3 hit = new Vec3(below.getX() + 0.5, below.getY() + 1.0, below.getZ() + 0.5);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, below, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
		if (!free(level, under)) {
			pillar.add(under);
			if (pillar.size() == 1 && baseStoodIn) {
				// the block it stood in when the climb began (a slab, a stair, a path): the pillar's foot, not its own
				adoptedBase = under;
			} else {
				putUpForItself(mc, under);
			}
			climbStall = 0;
			mc.options.keyJump.setDown(false);
		}
		return null;
	}

	/**
	 * The climb began standing in a block lower than a full one (a bottom slab, a stair, a path or farmland): the
	 * pillar's foot is that block, which was there before and stays (live, on castle floors and roof rims; game test
	 * storey-job-on-house: a roof rim's stair broken taking a pillar down). Null when the pillar's foot is its own.
	 */
	private BlockPos adoptedBase;
	private boolean baseStoodIn;

	/** Break the pillar under the feet, top down (a pillar block that is itself part of the build stays). */
	private ActionResult tickDescend(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		mc.options.keyJump.setDown(false);
		while (!pillar.isEmpty()) {
			BlockPos top = pillar.get(pillar.size() - 1);
			Target wanted = pending.stream().filter(target -> target.pos().equals(top)).findFirst().orElse(null);
			boolean keep = targetSpots.contains(top) && level.getBlockState(top).is(scaffoldBlockAt(level, top)) && wanted == null;
			if (level.getBlockState(top).isAir() || keep || top.equals(adoptedBase)) {
				if (keep) {
					planBlockIn(top);
				}
				if (top.equals(adoptedBase)) {
					adoptedBase = null;
				}
				pillar.remove(pillar.size() - 1);
				stopDigging(mc);
				stepTicks = 0;
				continue;
			}
			break;
		}
		if (pillar.isEmpty()) {
			// the last block is gone on the client a moment before the fall: settle on the ground first
			if (player.onGround() && ++landedTicks >= LANDED_TICKS) {
				PiAgentClient.LOG.info("pi-agent build: down a pillar of {} to {} in {} ticks", descendHeight, player.blockPosition().toShortString(), ticks - descendFrom);
				climbEnded();
				return go(Step.NEXT);
			}
			return null;
		}
		landedTicks = 0;
		if (stepTicks > DIG_LIMIT_TICKS) {
			PiAgentClient.LOG.info("pi-agent build: pillar of {} left at {} (standing at {})", pillar.size(), pillar.get(pillar.size() - 1).toShortString(),
				player.blockPosition().toShortString());
			scaffold.addAll(pillar.stream().filter(pos -> !pos.equals(adoptedBase)).toList());
			pillar.clear();
			adoptedBase = null;
			climbEnded();
			return go(Step.NEXT);
		}
		if (!player.onGround()) {
			return null;
		}
		BlockPos top = pillar.get(pillar.size() - 1);
		boolean overPillar = player.getBlockX() == top.getX() && player.getBlockZ() == top.getZ() && player.getY() >= top.getY();
		if (!overPillar) {
			// stepped off it onto a roof: back onto the pillar first, then down
			Navigator nav = runner.navigator();
			if (nav != null && stepTicks < GO_CLIMB_LIMIT_TICKS) {
				if (!descendNav) {
					descendNav = true;
					PiAgentClient.LOG.info("pi-agent build: back from {} onto the pillar at {}", player.blockPosition().toShortString(), top.toShortString());
					nav.allowGapJumps(true);
					nav.goTo(top.above(), 0);
				} else if (nav.poll().phase() == Navigator.Phase.DONE) {
					ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(top.above()), 0.2);
				}
				return null;
			}
		} else if (!digStarted) {
			// over the middle of the pillar and still before breaking the block underfoot, so it drops onto the next one
			// rather than staying held up by the edge of a block beside it (a wall, the build's rim)
			if (descendNav && runner.navigator() != null) {
				runner.navigator().cancel();
			}
			double off = Math.hypot(top.getX() + 0.5 - player.getX(), top.getZ() + 0.5 - player.getZ());
			if (off > CENTERED || player.getY() > top.getY() + 1.5) {
				ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(top.above()), CENTERED / 2);
				return null;
			}
			ActionRunner.releaseMovement(mc);
			if (player.getDeltaMovement().horizontalDistance() > STILL) {
				return null;
			}
		}
		descendNav = false;
		if (!digStarted) {
			BlockPos rest = bridgeLeft(mc, player);
			if (rest != null) {
				// back on the pillar: its bridge comes down first, from here, where it is in reach
				current = null;
				startDig(rest);
				return null;
			}
		}
		if (!digStarted && pending.stream().anyMatch(target -> target.clear() ? Reach.inReach(player, target.pos()) && breakableFromHere(level, player, target.pos())
			: heldForWayBack.contains(target.pos()) && Reach.inReach(player, target.pos()) && supported(level, target.pos())
				&& !player.getBoundingBox().intersects(new AABB(target.pos())))) {
			// back on the pillar: what is still to break from here (the way back over to it), and the blocks left open for
			// the way back, first
			return go(Step.NEXT);
		}
		dig(mc, player, top, !digStarted || !top.equals(digging));
		digging = top;
		digStarted = true;
		return null;
	}

	private static Block scaffoldBlockAt(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getBlock();
	}

	// ---- getting out ------------------------------------------------------------------------------------------------

	/**
	 * Ending inside the build: walk out (through the doorway, if the plan has one). With no way out, open a gap in the
	 * wall at feet and head height toward the nearest outside spot, step through, and put the gap's blocks back from
	 * outside, as a player who walled themselves in would.
	 */
	private ActionResult startExit(Minecraft mc, LocalPlayer player) {
		exits++;
		exitGap.clear();
		exitNav = false;
		ClientLevel level = mc.level;
		BlockPos feet = player.blockPosition();
		BlockPos bestSpot = null;
		List<BlockPos> bestGap = null;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			List<BlockPos> gap = new ArrayList<>();
			BlockPos at = feet;
			boolean ok = true;
			for (int step = 0; step < 24 && insideFootprint(at); step++) {
				at = at.relative(direction);
				for (BlockPos pos : List.of(at, at.above())) {
					if (!free(level, pos)) {
						ok &= targetSpots.contains(pos) || clearable(level.getBlockState(pos)) && !keptOnWalks.contains(level.getBlockState(pos).getBlock());
						gap.add(pos);
					}
				}
			}
			BlockPos spot = at.relative(direction);
			if (ok && free(level, spot) && free(level, spot.above()) && !free(level, spot.below()) && (bestGap == null || gap.size() < bestGap.size())) {
				bestGap = gap;
				bestSpot = spot;
			}
		}
		if (bestSpot == null) {
			return go(Step.SWEEP);
		}
		exitSpot = bestSpot;
		exitGap.addAll(bestGap);
		exiting = true;
		PiAgentClient.LOG.info("pi-agent build: inside the build at {}: out to {} ({} blocks in the way)", feet.toShortString(), exitSpot.toShortString(), exitGap.size());
		return go(Step.EXIT);
	}

	private ActionResult tickExit(Minecraft mc, LocalPlayer player) {
		if (!insideFootprint(player.blockPosition()) && player.onGround()) {
			ActionRunner.releaseMovement(mc);
			if (runner.navigator() != null) {
				runner.navigator().cancel();
			}
			// put back what was opened, from outside
			for (BlockPos pos : dug) {
				Target target = planned.get(pos);
				if (target != null && !target.clear() && !mc.level.getBlockState(pos).is(target.block())) {
					pending.add(target);
				}
			}
			dug.clear();
			exiting = false;
			return go(Step.NEXT);
		}
		if (stepTicks > EXIT_LIMIT_TICKS) {
			ActionRunner.releaseMovement(mc);
			exiting = false;
			return go(Step.SWEEP);
		}
		Navigator nav = runner.navigator();
		if (nav != null && !exitNav) {
			exitNav = true;
			nav.goTo(exitSpot, 0);
			return null;
		}
		Navigator.Phase phase = nav == null ? Navigator.Phase.FAILED : nav.poll().phase();
		if (phase == Navigator.Phase.RUNNING) {
			return null;
		}
		// no way out on foot: open the gap, nearest block first, then walk straight out
		BlockPos next = exitGap.stream().filter(pos -> !free(mc.level, pos)).findFirst().orElse(null);
		if (next != null) {
			dug.add(next);
			startDig(next);
			return null;
		}
		ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(exitSpot), 0.3);
		return null;
	}

	// ---- afterwards -------------------------------------------------------------------------------------------------

	/** Picking up what lies at this height before climbing down (on a roof it is working from). */
	private boolean sweepingUp;

	/** Up on a pillar or off it on a roof: the drops lying up here are picked up first, as a player does, then down. */
	private ActionResult comeDown(Minecraft mc, LocalPlayer player) {
		if (nearestUpHere(mc, player) != null) {
			sweepingUp = true;
			return go(Step.SWEEP);
		}
		return go(Step.DESCEND);
	}

	/** The nearest item lying at about the height of the feet, on or around the build. */
	private ItemEntity nearestUpHere(Minecraft mc, LocalPlayer player) {
		ItemEntity nearest = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, area.inflate(2), ItemEntity::isAlive)) {
			if (Math.abs(item.getY() - player.getY()) < 1.2 && !noWayTo.contains(item.getId()) && (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		return nearest;
	}

	/** Pick up drops lying in and around the build (from digging and scaffolding). */
	private ActionResult tickSweep(Minecraft mc, LocalPlayer player) {
		if (sweepingUp) {
			ItemEntity item = stepTicks > 2 * SWEEP_LIMIT_TICKS || outOfTime(mc.level, player, 0) ? null : nearestUpHere(mc, player);
			if (item == null) {
				sweepingUp = false;
				sweepingFor = -1;
				// no way to a drop from up here is no word on the ground: one falling past the feet from scaffolding taken down
				// up there was passed over, and left lying under the build (game test build-up-from-step, 4 runs of 5)
				noWayTo.clear();
				ActionRunner.releaseMovement(mc);
				if (runner.navigator() != null) {
					runner.navigator().cancel();
				}
				return go(Step.DESCEND);
			}
			toward(mc, player, item, true);
			return null;
		}
		if (stepTicks > SWEEP_LIMIT_TICKS || deadlineNanos - System.nanoTime() < SWEEP_END_NANOS) {
			// the pickup ends in time for the build to say how it went, not with a bare timeout
			return finish(mc, player);
		}
		ItemEntity nearest = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, sweepBox(player), ItemEntity::isAlive)) {
			if (!noWayTo.contains(item.getId()) && (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		if (nearest == null) {
			return finish(mc, player);
		}
		toward(mc, player, nearest, false);
		return null;
	}

	/**
	 * One tick of going to pick {@code item} up. Straight at it when a body fits where it lies, at about the height of the
	 * feet with ground all the way and no wall between; one lying where no body fits (sealed in under a block of the build,
	 * in a crack) from a spot it is within the game's pickup reach of, by pathfinding, as a player steps round to the side
	 * it can be reached from rather than pushing at the block over it (live, 2026-11-22: a cobblestone sealed under the log
	 * just placed on a castle tower's ring, 28 over the ground, pushed at for two seconds until it went over the ring's
	 * corner); with no such spot near it, it stays lying. Over a spot (by the column, as pathfinding counts arrival) it
	 * walks into the middle of it by hand. The straight walk's keys are let go as pathfinding takes over.
	 */
	private void toward(Minecraft mc, LocalPlayer player, ItemEntity item, boolean gapJumps) {
		ClientLevel level = mc.level;
		Vec3 to = item.position();
		boolean open = Pocket.free(level, BlockPos.containing(to.x, to.y + 1, to.z));
		if (open && Math.abs(to.y - player.getY()) < 1.2 && Guardian.safeToward(level, player, to.subtract(player.position())) && !Footing.wallAhead(level, player, to)) {
			ActionRunner.walkToward(mc, player, to, 0.2);
			return;
		}
		// lying where no body fits, or where no walk gets onto (up on a ledge two high): from beside it
		boolean beside = !open || fromBeside.contains(item.getId());
		List<BlockPos> spots = beside ? pickUpSpots(level, player, item) : List.of();
		if (beside) {
			BlockPos spot = spotOver(player, spots);
			if (spot != null) {
				// over a spot it can be reached from: into the middle of it, where it is within reach (from the edge of a
				// higher block beside it, down onto it)
				if (runner.navigator() != null) {
					runner.navigator().cancel();
				}
				sweepingFor = -1;
				onSpotTicks = onSpotFor == item.getId() ? onSpotTicks + 1 : 0;
				onSpotFor = item.getId();
				if (onSpotTicks > ON_SPOT_TICKS) {
					PiAgentClient.LOG.info("pi-agent build: leaving the drop at {} lying: not picked up from {}", item.blockPosition().toShortString(), spot.toShortString());
					ActionRunner.releaseMovement(mc);
					noWayTo.add(item.getId());
					return;
				}
				ActionRunner.walkToward(mc, player, new Vec3(spot.getX() + 0.5, player.getY(), spot.getZ() + 0.5), 0.05);
				return;
			}
		}
		ActionRunner.releaseMovement(mc);
		Navigator nav = runner.navigator();
		Navigator.State state = nav != null && sweepingFor == item.getId() ? nav.poll() : null;
		if (!beside && state != null && state.phase() == Navigator.Phase.FAILED && !pickUpSpots(level, player, item).isEmpty()) {
			// no walk onto where it lies (a ledge, a plinth two high): to a spot beside it within the game's pickup reach
			PiAgentClient.LOG.info("pi-agent build: no way onto the drop at {} ({}); to it from beside", item.blockPosition().toShortString(), state.message());
			fromBeside.add(item.getId());
			sweepingFor = -1;
			return;
		}
		if (beside && spots.isEmpty() || state != null && state.phase() == Navigator.Phase.FAILED) {
			// no walkable way to it (down off a roof, past a drop), or nowhere near it to pick it up from: the rest first, it
			// stays lying
			PiAgentClient.LOG.info("pi-agent build: leaving the drop at {} lying: {}", item.blockPosition().toShortString(),
				beside && spots.isEmpty() ? "nowhere near it to pick it up from" : "no way to it (" + state.message() + ")");
			noWayTo.add(item.getId());
			sweepingFor = -1;
			return;
		}
		if (nav != null && (sweepingFor != item.getId() || nav.poll().phase() != Navigator.Phase.RUNNING)) {
			sweepingFor = item.getId();
			nav.allowGapJumps(gapJumps);
			if (!beside) {
				nav.goTo(item.blockPosition(), 1);
			} else {
				PiAgentClient.LOG.info("pi-agent build: a drop at {} lies where no body fits{}: to it from {} spot(s), the nearest {}", item.blockPosition().toShortString(),
					open ? " or no walk gets" : "", spots.size(), spots.get(0).toShortString());
				nav.goToAny(spots);
			}
		}
	}

	/** Drops lying where a body fits but no walk got onto, picked up from beside instead. */
	private final Set<Integer> fromBeside = new HashSet<>();

	/**
	 * Where a player can stand to pick {@code item} up: room for the body over something to stand on (a slab's top
	 * too), and the body there within the game's pickup reach of it (a block sideways, half a block up or down: a drop on
	 * a ledge two high is in reach from the ground beside it). The feet's block, as pathfinding counts it (over a bottom
	 * slab, the block above it); nearest the item first.
	 */
	private static List<BlockPos> pickUpSpots(ClientLevel level, LocalPlayer player, ItemEntity item) {
		AABB box = item.getBoundingBox();
		BlockPos at = item.blockPosition();
		double half = player.getBbWidth() / 2;
		List<BlockPos> spots = new ArrayList<>();
		for (BlockPos feet : BlockPos.betweenClosed(at.offset(-2, -2, -2), at.offset(2, 2, 2))) {
			BlockPos below = feet.below();
			net.minecraft.world.phys.shapes.VoxelShape ground = level.getBlockState(below).getCollisionShape(level, below);
			if (ground.isEmpty() || ground.max(Direction.Axis.Y) > 1 || !Pocket.free(level, feet) || !Pocket.free(level, feet.above())) {
				continue;
			}
			double y = below.getY() + ground.max(Direction.Axis.Y);
			AABB body = new AABB(feet.getX() + 0.5 - half, y, feet.getZ() + 0.5 - half, feet.getX() + 0.5 + half, y + player.getBbHeight(), feet.getZ() + 0.5 + half);
			if (body.inflate(1, 0.5, 1).intersects(box)) {
				spots.add(feet.immutable());
			}
		}
		spots.sort(Comparator.comparingDouble(spot -> Vec3.atBottomCenterOf(spot).distanceToSqr(item.position())));
		return spots;
	}

	/**
	 * The spot of {@code spots} the body is over: in its column, the feet at most a step above its floor. Pathfinding counts
	 * the feet's block, so the body standing on the edge of a higher block beside a spot (a slab, the top of a wall), its
	 * middle just over the spot's column, is there for it and its walk ends; from up there the drop is out of reach
	 * (game test build-high-on-tower under load: on a slab's corner beside the spot, the walk to it restarted and ended
	 * at once until the sweep ran out of time, or the body slid off the column as it ended and that read as no way to it).
	 */
	private static BlockPos spotOver(LocalPlayer player, List<BlockPos> spots) {
		BlockPos feet = BlockPos.containing(player.getX(), player.getY() + 0.5, player.getZ());
		for (BlockPos spot : spots) {
			if (spot.getX() == feet.getX() && spot.getZ() == feet.getZ() && feet.getY() - spot.getY() >= 0 && feet.getY() - spot.getY() <= 1) {
				return spot;
			}
		}
		return null;
	}

	/** The item the sweep is walking to, and the items it found no way to. */
	private int sweepingFor = -1;
	private final Set<Integer> noWayTo = new HashSet<>();
	/** The item it stands on a spot to pick up from, and for how long (past {@link #ON_SPOT_TICKS} it is left lying). */
	private int onSpotFor = -1;
	private int onSpotTicks;
	private static final int ON_SPOT_TICKS = 40;

	/**
	 * Where the drops of the build lie: around it, and for a build up in the air down to the feet under it, where
	 * scaffolding taken down up there falls (game test build-up-from-step: a dirt left lying ten under the plan's blocks
	 * in two runs of three), and round what it put up for itself, where what falls from up there when it is taken down
	 * lands (scattering a block or two as it falls; game test build-tower-courses on a plinth two high: a dirt from a bridge 18 up four blocks
	 * past the plan's side, left lying outside the box).
	 */
	private AABB sweepBox(LocalPlayer player) {
		AABB box = area.inflate(4);
		if (putUp != null) {
			box = box.minmax(putUp.inflate(3, 0, 3));
		}
		return player.getY() - 1 < box.minY ? box.setMinY(player.getY() - 1) : box;
	}

	private ActionResult finish(Minecraft mc, LocalPlayer player) {
		logTimes("finished");
		ActionRunner.releaseMovement(mc);
		if (runner.navigator() != null) {
			runner.navigator().cancel();
			runner.navigator().allowDigOut(false);
		}
		JsonObject data = new JsonObject();
		data.addProperty("placed", placed);
		data.addProperty("cleared", cleared);
		data.addProperty("alreadyThere", alreadyThere);
		data.addProperty("skipped", skippedList.size());
		if (!scaffoldNotPut.isEmpty()) {
			data.add("scaffoldingNotPut", scaffoldNotPut);
		}
		if (!skippedList.isEmpty()) {
			JsonArray first = new JsonArray();
			for (int i = 0; i < Math.min(20, skippedList.size()); i++) {
				first.add(skippedList.get(i));
			}
			data.add("skippedBlocks", first);
			JsonObject reasons = new JsonObject();
			skipped.forEach(reasons::addProperty);
			data.add("skipReasons", reasons);
		}
		List<Changes.Entry> broken = brokenOutsidePlan(mc.level);
		data.addProperty("brokenOutsidePlan", broken.size());
		if (!broken.isEmpty()) {
			data.add("brokenOutsidePlanAt", Changes.entriesJson(broken, 20));
		}
		restoreKept();
		String message = "built: placed " + placed + ", cleared " + cleared + ", already there " + alreadyThere
			+ (keptExisting > 0 ? ", left " + keptExisting + " spots that were not empty as they were" : "")
			+ (skippedList.isEmpty() ? "" : ", skipped " + skippedList.size() + " (" + skippedWhere() + ")")
			+ (scaffoldNotPut.isEmpty() ? "" : "; scaffolding it could not put up: " + scaffoldNotPut.size() + " (last: " + lastScaffoldFailure + ")")
			+ "; " + Changes.describeBroken(broken);
		finished = true;
		lastUnfinished = null;
		if (placed + cleared + alreadyThere == 0) {
			return ActionResult.fail(action.type(), message, data);
		}
		return ActionResult.ok(action.type(), message, data);
	}

	// ---- helpers ----------------------------------------------------------------------------------------------------

	private void skip(Target target, String reason) {
		JsonObject json = new JsonObject();
		json.addProperty("x", target.pos().getX());
		json.addProperty("y", target.pos().getY());
		json.addProperty("z", target.pos().getZ());
		if (target.block() == null) {
			// scaffolding that would not go up is not a block of the plan: said apart from them (the block it was for stays
			// to place, given up with its own reason if it cannot be)
			json.addProperty("reason", reason);
			scaffoldNotPut.add(json);
			lastScaffoldFailure = reason;
			return;
		}
		json.addProperty("block", target.clear() ? "minecraft:air" : BuiltInRegistries.BLOCK.getKey(target.block()).toString());
		json.addProperty("reason", reason);
		skippedList.add(json);
		String key = reason.length() > 80 ? reason.substring(0, 80) : reason;
		skipped.merge(key, 1, Integer::sum);
		skippedAt.computeIfAbsent(key, k -> new ArrayList<>()).add(target.pos().toShortString());
	}

	/** Spots skipped and where, by reason, for the answer: "reason: x, y, z; x, y, z and 3 more". */
	private final Map<String, List<String>> skippedAt = new LinkedHashMap<>();

	private String skippedWhere() {
		List<String> parts = new ArrayList<>();
		skippedAt.forEach((reason, at) -> parts.add(reason + ": " + String.join("; ", at.subList(0, Math.min(3, at.size())))
			+ (at.size() > 3 ? " and " + (at.size() - 3) + " more" : "")));
		return String.join("; ", parts);
	}

	private ActionResult go(Step next) {
		if (next != step) {
			descendNav = false;
			footingNav = false;
			if (next == Step.DESCEND) {
				descendFrom = ticks;
				descendHeight = pillar.size();
			}
		}
		if (next != Step.GO_CLIMB) {
			toPerch = false;
			keepSide = false;
		}
		if (next != Step.CLIMB) {
			perchClimbY = Integer.MIN_VALUE;
		}
		step = next;
		stepTicks = 0;
		return null;
	}

	/** When the way down the current pillar began, and its height then (for the log). */
	private int descendFrom;
	private int descendHeight;

	private static boolean free(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	/**
	 * Open above the feet up to the height of {@code target}: a pillar here gets within reach and sight of it, not stopped by a
	 * ceiling (eaves, a roof the build put on above it).
	 */
	private static boolean roomToClimb(ClientLevel level, BlockPos feet, BlockPos target) {
		for (int y = feet.getY() + 2; y <= Math.max(feet.getY() + 2, target.getY()); y++) {
			if (!free(level, new BlockPos(feet.getX(), y, feet.getZ()))) {
				return false;
			}
		}
		return true;
	}

	/** Something solid beside, below or above to place against. */
	private static boolean supported(ClientLevel level, BlockPos pos) {
		for (Direction direction : Direction.values()) {
			if (!level.getBlockState(pos.relative(direction)).canBeReplaced()) {
				return true;
			}
		}
		return false;
	}

	/** Scaffolding (or a pillar block) it could not take down: on the litter list, for a clean-up to take away later. */
	private static void leftStanding(Minecraft mc, BlockPos pos) {
		Litter litter = PiAgentClient.litter();
		if (litter != null && mc.level != null && !mc.level.getBlockState(pos).isAir()) {
			litter.add(mc.level, pos, mc.level.getBlockState(pos).getBlock(), "build scaffolding");
		}
	}

	/**
	 * A block put up only for itself (a pillar's, scaffolding, a step down) goes on the litter list as it goes up, not only
	 * when the build stops: a stop it never hears of (the client closed or crashed mid-build) still leaves it owed to the
	 * world. One that is the plan's own block in a spot of the plan is not litter.
	 */
	private void putUpForItself(Minecraft mc, BlockPos pos) {
		putUp = putUp == null ? new AABB(pos) : putUp.minmax(new AABB(pos));
		Target plan = planned.get(pos);
		if (mc.level == null || (plan != null && plan.block() != null && !plan.clear() && mc.level.getBlockState(pos).is(plan.block()))) {
			return;
		}
		leftStanding(mc, pos);
	}

	/** The box round every block it put up for itself in this build (null before the first). */
	private AABB putUp;

	/** A block of the plan stands at {@code pos}: whatever the litter list said of that spot no longer holds. */
	private static void planBlockIn(BlockPos pos) {
		Litter litter = PiAgentClient.litter();
		if (litter != null) {
			litter.forget(pos);
		}
	}

	/** The first solid block below, within {@link #MAX_SCAFFOLD_DEPTH}; null if none. */
	private static BlockPos groundBelow(ClientLevel level, BlockPos pos) {
		for (int dy = 1; dy <= MAX_SCAFFOLD_DEPTH; dy++) {
			BlockPos below = pos.below(dy);
			if (!level.getBlockState(below).canBeReplaced()) {
				return below;
			}
		}
		return null;
	}

	/**
	 * For a block with nothing to be placed against: the next block of scaffolding to put up for it, as a player gets a
	 * block out into the air: bridged out from the side of a block near it (one or two temporary blocks, at its height
	 * before below it; live, 2026-11-17: tower posts beside the castle's walls skipped for want of ground under them), else
	 * the bottom of what is still missing of a column from the ground under it; null when there is neither.
	 */
	private BlockPos supportSpot(ClientLevel level, LocalPlayer player, BlockPos pos) {
		BlockPos bridge = bridgeSpot(level, player, pos);
		if (bridge != null) {
			return bridge;
		}
		BlockPos ground = groundBelow(level, pos);
		return ground == null ? null : ground.above();
	}

	/** Ways out from a block to bridge to it: sideways, then down. */
	private static final List<Direction> BRIDGE_WAYS = List.of(Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.DOWN);

	/**
	 * The first block of the shortest bridge of temporary blocks to {@code pos}: a free spot beside it that has a solid
	 * block beside it (one block), else a free spot beside it and one beside that which has (two, the far one first);
	 * all at its height before one going down, the nearest to the eyes of equals. Null if none.
	 */
	private BlockPos bridgeSpot(ClientLevel level, LocalPlayer player, BlockPos pos) {
		Vec3 eye = player.getEyePosition();
		BlockPos best = null;
		int bestRank = Integer.MAX_VALUE;
		for (Direction first : BRIDGE_WAYS) {
			BlockPos near = pos.relative(first);
			if (!bridgeable(level, player, near)) {
				continue;
			}
			int down = first == Direction.DOWN ? 1 : 0;
			List<BlockPos> spots = new ArrayList<>();
			List<Integer> ranks = new ArrayList<>();
			if (supported(level, near)) {
				spots.add(near);
				ranks.add(down);
			}
			for (Direction second : BRIDGE_WAYS) {
				BlockPos far = near.relative(second);
				if (!far.equals(pos) && bridgeable(level, player, far) && supported(level, far)) {
					spots.add(far);
					ranks.add(2 + down + (second == Direction.DOWN ? 1 : 0));
				}
			}
			for (int i = 0; i < spots.size(); i++) {
				BlockPos spot = spots.get(i);
				int rank = ranks.get(i);
				if (rank < bestRank || rank == bestRank && Vec3.atCenterOf(spot).distanceToSqr(eye) < Vec3.atCenterOf(best).distanceToSqr(eye)) {
					best = spot;
					bestRank = rank;
				}
			}
		}
		return best;
	}

	/** A spot a temporary block may go in: empty, no fluid, not a spot of the build, not where the player is. */
	private boolean bridgeable(ClientLevel level, LocalPlayer player, BlockPos spot) {
		BlockState state = level.getBlockState(spot);
		return state.canBeReplaced() && state.getFluidState().isEmpty() && free(level, spot) && !targetSpots.contains(spot)
			&& !player.getBoundingBox().intersects(new AABB(spot));
	}

	/** Why a block with nothing to be placed against gets no scaffolding ({@link #supportSpot} found none): what was looked at. */
	private static String noSupportWhy() {
		return "nothing to bridge out from within 2 blocks beside or below it, nothing within " + MAX_SCAFFOLD_DEPTH
			+ " blocks below to build it on, and no column beside it open from the ground to pillar up to a step under it";
	}

	/** A step under a block: the first temporary block, under it, and the ground to put up the pillar beside that from. */
	private record StepUp(BlockPos first, BlockPos stand) {
	}

	/**
	 * For a block with nothing to bridge from within two and no ground within six under it (where {@link #supportSpot}
	 * gives up; live, 2026-11-16 to 17: about 800 upper-floor planks put in by hand one per turn, a stretch at a time
	 * from a temporary step put up under it): as a player does, its own pillar up in a column beside it to a step two to
	 * four under it, a temporary block put against the step's side under the block, and ({@link #supportSpot} carrying on
	 * from there) the rest on top of that up to it. The shortest step first, of equals the column nearest the player; null
	 * if no column beside it is open from the ground to above the step (the head's room up there) within
	 * {@link #MAX_PILLAR}.
	 */
	private StepUp stepUp(ClientLevel level, LocalPlayer player, BlockPos pos) {
		for (int down = 2; down <= 4; down++) {
			BlockPos first = pos.below(down);
			if (!bridgeable(level, player, first)) {
				continue;
			}
			BlockPos best = null;
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos column = first.relative(direction);
				if (!free(level, column.above()) || !free(level, column.above(2)) || targetSpots.contains(column.above()) || targetSpots.contains(column.above(2))) {
					continue;
				}
				for (int dy = 0; dy <= MAX_PILLAR; dy++) {
					BlockPos stand = column.below(dy);
					if (!free(level, stand) || targetSpots.contains(stand)) {
						break;
					}
					if (!free(level, stand.below())) {
						if (!unreachable(stand, player) && !targetSpots.contains(stand.below()) && level.getBlockState(stand.below()).getFluidState().isEmpty()
							&& (best == null || stand.distSqr(player.blockPosition()) < best.distSqr(player.blockPosition()))) {
							best = stand;
						}
						break;
					}
				}
			}
			if (best != null) {
				return new StepUp(first, best);
			}
		}
		return null;
	}

	/**
	 * Up on its pillar (or stepped off it up there) with nothing of the plan that has anything to be placed against yet (a
	 * floor up in the air): the next block of its scaffolding from up here, where it is in reach, a climb on up the pillar
	 * or a walk at this height gets it in reach, rather than coming down and climbing again from the ground for each block
	 * of it (live, 2026-11-17: 9 climbs and nothing placed in 111 s). False when there is none to put up from here.
	 */
	private boolean supportFromHere(ClientLevel level, LocalPlayer player, List<Target> candidates, boolean onPillar) {
		Item item = scaffoldItem(player);
		if (item == null || candidates.stream().anyMatch(target -> !target.clear() && supported(level, target.pos()))) {
			return false;
		}
		for (Target target : candidates) {
			if (target.clear()) {
				continue;
			}
			BlockPos spot = supportSpot(level, player, target.pos());
			if (spot == null || player.getBoundingBox().intersects(new AABB(spot))) {
				continue;
			}
			supporting = target;
			current = new Target(spot, null, item);
			if (Reach.inReach(player, spot)) {
				placeTask = place(spot, item);
				go(Step.PLACE);
				return true;
			}
			if (onPillar && spot.getY() > player.getY() && pillar.size() < MAX_PILLAR && free(level, player.blockPosition().above(2))
				&& Math.hypot(spot.getX() + 0.5 - player.getX(), spot.getZ() + 0.5 - player.getZ()) <= Reach.reach(player) - 0.8) {
				startClimb(player);
				return true;
			}
			BlockPos stand = levelSpot(level, player, spot);
			if (stand != null) {
				climbSpot = stand;
				climbAfter = false;
				climbNav = false;
				fromPillar = true;
				go(Step.GO_CLIMB);
				return true;
			}
		}
		return false;
	}

	/**
	 * Its scaffolding (not the pillar under it) in reach and breakable from where it stands up high, and not needed: beside
	 * no block still to place (it may be what that is placed against), not in the column or the bridge still going up for
	 * one with nothing to be placed against, not its walk back onto the pillar; the highest first, or null.
	 */
	private BlockPos scaffoldInReach(ClientLevel level, LocalPlayer player) {
		scaffold.removeIf(pos -> level.getBlockState(pos).isAir());
		boolean onPillar = onPillar(player);
		List<BlockPos> placing = pending.stream().filter(target -> !target.clear()).map(Target::pos).toList();
		List<BlockPos> unsupported = placing.stream().filter(pos -> !supported(level, pos)).toList();
		return scaffold.stream().filter(pos -> !pillar.contains(pos) && !stepBlocks.contains(pos) && Reach.inReach(player, pos) && breakableFromHere(level, player, pos)
			&& !player.getBoundingBox().inflate(0, 0.1, 0).intersects(new AABB(pos)) && (onPillar || !wayBack(pos))
			&& placing.stream().noneMatch(spot -> spot.distManhattan(pos) == 1)
			&& unsupported.stream().noneMatch(spot -> spot.distManhattan(pos) <= 2 || spot.getX() == pos.getX() && spot.getZ() == pos.getZ() && spot.getY() > pos.getY()))
			.max(Comparator.comparingInt(BlockPos::getY)).orElse(null);
	}

	private static boolean clearable(BlockState state) {
		String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		return CLEARABLE.contains(path) || CLEARABLE_SUFFIXES.stream().anyMatch(path::endsWith) || state.canBeReplaced();
	}

	/** When the work began (ms, for what it broke outside the plan), and what its walks kept whole before it. */
	private long startedAt;
	private Set<Block> keptBefore;
	private Set<Block> keptOnWalks = Set.of();

	/** The kinds of block the plan breaks on purpose: what stands in its spots to clear, and in spots that get another block. */
	private Set<Block> planBreaks(ClientLevel level) {
		Set<Block> kinds = new HashSet<>();
		for (Target target : planned.values()) {
			BlockState state = level.getBlockState(target.pos());
			if (!state.canBeReplaced() && (target.clear() || !state.is(target.block()))) {
				kinds.add(state.getBlock());
			}
		}
		return kinds;
	}

	/**
	 * What walks keep whole while working to a plan: the land's living and valuable blocks (leaves, logs, ores), except
	 * the kinds the plan itself breaks. Getting to a spot is never worth a tree or an ore that is not the plan's.
	 */
	static Set<Block> keptOnTheWay(Set<Block> planBreaks) {
		Set<Block> kept = new HashSet<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			BlockState state = block.defaultBlockState();
			if (!planBreaks.contains(block) && (state.is(net.minecraft.tags.BlockTags.LEAVES) || state.is(net.minecraft.tags.BlockTags.LOGS)
				|| BuiltInRegistries.BLOCK.getKey(block).getPath().endsWith("_ore"))) {
				kept.add(block);
			}
		}
		return kept;
	}

	/** Its walks back to keeping whole what they kept before it began. */
	private void restoreKept() {
		if (keptBefore != null && runner.navigator() != null) {
			runner.navigator().keepWhole(keptBefore);
			keptBefore = null;
		}
	}

	/** What the build broke outside its plan (net, from the change ledger): its own scaffolding taken down again is not. */
	private List<Changes.Entry> brokenOutsidePlan(ClientLevel level) {
		return Changes.brokenOutside(level, startedAt, action.type(), pos -> planned.containsKey(pos) || companions.contains(pos));
	}

	/** A scaffold block that is not needed for the build itself (dirt, cobblestone...), or null. */
	private Item scaffoldItem(LocalPlayer player) {
		int index = Inventories.scaffoldBlock(player, 1, true, item -> Inventories.count(player, item) > reserved(item));
		return index < 0 ? null : player.getInventory().getItem(index).getItem();
	}

	/** How many of an item the blocks still to place need. */
	private int reserved(Item item) {
		int reserved = 0;
		for (Target target : pending) {
			if (target.item() == item) {
				reserved++;
			}
		}
		return reserved;
	}

	@Override
	public void stop(Minecraft mc) {
		logTimes("stopped");
		restoreKept();
		if (prepared && !finished && !action.preview() && !pending.isEmpty() && area != null) {
			JsonObject json = Terrain.boxJson(area);
			json.addProperty("at", System.currentTimeMillis());
			json.addProperty("placed", placed);
			json.addProperty("stillToPlace", pending.size());
			lastUnfinished = json;
		}
		if (placeTask != null) {
			placeTask.stop(mc);
		}
		if (step == Step.STEP_DOWN) {
			stepDown.stop(mc);
		}
		Litter litter = PiAgentClient.litter();
		if (litter != null && mc.level != null) {
			// stopped before taking its scaffolding down: the clean-up does it later
			for (BlockPos pos : java.util.stream.Stream.concat(scaffold.stream(), pillar.stream()).toList()) {
				if (!mc.level.getBlockState(pos).isAir() && !pos.equals(adoptedBase)) {
					putUpForItself(mc, pos);
				}
			}
		}
		stopDigging(mc);
		mc.options.keyJump.setDown(false);
		mc.options.keyShift.setDown(false);
		ActionRunner.releaseMovement(mc);
		if (runner.navigator() != null) {
			runner.navigator().allowDigOut(false);
		}
	}
}
