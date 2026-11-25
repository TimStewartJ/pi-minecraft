package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * build toward a plan (the open job's, or parts given): one worker for the whole plan, {@code limit} changed spots per
 * call. Removals first, a layer at a time from the top down, the nearest spots of the layer first, a few at a time
 * through collect_block's digging ({@link AreaMineTask} with chosen positions: it digs its way to buried spots, breaks
 * whatever it can from where it stands before moving on, and walks to a spot that sees any other within reach; an open
 * spot is not tunnelled to through blocks the plan does not name); a spot it still cannot get within reach of (up on a
 * roof, hanging over a hole it dug) is broken next by {@link BuildTask}, from a pillar beside it, which goes on from up
 * there (stepping off onto the roof) to the other removals about as high before it comes down and takes the pillar
 * away. A spot planned for a block that holds another block is a removal too: that block goes first. What the digging
 * dropped is picked up all together once the removals are done, not after each block (when all of it lies far below
 * where it stands, once the placements are done). Then placements, bottom up, through {@link BuildTask} (scaffolding,
 * pillars, taking them down, stepping down off a height on carried blocks). A build worker at work when the time runs
 * low is left to wind down itself (down off its pillar), not cut short until the very end.
 * While it works, breaking on the way keeps to the agent's protected areas and the plan's kept spots, and its walks and
 * digging break no leaves, logs or ores of kinds the plan does not remove. Planned spots inside a protected area that
 * hold a block to break are left as they are; empty ones there are filled, as place_block does; the answer's progress
 * counts those left by area, and the answer says what was broken outside the plan. Water or
 * lava in a planned spot is left and named; what to do about it is the agent's call.
 */
final class PlanTask implements Task {
	/** Spots handed to the digging at once (the nearest are chosen again after each batch, from where the bot is then). */
	private static final int BATCH = 16;
	/** Stop starting new work this long before the timeout, so the answer says how far it got. */
	private static final long WIND_DOWN_NANOS = 12_000_000_000L;
	private static final int FULL_CHECK_TICKS = 20;
	/** A build worker still going this close to the timeout is cut short. */
	private static final long CUT_SHORT_NANOS = 1_000_000_000L;

	private enum Phase { REMOVE, PLACE }

	private final ActionRunner runner;
	private final AgentAction.PlanBuild action;
	private final long startedNanos = System.nanoTime();
	private final long deadlineNanos;
	private final long windDownAt;
	private final long startedAt = System.currentTimeMillis();
	private Plan plan;
	private String jobName;
	private Phase phase = Phase.REMOVE;
	private Task child;
	private List<BlockPos> batch = List.of();
	private int[] doneAtStart;
	private int inTheWayAtStart;
	private int removed;
	private int placed;
	/** Spots given up on in this call, and why (kept with the plan too, and tried again in a later call). */
	private final Map<BlockPos, String> givenUp = new LinkedHashMap<>();
	/** Layers removals were worked in. */
	private final Set<Integer> layers = new LinkedHashSet<>();
	private Set<Identifier> drops = Set.of();
	/** Everything the spots dug in this call drop. */
	private final Set<Identifier> allDrops = new java.util.HashSet<>();
	private int dropsBaseline;
	private String needsTool;
	private final Map<String, Integer> missing = new TreeMap<>();
	/** Spots the digging could not get within reach of, and why: next, the build worker climbs to them. */
	private final Map<BlockPos, String> toClimb = new LinkedHashMap<>();
	/** The child is the build worker climbing to those. */
	private boolean climbing;
	private int ticks;
	/** When the current child started (ticks of this call), for the log. */
	private int childStart;

	PlanTask(ActionRunner runner, AgentAction.PlanBuild action) {
		this.runner = runner;
		this.action = action;
		long timeout = Math.max(1, action.timeoutMs()) * 1_000_000L;
		this.deadlineNanos = startedNanos + timeout;
		this.windDownAt = startedNanos + Math.max(timeout / 2, timeout - WIND_DOWN_NANOS);
	}

	/**
	 * Not a spot of the plan still to work on (a removal already done is free: a light in a dug room is no harm to it;
	 * a spot to fill or to keep as it is is not), nor one its worker of the moment needs.
	 */
	@Override
	public boolean leavesFree(BlockPos pos) {
		if (plan == null || plan.kept(pos) || child != null && !child.leavesFree(pos)) {
			return false;
		}
		ClientLevel level = Minecraft.getInstance().level;
		return plan.target(pos) == null || plan.removal(pos) && level != null && plan.done(level, pos);
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		ticks++;
		ClientLevel level = mc.level;
		if (plan == null) {
			ActionResult failed = setUp(level);
			if (failed != null) {
				return failed;
			}
			if (action.preview()) {
				return preview(level, player);
			}
			Areas.workingToPlan(plan::kept);
			if (runner.navigator() != null) {
				// its walks and digging on the way keep the land's trees and ores whole, but for the kinds it removes
				Set<Block> breaks = new java.util.HashSet<>();
				for (BlockPos pos : plan.left(level, true)) {
					BlockState state = level.getBlockState(pos);
					if (!state.canBeReplaced()) {
						breaks.add(state.getBlock());
					}
				}
				runner.navigator().keepWhole(BuildTask.keptOnTheWay(breaks));
			}
			doneAtStart = plan.doneByKind(level);
			inTheWayAtStart = plan.inTheWay(level);
			level.getEntitiesOfClass(ItemEntity.class, plan.bounds().inflate(36), ItemEntity::isAlive).forEach(item -> lyingBefore.add(item.getId()));
		}
		if (child != null) {
			// the build worker is given the time left and winds down itself (it comes down its pillar first): only cut it short at the end
			if (System.nanoTime() > (child instanceof BuildTask ? deadlineNanos - CUT_SHORT_NANOS : windDownAt)) {
				endChild(mc, level, null);
				return finish(mc, player, "the time given ran out");
			}
			if (phase == Phase.REMOVE && ticks % FULL_CHECK_TICKS == 0 && full(player)) {
				endChild(mc, level, null);
				return finish(mc, player, fullMessage(player));
			}
			ActionResult done = child.tick(mc, player);
			if (done == null) {
				return null;
			}
			endChild(mc, level, done);
		}
		count(level);
		if (removed + placed >= action.limit()) {
			return startPickUp(level, player) ? null : finish(mc, player, null);
		}
		if (System.nanoTime() > windDownAt) {
			return finish(mc, player, "the time given ran out");
		}
		if (phase == Phase.REMOVE) {
			if (!toClimb.isEmpty()) {
				startClimbs(level, player);
				if (child != null) {
					return null;
				}
			}
			String why = startRemovals(level, player);
			if (child != null) {
				return null;
			}
			if (startPickUp(level, player)) {
				return null;
			}
			if (why != null) {
				return finish(mc, player, why);
			}
			phase = Phase.PLACE;
		}
		String why = startPlacements(level, player);
		if (child != null) {
			return null;
		}
		// drops left for later (lying far below where it worked) are picked up once it is done
		return startPickUp(level, player) ? null : finish(mc, player, why);
	}

	private ActionResult setUp(ClientLevel level) {
		if (action.job()) {
			Changes.Job job = Changes.job(level);
			if (job == null) {
				return ActionResult.fail(action.type(), "no job is open: begin one with a plan (minecraft_job begin with plan), or give the plan's parts here");
			}
			if (job.plan() == null) {
				return ActionResult.fail(action.type(), "the open job " + job.name() + " has no plan: begin it with one, or give the plan's parts here");
			}
			if (!job.plan().place.equals(Changes.place(level))) {
				return ActionResult.fail(action.type(), "the open job's plan lies in another dimension or world (where the job began)");
			}
			plan = job.plan();
			jobName = job.name();
			return null;
		}
		try {
			plan = Plan.freeze(level, action.parts());
		} catch (IllegalArgumentException e) {
			return ActionResult.fail(action.type(), "the plan: " + e.getMessage());
		}
		return null;
	}

	// ---- removals --------------------------------------------------------------------------------------------------

	/** Starts digging the next few spots of the top layer left; null and no child when there are none. */
	private String startRemovals(ClientLevel level, LocalPlayer player) {
		List<BlockPos> fresh = new ArrayList<>();
		List<BlockPos> retry = new ArrayList<>();
		for (BlockPos pos : plan.left(level, true)) {
			if (givenUp.containsKey(pos)) {
				continue;
			}
			BlockState state = level.getBlockState(pos);
			if (Plan.onlyFluid(state)) {
				// nothing to dig: the fluid is what is left there, and the answer says where
				continue;
			}
			Areas.Area area = Areas.protecting(pos);
			if (area != null) {
				// left as it is: the answer's progress counts these by area
				continue;
			}
			if (state.getDestroySpeed(level, pos) < 0) {
				giveUp(pos, "cannot be broken");
				continue;
			}
			JsonObject tool = Inventories.missingTool(player, state, Inventories.WORN_USES);
			if (tool != null) {
				needsTool = Inventories.describeMissingTool(tool);
				continue;
			}
			(plan.stuck.containsKey(pos) ? retry : fresh).add(pos);
		}
		// spots given up on in an earlier call are tried again once the rest is done
		List<BlockPos> pool = fresh.isEmpty() ? retry : fresh;
		if (pool.isEmpty()) {
			return needsTool;
		}
		if (runner.navigator() == null) {
			return "digging needs Baritone, which is not installed";
		}
		int top = pool.stream().mapToInt(BlockPos::getY).max().getAsInt();
		BlockPos feet = player.blockPosition();
		int room = Math.max(1, Math.min(BATCH, action.limit() - removed - placed));
		List<BlockPos> chosen = pool.stream().filter(pos -> pos.getY() == top).sorted(Comparator.comparingDouble(pos -> pos.distSqr(feet))).limit(room).toList();
		List<Block> blocks = chosen.stream().map(pos -> level.getBlockState(pos).getBlock()).distinct().toList();
		Set<Identifier> ids = new java.util.HashSet<>();
		for (Block block : blocks) {
			Item drop = Drops.of(block);
			if (drop != Items.AIR) {
				ids.add(BuiltInRegistries.ITEM.getKey(drop));
			}
		}
		drops = ids;
		allDrops.addAll(ids);
		if (full(player)) {
			return fullMessage(player);
		}
		dropsBaseline = dropCount(player);
		Identifier item = ids.isEmpty() ? BuiltInRegistries.ITEM.getKey(Items.AIR) : ids.iterator().next();
		AgentAction.CollectBlock collect = new AgentAction.CollectBlock("the plan's spots", chosen.size(), 32, action.timeoutMs(), null,
			chosen.stream().map(pos -> new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ())).toList());
		child = new AreaMineTask(runner, collect, blocks, null, item, ids.isEmpty() ? Set.of(item) : ids, () -> {
			LocalPlayer now = Minecraft.getInstance().player;
			return now == null ? 0 : dropCount(now) - dropsBaseline;
		}).workingToPlan(pos -> plan.target(pos) != null);
		batch = chosen;
		batch.forEach(pos -> breaking.put(pos, level.getBlockState(pos)));
		childStart = ticks;
		layers.add(top);
		return null;
	}

	/**
	 * Hands the spots the digging could not get within reach of to the build worker, which climbs to them (and on from up
	 * there to the rest of the removals about as high, rather than climbing down and up again for each); no child when
	 * all are done.
	 */
	private void startClimbs(ClientLevel level, LocalPlayer player) {
		List<BlockPos> chosen = toClimb.keySet().stream().filter(pos -> !plan.cleared(level, pos)).toList();
		if (chosen.isEmpty()) {
			toClimb.clear();
			return;
		}
		int low = chosen.stream().mapToInt(BlockPos::getY).min().getAsInt() - 1;
		int room = Math.max(chosen.size(), action.limit() - removed - placed);
		List<BlockPos> spots = new ArrayList<>(chosen);
		BlockPos feet = player.blockPosition();
		plan.left(level, true).stream()
			.filter(pos -> pos.getY() >= low && !toClimb.containsKey(pos) && !givenUp.containsKey(pos) && !plan.stuck.containsKey(pos) && Areas.protecting(pos) == null
				&& !Plan.onlyFluid(level.getBlockState(pos)) && Terrain.exposure(level, pos) > 0 && level.getBlockState(pos).getDestroySpeed(level, pos) >= 0
				&& Inventories.missingTool(player, level.getBlockState(pos), Inventories.WORN_USES) == null)
			.sorted(Comparator.comparingDouble(pos -> pos.distSqr(feet)))
			.limit(Math.max(0, room - chosen.size()))
			.forEach(spots::add);
		for (BlockPos pos : spots) {
			Item drop = Drops.of(level.getBlockState(pos).getBlock());
			if (drop != Items.AIR) {
				allDrops.add(BuiltInRegistries.ITEM.getKey(drop));
			}
		}
		List<AgentAction.BuildEntry> entries = spots.stream()
			.map(pos -> new AgentAction.BuildEntry(new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ()), "minecraft:air")).toList();
		long msLeft = Math.max(10_000, (deadlineNanos - System.nanoTime()) / 1_000_000L - 3_000);
		child = new BuildTask(runner, new AgentAction.Build(entries, msLeft, false, false, false)).climbingToBreak();
		batch = spots;
		batch.forEach(pos -> breaking.put(pos, level.getBlockState(pos)));
		childStart = ticks;
		climbing = true;
	}

	/** Drops of the digging (it does not stop for each block's) are lying around the work. */
	private boolean dropsLeft;
	/** What the spots being broken held, and what the broken ones held (for how long breaking them took). */
	private final Map<BlockPos, BlockState> breaking = new java.util.HashMap<>();
	private final List<BlockState> broken = new ArrayList<>();
	/** Items lying around before this call began: not its drops, left where they are. */
	private final Set<Integer> lyingBefore = new java.util.HashSet<>();

	/** Picks up what the digging left lying, all together; false (no child) when there is nothing to pick up. */
	private boolean startPickUp(ClientLevel level, LocalPlayer player) {
		if (!dropsLeft || allDrops.isEmpty()) {
			return false;
		}
		AABB around = plan.bounds().inflate(4);
		Housekeeping housekeeping = PiAgentClient.housekeeping();
		List<ItemEntity> lying = level.getEntitiesOfClass(ItemEntity.class, around, item -> item.isAlive() && !lyingBefore.contains(item.getId())
			&& allDrops.contains(BuiltInRegistries.ITEM.getKey(item.getItem().getItem())) && (housekeeping == null || !housekeeping.recentlyThrown(item)));
		if (!lying.isEmpty() && lying.stream().allMatch(item -> item.getY() < player.getY() - Footing.SAFE_DROP - 0.5)) {
			// all far below where it stands (fallen off a roof it works on): left for when it is down there
			return false;
		}
		dropsLeft = false;
		if (lying.isEmpty() || full(player)) {
			return false;
		}
		Vec3 center = around.getCenter();
		int radius = (int)Math.min(32, Math.ceil(Math.max(around.getXsize(), Math.max(around.getYsize(), around.getZsize())) / 2));
		long msLeft = Math.max(10_000, (windDownAt - System.nanoTime()) / 1_000_000L);
		child = new PickUpTask(runner, new AgentAction.PickUpItems(new AgentAction.IntPos((int)Math.floor(center.x), (int)Math.floor(center.y), (int)Math.floor(center.z)), radius,
			allDrops.stream().map(Identifier::toString).sorted().toList(), msLeft, false)).leaving(lyingBefore);
		batch = List.of();
		childStart = ticks;
		return true;
	}

	private int dropCount(LocalPlayer player) {
		int count = 0;
		for (Identifier id : drops) {
			count += Observer.countItem(player, id);
		}
		return count;
	}

	/** No room for anything the spots being dug drop. */
	private boolean full(LocalPlayer player) {
		return !drops.isEmpty() && drops.stream().noneMatch(id -> Housekeeping.roomFor(player, BuiltInRegistries.ITEM.getValue(id)));
	}

	private String fullMessage(LocalPlayer player) {
		Housekeeping housekeeping = PiAgentClient.housekeeping();
		Set<Item> wanted = new java.util.HashSet<>();
		drops.forEach(id -> wanted.add(BuiltInRegistries.ITEM.getValue(id)));
		int spare = housekeeping == null ? 0 : housekeeping.discardableSlots(player, wanted);
		return "the inventory is full (no room for " + String.join("/", drops.stream().map(Identifier::getPath).sorted().toList()) + ")"
			+ (spare > 0 ? "; " + spare + " slots hold things your inventory rules let go (minecraft_tidy_inventory throws them away)" : "");
	}

	// ---- placements ------------------------------------------------------------------------------------------------

	/** Starts placing the next spots (bottom up, nearest first) the inventory has blocks for; null and no child when none. */
	private String startPlacements(ClientLevel level, LocalPlayer player) {
		List<BlockPos> fresh = new ArrayList<>();
		List<BlockPos> retry = new ArrayList<>();
		for (BlockPos pos : plan.left(level, false)) {
			if (givenUp.containsKey(pos)) {
				continue;
			}
			if (Areas.protecting(pos) != null && !level.getBlockState(pos).canBeReplaced()) {
				// a block there would have to be broken first: left as it is (the answer's progress counts these by area);
				// an empty spot breaks nothing, as place_block puts a block there
				continue;
			}
			(plan.stuck.containsKey(pos) ? retry : fresh).add(pos);
		}
		List<BlockPos> pool = new ArrayList<>(fresh.isEmpty() ? retry : fresh);
		if (pool.isEmpty()) {
			return null;
		}
		BlockPos feet = player.blockPosition();
		pool.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY()).thenComparingDouble(pos -> pos.distSqr(feet)));
		int room = Math.max(1, action.limit() - removed - placed);
		Map<Item, Integer> reserved = new java.util.HashMap<>();
		List<AgentAction.BuildEntry> entries = new ArrayList<>();
		List<BlockPos> chosen = new ArrayList<>();
		missing.clear();
		for (BlockPos pos : pool) {
			if (entries.size() >= room) {
				break;
			}
			String target = plan.target(pos);
			Item item = Changes.block(target).asItem();
			if (Inventories.count(player, item) - reserved.getOrDefault(item, 0) > 0) {
				reserved.merge(item, 1, Integer::sum);
				entries.add(new AgentAction.BuildEntry(new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ()), target));
				chosen.add(pos);
			} else {
				missing.merge(Inventories.id(item).replace("minecraft:", ""), 1, Integer::sum);
			}
		}
		if (entries.isEmpty()) {
			return "not enough blocks to place: missing " + String.join(", ", missing.entrySet().stream().map(entry -> entry.getValue() + " " + entry.getKey()).toList());
		}
		long msLeft = Math.max(10_000, (deadlineNanos - System.nanoTime()) / 1_000_000L - 3_000);
		child = new BuildTask(runner, new AgentAction.Build(entries, msLeft, false, false, false));
		batch = chosen;
		childStart = ticks;
		return null;
	}

	// ---- bookkeeping -----------------------------------------------------------------------------------------------

	/** The batch ended ({@code result}) or is cut short (null): what it gave up on is noted. */
	private void endChild(Minecraft mc, ClientLevel level, ActionResult result) {
		Task ended = child;
		child = null;
		ended.stop(mc);
		plan.changed();
		count(level);
		String outcome = result == null ? "cut short" : result.message();
		PiAgentClient.LOG.info("pi-agent plan: {} with {} spots ended after {} ticks (removed {}, placed {} in this call; at {}): {}", ended.getClass().getSimpleName(), batch.size(),
			ticks - childStart, removed, placed, mc.player == null ? null : mc.player.blockPosition().toShortString(), outcome.length() > 300 ? outcome.substring(0, 300) + "..." : outcome);
		for (BlockPos pos : batch) {
			BlockState before = breaking.get(pos);
			if (before != null && plan.cleared(level, pos)) {
				broken.add(before);
			}
		}
		breaking.clear();
		if (ended instanceof AreaMineTask mining) {
			dropsLeft = true;
			mining.skipReasons().forEach((pos, reason) -> {
				if (result != null && mining.outOfReach().contains(pos)) {
					// not given up yet: the build worker climbs to it next
					toClimb.put(pos, reason);
				} else {
					giveUp(pos, reason.startsWith("only through a protected area") && !Areas.lastRefusal().isEmpty() ? "only by breaking " + Areas.lastRefusal() : reason);
				}
			});
			LocalPlayer player = mc.player;
			boolean pickedUpEnough = player != null && dropCount(player) - dropsBaseline >= batch.size();
			// it ends early when what it picked up on the way already makes the count: dig on with the next batch
			if (result != null && !pickedUpEnough && batch.stream().noneMatch(pos -> plan.cleared(level, pos)) && mining.skipReasons().isEmpty()) {
				batch.forEach(pos -> giveUp(pos, "no way found to dig to it"));
			}
		} else if (climbing) {
			climbing = false;
			dropsLeft = true;
			if (result != null) {
				Map<BlockPos, String> reasons = skippedBlocks(result);
				for (BlockPos pos : batch) {
					if (plan.cleared(level, pos)) {
						continue;
					}
					if (toClimb.containsKey(pos)) {
						giveUp(pos, toClimb.get(pos) + "; then climbing to it: " + reasons.getOrDefault(pos, result.ok() ? "not dug" : result.message()));
					} else if (reasons.containsKey(pos)) {
						giveUp(pos, reasons.get(pos));
					}
				}
			}
			toClimb.clear();
		} else if (result != null && !(ended instanceof PickUpTask)) {
			Map<BlockPos, String> reasons = skippedBlocks(result);
			for (BlockPos pos : batch) {
				if (!plan.done(level, pos)) {
					giveUp(pos, reasons.getOrDefault(pos, result.ok() ? "not placed" : "not placed: " + result.message()));
				}
			}
		}
		batch = List.of();
	}

	/** Hand-breaking worth a mention: the seconds it took in all. */
	private static final double BY_HAND_MENTION_SECONDS = 20;

	/** The spots a build skipped, and why. */
	private static Map<BlockPos, String> skippedBlocks(ActionResult result) {
		Map<BlockPos, String> reasons = new java.util.HashMap<>();
		if (result.data() != null && result.data().has("skippedBlocks")) {
			for (var element : result.data().getAsJsonArray("skippedBlocks")) {
				JsonObject skipped = element.getAsJsonObject();
				reasons.put(new BlockPos(skipped.get("x").getAsInt(), skipped.get("y").getAsInt(), skipped.get("z").getAsInt()), skipped.get("reason").getAsString());
			}
		}
		return reasons;
	}

	private void giveUp(BlockPos pos, String reason) {
		givenUp.put(pos, reason);
		plan.stuck.put(pos, reason);
		if (jobName != null) {
			Changes.jobChanged();
		}
	}

	private void count(ClientLevel level) {
		int[] now = plan.doneByKind(level);
		// spots for a block that held another: that one broken counts as removed
		removed = Math.max(0, now[0] - doneAtStart[0]) + Math.max(0, inTheWayAtStart - plan.inTheWay(level));
		placed = Math.max(0, now[1] - doneAtStart[1]);
	}

	private String label() {
		return jobName != null ? "job " + jobName : "plan";
	}

	private ActionResult finish(Minecraft mc, LocalPlayer player, String stopped) {
		ClientLevel level = mc.level;
		Areas.workingToPlan(null);
		plan.changed();
		count(level);
		JsonObject progress = plan.progress(level, player.blockPosition());
		int left = progress.get("left").getAsInt();
		JsonObject data = new JsonObject();
		data.addProperty("removed", removed);
		data.addProperty("placed", placed);
		data.addProperty("limit", action.limit());
		if (jobName != null) {
			data.addProperty("job", jobName);
		}
		data.add("progress", progress);
		StringBuilder message = new StringBuilder("removed " + removed);
		if (!layers.isEmpty()) {
			Map<Integer, Integer> leftByLayer = new TreeMap<>(Comparator.reverseOrder());
			for (BlockPos pos : plan.left(level, true)) {
				leftByLayer.merge(pos.getY(), 1, Integer::sum);
			}
			List<String> worked = new ArrayList<>();
			layers.stream().sorted(Comparator.reverseOrder()).limit(3).forEach(y -> {
				int n = leftByLayer.getOrDefault(y, 0);
				worked.add(n == 0 ? "layer y" + y + " done" : "y" + y + ": " + n + " left");
			});
			message.append(" (").append(String.join("; ", worked)).append(")");
		}
		message.append(", placed ").append(placed).append("; ").append(label()).append(": ").append(Plan.summary(progress));
		if (!givenUp.isEmpty()) {
			JsonArray list = new JsonArray();
			givenUp.entrySet().stream().limit(10).forEach(entry -> {
				JsonObject at = Terrain.json(entry.getKey());
				at.addProperty("reason", entry.getValue());
				list.add(at);
			});
			data.add("gaveUp", list);
			message.append("; gave up on ").append(givenUp.size()).append(": ").append(String.join(", ", givenUp.entrySet().stream().limit(3)
				.map(entry -> entry.getKey().toShortString() + " (" + entry.getValue() + ")").toList()));
			if (givenUp.size() > 3) {
				message.append(" and ").append(givenUp.size() - 3).append(" more");
			}
			message.append(" (the next call tries them again)");
		}
		if (progress.has("fluid")) {
			JsonObject fluid = progress.getAsJsonObject("fluid");
			JsonObject first = fluid.getAsJsonArray("at").get(0).getAsJsonObject();
			message.append("; ").append(fluid.get("count").getAsInt()).append(" planned spots hold ").append(first.get("fluid").getAsString())
				.append(" (at ").append(String.join(", ", fluid.getAsJsonArray("at").asList().stream().map(element -> {
					JsonObject at = element.getAsJsonObject();
					return at.get("x").getAsInt() + " " + at.get("y").getAsInt() + " " + at.get("z").getAsInt() + (at.get("source").getAsBoolean() ? " a source" : " flowing");
				}).toList())).append(")");
		}
		JsonObject byHand = HandBreaking.of(player, broken, BY_HAND_MENTION_SECONDS);
		if (byHand != null) {
			data.add("brokenByHand", byHand);
			message.append("; ").append(HandBreaking.describe(byHand));
		}
		List<Changes.Entry> brokenOutside = Changes.brokenOutside(level, startedAt, action.type(), pos -> plan.target(pos) != null);
		data.addProperty("brokenOutsidePlan", brokenOutside.size());
		if (!brokenOutside.isEmpty()) {
			data.addProperty("dugThrough", brokenOutside.size());
			data.add("brokenOutsidePlanAt", Changes.entriesJson(brokenOutside, 20));
		}
		message.append("; ").append(Changes.describeBroken(brokenOutside));
		JsonObject lying = new JsonObject();
		Map<String, Integer> counts = new TreeMap<>();
		Housekeeping housekeeping = PiAgentClient.housekeeping();
		for (net.minecraft.world.entity.item.ItemEntity item : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, plan.bounds().inflate(4),
			net.minecraft.world.entity.item.ItemEntity::isAlive)) {
			Identifier id = BuiltInRegistries.ITEM.getKey(item.getItem().getItem());
			if (allDrops.contains(id) && (housekeeping == null || !housekeeping.recentlyThrown(item))) {
				counts.merge(id.getPath(), item.getItem().getCount(), Integer::sum);
			}
		}
		if (!counts.isEmpty()) {
			counts.forEach(lying::addProperty);
			data.add("itemsLying", lying);
			message.append("; lying around the work, not picked up: ").append(String.join(", ", counts.entrySet().stream()
				.map(entry -> entry.getValue() + " " + entry.getKey()).toList()));
		}
		if (!missing.isEmpty()) {
			JsonObject need = new JsonObject();
			missing.forEach(need::addProperty);
			data.add("missing", need);
		}
		if (stopped == null && left > 0 && removed + placed >= action.limit()) {
			stopped = "the limit of " + action.limit() + " changed spots";
		}
		if (stopped == null && left > 0 && needsTool != null) {
			stopped = needsTool;
		}
		if (stopped != null) {
			data.addProperty("stopped", stopped);
			message.append("; stopped: ").append(stopped);
		}
		boolean ok = removed + placed > 0 || left == 0;
		return ok ? ActionResult.ok(action.type(), message.toString(), data) : ActionResult.fail(action.type(), message.toString(), data);
	}

	/** What working the plan would do, doing nothing: spots to remove and place, blocks needed and missing. */
	private ActionResult preview(ClientLevel level, LocalPlayer player) {
		JsonObject progress = plan.progress(level, player.blockPosition());
		Map<String, Integer> remove = new TreeMap<>();
		int fluids = 0;
		List<BlockPos> removals = new ArrayList<>(plan.left(level, true));
		// spots in protected areas are left as they are (the progress counts them): not part of what the work would do
		removals.removeIf(pos -> Areas.protecting(pos) != null);
		for (BlockPos pos : removals) {
			BlockState state = level.getBlockState(pos);
			if (Plan.onlyFluid(state)) {
				fluids++;
			} else {
				remove.merge(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath(), 1, Integer::sum);
			}
		}
		Map<Item, Integer> needed = new LinkedHashMap<>();
		List<BlockPos> placements = new ArrayList<>(plan.left(level, false));
		placements.removeIf(pos -> Areas.protecting(pos) != null && !level.getBlockState(pos).canBeReplaced());
		for (BlockPos pos : placements) {
			needed.merge(Changes.block(plan.target(pos)).asItem(), 1, Integer::sum);
		}
		JsonObject data = new JsonObject();
		data.add("progress", progress);
		JsonObject removeJson = new JsonObject();
		remove.forEach(removeJson::addProperty);
		data.add("remove", removeJson);
		JsonObject need = new JsonObject();
		JsonObject lack = new JsonObject();
		List<String> short_ = new ArrayList<>();
		needed.forEach((item, count) -> {
			String id = Inventories.id(item).replace("minecraft:", "");
			need.addProperty(id, count);
			int have = Inventories.count(player, item);
			if (have < count) {
				lack.addProperty(id, count - have);
				short_.add((count - have) + " " + id);
			}
		});
		data.add("needed", need);
		data.add("missing", lack);
		String message = "preview of the " + label() + ": " + Plan.summary(progress) + "; to remove " + (removals.size() - fluids)
			+ (remove.isEmpty() ? "" : " (" + String.join(", ", remove.entrySet().stream().map(entry -> entry.getValue() + " " + entry.getKey()).toList()) + ")")
			+ ", to place " + placements.size() + (need.size() == 0 ? "" : " (" + String.join(", ", need.entrySet().stream().map(entry -> entry.getValue() + " " + entry.getKey()).toList()) + ")")
			+ (short_.isEmpty() ? "" : "; missing " + String.join(", ", short_)) + (fluids > 0 ? "; " + fluids + " planned spots hold water or lava" : "");
		return ActionResult.ok(action.type(), message, data);
	}

	@Override
	public void stop(Minecraft mc) {
		Areas.workingToPlan(null);
		if (child != null) {
			child.stop(mc);
			child = null;
		}
		if (runner.navigator() != null) {
			runner.navigator().keepWhole(Set.of());
		}
		ActionRunner.releaseMovement(mc);
		if (runner.navigator() != null) {
			runner.navigator().cancel();
		}
	}
}
