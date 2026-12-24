package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * collect_block for logs, the way a player fells trees: one whole tree at a time (every log connected to the one it
 * starts on, so no tops are left floating; the leaves then decay on their own), lowest logs first, then standing in
 * the trunk's spot (stepping up onto it when the tree stands higher) to reach the rest. Logs still out of reach are
 * climbed to by pillaring up the trunk's spot with dirt or cobblestone carried, or the logs cut so far (picked up
 * first when they are lying around), and the pillar is broken again on the way down; logs out of reach from there too
 * (branches out to the side) from a pillar put up from the ground under the lowest of them. A tree whose foot is gone
 * (logs an earlier felling left hanging) is climbed to the same way, and so is the rest of a tree when a way up makes
 * no progress. Logs it still leaves up a tree are told with where they are and why. Then it picks up the drops
 * and plants saplings where the trunk stood if it carries them: four in a square for a trunk two wide (with fewer, the
 * result says how many of the four it planted), else one. Only natural trees (logs with natural leaves, or nether wart
 * blocks, around them), so a log house is never taken for a tree. It finishes every tree it starts, so it may bring
 * more logs than asked for.
 */
final class TreeTask implements Task {
	private enum Phase { PICK, APPROACH, CHOP, DESCEND, SWEEP, REPLANT }

	/** The largest trees: a jungle giant has a trunk two wide up to 31 high (124 logs) and branches. */
	private static final int MAX_TREE_LOGS = 192;
	/** The tallest trees (giant spruces and jungle trees, about 30 logs high) are topped from a pillar this high. */
	private static final int MAX_PILLAR = 32;
	private static final int APPROACH_LIMIT_TICKS = 600;
	private static final int CHOP_STALL_TICKS = 200;
	private static final int SWEEP_LIMIT_TICKS = 200;
	private static final double SWEEP_RADIUS = 10;
	/** Stop starting new work this long before the action's timeout, so a pillar is always taken down. */
	private static final long WIND_DOWN_NANOS = 20_000_000_000L;
	private static final Map<String, String> SAPLINGS = Map.of("oak", "oak_sapling", "birch", "birch_sapling", "spruce", "spruce_sapling", "jungle",
		"jungle_sapling", "acacia", "acacia_sapling", "dark_oak", "dark_oak_sapling", "cherry", "cherry_sapling", "pale_oak", "pale_oak_sapling",
		"mangrove", "mangrove_propagule");

	private final ActionRunner runner;
	private final AgentAction.CollectBlock action;
	private final Block log;
	private final Item logItem;
	private final Item sapling;
	private final long windDownAt;
	private final int baseline;
	private final Set<BlockPos> done = new HashSet<>();
	private final List<BlockPos> pillar = new ArrayList<>();
	private Phase phase = Phase.PICK;
	private List<BlockPos> tree;
	private BlockPos base;
	/** The lowest log's spot of the tree being felled (base is where the current pillar goes up). */
	private BlockPos treeBase;
	private int phaseTicks;
	private int lastProgressTick;
	private int ticks;
	private boolean navStarted;
	private BlockPos digging;
	/** Jumping to place the next pillar block. */
	private boolean climbing;
	private int trees;
	private int leftOutOfReach;
	private int replanted;
	private String stopReason;

	TreeTask(ActionRunner runner, AgentAction.CollectBlock action, Block log, LocalPlayer player) {
		this.runner = runner;
		this.action = action;
		this.log = log;
		this.logItem = log.asItem();
		String path = BuiltInRegistries.BLOCK.getKey(log).getPath();
		String wood = path.replaceFirst("_(log|stem)$", "");
		String saplingId = SAPLINGS.get(wood);
		this.sapling = saplingId == null ? null : BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(saplingId));
		long timeout = Math.max(1, action.timeoutMs()) * 1_000_000L;
		this.windDownAt = System.nanoTime() + Math.max(timeout / 2, timeout - WIND_DOWN_NANOS);
		this.baseline = Observer.countItem(player, BuiltInRegistries.ITEM.getKey(logItem));
	}

	/** Whether a natural tree of this log is within the radius (else collect_block mines loose logs the old way). */
	static boolean treeNearby(ClientLevel level, LocalPlayer player, Block log, int radius) {
		return findTree(level, player, log, radius, Set.of()) != null;
	}

	static boolean isLog(Block block) {
		return block.defaultBlockState().is(BlockTags.LOGS);
	}

	private int collected(LocalPlayer player) {
		return Observer.countItem(player, BuiltInRegistries.ITEM.getKey(logItem)) - baseline;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		ticks++;
		phaseTicks++;
		ClientLevel level = mc.level;
		switch (phase) {
			case PICK -> {
				if (collected(player) >= action.count() || System.nanoTime() - windDownAt > 0) {
					return finish(player, null);
				}
				List<BlockPos> next = findTree(level, player, log, action.radius(), done);
				if (next == null) {
					return finish(player, "no more trees within " + action.radius() + " blocks");
				}
				tree = next;
				done.addAll(next);
				base = next.stream().min(Comparator.<BlockPos>comparingInt(BlockPos::getY).thenComparingDouble(p -> p.distToCenterSqr(player.position()))).orElseThrow();
				trunkSpots = trunkSpots(next, base);
				treeBase = base;
				columns = 0;
				stalls = 0;
				doing = "";
				reapproaches = 0;
				nextColumn = null;
				pillar.clear();
				trunkFailed = false;
				trunkProblem = null;
				trunkTicks = 0;
				fetching = -1;
				downTicks = 0;
				downWalked = false;
				fetchSkipped.clear();
				if (free(level, base.below())) {
					// the foot of the trunk is gone (cut by an earlier felling, which may have planted a sapling there): the rest
					// hangs, and is climbed to from the ground under or beside it (live 2026-11-16: such trees were "out of reach"
					// from the start, call after call)
					BlockPos stand = column(level, next, null);
					if (stand != null) {
						PiAgentClient.LOG.info("pi-agent tree: {} logs hanging over {}; up from {}", next.size(), base.below().toShortString(), stand.toShortString());
						base = stand;
					}
				}
				setPhase(Phase.APPROACH);
			}
			case APPROACH -> tickApproach(mc, player);
			case CHOP -> tickChop(mc, player);
			case DESCEND -> tickDescend(mc, player);
			case SWEEP -> tickSweep(mc, player);
			case REPLANT -> tickReplant(mc, player);
		}
		return null;
	}

	private void setPhase(Phase next) {
		LocalPlayer player = Minecraft.getInstance().player;
		PiAgentClient.LOG.info("pi-agent tree: {} -> {} at {} (tree base {}, pillar {}{})", phase, next, player == null ? "?" : player.blockPosition().toShortString(),
			base == null ? "-" : base.toShortString(), pillar.size(), stopReason == null ? "" : ", " + stopReason);
		stopDigging(Minecraft.getInstance());
		cancelNav();
		ActionRunner.releaseMovement(Minecraft.getInstance());
		phase = next;
		phaseTicks = 0;
		climbing = false;
		Minecraft.getInstance().options.keyJump.setDown(false);
		lastProgressTick = ticks;
	}

	// ---- finding a tree ---------------------------------------------------------------------------------------------

	/** The nearest natural tree of this log (all its connected logs), skipping logs already handled; null if none. */
	private static List<BlockPos> findTree(ClientLevel level, LocalPlayer player, Block log, int radius, Set<BlockPos> skip) {
		List<BlockPos> candidates = Observer.nearest(level, player, state -> state.is(log), radius, 48);
		for (BlockPos start : candidates) {
			if (skip.contains(start)) {
				continue;
			}
			List<BlockPos> logs = connectedLogs(level, start, log);
			// a tree in an area the agent protects (a garden, an orchard) is left standing
			if (natural(level, logs) && logs.stream().noneMatch(pos -> Areas.protecting(pos) != null)) {
				return logs;
			}
		}
		return null;
	}

	/** Every log of the same kind touching (also diagonally) the start log, close to it. */
	private static List<BlockPos> connectedLogs(ClientLevel level, BlockPos start, Block log) {
		List<BlockPos> logs = new ArrayList<>();
		Set<BlockPos> seen = new HashSet<>();
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		queue.add(start);
		seen.add(start);
		while (!queue.isEmpty() && logs.size() < MAX_TREE_LOGS) {
			BlockPos pos = queue.poll();
			logs.add(pos);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						BlockPos next = pos.offset(dx, dy, dz);
						if (seen.add(next) && Math.abs(next.getX() - start.getX()) <= 10 && Math.abs(next.getZ() - start.getZ()) <= 10
							&& level.getBlockState(next).is(log)) {
							queue.add(next);
						}
					}
				}
			}
		}
		return logs;
	}

	/** Natural leaves (not placed by a player) or nether wart blocks next to the logs: a tree, not a log building. */
	private static boolean natural(ClientLevel level, List<BlockPos> logs) {
		int foliage = 0;
		for (BlockPos pos : logs) {
			for (Direction direction : Direction.values()) {
				BlockState state = level.getBlockState(pos.relative(direction));
				boolean leaves = state.is(BlockTags.LEAVES) && state.hasProperty(LeavesBlock.PERSISTENT) && !state.getValue(LeavesBlock.PERSISTENT);
				if (leaves || state.is(Blocks.NETHER_WART_BLOCK) || state.is(Blocks.WARPED_WART_BLOCK) || state.is(Blocks.SHROOMLIGHT)) {
					if (++foliage >= 3) {
						return true;
					}
				}
			}
		}
		return false;
	}

	// ---- felling ----------------------------------------------------------------------------------------------------

	private void tickApproach(Minecraft mc, LocalPlayer player) {
		if (!reachable(player, remaining(mc.level)).isEmpty()) {
			setPhase(Phase.CHOP);
			return;
		}
		Navigator nav = runner.navigator();
		if (nav == null) {
			if (ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(base), 2.0)) {
				setPhase(Phase.CHOP);
			}
		} else if (!navStarted) {
			navStarted = true;
			nav.goTo(base, 2);
		} else {
			Navigator.State state = nav.poll();
			if (state.phase() != Navigator.Phase.RUNNING) {
				navStarted = false;
				setPhase(Phase.CHOP);
				return;
			}
		}
		if (phaseTicks > APPROACH_LIMIT_TICKS) {
			if (!base.equals(treeBase)) {
				giveUp(remaining(mc.level), "no way to the ground under them");
				return;
			}
			// cannot get there: leave this tree
			setPhase(Phase.PICK);
		}
	}

	private List<BlockPos> remaining(ClientLevel level) {
		List<BlockPos> left = new ArrayList<>();
		for (BlockPos pos : tree) {
			// a log pillar to climb on stands where the trunk was
			if (level.getBlockState(pos).is(log) && !pillar.contains(pos)) {
				left.add(pos);
			}
		}
		return left;
	}

	private static List<BlockPos> reachable(LocalPlayer player, List<BlockPos> logs) {
		Vec3 eye = player.getEyePosition();
		double reach = player.blockInteractionRange() - ActionRunner.REACH_MARGIN;
		List<BlockPos> result = new ArrayList<>();
		for (BlockPos pos : logs) {
			if (eye.distanceTo(Vec3.atCenterOf(pos)) <= reach) {
				result.add(pos);
			}
		}
		result.sort(Comparator.<BlockPos>comparingInt(BlockPos::getY).thenComparingDouble(p -> eye.distanceToSqr(Vec3.atCenterOf(p))));
		return result;
	}

	private void tickChop(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		List<BlockPos> left = remaining(level);
		if (left.isEmpty()) {
			setPhase(pillar.isEmpty() ? Phase.SWEEP : Phase.DESCEND);
			return;
		}
		if (System.nanoTime() - windDownAt > 0) {
			giveUp(left, "out of time");
			return;
		}
		if (ticks - lastProgressTick > CHOP_STALL_TICKS) {
			String why = "stuck: nothing came of " + (doing.isEmpty() ? "it" : doing) + " for " + CHOP_STALL_TICKS / 20 + " s";
			// a player stuck on one way up tries another: a pillar from the ground under or beside the lowest log left
			BlockPos other = stalls < MAX_STALLS && columns < MAX_COLUMNS && climbingSlot(player) >= 0 ? column(level, left, base) : null;
			if (other == null) {
				giveUp(left, why);
				return;
			}
			stalls++;
			columns++;
			nextColumn = other;
			PiAgentClient.LOG.info("pi-agent tree: {}; {} logs left, next up from {}", why, left.size(), other.toShortString());
			if (pillar.isEmpty()) {
				toNextColumn();
			} else {
				setPhase(Phase.DESCEND);
			}
			return;
		}
		if (climbing) {
			// mid-jump: place the block underfoot first (higher logs come into reach for a moment at the top of the jump)
			climb(mc, player, left);
			return;
		}
		if (digging != null) {
			// keep at the block being broken (a log, or leaves over the pillar) until it is gone or out of reach
			boolean gone = level.getBlockState(digging).isAir();
			if (!gone && reachable(player, List.of(digging)).size() == 1) {
				dig(mc, player, digging, false);
				return;
			}
			stopDigging(mc);
			if (gone) {
				lastProgressTick = ticks;
			}
		}
		List<BlockPos> inReach = reachable(player, left);
		if (!inReach.isEmpty()) {
			// standing still to cut (a held key from walking up would keep it moving or bouncing, and breaking in the air is slow)
			ActionRunner.releaseMovement(mc);
			digging = inSight(level, player, inReach);
			dig(mc, player, digging, true);
			return;
		}
		// nothing in reach: stand where the trunk was (its lowest log's spot), right under the rest
		boolean inColumn = player.blockPosition().getX() == base.getX() && player.blockPosition().getZ() == base.getZ();
		BlockPos highest = highestOver(left, player);
		boolean needsClimb = highest.getY() > Math.max(player.getEyeY(), base.getY() + player.getEyeHeight()) + 1;
		if (needsClimb && pillar.isEmpty() && climbingSlot(player) < 0 && fetchLogs(mc, player)) {
			// the logs cut so far are what it climbs on: pick them up first
			return;
		}
		if (!inColumn && pillar.isEmpty() && !free(level, base) && reapproaches < 3) {
			// the trunk's foot still stands out of reach (logs nearer to where it came from were cut first): closer first
			reapproaches++;
			setPhase(Phase.APPROACH);
			return;
		}
		if (!inColumn && toTrunk(mc, player)) {
			return;
		}
		ActionRunner.releaseMovement(mc);
		if (inColumn && highest.getY() > player.getEyeY() + 1 && pillar.size() < MAX_PILLAR) {
			climb(mc, player, left);
			return;
		}
		if (inColumn && climbingSlot(player) >= 0 && columns < MAX_COLUMNS) {
			// the rest is out of reach from this column (branches out to the side): down, and up again under them
			nextColumn = column(level, left, base);
			if (nextColumn != null) {
				columns++;
				PiAgentClient.LOG.info("pi-agent tree: {} logs out of reach from {}; next up from {}", left.size(), base.toShortString(), nextColumn.toShortString());
				if (pillar.isEmpty()) {
					toNextColumn();
				} else {
					setPhase(Phase.DESCEND);
				}
				return;
			}
		}
		giveUp(left, climbingSlot(player) < 0 ? "nothing to climb with (dirt, cobblestone, planks or logs)"
			: !inColumn && trunkProblem != null ? "could not get onto the trunk's spot: " + trunkProblem : "out of reach");
	}

	/**
	 * What to break next of the logs in reach (lowest first): the first a player could put the crosshair on; when every
	 * one is behind something, the leaves (or a log of this tree) in the way of the first. A break through a block in the
	 * way makes no progress: the needles of a short giant spruce hang to the ground round its trunk, and cutting the logs
	 * behind them stalled until the felling gave up "stuck", most of the tree left standing.
	 */
	private BlockPos inSight(ClientLevel level, LocalPlayer player, List<BlockPos> inReach) {
		for (BlockPos pos : inReach) {
			if (Reach.blockingSight(level, player, pos) == null) {
				return pos;
			}
		}
		BlockPos first = inReach.get(0);
		BlockPos blocking = Reach.blockingSight(level, player, first);
		BlockState state = level.getBlockState(blocking);
		return (state.is(BlockTags.LEAVES) || state.is(log)) && reachable(player, List.of(blocking)).size() == 1 ? blocking : first;
	}

	/** The highest log left within reach across of the column it climbs (all of them when none is). */
	private BlockPos highestOver(List<BlockPos> left, LocalPlayer player) {
		double across = player.blockInteractionRange() + 1;
		return left.stream().filter(pos -> Math.hypot(pos.getX() - base.getX(), pos.getZ() - base.getZ()) <= across).max(Comparator.comparingInt(BlockPos::getY))
			.orElseGet(() -> left.stream().max(Comparator.comparingInt(BlockPos::getY)).orElseThrow());
	}

	/** Pillars put up for one tree at most: its trunk's and some under branches out of reach from it. */
	private static final int MAX_COLUMNS = 6;
	private int columns;
	/** Times a tree's felling made no progress and went on up another way (a few a tree, then it gives up). */
	private static final int MAX_STALLS = 2;
	private int stalls;
	/** What it was last doing to the tree, said when that makes no progress. */
	private String doing = "";
	/** Walks back toward the trunk's foot after cutting what was in reach before it (a few a tree). */
	private int reapproaches;
	/** Where to stand next to climb to the logs the last pillar did not reach; null when none. */
	private BlockPos nextColumn;

	private void toNextColumn() {
		base = nextColumn;
		nextColumn = null;
		trunkFailed = false;
		trunkProblem = null;
		trunkTicks = 0;
		setPhase(Phase.APPROACH);
	}

	/**
	 * A spot on the ground to put a pillar up from to the lowest log left: right under it, else beside it, with nothing
	 * but leaves and the tree's own logs between (which come off on the way up), and not in the column {@code skip}
	 * (the one just climbed; null for none); null when there is none.
	 */
	private BlockPos column(ClientLevel level, List<BlockPos> left, BlockPos skip) {
		List<BlockPos> logs = left.stream().sorted(Comparator.<BlockPos>comparingInt(BlockPos::getY).thenComparingDouble(pos -> pos.distSqr(base))).toList();
		int[][] offsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
		for (BlockPos log : logs) {
			for (int[] offset : offsets) {
				if (skip != null && log.getX() + offset[0] == skip.getX() && log.getZ() + offset[1] == skip.getZ()) {
					continue;
				}
				BlockPos stand = groundUnder(level, log.offset(offset[0], offset[0] == 0 && offset[1] == 0 ? -1 : 0, offset[1]), log.getY() - MAX_PILLAR - 3);
				if (stand != null) {
					return stand;
				}
			}
		}
		return null;
	}

	/** The spot to stand on the first solid ground below {@code from} (leaves and the tree's logs are passed through), or null. */
	private BlockPos groundUnder(ClientLevel level, BlockPos from, int lowest) {
		for (BlockPos pos = from; pos.getY() >= lowest; pos = pos.below()) {
			BlockState state = level.getBlockState(pos);
			if (free(level, pos) || state.is(BlockTags.LEAVES) || state.is(log)) {
				continue;
			}
			BlockPos stand = pos.above();
			// a block can go where the pillar starts: not where a sapling or a flower stands (a sapling planted under logs
			// left hanging took the pillar's place, and every jump there placed nothing until the felling gave up "stuck");
			// leaves over it are broken on the way up, as they are over the trunk's own spot
			BlockState over = level.getBlockState(stand.above());
			return free(level, stand) && (free(level, stand.above()) || over.is(BlockTags.LEAVES)) && level.getBlockState(stand).canBeReplaced()
				&& level.getFluidState(stand).isEmpty() && level.getFluidState(pos).isEmpty() && !pillar.contains(pos) ? stand : null;
		}
		return null;
	}

	/**
	 * Gets onto the trunk's spot (where its lowest log stood, or the top of its pillar), stepping up or round as
	 * pathfinding finds; true while on the way. False when it cannot (the spot is not free or has nothing under it, or
	 * there is no way there).
	 */
	private boolean toTrunk(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		BlockPos spot = new BlockPos(base.getX(), pillarTopY() + 1, base.getZ());
		if (trunkFailed || !free(level, spot) || !free(level, spot.above()) || free(level, spot.below())) {
			return false;
		}
		Navigator nav = runner.navigator();
		doing = "getting onto the trunk's spot at " + spot.toShortString();
		boolean sameLevel = Math.abs(player.getY() - spot.getY()) < 0.5 && player.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 2.5;
		if (nav == null || sameLevel) {
			// a step away on the same level (or slid to the edge of its pillar): walk in
			if (++trunkTicks > TRUNK_TICKS) {
				trunkFailed = true;
				return false;
			}
			walkThroughLeaves(mc, player, Vec3.atBottomCenterOf(spot), 0.15);
			return true;
		}
		if (!navStarted) {
			navStarted = true;
			nav.goTo(spot, 0);
			return true;
		}
		Navigator.State state = nav.poll();
		if (state.phase() == Navigator.Phase.RUNNING) {
			lastProgressTick = ticks;
			return true;
		}
		navStarted = false;
		if (state.phase() == Navigator.Phase.FAILED) {
			trunkFailed = true;
			trunkProblem = state.message();
			return false;
		}
		// there: pathfinding lets go of the keys (a jump held from stepping up would keep it bouncing, digging slowly)
		nav.cancel();
		ActionRunner.releaseMovement(mc);
		return true;
	}

	/** Walks over the nearest log lying around the tree; false when there is none (or it has tried long enough). */
	private boolean fetchLogs(Minecraft mc, LocalPlayer player) {
		ItemEntity nearest = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(treeBase).inflate(SWEEP_RADIUS, 12, SWEEP_RADIUS), ItemEntity::isAlive)) {
			if (item.getItem().is(net.minecraft.tags.ItemTags.LOGS) && !fetchSkipped.contains(item.getId())
				&& (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		if (nearest == null) {
			return false;
		}
		if (nearest.getId() != fetching) {
			fetching = nearest.getId();
			fetchTicks = 0;
			cancelNav();
		}
		if (++fetchTicks > FETCH_TICKS) {
			fetchSkipped.add(nearest.getId());
			cancelNav();
			return true;
		}
		lastProgressTick = ticks;
		Vec3 to = nearest.position();
		Navigator nav = runner.navigator();
		if (nav == null || (Math.abs(to.y - player.getY()) < 1.2 && fetchTicks < FETCH_TICKS / 2 && Guardian.safeToward(mc.level, player, to.subtract(player.position())))) {
			cancelNav();
			walkThroughLeaves(mc, player, to, 0.2);
		} else if (!navStarted || nav.poll().phase() != Navigator.Phase.RUNNING) {
			navStarted = true;
			nav.goTo(nearest.blockPosition(), 1);
		}
		return true;
	}

	private static final int TRUNK_TICKS = 60;
	/** How far from the middle of the trunk's spot, and how fast, it may be when it jumps to place a pillar block. */
	private static final double CENTERED = 0.25;
	private static final double STILL = 0.03;
	private static final int FETCH_TICKS = 200;
	private boolean trunkFailed;
	private String trunkProblem;
	private int trunkTicks;
	private int fetching = -1;
	private int fetchTicks;
	private final Set<Integer> fetchSkipped = new HashSet<>();

	private void giveUp(List<BlockPos> left, String why) {
		leftOutOfReach += left.size();
		leftUp.add(new LeftUp(List.copyOf(left), why));
		stopReason = why;
		setPhase(pillar.isEmpty() ? Phase.SWEEP : Phase.DESCEND);
	}

	/** Logs of a tree left up in it, and why. */
	private record LeftUp(List<BlockPos> logs, String why) {
	}

	private final List<LeftUp> leftUp = new ArrayList<>();

	/** Where logs are, short: each column of them as "x y z", or "x y1..y2 z" for a run of them one above the other (the first few). */
	private static String where(List<BlockPos> logs) {
		List<BlockPos> sorted = logs.stream().sorted(Comparator.<BlockPos>comparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ).thenComparingInt(BlockPos::getY)).toList();
		List<String> runs = new ArrayList<>();
		for (int i = 0; i < sorted.size(); ) {
			BlockPos first = sorted.get(i);
			int j = i;
			while (j + 1 < sorted.size() && sorted.get(j + 1).getX() == first.getX() && sorted.get(j + 1).getZ() == first.getZ()
				&& sorted.get(j + 1).getY() == sorted.get(j).getY() + 1) {
				j++;
			}
			int top = sorted.get(j).getY();
			runs.add(first.getX() + " " + (top == first.getY() ? String.valueOf(top) : first.getY() + ".." + top) + " " + first.getZ());
			i = j + 1;
		}
		return runs.size() <= 8 ? String.join(", ", runs) : String.join(", ", runs.subList(0, 8)) + " and " + (runs.size() - 8) + " more";
	}

	/** One step up the trunk's spot: clear what is overhead, then jump and place a block underfoot. */
	private void climb(Minecraft mc, LocalPlayer player, List<BlockPos> left) {
		ClientLevel level = mc.level;
		while (!pillar.isEmpty() && free(level, pillar.get(pillar.size() - 1))) {
			// a block the server turned down (it still had the player in the way: a lagging server, "standing on air -
			// force-sending blocks below" in its log) comes back as air: the pillar is one lower, and the next jump puts it
			// in again (else every jump from the block under it fell short of the one over it, until "stuck")
			pillar.remove(pillar.size() - 1);
		}
		BlockPos feet = player.blockPosition();
		BlockPos overhead = feet.above(2);
		if (free(level, overhead)) {
			// the block over that too: under it the jump stops short, the block going in a tick before the server has the
			// player clear of it (a pillar beside a spruce, under its leaves, stood still 10 s in a test run)
			overhead = feet.above(3);
		}
		if (!free(level, overhead) && (!climbing || player.onGround())) {
			// leaves (or a log of another tree) in the way of the jump
			mc.options.keyJump.setDown(false);
			climbing = false;
			digging = overhead;
			dig(mc, player, overhead, true);
			return;
		}
		int slot = climbingSlot(player);
		if (slot < 0) {
			giveUp(left, "nothing to climb with (dirt, cobblestone, planks or logs)");
			return;
		}
		BlockPos place = new BlockPos(base.getX(), pillarTopY() + 1, base.getZ());
		BlockState there = level.getBlockState(place);
		if (!there.canBeReplaced() && free(level, place)) {
			// a sapling or a flower where the pillar starts takes no block: up from beside it instead
			String what = BuiltInRegistries.BLOCK.getKey(there.getBlock()).getPath() + " at " + place.toShortString();
			BlockPos other = pillar.isEmpty() && columns < MAX_COLUMNS ? column(level, left, base) : null;
			if (other == null) {
				giveUp(left, "no block can go under its feet to climb on (" + what + ")");
				return;
			}
			PiAgentClient.LOG.info("pi-agent tree: {} where the pillar would start; up from {}", what, other.toShortString());
			columns++;
			nextColumn = other;
			toNextColumn();
			return;
		}
		if (!climbing) {
			// jump from the middle of the spot, standing still: a jump that drifts lands beside the pillar
			Vec3 middle = new Vec3(base.getX() + 0.5, player.getY(), base.getZ() + 0.5);
			double off = Math.hypot(middle.x - player.getX(), middle.z - player.getZ());
			double speed = player.getDeltaMovement().horizontalDistance();
			if (off > CENTERED || speed > STILL) {
				doing = "getting still in the middle of " + place.toShortString() + " to jump";
				mc.options.keyJump.setDown(false);
				if (off > CENTERED) {
					ActionRunner.walkToward(mc, player, middle, CENTERED / 2);
				} else {
					ActionRunner.releaseMovement(mc);
				}
				return;
			}
		}
		if (!ItemStack.isSameItem(player.getMainHandItem(), player.getInventory().getItem(slot))) {
			Inventories.holdInMainHand(mc, player, slot);
		}
		doing = "jumping to put " + BuiltInRegistries.ITEM.getKey(player.getInventory().getItem(slot).getItem()).getPath() + " under itself at " + place.toShortString();
		player.setXRot(90.0F);
		mc.options.keyJump.setDown(true);
		climbing = true;
		if (player.getY() >= place.getY() + 1.05 && level.getBlockState(place).canBeReplaced()) {
			BlockPos below = place.below();
			Vec3 hit = new Vec3(below.getX() + 0.5, below.getY() + 1.0, below.getZ() + 0.5);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, below, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
		if (!level.getBlockState(place).getCollisionShape(level, place).isEmpty()) {
			pillar.add(place);
			// listed as it goes up: a client closed or crashed up the tree still owes it
			Litter litter = PiAgentClient.litter();
			if (litter != null) {
				litter.add(level, place, level.getBlockState(place).getBlock(), "tree-felling pillar");
			}
			mc.options.keyJump.setDown(false);
			climbing = false;
			lastProgressTick = ticks;
		}
	}

	/**
	 * What to climb on: scaffold blocks first, else logs (the ones being cut do: they come back down with the pillar,
	 * and the tree is finished instead of left hanging).
	 */
	private static int climbingSlot(LocalPlayer player) {
		int slot = Inventories.scaffoldBlock(player, 1, true);
		return slot >= 0 ? slot : Inventories.find(player, stack -> stack.is(net.minecraft.tags.ItemTags.LOGS));
	}

	/** Top of the pillar so far (the ground under the trunk before the first block). */
	private int pillarTopY() {
		return pillar.isEmpty() ? base.getY() - 1 : pillar.get(pillar.size() - 1).getY();
	}

	/** Pillar blocks still standing go on the bot's list of things to take away later ({@link Litter}). */
	private void leavePillar(Minecraft mc) {
		Litter litter = PiAgentClient.litter();
		if (litter != null && mc.level != null) {
			for (BlockPos pos : pillar) {
				if (!mc.level.getBlockState(pos).isAir()) {
					litter.add(mc.level, pos, mc.level.getBlockState(pos).getBlock(), "tree-felling pillar");
				}
			}
		}
		pillar.clear();
	}

	/** Break the pillar block underfoot, top down, and drop onto the next one. */
	private void tickDescend(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		while (!pillar.isEmpty() && level.getBlockState(pillar.get(pillar.size() - 1)).isAir()) {
			pillar.remove(pillar.size() - 1);
			stopDigging(mc);
			lastProgressTick = ticks;
		}
		if (pillar.isEmpty()) {
			if (player.onGround()) {
				if (nextColumn != null) {
					toNextColumn();
				} else {
					setPhase(Phase.SWEEP);
				}
			}
			return;
		}
		if (ticks - lastProgressTick > CHOP_STALL_TICKS) {
			// cannot take it down (knocked off it, say): leave the rest for the clean-up
			stopReason = "left " + pillar.size() + " pillar blocks";
			if (nextColumn != null) {
				List<BlockPos> left = remaining(level);
				leftOutOfReach += left.size();
				leftUp.add(new LeftUp(List.copyOf(left), "could not take the pillar down to climb again from " + nextColumn.toShortString()));
				nextColumn = null;
			}
			leavePillar(mc);
			setPhase(Phase.SWEEP);
			return;
		}
		BlockPos top = pillar.get(pillar.size() - 1);
		if (!player.onGround()) {
			return;
		}
		if (digging == null || !digging.equals(top)) {
			// logs that fell onto the leaves within reach: the leaves under them broken, so they drop to the ground to be picked up
			BlockPos leaf = leavesUnderLogs(level, player);
			if (leaf != null) {
				dig(mc, player, leaf, !leaf.equals(digging));
				digging = leaf;
				lastProgressTick = ticks;
				return;
			}
		}
		dig(mc, player, top, !top.equals(digging));
		digging = top;
	}

	/**
	 * The nearest leaves within the game's reach that a log of this tree lies on, or null: any block of leaves under the
	 * item (one lying across the edge between two rests on both, and stays up while either is there), as far as the
	 * game lets a player break (a log settled just past the reach kept back for walking is still knocked down).
	 */
	private BlockPos leavesUnderLogs(ClientLevel level, LocalPlayer player) {
		double reach = player.blockInteractionRange();
		Vec3 eye = player.getEyePosition();
		BlockPos nearest = null;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(reach), entity -> entity.isAlive() && entity.getItem().is(logItem))) {
			net.minecraft.world.phys.AABB box = item.getBoundingBox();
			int y = net.minecraft.util.Mth.floor(item.getY() - 0.1);
			for (int x = net.minecraft.util.Mth.floor(box.minX); x <= net.minecraft.util.Mth.floor(box.maxX); x++) {
				for (int z = net.minecraft.util.Mth.floor(box.minZ); z <= net.minecraft.util.Mth.floor(box.maxZ); z++) {
					BlockPos under = new BlockPos(x, y, z);
					if (level.getBlockState(under).is(BlockTags.LEAVES) && eye.distanceTo(Vec3.atCenterOf(under)) <= reach
						&& (nearest == null || eye.distanceToSqr(Vec3.atCenterOf(under)) < eye.distanceToSqr(Vec3.atCenterOf(nearest)))) {
						nearest = under;
					}
				}
			}
		}
		return nearest;
	}

	// ---- afterwards -------------------------------------------------------------------------------------------------

	/** Pick up logs, saplings, apples, sticks and scaffold blocks lying around the tree (a bigger tree drops more, further out). */
	private void tickSweep(Minecraft mc, LocalPlayer player) {
		ItemEntity nearest = null;
		Vec3 center = Vec3.atBottomCenterOf(treeBase);
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(treeBase).inflate(SWEEP_RADIUS, 12, SWEEP_RADIUS),
			ItemEntity::isAlive)) {
			if (wanted(item) && !noWayTo(item) && item.position().distanceTo(center) <= SWEEP_RADIUS + 4
				&& (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		if (nearest == null || phaseTicks > SWEEP_LIMIT_TICKS + 4 * tree.size()) {
			noWayTo.clear();
			sweepingFor = -1;
			setPhase(Phase.REPLANT);
			return;
		}
		Vec3 to = nearest.position();
		BlockPos rest = BlockPos.containing(to.x, to.y - 0.1, to.z);
		if (mc.level.getBlockState(rest).is(BlockTags.LEAVES) && to.y - player.getY() >= 1.2) {
			// up on the needles (a short giant spruce's hang to the ground round its trunk): knocked down by breaking the
			// needles under it from below, as a player does, rather than climbed to over the canopy (and left up there)
			BlockPos leaf = player.getEyePosition().distanceTo(Vec3.atCenterOf(rest)) <= player.blockInteractionRange() ? rest : null;
			BlockPos blocking = leaf == null ? null : Reach.blockingSight(mc.level, player, leaf);
			if (blocking != null) {
				leaf = mc.level.getBlockState(blocking).is(BlockTags.LEAVES) ? blocking : null;
			}
			if (leaf != null) {
				cancelNav();
				ActionRunner.releaseMovement(mc);
				dig(mc, player, leaf, !leaf.equals(digging));
				digging = leaf;
				return;
			}
			if (!nearest.getItem().is(logItem)) {
				noWayTo.put(nearest.getId(), to);
				return;
			}
		}
		if (Math.abs(to.y - player.getY()) < 1.2 && Guardian.safeToward(mc.level, player, to.subtract(player.position()))) {
			cancelNav();
			walkThroughLeaves(mc, player, to, 0.2);
			return;
		}
		Navigator nav = runner.navigator();
		if (nav == null) {
			return;
		}
		if (navStarted && sweepingFor == nearest.getId() && nav.poll().phase() == Navigator.Phase.FAILED) {
			// no walkable way to it (up on the leaves): the rest first
			noWayTo.put(nearest.getId(), sweepingTo);
			cancelNav();
			return;
		}
		if (!navStarted || sweepingFor != nearest.getId() || nav.poll().phase() != Navigator.Phase.RUNNING) {
			navStarted = true;
			sweepingFor = nearest.getId();
			sweepingTo = to;
			nav.goTo(nearest.blockPosition(), 1);
		}
	}

	/** The item the sweep is walking to and where it lay then, the items it found no way to (and where), and logs left lying. */
	private int sweepingFor = -1;
	private Vec3 sweepingTo = Vec3.ZERO;
	private final Map<Integer, Vec3> noWayTo = new HashMap<>();
	private int leftLying;

	/** No way was found to the item where it is now: one that was still falling, or was knocked down since, is another matter. */
	private boolean noWayTo(ItemEntity item) {
		Vec3 where = noWayTo.get(item.getId());
		return where != null && where.distanceToSqr(item.position()) < 0.25;
	}

	private boolean wanted(ItemEntity entity) {
		Housekeeping housekeeping = runner.housekeeping();
		if (housekeeping != null && housekeeping.recentlyThrown(entity)) {
			return false;
		}
		var stack = entity.getItem();
		return stack.is(logItem) || (sapling != null && stack.is(sapling)) || stack.is(Items.APPLE) || stack.is(Items.STICK) || Inventories.isScaffold(stack);
	}

	/** Plant saplings where the trunk stood (four in a square for a trunk two wide), as many as are carried and the ground takes. */
	private void tickReplant(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		if (comingDown(mc, player)) {
			return;
		}
		List<BlockPos> spots = trunkSpots.stream().filter(spot -> !planted(level, spot)).toList();
		boolean possible = Habits.replant && sapling != null && Inventories.count(player, sapling) > 0 && sapling instanceof BlockItem item && !spots.isEmpty()
			&& spots.stream().anyMatch(spot -> item.getBlock().defaultBlockState().canSurvive(level, spot) && level.getBlockState(spot).isAir());
		if (!possible || phaseTicks > 300) {
			endReplant(level, player);
			return;
		}
		BlockItem item = (BlockItem)sapling;
		BlockPos spot = spots.stream().filter(pos -> item.getBlock().defaultBlockState().canSurvive(level, pos) && level.getBlockState(pos).isAir()).findFirst().orElseThrow();
		BlockPos ground = spot.below();
		Vec3 hit = new Vec3(ground.getX() + 0.5, ground.getY() + 1.0, ground.getZ() + 0.5);
		double reach = player.blockInteractionRange() - ActionRunner.REACH_MARGIN;
		// close enough to every spot, and not standing on any of them
		Vec3 middle = trunkSpots.stream().map(pos -> new Vec3(pos.getX() + 0.5, ground.getY() + 1.0, pos.getZ() + 0.5)).reduce(Vec3.ZERO, Vec3::add).scale(1.0 / trunkSpots.size());
		boolean onSpot = trunkSpots.stream().anyMatch(pos -> player.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(pos)));
		double out = trunkSpots.size() > 1 ? 2.2 : 1.5;
		if (player.getEyePosition().distanceTo(hit) > reach || onSpot || player.position().subtract(middle).horizontalDistance() < out - 0.6) {
			Vec3 away = player.position().subtract(middle).multiply(1, 0, 1);
			Vec3 stand = middle.add(away.lengthSqr() < 0.01 ? new Vec3(out, 0, 0) : away.normalize().scale(out));
			// through the needles a short giant spruce leaves hanging to the ground round its trunk, not up onto them
			walkThroughLeaves(mc, player, stand, 0.3);
			return;
		}
		ActionRunner.releaseMovement(mc);
		if (phaseTicks % 10 == 1) {
			Inventories.holdInMainHand(mc, player, sapling);
			player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, ground, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
	}

	/**
	 * Up on the leaves after the sweep (a log fetched from the needles of a short giant spruce, 11 blocks up in a test
	 * run; or one block up on the needles round the trunk): back down to the ground by the trunk first, as a player comes
	 * down to plant, rather than ending up there: by pathfinding from high up, and from a block of leaves just above the
	 * ground by breaking it underfoot. True while on the way (a while at most, once a tree).
	 */
	private boolean comingDown(Minecraft mc, LocalPlayer player) {
		if (player.getY() <= treeBase.getY() + 0.5 || downTicks > APPROACH_LIMIT_TICKS) {
			return false;
		}
		Navigator nav = runner.navigator();
		if (player.getY() > treeBase.getY() + 1.5 && nav != null && !downWalked) {
			downTicks++;
			phaseTicks = 0;
			if (!navStarted) {
				navStarted = true;
				nav.goTo(treeBase, 2);
				return true;
			}
			if (nav.poll().phase() == Navigator.Phase.RUNNING) {
				return true;
			}
			cancelNav();
			downWalked = true;
		}
		BlockPos under = player.blockPosition().below();
		if (!player.onGround() || !mc.level.getBlockState(under).is(BlockTags.LEAVES)) {
			return false;
		}
		downTicks++;
		phaseTicks = 0;
		ActionRunner.releaseMovement(mc);
		dig(mc, player, under, !under.equals(digging));
		digging = under;
		return true;
	}

	private boolean downWalked;

	private int downTicks;

	private static boolean planted(ClientLevel level, BlockPos spot) {
		return level.getBlockState(spot).is(BlockTags.SAPLINGS) || level.getBlockState(spot).is(Blocks.MANGROVE_PROPAGULE);
	}

	/** Counts what was planted for this tree (and, for a trunk two wide, notes fewer than the four it grows from) and goes on. */
	private void endReplant(ClientLevel level, LocalPlayer player) {
		// counted here, not as the sweep ends: a log it found no way to is often picked up on the way to plant
		leftLying += level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(treeBase).inflate(SWEEP_RADIUS, MAX_PILLAR + 4, SWEEP_RADIUS),
			item -> item.isAlive() && item.getItem().is(logItem)).stream().mapToInt(item -> item.getItem().getCount()).sum();
		int planted = (int)trunkSpots.stream().filter(spot -> planted(level, spot)).count();
		replanted += planted;
		if (planted > 0 && trunkSpots.size() == 4 && planted < 4) {
			fewerPlanted = planted + " of the 4 in a square that a tree with a trunk two wide grows from; " + Inventories.count(player, sapling) + " more "
				+ BuiltInRegistries.ITEM.getKey(sapling).getPath() + " carried";
		}
		nextTree();
	}

	/** Where the trunk stood: its lowest log's spot, or the four of a trunk two wide. */
	private List<BlockPos> trunkSpots = List.of();
	/** The last tree two wide replanted with fewer than four saplings: what was planted. */
	private String fewerPlanted;

	/** The spots of the trunk at its foot: the four of a square of logs at the lowest log's height, else the lowest log's own. */
	private static List<BlockPos> trunkSpots(List<BlockPos> tree, BlockPos base) {
		Set<BlockPos> logs = new HashSet<>(tree);
		for (int sx = -1; sx <= 0; sx++) {
			for (int sz = -1; sz <= 0; sz++) {
				BlockPos corner = base.offset(sx, 0, sz);
				List<BlockPos> square = List.of(corner, corner.east(), corner.south(), corner.south().east());
				if (square.stream().allMatch(spot -> logs.contains(spot) || logs.contains(spot.above()))) {
					return square.stream().map(spot -> logs.contains(spot) ? spot : spot.above()).toList();
				}
			}
		}
		return List.of(base);
	}

	private void nextTree() {
		trees++;
		setPhase(Phase.PICK);
	}

	private ActionResult finish(LocalPlayer player, String why) {
		int collected = collected(player);
		String id = BuiltInRegistries.ITEM.getKey(logItem).toString();
		JsonObject data = new JsonObject();
		data.addProperty("item", id);
		data.addProperty("collected", collected);
		data.addProperty("trees", trees);
		data.addProperty("replanted", replanted);
		if (leftOutOfReach > 0) {
			data.addProperty("leftOutOfReach", leftOutOfReach);
		}
		StringBuilder message = new StringBuilder("collected " + collected + " " + id + " from " + trees + " tree" + (trees == 1 ? "" : "s"));
		if (replanted > 0) {
			message.append(", planted ").append(replanted).append(" sapling").append(replanted == 1 ? "" : "s");
		}
		if (fewerPlanted != null) {
			message.append(" (").append(fewerPlanted).append(")");
		}
		if (leftOutOfReach > 0) {
			message.append("; left ").append(leftOutOfReach).append(" log").append(leftOutOfReach == 1 ? "" : "s").append(" up ")
				.append(leftUp.size() == 1 ? "a tree " : leftUp.size() + " trees: ");
			com.google.gson.JsonArray up = new com.google.gson.JsonArray();
			List<String> parts = new ArrayList<>();
			for (LeftUp tree : leftUp) {
				parts.add((leftUp.size() == 1 ? "" : tree.logs().size() + " ") + "at " + where(tree.logs()) + " (" + tree.why() + ")");
				JsonObject entry = new JsonObject();
				entry.addProperty("logs", tree.logs().size());
				entry.addProperty("at", where(tree.logs()));
				entry.addProperty("why", tree.why());
				up.add(entry);
			}
			message.append(String.join("; ", parts));
			data.add("leftUp", up);
		}
		if (leftLying > 0) {
			data.addProperty("leftLying", leftLying);
			message.append("; ").append(leftLying).append(" log").append(leftLying == 1 ? "" : "s").append(" left lying around the tree, not picked up");
		}
		if (collected <= 0) {
			return ActionResult.fail(action.type(), "could not collect any " + id + (why == null ? "" : ": " + why), data);
		}
		if (collected < action.count() && why != null) {
			message.append(" (").append(collected).append(" of ").append(action.count()).append(": ").append(why).append(")");
		}
		return ActionResult.ok(action.type(), message.toString(), data);
	}

	// ---- body -------------------------------------------------------------------------------------------------------

	private static boolean free(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	/**
	 * Walks straight toward {@code to}, first breaking leaves in the way at the feet or the head (a canopy hanging low
	 * round a trunk, where the logs cut drop), as a player pushes through foliage.
	 */
	private void walkThroughLeaves(Minecraft mc, LocalPlayer player, Vec3 to, double range) {
		BlockPos leaf = leavesAhead(mc.level, player, to);
		if (leaf != null) {
			ActionRunner.releaseMovement(mc);
			dig(mc, player, leaf, !leaf.equals(digging));
			digging = leaf;
			lastProgressTick = ticks;
			return;
		}
		if (digging != null && mc.level.getBlockState(digging).is(BlockTags.LEAVES)) {
			stopDigging(mc);
		}
		ActionRunner.walkToward(mc, player, to, range);
	}

	/** The first leaves the body would run into within a step along the straight way to {@code to} (not in an area it protects), or null. */
	private static BlockPos leavesAhead(ClientLevel level, LocalPlayer player, Vec3 to) {
		Vec3 from = player.position();
		Vec3 flat = new Vec3(to.x - from.x, 0, to.z - from.z);
		double length = flat.length();
		if (length < 0.05) {
			return null;
		}
		Vec3 step = flat.normalize();
		net.minecraft.world.phys.AABB body = player.getBoundingBox().deflate(0.01);
		for (double d = 0.25; d <= Math.min(length, 1.0) + 0.25; d += 0.25) {
			net.minecraft.world.phys.AABB moved = body.move(step.scale(d));
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(moved.minX, moved.minY, moved.minZ), BlockPos.containing(moved.maxX, moved.maxY, moved.maxZ))) {
				if (level.getBlockState(pos).is(BlockTags.LEAVES) && !free(level, pos) && Areas.protecting(pos) == null) {
					return pos.immutable();
				}
			}
		}
		return null;
	}

	/** Breaks a block like holding the attack key, with the best tool carried for it. */
	private void dig(Minecraft mc, LocalPlayer player, BlockPos pos, boolean start) {
		BlockState state = mc.level.getBlockState(pos);
		doing = "breaking " + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath() + " at " + pos.toShortString();
		Vec3 center = Vec3.atCenterOf(pos);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (start) {
			int tool = Inventories.bestTool(player, state);
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			} else {
				Inventories.sparePoorTool(player, state);
			}
			mc.gameMode.startDestroyBlock(pos, face);
		} else {
			mc.gameMode.continueDestroyBlock(pos, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	private void stopDigging(Minecraft mc) {
		if (digging != null && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		digging = null;
	}

	private void cancelNav() {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
	}

	@Override
	public void stop(Minecraft mc) {
		leavePillar(mc);
		stopDigging(mc);
		cancelNav();
		mc.options.keyJump.setDown(false);
		ActionRunner.releaseMovement(mc);
	}
}
