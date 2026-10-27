package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * attack_entity: hit a mob with full-strength swings (waiting out the attack cooldown) until it dies or the hit limit
 * is reached, holding the best weapon carried. Chases it with pathfinding unless told not to. Never attacks players.
 */
final class AttackTask implements Task {
	private static final float FULL_STRENGTH = 0.95f;

	private final ActionRunner runner;
	private final AgentAction.AttackEntity action;
	private LivingEntity target;
	private String name;
	private int hits;
	private boolean navStarted;
	private BlockPos navGoal;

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
			String refused = Careful.refuseAttack(entity);
			if (refused != null) {
				return ActionResult.fail(action.type(), refused);
			}
			if (!(entity instanceof LivingEntity living) || !living.isAlive()) {
				return ActionResult.fail(action.type(), EntityType.getKey(entity.getType()) + " is not a living mob");
			}
			target = living;
			name = EntityType.getKey(entity.getType()).toString();
			int weapon = Inventories.bestWeapon(player);
			if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
				Inventories.holdInMainHand(mc, player, weapon);
			}
		}
		if (target.isDeadOrDying()) {
			return done(player, "killed " + name, true);
		}
		if (target.isRemoved()) {
			return hits > 0 ? done(player, name + " is gone after " + hits + " hits", false) : ActionResult.fail(action.type(), name + " is no longer visible");
		}
		double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));
		if (distance > player.entityInteractionRange() - 0.3) {
			if (!action.chase()) {
				return hits > 0 ? done(player, name + " moved out of reach after " + hits + " hits", false)
					: ActionResult.fail(action.type(), name + " is out of reach (" + String.format("%.1f", distance) + " blocks)");
			}
			chase(mc, player);
			return null;
		}
		stopChasing(mc);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, target.getBoundingBox().getCenter());
		if (player.getAttackStrengthScale(0.5f) >= FULL_STRENGTH) {
			mc.gameMode.attack(player, target);
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
			hits++;
			if (action.maxHits() > 0 && hits >= action.maxHits() && !target.isDeadOrDying()) {
				return done(player, "hit " + name + " " + hits + " times", false);
			}
		}
		return null;
	}

	private void chase(Minecraft mc, LocalPlayer player) {
		Navigator nav = runner.navigator();
		if (nav == null) {
			ActionRunner.walkToward(mc, player, target.position(), 1.5);
			return;
		}
		BlockPos goal = target.blockPosition();
		if (!navStarted || navGoal.distSqr(goal) > 4) {
			navStarted = true;
			navGoal = goal;
			nav.goTo(goal, 1);
		} else if (nav.poll().phase() != Navigator.Phase.RUNNING) {
			navStarted = false;
		}
	}

	private void stopChasing(Minecraft mc) {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
		ActionRunner.releaseMovement(mc);
	}

	private ActionResult done(LocalPlayer player, String message, boolean killed) {
		JsonObject data = new JsonObject();
		data.addProperty("target", name);
		data.addProperty("entityId", action.entityId());
		data.addProperty("hits", hits);
		data.addProperty("killed", killed);
		data.addProperty("health", player.getHealth());
		return ActionResult.ok(action.type(), message, data);
	}

	@Override
	public void stop(Minecraft mc) {
		stopChasing(mc);
	}
}
