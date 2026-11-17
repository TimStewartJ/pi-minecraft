package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * use_item: the use key with the item in hand (or the named item), aimed first at exact coordinates, a block (walking
 * into reach) or a visible entity: throwing, drinking, filling a bucket from water in front, emptying it onto the
 * block looked at, blowing a horn. {@code holdTicks} keeps the key down (drawing a bow) and then lets go. Whatever the use
 * sends flying is watched until it lands or goes out of sight ({@link Flights}). A tool aimed at a block it changes (an
 * axe at a log, a hoe at dirt) is used on that block, as the use key does.
 */
final class UseItemTask implements Task {
	private static final int SETTLE_TICKS = 6;

	private enum Phase { PREPARE, APPROACH, USE, SNEAK, HOLD, SETTLE }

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
	/** A tool aimed at a block it changes (an axe at a log): that block, as it was, and the face the use key met. */
	private BlockPos toolBlock;
	private String toolBefore;
	private Direction toolFace;
	/** The tool's click held back by the shield in the off hand, made again sneaking (null otherwise). */
	private BlockUse.SneakClick sneakClick;
	private boolean sneaked;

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
				BlockHitResult tool = pour == null && target != null ? toolTarget(mc, player, target) : null;
				if (tool != null) {
					// the use key on a block the tool in hand changes uses it on that block first, as for a player
					toolBlock = tool.getBlockPos();
					toolFace = tool.getDirection();
					toolBefore = mc.level.getBlockState(toolBlock).toString();
					result = BlockUse.use(mc, player, toolBlock, toolFace, tool.getLocation());
					if (result instanceof InteractionResult.Pass && BlockUse.shieldHoldsBack(mc.level, player, toolBlock, toolFace)) {
						sneakClick = new BlockUse.SneakClick(mc, toolBlock, toolFace, tool.getLocation());
						next(Phase.SNEAK);
						return null;
					}
					if (!(result instanceof InteractionResult.Pass)) {
						next(Phase.SETTLE);
						return null;
					}
				}
				result = mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
				if (action.holdTicks() > 0 && player.isUsingItem()) {
					mc.options.keyUse.setDown(true);
					next(Phase.HOLD);
				} else {
					next(Phase.SETTLE);
				}
			}
			case SNEAK -> {
				InteractionResult again = sneakClick.tick(mc, player);
				if (again == null) {
					return null;
				}
				result = again;
				sneakClick = null;
				sneaked = true;
				next(Phase.SETTLE);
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
				if (toolBlock != null) {
					data.add("usedOn", Observer.block(mc.level, toolBlock));
					if (sneaked) {
						data.addProperty("sneaked", true);
					}
				}
				if (refused) {
					String hint = toolBlock == null ? "" : BlockUse.toolPassed(mc.level, player, toolBlock, toolFace, sneaked);
					return ActionResult.fail(action.type(), "using " + used + " did nothing here (" + BlockUse.describe(result) + ")" + hint, data);
				}
				if (toolBlock != null && !toolBefore.equals(mc.level.getBlockState(toolBlock).toString())) {
					message += "; used on " + toolBlock.toShortString() + ", which is now " + Changes.stateString(mc.level.getBlockState(toolBlock))
						+ (sneaked ? " (sneaking for the click: with " + Inventories.id(player.getOffhandItem().getItem()) + " in the off hand a tool changes a block only so)" : "");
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

	/** Where the use key, aimed at {@code aim}, meets a block the tool in hand changes within reach (null otherwise). */
	private static BlockHitResult toolTarget(Minecraft mc, LocalPlayer player, Vec3 aim) {
		if (player.getMainHandItem().get(DataComponents.BLOCK_TRANSFORMER) == null) {
			return null;
		}
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(aim.subtract(eye).normalize().scale(player.blockInteractionRange()));
		BlockHitResult hit = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		return hit.getType() == HitResult.Type.BLOCK && BlockUse.transformsTo(mc.level, player.getMainHandItem(), hit.getBlockPos(), hit.getDirection()) != null ? hit : null;
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keyUse.setDown(false);
		if (sneakClick != null) {
			sneakClick.stop(mc);
		}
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
