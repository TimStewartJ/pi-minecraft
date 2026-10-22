package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Runs one agent action at a time on the client thread, a little every tick, through the same calls the player's
 * keys and mouse make (movement keys, look direction, the game mode's block breaking). A new action supersedes the
 * running one; every key the runner pressed is released when an action ends.
 */
public final class ActionRunner {
	/** Ticks a broken block must stay air before the break counts as accepted by the server. */
	static final int CONFIRM_TICKS = 5;
	/** Stay this far inside the player's reach when walking up to a block. */
	static final double REACH_MARGIN = 0.5;

	private Running current;

	private static final class Running {
		final AgentAction action;
		final CompletableFuture<ActionResult> result;
		final int deadlineTick;
		final Vec3 start;
		int tick;
		boolean digStarted;
		int airTicks;
		String brokenBlock;

		Running(AgentAction action, CompletableFuture<ActionResult> result, Vec3 start) {
			this.action = action;
			this.result = result;
			this.deadlineTick = (int)Math.max(1, action.timeoutMs() / 50);
			this.start = start;
		}
	}

	/** Queues an action; the future completes on the client thread when it finishes. */
	public CompletableFuture<ActionResult> submit(AgentAction action) {
		CompletableFuture<ActionResult> result = new CompletableFuture<>();
		Minecraft.getInstance().execute(() -> start(Minecraft.getInstance(), action, result));
		return result;
	}

	/** The type of the running action, or null. Client thread only. */
	String currentType() {
		return current == null ? null : current.action.type();
	}

	private void start(Minecraft mc, AgentAction action, CompletableFuture<ActionResult> result) {
		if (action instanceof AgentAction.Cancel) {
			String cancelled = currentType();
			end(mc, ActionResult.fail(cancelled == null ? "cancel" : cancelled, "cancelled"));
			result.complete(ActionResult.ok("cancel", cancelled == null ? "nothing was running" : "cancelled " + cancelled, null));
			return;
		}
		if (current != null) {
			end(mc, ActionResult.fail(current.action.type(), "superseded by " + action.type()));
		}
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.gameMode == null) {
			result.complete(ActionResult.fail(action.type(), "not in a world"));
			return;
		}
		current = new Running(action, result, player.position());
	}

	void tick(Minecraft mc) {
		Running run = current;
		if (run == null) {
			return;
		}
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.gameMode == null) {
			end(mc, ActionResult.fail(run.action.type(), "left the world"));
			return;
		}
		if (++run.tick > run.deadlineTick) {
			end(mc, ActionResult.fail(run.action.type(), "timed out after " + run.action.timeoutMs() + " ms"));
			return;
		}
		switch (run.action) {
			case AgentAction.MoveTo move -> tickMove(mc, player, run, move);
			case AgentAction.DigBlock dig -> tickDig(mc, player, run, dig);
			case AgentAction.Cancel ignored -> end(mc, ActionResult.ok("cancel", "cancelled", null));
		}
	}

	private void tickMove(Minecraft mc, LocalPlayer player, Running run, AgentAction.MoveTo move) {
		Vec3 target = Vec3.atBottomCenterOf(toBlockPos(move.position()));
		if (walkToward(mc, player, target, move.range())) {
			JsonObject data = new JsonObject();
			data.add("position", vec(player.position()));
			data.addProperty("distanceMoved", player.position().distanceTo(run.start));
			end(mc, ActionResult.ok(move.type(), "arrived", data));
		}
	}

	private void tickDig(Minecraft mc, LocalPlayer player, Running run, AgentAction.DigBlock dig) {
		BlockPos pos = toBlockPos(dig.position());
		BlockState state = mc.level.getBlockState(pos);
		if (state.isAir()) {
			if (run.brokenBlock == null) {
				end(mc, ActionResult.fail(dig.type(), "there is no block at " + pos.toShortString()));
				return;
			}
			if (++run.airTicks >= CONFIRM_TICKS) {
				JsonObject data = new JsonObject();
				data.addProperty("block", run.brokenBlock);
				data.add("position", dig.position().toJson());
				data.addProperty("distanceMoved", player.position().distanceTo(run.start));
				end(mc, ActionResult.ok(dig.type(), "broke " + run.brokenBlock, data));
			}
			return;
		}
		// the server put the block back (or something replaced it): dig again
		run.airTicks = 0;
		run.brokenBlock = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();

		Vec3 center = Vec3.atCenterOf(pos);
		Vec3 eye = player.getEyePosition();
		double reach = player.blockInteractionRange() - REACH_MARGIN;
		double dy = center.y - eye.y;
		if (Math.abs(dy) > reach) {
			end(mc, ActionResult.fail(dig.type(), "block is out of vertical reach; walking cannot reach it yet"));
			return;
		}
		if (eye.distanceTo(center) > reach) {
			stopDigging(mc, run);
			walkToward(mc, player, center, Math.sqrt(reach * reach - dy * dy));
			return;
		}
		releaseMovement(mc);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = facing(eye.subtract(center));
		if (!run.digStarted) {
			mc.gameMode.startDestroyBlock(pos, face);
			run.digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(pos, face);
		}
		// as vanilla's Minecraft.continueAttack does after continueDestroyBlock
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	/** Faces and walks toward {@code target}; true (keys released) once within {@code range} blocks horizontally. */
	private static boolean walkToward(Minecraft mc, LocalPlayer player, Vec3 target, double range) {
		double dx = target.x - player.getX();
		double dz = target.z - player.getZ();
		if (dx * dx + dz * dz <= range * range) {
			releaseMovement(mc);
			return true;
		}
		float yaw = (float)(Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(0.0F);
		mc.options.keyUp.setDown(true);
		mc.options.keyJump.setDown(player.horizontalCollision && player.onGround());
		return false;
	}

	private static Direction facing(Vec3 fromBlockToEye) {
		double ax = Math.abs(fromBlockToEye.x);
		double ay = Math.abs(fromBlockToEye.y);
		double az = Math.abs(fromBlockToEye.z);
		if (ay >= ax && ay >= az) {
			return fromBlockToEye.y > 0 ? Direction.UP : Direction.DOWN;
		}
		if (ax >= az) {
			return fromBlockToEye.x > 0 ? Direction.EAST : Direction.WEST;
		}
		return fromBlockToEye.z > 0 ? Direction.SOUTH : Direction.NORTH;
	}

	private void end(Minecraft mc, ActionResult result) {
		Running run = current;
		current = null;
		releaseMovement(mc);
		if (run != null) {
			stopDigging(mc, run);
			run.result.complete(result);
		}
	}

	private static void stopDigging(Minecraft mc, Running run) {
		if (run.digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		run.digStarted = false;
	}

	private static void releaseMovement(Minecraft mc) {
		mc.options.keyUp.setDown(false);
		mc.options.keyJump.setDown(false);
	}

	private static BlockPos toBlockPos(AgentAction.IntPos pos) {
		return new BlockPos(pos.x(), pos.y(), pos.z());
	}

	static JsonObject vec(Vec3 v) {
		JsonObject json = new JsonObject();
		json.addProperty("x", v.x);
		json.addProperty("y", v.y);
		json.addProperty("z", v.z);
		return json;
	}
}
