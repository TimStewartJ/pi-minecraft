package dev.timstewart.piagent.client;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;

/** Pathfinding for agent actions. {@link BaritoneNavigator} when Baritone is installed; otherwise none. */
interface Navigator {
	enum Phase { RUNNING, DONE, FAILED }

	record State(Phase phase, String message) {
		static State running() {
			return new State(Phase.RUNNING, null);
		}

		static State done(String message) {
			return new State(Phase.DONE, message);
		}

		static State failed(String message) {
			return new State(Phase.FAILED, message);
		}
	}

	/** Walk (no breaking or placing) until within {@code range} blocks of {@code target}. */
	void goTo(BlockPos target, double range);

	/** Walk to a spot from which {@code block} can be reached. */
	void goToReach(BlockPos block);

	/** Walk (no breaking or placing) to whichever of {@code spots} pathfinding gets to first. */
	void goToAny(java.util.List<BlockPos> spots);

	/** Get within reach of {@code block}, digging a way to it if needed (a block in the ground). */
	default void digToReach(BlockPos block) {
		goToReach(block);
	}

	/** Whether {@link #digToReach} is digging a stair down to the block right now (it ends beside the block, level with it). */
	default boolean diggingStair() {
		return false;
	}

	/**
	 * Get to whichever of {@code spots} pathfinding gets to first, digging a way if needed (no placing): a step down
	 * into the wall beside a ledge whose every way down on foot is a drop of more than three blocks.
	 */
	default void digToAny(java.util.List<BlockPos> spots) {
		goToAny(spots);
	}

	/**
	 * Whether a goal with no walkable path may be retried digging through what is in the way and climbing on carried
	 * blocks (default false: the agent decides, per action). Building keeps it off: it places its own scaffolding.
	 */
	default void allowDigOut(boolean allowed) {
	}

	/**
	 * Kinds of block no walk breaks, even to dig a way or to push through foliage, until set again (empty: none). A
	 * build keeps what it does not mean to change whole on its walks: the leaves, logs and ores round its work.
	 */
	default void keepWhole(java.util.Set<net.minecraft.world.level.block.Block> blocks) {
	}

	/** What {@link #keepWhole} set last. */
	default java.util.Set<net.minecraft.world.level.block.Block> keptWhole() {
		return java.util.Set.of();
	}

	/**
	 * Whether the running action has a dig option the agent can turn on, so a walk that finds no way says how to
	 * retry: with dig on that action, or (for one without, like dig_block) with a move_to that digs.
	 */
	default void digOption(boolean offered) {
	}

	/**
	 * Whether the next walk may jump a one- or two-block gap at the same height, as a player hops from a scaffold onto a
	 * roof (default off; it goes back off when that walk ends).
	 */
	default void allowGapJumps(boolean allowed) {
	}

	/**
	 * Whether walks are with animals on a lead: at a walk, never sprinting, so they keep up (stays so until turned off;
	 * gap jumps stay off as for every walk).
	 */
	default void leading(boolean on) {
	}

	/** Get at least {@code distance} blocks away from {@code from}, by whatever walkable way there is. */
	void runAway(BlockPos from, int distance);

	/** Keep following the named player at about {@code range} blocks until cancelled. */
	void follow(String username, double range);

	/** Mine any of the blocks until the inventory holds {@code totalWanted} of their drops (breaking only what mining needs). */
	void mine(java.util.List<Block> blocks, int totalWanted);

	/** Progress of the latest goTo, goToReach or mine; follow stays RUNNING. Client thread, once per tick. */
	State poll();

	/** What the navigator is doing, for status: "idle", "pathing", "following", "mining". */
	String activity();

	/** A cancelled path can still be finishing an uninterruptible step. */
	boolean hasPath();

	void cancel();

	/** "baritone" or "none". */
	String name();

	static Navigator create() {
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("baritone")) {
			try {
				return new BaritoneNavigator();
			} catch (LinkageError | RuntimeException e) {
				PiAgentClient.LOG.error("Baritone is installed but could not be used; pathfinding is off", e);
			}
		}
		return null;
	}
}
