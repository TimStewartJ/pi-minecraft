package dev.timstewart.piagent.client;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Inventory helpers that act like a player: hotbar selection and clicks in the open menu (the player's own inventory
 * menu when no container is open), sent through the game mode so the server sees ordinary clicks.
 */
final class Inventories {
	/** {@link Inventory} indices: 0-8 hotbar, 9-35 main inventory, 36-39 armor (feet to head), 40 off-hand. */
	static final int MAIN_SIZE = 36;
	static final int OFFHAND = 40;

	/** Foods a sensible player does not eat on purpose. */
	private static final java.util.Set<Item> AVOID_EATING = java.util.Set.of(
		Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO, Items.PUFFERFISH, Items.CHORUS_FRUIT, Items.SUSPICIOUS_STEW,
		Items.ENCHANTED_GOLDEN_APPLE, Items.GOLDEN_APPLE);

	private Inventories() {
	}

	/** An item by registry id, falling back to a display-name match (so "Oak Planks" and "oak planks" work). */
	static Optional<Item> resolveItem(String id) {
		Identifier key = Identifier.tryParse(id);
		if (key != null) {
			Optional<Item> item = BuiltInRegistries.ITEM.getOptional(key).filter(found -> found != Items.AIR);
			if (item.isPresent()) {
				return item;
			}
		}
		String wanted = id.replaceFirst("^minecraft:", "").replace('_', ' ');
		for (Item item : BuiltInRegistries.ITEM) {
			if (item != Items.AIR && item.getDefaultInstance().getHoverName().getString().toLowerCase(Locale.ROOT).equals(wanted)) {
				return Optional.of(item);
			}
		}
		return Optional.empty();
	}

	static String id(Item item) {
		return BuiltInRegistries.ITEM.getKey(item).toString();
	}

	static int count(LocalPlayer player, Item item) {
		int total = 0;
		Inventory inventory = player.getInventory();
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack stack = inventory.getItem(i);
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		return total + (inventory.getItem(OFFHAND).is(item) ? inventory.getItem(OFFHAND).getCount() : 0);
	}

	/** First main-inventory index holding a matching stack, hotbar first; -1 if none. */
	static int find(LocalPlayer player, Predicate<ItemStack> test) {
		Inventory inventory = player.getInventory();
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack stack = inventory.getItem(i);
			if (!stack.isEmpty() && test.test(stack)) {
				return i;
			}
		}
		return -1;
	}

	/** The open menu's slot number for an {@link Inventory} index, or -1. */
	static int menuSlot(AbstractContainerMenu menu, LocalPlayer player, int inventoryIndex) {
		for (int i = 0; i < menu.slots.size(); i++) {
			Slot slot = menu.slots.get(i);
			if (slot.container == player.getInventory() && slot.getContainerSlot() == inventoryIndex) {
				return i;
			}
		}
		return -1;
	}

	static void click(Minecraft mc, LocalPlayer player, int menuSlot, int button, ContainerInput input) {
		mc.gameMode.handleContainerInput(player.containerMenu.containerId, menuSlot, button, input, player);
	}

	/** Closes any container screen so clicks go to the player's own inventory menu. */
	static void closeContainer(LocalPlayer player) {
		if (player.containerMenu != player.inventoryMenu) {
			player.closeContainer();
		}
	}

	/**
	 * Puts the stack at {@code inventoryIndex} in the main hand: selects it if it is on the hotbar, otherwise swaps it
	 * into a free (or the selected) hotbar slot, the way the number keys do in the inventory screen.
	 */
	static void holdInMainHand(Minecraft mc, LocalPlayer player, int inventoryIndex) {
		Inventory inventory = player.getInventory();
		if (Inventory.isHotbarSlot(inventoryIndex)) {
			inventory.setSelectedSlot(inventoryIndex);
			return;
		}
		closeContainer(player);
		int hotbar = inventory.getSuitableHotbarSlot();
		click(mc, player, menuSlot(player.containerMenu, player, inventoryIndex), hotbar, ContainerInput.SWAP);
		inventory.setSelectedSlot(hotbar);
	}

	/** Selects an empty hotbar slot (an empty hand), if there is one. */
	static void selectEmptyHotbarSlot(LocalPlayer player) {
		for (int slot = 0; slot < 9; slot++) {
			if (player.getInventory().getItem(slot).isEmpty()) {
				player.getInventory().setSelectedSlot(slot);
				return;
			}
		}
	}

	/** Holds the first matching stack; false if none is carried. */
	static boolean holdInMainHand(Minecraft mc, LocalPlayer player, Item item) {
		if (player.getMainHandItem().is(item)) {
			return true;
		}
		int index = find(player, stack -> stack.is(item));
		if (index < 0) {
			return false;
		}
		holdInMainHand(mc, player, index);
		return true;
	}

	/** Equipment slot for an equip destination other than "hand". */
	static EquipmentSlot equipmentSlot(String destination) {
		return switch (destination) {
			case "off-hand" -> EquipmentSlot.OFFHAND;
			case "head" -> EquipmentSlot.HEAD;
			case "torso" -> EquipmentSlot.CHEST;
			case "legs" -> EquipmentSlot.LEGS;
			case "feet" -> EquipmentSlot.FEET;
			default -> EquipmentSlot.MAINHAND;
		};
	}

	/** {@link Inventory} index of an armor or off-hand equipment slot. */
	static int inventoryIndex(EquipmentSlot slot) {
		return switch (slot) {
			case FEET -> 36;
			case LEGS -> 37;
			case CHEST -> 38;
			case HEAD -> 39;
			case OFFHAND -> OFFHAND;
			default -> throw new IllegalArgumentException("not an armor or off-hand slot: " + slot);
		};
	}

	/** Whether the item can be worn in that armor slot. */
	static boolean fits(ItemStack stack, EquipmentSlot slot) {
		Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
		return equippable != null && equippable.slot() == slot;
	}

	/**
	 * Moves the stack at {@code fromIndex} into an armor or off-hand slot by picking it up and clicking the slot; what
	 * was worn there goes back where the new item came from.
	 */
	static void equipInto(Minecraft mc, LocalPlayer player, int fromIndex, EquipmentSlot slot) {
		closeContainer(player);
		AbstractContainerMenu menu = player.containerMenu;
		int from = menuSlot(menu, player, fromIndex);
		if (slot == EquipmentSlot.OFFHAND) {
			// the F key's swap; works for any item
			click(mc, player, from, 40, ContainerInput.SWAP);
			return;
		}
		int target = menuSlot(menu, player, inventoryIndex(slot));
		click(mc, player, from, 0, ContainerInput.PICKUP);
		click(mc, player, target, 0, ContainerInput.PICKUP);
		if (!menu.getCarried().isEmpty()) {
			click(mc, player, from, 0, ContainerInput.PICKUP);
		}
	}

	/** Best food to eat now (most nutrition plus saturation), skipping harmful foods; -1 if none. */
	static int bestFood(LocalPlayer player) {
		int best = -1;
		float bestScore = 0;
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			FoodProperties food = stack.get(DataComponents.FOOD);
			if (food == null || AVOID_EATING.contains(stack.getItem())) {
				continue;
			}
			float score = food.nutrition() + food.saturation();
			if (score > bestScore) {
				best = i;
				bestScore = score;
			}
		}
		return best;
	}

	/**
	 * Blocks good for pillaring or scaffolding: common, solid and worthless, in order of preference (dirt first: it
	 * breaks quickly by hand, so a pillar can be taken down again).
	 */
	private static final List<String> SCAFFOLD_BLOCKS = List.of("dirt", "coarse_dirt", "_planks", "cobblestone", "cobbled_deepslate", "netherrack",
		"stone", "andesite", "diorite", "granite", "tuff", "deepslate", "blackstone", "sandstone", "mud_bricks");

	/**
	 * Inventory index of a stack good for scaffolding with at least {@code minCount} blocks, or -1. With
	 * {@code removable}, only blocks the player can break and get back quickly (by hand, or with a fitting tool carried).
	 */
	static int scaffoldBlock(LocalPlayer player, int minCount, boolean removable) {
		return scaffoldBlock(player, minCount, removable, item -> true);
	}

	/**
	 * Like {@link #scaffoldBlock(LocalPlayer, int, boolean)}, among items {@code allowed} accepts. Of blocks that must come
	 * down again ({@code removable}), the one that breaks fastest with what is carried (planks with an axe, cobblestone
	 * with a pickaxe, dirt by hand), the earlier one of the list when as fast.
	 */
	static int scaffoldBlock(LocalPlayer player, int minCount, boolean removable, java.util.function.Predicate<net.minecraft.world.item.Item> allowed) {
		int best = -1;
		double bestTicks = Double.MAX_VALUE;
		for (String wanted : SCAFFOLD_BLOCKS) {
			for (int i = 0; i < MAIN_SIZE; i++) {
				ItemStack stack = player.getInventory().getItem(i);
				if (stack.getCount() < minCount || !allowed.test(stack.getItem()) || !(stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem)
					|| !isScaffold(blockItem.getBlock(), wanted)) {
					continue;
				}
				BlockState state = blockItem.getBlock().defaultBlockState();
				if (!removable) {
					return i;
				}
				if (state.requiresCorrectToolForDrops() && find(player, tool -> tool.isCorrectToolForDrops(state)) < 0) {
					continue;
				}
				double ticks = breakTicks(player, state);
				if (ticks < bestTicks - 0.01) {
					best = i;
					bestTicks = ticks;
				}
			}
		}
		return best;
	}

	/** Ticks breaking a block takes with the best tool carried for it (or the hand). */
	static double breakTicks(LocalPlayer player, BlockState state) {
		int tool = bestTool(player, state);
		ItemStack stack = tool >= 0 ? player.getInventory().getItem(tool) : player.getMainHandItem();
		boolean drops = !state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state);
		float speed = Math.max(1.0f, toolSpeed(stack, state));
		return state.getBlock().defaultDestroyTime() * (drops ? 30 : 100) / speed;
	}

	static boolean isScaffold(ItemStack stack) {
		if (!(stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem)) {
			return false;
		}
		for (String wanted : SCAFFOLD_BLOCKS) {
			if (isScaffold(blockItem.getBlock(), wanted)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isScaffold(net.minecraft.world.level.block.Block block, String wanted) {
		String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
		boolean named = wanted.startsWith("_") ? path.endsWith(wanted) : path.equals(wanted);
		return named && !(block instanceof net.minecraft.world.level.block.FallingBlock) && !(block instanceof net.minecraft.world.level.block.EntityBlock);
	}

	/** Best melee weapon carried (swords, then axes, by tier); -1 if none. */
	static int bestWeapon(LocalPlayer player) {
		int best = -1;
		int bestScore = 0;
		for (int i = 0; i < MAIN_SIZE; i++) {
			int score = weaponScore(player.getInventory().getItem(i));
			if (score > bestScore) {
				best = i;
				bestScore = score;
			}
		}
		return best;
	}

	/** Carrying a real weapon (an axe or better), not just a tool to swing. */
	static boolean armed(LocalPlayer player) {
		int best = bestWeapon(player);
		return best >= 0 && weaponScore(player.getInventory().getItem(best)) >= 50;
	}

	static int weaponScore(ItemStack stack) {
		if (stack.isEmpty()) {
			return 0;
		}
		String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
		// a pickaxe or shovel hits harder than a fist (and knocks a creeper back): better than nothing
		int kind = path.endsWith("_sword") ? 10 : path.endsWith("_axe") ? 5 : path.equals("mace") || path.equals("trident") ? 8
			: path.endsWith("_pickaxe") ? 2 : path.endsWith("_shovel") ? 1 : 0;
		if (kind == 0) {
			return 0;
		}
		int tier = path.startsWith("netherite_") ? 6 : path.startsWith("diamond_") ? 5 : path.startsWith("iron_") ? 4
			: path.startsWith("copper_") || path.startsWith("stone_") ? 3 : path.startsWith("golden_") ? 2 : 1;
		return kind * 10 + tier;
	}

	/**
	 * The carried stack that breaks {@code state} fastest (and gets its drops), or -1 if the hand is as good. Nearly
	 * broken tools are skipped.
	 */
	static int bestTool(LocalPlayer player, BlockState state) {
		ItemStack held = player.getMainHandItem();
		float bestSpeed = toolSpeed(held, state);
		boolean bestDrops = !state.requiresCorrectToolForDrops() || held.isCorrectToolForDrops(state);
		int best = -1;
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (stack.isEmpty() || stack == held || (stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= 2)) {
				continue;
			}
			boolean drops = !state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state);
			float speed = toolSpeed(stack, state);
			if ((drops && !bestDrops) || (drops == bestDrops && speed > bestSpeed + 0.01f)) {
				best = i;
				bestSpeed = speed;
				bestDrops = drops;
			}
		}
		return best;
	}

	/**
	 * How much faster than a hand the stack breaks {@code state}. A sword counts as a hand where it is only half as fast
	 * again (leaves, vines, melons): that saves a tenth of a second and costs the weapon two uses a block. Bamboo and
	 * cobwebs, which it cuts at once, are its to cut.
	 */
	static float toolSpeed(ItemStack stack, BlockState state) {
		if (stack.isEmpty() || stack.is(net.minecraft.tags.ItemTags.SWORDS) && state.is(net.minecraft.tags.BlockTags.SWORD_EFFICIENT)) {
			return 1.0f;
		}
		return stack.getDestroySpeed(state);
	}

	/** Uses left at which a tool counts as worn out: Baritone stops mining with it there (its item saver). */
	static final int WORN_USES = 10;

	static boolean worn(ItemStack stack, int wornUses) {
		return stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= wornUses;
	}

	/** Digging tools by item name ending, each with a block its speed is judged on. */
	private static final List<java.util.Map.Entry<String, BlockState>> DIGGING_TOOLS = List.of(
		java.util.Map.entry("_pickaxe", net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),
		java.util.Map.entry("_shovel", net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState()),
		java.util.Map.entry("_axe", net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState()));

	/**
	 * Before pathfinding breaks its way somewhere, as a player readies a pickaxe: for each kind of digging tool carried
	 * with more than {@code wornUses} uses left only in the main inventory (none such on the hotbar), the fastest goes on
	 * the hotbar, in place of a worn one of its kind, else into an empty slot, else in place of something without
	 * durability (an item before a block). Baritone digs with the hotbar's tools alone and passes over worn ones (its item
	 * saver): without one it reckons stone dug by hand, and finds no way through rock.
	 */
	static void toolsOnHotbar(Minecraft mc, LocalPlayer player, int wornUses) {
		Inventory inventory = player.getInventory();
		for (java.util.Map.Entry<String, BlockState> tool : DIGGING_TOOLS) {
			Predicate<ItemStack> kind = stack -> !stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().endsWith(tool.getKey());
			int best = -1;
			boolean onHotbar = false;
			for (int i = 0; i < MAIN_SIZE && !onHotbar; i++) {
				ItemStack stack = inventory.getItem(i);
				if (!kind.test(stack) || worn(stack, wornUses)) {
					continue;
				}
				onHotbar = Inventory.isHotbarSlot(i);
				if (best < 0 || stack.getDestroySpeed(tool.getValue()) > inventory.getItem(best).getDestroySpeed(tool.getValue())) {
					best = i;
				}
			}
			int slot = onHotbar || best < 0 ? -1 : hotbarSlotFor(inventory, kind);
			if (slot >= 0) {
				closeContainer(player);
				click(mc, player, menuSlot(player.containerMenu, player, best), slot, ContainerInput.SWAP);
			}
		}
	}

	/** The hotbar slot a tool of a kind goes into (see {@link #toolsOnHotbar}); -1 when every slot holds a tool, weapon or armor. */
	private static int hotbarSlotFor(Inventory inventory, Predicate<ItemStack> kind) {
		int empty = -1;
		int item = -1;
		int block = -1;
		for (int slot = 8; slot >= 0; slot--) {
			ItemStack stack = inventory.getItem(slot);
			if (kind.test(stack)) {
				return slot;
			}
			if (stack.isEmpty()) {
				empty = slot;
			} else if (!stack.isDamageableItem()) {
				if (stack.getItem() instanceof net.minecraft.world.item.BlockItem) {
					block = slot;
				} else {
					item = slot;
				}
			}
		}
		return empty >= 0 ? empty : item >= 0 ? item : block;
	}

	/** Whether something carried (with more than {@code wornUses} uses left) gets {@code state}'s drops, or it needs no tool. */
	static boolean canHarvest(LocalPlayer player, BlockState state, int wornUses) {
		if (!state.requiresCorrectToolForDrops()) {
			return true;
		}
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty() && stack.isCorrectToolForDrops(state) && !worn(stack, wornUses)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * What harvesting {@code state} needs when nothing carried will do: {@code needTool} (pickaxe, axe, shovel, hoe),
	 * {@code minTier} (wooden, stone, iron, diamond), {@code block}, and {@code worn}, a matching tool carried but worn
	 * out, with its {@code usesLeft}. Null when something carried does.
	 */
	static com.google.gson.JsonObject missingTool(LocalPlayer player, BlockState state, int wornUses) {
		if (canHarvest(player, state, wornUses)) {
			return null;
		}
		com.google.gson.JsonObject json = new com.google.gson.JsonObject();
		String kind = state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE) ? "pickaxe" : state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_AXE) ? "axe"
			: state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL) ? "shovel" : state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_HOE) ? "hoe" : "pickaxe";
		String tier = state.is(net.minecraft.tags.BlockTags.NEEDS_DIAMOND_TOOL) ? "diamond" : state.is(net.minecraft.tags.BlockTags.NEEDS_IRON_TOOL) ? "iron"
			: state.is(net.minecraft.tags.BlockTags.NEEDS_STONE_TOOL) ? "stone" : "wooden";
		json.addProperty("needTool", kind);
		json.addProperty("minTier", tier);
		json.addProperty("block", net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty() && stack.isCorrectToolForDrops(state) && worn(stack, wornUses)) {
				json.addProperty("worn", id(stack.getItem()));
				json.addProperty("usesLeft", stack.getMaxDamage() - stack.getDamageValue());
				break;
			}
		}
		return json;
	}

	/**
	 * The kind of tool (pickaxe, axe, shovel, hoe) that breaks {@code state} faster than a bare hand, when nothing carried
	 * breaks it faster than a hand; null when something carried does, or no tool would.
	 */
	static String fasterToolNotCarried(LocalPlayer player, BlockState state) {
		String kind = state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE) ? "pickaxe" : state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_AXE) ? "axe"
			: state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL) ? "shovel" : state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_HOE) ? "hoe" : null;
		if (kind == null) {
			return null;
		}
		for (int i = 0; i < MAIN_SIZE; i++) {
			if (toolSpeed(player.getInventory().getItem(i), state) > 1.01f) {
				return null;
			}
		}
		return kind;
	}

	/** One sentence for Pi about a {@link #missingTool} answer. */
	static String describeMissingTool(com.google.gson.JsonObject missing) {
		String kind = missing.get("needTool").getAsString();
		String tier = missing.get("minTier").getAsString();
		String block = missing.get("block").getAsString().replace("minecraft:", "");
		String message = "no " + kind + " left that can mine " + block + " (it needs a " + tier + " " + kind + " or better)";
		if (missing.has("worn")) {
			message += "; the " + missing.get("worn").getAsString().replace("minecraft:", "") + " is worn out (" + missing.get("usesLeft").getAsInt()
				+ " uses left, kept from breaking)";
		}
		return message;
	}

	/**
	 * When nothing carried breaks {@code state} better than a bare hand, stop holding a tool or weapon that would only
	 * wear down doing it (a sword mining logs): select an empty hotbar slot, or one with an item that has no durability.
	 */
	static void sparePoorTool(LocalPlayer player, BlockState state) {
		ItemStack held = player.getMainHandItem();
		if (held.isEmpty() || !held.isDamageableItem() || toolSpeed(held, state) > 1.0f || held.isCorrectToolForDrops(state)) {
			return;
		}
		Inventory inventory = player.getInventory();
		int fallback = -1;
		for (int slot = 0; slot < 9; slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.isEmpty()) {
				inventory.setSelectedSlot(slot);
				return;
			}
			if (fallback < 0 && !stack.isDamageableItem()) {
				fallback = slot;
			}
		}
		if (fallback >= 0) {
			inventory.setSelectedSlot(fallback);
		}
	}
}
