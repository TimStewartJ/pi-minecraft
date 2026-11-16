package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * interact_entity and trade: walk up to a visible entity and right-click it, as a player does.
 * <ul>
 * <li>interact_entity, holding the named item first: shears on a sheep, wheat on cows to breed them, a bucket on a
 * cow for milk, a name tag, a lead. Reports what the inventory gained and used. A trade screen that opens is listed
 * and closed.</li>
 * <li>trade: open a villager's or wandering trader's trades; list them, or take one offer (by index, or the one that
 * sells {@code want}) up to {@code times} times through the trade screen (select the offer, which moves the payment
 * in, take the result), then close it.</li>
 * </ul>
 * Never interacts with players.
 */
final class InteractTask implements Task {
	private static final int SETTLE_TICKS = 6;
	private static final int OFFERS_LIMIT_TICKS = 40;
	private static final int TRADE_LIMIT_TICKS = 20;

	private enum Phase { PREPARE, APPROACH, INTERACT, SETTLE, PICKUP, OFFERS, SELECT, TAKE }

	private static final int PICKUP_LIMIT_TICKS = 100;
	private static final double DROP_RADIUS = 6;

	private final ActionRunner runner;
	private final AgentAction action;
	private final int entityId;
	private final String itemName;
	private Phase phase = Phase.PREPARE;
	private int phaseTicks;
	private Entity target;
	private String targetName;
	private boolean navStarted;
	private BlockPos navGoal;
	private InventorySnapshot before;
	private InteractionResult result;
	private boolean wasSheared;
	private Entity vehicleBefore;
	private boolean sittingBefore;
	private String nameBefore;
	private int offerIndex = -1;
	private int traded;
	private int countBeforeTake;
	private Item resultItem;
	/** Item entities lying around before the interaction: anything new afterwards is what it dropped (wool). */
	private final java.util.Set<Integer> itemsBefore = new java.util.HashSet<>();

	InteractTask(ActionRunner runner, AgentAction.InteractEntity action) {
		this(runner, action, action.entityId(), action.item());
	}

	InteractTask(ActionRunner runner, AgentAction.Trade action) {
		this(runner, action, action.entityId(), null);
	}

	private InteractTask(ActionRunner runner, AgentAction action, int entityId, String itemName) {
		this.runner = runner;
		this.action = action;
		this.entityId = entityId;
		this.itemName = itemName;
	}

	private boolean trading() {
		return action instanceof AgentAction.Trade;
	}

	/** Ticks of approaching a mob before saying it cannot be reached (it wanders, or a fence is in the way). */
	private static final int APPROACH_LIMIT_TICKS = 400;

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		if (phase.ordinal() <= Phase.INTERACT.ordinal()) {
			target = mc.level.getEntity(entityId);
			if (target == null || !target.isAlive()) {
				return ActionResult.fail(action.type(), "no entity with id " + entityId + " is visible");
			}
		}
		switch (phase) {
			case PREPARE -> {
				if (target instanceof Player) {
					return ActionResult.fail(action.type(), "interacting with players is not supported");
				}
				targetName = EntityType.getKey(target.getType()).toString();
				if (itemName != null) {
					Optional<Item> item = Inventories.resolveItem(itemName);
					if (item.isEmpty()) {
						return ActionResult.fail(action.type(), "unknown item " + itemName);
					}
					if (!Inventories.holdInMainHand(mc, player, item.get())) {
						return ActionResult.fail(action.type(), "no " + Inventories.id(item.get()) + " in the inventory");
					}
				} else if (trading()) {
					// an empty hand: a held item could be used on the trader instead (a name tag, say)
					Inventories.selectEmptyHotbarSlot(player);
				}
				next(Phase.APPROACH);
			}
			case APPROACH -> {
				double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));
				if (distance <= player.entityInteractionRange() - 0.3) {
					stopNav();
					ActionRunner.releaseMovement(mc);
					next(Phase.INTERACT);
					return null;
				}
				if (phaseTicks > APPROACH_LIMIT_TICKS) {
					stopNav();
					ActionRunner.releaseMovement(mc);
					return ActionResult.fail(action.type(), "could not get within reach of the " + targetName.replace("minecraft:", "") + ": it stays "
						+ Math.round(distance * 10) / 10.0 + " blocks away (reach " + Math.round((player.entityInteractionRange() - 0.3) * 10) / 10.0 + ")");
				}
				Navigator nav = runner.navigator();
				if (nav == null) {
					ActionRunner.walkToward(mc, player, target.position(), 1.5);
				} else if (!navStarted || navGoal.distSqr(target.blockPosition()) > 4) {
					navStarted = true;
					navGoal = target.blockPosition();
					// near enough to reach, as a player reaches over a fence; not into the pen
					nav.goTo(navGoal, 2);
				} else if (nav.poll().phase() != Navigator.Phase.RUNNING) {
					// as near as walking gets: step straight at it (a fence stops the step) and wait for it to come in reach
					ActionRunner.walkToward(mc, player, target.position(), 0.8);
				}
			}
			case INTERACT -> {
				Vec3 center = target.getBoundingBox().getCenter();
				player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
				Inventories.closeContainer(player);
				before = InventorySnapshot.of(player);
				wasSheared = target instanceof Sheep sheep && sheep.isSheared();
				vehicleBefore = player.getVehicle();
				sittingBefore = target instanceof TamableAnimal pet && pet.isOrderedToSit();
				nameBefore = target.getCustomName() == null ? null : target.getCustomName().getString();
				for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, target.getBoundingBox().inflate(DROP_RADIUS), ItemEntity::isAlive)) {
					itemsBefore.add(item.getId());
				}
				result = mc.gameMode.interact(player, target, new EntityHitResult(target, center), InteractionHand.MAIN_HAND);
				player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
				next(trading() ? Phase.OFFERS : Phase.SETTLE);
			}
			case SETTLE -> {
				if (phaseTicks < SETTLE_TICKS) {
					return null;
				}
				if (newDrop(mc, player) != null) {
					next(Phase.PICKUP);
					return null;
				}
				return interacted(player);
			}
			case PICKUP -> {
				ItemEntity drop = newDrop(mc, player);
				if (drop == null || phaseTicks > PICKUP_LIMIT_TICKS) {
					ActionRunner.releaseMovement(mc);
					return interacted(player);
				}
				ActionRunner.walkToward(mc, player, drop.position(), 0.2);
			}
			case OFFERS -> {
				if (!(player.containerMenu instanceof MerchantMenu merchant) || merchant.getOffers().isEmpty()) {
					if (phaseTicks > OFFERS_LIMIT_TICKS) {
						Inventories.closeContainer(player);
						return ActionResult.fail(action.type(), "the " + targetName.replace("minecraft:", "") + " did not open a trade screen" + whyNoTrades(target));
					}
					return null;
				}
				AgentAction.Trade trade = (AgentAction.Trade)action;
				MerchantOffers offers = merchant.getOffers();
				if (trade.offer() == null && trade.want() == null) {
					JsonObject data = new JsonObject();
					data.add("offers", offers(offers));
					player.closeContainer();
					return ActionResult.ok(action.type(), "the " + targetName.replace("minecraft:", "") + " offers " + offers.size() + " trades", data);
				}
				offerIndex = trade.offer() != null ? trade.offer() : findOffer(offers, trade.want());
				if (offerIndex < 0 || offerIndex >= offers.size()) {
					JsonObject data = new JsonObject();
					data.add("offers", offers(offers));
					player.closeContainer();
					return ActionResult.fail(action.type(), trade.offer() != null ? "there is no offer " + trade.offer() : "no offer sells " + trade.want(), data);
				}
				resultItem = offers.get(offerIndex).getResult().getItem();
				next(Phase.SELECT);
			}
			case SELECT -> {
				if (!(player.containerMenu instanceof MerchantMenu merchant)) {
					return finishTrade(player, "the trade screen closed");
				}
				AgentAction.Trade trade = (AgentAction.Trade)action;
				if (traded >= trade.times()) {
					return finishTrade(player, null);
				}
				MerchantOffer offer = merchant.getOffers().get(offerIndex);
				if (offer.isOutOfStock()) {
					return finishTrade(player, "the trader is out of stock for this offer");
				}
				if (!affordable(player, merchant, offer)) {
					return finishTrade(player, "not enough to pay: it costs " + cost(offer));
				}
				// as clicking the offer in the trade screen does: the payment moves into the slots
				merchant.setSelectionHint(offerIndex);
				merchant.tryMoveItems(offerIndex);
				mc.getConnection().send(new ServerboundSelectTradePacket(offerIndex));
				next(Phase.TAKE);
			}
			case TAKE -> {
				if (!(player.containerMenu instanceof MerchantMenu merchant)) {
					return finishTrade(player, "the trade screen closed");
				}
				ItemStack offered = merchant.getSlot(2).getItem();
				if (offered.isEmpty()) {
					return phaseTicks > TRADE_LIMIT_TICKS ? finishTrade(player, "the trade did not go through") : null;
				}
				// take one trade's worth onto the cursor, then put it in the inventory
				countBeforeTake = Inventories.count(player, resultItem);
				Inventories.click(mc, player, 2, 0, ContainerInput.PICKUP);
				int to = freeSlotFor(merchant, player, merchant.getCarried());
				if (to >= 0) {
					Inventories.click(mc, player, to, 0, ContainerInput.PICKUP);
				}
				traded++;
				next(Phase.SELECT);
			}
		}
		return null;
	}

	/**
	 * Why a trader did not open its trades, as a player sees it on the villager (village-bread 2026-11-16: 4 villagers in a
	 * row answered only "not a trader, or busy").
	 */
	private static String whyNoTrades(net.minecraft.world.entity.Entity target) {
		if (target instanceof net.minecraft.world.entity.LivingEntity living && living.isBaby()) {
			return ": it is a child, and children do not trade";
		}
		if (target instanceof net.minecraft.world.entity.npc.villager.Villager villager) {
			String profession = Observer.profession(villager);
			if (profession.equals("none")) {
				return ": it has no profession (an unemployed villager trades only once it has taken a job site block)";
			}
			if (profession.equals("nitwit")) {
				return ": it is a nitwit, and nitwits never trade";
			}
			if (villager.isSleeping()) {
				return ": it is asleep";
			}
			return " (a " + profession + "; it may be trading with someone else)";
		}
		return " (not a trader, or busy)";
	}

	/** The answer for interact_entity: what changed, and whether anything happened at all. */
	private ActionResult interacted(LocalPlayer player) {
		JsonObject data = before.diff(InventorySnapshot.of(player));
		data.addProperty("entity", targetName);
		data.addProperty("entityId", entityId);
		data.addProperty("result", BlockUse.describe(result));
		if (target instanceof Sheep sheep) {
			data.addProperty("sheared", sheep.isSheared());
		}
		String message = "interacted with the " + targetName.replace("minecraft:", "") + ": " + InventorySnapshot.describe(data);
		if (player.containerMenu instanceof MerchantMenu merchant) {
			data.add("offers", offers(merchant.getOffers()));
			player.closeContainer();
			message += "; it has " + merchant.getOffers().size() + " trades (use minecraft_trade to trade)";
		} else if (player.containerMenu != player.inventoryMenu) {
			player.closeContainer();
			message += "; it opened a screen, which was closed again";
		}
		if (player.getVehicle() != vehicleBefore) {
			data.addProperty("riding", player.getVehicle() == null ? "nothing" : EntityType.getKey(player.getVehicle().getType()).toString());
			message += player.getVehicle() == null ? "; got off" : "; now riding it";
		}
		boolean sitting = target instanceof TamableAnimal pet && pet.isOrderedToSit();
		if (sitting != sittingBefore) {
			data.addProperty("sitting", sitting);
		}
		String name = target.getCustomName() == null ? null : target.getCustomName().getString();
		// the client predicts success for most clicks on a mob, so judge by what visibly changed
		boolean changed = !data.getAsJsonObject("gained").isEmpty() || !data.getAsJsonObject("used").isEmpty() || data.has("offers")
			|| (target instanceof Sheep sheep && sheep.isSheared() != wasSheared) || player.getVehicle() != vehicleBefore || sitting != sittingBefore
			|| !java.util.Objects.equals(name, nameBefore) || message.contains("opened a screen");
		if (!changed) {
			return ActionResult.fail(action.type(), "nothing happened when interacting with the " + targetName.replace("minecraft:", "")
				+ (player.getMainHandItem().isEmpty() ? " (empty hand)" : " holding " + Inventories.id(player.getMainHandItem().getItem())), data);
		}
		return ActionResult.ok(action.type(), message, data);
	}

	/** The nearest item entity that appeared near the target since the interaction, or null. */
	private ItemEntity newDrop(Minecraft mc, LocalPlayer player) {
		ItemEntity best = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, target.getBoundingBox().inflate(DROP_RADIUS), ItemEntity::isAlive)) {
			if (!itemsBefore.contains(item.getId()) && (best == null || item.distanceToSqr(player) < best.distanceToSqr(player))) {
				best = item;
			}
		}
		return best;
	}

	private ActionResult finishTrade(LocalPlayer player, String failure) {
		JsonObject data = before.diff(InventorySnapshot.of(player));
		data.addProperty("trades", traded);
		data.addProperty("entity", targetName);
		Inventories.closeContainer(player);
		String what = InventorySnapshot.describe(data);
		if (traded == 0) {
			return ActionResult.fail(action.type(), failure == null ? "no trade made" : failure, data);
		}
		return ActionResult.ok(action.type(), "traded " + traded + " time" + (traded == 1 ? "" : "s") + ": " + what + (failure == null ? "" : "; then stopped: " + failure), data);
	}

	/** A player-inventory slot of the open menu that takes the carried stack (matching with room, else empty); -1 if none. */
	private static int freeSlotFor(MerchantMenu menu, LocalPlayer player, ItemStack carried) {
		int empty = -1;
		for (int i = 0; i < menu.slots.size(); i++) {
			var slot = menu.slots.get(i);
			if (slot.container != player.getInventory()) {
				continue;
			}
			ItemStack stack = slot.getItem();
			if (stack.isEmpty()) {
				if (empty < 0) {
					empty = i;
				}
			} else if (ItemStack.isSameItemSameComponents(stack, carried) && stack.getCount() + carried.getCount() <= stack.getMaxStackSize()) {
				return i;
			}
		}
		return empty;
	}

	/** Whether the inventory plus what is already in the payment slots covers the offer's cost. */
	private static boolean affordable(LocalPlayer player, MerchantMenu menu, MerchantOffer offer) {
		ItemStack a = offer.getCostA();
		ItemStack b = offer.getCostB();
		int haveA = Inventories.count(player, a.getItem()) + countIn(menu, 0, a) + countIn(menu, 1, a);
		if (haveA < a.getCount()) {
			return false;
		}
		if (b.isEmpty()) {
			return true;
		}
		int haveB = Inventories.count(player, b.getItem()) + countIn(menu, 0, b) + countIn(menu, 1, b) - (a.is(b.getItem()) ? a.getCount() : 0);
		return haveB >= b.getCount();
	}

	private static int countIn(MerchantMenu menu, int slot, ItemStack like) {
		ItemStack stack = menu.getSlot(slot).getItem();
		return stack.is(like.getItem()) ? stack.getCount() : 0;
	}

	private static int findOffer(MerchantOffers offers, String want) {
		Optional<Item> item = Inventories.resolveItem(want);
		for (int i = 0; item.isPresent() && i < offers.size(); i++) {
			if (offers.get(i).getResult().is(item.get())) {
				return i;
			}
		}
		return -1;
	}

	private static String cost(MerchantOffer offer) {
		String a = offer.getCostA().getCount() + " " + Inventories.id(offer.getCostA().getItem());
		return offer.getCostB().isEmpty() ? a : a + " and " + offer.getCostB().getCount() + " " + Inventories.id(offer.getCostB().getItem());
	}

	static JsonArray offers(MerchantOffers offers) {
		JsonArray list = new JsonArray();
		for (int i = 0; i < offers.size(); i++) {
			MerchantOffer offer = offers.get(i);
			JsonObject json = new JsonObject();
			json.addProperty("offer", i);
			json.addProperty("costs", cost(offer));
			json.addProperty("gives", offer.getResult().getCount() + " " + Inventories.id(offer.getResult().getItem()));
			json.addProperty("outOfStock", offer.isOutOfStock());
			list.add(json);
		}
		return list;
	}

	private void stopNav() {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		stopNav();
		ActionRunner.releaseMovement(mc);
		if (mc.player != null) {
			Inventories.closeContainer(mc.player);
		}
	}
}
