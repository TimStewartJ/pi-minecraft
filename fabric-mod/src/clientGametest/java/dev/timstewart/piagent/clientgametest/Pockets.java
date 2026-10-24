package dev.timstewart.piagent.clientgametest;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Full pockets: the tidying reflex, putting things away at a chest, the agent's rules, and room for what it makes. */
final class Pockets {
	private Pockets() {
	}

	private static ItemStack[] stacks(Item item, int count, ItemStack... more) {
		List<ItemStack> list = new ArrayList<>(List.of(more));
		for (int i = 0; i < count; i++) {
			list.add(new ItemStack(item, item.getDefaultMaxStackSize()));
		}
		return list.toArray(ItemStack[]::new);
	}

	private static ItemStack[] concat(ItemStack[] a, ItemStack[] b) {
		List<ItemStack> list = new ArrayList<>(List.of(a));
		list.addAll(List.of(b));
		return list.toArray(ItemStack[]::new);
	}

	/** A full inventory: an axe, bread, planks, scaffold, andesite and leaf litter. 36 slots. */
	private static ItemStack[] fullPockets() {
		ItemStack[] keep = {new ItemStack(Items.STONE_AXE), new ItemStack(Items.BREAD, 4), new ItemStack(Items.COBBLESTONE, 64)};
		return concat(concat(concat(keep, stacks(Items.OAK_PLANKS, 4)), concat(stacks(Items.DIRT, 4), stacks(Items.LEAF_LITTER, 5))), stacks(Items.ANDESITE, 20));
	}

	/** Felling a tree with full pockets: the worthless and spare things go, the logs come in, the useful things stay. */
	static void tidiesWhileCollecting(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(fullPockets());
		BlockPos base = s.area.offset(5, 0, 2);
		Gathering.tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5);
		Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"#logs\",\"count\":3,\"radius\":16,\"timeoutMs\":120000}");
		Check.that(collected.ok() && collected.data().get("collected").getAsInt() >= 3, "collect logs with full pockets: %s", collected.json());
		Check.equal("leaf litter left", s.serverCount(Items.LEAF_LITTER), 0);
		Check.equal("stone axe kept", s.serverCount(Items.STONE_AXE), 1);
		Check.equal("bread kept", s.serverCount(Items.BREAD), 4);
		Check.equal("planks kept", s.serverCount(Items.OAK_PLANKS), 256);
		Check.equal("cobblestone kept", s.serverCount(Items.COBBLESTONE), 64);
		Check.that(s.serverCount(Items.DIRT) >= 32, "the scaffold dirt stock was thrown away: %d", s.serverCount(Items.DIRT));
		var status = s.api.get("/status").json().getAsJsonObject("inventory");
		Check.that(status.get("freeSlots").getAsInt() >= 1, "no free slot after tidying: %s", status);
	}

	/** Putting things away at a chest: tools, food, a scaffold stock and what was named stay; the rest goes in; litter is thrown. */
	static void putAwayAtChest(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.api.act("{\"type\":\"inventory_policy\",\"autoTidy\":false}");
		s.giveOnly(fullPockets());
		BlockPos chest = s.area.offset(3, 0, 2);
		BlockPos second = chest.east();
		s.setBlocks(Blocks.CHEST, chest);
		s.setBlocks(Blocks.CHEST, second);
		Api.Response tidied = s.api.act("{\"type\":\"tidy_inventory\",\"chest\":{\"x\":%d,\"y\":%d,\"z\":%d},\"keep\":[\"oak_planks\"]}",
			chest.getX(), chest.getY(), chest.getZ());
		Check.that(tidied.ok(), "put away at the chest: %s", tidied.json());
		int andesite = s.chestCount(chest, Items.ANDESITE) + s.chestCount(second, Items.ANDESITE);
		Check.equal("andesite in the chest", andesite, 20 * 64);
		Check.equal("dirt in the chest", s.chestCount(chest, Items.DIRT) + s.chestCount(second, Items.DIRT), 4 * 64 - 32);
		Check.equal("leaf litter in the chest", s.chestCount(chest, Items.LEAF_LITTER) + s.chestCount(second, Items.LEAF_LITTER), 0);
		Check.equal("planks still carried", s.serverCount(Items.OAK_PLANKS), 256);
		Check.equal("axe still carried", s.serverCount(Items.STONE_AXE), 1);
		Check.equal("bread still carried", s.serverCount(Items.BREAD), 4);
		Check.equal("dirt still carried", s.serverCount(Items.DIRT), 32);
		Check.equal("leaf litter carried", s.serverCount(Items.LEAF_LITTER), 0);
		Check.that(tidied.data().get("freeSlots").getAsInt() >= 24, "few free slots after putting away: %s", tidied.json());
	}

	/** The agent's rules come first; with nothing allowed to go and no room, collecting stops and says so. */
	static void rulesAndFullStop(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		Api.Response bad = s.api.act("{\"type\":\"inventory_policy\",\"rules\":[{\"match\":\"not_an_item\"}]}");
		Check.that(!bad.ok() && bad.message().contains("not_an_item"), "a rule for nothing: %s", bad.json());
		Api.Response set = s.api.act("{\"type\":\"inventory_policy\",\"rules\":[{\"match\":\"andesite\",\"carry\":\"all\"}]}");
		Check.that(set.ok() && set.data().getAsJsonArray("rules").get(0).getAsJsonObject().get("match").getAsString().equals("andesite"),
			"set a rule: %s", set.json());
		s.giveOnly(stacks(Items.ANDESITE, 34, new ItemStack(Items.STONE_AXE), new ItemStack(Items.BREAD, 4)));
		BlockPos base = s.area.offset(5, 0, 2);
		Gathering.tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5);
		Api.Response stuck = s.api.act("{\"type\":\"collect_block\",\"block\":\"oak_log\",\"count\":3,\"radius\":16,\"timeoutMs\":60000}");
		Check.that(!stuck.ok() && stuck.message().contains("inventory is full"), "collect with full pockets and nothing to let go: %s", stuck.json());
		Check.equal("andesite kept (the agent's rule)", s.serverCount(Items.ANDESITE), 34 * 64);
		Api.Response reset = s.api.act("{\"type\":\"inventory_policy\",\"reset\":true}");
		Check.that(reset.ok() && reset.data().getAsJsonArray("rules").get(0).getAsJsonObject().has("builtIn"), "reset the rules: %s", reset.json());
		// back on the built-in rules spare andesite may go, but only as much as makes some room
		s.ctx.waitTicks(80);
		int left = s.serverCount(Items.ANDESITE);
		Check.that(left < 34 * 64 && left >= 28 * 64, "the reflex threw %d of %d andesite (should free a few slots, not empty the pockets)", 34 * 64 - left, 34 * 64);
	}

	/** Crafting with no free slot (reflex off): it makes room by letting go of litter, then takes the result. */
	static void craftMakesRoom(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.api.act("{\"type\":\"inventory_policy\",\"autoTidy\":false}");
		s.giveOnly(stacks(Items.LEAF_LITTER, 34, new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.STICK, 64)));
		Api.Response crafted = s.api.act("{\"type\":\"craft_item\",\"item\":\"crafting_table\",\"useCraftingTable\":false}");
		Check.that(crafted.ok(), "craft with full pockets: %s", crafted.json());
		Check.equal("crafting tables", s.serverCount(Items.CRAFTING_TABLE), 1);
		Check.that(s.serverCount(Items.LEAF_LITTER) < 34 * 64, "nothing was let go to make room");
		Check.equal("sticks kept", s.serverCount(Items.STICK), 64);
	}
}
