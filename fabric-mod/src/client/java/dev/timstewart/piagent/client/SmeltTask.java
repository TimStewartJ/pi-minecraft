package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.state.BlockState;

/**
 * smelt: smelt or cook items in a furnace, smoker or blast furnace the way a player does with the furnace screen. Walk
 * to it and open it; take out anything finished; put the items in (the previous different input is taken back out
 * first); add fuel (the named fuel, else the best carried) for about as many items as asked, topping it up while it
 * works; then, with {@code wait}, stay until everything is done and take the results, else close it and leave it
 * working. A smoker or blast furnace works twice as fast but takes only food or ores and metal gear respectively.
 */
final class SmeltTask implements Task {
	private static final int OPEN_LIMIT_TICKS = 40;
	private static final int SYNC_TICKS = 3;
	/** Game ticks one item takes in a furnace (half in a smoker or blast furnace). */
	private static final int ITEM_TICKS = 200;
	/** No progress (and lit, or never lit) for this long: the furnace does not take this item. */
	private static final int STALL_TICKS = 120;
	/** Burn time in ticks of common fuels (vanilla values); anything else with a fuel component counts as 200. */
	private static final Map<Item, Integer> BURN = Map.ofEntries(Map.entry(Items.COAL, 1600), Map.entry(Items.CHARCOAL, 1600),
		Map.entry(Items.COAL_BLOCK, 16000), Map.entry(Items.BLAZE_ROD, 2400), Map.entry(Items.LAVA_BUCKET, 20000),
		Map.entry(Items.DRIED_KELP_BLOCK, 4001), Map.entry(Items.STICK, 100), Map.entry(Items.BAMBOO, 50));
	/** Fuels to pick, best first, when none is named (wood is handled by its tags below). */
	private static final List<Item> PREFERRED = List.of(Items.COAL, Items.CHARCOAL, Items.COAL_BLOCK, Items.BLAZE_ROD, Items.DRIED_KELP_BLOCK);

	private enum Phase { PREPARE, PLACE, APPROACH, OPENING, LOAD, WAIT, RETRIEVE, COLLECT }

	private static final List<Item> FURNACE_ITEMS = List.of(Items.FURNACE, Items.SMOKER, Items.BLAST_FURNACE);
	private static final int RETRIEVE_LIMIT_TICKS = 200;

	private final AgentAction.Smelt action;
	private final ActionRunner runner;
	private Phase phase = Phase.PREPARE;
	private int phaseTicks;
	private BlockPos furnace;
	private Reach reach;
	private Item input;
	private Item fuel;
	private int loaded;
	private int taken;
	private Item resultItem;
	private int lastProgress;
	private float lastBurn;
	private boolean fast;
	private InventorySnapshot before;
	private PlaceTask placeTask;
	/** A furnace this task placed from the inventory: taken back afterwards (with a pickaxe), since it brought it. */
	private BlockPos placedFurnace;
	private ActionResult outcome;
	private boolean digStarted;

	SmeltTask(ActionRunner runner, AgentAction.Smelt action) {
		this.runner = runner;
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		switch (phase) {
			case PREPARE -> {
				Optional<Item> item = Inventories.resolveItem(action.item());
				if (item.isEmpty()) {
					return ActionResult.fail(action.type(), "unknown item " + action.item());
				}
				input = item.get();
				if (Inventories.count(player, input) == 0) {
					return ActionResult.fail(action.type(), "no " + Inventories.id(input) + " in the inventory to smelt");
				}
				if (action.fuel() != null) {
					Optional<Item> named = Inventories.resolveItem(action.fuel());
					if (named.isEmpty() || !named.get().getDefaultInstance().has(DataComponents.COOKING_FUEL)) {
						return ActionResult.fail(action.type(), action.fuel() + " is not a fuel");
					}
					fuel = named.get();
				}
				if (action.position() != null) {
					furnace = new BlockPos(action.position().x(), action.position().y(), action.position().z());
					if (!(mc.level.getBlockState(furnace).getBlock() instanceof AbstractFurnaceBlock)) {
						// no furnace there yet: put the carried one down there, as a player would (it stays where it was put)
						Item carried = FURNACE_ITEMS.stream().filter(kind -> Inventories.count(player, kind) > 0).findFirst().orElse(null);
						if (carried == null || !mc.level.getBlockState(furnace).canBeReplaced()) {
							return ActionResult.fail(action.type(), "there is no furnace, smoker or blast furnace at " + furnace.toShortString()
								+ (carried == null ? " and none carried" : " and the spot is taken by "
									+ net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(furnace).getBlock()).getPath()
									+ " (name an empty spot to put the carried one there, or leave out the position)"));
						}
						placeTask = new PlaceTask(runner, new AgentAction.PlaceBlock(new AgentAction.IntPos(furnace.getX(), furnace.getY(), furnace.getZ()), Inventories.id(carried), 20_000));
						next(Phase.PLACE);
						return null;
					}
				} else {
					List<BlockPos> found = Observer.nearest(mc.level, player, state -> state.getBlock() instanceof AbstractFurnaceBlock, action.radius(), 1);
					if (found.isEmpty()) {
						Item carried = FURNACE_ITEMS.stream().filter(kind -> Inventories.count(player, kind) > 0).findFirst().orElse(null);
						BlockPos spot = carried == null ? null : furnaceSpot(mc, player);
						if (spot == null) {
							return ActionResult.fail(action.type(), "no furnace within " + action.radius() + " blocks"
								+ (carried == null ? " and none carried (craft one from 8 cobblestone at a crafting table)" : " and no room to place the one carried"));
						}
						furnace = spot;
						placedFurnace = spot;
						placeTask = new PlaceTask(runner, new AgentAction.PlaceBlock(new AgentAction.IntPos(spot.getX(), spot.getY(), spot.getZ()), Inventories.id(carried), 20_000));
						next(Phase.PLACE);
						return null;
					}
					furnace = found.get(0);
				}
				startApproach(mc, player);
			}
			case PLACE -> {
				ActionResult placed = placeTask.tick(mc, player);
				if (placed == null) {
					return null;
				}
				placeTask.stop(mc);
				if (!placed.ok()) {
					return ActionResult.fail(action.type(), "no furnace nearby, and placing the one carried failed: " + placed.message());
				}
				startApproach(mc, player);
			}
			case RETRIEVE -> {
				return tickRetrieve(mc, player);
			}
			case COLLECT -> {
				return tickCollect(mc, player);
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
						Inventories.closeContainer(player);
						BlockUse.use(mc, player, furnace, BlockUse.faceToward(player, furnace));
						next(Phase.OPENING);
					}
				}
			}
			case OPENING -> {
				if (player.containerMenu instanceof AbstractFurnaceMenu) {
					if (phaseTicks >= SYNC_TICKS) {
						next(Phase.LOAD);
					}
				} else if (phaseTicks > OPEN_LIMIT_TICKS) {
					return ActionResult.fail(action.type(), "the furnace at " + furnace.toShortString() + " did not open");
				}
			}
			case LOAD -> {
				if (!(player.containerMenu instanceof AbstractFurnaceMenu menu)) {
					return finish(player, "the furnace closed");
				}
				takeResult(mc, player, menu);
				ItemStack inSlot = menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).getItem();
				if (!inSlot.isEmpty() && !inSlot.is(input)) {
					// something else was being smelted: take it back out first
					Inventories.click(mc, player, AbstractFurnaceMenu.INGREDIENT_SLOT, 0, ContainerInput.QUICK_MOVE);
				}
				int already = inSlot.is(input) ? inSlot.getCount() : 0;
				int wanted = Math.min(action.count() - already, Inventories.count(player, input));
				loaded = already + put(mc, player, menu, AbstractFurnaceMenu.INGREDIENT_SLOT, input, Math.max(0, wanted));
				if (loaded == 0) {
					return finish(player, "could not put " + Inventories.id(input) + " in the furnace");
				}
				if (!addFuel(mc, player, menu, fuelNeeded(loaded, menu))) {
					return finish(player, "no fuel: carry coal, charcoal, logs, planks or the like");
				}
				if (!action.waitForResult()) {
					JsonObject data = data(player);
					player.closeContainer();
					int seconds = loaded * (fast ? ITEM_TICKS / 2 : ITEM_TICKS) / 20;
					return ActionResult.ok(action.type(), "loaded " + loaded + " " + Inventories.id(input) + " into the "
						+ BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(furnace).getBlock()).getPath() + " at " + furnace.toShortString()
						+ "; done in about " + seconds + " s of game time (call smelt again, or open it, to take the results)", data);
				}
				lastProgress = 0;
				next(Phase.WAIT);
			}
			case WAIT -> {
				if (!(player.containerMenu instanceof AbstractFurnaceMenu menu)) {
					return finish(player, "the furnace closed");
				}
				takeResult(mc, player, menu);
				ItemStack inSlot = menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).getItem();
				boolean outputEmpty = menu.getSlot(AbstractFurnaceMenu.RESULT_SLOT).getItem().isEmpty();
				if (!inSlot.is(input) && outputEmpty) {
					return finish(player, null);
				}
				float burn = menu.getBurnProgress();
				if (burn != lastBurn || !outputEmpty) {
					lastBurn = burn;
					lastProgress = phaseTicks;
				}
				if (!menu.isLit() && menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).getItem().isEmpty() && inSlot.is(input)) {
					// burnt out with items left: one more piece of fuel
					if (!addFuel(mc, player, menu, 1)) {
						return finish(player, "ran out of fuel");
					}
					lastProgress = phaseTicks;
				}
				if (phaseTicks - lastProgress > STALL_TICKS) {
					if (inSlot.is(input)) {
						// it will not smelt: take the items back rather than leave them stuck in there
						Inventories.click(mc, player, AbstractFurnaceMenu.INGREDIENT_SLOT, 0, ContainerInput.QUICK_MOVE);
					}
					return finish(player, taken == 0 ? "the " + BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(furnace).getBlock()).getPath()
						+ " does not smelt " + Inventories.id(input) : "smelting stopped");
				}
			}
		}
		return null;
	}

	private void startApproach(Minecraft mc, LocalPlayer player) {
		BlockState state = mc.level.getBlockState(furnace);
		fast = state.is(Blocks.SMOKER) || state.is(Blocks.BLAST_FURNACE);
		if (before == null) {
			before = InventorySnapshot.of(player);
		}
		reach = new Reach(runner, furnace);
		next(Phase.APPROACH);
	}

	/** A free spot with solid ground next to the player (not where it stands), to put a furnace down; null if none. */
	private static BlockPos furnaceSpot(Minecraft mc, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		for (int radius = 1; radius <= 2; radius++) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					for (int dy = 0; dy >= -1; dy--) {
						BlockPos pos = feet.offset(dx, dy, dz);
						if ((dx == 0 && dz == 0) || player.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(pos))) {
							continue;
						}
						if (mc.level.getBlockState(pos).canBeReplaced() && mc.level.getBlockState(pos).getFluidState().isEmpty()
							&& !mc.level.getBlockState(pos.below()).canBeReplaced()) {
							return pos;
						}
					}
				}
			}
		}
		return null;
	}

	/** After smelting with a furnace it put down itself: break it (with a pickaxe, or it drops nothing) and pick it up. */
	private ActionResult afterwards(Minecraft mc, LocalPlayer player, ActionResult result) {
		if (placedFurnace == null || !action.waitForResult() || !(mc.level.getBlockState(placedFurnace).getBlock() instanceof AbstractFurnaceBlock)) {
			return result;
		}
		BlockState state = mc.level.getBlockState(placedFurnace);
		if (Inventories.bestTool(player, state) < 0 || !player.getInventory().getItem(Inventories.bestTool(player, state)).isCorrectToolForDrops(state)) {
			return result;
		}
		outcome = result;
		Inventories.closeContainer(player);
		next(Phase.RETRIEVE);
		return null;
	}

	private ActionResult tickRetrieve(Minecraft mc, LocalPlayer player) {
		BlockState state = mc.level.getBlockState(placedFurnace);
		if (state.isAir() || phaseTicks > RETRIEVE_LIMIT_TICKS) {
			if (digStarted) {
				mc.gameMode.stopDestroyBlock();
			}
			next(Phase.COLLECT);
			return null;
		}
		Vec3 center = Vec3.atCenterOf(placedFurnace);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (!digStarted) {
			Inventories.holdInMainHand(mc, player, Inventories.bestTool(player, state));
			mc.gameMode.startDestroyBlock(placedFurnace, face);
			digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(placedFurnace, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		return null;
	}

	private ActionResult tickCollect(Minecraft mc, LocalPlayer player) {
		ItemEntity drop = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(placedFurnace).inflate(6), ItemEntity::isAlive)) {
			if (FURNACE_ITEMS.contains(item.getItem().getItem()) && (drop == null || item.distanceToSqr(player) < drop.distanceToSqr(player))) {
				drop = item;
			}
		}
		if (drop == null || phaseTicks > 100) {
			ActionRunner.releaseMovement(mc);
			if (outcome.data() != null) {
				JsonObject data = outcome.data();
				data.addProperty("furnacePlacedAndTakenBack", drop == null);
			}
			return outcome;
		}
		ActionRunner.walkToward(mc, player, drop.position(), 0.2);
		return null;
	}

	/** Shift-clicks finished items out of the result slot. */
	private void takeResult(Minecraft mc, LocalPlayer player, AbstractFurnaceMenu menu) {
		ItemStack result = menu.getSlot(AbstractFurnaceMenu.RESULT_SLOT).getItem();
		if (result.isEmpty()) {
			return;
		}
		if (phase == Phase.WAIT || resultItem == null) {
			resultItem = result.getItem();
		}
		if (phase == Phase.WAIT) {
			taken += result.getCount();
		}
		Inventories.click(mc, player, AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE);
	}

	/** Puts up to {@code count} of an item into a furnace slot: pick up a stack, right-click one at a time, put the rest back. */
	private static int put(Minecraft mc, LocalPlayer player, AbstractFurnaceMenu menu, int slot, Item item, int count) {
		int moved = 0;
		while (moved < count) {
			int index = Inventories.find(player, stack -> stack.is(item));
			if (index < 0) {
				break;
			}
			int from = Inventories.menuSlot(menu, player, index);
			Inventories.click(mc, player, from, 0, ContainerInput.PICKUP);
			int before = menu.getSlot(slot).getItem().getCount();
			while (moved < count && !menu.getCarried().isEmpty()) {
				Inventories.click(mc, player, slot, 1, ContainerInput.PICKUP);
				int now = menu.getSlot(slot).getItem().getCount();
				if (now == before) {
					break;
				}
				before = now;
				moved++;
			}
			if (!menu.getCarried().isEmpty()) {
				Inventories.click(mc, player, from, 0, ContainerInput.PICKUP);
				if (moved < count) {
					break;
				}
			}
		}
		return moved;
	}

	/** Pieces of fuel to smelt {@code items}, counting fuel already in the furnace. */
	private int fuelNeeded(int items, AbstractFurnaceMenu menu) {
		Item chosen = fuel != null ? fuel : menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).getItem().getItem();
		int ticks = items * (fast ? ITEM_TICKS / 2 : ITEM_TICKS);
		int perPiece = BURN.getOrDefault(chosen, burnByName(chosen));
		int pieces = (ticks + perPiece - 1) / perPiece;
		ItemStack inFuel = menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).getItem();
		return Math.max(menu.isLit() ? 0 : 1, pieces - (inFuel.isEmpty() ? 0 : inFuel.getCount()));
	}

	private static int burnByName(Item item) {
		String path = BuiltInRegistries.ITEM.getKey(item).getPath();
		if (path.endsWith("_log") || path.endsWith("_wood") || path.endsWith("_stem") || path.endsWith("_planks")) {
			return 300;
		}
		return 200;
	}

	/** Adds fuel (topping up what is in the fuel slot, or the chosen/best fuel carried); false if none could be added. */
	private boolean addFuel(Minecraft mc, LocalPlayer player, AbstractFurnaceMenu menu, int pieces) {
		if (pieces <= 0) {
			return true;
		}
		ItemStack inFuel = menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).getItem();
		Item use = !inFuel.isEmpty() ? inFuel.getItem() : fuel != null ? fuel : bestFuel(player);
		if (use == null || Inventories.count(player, use) == 0) {
			return !inFuel.isEmpty() || menu.isLit();
		}
		fuel = use;
		int added = put(mc, player, menu, AbstractFurnaceMenu.FUEL_SLOT, use, pieces);
		return added > 0 || !inFuel.isEmpty();
	}

	/** The best fuel carried that is not what is being smelted: coal first, then wood, then anything that burns. */
	private Item bestFuel(LocalPlayer player) {
		for (Item item : PREFERRED) {
			if (item != input && Inventories.count(player, item) > 0) {
				return item;
			}
		}
		Item any = null;
		for (int i = 0; i < Inventories.MAIN_SIZE; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (stack.isEmpty() || stack.is(input) || !stack.has(DataComponents.COOKING_FUEL) || stack.is(Items.LAVA_BUCKET)) {
				continue;
			}
			if (burnByName(stack.getItem()) == 300) {
				return stack.getItem();
			}
			if (any == null) {
				any = stack.getItem();
			}
		}
		return any;
	}

	private ActionResult finish(LocalPlayer player, String failure) {
		JsonObject data = data(player);
		Inventories.closeContainer(player);
		String what = resultItem == null ? Inventories.id(input) : Inventories.id(resultItem);
		if (placedFurnace != null) {
			data.addProperty("placedFurnace", placedFurnace.toShortString());
		}
		if (taken == 0) {
			return afterwards(Minecraft.getInstance(), player, ActionResult.fail(action.type(), failure == null ? "nothing was smelted" : failure, data));
		}
		String message = "smelted " + taken + " " + what + (taken < action.count() ? " (of " + action.count() + ")" : "");
		return afterwards(Minecraft.getInstance(), player, ActionResult.ok(action.type(), failure == null ? message : message + "; then stopped: " + failure, data));
	}

	private JsonObject data(LocalPlayer player) {
		JsonObject data = before.diff(InventorySnapshot.of(player));
		data.addProperty("input", Inventories.id(input));
		data.addProperty("loaded", loaded);
		data.addProperty("smelted", taken);
		if (fuel != null) {
			data.addProperty("fuel", Inventories.id(fuel));
		}
		data.add("furnace", Observer.block(Minecraft.getInstance().level, furnace));
		return data;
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
		if (mc.player != null) {
			Inventories.closeContainer(mc.player);
		}
	}
}
