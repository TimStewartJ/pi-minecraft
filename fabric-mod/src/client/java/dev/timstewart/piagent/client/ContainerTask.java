package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

/**
 * container_contents, deposit_item and withdraw_item: walk into reach, open the container with a right-click, then
 * list it or move items with shift-clicks (whole stacks) and right-clicks (single items), as a player would. The
 * result counts what actually arrived once the server has synced the container. The container is always closed.
 * Several items at once ({@code item} a comma list, #tags or @classes, and {@code keep} what stays): one opening, every
 * matching stack shift-clicked across.
 */
final class ContainerTask implements Task {
	private static final int OPEN_LIMIT_TICKS = 40;
	private static final int SYNC_TICKS = 3;

	private enum Phase { PREPARE, APPROACH, OPENING, SYNCING, SETTLING }

	private final AgentAction.ContainerAction action;
	private final BlockPos target;
	private final Reach reach;
	private Phase phase = Phase.PREPARE;
	private int phaseTicks;
	private Item item;
	private int before;
	private int requested;
	private boolean madeRoom;
	/** Several items at once: what moves, and the counts on the receiving side before. */
	private Predicate<ItemStack> batch;
	private Map<Item, Integer> batchBefore;
	private final List<String> unknown = new ArrayList<>();

	ContainerTask(ActionRunner runner, AgentAction.ContainerAction action) {
		this.action = action;
		this.target = new BlockPos(action.position().x(), action.position().y(), action.position().z());
		this.reach = new Reach(runner, target).shuttingDoors();
	}

	private boolean depositing() {
		return action.mode().equals("deposit_item");
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		switch (phase) {
			case PREPARE -> {
				BlockState state = mc.level.getBlockState(target);
				// a player opens a furnace to see what is in it too (its input, fuel and output)
				boolean furnaceLook = state.getBlock() instanceof net.minecraft.world.level.block.AbstractFurnaceBlock && action.mode().equals("container_contents");
				if (!Observer.isStorageContainer(state) && !furnaceLook) {
					return ActionResult.fail(action.type(), BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " at " + target.toShortString() + " is not a storage container");
				}
				if (action.item() != null && (action.item().matches(".*[,#@].*") || !action.keep().isEmpty())) {
					Predicate<ItemStack> wanted = Housekeeping.matcher(action.item(), unknown);
					Predicate<ItemStack> keep = action.keep().isEmpty() ? stack -> false : Housekeeping.matcher(String.join(",", action.keep()), unknown);
					if (!unknown.isEmpty()) {
						return ActionResult.fail(action.type(), "unknown item names: " + String.join(", ", unknown));
					}
					batch = stack -> !stack.isEmpty() && wanted.test(stack) && !keep.test(stack);
				} else if (action.item() != null) {
					Optional<Item> resolved = Inventories.resolveItem(action.item());
					if (resolved.isEmpty()) {
						return ActionResult.fail(action.type(), "unknown item " + action.item());
					}
					item = resolved.get();
					if (depositing() && Inventories.count(player, item) == 0) {
						return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " in the inventory to deposit");
					}
				}
				next(Phase.APPROACH);
				return null;
			}
			case APPROACH -> {
				return switch (reach.tick(mc, player)) {
					case RUNNING -> null;
					case FAILED -> ActionResult.fail(action.type(), reach.failure());
					case IN_REACH -> {
						mc.options.keyShift.setDown(false);
						Inventories.closeContainer(player);
						BlockUse.use(mc, player, target, BlockUse.faceToward(player, target));
						next(Phase.OPENING);
						yield null;
					}
				};
			}
			case OPENING -> {
				if (player.containerMenu == player.inventoryMenu) {
					return phaseTicks > OPEN_LIMIT_TICKS
						? ActionResult.fail(action.type(), "the container at " + target.toShortString() + " did not open (is something on top of it?)")
						: null;
				}
				next(Phase.SYNCING);
				return null;
			}
			case SYNCING -> {
				if (phaseTicks < SYNC_TICKS) {
					return null;
				}
				AbstractContainerMenu menu = player.containerMenu;
				if (batch != null) {
					return startBatch(mc, player, menu);
				}
				if (item == null) {
					return ActionResult.ok(action.type(), "listed the container at " + target.toShortString(), contents(menu, player));
				}
				before = countIn(menu, player, false, item);
				int available = countIn(menu, player, depositing(), item);
				if (available == 0) {
					return ActionResult.fail(action.type(), depositing()
						? "no " + Inventories.id(item) + " in the inventory to deposit"
						: "no " + Inventories.id(item) + " in the container", contents(menu, player));
				}
				requested = action.count() == null ? available : Math.min(action.count(), available);
				if (!depositing() && !madeRoom && !Housekeeping.roomFor(player, item) && PiAgentClient.housekeeping() != null) {
					madeRoom = true;
					// make room as a player would (from the inventory side; the chest stays open)
					Inventories.closeContainer(player);
					PiAgentClient.housekeeping().makeRoom(mc, player, Set.of(item));
					BlockUse.use(mc, player, target, BlockUse.faceToward(player, target));
					next(Phase.OPENING);
					return null;
				}
				move(mc, player, menu, requested);
				next(Phase.SETTLING);
				return null;
			}
			case SETTLING -> {
				if (phaseTicks < SYNC_TICKS + 2) {
					return null;
				}
				AbstractContainerMenu menu = player.containerMenu;
				if (menu == player.inventoryMenu) {
					return ActionResult.fail(action.type(), "the container closed before the items could be checked");
				}
				if (batch != null) {
					return finishBatch(menu, player);
				}
				int after = countIn(menu, player, false, item);
				int moved = depositing() ? after - before : before - after;
				JsonObject data = contents(menu, player);
				data.addProperty("item", Inventories.id(item));
				data.addProperty("requested", requested);
				data.addProperty(depositing() ? "deposited" : "withdrawn", moved);
				if (moved <= 0) {
					return ActionResult.fail(action.type(), (depositing() ? "the container" : "the inventory") + " has no room for " + Inventories.id(item), data);
				}
				String verb = depositing() ? "deposited " : "withdrew ";
				String message = verb + moved + " " + Inventories.id(item) + (moved < requested ? " of " + requested + " (no room for the rest)" : "");
				return ActionResult.ok(action.type(), message, data);
			}
		}
		return null;
	}

	/** Several items: shift-clicks every matching stack from the giving side; the counts are compared once synced. */
	private ActionResult startBatch(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu) {
		batchBefore = counts(menu, player, depositing());
		int stacks = 0;
		for (int from : slots(menu, player, !depositing())) {
			if (batch.test(menu.slots.get(from).getItem())) {
				Inventories.click(mc, player, from, 0, ContainerInput.QUICK_MOVE);
				stacks++;
			}
		}
		if (stacks == 0) {
			return ActionResult.fail(action.type(), "nothing matching " + action.item() + (action.keep().isEmpty() ? "" : " (keeping " + String.join(", ", action.keep()) + ")")
				+ (depositing() ? " in the inventory" : " in the container"), contents(menu, player));
		}
		next(Phase.SETTLING);
		return null;
	}

	private ActionResult finishBatch(AbstractContainerMenu menu, LocalPlayer player) {
		Map<Item, Integer> after = counts(menu, player, depositing());
		JsonObject movedJson = new JsonObject();
		List<String> parts = new ArrayList<>();
		for (Map.Entry<Item, Integer> entry : after.entrySet()) {
			int moved = entry.getValue() - batchBefore.getOrDefault(entry.getKey(), 0);
			if (moved > 0) {
				movedJson.addProperty(Inventories.id(entry.getKey()), moved);
				parts.add(moved + " " + Inventories.id(entry.getKey()));
			}
		}
		int left = 0;
		for (int from : slots(menu, player, !depositing())) {
			if (batch.test(menu.slots.get(from).getItem())) {
				left += menu.slots.get(from).getItem().getCount();
			}
		}
		JsonObject data = contents(menu, player);
		data.add(depositing() ? "deposited" : "withdrawn", movedJson);
		if (parts.isEmpty()) {
			return ActionResult.fail(action.type(), (depositing() ? "the container" : "the inventory") + " has no room", data);
		}
		String message = (depositing() ? "deposited " : "withdrew ") + String.join(", ", parts) + (left > 0 ? " (no room for " + left + " more)" : "");
		return ActionResult.ok(action.type(), message, data);
	}

	/** Item counts on the container side ({@code container} true) or the inventory side. */
	private static Map<Item, Integer> counts(AbstractContainerMenu menu, LocalPlayer player, boolean container) {
		Map<Item, Integer> counts = new LinkedHashMap<>();
		for (int index : slots(menu, player, container)) {
			ItemStack stack = menu.slots.get(index).getItem();
			if (!stack.isEmpty()) {
				counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		return counts;
	}

	/**
	 * Moves {@code count} items from one side of the menu to the other: whole stacks with a shift-click, the last
	 * partial stack by picking it up, right-clicking single items into the other side and putting the rest back.
	 */
	private void move(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu, int count) {
		int remaining = count;
		for (int from : slots(menu, player, !depositing())) {
			if (remaining <= 0) {
				break;
			}
			ItemStack stack = menu.slots.get(from).getItem();
			if (!stack.is(item)) {
				continue;
			}
			if (stack.getCount() <= remaining) {
				remaining -= stack.getCount();
				Inventories.click(mc, player, from, 0, ContainerInput.QUICK_MOVE);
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
			remaining = 0;
		}
	}

	/** A slot on the receiving side that takes one more of {@code carried}: a matching stack with room, else an empty slot. */
	private int destination(AbstractContainerMenu menu, LocalPlayer player, ItemStack carried) {
		int empty = -1;
		for (int index : slots(menu, player, depositing())) {
			Slot slot = menu.slots.get(index);
			ItemStack stack = slot.getItem();
			if (stack.isEmpty()) {
				if (empty < 0 && slot.mayPlace(carried)) {
					empty = index;
				}
			} else if (ItemStack.isSameItemSameComponents(stack, carried) && stack.getCount() < slot.getMaxStackSize(stack)) {
				return index;
			}
		}
		return empty;
	}

	/** Menu slot numbers on the container side ({@code container} true) or the player's inventory side. */
	private static List<Integer> slots(AbstractContainerMenu menu, LocalPlayer player, boolean container) {
		List<Integer> result = new ArrayList<>();
		for (int i = 0; i < menu.slots.size(); i++) {
			if ((menu.slots.get(i).container != player.getInventory()) == container) {
				result.add(i);
			}
		}
		return result;
	}

	private static int countIn(AbstractContainerMenu menu, LocalPlayer player, boolean playerSide, Item item) {
		int total = 0;
		for (int index : slots(menu, player, !playerSide)) {
			ItemStack stack = menu.slots.get(index).getItem();
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/** A furnace's slots, in its menu's order. */
	private static final String[] FURNACE_SLOTS = {"input", "fuel", "output"};

	private JsonObject contents(AbstractContainerMenu menu, LocalPlayer player) {
		JsonObject data = new JsonObject();
		JsonObject container = new JsonObject();
		container.addProperty("block", BuiltInRegistries.BLOCK.getKey(Minecraft.getInstance().level.getBlockState(target).getBlock()).toString());
		container.add("position", action.position().toJson());
		JsonArray items = new JsonArray();
		List<Integer> containerSlots = slots(menu, player, true);
		boolean furnace = menu instanceof net.minecraft.world.inventory.AbstractFurnaceMenu;
		for (int i = 0; i < containerSlots.size(); i++) {
			ItemStack stack = menu.slots.get(containerSlots.get(i)).getItem();
			if (!stack.isEmpty()) {
				JsonObject entry = Observer.item(stack, i);
				if (furnace && i < FURNACE_SLOTS.length) {
					entry.addProperty("role", FURNACE_SLOTS[i]);
				}
				items.add(entry);
			}
		}
		container.add("items", items);
		container.addProperty("slots", containerSlots.size());
		data.add("container", container);
		JsonArray inventory = new JsonArray();
		for (int i = 0; i < Inventories.MAIN_SIZE; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				inventory.add(Observer.item(stack, i));
			}
		}
		data.add("inventory", inventory);
		return data;
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		reach.stop(mc);
		if (mc.player != null) {
			Inventories.closeContainer(mc.player);
		}
	}
}
