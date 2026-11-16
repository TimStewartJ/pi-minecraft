package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Lighting the way while mining, as a player does: underground (no sky light) where no torch light reaches (block light
 * 0, where monsters spawn), a carried torch goes down at the feet. One quick click with the torch selected, then back
 * to the tool; the server only checks that the floor is in reach.
 */
final class Torches {
	/**
	 * Spots it put a torch at (by world): if one of them is empty again, something took the torch away (the player, a
	 * job clearing the spot), and it is not put back there.
	 */
	private static final java.util.Set<String> PLACED = new java.util.HashSet<>();

	private Torches() {
	}

	/** Places a torch at the feet if it is dark underground and one is carried; true if it did. Client thread. */
	static boolean lightUnderground(Minecraft mc, LocalPlayer player) {
		if (!player.onGround() || player.isInWater() || mc.gameMode == null) {
			return false;
		}
		BlockPos feet = player.blockPosition();
		BlockPos floor = feet.below();
		if (mc.level.getBrightness(LightLayer.SKY, feet) > 0 || mc.level.getBrightness(LightLayer.BLOCK, feet) > 0) {
			return false;
		}
		String spot = Changes.place(mc.level) + "|" + feet.asLong();
		if (PLACED.contains(spot)) {
			return false;
		}
		if (!mc.level.getBlockState(feet).isAir() || !mc.level.getBlockState(floor).isFaceSturdy(mc.level, floor, Direction.UP)) {
			return false;
		}
		Inventory inventory = player.getInventory();
		int torch = -1;
		for (int slot = 0; slot < 9; slot++) {
			if (inventory.getItem(slot).is(Items.TORCH)) {
				torch = slot;
				break;
			}
		}
		if (torch < 0) {
			int index = Inventories.find(player, stack -> stack.is(Items.TORCH));
			int free = -1;
			for (int slot = 0; slot < 9 && free < 0; slot++) {
				if (inventory.getItem(slot).isEmpty() && slot != inventory.getSelectedSlot()) {
					free = slot;
				}
			}
			if (index < 0 || free < 0) {
				// no torches, or no free hotbar slot (the tools mining needs stay where they are)
				return false;
			}
			// into the hotbar first, as a player keeps them; the next check places one
			Inventories.closeContainer(player);
			Inventories.click(mc, player, Inventories.menuSlot(player.containerMenu, player, index), free, net.minecraft.world.inventory.ContainerInput.SWAP);
			return false;
		}
		int selected = inventory.getSelectedSlot();
		inventory.setSelectedSlot(torch);
		Vec3 hit = new Vec3(floor.getX() + 0.5, floor.getY() + 1.0, floor.getZ() + 0.5);
		InteractionResult result = mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, floor, false));
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		inventory.setSelectedSlot(selected);
		boolean placed = result.consumesAction();
		if (placed) {
			PLACED.add(spot);
			PiAgentClient.LOG.info("pi-agent: placed a torch at {} (dark underground)", feet.toShortString());
		}
		return placed;
	}
}
