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
 * this API drives it), no rendering, no inventory shuffling, no parkour, and by default no breaking (except leaves) or
 * placing blocks while walking. Mining turns breaking on for its own duration only.
 */
final class BaritoneNavigator implements Navigator {
	/** Ticks a newly started process gets to become active before "inactive" counts as finished. */
	private static final int START_GRACE_TICKS = 10;

	private enum Mode { IDLE, GOAL, FOLLOW, MINE }

	/** Leaves, by name (block tags are not known until the client joins a world). */
	private static final List<Block> LEAVES = BuiltInRegistries.BLOCK.stream().filter(block -> path(block).endsWith("_leaves")).toList();
	/**
	 * Natural terrain a stuck player would dig through (never building blocks such as planks, bricks or cobblestone):
	 * used only when there is no walkable way at all, for example out of a mining pit.
	 */
	private static final Set<String> TERRAIN = Set.of("stone", "deepslate", "dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol",
		"mycelium", "gravel", "sand", "red_sand", "clay", "andesite", "diorite", "granite", "tuff", "calcite", "netherrack", "snow_block", "snow",
		"mud", "moss_block", "dripstone_block", "pointed_dripstone", "sandstone", "red_sandstone", "short_grass", "tall_grass", "fern", "large_fern");
	private static final List<Block> DIGGABLE = BuiltInRegistries.BLOCK.stream()
		.filter(block -> path(block).endsWith("_leaves") || path(block).endsWith("_ore") || TERRAIN.contains(path(block))).toList();
	/** Never broken on the way to anything, mining included: blocks someone may have built with (see {@link Careful#building}). */
	private static final List<Block> BUILDING = Careful.building();

	private static String path(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).getPath();
	}

	private final IBaritone baritone;
	private Mode mode = Mode.IDLE;
	private Goal goal;
	private int ticksSinceStart;
	/** The current goal is being retried digging through terrain (and climbing with throwaway blocks). */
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
		settings.blocksToDisallowBreaking.value = new java.util.ArrayList<>(BUILDING);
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
	public void allowDigOut(boolean allowed) {
		digOutAllowed = allowed;
	}

	@Override
	public void goToReach(BlockPos block) {
		startGoal(new GoalGetToBlock(block));
	}

	@Override
	public void runAway(BlockPos from, int distance) {
		startGoal(new GoalRunAway(distance, from));
	}

	private boolean digOutAllowed = true;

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
	public void mine(java.util.List<Block> blocks, int totalWanted) {
		cancel();
		setBreaking(true);
		// what is being mined may be broken; every other building block stays off limits on the way to it
		java.util.List<Block> disallowed = new java.util.ArrayList<>(BUILDING);
		disallowed.removeAll(blocks);
		BaritoneAPI.getSettings().blocksToDisallowBreaking.value = disallowed;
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
			// no way on foot: try once more allowed to dig through natural terrain and to climb on throwaway blocks
			PiAgentClient.LOG.info("pi-agent: no walkable path to {}; digging a way", goal);
			digOut = true;
			Settings settings = BaritoneAPI.getSettings();
			settings.allowBreakAnyway.value = new java.util.ArrayList<>(DIGGABLE);
			// throwaway blocks to climb on would be left standing: a careful world gets a dug staircase instead
			settings.allowPlace.value = !Careful.enabled();
			ticksSinceStart = 0;
			lastEvent = null;
			baritone.getCustomGoalProcess().setGoalAndPath(goal);
			return State.running();
		}
		// Baritone reports a search that found no way at all as cancelled
		String why = lastEvent == PathEvent.CALC_FAILED || lastEvent == PathEvent.NEXT_CALC_FAILED || lastEvent == PathEvent.CANCELED
			? "no path found, even digging through natural terrain (walking never breaks building blocks; minecraft_collect_block digs its way to blocks in the ground)"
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
		if (BaritoneAPI.getSettings().blocksToDisallowBreaking.value.size() != BUILDING.size()) {
			BaritoneAPI.getSettings().blocksToDisallowBreaking.value = new java.util.ArrayList<>(BUILDING);
		}
		if (digOut) {
			digOut = false;
			Settings settings = BaritoneAPI.getSettings();
			settings.allowBreakAnyway.value = new java.util.ArrayList<>(LEAVES);
			settings.allowPlace.value = false;
		}
		setBreaking(false);
		Minecraft mc = Minecraft.getInstance();
		mc.options.keyUp.setDown(false);
		mc.options.keyJump.setDown(false);
	}

	private static void setBreaking(boolean allowed) {
		BaritoneAPI.getSettings().allowBreak.value = allowed;
	}
}
