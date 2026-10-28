package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * pick_up_items: walk to a spot (where the bot died, say) and walk over the items lying around it until none of the
 * wanted ones is left, the pockets are full or time is up. Items the bot itself just threw away are left lying.
 */
final class PickUpTask implements Task {
	/** Close enough to start picking up: the client sees items this far around it. */
	private static final double ARRIVE_RANGE = 3;
	/** Ticks with nothing (more) in sight before the job counts as done: items may still be arriving in view. */
	private static final int SETTLE_TICKS = 30;
	/** Ticks spent on one item before giving up on it (out of reach, under a block). */
	private static final int ITEM_TICKS = 200;

	private final ActionRunner runner;
	private final AgentAction.PickUpItems action;
	private final Predicate<ItemStack> wanted;
	private final List<String> unknown = new ArrayList<>();
	private final Set<Integer> skipped = new HashSet<>();
	private Map<Item, Integer> before;
	private BlockPos center;
	private boolean arrived;
	private boolean navStarted;
	private String arrivalProblem;
	private Pocket pocket;
	private ItemEntity chasing;
	private int chaseTicks;
	private int emptyTicks;

	PickUpTask(ActionRunner runner, AgentAction.PickUpItems action) {
		this.runner = runner;
		this.pocket = new Pocket(runner);
		this.action = action;
		this.wanted = action.items().isEmpty() ? stack -> true : Housekeeping.matcher(String.join(",", action.items()), unknown);
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (before == null) {
			if (!unknown.isEmpty()) {
				return ActionResult.fail(action.type(), "unknown item names: " + String.join(", ", unknown));
			}
			before = counts(player);
			center = action.position() == null ? player.blockPosition()
				: new BlockPos(action.position().x(), action.position().y(), action.position().z());
		}
		if (!arrived) {
			if (player.position().distanceTo(Vec3.atBottomCenterOf(center)) <= ARRIVE_RANGE) {
				arrived = true;
				stopNav();
			} else {
				Navigator nav = runner.navigator();
				if (nav == null) {
					arrived = ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(center), ARRIVE_RANGE);
					return null;
				}
				if (!navStarted) {
					navStarted = true;
					nav.goTo(center, 2);
					return null;
				}
				Navigator.State state = nav.poll();
				if (state.phase() == Navigator.Phase.FAILED) {
					if (nearest(mc, player) == null) {
						return finish(player, "could not get to " + center.toShortString() + ": " + state.message(), false);
					}
					// no way to the spot itself, but things are in sight: try for each of them
					navStarted = false;
					arrived = true;
					arrivalProblem = state.message();
					return null;
				}
				if (state.phase() == Navigator.Phase.DONE) {
					navStarted = false;
					arrived = true;
				}
				return null;
			}
		}
		if (chasing == null || !chasing.isAlive() || ++chaseTicks > ITEM_TICKS) {
			if (chasing != null && chasing.isAlive()) {
				skipped.add(chasing.getId());
			}
			chasing = nearest(mc, player);
			chaseTicks = 0;
			stopNav();
			if (chasing != null && !Housekeeping.roomFor(player, chasing.getItem().getItem())) {
				return finish(player, "the inventory is full (no room for " + Inventories.id(chasing.getItem().getItem()) + ")", true);
			}
		}
		if (chasing == null) {
			ActionRunner.releaseMovement(mc);
			if (++emptyTicks >= SETTLE_TICKS) {
				return finish(player, null, true);
			}
			return null;
		}
		emptyTicks = 0;
		if ((pocket.busy() || Pocket.openingFor(mc.level, chasing) != null) && pocket.tick(mc, player, chasing)) {
			// opening the pocket it lies in: not counted against the item
			chaseTicks = Math.max(0, chaseTicks - 1);
			return null;
		}
		Vec3 to = chasing.position();
		if (Math.abs(to.y - player.getY()) < 1.2 && !Pocket.dropInto(mc.level, player, chasing) && Guardian.safeToward(mc.level, player, to.subtract(player.position()))) {
			stopNav();
			ActionRunner.walkToward(mc, player, to, 0.2);
			return null;
		}
		Navigator nav = runner.navigator();
		if (nav == null) {
			skipped.add(chasing.getId());
			chasing = null;
			return null;
		}
		Navigator.State state = navStarted ? nav.poll() : null;
		if (state != null && state.phase() == Navigator.Phase.FAILED) {
			arrivalProblem = state.message();
		}
		if (state == null || state.phase() != Navigator.Phase.RUNNING) {
			navStarted = true;
			nav.goTo(chasing.blockPosition(), Pocket.range(mc.level, player, chasing));
		}
		return null;
	}

	private ItemEntity nearest(Minecraft mc, LocalPlayer player) {
		Housekeeping housekeeping = runner.housekeeping();
		ItemEntity best = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new AABB(center).inflate(action.radius()), ItemEntity::isAlive)) {
			if (skipped.contains(item.getId()) || !wanted.test(item.getItem()) || (housekeeping != null && housekeeping.recentlyThrown(item))) {
				continue;
			}
			if (best == null || item.distanceToSqr(player) < best.distanceToSqr(player)) {
				best = item;
			}
		}
		return best;
	}

	private static Map<Item, Integer> counts(LocalPlayer player) {
		Map<Item, Integer> counts = new HashMap<>();
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		return counts;
	}

	private ActionResult finish(LocalPlayer player, String problem, boolean ok) {
		Map<Item, Integer> now = counts(player);
		Map<Item, Integer> gained = new java.util.LinkedHashMap<>();
		now.forEach((item, count) -> {
			int diff = count - before.getOrDefault(item, 0);
			if (diff > 0) {
				gained.put(item, diff);
			}
		});
		JsonObject data = new JsonObject();
		data.add("pickedUp", Housekeeping.countsJson(gained));
		data.addProperty("left", leftLying(player));
		String what = gained.isEmpty() ? "nothing" : Housekeeping.describe(gained);
		String message = "picked up " + what + " around " + center.toShortString();
		if (problem != null) {
			message += "; stopped: " + problem;
		}
		int left = data.get("left").getAsInt();
		if (left > 0) {
			message += "; " + left + " stack" + (left == 1 ? "" : "s") + " still lying there (out of reach"
				+ (arrivalProblem == null ? "" : ": " + arrivalProblem) + ")";
		}
		// nothing got and some still lying there is not done, whatever stopped it
		return !gained.isEmpty() || (ok && left == 0) ? ActionResult.ok(action.type(), message, data) : ActionResult.fail(action.type(), message, data);
	}

	private int leftLying(LocalPlayer player) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return 0;
		}
		Housekeeping housekeeping = runner.housekeeping();
		return mc.level.getEntitiesOfClass(ItemEntity.class, new AABB(center).inflate(action.radius()),
			item -> item.isAlive() && wanted.test(item.getItem()) && (housekeeping == null || !housekeeping.recentlyThrown(item))).size();
	}

	private void stopNav() {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
	}

	@Override
	public void stop(Minecraft mc) {
		pocket.stop(mc);
		stopNav();
		ActionRunner.releaseMovement(mc);
	}
}
