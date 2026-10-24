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

	/**
	 * Whether a goal with no walkable path may be retried digging through terrain and climbing on throwaway blocks
	 * (default true). Building turns it off: it places and removes its own scaffolding, and would leave pathfinding's.
	 */
	default void allowDigOut(boolean allowed) {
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
