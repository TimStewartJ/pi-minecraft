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
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.entity.player.StackedItemContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.block.Blocks;

/**
 * craft_item through the recipe book, as a player clicking a recipe does: the server fills the grid from the inventory
 * (so it only works for recipes the player has unlocked, which happens when an ingredient is first picked up), then a
 * shift-click on the result takes it. Uses the inventory's 2x2 grid when the recipe fits, else walks to a crafting
 * table within the radius and opens it. One recipe placement per craft, so exactly the requested amount is made.
 */
final class CraftTask implements Task {
	private static final int OPEN_LIMIT_TICKS = 40;
	private static final int SERVER_LIMIT_TICKS = 30;

	private enum Phase { PLAN, APPROACH_TABLE, OPENING_TABLE, PLACE, WAIT_RESULT, WAIT_TAKEN }

	private final ActionRunner runner;
	private final AgentAction.CraftItem action;
	private Phase phase = Phase.PLAN;
	private int phaseTicks;
	private Item item;
	private RecipeDisplayEntry recipe;
	private BlockPos table;
	private Reach reach;
	private int perCraft;
	private int craftsWanted;
	private int crafts;
	private int baseline;
	private int countBeforeTake;

	CraftTask(ActionRunner runner, AgentAction.CraftItem action) {
		this.runner = runner;
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		return switch (phase) {
			case PLAN -> plan(mc, player);
			case APPROACH_TABLE -> switch (reach.tick(mc, player)) {
				case RUNNING -> null;
				case FAILED -> ActionResult.fail(action.type(), reach.failure());
				case IN_REACH -> {
					mc.options.keyShift.setDown(false);
					Inventories.closeContainer(player);
					BlockUse.use(mc, player, table, BlockUse.faceToward(player, table));
					next(Phase.OPENING_TABLE);
					yield null;
				}
			};
			case OPENING_TABLE -> {
				if (player.containerMenu instanceof CraftingMenu) {
					next(Phase.PLACE);
				} else if (phaseTicks > OPEN_LIMIT_TICKS) {
					yield ActionResult.fail(action.type(), "the crafting table at " + table.toShortString() + " did not open");
				}
				yield null;
			}
			case PLACE -> place(mc, player);
			case WAIT_RESULT -> {
				AbstractContainerMenu menu = player.containerMenu;
				if (menu.getSlot(0).getItem().is(item)) {
					countBeforeTake = Inventories.count(player, item);
					Inventories.click(mc, player, 0, 0, ContainerInput.QUICK_MOVE);
					next(Phase.WAIT_TAKEN);
				} else if (phaseTicks > SERVER_LIMIT_TICKS) {
					yield finish(player, "the server did not fill the crafting grid for " + Inventories.id(item));
				}
				yield null;
			}
			case WAIT_TAKEN -> {
				if (phaseTicks >= 2 && Inventories.count(player, item) > countBeforeTake) {
					crafts++;
					next(Phase.PLACE);
				} else if (phaseTicks > SERVER_LIMIT_TICKS) {
					yield finish(player, "could not take the crafted " + Inventories.id(item) + " (is the inventory full?)");
				}
				yield null;
			}
		};
	}

	private ActionResult plan(Minecraft mc, LocalPlayer player) {
		Optional<Item> resolved = Inventories.resolveItem(action.item());
		if (resolved.isEmpty()) {
			return ActionResult.fail(action.type(), "unknown item " + action.item());
		}
		item = resolved.get();
		ContextMap context = SlotDisplayContext.fromLevel(mc.level);
		List<RecipeDisplayEntry> known = new ArrayList<>();
		for (RecipeCollection collection : player.getRecipeBook().getCollections()) {
			for (RecipeDisplayEntry entry : collection.getRecipes()) {
				if (isCrafting(entry.display()) && entry.resultItems(context).stream().anyMatch(stack -> stack.is(item))) {
					known.add(entry);
				}
			}
		}
		if (known.isEmpty()) {
			return ActionResult.fail(action.type(), "no unlocked crafting recipe makes " + Inventories.id(item)
				+ " (recipes unlock when the player first picks up one of the ingredients)");
		}
		StackedItemContents stacked = stackedContents(player);
		List<RecipeDisplayEntry> craftable = known.stream().filter(entry -> entry.canCraft(stacked)).toList();
		if (craftable.isEmpty()) {
			return ActionResult.fail(action.type(), "missing ingredients for " + Inventories.id(item) + ": it needs " + describe(known.get(0), context));
		}
		boolean wantsTable = Boolean.TRUE.equals(action.useCraftingTable());
		recipe = craftable.stream().filter(entry -> !wantsTable && fitsInventoryGrid(entry.display())).findFirst().orElse(null);
		if (recipe == null) {
			if (Boolean.FALSE.equals(action.useCraftingTable())) {
				return ActionResult.fail(action.type(), Inventories.id(item) + " needs a crafting table (its recipe is bigger than 2x2)");
			}
			List<BlockPos> tables = Observer.nearest(mc.level, player, state -> state.is(Blocks.CRAFTING_TABLE), action.radius(), 1);
			if (tables.isEmpty()) {
				return ActionResult.fail(action.type(), Inventories.id(item) + " needs a crafting table and there is none within " + action.radius()
					+ " blocks (craft one from 4 planks and place it)");
			}
			recipe = craftable.get(0);
			table = tables.get(0);
		}
		perCraft = Math.max(1, recipe.resultItems(context).stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).findFirst().orElse(1));
		craftsWanted = (action.count() + perCraft - 1) / perCraft;
		baseline = Inventories.count(player, item);
		Inventories.closeContainer(player);
		if (table != null) {
			reach = new Reach(runner, table);
			next(Phase.APPROACH_TABLE);
		} else {
			next(Phase.PLACE);
		}
		return null;
	}

	private ActionResult place(Minecraft mc, LocalPlayer player) {
		if (crafts >= craftsWanted) {
			return finish(player, null);
		}
		AbstractContainerMenu menu = player.containerMenu;
		if (table != null && !(menu instanceof CraftingMenu)) {
			return finish(player, "the crafting table closed");
		}
		if (!recipe.canCraft(stackedContents(player))) {
			return finish(player, "ran out of ingredients for " + Inventories.id(item) + " (it needs " + describe(recipe, SlotDisplayContext.fromLevel(player.level())) + ")");
		}
		mc.gameMode.handlePlaceRecipe(menu.containerId, recipe.id(), false);
		next(Phase.WAIT_RESULT);
		return null;
	}

	/** Done (failure null) or stopped early: ok if anything was crafted, with what was made either way. */
	private ActionResult finish(LocalPlayer player, String failure) {
		int made = Inventories.count(player, item) - baseline;
		JsonObject data = new JsonObject();
		data.addProperty("item", Inventories.id(item));
		data.addProperty("requested", action.count());
		data.addProperty("crafted", Math.max(0, made));
		data.addProperty("crafts", crafts);
		data.addProperty("perCraft", perCraft);
		data.addProperty("usedCraftingTable", table != null);
		if (table != null) {
			JsonObject position = new JsonObject();
			position.addProperty("x", table.getX());
			position.addProperty("y", table.getY());
			position.addProperty("z", table.getZ());
			data.add("craftingTable", position);
		}
		JsonArray inventory = new JsonArray();
		for (int i = 0; i < Inventories.MAIN_SIZE; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				inventory.add(Observer.item(stack, i));
			}
		}
		data.add("inventory", inventory);
		if (failure == null) {
			return ActionResult.ok(action.type(), "crafted " + Math.max(0, made) + " " + Inventories.id(item), data);
		}
		return crafts > 0
			? ActionResult.ok(action.type(), "crafted " + Math.max(0, made) + " " + Inventories.id(item) + ", then stopped: " + failure, data)
			: ActionResult.fail(action.type(), failure, data);
	}

	private static StackedItemContents stackedContents(LocalPlayer player) {
		StackedItemContents stacked = new StackedItemContents();
		player.getInventory().fillStackedContents(stacked);
		return stacked;
	}

	private static boolean isCrafting(RecipeDisplay display) {
		return display instanceof ShapedCraftingRecipeDisplay || display instanceof ShapelessCraftingRecipeDisplay;
	}

	private static boolean fitsInventoryGrid(RecipeDisplay display) {
		if (display instanceof ShapedCraftingRecipeDisplay shaped) {
			return shaped.width() <= 2 && shaped.height() <= 2;
		}
		return display instanceof ShapelessCraftingRecipeDisplay shapeless && shapeless.ingredients().size() <= 4;
	}

	/** "3 minecraft:oak_planks, 2 minecraft:stick" (each ingredient by its first accepted item). */
	private static String describe(RecipeDisplayEntry entry, ContextMap context) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (Ingredient ingredient : entry.craftingRequirements().orElse(List.of())) {
			ItemStack first = ingredient.display().resolveForFirstStack(context);
			String name = first.isEmpty() ? "?" : Inventories.id(first.getItem());
			counts.merge(name, 1, Integer::sum);
		}
		List<String> parts = new ArrayList<>();
		counts.forEach((name, count) -> parts.add(count + " " + name));
		return parts.isEmpty() ? "unknown ingredients" : String.join(", ", parts);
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
		LocalPlayer player = mc.player;
		if (player == null) {
			return;
		}
		if (player.containerMenu != player.inventoryMenu) {
			player.closeContainer();
		} else if (player.inventoryMenu.getInputGridSlots().stream().anyMatch(slot -> slot.hasItem())) {
			// as closing the inventory screen does: the server puts what is left in the 2x2 grid back
			player.closeContainer();
		}
	}
}
