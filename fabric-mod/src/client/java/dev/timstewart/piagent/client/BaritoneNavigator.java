package dev.timstewart.piagent.client;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.event.events.PathEvent;
import baritone.api.event.listener.AbstractGameEventListener;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalComposite;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalRunAway;
import baritone.api.pathing.goals.GoalXZ;
import baritone.api.process.IBaritoneProcess;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;

/**
 * Pathfinding through Baritone's API. Baritone is set up for an agent on someone else's world: no chat control (only
 * this API drives it), no rendering, no inventory shuffling, no parkour, and by default no breaking (except pushing
 * through leaves) or placing blocks while walking. Mining, and walking the agent allows to dig, turn breaking on for
 * their own duration only, first putting a digging tool that is not worn out on the hotbar when one is carried only
 * further in (Baritone digs with the hotbar's tools alone). Which blocks may go is not decided here: the agent's protected areas ({@link Areas}) are
 * enforced on every break by the game-mode guard.
 */
final class BaritoneNavigator implements Navigator {
	/** Ticks a newly started process gets to become active before "inactive" counts as finished. */
	private static final int START_GRACE_TICKS = 10;

	private enum Mode { IDLE, GOAL, FOLLOW, MINE }

	/** Leaves, by name (block tags are not known until the client joins a world). */
	private static final List<Block> LEAVES = BuiltInRegistries.BLOCK.stream().filter(block -> path(block).endsWith("_leaves")).toList();

	private static String path(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).getPath();
	}

	private final IBaritone baritone;
	private Mode mode = Mode.IDLE;
	private Goal goal;
	private int ticksSinceStart;
	/** The current goal is being retried digging through what is in the way (and climbing on carried blocks). */
	private boolean digOut;
	private volatile PathEvent lastEvent;

	BaritoneNavigator() {
		baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
		configure(BaritoneAPI.getSettings());
		baritone.getGameEventHandler().registerEventListener(new AbstractGameEventListener() {
			@Override
			public void onPathEvent(PathEvent event) {
				lastEvent = event;
			}
		});
	}

	private static void configure(Settings settings) {
		settings.chatControl.value = false;
		settings.chatControlAnyway.value = false;
		settings.prefixControl.value = false;
		settings.echoCommands.value = false;
		settings.chatDebug.value = false;
		settings.desktopNotifications.value = false;
		settings.renderPath.value = false;
		settings.renderGoal.value = false;
		settings.renderSelection.value = false;
		settings.renderSelectionBoxes.value = false;
		settings.allowInventory.value = false;
		settings.allowParkour.value = false;
		settings.allowParkourPlace.value = false;
		settings.allowBreak.value = false;
		settings.allowPlace.value = false;
		// except leaves: pushing through foliage is how a player gets out of a tree canopy or a dense forest
		settings.allowBreakAnyway.value = new java.util.ArrayList<>(LEAVES);
		settings.blocksToDisallowBreaking.value = new java.util.ArrayList<>();
		// no falls that hurt: at most three blocks (Baritone's default, kept explicitly), and no planned long fall onto a
		// water bucket placed on the way down (the default with a bucket in the hotbar: up to 20 blocks, and a missed
		// placement on a laggy server is a 20-block fall)
		settings.maxFallHeightNoWater.value = Footing.SAFE_DROP;
		settings.allowWaterBucketFall.value = false;
		// mine with the right tool or by hand, never with a weapon, and stop using a tool before it breaks
		settings.autoTool.value = true;
		settings.useSwordToMine.value = false;
		settings.itemSaver.value = true;
		settings.logger.value = component -> PiAgentClient.LOG.info("[baritone] {}", component.getString());
	}

	@Override
	public String name() {
		return "baritone";
	}

	private Set<Block> keptWhole = Set.of();

	@Override
	public void keepWhole(Set<Block> blocks) {
		keptWhole = Set.copyOf(blocks);
		Settings settings = BaritoneAPI.getSettings();
		settings.blocksToDisallowBreaking.value = new java.util.ArrayList<>(keptWhole);
		settings.allowBreakAnyway.value = new java.util.ArrayList<>(LEAVES.stream().filter(block -> !keptWhole.contains(block)).toList());
	}

	@Override
	public Set<Block> keptWhole() {
		return keptWhole;
	}

	@Override
	public void goTo(BlockPos target, double range) {
		int radius = (int)Math.floor(range);
		startGoal(radius < 1 ? new GoalBlock(target) : new GoalNear(target, radius));
		goalCenter = target;
	}

	/** Where the current goal is, for digging toward it a stretch at a time; null for a goal with no one spot. */
	private BlockPos goalCenter;
	/**
	 * The whole goal while digging toward it a stretch (a leg) at a time: one search does not reach through much more
	 * than 25 blocks of rock (it gives up before it has a first stretch to dig), so a player's way of getting up out of a
	 * deep cave, or down to something far below, is a few blocks of it, then the next. Null when not in legs.
	 */
	private Goal legsTo;
	/** Walking a leg now (else trying the whole goal again); how far a leg goes; legs dug so far. */
	private boolean onLeg;
	private int legLength;
	private int legs;
	private double legStartDistance;
	/** The first leg's length; a leg that finds no way is tried again half as long, down to {@link #SHORTEST_LEG}. */
	private static final int FIRST_LEG = 16;
	private static final int SHORTEST_LEG = 4;
	/** From this close the whole goal is searched for again instead of another leg. */
	private static final int WHOLE_SEARCH_WITHIN = 20;
	private static final int MAX_LEGS = 64;

	/** Starts the next leg toward {@link #legsTo}: {@link #legLength} blocks along the straight line from the feet to it. */
	private void startLeg(BlockPos feet) {
		double dx = goalCenter.getX() - feet.getX();
		double dy = goalCenter.getY() - feet.getY();
		double dz = goalCenter.getZ() - feet.getZ();
		double scale = Math.min(1, legLength / Math.sqrt(dx * dx + dy * dy + dz * dz));
		BlockPos to = feet.offset((int)Math.round(dx * scale), (int)Math.round(dy * scale), (int)Math.round(dz * scale));
		PiAgentClient.LOG.info("pi-agent: no path dug all the way to {}; digging {} blocks of it first, to {}", legsTo, legLength, to.toShortString());
		legStartDistance = Math.sqrt(feet.distSqr(goalCenter));
		onLeg = true;
		legs++;
		restart(new GoalNear(to, 2));
	}

	/** After a leg: the whole goal once near enough, else the next leg; false when the whole goal is reached. */
	private boolean nextLeg(BlockPos feet) {
		if (legsTo.isInGoal(feet)) {
			return false;
		}
		if (onLeg && Math.sqrt(feet.distSqr(goalCenter)) > WHOLE_SEARCH_WITHIN && legs < MAX_LEGS) {
			startLeg(feet);
		} else {
			onLeg = false;
			restart(legsTo);
		}
		return true;
	}

	/** Paths to another goal within the same walk (its settings kept). */
	private void restart(Goal next) {
		goal = next;
		resetProgress();
		unsticks = 0;
		ticksSinceStart = 0;
		lastEvent = null;
		baritone.getCustomGoalProcess().setGoalAndPath(next);
	}

	@Override
	public void allowGapJumps(boolean allowed) {
		gapJumpsNext = allowed;
	}

	@Override
	public void leading(boolean on) {
		BaritoneAPI.getSettings().allowSprint.value = !on;
	}

	/** For the next goal only (cancelling the last one resets the setting). */
	private boolean gapJumpsNext;

	@Override
	public void allowDigOut(boolean allowed) {
		digOutAllowed = allowed;
	}

	@Override
	public void digOption(boolean offered) {
		digOffered = offered;
	}

	/** The running action has a dig option (move_to, go_to_player, pick_up_items). */
	private boolean digOffered = true;

	@Override
	public void goToReach(BlockPos block) {
		startGoal(new GoalGetToBlock(block));
		goalCenter = block;
	}

	@Override
	public void goToAny(List<BlockPos> spots) {
		startGoal(new GoalComposite(spots.stream().map(GoalBlock::new).toArray(Goal[]::new)));
	}

	@Override
	public void digToReach(BlockPos block) {
		BlockPos feet = baritone.getPlayerContext().playerFeet();
		if (feet.getY() - block.getY() < STAIR_DEPTH) {
			startGoal(new GoalGetToBlock(block));
			setBreaking(true);
			return;
		}
		// two or more below: down by a stair it can walk back up, as a player does, never a shaft straight down (Baritone's
		// cheapest way, which leaves it at the bottom of a hole with no way out on foot); from right beside it, or first
		// to the column above it
		boolean beside = Math.max(Math.abs(feet.getX() - block.getX()), Math.abs(feet.getZ() - block.getZ())) <= 1;
		List<BlockPos> steps = beside ? stairDown(feet, block) : List.of();
		startGoal(beside ? new GoalBlock(steps.get(0)) : new GoalXZ(block.getX(), block.getZ()));
		setBreaking(true);
		stairTo = block;
		stairAbove = !beside;
		if (beside) {
			stairSteps.addAll(steps.subList(1, steps.size()));
		}
	}

	/** Levels below the feet from which a block is dug down to by a stair: a hole two deep cannot be walked out of. */
	private static final int STAIR_DEPTH = 2;
	/** The ring of columns round a block's column, in order (each beside the last): edges at even places, corners at odd. */
	private static final int[][] RING = {{1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
	/** Digging down by a stair to this block (null: not); the steps still to stand on; first going to the column above it. */
	private BlockPos stairTo;
	private final java.util.ArrayDeque<BlockPos> stairSteps = new java.util.ArrayDeque<>();
	private boolean stairAbove;

	/**
	 * The cells to stand on, one lower each (or level, at the end), digging down from {@code feet} (in or beside the
	 * column of {@code block}) to level with {@code block} and beside it: round the ring of columns about the block's,
	 * each column dug again only eight steps (levels) further down, so every step keeps its floor and the headroom to
	 * walk back up. Its column stays standing.
	 */
	static List<BlockPos> stairDown(BlockPos feet, BlockPos block) {
		List<BlockPos> steps = new java.util.ArrayList<>();
		int x = feet.getX() - block.getX();
		int z = feet.getZ() - block.getZ();
		int y = feet.getY();
		if (x == 0 && z == 0) {
			// right above it: step off to the side
			x = 1;
			steps.add(new BlockPos(block.getX() + x, --y, block.getZ() + z));
		}
		int at = 0;
		for (int i = 0; i < RING.length; i++) {
			if (RING[i][0] == x && RING[i][1] == z) {
				at = i;
			}
		}
		while (y > block.getY()) {
			at = (at + 1) % RING.length;
			steps.add(new BlockPos(block.getX() + RING[at][0], --y, block.getZ() + RING[at][1]));
		}
		if (at % 2 == 1) {
			// level with it at a corner: one more step on round to beside it
			at = (at + 1) % RING.length;
			steps.add(new BlockPos(block.getX() + RING[at][0], y, block.getZ() + RING[at][1]));
		}
		return steps;
	}

	/** Whether it is digging a stair down to a block right now. */
	@Override
	public boolean diggingStair() {
		return stairTo != null;
	}

	/** The next leg of a stair down (the next step, the column above, or at last the block itself); false when done. */
	private boolean nextStairLeg() {
		BlockPos block = stairTo;
		Goal next;
		if (stairAbove) {
			stairAbove = false;
			BlockPos feet = baritone.getPlayerContext().playerFeet();
			List<BlockPos> steps = feet.getY() - block.getY() < STAIR_DEPTH ? List.of() : stairDown(feet, block);
			stairSteps.addAll(steps);
		}
		if (!stairSteps.isEmpty()) {
			next = new GoalBlock(stairSteps.poll());
		} else {
			stairTo = null;
			next = new GoalGetToBlock(block);
			if (next.isInGoal(baritone.getPlayerContext().playerFeet())) {
				return false;
			}
		}
		goal = next;
		resetProgress();
		ticksSinceStart = 0;
		lastEvent = null;
		baritone.getCustomGoalProcess().setGoalAndPath(next);
		return true;
	}

	/** A leg of the stair failed: get within reach of the block Baritone's own way after all. */
	private void stairFailed() {
		BlockPos block = stairTo;
		stairTo = null;
		stairSteps.clear();
		stairAbove = false;
		PiAgentClient.LOG.info("pi-agent: no stair down to {}; digging Baritone's way", block.toShortString());
		goal = new GoalGetToBlock(block);
		resetProgress();
		unsticks = 0;
		ticksSinceStart = 0;
		lastEvent = null;
		baritone.getCustomGoalProcess().setGoalAndPath(goal);
	}

	@Override
	public void digToAny(List<BlockPos> spots) {
		goToAny(spots);
		setBreaking(true);
	}

	@Override
	public void runAway(BlockPos from, int distance) {
		startGoal(new GoalRunAway(distance, from));
	}

	/** Off unless the running action allows it (the agent's dig option); building turns it off for itself. */
	private boolean digOutAllowed;

	/** Whether pathfinding is digging and climbing its way through right now (the blocks it places are footholds). */
	boolean diggingOut() {
		return digOut;
	}

	/** No real movement for this many ticks while a path is being walked. */
	private static final int STUCK_TICKS = 80;
	private static final int UNSTICK_TICKS = 20;
	private static final int MAX_UNSTICKS = 2;
	private net.minecraft.world.phys.Vec3 progressAt;
	private int progressTicks;
	private long progressSince;
	private int unsticks;
	private int unstickTicks;
	private net.minecraft.world.phys.Vec3 unstickTo;

	private void resetProgress() {
		progressAt = null;
		progressTicks = 0;
	}

	/** Whether the player has moved less than a third of a block over the last {@link #STUCK_TICKS} ticks. */
	private boolean noProgress() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return false;
		}
		net.minecraft.world.phys.Vec3 now = mc.player.position();
		// working out a path, or digging a way through, stands still on purpose
		boolean busyStill = digOut || baritone.getPathingBehavior().getInProgress().isPresent();
		if (busyStill || progressAt == null || now.distanceTo(progressAt) > 0.35) {
			progressAt = now;
			progressTicks = 0;
			progressSince = System.nanoTime();
			return false;
		}
		return ++progressTicks > STUCK_TICKS && System.nanoTime() - progressSince > 5_000_000_000L;
	}

	/** The nearest cell next to the player with room for feet and head and ground under it (not where it stands). */
	private static BlockPos openSpotNear(Minecraft mc, Player player) {
		BlockPos feet = player.blockPosition();
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 1, 1))) {
			if (pos.getX() == feet.getX() && pos.getZ() == feet.getZ()) {
				continue;
			}
			boolean room = mc.level.getBlockState(pos).getCollisionShape(mc.level, pos).isEmpty()
				&& mc.level.getBlockState(pos.above()).getCollisionShape(mc.level, pos.above()).isEmpty();
			boolean ground = !mc.level.getBlockState(pos.below()).getCollisionShape(mc.level, pos.below()).isEmpty();
			double distance = player.position().distanceToSqr(net.minecraft.world.phys.Vec3.atBottomCenterOf(pos));
			if (room && ground && distance < bestDistance) {
				best = pos.immutable();
				bestDistance = distance;
			}
		}
		return best;
	}

	private void startGoal(Goal newGoal) {
		cancel();
		stairTo = null;
		stairSteps.clear();
		stairAbove = false;
		goalCenter = null;
		legsTo = null;
		onLeg = false;
		legs = 0;
		resetProgress();
		unsticks = 0;
		unstickTicks = 0;
		setBreaking(false);
		BaritoneAPI.getSettings().allowParkour.value = gapJumpsNext;
		gapJumpsNext = false;
		goal = newGoal;
		mode = Mode.GOAL;
		ticksSinceStart = 0;
		lastEvent = null;
		baritone.getCustomGoalProcess().setGoalAndPath(newGoal);
	}

	@Override
	public void follow(String username, double range) {
		cancel();
		setBreaking(false);
		Settings settings = BaritoneAPI.getSettings();
		settings.followRadius.value = Math.max(1, (int)Math.round(range));
		mode = Mode.FOLLOW;
		ticksSinceStart = 0;
		baritone.getFollowProcess().follow(entity -> entity instanceof Player player && player.getGameProfile().name().equalsIgnoreCase(username));
	}

	@Override
	public void mine(java.util.List<Block> blocks, int totalWanted) {
		cancel();
		setBreaking(true);
		mode = Mode.MINE;
		ticksSinceStart = 0;
		lastEvent = null;
		baritone.getMineProcess().mine(totalWanted, blocks.toArray(Block[]::new));
	}

	@Override
	public State poll() {
		ticksSinceStart++;
		return switch (mode) {
			case IDLE -> State.done("idle");
			case FOLLOW -> State.running();
			case GOAL -> pollGoal();
			case MINE -> pollProcess(baritone.getMineProcess(), "mining finished");
		};
	}

	private State pollGoal() {
		BlockPos feet = baritone.getPlayerContext().playerFeet();
		boolean active = baritone.getCustomGoalProcess().isActive() || baritone.getPathingBehavior().isPathing();
		if (goal.isInGoal(feet) && (!active || lastEvent == PathEvent.AT_GOAL)) {
			if (stairTo != null && nextStairLeg()) {
				return State.running();
			}
			if (legsTo != null && nextLeg(feet)) {
				return State.running();
			}
			finish();
			return State.done("arrived");
		}
		if (unstickTicks > 0) {
			// stepping by hand into the open, then pathing again from there
			Minecraft mc = Minecraft.getInstance();
			if (--unstickTicks == 0 || mc.player == null || ActionRunner.walkToward(mc, mc.player, unstickTo, 0.15)) {
				unstickTicks = 0;
				ActionRunner.releaseMovement(mc);
				resetProgress();
				baritone.getCustomGoalProcess().setGoalAndPath(goal);
			}
			return State.running();
		}
		if (active && noProgress()) {
			// walking but going nowhere (wedged in a gap, half inside a wall): a player wiggles free into the open
			Minecraft mc = Minecraft.getInstance();
			BlockPos open = mc.player == null || mc.level == null ? null : openSpotNear(mc, mc.player);
			if (++unsticks > MAX_UNSTICKS || open == null) {
				if (stairTo != null) {
					stairFailed();
					return State.running();
				}
				String where = feet.toShortString();
				finish();
				return State.failed("stuck at " + where + ": walking made no progress");
			}
			PiAgentClient.LOG.info("pi-agent: no progress walking to {}; stepping to {} first", goal, open.toShortString());
			baritone.getPathingBehavior().cancelEverything();
			unstickTo = net.minecraft.world.phys.Vec3.atBottomCenterOf(open);
			unstickTicks = UNSTICK_TICKS;
			return State.running();
		}
		if (active) {
			return State.running();
		}
		if (ticksSinceStart <= START_GRACE_TICKS) {
			return State.running();
		}
		boolean noPath = lastEvent == PathEvent.CALC_FAILED || lastEvent == PathEvent.NEXT_CALC_FAILED || lastEvent == PathEvent.CANCELED;
		if (stairTo != null) {
			stairFailed();
			return State.running();
		}
		if (noPath && !digOut && digOutAllowed) {
			// no way on foot and the agent allowed digging: try once more breaking what is in the way (the guard keeps
			// protected areas whole) and climbing on carried blocks (listed as footholds, taken away later)
			PiAgentClient.LOG.info("pi-agent: no walkable path to {}; digging a way", goal);
			digOut = true;
			Settings settings = BaritoneAPI.getSettings();
			setBreaking(true);
			settings.allowPlace.value = true;
			ticksSinceStart = 0;
			lastEvent = null;
			baritone.getCustomGoalProcess().setGoalAndPath(goal);
			return State.running();
		}
		if (noPath && digOut && goalCenter != null && legs < MAX_LEGS) {
			// no way dug all the way found by one search: a stretch of it at a time, shorter while none is found
			if (onLeg) {
				legLength /= 2;
			} else if (legsTo == null) {
				legsTo = goal;
				legLength = FIRST_LEG;
			} else if (Math.sqrt(feet.distSqr(goalCenter)) > legStartDistance - 1) {
				// the last leg got it no nearer
				legLength = 0;
			}
			if (legLength >= SHORTEST_LEG) {
				startLeg(feet);
				return State.running();
			}
		}
		// Baritone reports a search that found no way at all as cancelled
		boolean failed = lastEvent == PathEvent.CALC_FAILED || lastEvent == PathEvent.NEXT_CALC_FAILED || lastEvent == PathEvent.CANCELED;
		String why = !failed ? "pathfinding stopped before arriving" + (lastEvent == null ? "" : " (" + lastEvent.name().toLowerCase() + ")")
			: digOut && legsTo != null ? "no path found, even digging through " + SHORTEST_LEG + " blocks at a time toward it (protected areas are never dug through)"
			: digOut ? "no path found, even digging through (protected areas are never dug through)"
			: digOffered ? "no walkable path; with dig: true it may dig through and climb on carried blocks"
			: "no walkable path; a move_to with dig: true may dig a way there first";
		finish();
		return State.failed(why);
	}

	private State pollProcess(IBaritoneProcess process, String doneMessage) {
		if (process.isActive() || ticksSinceStart <= START_GRACE_TICKS) {
			return State.running();
		}
		finish();
		return State.done(doneMessage);
	}

	@Override
	public String activity() {
		return switch (mode) {
			case IDLE -> "idle";
			case GOAL -> "pathing";
			case FOLLOW -> "following";
			case MINE -> "mining";
		};
	}

	@Override
	public boolean hasPath() {
		var pathing = baritone.getPathingBehavior();
		return pathing.hasPath() || pathing.getInProgress().isPresent();
	}

	@Override
	public void cancel() {
		if (mode == Mode.IDLE && !baritone.getPathingBehavior().isPathing()) {
			return;
		}
		baritone.getFollowProcess().cancel();
		baritone.getMineProcess().cancel();
		baritone.getPathingBehavior().cancelEverything();
		finish();
	}

	private void finish() {
		mode = Mode.IDLE;
		goal = null;
		goalCenter = null;
		legsTo = null;
		onLeg = false;
		legs = 0;
		stairTo = null;
		stairSteps.clear();
		stairAbove = false;
		if (digOut) {
			digOut = false;
			BaritoneAPI.getSettings().allowPlace.value = false;
		}
		BaritoneAPI.getSettings().allowParkour.value = false;
		setBreaking(false);
		Minecraft mc = Minecraft.getInstance();
		mc.options.keyUp.setDown(false);
		mc.options.keyJump.setDown(false);
	}

	private static void setBreaking(boolean allowed) {
		BaritoneAPI.getSettings().allowBreak.value = allowed;
		Minecraft mc = Minecraft.getInstance();
		if (allowed && mc.player != null && mc.gameMode != null) {
			// Baritone digs with the hotbar's tools alone, passing over worn ones
			Inventories.toolsOnHotbar(mc, mc.player, BaritoneAPI.getSettings().itemSaverThreshold.value);
		}
	}
}
