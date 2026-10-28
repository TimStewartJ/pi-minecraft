package dev.timstewart.piagent.client;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.event.events.PathEvent;
import baritone.api.event.listener.AbstractGameEventListener;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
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
	public void goToReach(BlockPos block) {
		startGoal(new GoalGetToBlock(block));
	}

	@Override
	public void digToReach(BlockPos block) {
		startGoal(new GoalGetToBlock(block));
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

	private void startGoal(Goal newGoal) {
		cancel();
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
			: "no walkable path (walking only pushes through leaves; dig: true lets it break a way and climb on carried blocks)";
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
