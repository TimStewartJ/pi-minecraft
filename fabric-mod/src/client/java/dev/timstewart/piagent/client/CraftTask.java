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
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.StackedItemContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * craft_item through the recipe book, as a player clicking a recipe does: the server fills the grid from the inventory,
 * then a shift-click on the result takes it. A recipe the book has not unlocked yet is crafted by hand instead: each
 * ingredient clicked into its grid slot ({@link ManualRecipes}, the game's own recipe data). Uses the inventory's 2x2 grid when the recipe fits, else walks to a crafting
 * table within the radius and opens it; with none there but one carried, it puts that one down beside the player and
 * takes it back (dug and picked up) afterwards. One recipe placement per craft, so exactly the requested amount is made.
 */
final class CraftTask implements Task {
	private static final int OPEN_LIMIT_TICKS = 40;
	private static final int SERVER_LIMIT_TICKS = 30;
	private static final int RETRIEVE_LIMIT_TICKS = 200;
	private static final int COLLECT_LIMIT_TICKS = 100;

	private enum Phase { PLAN, PUT_TABLE, APPROACH_TABLE, OPENING_TABLE, PLACE, WAIT_RESULT, WAIT_TAKEN, RETRIEVE, COLLECT }

	private final ActionRunner runner;
	private final AgentAction.CraftItem action;
	private Phase phase = Phase.PLAN;
	private int phaseTicks;
	private Item item;
	private RecipeDisplayEntry recipe;
	/** Crafting by hand: a recipe the recipe book has not unlocked. */
	private ManualRecipes.Recipe manual;
	private BlockPos table;
	private Reach reach;
	private int perCraft;
	private int craftsWanted;
	private int crafts;
	private int baseline;
	private int countBeforeTake;
	/** A carried crafting table this task put down because none was near: taken back up afterwards, so it stays carried. */
	private BlockPos placedTable;
	private PlaceTask placeTask;
	private int tablesCarried;
	private boolean digStarted;
	private boolean retrieving;
	private String pendingFailure;

	CraftTask(ActionRunner runner, AgentAction.CraftItem action) {
		this.runner = runner;
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		return switch (phase) {
			case PLAN -> plan(mc, player);
			case PUT_TABLE -> {
				ActionResult placed = placeTask.tick(mc, player);
				if (placed == null) {
					yield null;
				}
				placeTask.stop(mc);
				placeTask = null;
				if (!placed.ok()) {
					yield ActionResult.fail(action.type(), Inventories.id(item) + " needs a crafting table and there is none within " + action.radius()
						+ " blocks, and putting down the one carried failed: " + placed.message());
				}
				reach = new Reach(runner, table).shuttingDoors();
				next(Phase.APPROACH_TABLE);
				yield null;
			}
			case APPROACH_TABLE -> switch (reach.tick(mc, player)) {
				case RUNNING -> null;
				case FAILED -> placedTable != null ? finish(player, reach.failure()) : ActionResult.fail(action.type(), reach.failure());
				case IN_REACH -> {
					mc.options.keyShift.setDown(false);
					if (player.isShiftKeyDown() && phaseTicks < 10) {
						// still sneaking from putting the table down: a sneaking use would place what is held instead of opening it
						yield null;
					}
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
					String failure = "the crafting table at " + table.toShortString() + " did not open";
					yield placedTable != null ? finish(player, failure) : ActionResult.fail(action.type(), failure);
				}
				yield null;
			}
			case RETRIEVE -> tickRetrieve(mc, player);
			case COLLECT -> tickCollect(mc, player);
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
		Housekeeping housekeeping = runner.housekeeping();
		Optional<Item> output = Inventories.resolveItem(action.item());
		if (housekeeping != null && output.isPresent() && !Housekeeping.roomFor(player, output.get())) {
			// full pockets: merge stacks and let go of what the rules allow, so the result has somewhere to go
			housekeeping.makeRoom(mc, player, Set.of(output.get()));
		}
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
			return planManual(mc, player);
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
			String noTable = findTable(mc, player);
			if (noTable != null && noTable.isEmpty()) {
				// in the air: planned again next tick, once landed
				return null;
			}
			if (noTable != null) {
				return ActionResult.fail(action.type(), noTable);
			}
			recipe = craftable.get(0);
		}
		perCraft = Math.max(1, recipe.resultItems(context).stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).findFirst().orElse(1));
		craftsWanted = (action.count() + perCraft - 1) / perCraft;
		baseline = Inventories.count(player, item);
		Inventories.closeContainer(player);
		goToTable();
		return null;
	}

	/**
	 * Picks the crafting table: the nearest within the radius; else, when one is carried, a free spot beside the player
	 * to put it down at (taken back afterwards). The failure to report when there is neither, else null; empty while the
	 * body is still in the air with a carried table to put down (it lands first).
	 */
	private String findTable(Minecraft mc, LocalPlayer player) {
		List<BlockPos> tables = Observer.nearest(mc.level, player, state -> state.is(Blocks.CRAFTING_TABLE), action.radius(), 1);
		if (!tables.isEmpty()) {
			table = tables.get(0);
			return null;
		}
		String none = Inventories.id(item) + " needs a crafting table and there is none within " + action.radius() + " blocks";
		int carried = Inventories.count(player, Items.CRAFTING_TABLE);
		if (carried == 0) {
			return none + " (craft one from 4 planks and place it)";
		}
		if (PlaceTask.airborne(player) && phaseTicks <= PlaceTask.LAND_LIMIT_TICKS) {
			return "";
		}
		BlockPos spot = PlaceTask.spotBeside(mc, player);
		if (spot == null) {
			return none + ", and there is no free spot in reach beside the NPC to put down the one carried";
		}
		table = spot;
		placedTable = spot;
		tablesCarried = carried;
		return null;
	}

	/** After planning: put the carried table down first, or walk to the table, or craft in the inventory's grid. */
	private void goToTable() {
		if (placedTable != null) {
			placeTask = new PlaceTask(runner, new AgentAction.PlaceBlock(new AgentAction.IntPos(placedTable.getX(), placedTable.getY(), placedTable.getZ()),
				Inventories.id(Items.CRAFTING_TABLE), 20_000));
			next(Phase.PUT_TABLE);
		} else if (table != null) {
			reach = new Reach(runner, table).shuttingDoors();
			next(Phase.APPROACH_TABLE);
		} else {
			next(Phase.PLACE);
		}
	}

	/** No unlocked recipe: pick a vanilla recipe the inventory has the ingredients for, and craft it by hand. */
	private ActionResult planManual(Minecraft mc, LocalPlayer player) {
		List<ManualRecipes.Recipe> recipes = ManualRecipes.forItem(item);
		if (recipes.isEmpty()) {
			return ActionResult.fail(action.type(), "no crafting recipe makes " + Inventories.id(item));
		}
		boolean wantsTable = Boolean.TRUE.equals(action.useCraftingTable());
		ManualRecipes.Recipe small = null;
		ManualRecipes.Recipe any = null;
		for (ManualRecipes.Recipe candidate : recipes) {
			if (candidate.allocate(player) == null) {
				continue;
			}
			if (small == null && !wantsTable && candidate.fitsInventoryGrid()) {
				small = candidate;
			}
			if (any == null) {
				any = candidate;
			}
		}
		if (any == null) {
			return ActionResult.fail(action.type(), "missing ingredients for " + Inventories.id(item) + ": it needs " + recipes.get(0).describe());
		}
		manual = small != null ? small : any;
		if (small == null) {
			if (Boolean.FALSE.equals(action.useCraftingTable())) {
				return ActionResult.fail(action.type(), Inventories.id(item) + " needs a crafting table (its recipe is bigger than 2x2)");
			}
			String noTable = findTable(mc, player);
			if (noTable != null && noTable.isEmpty()) {
				// in the air: planned again next tick, once landed
				return null;
			}
			if (noTable != null) {
				return ActionResult.fail(action.type(), noTable);
			}
		}
		perCraft = manual.count();
		craftsWanted = (action.count() + perCraft - 1) / perCraft;
		baseline = Inventories.count(player, item);
		Inventories.closeContainer(player);
		goToTable();
		return null;
	}

	/** One craft by hand: clear the grid, click one of each ingredient into its slot; the server shows the result. */
	private ActionResult placeManual(Minecraft mc, LocalPlayer player) {
		if (crafts >= craftsWanted) {
			return finish(player, null);
		}
		AbstractContainerMenu menu = player.containerMenu;
		if (table != null && !(menu instanceof CraftingMenu)) {
			return finish(player, "the crafting table closed");
		}
		if (!(menu instanceof AbstractCraftingMenu crafting)) {
			return finish(player, "no crafting grid open");
		}
		List<Slot> grid = crafting.getInputGridSlots();
		boolean cleared = false;
		for (Slot slot : grid) {
			if (slot.hasItem()) {
				Inventories.click(mc, player, slot.index, 0, ContainerInput.QUICK_MOVE);
				cleared = true;
			}
		}
		if (cleared) {
			return null;
		}
		List<Integer> sources = manual.allocate(player);
		if (sources == null) {
			return finish(player, "ran out of ingredients for " + Inventories.id(item) + " (it needs " + manual.describe() + ")");
		}
		int gridWidth = crafting.getGridWidth();
		int free = 0;
		for (int i = 0; i < sources.size(); i++) {
			Integer source = sources.get(i);
			if (source == null) {
				continue;
			}
			Slot target = manual.shapeless() ? grid.get(free++) : grid.get((i / manual.width()) * gridWidth + i % manual.width());
			int from = Inventories.menuSlot(menu, player, source);
			// pick up the stack, drop one into the cell, put the rest back
			Inventories.click(mc, player, from, 0, ContainerInput.PICKUP);
			Inventories.click(mc, player, target.index, 1, ContainerInput.PICKUP);
			Inventories.click(mc, player, from, 0, ContainerInput.PICKUP);
		}
		next(Phase.WAIT_RESULT);
		return null;
	}

	private ActionResult place(Minecraft mc, LocalPlayer player) {
		if (manual != null) {
			return placeManual(mc, player);
		}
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
		if (placedTable != null && !retrieving) {
			// it was put down only for this craft: take it back before reporting
			retrieving = true;
			pendingFailure = failure;
			Inventories.closeContainer(player);
			if (reach != null) {
				reach.stop(Minecraft.getInstance());
			}
			reach = new Reach(runner, placedTable);
			next(Phase.RETRIEVE);
			return null;
		}
		int made = Inventories.count(player, item) - baseline;
		JsonObject data = new JsonObject();
		data.addProperty("item", Inventories.id(item));
		data.addProperty("requested", action.count());
		data.addProperty("crafted", Math.max(0, made));
		data.addProperty("crafts", crafts);
		data.addProperty("perCraft", perCraft);
		data.addProperty("usedCraftingTable", table != null);
		data.addProperty("byHand", manual != null);
		if (table != null) {
			JsonObject position = new JsonObject();
			position.addProperty("x", table.getX());
			position.addProperty("y", table.getY());
			position.addProperty("z", table.getZ());
			data.add("craftingTable", position);
		}
		String tableNote = "";
		if (placedTable != null) {
			boolean takenBack = Inventories.count(player, Items.CRAFTING_TABLE) >= tablesCarried;
			data.addProperty("placedCarriedCraftingTable", true);
			data.addProperty("craftingTableTakenBack", takenBack);
			tableNote = " (no crafting table was near: put the carried one down at " + placedTable.toShortString()
				+ (takenBack ? " and took it back)" : (Minecraft.getInstance().level.getBlockState(placedTable).is(Blocks.CRAFTING_TABLE)
					? "; it is still there)" : "; it was dug up but not picked up)"));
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
			return ActionResult.ok(action.type(), "crafted " + Math.max(0, made) + " " + Inventories.id(item) + tableNote, data);
		}
		return crafts > 0
			? ActionResult.ok(action.type(), "crafted " + Math.max(0, made) + " " + Inventories.id(item) + ", then stopped: " + failure + tableNote, data)
			: ActionResult.fail(action.type(), failure + tableNote, data);
	}

	/** Dig up the crafting table it put down (the hand will do; the best tool if carried), then pick it up. */
	private ActionResult tickRetrieve(Minecraft mc, LocalPlayer player) {
		BlockState state = mc.level.getBlockState(placedTable);
		if (!state.is(Blocks.CRAFTING_TABLE) || phaseTicks > RETRIEVE_LIMIT_TICKS) {
			if (digStarted) {
				mc.gameMode.stopDestroyBlock();
				digStarted = false;
			}
			reach.stop(mc);
			next(Phase.COLLECT);
			return null;
		}
		if (!digStarted) {
			Reach.Status status = reach.tick(mc, player);
			if (status == Reach.Status.RUNNING) {
				return null;
			}
			if (status == Reach.Status.FAILED) {
				next(Phase.COLLECT);
				return null;
			}
		}
		Vec3 center = Vec3.atCenterOf(placedTable);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (!digStarted) {
			int tool = Inventories.bestTool(player, state);
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			} else {
				Inventories.sparePoorTool(player, state);
			}
			mc.gameMode.startDestroyBlock(placedTable, face);
			digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(placedTable, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		return null;
	}

	/** Walk over the dropped table until it is back in the inventory. */
	private ActionResult tickCollect(Minecraft mc, LocalPlayer player) {
		ItemEntity drop = null;
		for (ItemEntity entity : mc.level.getEntitiesOfClass(ItemEntity.class, new AABB(placedTable).inflate(6), ItemEntity::isAlive)) {
			if (entity.getItem().is(Items.CRAFTING_TABLE) && (drop == null || entity.distanceToSqr(player) < drop.distanceToSqr(player))) {
				drop = entity;
			}
		}
		boolean back = Inventories.count(player, Items.CRAFTING_TABLE) >= tablesCarried;
		if (back || (drop == null && phaseTicks > 10) || phaseTicks > COLLECT_LIMIT_TICKS) {
			ActionRunner.releaseMovement(mc);
			return finish(player, pendingFailure);
		}
		if (drop != null) {
			ActionRunner.walkToward(mc, player, drop.position(), 0.2);
		}
		return null;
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
		if (placeTask != null) {
			placeTask.stop(mc);
		}
		if (digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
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
