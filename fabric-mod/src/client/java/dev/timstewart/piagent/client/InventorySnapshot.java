package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** How many of each item the player carries (hotbar, inventory, off-hand), to report what an action gained or used. */
final class InventorySnapshot {
	private final Map<Item, Integer> counts = new HashMap<>();

	private InventorySnapshot() {
	}

	static InventorySnapshot of(LocalPlayer player) {
		InventorySnapshot snapshot = new InventorySnapshot();
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				snapshot.counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		return snapshot;
	}

	/** {@code {gained: {item: n}, used: {item: n}}} from this snapshot to {@code after}. */
	JsonObject diff(InventorySnapshot after) {
		Map<String, Integer> gained = new TreeMap<>();
		Map<String, Integer> used = new TreeMap<>();
		Map<Item, Integer> all = new HashMap<>(counts);
		after.counts.forEach((item, count) -> all.putIfAbsent(item, 0));
		for (Item item : all.keySet()) {
			int change = after.counts.getOrDefault(item, 0) - counts.getOrDefault(item, 0);
			if (change > 0) {
				gained.put(Inventories.id(item), change);
			} else if (change < 0) {
				used.put(Inventories.id(item), -change);
			}
		}
		JsonObject json = new JsonObject();
		JsonObject gainedJson = new JsonObject();
		gained.forEach(gainedJson::addProperty);
		JsonObject usedJson = new JsonObject();
		used.forEach(usedJson::addProperty);
		json.add("gained", gainedJson);
		json.add("used", usedJson);
		return json;
	}

	int total(Item item) {
		return counts.getOrDefault(item, 0);
	}

	/** "gained 2 white_wool, used 1 wheat" or "no change". */
	static String describe(JsonObject diff) {
		StringBuilder text = new StringBuilder();
		for (String key : new String[] {"gained", "used"}) {
			JsonObject part = diff.getAsJsonObject(key);
			if (part.isEmpty()) {
				continue;
			}
			if (!text.isEmpty()) {
				text.append(", ");
			}
			text.append(key).append(' ');
			StringBuilder items = new StringBuilder();
			for (String item : part.keySet()) {
				if (!items.isEmpty()) {
					items.append(", ");
				}
				items.append(part.get(item).getAsInt()).append(' ').append(item.replace("minecraft:", ""));
			}
			text.append(items);
		}
		return text.isEmpty() ? "no change to the inventory" : text.toString();
	}
}
