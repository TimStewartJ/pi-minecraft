package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * tidy_inventory, the way a player sorts out full pockets.
 * <ul>
 * <li>Without a chest: merge part stacks, then throw away every surplus the rules let go ({@code always} and
 * {@code if_full}), thrown behind the player.</li>
 * <li>With a chest: walk there, open it and put away everything beyond what the rules keep carried (tools, armor, food,
 * torches, a stock of scaffold and seeds; anything unmatched goes in), then close it and throw away the worthless
 * ({@code always}) surplus, away from the chest.</li>
 * </ul>
 * {@code keep} matches stay carried this time. Reports what was stored, thrown and kept, and the free slots.
 */
final class TidyTask implements Task {
	private static final int OPEN_LIMIT_TICKS = 40;
	private static final int SYNC_TICKS = 3;

	private enum Phase { PREPARE, APPROACH, OPENING, STORE, SETTLE, THROW }

	private final AgentAction.TidyInventory action;
	private final Housekeeping housekeeping;
	private final BlockPos chest;
	private final Reach reach;
	private final Predicate<ItemStack> keep;
	private Phase phase = Phase.PREPARE;
	private int phaseTicks;
	private int freeBefore;
	private int merged;
	private final Map<Item, Integer> planned = new LinkedHashMap<>();
	private final Map<Item, Integer> stored = new LinkedHashMap<>();
	private final Map<Item, Integer> countsBefore = new LinkedHashMap<>();
	private final List<String> notes = new ArrayList<>();

	TidyTask(ActionRunner runner, Housekeeping housekeeping, AgentAction.TidyInventory action) {
		this.action = action;
		this.housekeeping = housekeeping;
		this.chest = action.chest() == null ? null : new BlockPos(action.chest().x(), action.chest().y(), action.chest().z());
		this.reach = chest == null ? null : new Reach(runner, chest).shuttingDoors();
		List<String> unknown = new ArrayList<>();
		this.keep = action.keep().isEmpty() ? null : Housekeeping.matcher(String.join(",", action.keep()), unknown);
		if (!unknown.isEmpty()) {
			notes.add("did not know " + String.join(", ", unknown));
		}
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		switch (phase) {
			case PREPARE -> {
				Inventories.closeContainer(player);
				freeBefore = Housekeeping.freeSlots(player);
				merged = Housekeeping.compact(mc, player);
				if (chest == null) {
					Map<Item, Integer> thrown = housekeeping.discard(mc, player, Set.of(), keep, -1, true, player.getYRot() + 180.0F);
					return finish(player, thrown);
				}
				BlockState state = mc.level.getBlockState(chest);
				if (!Observer.isStorageContainer(state)) {
					return ActionResult.fail(action.type(), BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " at " + chest.toShortString()
						+ " is not a chest or other storage");
				}
				for (Housekeeping.Surplus surplus : housekeeping.surplus(player, Set.of(), keep, true)) {
					if (surplus.discard() != Housekeeping.Discard.ALWAYS) {
						planned.put(surplus.item(), surplus.count());
					}
				}
				next(Phase.APPROACH);
			}
			case APPROACH -> {
				switch (reach.tick(mc, player)) {
					case RUNNING -> {
						return null;
					}
					case FAILED -> {
						return ActionResult.fail(action.type(), reach.failure());
					}
					case IN_REACH -> {
						mc.options.keyShift.setDown(false);
						BlockUse.use(mc, player, chest, BlockUse.faceToward(player, chest));
						next(Phase.OPENING);
					}
				}
			}
			case OPENING -> {
				if (player.containerMenu == player.inventoryMenu) {
					if (phaseTicks > OPEN_LIMIT_TICKS) {
						return ActionResult.fail(action.type(), "the container at " + chest.toShortString() + " did not open (is something on top of it?)");
					}
					return null;
				}
				if (phaseTicks >= SYNC_TICKS) {
					next(Phase.STORE);
				}
			}
			case STORE -> {
				AbstractContainerMenu menu = player.containerMenu;
				if (menu == player.inventoryMenu) {
					return ActionResult.fail(action.type(), "the container closed");
				}
				planned.keySet().forEach(item -> countsBefore.put(item, Inventories.count(player, item)));
				planned.forEach((item, count) -> deposit(mc, player, menu, item, count));
				next(Phase.SETTLE);
			}
			case SETTLE -> {
				if (phaseTicks < SYNC_TICKS + 2) {
					return null;
				}
				countsBefore.forEach((item, before) -> {
					int moved = before - Inventories.count(player, item);
					if (moved > 0) {
						stored.put(item, moved);
					}
					if (moved < planned.get(item)) {
						notes.add("no room in the chest for " + (planned.get(item) - Math.max(0, moved)) + " " + Inventories.id(item).replace("minecraft:", ""));
					}
				});
				Inventories.closeContainer(player);
				next(Phase.THROW);
			}
			case THROW -> {
				// worthless things are thrown away, not stored: away from the chest
				Vec3 fromChest = player.position().subtract(Vec3.atCenterOf(chest));
				float away = (float)(Math.atan2(-fromChest.x, fromChest.z) * 180.0 / Math.PI);
				Map<Item, Integer> thrown = new LinkedHashMap<>();
				for (Housekeeping.Surplus surplus : housekeeping.surplus(player, Set.of(), keep, true)) {
					if (surplus.discard() == Housekeeping.Discard.ALWAYS) {
						thrown.put(surplus.item(), surplus.count());
					}
				}
				Map<Item, Integer> gone = thrown.isEmpty() ? Map.of() : housekeeping.discard(mc, player, Set.of(), stack -> !thrown.containsKey(stack.getItem())
					|| (keep != null && keep.test(stack)), -1, true, away);
				return finish(player, gone);
			}
		}
		return null;
	}

	/** Puts {@code count} of an item into the open container: whole stacks by shift-click, the last part one by one. */
	private static void deposit(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu, Item item, int count) {
		int remaining = count;
		for (int from = 0; from < menu.slots.size() && remaining > 0; from++) {
			Slot slot = menu.slots.get(from);
			if (slot.container != player.getInventory() || slot.getContainerSlot() >= Inventories.MAIN_SIZE || !slot.getItem().is(item)) {
				continue;
			}
			int have = slot.getItem().getCount();
			if (have <= remaining) {
				Inventories.click(mc, player, from, 0, ContainerInput.QUICK_MOVE);
				// shift-click moves what fits; what is left means the container is full
				remaining -= have - menu.slots.get(from).getItem().getCount();
				if (!menu.slots.get(from).getItem().isEmpty()) {
					return;
				}
				continue;
			}
			Inventories.click(mc, player, from, 0, ContainerInput.PICKUP);
			while (remaining > 0 && !menu.getCarried().isEmpty()) {
				int to = destination(menu, player, menu.getCarried());
				if (to < 0) {
					break;
				}
				Inventories.click(mc, player, to, 1, ContainerInput.PICKUP);
				remaining--;
			}
			if (!menu.getCarried().isEmpty()) {
				Inventories.click(mc, player, from, 0, ContainerInput.PICKUP);
			}
			return;
		}
	}

	/** A container slot that takes one more of {@code carried}: a matching stack with room, else an empty slot; -1 if none. */
	private static int destination(AbstractContainerMenu menu, LocalPlayer player, ItemStack carried) {
		int empty = -1;
		for (int i = 0; i < menu.slots.size(); i++) {
			Slot slot = menu.slots.get(i);
			if (slot.container == player.getInventory()) {
				continue;
			}
			ItemStack stack = slot.getItem();
			if (stack.isEmpty()) {
				if (empty < 0 && slot.mayPlace(carried)) {
					empty = i;
				}
			} else if (ItemStack.isSameItemSameComponents(stack, carried) && stack.getCount() < slot.getMaxStackSize(stack)) {
				return i;
			}
		}
		return empty;
	}

	private ActionResult finish(LocalPlayer player, Map<Item, Integer> thrown) {
		int freeAfter = Housekeeping.freeSlots(player);
		JsonObject data = new JsonObject();
		data.add("stored", Housekeeping.countsJson(stored));
		data.add("thrown", Housekeeping.countsJson(thrown));
		data.addProperty("mergedSlots", merged);
		data.addProperty("freeSlotsBefore", freeBefore);
		data.addProperty("freeSlots", freeAfter);
		if (!notes.isEmpty()) {
			data.addProperty("notes", String.join("; ", notes));
		}
		StringBuilder message = new StringBuilder();
		if (chest != null) {
			message.append("put away ").append(Housekeeping.describe(stored)).append(" in the chest at ").append(chest.toShortString()).append("; ");
		}
		message.append("threw away ").append(Housekeeping.describe(thrown));
		if (merged > 0) {
			message.append("; merged stacks (").append(merged).append(" slots)");
		}
		message.append("; free slots ").append(freeBefore).append(" -> ").append(freeAfter).append(" of ").append(Housekeeping.SLOTS);
		if (!notes.isEmpty()) {
			message.append(" (").append(String.join("; ", notes)).append(")");
		}
		if (chest == null && thrown.isEmpty() && merged == 0) {
			message.append(" (the rules let nothing go: put things in a chest, or change the rules)");
		}
		return ActionResult.ok(action.type(), message.toString(), data);
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		if (reach != null) {
			reach.stop(mc);
		}
		if (mc.player != null) {
			Inventories.closeContainer(mc.player);
		}
	}
}
