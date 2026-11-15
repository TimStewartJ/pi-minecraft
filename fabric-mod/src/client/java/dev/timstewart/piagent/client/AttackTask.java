package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * attack_entity: hit a mob with full-strength swings (waiting out the attack cooldown) until it dies or the hit limit
 * is reached, holding the best weapon carried. Chases it with pathfinding unless told not to. A mob a hit cannot get at
 * (flying, or no way to within arm's length: up on a ledge, across lava or a gap) is shot with a bow or crossbow carried
 * with arrows ({@link Archery}) until it dies, is out of sight for a few seconds or the arrows run out; with nothing to
 * shoot, the attack fails at once saying so. Never attacks players.
 */
final class AttackTask implements Task {
	private static final float FULL_STRENGTH = 0.95f;
	/** Chasing with neither the body nor a mob that stays put moving, nor getting closer, this many ticks and this long: there is no way to within reach. */
	private static final int NO_PROGRESS_TICKS = 100;
	private static final long NO_PROGRESS_NANOS = 5_000_000_000L;
	/** Shooting: out of sight this many ticks in a row and it stops. */
	private static final int LOST_SIGHT_TICKS = 60;

	private final ActionRunner runner;
	private final AgentAction.AttackEntity action;
	private final Archery archery = new Archery();
	private LivingEntity target;
	private String name;
	private int hits;
	private boolean navStarted;
	private BlockPos navGoal;
	/** Why a hit cannot get at it, once found out (it is then shot, with a bow carried). */
	private String outOfReach;
	private double bestDistance = Double.MAX_VALUE;
	private Vec3 bestTargetAt;
	private Vec3 bestPlayerAt;
	private long noProgressSince;
	private int noProgressTicks;
	private int shots;
	private int arrowHits;
	private int lastHurtTime;
	private int unseenTicks;

	AttackTask(ActionRunner runner, AgentAction.AttackEntity action) {
		this.runner = runner;
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (target == null) {
			Entity entity = mc.level.getEntity(action.entityId());
			if (entity == null) {
				return ActionResult.fail(action.type(), "no entity with id " + action.entityId() + " is visible");
			}
			if (entity instanceof Player) {
				return ActionResult.fail(action.type(), "attacking players is not allowed");
			}
			if (!(entity instanceof LivingEntity living) || !living.isAlive()) {
				return ActionResult.fail(action.type(), EntityType.getKey(entity.getType()) + " is not a living mob");
			}
			target = living;
			name = EntityType.getKey(entity.getType()).toString();
			holdMeleeWeapon(mc, player);
		}
		if (shots > 0 && target.hurtTime > lastHurtTime && outOfReach != null) {
			// hurt again since the last tick while it was being shot at: an arrow went in
			arrowHits++;
		}
		lastHurtTime = target.hurtTime;
		if (target.isDeadOrDying()) {
			return done(player, "killed " + name + shotNote(), true);
		}
		if (target.isRemoved()) {
			return hits + arrowHits > 0 ? done(player, name + " is gone after " + hitNote(), false) : ActionResult.fail(action.type(), name + " is no longer visible");
		}
		if (action.maxHits() > 0 && hits + arrowHits >= action.maxHits()) {
			return done(player, "hit " + name + " " + hitNote(), false);
		}
		double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));
		if (distance <= player.entityInteractionRange() - 0.3) {
			return melee(mc, player);
		}
		if (outOfReach == null) {
			if (!action.chase()) {
				if (Archery.weapon(player) < 0) {
					return hits > 0 ? done(player, name + " moved out of reach after " + hits + " hits", false)
						: ActionResult.fail(action.type(), name + " is out of reach (" + String.format(Locale.ROOT, "%.1f", distance) + " blocks)");
				}
				outOfReach = "not to be chased";
			} else {
				outOfReach = chase(mc, player, distance);
				if (outOfReach == null) {
					return null;
				}
			}
			stopChasing(mc);
			PiAgentClient.LOG.info("pi-agent attack: {} is out of reach ({})", name, outOfReach);
		}
		return shoot(mc, player, distance);
	}

	private ActionResult melee(Minecraft mc, LocalPlayer player) {
		stopChasing(mc);
		if (archery.stop(mc, player)) {
			shots++;
		}
		if (player.getMainHandItem().is(Items.BOW) || player.getMainHandItem().is(Items.CROSSBOW)) {
			holdMeleeWeapon(mc, player);
		}
		player.lookAt(EntityAnchorArgument.Anchor.EYES, target.getBoundingBox().getCenter());
		if (player.getAttackStrengthScale(0.5f) >= FULL_STRENGTH) {
			mc.gameMode.attack(player, target);
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
			hits++;
			if (action.maxHits() > 0 && hits + arrowHits >= action.maxHits() && !target.isDeadOrDying()) {
				return done(player, "hit " + name + " " + hitNote(), false);
			}
		}
		return null;
	}

	/** Out of reach of a hit: shoots it while it is in sight and there are arrows; the result once it cannot. */
	private ActionResult shoot(Minecraft mc, LocalPlayer player, double distance) {
		String where = String.format(Locale.ROOT, "%s is out of reach, %.0f blocks away (%s)", name, distance, outOfReach);
		if (target instanceof net.minecraft.world.entity.monster.Enderman && !archery.drawing()) {
			String why = where + "; not shot at: an arrow never hits an enderman (it teleports away from it)";
			return hits > 0 ? done(player, why + ", after " + hitNote(), false) : fail(player, why);
		}
		if (Archery.weapon(player) < 0 && !archery.drawing()) {
			if (shots > 0 || hits > 0) {
				return done(player, where + "; out of arrows after " + hitNote(), false);
			}
			return fail(player, where + " and no bow or crossbow with arrows is carried");
		}
		unseenTicks = player.hasLineOfSight(target) ? 0 : unseenTicks + 1;
		if (unseenTicks > LOST_SIGHT_TICKS) {
			archery.stop(mc, player);
			if (shots > 0 || hits > 0) {
				return done(player, where + "; lost sight of it after " + hitNote(), false);
			}
			return fail(player, where + " and out of sight");
		}
		ActionRunner.releaseMovement(mc);
		if (archery.tick(mc, player, target)) {
			shots++;
		}
		return null;
	}

	/** Chases the mob; null while that goes on, else why a hit cannot get at it. */
	private String chase(Minecraft mc, LocalPlayer player, double distance) {
		if (Guardian.hovering(mc.level, target)) {
			return "flying";
		}
		if (bestTargetAt == null || distance < bestDistance - 0.5 || target.position().distanceTo(bestTargetAt) > 2 || player.position().distanceTo(bestPlayerAt) > 1) {
			// getting closer, or the mob or the body moving (a way round): still a chase
			bestDistance = Math.min(bestDistance, distance);
			bestTargetAt = target.position();
			bestPlayerAt = player.position();
			noProgressTicks = 0;
			noProgressSince = System.nanoTime();
		} else if (++noProgressTicks > NO_PROGRESS_TICKS && System.nanoTime() - noProgressSince > NO_PROGRESS_NANOS) {
			return "no way to within reach found: " + NO_PROGRESS_NANOS / 1_000_000_000L + " s of chasing got no closer";
		}
		Navigator nav = runner.navigator();
		if (nav == null) {
			ActionRunner.walkToward(mc, player, target.position(), 1.5);
			return null;
		}
		BlockPos goal = target.blockPosition();
		if (!navStarted || navGoal.distSqr(goal) > 4) {
			navStarted = true;
			navGoal = goal;
			nav.goTo(goal, 1);
			return null;
		}
		Navigator.State state = nav.poll();
		if (state.phase() == Navigator.Phase.FAILED) {
			navStarted = false;
			return "no way to within reach: " + state.message();
		}
		if (state.phase() == Navigator.Phase.DONE) {
			// as near as pathfinding gets and still out of reach: no-progress decides
			navStarted = false;
		}
		return null;
	}

	private void holdMeleeWeapon(Minecraft mc, LocalPlayer player) {
		int weapon = Inventories.bestWeapon(player);
		if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
			Inventories.holdInMainHand(mc, player, weapon);
		}
	}

	private void stopChasing(Minecraft mc) {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
		ActionRunner.releaseMovement(mc);
	}

	/** "3 hits", "4 arrows (2 hit)", "1 hit and 2 arrows (1 hit)". */
	private String hitNote() {
		String melee = hits + " hit" + (hits == 1 ? "" : "s");
		if (shots == 0) {
			return melee;
		}
		String arrows = shots + " arrow" + (shots == 1 ? "" : "s") + " (" + arrowHits + " hit)";
		return hits == 0 ? arrows : melee + " and " + arrows;
	}

	private String shotNote() {
		return shots == 0 ? "" : " with arrows: " + hitNote();
	}

	/** The result when the action's time runs out: what it did to the mob so far. */
	ActionResult stopped(LocalPlayer player, String why) {
		String what = target == null ? "" : outOfReach != null && shots > 0 ? ": shot " + hitNote() + " at " + name + " (out of reach: " + outOfReach + ")"
			: hits > 0 ? ": hit " + name + " " + hitNote() : outOfReach != null ? ": " + name + " out of reach (" + outOfReach + ")" : ": never got within reach of " + name;
		return ActionResult.fail(action.type(), why + what, data(player, false));
	}

	private ActionResult done(LocalPlayer player, String message, boolean killed) {
		return ActionResult.ok(action.type(), message, data(player, killed));
	}

	private ActionResult fail(LocalPlayer player, String message) {
		return ActionResult.fail(action.type(), message, data(player, false));
	}

	private JsonObject data(LocalPlayer player, boolean killed) {
		JsonObject data = new JsonObject();
		data.addProperty("target", name);
		data.addProperty("entityId", action.entityId());
		data.addProperty("hits", hits);
		if (shots > 0) {
			data.addProperty("arrowsShot", shots);
			data.addProperty("arrowsHit", arrowHits);
		}
		if (outOfReach != null) {
			data.addProperty("outOfReach", outOfReach);
		}
		data.addProperty("killed", killed);
		if (target != null && !killed && target.isAlive()) {
			data.addProperty("targetHealth", Math.round(target.getHealth() * 10) / 10.0);
		}
		data.addProperty("health", player.getHealth());
		return data;
	}

	@Override
	public void stop(Minecraft mc) {
		stopChasing(mc);
		if (mc.player != null) {
			archery.stop(mc, mc.player);
		}
	}
}
