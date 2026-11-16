package dev.timstewart.piagent.client;

import dev.timstewart.piagent.ActionResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** One running agent action that advances a little every client tick. Client thread only. */
interface Task {
	/** Advances one tick; returns the result once the action has finished, else null. */
	ActionResult tick(Minecraft mc, LocalPlayer player);

	/** Releases whatever the task holds (keys, open containers, navigation). Called once when the action ends for any reason. */
	default void stop(Minecraft mc) {
	}

	/**
	 * Whether something may be left at {@code pos} (a torch the body puts down by habit) without getting in this
	 * action's way: not a spot it is still to work on.
	 */
	default boolean leavesFree(net.minecraft.core.BlockPos pos) {
		return true;
	}
}
