package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * pick_up_items: walk to a spot (where the bot died, say) and walk over the items lying around it until none of the
 * wanted ones is left, the pockets are full or time is up. Items the bot itself just threw away are left lying. It
 * goes after an item as a player does: steps down into a hole or a trench beside an overhang it lies in, jumps up a
 * step, and with dig breaks the leaves an item is caught on (else the pathfinder's dig rule applies). What it leaves
 * lying is reported with where and why, also when a fight or the time limit stops it.
 */
final class PickUpTask implements Task {
	/** Close enough to start picking up: the client sees items this far around it. */
	private static final double ARRIVE_RANGE = 3;
	/** Ticks with nothing (more) in sight before the job counts as done: items may still be arriving in view. */
	private static final int SETTLE_TICKS = 30;
	/** Ticks spent on one item before giving up on it (out of reach, under a block). */
	private static final int ITEM_TICKS = 200;
	/** Ticks of walking straight at an item once the pathfinder has brought it beside it. */
	private static final int STEP_TICKS = 20;
	/** Pathfinding failures to one item before it is left lying. */
	private static final int NAV_FAILURES = 2;
	/** Higher than this above the feet is out of a jump's reach. */
	private static final double STEP_UP = 1.2;
	/** Lower than this below the feet is down in a hole, not on the same ground. */
	private static final double STEP_DOWN = 0.6;

	private final ActionRunner runner;
	private final AgentAction.PickUpItems action;
	private final Predicate<ItemStack> wanted;
	private final List<String> unknown = new ArrayList<>();
	private final Set<Integer> skipped = new HashSet<>();
	/** Why each item it gave up on is out of reach. */
	private final Map<Integer, Why> why = new HashMap<>();
	private Map<Item, Integer> before;
	private BlockPos center;
	private boolean arrived;
	private boolean navStarted;
	private String arrivalProblem;
	private final Pocket pocket;
	/** Breaks the leaves an item is caught on (with dig). */
	private final Pocket leaves;
	private ItemEntity chasing;
	private int chaseTicks;
	private int navFailures;
	private int stepTicks;
	private int emptyTicks;

	/** Why an item is left lying: what holds it ("on leaves"), and what would get it or what failed (may be empty). */
	private record Why(String what, String hint) {
	}

	PickUpTask(ActionRunner runner, AgentAction.PickUpItems action) {
		this.runner = runner;
		this.pocket = new Pocket(runner);
		this.leaves = new Pocket(runner);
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
				leave(mc.level, player, chasing, null);
			}
			chasing = nearest(mc, player);
			chaseTicks = 0;
			navFailures = 0;
			stepTicks = 0;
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
		ClientLevel level = mc.level;
		if (!chasing.onGround() && !chasing.isInWater() && chasing.getDeltaMovement().y < -0.01) {
			// falling (knocked off the leaves, over an edge): where it lands decides the way to it
			stopNav();
			ActionRunner.releaseMovement(mc);
			return null;
		}
		ItemEntity item = chasing;
		if (action.dig() && (leaves.busy() || Pocket.leavesUnder(level, player, item) != null)
			&& leaves.tick(mc, player, item, () -> Pocket.leavesUnder(mc.level, player, item))) {
			// caught on leaves overhead: knock it down, as a player breaks the leaves under it
			navStarted = false;
			chaseTicks = Math.max(0, chaseTicks - 1);
			return null;
		}
		if ((pocket.busy() || Pocket.openingFor(level, item) != null) && pocket.tick(mc, player, item)) {
			// opening the pocket it lies in: not counted against the item
			navStarted = false;
			chaseTicks = Math.max(0, chaseTicks - 1);
			return null;
		}
		Vec3 to = item.position();
		double dy = to.y - player.getY();
		// lower down, in a hole or a trench: where a player stands to reach it
		BlockPos spot = dy < -STEP_DOWN ? Pocket.standingSpotBelow(level, player, item) : null;
		BlockPos feet = player.blockPosition();
		if (spot != null && feet.equals(spot) || stepTicks > 0) {
			// down beside it (or on it): step over to it
			stepTicks = Math.max(0, stepTicks - 1);
			stopNav();
			ActionRunner.walkToward(mc, player, to, 0.2);
			return null;
		}
		if (spot != null && spot.equals(item.blockPosition()) && feet.getX() == spot.getX() && feet.getZ() == spot.getZ() && dy > -STEP_UP) {
			// on the rim of a one-deep hole, held up by the block beside it: step off into the middle of the hole
			stopNav();
			ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(spot), 0.05);
			return null;
		}
		if (spot == null && Math.abs(dy) < STEP_UP && Guardian.safeToward(level, player, to.subtract(player.position())) && !Footing.wallAhead(level, player, to)) {
			// on the same ground or a step up, nothing but steps on the way: walk at it (jumping up what it bumps into); a
			// wall between (it lies outside the house the player is in) is walked round
			stopNav();
			ActionRunner.walkToward(mc, player, to, 0.2);
			return null;
		}
		Navigator nav = runner.navigator();
		if (nav == null) {
			leave(level, player, item, "no pathfinding (straight-line walking only)");
			chasing = null;
			return null;
		}
		Navigator.State state = navStarted ? nav.poll() : null;
		if (state != null && state.phase() == Navigator.Phase.RUNNING) {
			return null;
		}
		navStarted = false;
		if (state != null && state.phase() == Navigator.Phase.FAILED && ++navFailures >= NAV_FAILURES) {
			leave(level, player, item, state.message());
			chasing = null;
			return null;
		}
		if (state != null && state.phase() == Navigator.Phase.DONE) {
			// as near as the goal goes: step onto it
			stepTicks = STEP_TICKS;
			return null;
		}
		navStarted = true;
		if (spot != null) {
			nav.goTo(spot, 0);
		} else {
			nav.goTo(item.blockPosition(), 1);
		}
		return null;
	}

	/** Gives up on an item: it is left lying, with why. */
	private void leave(ClientLevel level, LocalPlayer player, ItemEntity item, String navProblem) {
		skipped.add(item.getId());
		why.put(item.getId(), whyOutOfReach(level, player, item, navProblem, true));
		stopNav();
	}

	/** Why a player could not (or did not yet) get to {@code item} from where it stands. */
	private Why whyOutOfReach(ClientLevel level, LocalPlayer player, ItemEntity item, String navProblem, boolean tried) {
		String failed = navProblem == null ? "" : navProblem;
		if (item.isInLava() || level.getFluidState(item.blockPosition()).is(FluidTags.LAVA)) {
			return new Why("in lava", "");
		}
		double dy = item.getY() - player.getY();
		if (Pocket.restingOnLeaves(level, item) != null && dy >= STEP_UP) {
			return new Why("on leaves", !action.dig() ? "dig: true breaks the leaves under them"
				: leaves.gaveUpOn(item) ? "the leaves under them could not be reached or broken" : failed);
		}
		if (!tried) {
			return new Why(arrivalProblem == null ? "not got to yet" : "not got to yet (" + arrivalProblem + ")", "");
		}
		if (dy < -Footing.SAFE_DROP) {
			int depth = (int)Math.round(-dy);
			return new Why(depth + " blocks down" + (shaft(level, item.blockPosition(), player.blockPosition().getY()) ? " a shaft" : ""),
				"deeper than a safe drop of " + Footing.SAFE_DROP + (action.dig() ? (failed.isEmpty() ? "" : "; " + failed) : "; dig: true digs a way down"));
		}
		if (dy >= STEP_UP) {
			return new Why("on a ledge " + Math.round(dy) + " blocks up", action.dig() ? failed : "dig: true digs a way up or climbs on carried blocks");
		}
		if (pocket.gaveUpOn(item)) {
			return new Why("shut in", "the block in the way could not be reached or broken");
		}
		if (dy < -STEP_DOWN) {
			return new Why("in a hole " + Math.round(-dy) + " deep", action.dig() ? failed : "dig: true digs a way");
		}
		return new Why("out of reach", failed.isEmpty() ? (action.dig() ? "" : "dig: true digs a way") : failed);
	}

	/** Whether the column from {@code bottom} up to {@code top} is open and walled in on most sides: a shaft, not a cliff. */
	private static boolean shaft(ClientLevel level, BlockPos bottom, int top) {
		int walled = 0;
		int depth = 0;
		for (BlockPos pos = bottom; pos.getY() < top && depth < 64; pos = pos.above(), depth++) {
			if (!Pocket.free(level, pos)) {
				return false;
			}
			int sides = 0;
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				if (!Pocket.free(level, pos.relative(direction))) {
					sides++;
				}
			}
			if (sides >= 3) {
				walled++;
			}
		}
		return depth > 0 && walled * 2 >= depth;
	}

	private ItemEntity nearest(Minecraft mc, LocalPlayer player) {
		ItemEntity best = null;
		for (ItemEntity item : lying(mc.level)) {
			if (skipped.contains(item.getId())) {
				continue;
			}
			if (best == null || item.distanceToSqr(player) < best.distanceToSqr(player)) {
				best = item;
			}
		}
		return best;
	}

	/** The wanted items lying around the spot (not the ones it just threw away). */
	private List<ItemEntity> lying(ClientLevel level) {
		if (level == null || center == null) {
			return List.of();
		}
		Housekeeping housekeeping = runner.housekeeping();
		return level.getEntitiesOfClass(ItemEntity.class, new AABB(center).inflate(action.radius()),
			item -> item.isAlive() && !leave.contains(item.getId()) && wanted.test(item.getItem()) && (housekeeping == null || !housekeeping.recentlyThrown(item)));
	}

	/** Items not to go after (lying there before the work whose drops are being picked up). */
	private Set<Integer> leave = Set.of();

	/** Leaves these items (by entity id) lying: picking up after some work, only what the work dropped. */
	PickUpTask leaving(Set<Integer> ids) {
		leave = ids;
		return this;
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

	/** What it picked up so far and what still lies there (and why): for its result however it ends. */
	private record Report(JsonObject data, Map<Item, Integer> gained, int left, String leftText) {
	}

	private Report report(LocalPlayer player) {
		Map<Item, Integer> gained = new LinkedHashMap<>();
		if (before != null) {
			counts(player).forEach((item, count) -> {
				int diff = count - before.getOrDefault(item, 0);
				if (diff > 0) {
					gained.put(item, diff);
				}
			});
		}
		JsonObject data = new JsonObject();
		data.add("pickedUp", Housekeeping.countsJson(gained));
		ClientLevel level = Minecraft.getInstance().level;
		List<ItemEntity> lying = new ArrayList<>(lying(level));
		lying.sort(Comparator.comparingDouble(item -> item.distanceToSqr(Vec3.atBottomCenterOf(center))));
		data.addProperty("left", lying.size());
		// what holds them, in the order first met: how many of what, and where the first of them lies
		Map<Why, Map<Item, Integer>> groups = new LinkedHashMap<>();
		Map<Why, BlockPos> where = new HashMap<>();
		Map<Why, Integer> spots = new HashMap<>();
		int count = 0;
		for (ItemEntity item : lying) {
			Why reason = why.containsKey(item.getId()) ? why.get(item.getId()) : whyOutOfReach(level, player, item, null, false);
			groups.computeIfAbsent(reason, r -> new LinkedHashMap<>()).merge(item.getItem().getItem(), item.getItem().getCount(), Integer::sum);
			BlockPos at = item.blockPosition();
			if (where.putIfAbsent(reason, at) != null && !where.get(reason).equals(at)) {
				spots.merge(reason, 1, Integer::sum);
			}
			count += item.getItem().getCount();
		}
		JsonArray leftWhy = new JsonArray();
		List<String> parts = new ArrayList<>();
		groups.forEach((reason, items) -> {
			BlockPos at = where.get(reason);
			String place = (spots.containsKey(reason) ? "around " : "at ") + at.getX() + " " + at.getY() + " " + at.getZ();
			parts.add(Housekeeping.describe(items) + " " + reason.what() + " " + place + (reason.hint().isEmpty() ? "" : " (" + reason.hint() + ")"));
			JsonObject entry = new JsonObject();
			entry.addProperty("why", reason.what());
			if (!reason.hint().isEmpty()) {
				entry.addProperty("hint", reason.hint());
			}
			entry.add("items", Housekeeping.countsJson(items));
			JsonObject pos = new JsonObject();
			pos.addProperty("x", at.getX());
			pos.addProperty("y", at.getY());
			pos.addProperty("z", at.getZ());
			entry.add("at", pos);
			leftWhy.add(entry);
		});
		if (!leftWhy.isEmpty()) {
			data.addProperty("leftItems", count);
			data.add("leftWhy", leftWhy);
		}
		String leftText = count == 0 ? "" : count + " left: " + String.join("; ", parts);
		return new Report(data, gained, lying.size(), leftText);
	}

	private ActionResult finish(LocalPlayer player, String problem, boolean ok) {
		Report report = report(player);
		String message = "picked up " + Housekeeping.describe(report.gained()) + " around " + center.toShortString();
		if (problem != null) {
			message += "; stopped: " + problem;
		}
		if (report.left() > 0) {
			message += "; " + report.leftText();
		}
		// nothing got and some still lying there is not done, whatever stopped it
		return !report.gained().isEmpty() || (ok && report.left() == 0) ? ActionResult.ok(action.type(), message, report.data())
			: ActionResult.fail(action.type(), message, report.data());
	}

	/**
	 * Ended from outside (a fight, the time limit): {@code why}, then what it picked up so far and what still lies
	 * where, so the job can be carried on. {@code extra} goes into the data as well.
	 */
	ActionResult stopped(LocalPlayer player, String why, JsonObject extra) {
		if (before == null) {
			return ActionResult.fail(action.type(), why, extra);
		}
		Report report = report(player);
		JsonObject data = report.data();
		if (extra != null) {
			extra.entrySet().forEach(entry -> data.add(entry.getKey(), entry.getValue()));
		}
		String message = why + "; picked up " + Housekeeping.describe(report.gained()) + " so far around " + center.toShortString()
			+ (report.left() > 0 ? "; " + report.leftText() : "");
		return ActionResult.fail(action.type(), message, data);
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
		leaves.stop(mc);
		stopNav();
		ActionRunner.releaseMovement(mc);
	}
}
