package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * eat: hold the food and keep the use key down until it is eaten. The player looks straight up first so the use key
 * cannot click a block (a door or chest) if vanilla repeats it.
 */
final class EatTask implements Task {
	private static final int START_LIMIT_TICKS = 10;
	private static final int SETTLE_TICKS = 3;

	private final AgentAction.Eat action;
	private Item food;
	private int foodBefore;
	private int countBefore;
	private int ticks;
	private boolean started;
	private int finishedTicks = -1;

	EatTask(AgentAction.Eat action) {
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		ticks++;
		if (food == null) {
			int index;
			if (action.item() != null) {
				Optional<Item> resolved = Inventories.resolveItem(action.item());
				if (resolved.isEmpty()) {
					return ActionResult.fail(action.type(), "unknown item " + action.item());
				}
				index = Inventories.find(player, stack -> stack.is(resolved.get()));
				if (index < 0) {
					return ActionResult.fail(action.type(), "no " + Inventories.id(resolved.get()) + " in the inventory");
				}
			} else {
				index = Inventories.bestFood(player);
				if (index < 0) {
					return ActionResult.fail(action.type(), "no food in the inventory");
				}
			}
			ItemStack stack = player.getInventory().getItem(index);
			FoodProperties properties = stack.get(DataComponents.FOOD);
			if (properties == null) {
				return ActionResult.fail(action.type(), Inventories.id(stack.getItem()) + " is not food");
			}
			if (!player.canEat(properties.canAlwaysEat())) {
				return ActionResult.fail(action.type(), "not hungry (food " + player.getFoodData().getFoodLevel() + "/20)");
			}
			food = stack.getItem();
			foodBefore = player.getFoodData().getFoodLevel();
			countBefore = Inventories.count(player, food);
			Inventories.holdInMainHand(mc, player, index);
			player.setXRot(-90.0F);
			return null;
		}
		if (!started) {
			if (player.isUsingItem()) {
				started = true;
			} else if (ticks == 2) {
				mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
				mc.options.keyUse.setDown(true);
			} else if (ticks > START_LIMIT_TICKS) {
				return ActionResult.fail(action.type(), "could not start eating " + Inventories.id(food));
			}
			return null;
		}
		if (finishedTicks < 0) {
			// done once the food is gone from the inventory (the server's word) or the use ended; vanilla's held use key
			// may already have started a second bite, which is cancelled long before it would eat anything
			if (Inventories.count(player, food) < countBefore || !player.isUsingItem()) {
				mc.options.keyUse.setDown(false);
				if (player.isUsingItem()) {
					mc.gameMode.releaseUsingItem(player);
				}
				finishedTicks = 0;
			}
			return null;
		}
		if (++finishedTicks < SETTLE_TICKS) {
			return null;
		}
		boolean ate = Inventories.count(player, food) < countBefore;
		JsonObject data = new JsonObject();
		data.addProperty("item", Inventories.id(food));
		data.addProperty("foodBefore", foodBefore);
		data.addProperty("food", player.getFoodData().getFoodLevel());
		data.addProperty("health", player.getHealth());
		return ate
			? ActionResult.ok(action.type(), "ate " + Inventories.id(food), data)
			: ActionResult.fail(action.type(), "eating " + Inventories.id(food) + " was interrupted");
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keyUse.setDown(false);
		if (mc.player != null && mc.player.isUsingItem() && mc.gameMode != null) {
			mc.gameMode.releaseUsingItem(mc.player);
		}
	}
}
