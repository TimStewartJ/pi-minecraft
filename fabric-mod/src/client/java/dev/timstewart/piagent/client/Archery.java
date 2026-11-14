package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Shooting a bow or crossbow at a mob as a player does: hold it, aim where the arrow's arc (worked out the way the game
 * moves arrows) meets the mob where it will be, draw to full power and let go with a clear line. The combat reflex
 * shoots what it cannot reach with a hit, and so does attack_entity. One instance per user: it remembers a draw.
 */
final class Archery {
	/** Arrow speed out of a fully drawn bow and a crossbow, blocks per tick; the game's drag and gravity per tick. */
	private static final double BOW_SPEED = 3.0;
	private static final double CROSSBOW_SPEED = 3.15;
	private static final double ARROW_DRAG = 0.99;
	private static final double ARROW_GRAVITY = 0.05;
	/** A bow is fully drawn after 20 ticks; a couple more for the server to agree. */
	private static final int FULL_DRAW_TICKS = 22;

	/** A bow (or crossbow) being drawn by this user. */
	private boolean drawing;

	boolean drawing() {
		return drawing;
	}

	/** Inventory index of a bow or crossbow it has arrows for (a loaded crossbow counts), -1 if none. */
	static int weapon(LocalPlayer player) {
		for (int i = 0; i < Inventories.MAIN_SIZE; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if ((stack.is(Items.BOW) || stack.is(Items.CROSSBOW)) && (CrossbowItem.isCharged(stack) || !player.getProjectile(stack).isEmpty())) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * One tick of shooting at {@code target}, standing still: takes the bow (or crossbow) in hand, aims, draws and lets go
	 * once fully drawn with a clear line to it. True on the tick an arrow leaves the bow (or a loaded crossbow fires).
	 * The caller releases the movement keys; with no weapon it has arrows for, it does nothing.
	 */
	boolean tick(Minecraft mc, LocalPlayer player, Entity target) {
		ItemStack held = player.getMainHandItem();
		if (!(held.is(Items.BOW) || held.is(Items.CROSSBOW)) || (!CrossbowItem.isCharged(held) && player.getProjectile(held).isEmpty())) {
			boolean flew = stop(mc, player);
			int slot = weapon(player);
			if (slot >= 0) {
				Inventories.holdInMainHand(mc, player, slot);
			}
			return flew;
		}
		boolean crossbow = held.is(Items.CROSSBOW);
		Vec3 from = player.getEyePosition().subtract(0, 0.1, 0);
		float[] aim = aimAt(from, target, crossbow ? CROSSBOW_SPEED : BOW_SPEED);
		player.setYRot(aim[0]);
		player.setYHeadRot(aim[0]);
		player.setXRot(aim[1]);
		boolean clear = player.hasLineOfSight(target);
		if (crossbow && CrossbowItem.isCharged(held)) {
			if (clear) {
				mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
				return true;
			}
			return false;
		}
		if (!player.isUsingItem()) {
			mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
			drawing = player.isUsingItem();
			mc.options.keyUse.setDown(drawing);
			return false;
		}
		int needed = crossbow ? CrossbowItem.getChargeDuration(held, player) + 2 : FULL_DRAW_TICKS;
		if (player.getTicksUsingItem() >= needed && (crossbow || clear)) {
			// a bow shoots on letting go; a crossbow loads, and shoots on the next use
			mc.options.keyUse.setDown(false);
			mc.gameMode.releaseUsingItem(player);
			drawing = false;
			return !crossbow;
		}
		return false;
	}

	/** Lets go of a half-drawn bow (the arrow flies short); true if an arrow flew. */
	boolean stop(Minecraft mc, LocalPlayer player) {
		if (!drawing) {
			return false;
		}
		drawing = false;
		mc.options.keyUse.setDown(false);
		if (player.isUsingItem() && mc.gameMode != null) {
			boolean flies = player.getUseItem().is(Items.BOW) && BowItem.getPowerForTime(player.getTicksUsingItem()) >= 0.1f;
			mc.gameMode.releaseUsingItem(player);
			return flies;
		}
		return false;
	}

	/**
	 * Yaw and pitch that put an arrow launched from {@code from} at {@code speed} into the middle of the mob, leading it
	 * by its movement over the flight time: the flattest arc that gets there.
	 */
	static float[] aimAt(Vec3 from, Entity mob, double speed) {
		Vec3 target = mob.getBoundingBox().getCenter();
		Vec3 velocity = mob.position().subtract(mob.xo, mob.yo, mob.zo);
		double[] solution = null;
		for (int pass = 0; pass < 3; pass++) {
			double dx = target.x - from.x;
			double dz = target.z - from.z;
			solution = launch(Math.sqrt(dx * dx + dz * dz), target.y - from.y, speed);
			target = mob.getBoundingBox().getCenter().add(velocity.scale(solution[1]));
		}
		double dx = target.x - from.x;
		double dz = target.z - from.z;
		float yaw = (float)(Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
		return new float[] {yaw, (float)-solution[0]};
	}

	/** Elevation (degrees) and flight time (ticks) of the flattest arc reaching {@code flat} blocks out at {@code rise} up. */
	static double[] launch(double flat, double rise, double speed) {
		double previous = Double.NaN;
		for (int degrees = -85; degrees <= 85; degrees++) {
			double[] at = heightAt(degrees, flat, speed);
			if (!Double.isNaN(previous) && !Double.isNaN(at[0]) && at[0] >= rise) {
				double low = degrees - 1;
				double high = degrees;
				for (int i = 0; i < 20; i++) {
					double mid = (low + high) / 2;
					double[] h = heightAt(mid, flat, speed);
					if (!Double.isNaN(h[0]) && h[0] >= rise) {
						high = mid;
					} else {
						low = mid;
					}
				}
				return new double[] {high, heightAt(high, flat, speed)[1]};
			}
			previous = at[0];
		}
		// out of range: the furthest-reaching arc
		return new double[] {35, flat / speed};
	}

	/** Where an arrow at this elevation is when it has gone {@code flat} blocks out: height and ticks; NaN if it falls first. */
	private static double[] heightAt(double degrees, double flat, double speed) {
		double r = Math.toRadians(degrees);
		double vx = Math.cos(r) * speed;
		double vy = Math.sin(r) * speed;
		double x = 0;
		double y = 0;
		for (int tick = 0; tick < 200; tick++) {
			double nx = x + vx;
			double ny = y + vy;
			if (nx >= flat) {
				double f = vx <= 0 ? 0 : (flat - x) / vx;
				return new double[] {y + vy * f, tick + f};
			}
			x = nx;
			y = ny;
			vx *= ARROW_DRAG;
			vy = vy * ARROW_DRAG - ARROW_GRAVITY;
			if (y < -64) {
				break;
			}
		}
		return new double[] {Double.NaN, Double.NaN};
	}
}
