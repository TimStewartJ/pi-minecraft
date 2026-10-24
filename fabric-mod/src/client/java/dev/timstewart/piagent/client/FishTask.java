package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import dev.timstewart.piagent.client.mixin.FishingHookAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Mth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * fish: a fishing rod at the nearest open water in view (within 12 blocks): cast, wait for a bite (the bobber dips:
 * the server tells the client), reel in, let the catch fly over and be picked up; {@code count} times. A cast that
 * misses the water is reeled in and tried again.
 */
final class FishTask implements Task {
	private static final int WATER_RADIUS = 12;
	private static final int LAND_TICKS = 60;
	/** Game ticks to wait for a bite before casting again (vanilla bites come within about 30 s). */
	private static final int BITE_LIMIT_TICKS = 1_200;
	private static final int CATCH_SETTLE_TICKS = 40;
	private static final int MAX_MISSES = 4;

	private enum Phase { PREPARE, CAST, LANDING, WAITING, REELED }

	private final AgentAction.Fish action;
	private Phase phase = Phase.PREPARE;
	private int phaseTicks;
	/** Where to look to cast into the water (yaw, pitch), worked out by simulating the bobber's flight. */
	private float[] aim;
	private InventorySnapshot start;
	private int catches;
	private int misses;

	FishTask(AgentAction.Fish action) {
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		switch (phase) {
			case PREPARE -> {
				if (!Inventories.holdInMainHand(mc, player, Items.FISHING_ROD)) {
					return ActionResult.fail(action.type(), "no fishing rod in the inventory (craft one from 3 sticks and 2 string)");
				}
				aim = planCast(mc.level, player, 0);
				if (aim == null) {
					return ActionResult.fail(action.type(), "no open water in view within " + WATER_RADIUS + " blocks; stand at the water's edge");
				}
				start = InventorySnapshot.of(player);
				next(Phase.CAST);
			}
			case CAST -> {
				if (!player.getMainHandItem().is(Items.FISHING_ROD) && !Inventories.holdInMainHand(mc, player, Items.FISHING_ROD)) {
					return finish(player, "the fishing rod broke or is gone");
				}
				player.setYRot(aim[0]);
				player.setYHeadRot(aim[0]);
				player.setXRot(aim[1]);
				if (player.fishing == null) {
					mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
				}
				next(Phase.LANDING);
			}
			case LANDING -> {
				FishingHook hook = player.fishing;
				if (hook != null && inWater(mc.level, hook)) {
					next(Phase.WAITING);
				} else if (phaseTicks > LAND_TICKS) {
					reel(mc, player);
					if (++misses > MAX_MISSES) {
						return finish(player, "the bobber keeps missing the water");
					}
					float[] other = planCast(mc.level, player, misses);
					if (other != null) {
						aim = other;
					}
					next(Phase.CAST);
				}
			}
			case WAITING -> {
				FishingHook hook = player.fishing;
				if (hook == null) {
					next(Phase.CAST);
					return null;
				}
				if (((FishingHookAccessor)hook).piagent$biting()) {
					reel(mc, player);
					next(Phase.REELED);
				} else if (phaseTicks > BITE_LIMIT_TICKS || !inWater(mc.level, hook)) {
					reel(mc, player);
					next(Phase.CAST);
				}
			}
			case REELED -> {
				if (phaseTicks < CATCH_SETTLE_TICKS) {
					return null;
				}
				catches++;
				if (catches >= action.count()) {
					return finish(player, null);
				}
				next(Phase.CAST);
			}
		}
		return null;
	}

	private void reel(Minecraft mc, LocalPlayer player) {
		if (player.fishing != null && player.getMainHandItem().is(Items.FISHING_ROD)) {
			mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
		}
	}

	private static boolean inWater(ClientLevel level, FishingHook hook) {
		return hook.isInWater() || level.getFluidState(hook.blockPosition()).is(FluidTags.WATER);
	}

	/**
	 * A cast that lands in open water: for the nearest water within reach of a cast, try pitches and simulate the
	 * bobber's flight (vanilla's throw speed, gravity and drag) to where it comes down; prefer landings with water all
	 * around. {@code skip} passes over that many of the best casts (after a miss). Null if no cast lands in water.
	 */
	private static float[] planCast(ClientLevel level, LocalPlayer player, int skip) {
		List<float[]> casts = new ArrayList<>();
		Set<Long> yaws = new HashSet<>();
		for (BlockPos pos : Observer.nearest(level, player, state -> state.getFluidState().is(FluidTags.WATER), WATER_RADIUS, 48)) {
			if (!level.getBlockState(pos.above()).isAir()) {
				continue;
			}
			Vec3 center = Vec3.atCenterOf(pos);
			float yaw = (float)(Mth.atan2(center.z - player.getZ(), center.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
			if (!yaws.add((long)Math.round(yaw / 5.0F))) {
				continue;
			}
			for (float pitch = -40.0F; pitch <= 40.0F; pitch += 2.0F) {
				BlockPos landing = landing(level, player, yaw, pitch);
				if (landing != null) {
					casts.add(new float[] {yaw, pitch, openWater(level, landing) * 100.0F - Math.abs(pitch)});
				}
			}
		}
		casts.sort((a, b) -> Float.compare(b[2], a[2]));
		return casts.isEmpty() ? null : casts.get(Math.min(skip, casts.size() - 1));
	}

	/** Where a bobber cast at this yaw and pitch comes down in water, or null if it hits ground (or anything solid) first. */
	private static BlockPos landing(ClientLevel level, LocalPlayer player, float yaw, float pitch) {
		float yCos = Mth.cos(-yaw * Mth.DEG_TO_RAD - Mth.PI);
		float ySin = Mth.sin(-yaw * Mth.DEG_TO_RAD - Mth.PI);
		float xCos = -Mth.cos(-pitch * Mth.DEG_TO_RAD);
		float xSin = Mth.sin(-pitch * Mth.DEG_TO_RAD);
		Vec3 pos = new Vec3(player.getX() - ySin * 0.3, player.getEyeY(), player.getZ() - yCos * 0.3);
		Vec3 motion = new Vec3(-ySin, Mth.clamp(-(xSin / xCos), -5.0F, 5.0F), -yCos);
		motion = motion.scale(0.6 / motion.length() + 0.5);
		for (int tick = 0; tick < 100; tick++) {
			motion = motion.add(0, -0.03, 0);
			Vec3 next = pos.add(motion);
			BlockHitResult hit = level.clip(new ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, player));
			if (hit.getType() != HitResult.Type.MISS) {
				return level.getFluidState(hit.getBlockPos()).is(FluidTags.WATER) ? hit.getBlockPos() : null;
			}
			pos = next;
			motion = motion.scale(0.92);
		}
		return null;
	}

	/** Water blocks in the 3x3 around and including a spot (9 = open water, where a bobber stays put). */
	private static int openWater(ClientLevel level, BlockPos pos) {
		int water = 0;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (level.getFluidState(pos.offset(dx, 0, dz)).is(FluidTags.WATER)) {
					water++;
				}
			}
		}
		return water;
	}
	private ActionResult finish(LocalPlayer player, String failure) {
		JsonObject data = start.diff(InventorySnapshot.of(player));
		data.addProperty("catches", catches);
		String message = "fished " + catches + " time" + (catches == 1 ? "" : "s") + ": " + InventorySnapshot.describe(data);
		if (failure != null && catches == 0) {
			return ActionResult.fail(action.type(), failure, data);
		}
		return ActionResult.ok(action.type(), failure == null ? message : message + "; then stopped: " + failure, data);
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		if (mc.player != null && mc.player.fishing != null && mc.gameMode != null && mc.player.getMainHandItem().is(Items.FISHING_ROD)) {
			mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
		}
	}
}
