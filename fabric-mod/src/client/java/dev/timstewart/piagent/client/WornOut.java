package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

/**
 * Tools, weapons and armor of the player's that wore out and broke, as the game tells the client (a player hears the
 * crack and sees the item go). Kept until the result of an action has said so. Client thread.
 */
public final class WornOut {
	private static final List<String> UNSAID = new ArrayList<>();

	private WornOut() {
	}

	public static void broke(LivingEntity entity, ItemStack stack) {
		if (entity == Minecraft.getInstance().player && !stack.isEmpty()) {
			String id = Inventories.id(stack.getItem());
			UNSAID.add(id);
			PiAgentClient.LOG.info("pi-agent: {} wore out and broke", id);
		}
	}

	/** What broke since this was last asked, by registry id; asking empties it. */
	static List<String> take() {
		List<String> broken = List.copyOf(UNSAID);
		UNSAID.clear();
		return broken;
	}
}