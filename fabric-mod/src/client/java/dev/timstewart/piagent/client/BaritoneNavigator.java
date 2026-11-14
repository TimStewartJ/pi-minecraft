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
 * their own duration only. Which blocks may go is not decided here: the agent's protected areas ({@link Areas}) are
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

	@Override
	public void goTo(BlockPos target, double range) {
		int radius = (int)Math.floor(range);
		startGoal(radius < 1 ? new GoalBlock(target) : new GoalNear(target, radius));
	}

	@Override
	public void allowGapJumps(boolean allowed) {
		gapJumpsNext = allowed;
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
	}

	@Override
	public void goToAny(List<BlockPos> spots) {
		startGoal(new GoalComposite(spots.stream().map(GoalBlock::new).toArray(Goal[]::new)));
	}

	@Override
	public void digToReach(BlockPos block) {
		startGoal(new GoalGetToBlock(block));
		setBreaking(true);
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
		if (noPath && !digOut && digOutAllowed) {
			// no way on foot and the agent allowed digging: try once more breaking what is in the way (the guard keeps
			// protected areas whole) and climbing on carried blocks (listed as footholds, taken away later)
			PiAgentClient.LOG.info("pi-agent: no walkable path to {}; digging a way", goal);
			digOut = true;
			Settings settings = BaritoneAPI.getSettings();
			settings.allowBreak.value = true;
			settings.allowPlace.value = true;
			ticksSinceStart = 0;
			lastEvent = null;
			baritone.getCustomGoalProcess().setGoalAndPath(goal);
			return State.running();
		}
		// Baritone reports a search that found no way at all as cancelled
		boolean failed = lastEvent == PathEvent.CALC_FAILED || lastEvent == PathEvent.NEXT_CALC_FAILED || lastEvent == PathEvent.CANCELED;
		String why = !failed ? "pathfinding stopped before arriving" + (lastEvent == null ? "" : " (" + lastEvent.name().toLowerCase() + ")")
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
	}
}
