package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * clean_up: take away what {@link Litter} lists within the radius. Standing on one of those blocks (an escape pillar),
 * the bot digs its way down through it, top first; others it walks up to and digs, the top of each column first.
 * Then it picks up what they dropped.
 */
final class CleanUpTask implements Task {
	private static final int STALL_TICKS = 200;
	private static final int SWEEP_TICKS = 120;
	private static final double SWEEP_RADIUS = 6;
	/**
	 * A block or drop this much further off than the radius (carried away from it: teleported, respawned, swept off by
	 * water) is left for later, not walked back to: the radius is where the clean-up was asked for.
	 */
	private static final double LEFT_BEHIND_SLACK = 8;

	private final ActionRunner runner;
	private final Litter litter;
	private final AgentAction.CleanUp action;
	private final List<Litter.Entry> removed = new ArrayList<>();
	private final Set<BlockPos> skipped = new HashSet<>();
	private final Set<Item> dropped = new HashSet<>();
	private Litter.Entry target;
	private Reach reach;
	private boolean digStarted;
	private int targetTicks;
	private boolean sweeping;
	private int sweepTicks;
	private boolean sweepNav;
	private String why;
	private BlockPos stepOff;

	CleanUpTask(ActionRunner runner, Litter litter, AgentAction.CleanUp action) {
		this.runner = runner;
		this.litter = litter;
		this.action = action;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (sweeping) {
			return tickSweep(mc, player);
		}
		if (target != null && leftBehind(player, Vec3.atCenterOf(target.pos()))) {
			// carried away from it while going there: left for later, with the others out of the radius now
			PiAgentClient.LOG.info("pi-agent clean_up: {} is {} blocks off now, out of the {}-block radius: left for later", target.pos().toShortString(),
				Math.round(Math.sqrt(target.pos().distSqr(player.blockPosition()))), action.radius());
			stopDigging(mc);
			reach.stop(mc);
			if (stepOff != null && runner.navigator() != null) {
				runner.navigator().cancel();
			}
			stepOff = null;
			target = null;
		}
		if (target != null && !mc.level.getBlockState(target.pos()).is(target.block())) {
			removed.add(target);
			dropped.add(target.block().asItem());
			litter.forget(target.pos());
			stopDigging(mc);
			target = null;
		}
		if (target == null) {
			target = next(mc, player);
			if (target == null) {
				if (removed.isEmpty()) {
					return finish(player);
				}
				sweeping = true;
				return null;
			}
			why = target.why();
			reach = new Reach(runner, target.pos());
			targetTicks = 0;
		}
		if (++targetTicks > STALL_TICKS) {
			skipped.add(target.pos());
			stopDigging(mc);
			reach.stop(mc);
			target = null;
			return null;
		}
		boolean underfoot = underfoot(player, target.pos());
		if (underfoot && !safeDrop(mc.level, target.pos())) {
			// standing on it over a drop (a foothold bridging a hole, water under it): step off onto solid ground first
			// and take it away from the side, as a player would, rather than falling with it
			if (stepOff == null) {
				stepOff = standingNear(mc.level, player, target.pos());
				if (stepOff == null) {
					skipped.add(target.pos());
					target = null;
					return null;
				}
				Navigator nav = runner.navigator();
				if (nav == null) {
					ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(stepOff), 0.2);
				} else {
					nav.goTo(stepOff, 0);
				}
				return null;
			}
			Navigator nav = runner.navigator();
			if (nav == null) {
				ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(stepOff), 0.2);
			} else if (nav.poll().phase() == Navigator.Phase.FAILED) {
				skipped.add(target.pos());
				stepOff = null;
				target = null;
			}
			return null;
		}
		if (stepOff != null && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		stepOff = null;
		if (!underfoot) {
			switch (reach.tick(mc, player)) {
				case RUNNING -> {
					return null;
				}
				case FAILED -> {
					skipped.add(target.pos());
					target = null;
					return null;
				}
				case IN_REACH -> {
				}
			}
		} else if (!player.onGround()) {
			// dropping onto the next block of the pillar
			return null;
		}
		ActionRunner.releaseMovement(mc);
		dig(mc, player, target.pos());
		return null;
	}

	/** Whether taking {@code pos} away from under the feet only drops the player onto solid ground (or more of its pillar), at most three blocks down. */
	private static boolean safeDrop(net.minecraft.client.multiplayer.ClientLevel level, BlockPos pos) {
		for (int down = 1; down <= 3; down++) {
			BlockPos below = pos.below(down);
			net.minecraft.world.level.block.state.BlockState state = level.getBlockState(below);
			if (!state.getFluidState().isEmpty()) {
				return false;
			}
			if (!state.getCollisionShape(level, below).isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/** The nearest spot to stand on solid ground (not {@code pos} itself) from which {@code pos} is in reach; null if none. */
	private BlockPos standingNear(net.minecraft.client.multiplayer.ClientLevel level, LocalPlayer player, BlockPos pos) {
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				for (int dy = 0; dy <= 2; dy++) {
					BlockPos spot = pos.offset(dx, dy, dz);
					BlockPos floor = spot.below();
					if ((dx == 0 && dz == 0) || !Pocket.canStand(level, spot) || floor.equals(pos) || !level.getBlockState(floor).getFluidState().isEmpty()) {
						continue;
					}
					// prefer ground of the world's own to more of what it put down
					double distance = spot.distSqr(player.blockPosition()) + (litter.isEntry(level, floor) ? 100 : 0);
					if (distance < bestDistance) {
						best = spot;
						bestDistance = distance;
					}
				}
			}
		}
		return best;
	}

	/** Whether {@code at} is out of the radius by more than {@link #LEFT_BEHIND_SLACK}: the player was carried away from it. */
	private boolean leftBehind(LocalPlayer player, Vec3 at) {
		double far = action.radius() + LEFT_BEHIND_SLACK;
		return at.distanceToSqr(player.position()) > far * far;
	}

	/** The block right under the player's feet column, below its feet. */
	private static boolean underfoot(LocalPlayer player, BlockPos pos) {
		BlockPos feet = player.blockPosition();
		return pos.getX() == feet.getX() && pos.getZ() == feet.getZ() && pos.getY() < feet.getY();
	}

	/** What to take away next: the block under the feet if it is one; else the nearest column, its top first. */
	private Litter.Entry next(Minecraft mc, LocalPlayer player) {
		List<Litter.Entry> left = litter.here(mc.level, player).stream()
			.filter(entry -> !skipped.contains(entry.pos()) && entry.pos().distSqr(player.blockPosition()) <= (double)action.radius() * action.radius()).toList();
		if (left.isEmpty()) {
			return null;
		}
		Litter.Entry below = left.stream().filter(entry -> underfoot(player, entry.pos())).max(Comparator.comparingInt(entry -> entry.pos().getY())).orElse(null);
		if (below != null) {
			return below;
		}
		Litter.Entry nearest = left.get(0);
		return left.stream().filter(entry -> entry.pos().getX() == nearest.pos().getX() && entry.pos().getZ() == nearest.pos().getZ())
			.max(Comparator.comparingInt(entry -> entry.pos().getY())).orElse(nearest);
	}

	private void dig(Minecraft mc, LocalPlayer player, BlockPos pos) {
		Vec3 center = Vec3.atCenterOf(pos);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (!digStarted) {
			int tool = Inventories.bestTool(player, mc.level.getBlockState(pos));
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			} else {
				Inventories.sparePoorTool(player, mc.level.getBlockState(pos));
			}
			mc.gameMode.startDestroyBlock(pos, face);
			digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(pos, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	private void stopDigging(Minecraft mc) {
		if (digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		digStarted = false;
	}

	/** Pick up what the removed blocks dropped, then report. */
	private ActionResult tickSweep(Minecraft mc, LocalPlayer player) {
		ItemEntity nearest = null;
		for (Litter.Entry entry : removed) {
			// what fell into water below is left there: diving after a block is not worth drowning for
			for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new AABB(entry.pos()).inflate(SWEEP_RADIUS),
					item -> item.isAlive() && !(item.isInWater() && item.getY() < player.getY() - 1) && !leftBehind(player, item.position()))) {
				if (dropped.contains(item.getItem().getItem()) && (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
					nearest = item;
				}
			}
		}
		if (nearest == null || ++sweepTicks > SWEEP_TICKS) {
			return finish(player);
		}
		Vec3 to = nearest.position();
		if (Math.abs(to.y - player.getY()) < 1.2 && Guardian.safeToward(mc.level, player, to.subtract(player.position()))) {
			cancelNav();
			ActionRunner.walkToward(mc, player, to, 0.2);
			return null;
		}
		Navigator nav = runner.navigator();
		if (nav != null && (!sweepNav || nav.poll().phase() != Navigator.Phase.RUNNING)) {
			sweepNav = true;
			nav.goTo(nearest.blockPosition(), 1);
		}
		return null;
	}

	private void cancelNav() {
		if (sweepNav && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		sweepNav = false;
	}

	private ActionResult finish(LocalPlayer player) {
		JsonObject data = new JsonObject();
		JsonArray gone = new JsonArray();
		removed.forEach(entry -> gone.add(entry.toJson(null)));
		data.add("removed", gone);
		List<Litter.Entry> rest = litter.here(Minecraft.getInstance().level, player);
		data.addProperty("left", rest.size());
		if (removed.isEmpty() && skipped.isEmpty()) {
			return ActionResult.ok(action.type(), "nothing I put down is left standing within " + action.radius() + " blocks", data);
		}
		String what = removed.size() + " block" + (removed.size() == 1 ? "" : "s") + (why == null ? "" : " (" + why + ")");
		String message = "took away " + what + " I had put down only for myself";
		if (!skipped.isEmpty()) {
			message += "; could not get at " + skipped.size() + " more (" + skipped.stream().map(BlockPos::toShortString).limit(3).toList() + ")";
		}
		if (!rest.isEmpty() && rest.size() > skipped.size()) {
			message += "; " + rest.size() + " further away (minecraft_clean_up with a larger radius)";
		}
		return removed.isEmpty() ? ActionResult.fail(action.type(), message, data) : ActionResult.ok(action.type(), message, data);
	}

	@Override
	public void stop(Minecraft mc) {
		stopDigging(mc);
		if (reach != null) {
			reach.stop(mc);
		}
		cancelNav();
		ActionRunner.releaseMovement(mc);
	}
}
