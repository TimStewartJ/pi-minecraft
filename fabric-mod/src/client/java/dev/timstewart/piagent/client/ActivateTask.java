package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionResult;

/**
 * activate_block: walk into reach and right-click the block (doors, levers, buttons, beds...). If that opens a
 * container screen it is closed again: moving items is what the container actions are for.
 */
final class ActivateTask implements Task {
	private static final int SETTLE_TICKS = 4;

	private final AgentAction.ActivateBlock action;
	private final BlockPos target;
	private final Reach reach;
	private InteractionResult result;
	private String before;
	private int settleTicks;

	ActivateTask(ActionRunner runner, AgentAction.ActivateBlock action) {
		this.action = action;
		this.target = new BlockPos(action.position().x(), action.position().y(), action.position().z());
		this.reach = new Reach(runner, target);
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (result == null) {
			if (mc.level.getBlockState(target).isAir()) {
				return ActionResult.fail(action.type(), "there is no block at " + target.toShortString());
			}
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
					before = mc.level.getBlockState(target).toString();
					result = BlockUse.use(mc, player, target, BlockUse.faceToward(player, target));
					return null;
				}
			}
		}
		if (++settleTicks < SETTLE_TICKS) {
			return null;
		}
		JsonObject data = new JsonObject();
		data.add("activated", Observer.block(mc.level, target));
		data.addProperty("result", BlockUse.describe(result));
		data.addProperty("stateChanged", !before.equals(mc.level.getBlockState(target).toString()));
		String message = "used " + BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(target).getBlock());
		if (player.containerMenu != player.inventoryMenu) {
			data.addProperty("openedMenu", String.valueOf(BuiltInRegistries.MENU.getKey(player.containerMenu.getType())));
			player.closeContainer();
			message += " (it opened a container screen, which was closed again; use the container tools to move items)";
		}
		return ActionResult.ok(action.type(), message, data);
	}

	@Override
	public void stop(Minecraft mc) {
		reach.stop(mc);
	}
}
