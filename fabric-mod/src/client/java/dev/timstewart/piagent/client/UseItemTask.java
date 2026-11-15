package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.Vec3;

/**
 * use_item: the use key with the item in hand (or the named item), aimed first at exact coordinates, a block (walking
 * into reach) or a visible entity: throwing, drinking, filling a bucket from water in front, emptying it onto the
 * block looked at, blowing a horn. {@code holdTicks} keeps the key down (drawing a bow) and then lets go. Whatever the use
 * sends flying is watched until it lands or goes out of sight ({@link Flights}).
 */
final class UseItemTask implements Task {
	private static final int SETTLE_TICKS = 6;

	private enum Phase { PREPARE, APPROACH, USE, HOLD, SETTLE }

	private final AgentAction.UseItem action;
	private final ActionRunner runner;
	private final Reach reach;
	private final BlockPos block;
	/** Emptying a bucket of water or lava onto the block (null otherwise): where to stand so its spread does not reach the body. */
	private Pour pour;
	private Item pourBucket;
	private Phase phase = Phase.PREPARE;
	private int phaseTicks;
	private InventorySnapshot before;
	private InteractionResult result;
	private String used;
	/** Ends the watch on what flew in time for the result, well before the action's own time limit. */
	private final long watchDeadlineMs;
	private Flights flights;
	private boolean flightsDone;

	UseItemTask(ActionRunner runner, AgentAction.UseItem action) {
		this.runner = runner;
		this.action = action;
		this.block = action.block() == null ? null : new BlockPos(action.block().x(), action.block().y(), action.block().z());
		this.reach = block == null ? null : new Reach(runner, block);
		this.watchDeadlineMs = System.currentTimeMillis() + Math.max(0, action.timeoutMs() - 2_000);
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		switch (phase) {
			case PREPARE -> {
				if (action.item() != null) {
					Optional<Item> item = Inventories.resolveItem(action.item());
					if (item.isEmpty()) {
						return ActionResult.fail(action.type(), "unknown item " + action.item());
					}
					if (!Inventories.holdInMainHand(mc, player, item.get())) {
						return ActionResult.fail(action.type(), "no " + Inventories.id(item.get()) + " in the inventory");
					}
				}
				if (player.getMainHandItem().isEmpty()) {
					return ActionResult.fail(action.type(), "nothing in hand to use; name the item");
				}
				used = Inventories.id(player.getMainHandItem().getItem());
				if (block != null && action.lookAt() == null) {
					pour = Pour.of(mc.level, player, block, null);
					pourBucket = player.getMainHandItem().getItem();
				}
				next(reach == null ? Phase.USE : Phase.APPROACH);
			}
			case APPROACH -> {
				if (pour != null && !pour.placeBody(mc, player, runner)) {
					return null;
				}
				if (pour != null && pour.failure() != null) {
					return ActionResult.fail(action.type(), pour.failure(), pour.refusalData());
				}
				switch (reach.tick(mc, player)) {
					case RUNNING -> {
						return null;
					}
					case FAILED -> {
						return ActionResult.fail(action.type(), reach.failure());
					}
					case IN_REACH -> next(Phase.USE);
				}
			}
			case USE -> {
				Vec3 target = target(mc);
				if (target == null && action.entityId() != null) {
					return ActionResult.fail(action.type(), "no entity with id " + action.entityId() + " is visible");
				}
				if (pour != null) {
					// a bucket empties where its ray from the eyes goes: the aim from where the body is now, or not at all
					target = pour.aimAtClick(mc.level, player);
					if (pour.failure() != null) {
						return ActionResult.fail(action.type(), pour.failure(), pour.refusalData());
					}
					if (target == null) {
						next(Phase.APPROACH);
						return null;
					}
				}
				if (target != null) {
					player.lookAt(EntityAnchorArgument.Anchor.EYES, target);
				}
				before = InventorySnapshot.of(player);
				if (pour != null) {
					pour.beforeClick(mc.level, player);
				}
				flights = Flights.watch(mc.level, player, watchDeadlineMs);
				result = mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
				if (action.holdTicks() > 0 && player.isUsingItem()) {
					mc.options.keyUse.setDown(true);
					next(Phase.HOLD);
				} else {
					next(Phase.SETTLE);
				}
			}
			case HOLD -> {
				Vec3 target = target(mc);
				if (target != null) {
					player.lookAt(EntityAnchorArgument.Anchor.EYES, target);
				}
				if (phaseTicks >= action.holdTicks() || !player.isUsingItem()) {
					mc.options.keyUse.setDown(false);
					if (player.isUsingItem()) {
						mc.gameMode.releaseUsingItem(player);
					}
					flights.launched(player);
					next(Phase.SETTLE);
				}
			}
			case SETTLE -> {
				boolean refused = result instanceof InteractionResult.Fail || result instanceof InteractionResult.Pass;
				if (!refused && !flightsDone) {
					flightsDone = flights.tick(mc.level, player);
				}
				if (phaseTicks < SETTLE_TICKS || (!refused && !flightsDone)) {
					return null;
				}
				JsonObject data = before.diff(InventorySnapshot.of(player));
				data.addProperty("item", used);
				data.addProperty("result", BlockUse.describe(result));
				data.addProperty("nowHolding", player.getMainHandItem().isEmpty() ? "nothing" : Inventories.id(player.getMainHandItem().getItem()));
				String message = "used " + used + ": " + InventorySnapshot.describe(data);
				if (refused) {
					return ActionResult.fail(action.type(), "using " + used + " did nothing here (" + BlockUse.describe(result) + ")", data);
				}
				if (pour != null && !player.getMainHandItem().is(pourBucket)) {
					message += "; " + pour.report(mc.level, player, data);
				}
				if (flights.any()) {
					data.add("flew", flights.json());
					message += "; " + flights.describe();
				}
				return ActionResult.ok(action.type(), message, data);
			}
		}
		return null;
	}

	private Vec3 target(Minecraft mc) {
		if (action.lookAt() != null) {
			return new Vec3(action.lookAt().x(), action.lookAt().y(), action.lookAt().z());
		}
		if (block != null) {
			return BlockUse.faceCenter(block, pour != null ? pour.face : BlockUse.visibleFace(mc.level, mc.player, block));
		}
		if (action.entityId() != null) {
			Entity entity = mc.level.getEntity(action.entityId());
			return entity == null ? null : entity.getBoundingBox().getCenter();
		}
		return null;
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keyUse.setDown(false);
		if (mc.player != null && mc.player.isUsingItem() && mc.gameMode != null) {
			mc.gameMode.releaseUsingItem(mc.player);
		}
		if (reach != null) {
			reach.stop(mc);
		}
		if (pour != null) {
			pour.stop(mc, runner);
		}
	}
}
