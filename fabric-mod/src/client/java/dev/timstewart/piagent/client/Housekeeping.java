package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.EventLog;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.phys.Vec3;

/**
 * What the player carries and what it lets go, the way a player manages full pockets.
 * <p>
 * Rules say, for the items they match (ids, #tags, or the classes @tools, @armor, @food, @blocks), how many to keep
 * carried ({@code carry}, or all) and whether the rest may be thrown away: {@code never} (it is worth keeping: put it
 * in a chest), {@code if_full} (when room is needed: spare scaffold dirt, surplus seeds), or {@code always} (worthless:
 * leaf litter, rotten flesh). The agent's rules come first, then the built-in ones; anything unmatched is never thrown
 * and is put away at a chest.
 * <p>
 * The reflex: when no more than {@code tidyAt} slots are free and the player is idle or gathering (never in a fight, at
 * a container, crafting or building), it merges part stacks and throws away what may go, worthless things first, until
 * a few slots are free again. What the running action is collecting is never thrown. Items are thrown behind the
 * player, away from where it is heading.
 */
final class Housekeeping {
	enum Discard {
		NEVER, IF_FULL, ALWAYS;

		String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** {@code carry} below zero: all of them. */
	record Rule(String match, Predicate<ItemStack> test, int carry, Discard discard, boolean builtIn) {
		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("match", match);
			if (carry < 0) {
				json.addProperty("carry", "all");
			} else {
				json.addProperty("carry", carry);
			}
			json.addProperty("discard", discard.id());
			if (builtIn) {
				json.addProperty("builtIn", true);
			}
			return json;
		}
	}

	static final int SLOTS = Inventories.MAIN_SIZE;
	private static final int DEFAULT_TIDY_AT = 2;
	/** Tidying stops once this many more slots than {@code tidyAt} are free. */
	private static final int HEADROOM = 3;
	private static final int CHECK_TICKS = 10;
	private static final int COOLDOWN_TICKS = 60;
	/** Thrown items lie here for a while: sweeps that pick things up leave them. */
	private static final long THROWN_MEMORY_TICKS = 1_200;

	private static final Set<String> TIDY_DURING = Set.of("collect_block", "dig_block", "move_to", "go_to_player", "fish", "attack_entity");

	private final ActionRunner runner;
	private final EventLog events;
	private final List<Rule> builtIn = builtInRules();
	private List<Rule> agentRules = List.of();
	private int tidyAt = DEFAULT_TIDY_AT;
	private boolean autoTidy = true;
	private int clock;
	private int cooldownUntil;
	private boolean fullReported;
	private final List<Thrown> thrown = new ArrayList<>();

	private record Thrown(Item item, Vec3 at, int tick) {
	}

	Housekeeping(ActionRunner runner, EventLog events) {
		this.runner = runner;
		this.events = events;
	}

	/** Forgets where it threw things and that it said the inventory was full (the harness's {@code forget}); rules stay. */
	void forget() {
		thrown.clear();
		fullReported = false;
		cooldownUntil = 0;
	}

	// ---- rules ------------------------------------------------------------------------------------------------------

	private static List<Rule> builtInRules() {
		List<Rule> rules = new ArrayList<>();
		// worthless: thrown whenever tidying
		rules.add(rule("rotten_flesh, poisonous_potato, leaf_litter, short_grass, tall_grass, fern, large_fern, dead_bush, short_dry_grass, "
			+ "tall_dry_grass, bush, seagrass, kelp, cobweb", 0, Discard.ALWAYS));
		rules.add(rule("@tools", -1, Discard.NEVER));
		rules.add(rule("@armor", -1, Discard.NEVER));
		rules.add(rule("@food", -1, Discard.NEVER));
		rules.add(rule("torch, #beds, bucket, water_bucket, lava_bucket, milk_bucket, arrow, spectral_arrow, compass, clock, map, "
			+ "filled_map, totem_of_undying, ender_pearl, name_tag, lead", -1, Discard.NEVER));
		// a working stock of scaffold and replanting: the rest can go when room is needed
		rules.add(rule("dirt", 32, Discard.IF_FULL));
		rules.add(rule("cobblestone", 64, Discard.IF_FULL));
		rules.add(rule("cobbled_deepslate, gravel, andesite, diorite, granite, tuff, deepslate, calcite, netherrack, coarse_dirt, rooted_dirt, "
			+ "dripstone_block, pointed_dripstone, moss_carpet", 0, Discard.IF_FULL));
		rules.add(rule("#saplings", 8, Discard.IF_FULL));
		rules.add(rule("wheat_seeds, beetroot_seeds, pumpkin_seeds, melon_seeds", 16, Discard.IF_FULL));
		rules.add(rule("stick", 32, Discard.NEVER));
		return List.copyOf(rules);
	}

	private static Rule rule(String match, int carry, Discard discard) {
		return new Rule(match, matcher(match, new ArrayList<>()), carry, discard, true);
	}

	/** A matcher for a comma list of item ids, #tags and @classes; names it does not know go to {@code unknown}. */
	static Predicate<ItemStack> matcher(String spec, List<String> unknown) {
		List<Predicate<ItemStack>> parts = new ArrayList<>();
		for (String raw : spec.split(",")) {
			String name = raw.strip().toLowerCase(Locale.ROOT).replace(' ', '_');
			if (name.isEmpty()) {
				continue;
			}
			if (name.startsWith("@")) {
				Predicate<ItemStack> kind = switch (name.substring(1)) {
					case "tools", "tool", "weapons" -> Housekeeping::isTool;
					case "armor", "armour" -> Housekeeping::isArmor;
					case "food" -> stack -> stack.has(DataComponents.FOOD);
					case "blocks", "block" -> stack -> stack.getItem() instanceof BlockItem;
					case "all", "everything" -> stack -> true;
					default -> null;
				};
				if (kind == null) {
					unknown.add(name);
				} else {
					parts.add(kind);
				}
				continue;
			}
			if (name.startsWith("#")) {
				Identifier id = Identifier.tryParse(name.substring(1));
				if (id == null) {
					unknown.add(name);
					continue;
				}
				TagKey<Item> tag = TagKey.create(Registries.ITEM, id);
				parts.add(stack -> stack.is(tag));
				continue;
			}
			Identifier id = Identifier.tryParse(name.contains(":") ? name : "minecraft:" + name);
			java.util.Optional<Item> item = id == null ? java.util.Optional.empty() : BuiltInRegistries.ITEM.getOptional(id);
			if (item.isEmpty() || item.get() == net.minecraft.world.item.Items.AIR) {
				unknown.add(name);
				continue;
			}
			Item found = item.get();
			parts.add(stack -> stack.is(found));
		}
		return stack -> parts.stream().anyMatch(part -> part.test(stack));
	}

	/** Tools, weapons, shields, rods, shears: things that wear out and do a job. */
	static boolean isTool(ItemStack stack) {
		return stack.isDamageableItem() && !isArmor(stack) || stack.has(DataComponents.TOOL) || Inventories.weaponScore(stack) > 0;
	}

	static boolean isArmor(ItemStack stack) {
		Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
		return equippable != null && equippable.slot().getType() == EquipmentSlot.Type.HUMANOID_ARMOR;
	}

	Rule ruleFor(ItemStack stack) {
		for (Rule rule : agentRules) {
			if (rule.test().test(stack)) {
				return rule;
			}
		}
		for (Rule rule : builtIn) {
			if (rule.test().test(stack)) {
				return rule;
			}
		}
		return null;
	}

	/**
	 * Applies an inventory_policy request. Returns null when it worked, else what was wrong (nothing is changed then).
	 */
	String apply(JsonArray rules, Integer tidyAt, Boolean autoTidy, boolean reset) {
		List<Rule> parsed = null;
		List<String> unknown = new ArrayList<>();
		if (rules != null) {
			parsed = new ArrayList<>();
			for (JsonElement element : rules) {
				if (!element.isJsonObject() || !element.getAsJsonObject().has("match")) {
					return "each rule needs a match (item names, #tags or @tools/@armor/@food/@blocks)";
				}
				JsonObject json = element.getAsJsonObject();
				String match = json.get("match").getAsString().strip();
				int carry;
				JsonElement carryJson = json.get("carry");
				if (carryJson == null || carryJson.isJsonNull() || (carryJson.isJsonPrimitive() && carryJson.getAsJsonPrimitive().isString()
					&& carryJson.getAsString().equalsIgnoreCase("all"))) {
					carry = -1;
				} else {
					try {
						carry = Math.max(0, Math.min(36 * 64, carryJson.getAsInt()));
					} catch (RuntimeException e) {
						return "carry must be a number or \"all\" (in the rule for " + match + ")";
					}
				}
				Discard discard;
				try {
					String text = json.has("discard") ? json.get("discard").getAsString().strip().toUpperCase(Locale.ROOT).replace("-", "_") : "NEVER";
					discard = Discard.valueOf(text.equals("WHEN_FULL") ? "IF_FULL" : text);
				} catch (RuntimeException e) {
					return "discard must be never, if_full or always (in the rule for " + match + ")";
				}
				List<String> missing = new ArrayList<>();
				Predicate<ItemStack> test = matcher(match, missing);
				if (missing.size() == match.split(",").length) {
					return "no item, #tag or @class matches " + match;
				}
				unknown.addAll(missing);
				parsed.add(new Rule(match, test, carry, discard, false));
			}
		}
		if (reset) {
			agentRules = List.of();
			this.tidyAt = DEFAULT_TIDY_AT;
			this.autoTidy = true;
		}
		if (parsed != null) {
			agentRules = List.copyOf(parsed);
		}
		if (tidyAt != null) {
			this.tidyAt = tidyAt;
		}
		if (autoTidy != null) {
			this.autoTidy = autoTidy;
		}
		lastUnknown = List.copyOf(unknown);
		cooldownUntil = 0;
		return null;
	}

	private List<String> lastUnknown = List.of();

	JsonObject policyJson() {
		JsonObject json = new JsonObject();
		json.addProperty("autoTidy", autoTidy);
		json.addProperty("tidyAt", tidyAt);
		JsonArray rules = new JsonArray();
		agentRules.forEach(rule -> rules.add(rule.toJson()));
		builtIn.forEach(rule -> rules.add(rule.toJson()));
		json.add("rules", rules);
		json.addProperty("unmatched", "carried until tidied at a chest, never thrown away");
		if (!lastUnknown.isEmpty()) {
			JsonArray unknown = new JsonArray();
			lastUnknown.forEach(unknown::add);
			json.add("unknownNames", unknown);
		}
		return json;
	}

	JsonObject status(LocalPlayer player) {
		JsonObject json = new JsonObject();
		int free = freeSlots(player);
		json.addProperty("freeSlots", free);
		json.addProperty("slots", SLOTS);
		json.addProperty("autoTidy", autoTidy);
		json.addProperty("tidyAt", tidyAt);
		if (free == 0 && fullReported) {
			json.addProperty("full", true);
		}
		return json;
	}

	// ---- inventory arithmetic ---------------------------------------------------------------------------------------

	static int freeSlots(LocalPlayer player) {
		int free = 0;
		for (int i = 0; i < SLOTS; i++) {
			if (player.getInventory().getItem(i).isEmpty()) {
				free++;
			}
		}
		return free;
	}

	/** Whether one more of {@code item} fits: a free slot, or a stack of it with room. */
	static boolean roomFor(LocalPlayer player, Item item) {
		for (int i = 0; i < SLOTS; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (stack.isEmpty() || (stack.is(item) && stack.getCount() < stack.getMaxStackSize())) {
				return true;
			}
		}
		return false;
	}

	/** How many of each item (by kind, components ignored) the main inventory holds, plus the off-hand. */
	private static Map<Item, Integer> counts(LocalPlayer player) {
		Map<Item, Integer> counts = new LinkedHashMap<>();
		for (int i = 0; i < SLOTS; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		ItemStack offhand = player.getInventory().getItem(Inventories.OFFHAND);
		if (!offhand.isEmpty() && counts.containsKey(offhand.getItem())) {
			counts.merge(offhand.getItem(), offhand.getCount(), Integer::sum);
		}
		return counts;
	}

	/** One thing to let go of: {@code count} of an item, thrown or (at a chest) stored. */
	record Surplus(Item item, int count, Discard discard) {
	}

	/**
	 * What is beyond what the rules keep carried, per item: everything with a rule that does not carry all, and (with
	 * {@code storing}) unmatched items too. {@code keep} matches are carried in full; {@code exempt} items are left out.
	 */
	List<Surplus> surplus(LocalPlayer player, Set<Item> exempt, Predicate<ItemStack> keep, boolean storing) {
		List<Surplus> result = new ArrayList<>();
		for (Map.Entry<Item, Integer> entry : counts(player).entrySet()) {
			Item item = entry.getKey();
			ItemStack sample = sampleOf(player, item);
			if (exempt.contains(item) || (keep != null && keep.test(sample))) {
				continue;
			}
			Rule rule = ruleFor(sample);
			int carry = rule == null ? (storing ? 0 : -1) : rule.carry();
			if (carry < 0) {
				continue;
			}
			int extra = entry.getValue() - carry;
			if (extra > 0) {
				result.add(new Surplus(item, extra, rule == null ? Discard.NEVER : rule.discard()));
			}
		}
		return result;
	}

	private static ItemStack sampleOf(LocalPlayer player, Item item) {
		for (int i = 0; i < SLOTS; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (stack.is(item)) {
				return stack;
			}
		}
		return new ItemStack(item);
	}

	/** Whole stacks that could be thrown away to free slots (worthless and spare things), not counting {@code exempt}. */
	int discardableSlots(LocalPlayer player, Set<Item> exempt) {
		int slots = 0;
		for (Surplus surplus : surplus(player, exempt, null, false)) {
			if (surplus.discard() == Discard.NEVER) {
				continue;
			}
			int left = surplus.count();
			for (int index : stacksOf(player, surplus.item())) {
				int count = player.getInventory().getItem(index).getCount();
				if (count <= left) {
					slots++;
					left -= count;
				}
			}
		}
		return slots;
	}

	/** Main-inventory indices holding an item, smallest stacks first (throwing those frees slots soonest). */
	private static List<Integer> stacksOf(LocalPlayer player, Item item) {
		List<Integer> indices = new ArrayList<>();
		for (int i = 0; i < SLOTS; i++) {
			if (player.getInventory().getItem(i).is(item)) {
				indices.add(i);
			}
		}
		indices.sort(Comparator.comparingInt(i -> player.getInventory().getItem(i).getCount()));
		return indices;
	}

	// ---- moving items -----------------------------------------------------------------------------------------------

	/** Merges part stacks of the same item into as few slots as possible. Returns the slots freed. */
	static int compact(Minecraft mc, LocalPlayer player) {
		if (player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()) {
			return 0;
		}
		int before = freeSlots(player);
		AbstractContainerMenu menu = player.inventoryMenu;
		for (int i = 0; i < SLOTS; i++) {
			ItemStack into = player.getInventory().getItem(i);
			if (into.isEmpty() || into.getCount() >= into.getMaxStackSize()) {
				continue;
			}
			for (int j = SLOTS - 1; j > i; j--) {
				ItemStack from = player.getInventory().getItem(j);
				into = player.getInventory().getItem(i);
				if (into.getCount() >= into.getMaxStackSize()) {
					break;
				}
				if (from.isEmpty() || from.getCount() >= from.getMaxStackSize() || !ItemStack.isSameItemSameComponents(into, from)) {
					continue;
				}
				int fromSlot = Inventories.menuSlot(menu, player, j);
				Inventories.click(mc, player, fromSlot, 0, ContainerInput.PICKUP);
				Inventories.click(mc, player, Inventories.menuSlot(menu, player, i), 0, ContainerInput.PICKUP);
				if (!menu.getCarried().isEmpty()) {
					Inventories.click(mc, player, fromSlot, 0, ContainerInput.PICKUP);
				}
			}
		}
		return freeSlots(player) - before;
	}

	/**
	 * Throws {@code count} of the stack at an inventory index (the player's own inventory menu): the whole stack in one
	 * go, single items, or the stack minus what stays, whichever takes fewest clicks. Returns how many were thrown.
	 */
	static int throwFrom(Minecraft mc, LocalPlayer player, int index, int count) {
		AbstractContainerMenu menu = player.inventoryMenu;
		int slot = Inventories.menuSlot(menu, player, index);
		ItemStack stack = player.getInventory().getItem(index);
		int have = stack.getCount();
		if (slot < 0 || have == 0 || count <= 0) {
			return 0;
		}
		if (count >= have) {
			Inventories.click(mc, player, slot, 1, ContainerInput.THROW);
			return have;
		}
		if (count <= have - count) {
			for (int i = 0; i < count; i++) {
				Inventories.click(mc, player, slot, 0, ContainerInput.THROW);
			}
			return count;
		}
		// pick it all up, put back what stays one at a time, throw the rest by clicking outside the window
		Inventories.click(mc, player, slot, 0, ContainerInput.PICKUP);
		for (int i = 0; i < have - count; i++) {
			Inventories.click(mc, player, slot, 1, ContainerInput.PICKUP);
		}
		Inventories.click(mc, player, AbstractContainerMenu.SLOT_CLICKED_OUTSIDE, 0, ContainerInput.PICKUP);
		return count;
	}

	/**
	 * Throws away surplus by the rules ({@code always} first, then {@code if_full}), whole stacks only unless
	 * {@code exact}, until {@code wantFree} slots are free (or everything allowed is gone; {@code wantFree} below zero:
	 * all of it). Turns to {@code awayYaw} for the throw so the items land behind, then turns back.
	 */
	Map<Item, Integer> discard(Minecraft mc, LocalPlayer player, Set<Item> exempt, Predicate<ItemStack> keep, int wantFree, boolean exact,
		float awayYaw) {
		Map<Item, Integer> thrownNow = new LinkedHashMap<>();
		if (player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()) {
			return thrownNow;
		}
		List<Surplus> surplus = new ArrayList<>(surplus(player, exempt, keep, false));
		surplus.removeIf(entry -> entry.discard() == Discard.NEVER);
		surplus.sort(Comparator.comparing((Surplus entry) -> entry.discard() != Discard.ALWAYS).thenComparing(entry -> -entry.count()));
		if (surplus.isEmpty()) {
			return thrownNow;
		}
		float yaw = player.getYRot();
		float pitch = player.getXRot();
		turn(mc, player, awayYaw, -25.0F);
		try {
			for (Surplus entry : surplus) {
				if (wantFree >= 0 && freeSlots(player) >= wantFree && entry.discard() != Discard.ALWAYS) {
					break;
				}
				int left = entry.count();
				for (int index : stacksOf(player, entry.item())) {
					if (wantFree >= 0 && entry.discard() != Discard.ALWAYS && freeSlots(player) >= wantFree) {
						break;
					}
					int have = player.getInventory().getItem(index).getCount();
					if (left <= 0 || (!exact && have > left)) {
						continue;
					}
					int gone = throwFrom(mc, player, index, Math.min(have, left));
					left -= gone;
					thrownNow.merge(entry.item(), gone, Integer::sum);
				}
			}
		} finally {
			turn(mc, player, yaw, pitch);
		}
		Vec3 landing = player.position().add(Vec3.directionFromRotation(0, awayYaw).scale(3));
		thrownNow.keySet().forEach(item -> thrown.add(new Thrown(item, landing, clock)));
		return thrownNow;
	}

	/** Turns and tells the server at once: a throw goes the way the server thinks the player faces. */
	static void turn(Minecraft mc, LocalPlayer player, float yaw, float pitch) {
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(pitch);
		mc.getConnection().send(new ServerboundMovePlayerPacket.Rot(yaw, pitch, player.onGround(), player.horizontalCollision));
	}

	/** Makes room for one more stack (merging, then throwing what may go) before an action takes something. */
	boolean makeRoom(Minecraft mc, LocalPlayer player, Set<Item> exempt) {
		if (freeSlots(player) > 0) {
			return true;
		}
		compact(mc, player);
		if (freeSlots(player) == 0) {
			Map<Item, Integer> gone = discard(mc, player, exempt, null, 1, false, player.getYRot() + 180.0F);
			report(player, gone, "made room");
		}
		return freeSlots(player) > 0;
	}

	/** A dropped item that was thrown away here not long ago: sweeps that collect things leave it lying. */
	boolean recentlyThrown(ItemEntity entity) {
		Item item = entity.getItem().getItem();
		for (Thrown entry : thrown) {
			if (entry.item() == item && clock - entry.tick() < THROWN_MEMORY_TICKS && entry.at().distanceTo(entity.position()) < 5) {
				return true;
			}
		}
		return false;
	}

	// ---- the reflex -------------------------------------------------------------------------------------------------

	void tick(Minecraft mc) {
		clock++;
		thrown.removeIf(entry -> clock - entry.tick() > THROWN_MEMORY_TICKS);
		LocalPlayer player = mc.player;
		if (!autoTidy || player == null || mc.level == null || mc.gameMode == null || mc.getConnection() == null || clock % CHECK_TICKS != 0
			|| clock < cooldownUntil || player.isDeadOrDying()) {
			return;
		}
		int free = freeSlots(player);
		if (free > tidyAt) {
			fullReported = false;
			return;
		}
		Guardian guardian = PiAgentClient.guardian();
		String action = runner.currentType();
		if ((guardian != null && guardian.active()) || (action != null && !TIDY_DURING.contains(action)) || player.containerMenu != player.inventoryMenu
			|| player.isUsingItem()) {
			return;
		}
		Set<Item> exempt = runner.protectedItems();
		int merged = compact(mc, player);
		Map<Item, Integer> gone = Map.of();
		if (freeSlots(player) <= tidyAt) {
			gone = discard(mc, player, exempt, null, tidyAt + HEADROOM, false, awayYaw(player));
		}
		cooldownUntil = clock + COOLDOWN_TICKS;
		if (merged > 0 || !gone.isEmpty()) {
			report(player, gone, "inventory nearly full (" + free + " free slots)");
		}
		if (freeSlots(player) == 0 && !fullReported) {
			fullReported = true;
			JsonObject event = new JsonObject();
			event.addProperty("freeSlots", 0);
			event.addProperty("message", "the inventory is full and nothing in it may be thrown away by the rules");
			events.add("inventory_full", event);
			PiAgentClient.LOG.info("pi-agent inventory: full, nothing to throw away");
		}
	}

	/** Behind the player: away from where it is walking (or facing). */
	private static float awayYaw(LocalPlayer player) {
		Vec3 motion = player.getDeltaMovement();
		if (motion.horizontalDistanceSqr() > 0.001) {
			return (float)(Math.atan2(-motion.x, motion.z) * 180.0 / Math.PI) + 180.0F;
		}
		return player.getYRot() + 180.0F;
	}

	private void report(LocalPlayer player, Map<Item, Integer> gone, String why) {
		JsonObject event = new JsonObject();
		event.addProperty("reason", why);
		JsonObject thrownJson = new JsonObject();
		gone.forEach((item, count) -> thrownJson.addProperty(Inventories.id(item), count));
		event.add("thrown", thrownJson);
		event.addProperty("freeSlots", freeSlots(player));
		events.add("inventory_tidied", event);
		PiAgentClient.LOG.info("pi-agent inventory: tidied ({}): threw {}; {} free slots", why, thrownJson, freeSlots(player));
	}

	static JsonObject countsJson(Map<Item, Integer> counts) {
		JsonObject json = new JsonObject();
		counts.forEach((item, count) -> json.addProperty(Inventories.id(item), count));
		return json;
	}

	static String describe(Map<Item, Integer> counts) {
		List<String> parts = new ArrayList<>();
		counts.forEach((item, count) -> parts.add(count + " " + Inventories.id(item).replace("minecraft:", "")));
		return parts.isEmpty() ? "nothing" : String.join(", ", parts);
	}

	static Set<Item> none() {
		return new HashSet<>();
	}
}
