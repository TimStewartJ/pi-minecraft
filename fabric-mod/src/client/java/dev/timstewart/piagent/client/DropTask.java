package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * drop_item and drop_inventory: hold each stack and press the drop key (one item, or the whole stack), so items fly
 * the way the player faces, as with the Q key. A few stacks per tick.
 */
final class DropTask implements Task {
	private static final int STACKS_PER_TICK = 4;
	private static final int SETTLE_TICKS = 3;

	private final String type;
	private final Item item;
	private final Integer count;
	private final Map<String, Integer> dropped = new LinkedHashMap<>();
	private int remaining;
	private int total;
	private int settleTicks;
	private boolean started;

	/** {@code item} null drops every main-inventory stack; {@code count} null drops all matching items. */
	DropTask(String type, Item item, Integer count) {
		this.type = type;
		this.item = item;
		this.count = count;
		this.remaining = count == null ? Integer.MAX_VALUE : count;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (!started) {
			started = true;
			Inventories.closeContainer(player);
			if (item != null && Inventories.count(player, item) == 0) {
				return ActionResult.fail(type, "no " + Inventories.id(item) + " in the inventory");
			}
		}
		for (int i = 0; i < STACKS_PER_TICK && remaining > 0; i++) {
			int index = Inventories.find(player, stack -> item == null || stack.is(item));
			if (index < 0) {
				break;
			}
			Inventories.holdInMainHand(mc, player, index);
			ItemStack held = player.getMainHandItem();
			String name = Inventories.id(held.getItem());
			int amount = Math.min(remaining, held.getCount());
			if (amount == held.getCount()) {
				mc.gameMode.dropItem(player, true);
			} else {
				for (int k = 0; k < amount; k++) {
					mc.gameMode.dropItem(player, false);
				}
			}
			remaining -= amount;
			total += amount;
			dropped.merge(name, amount, Integer::sum);
		}
		if (remaining > 0 && Inventories.find(player, stack -> item == null || stack.is(item)) >= 0) {
			return null;
		}
		// let the server's inventory updates arrive, so the answer (and anyone checking the server) sees the result
		if (settleTicks++ < SETTLE_TICKS) {
			return null;
		}
		JsonObject data = new JsonObject();
		if (item != null) {
			data.addProperty("item", Inventories.id(item));
			data.addProperty("requested", count == null ? total : count);
			data.addProperty("remaining", Inventories.count(player, item));
		}
		data.addProperty("dropped", total);
		JsonArray groups = new JsonArray();
		dropped.forEach((name, amount) -> {
			JsonObject group = new JsonObject();
			group.addProperty("name", name);
			group.addProperty("count", amount);
			groups.add(group);
		});
		data.add("stacks", groups);
		return ActionResult.ok(type, "dropped " + total + (item == null ? " items" : " " + Inventories.id(item)), data);
	}
}
