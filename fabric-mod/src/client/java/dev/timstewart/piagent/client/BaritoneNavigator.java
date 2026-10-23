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
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;

/**
 * Pathfinding through Baritone's API. Baritone is set up for an agent on someone else's world: no chat control (only
 * this API drives it), no rendering, no inventory shuffling, no parkour, and by default no breaking or placing blocks
 * while walking. Mining turns breaking on for its own duration only.
 */
final class BaritoneNavigator implements Navigator {
	/** Ticks a newly started process gets to become active before "inactive" counts as finished. */
	private static final int START_GRACE_TICKS = 10;

	private enum Mode { IDLE, GOAL, FOLLOW, MINE }

	private final IBaritone baritone;
	private Mode mode = Mode.IDLE;
	private Goal goal;
	private int ticksSinceStart;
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
	public void goToReach(BlockPos block) {
		startGoal(new GoalGetToBlock(block));
	}

	@Override
	public void runAway(BlockPos from, int distance) {
		startGoal(new GoalRunAway(distance, from));
	}

	private void startGoal(Goal newGoal) {
		cancel();
		setBreaking(false);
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
	public void mine(Block block, int totalWanted) {
		cancel();
		setBreaking(true);
		mode = Mode.MINE;
		ticksSinceStart = 0;
		lastEvent = null;
		baritone.getMineProcess().mine(totalWanted, block);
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
		String why = lastEvent == PathEvent.CALC_FAILED || lastEvent == PathEvent.NEXT_CALC_FAILED
			? "no path found"
			: "pathfinding stopped before arriving" + (lastEvent == null ? "" : " (" + lastEvent.name().toLowerCase() + ")");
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
		setBreaking(false);
		Minecraft mc = Minecraft.getInstance();
		mc.options.keyUp.setDown(false);
		mc.options.keyJump.setDown(false);
	}

	private static void setBreaking(boolean allowed) {
		BaritoneAPI.getSettings().allowBreak.value = allowed;
	}
}
