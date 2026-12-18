package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/** One supported step with player input only. No route, nearest-spot fallback or edge-guard override. */
final class DirectStep implements Task {
	private final BlockPos target;
	private final BlockPos from;
	private final Vec3 start;
	private int ticks;

	DirectStep(LocalPlayer player, BlockPos target) {
		this.from = player.blockPosition();
		this.start = player.position();
		this.target = target;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		int across = Math.abs(target.getX() - from.getX()) + Math.abs(target.getZ() - from.getZ());
		int rise = target.getY() - from.getY();
		if (across > 1 || Math.abs(rise) > across) {
			return stopped(player, "needs one cardinal neighbor, level or one up/down, or the same spot");
		}
		if (++ticks == 1 && (!player.onGround() || player.isPassenger() || player.getAbilities().flying)) {
			return stopped(player, "not standing on the ground");
		}
		BlockPos here = player.blockPosition();
		if ((!here.atY(from.getY()).equals(from) && !here.atY(target.getY()).equals(target))
			|| player.getY() < Math.min(from.getY(), target.getY()) - 0.01
			|| player.getY() > Math.max(from.getY(), target.getY()) + 0.5) {
			return stopped(player, "displaced from the step");
		}
		if (!supported(mc.level, from) || !supported(mc.level, target)
			|| !target.equals(WayAhead.step(mc.level, from, target.atY(from.getY())))) {
			return stopped(player, "needs full footing and clear space over the step" + WayAhead.goalSpot(mc.level, target));
		}
		if (ticks > 40) {
			return stopped(player, "could not settle on the step");
		}
		Vec3 goal = Vec3.atBottomCenterOf(target);
		player.setSprinting(false);
		if (ActionRunner.walkToward(mc, player, goal, 0.18)) {
			if (player.onGround() && here.equals(target) && Math.abs(player.getY() - target.getY()) < 0.01
				&& player.getDeltaMovement().horizontalDistance() < 0.04) {
				JsonObject data = new JsonObject();
				data.add("position", ActionRunner.vec(player.position()));
				data.addProperty("distanceMoved", player.position().distanceTo(start));
				return ActionResult.ok("move_to", "arrived (direct step)", data);
			}
		} else {
			// Never hop a guardrail or sprint past a narrow landing.
			if (rise != 1 || !here.equals(from)) mc.options.keyJump.setDown(false);
			mc.options.keyShift.setDown(rise >= 0 || here.equals(target));
		}
		return null;
	}

	private static boolean supported(ClientLevel level, BlockPos feet) {
		BlockPos floor = feet.below();
		return Loaded.at(level, feet) && level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)
			&& WayAhead.standable(level, feet);
	}

	private ActionResult stopped(LocalPlayer player, String why) {
		JsonObject data = new JsonObject();
		data.add("position", ActionRunner.vec(player.position()));
		return ActionResult.fail("move_to", "direct step to " + target.toShortString() + " stopped at " + player.blockPosition().toShortString() + ": " + why, data);
	}

	@Override
	public void stop(Minecraft mc) {
		mc.options.keyShift.setDown(false);
		ActionRunner.releaseMovement(mc);
	}
}
