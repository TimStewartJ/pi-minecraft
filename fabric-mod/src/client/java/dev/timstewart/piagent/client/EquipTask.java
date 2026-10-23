package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** equip_item: the clicks a player makes (hotbar select or swap, pick up and drop into an armor slot), then a check. */
final class EquipTask implements Task {
	private static final int SETTLE_TICKS = 3;

	private final AgentAction.EquipItem action;
	private Item item;
	private EquipmentSlot slot;
	private int ticks;

	EquipTask(AgentAction.EquipItem action) {
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (ticks++ == 0) {
			Optional<Item> resolved = Inventories.resolveItem(action.item());
			if (resolved.isEmpty()) {
				return ActionResult.fail(action.type(), "unknown item " + action.item());
			}
			item = resolved.get();
			slot = Inventories.equipmentSlot(action.destination());
			if (equipped(player)) {
				return done(player, "already equipped");
			}
			int index = Inventories.find(player, stack -> stack.is(item));
			if (index < 0) {
				return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " in the inventory");
			}
			if (slot == EquipmentSlot.MAINHAND) {
				Inventories.holdInMainHand(mc, player, index);
			} else {
				if (slot != EquipmentSlot.OFFHAND && !Inventories.fits(player.getInventory().getItem(index), slot)) {
					return ActionResult.fail(action.type(), Inventories.id(item) + " cannot be worn on " + action.destination());
				}
				Inventories.equipInto(mc, player, index, slot);
			}
			return null;
		}
		if (ticks <= SETTLE_TICKS) {
			return null;
		}
		return equipped(player)
			? done(player, "equipped " + Inventories.id(item) + " to " + action.destination())
			: ActionResult.fail(action.type(), "the server did not accept equipping " + Inventories.id(item));
	}

	private boolean equipped(LocalPlayer player) {
		ItemStack worn = slot == EquipmentSlot.MAINHAND ? player.getMainHandItem() : player.getInventory().getItem(Inventories.inventoryIndex(slot));
		return worn.is(item);
	}

	private ActionResult done(LocalPlayer player, String message) {
		JsonObject data = new JsonObject();
		data.addProperty("equipped", true);
		data.addProperty("item", Inventories.id(item));
		data.addProperty("destination", action.destination());
		data.add("heldItem", player.getMainHandItem().isEmpty() ? null : Observer.item(player.getMainHandItem(), player.getInventory().getSelectedSlot()));
		return ActionResult.ok(action.type(), message, data);
	}
}
