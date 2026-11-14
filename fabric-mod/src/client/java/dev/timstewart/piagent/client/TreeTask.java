package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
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
 * first when they are lying around), and the pillar is broken again on the way down. Then it picks up the drops and plants
 * a sapling where the tree stood if it carries one. Only natural trees (logs with natural leaves, or nether wart
 * blocks, around them), so a log house is never taken for a tree. It finishes every tree it starts, so it may bring
 * more logs than asked for.
 */
final class TreeTask implements Task {
	private enum Phase { PICK, APPROACH, CHOP, DESCEND, SWEEP, REPLANT }

	private static final int MAX_TREE_LOGS = 128;
	private static final int MAX_PILLAR = 20;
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
				pillar.clear();
				trunkFailed = false;
				trunkProblem = null;
				trunkTicks = 0;
				fetching = -1;
				fetchSkipped.clear();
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
		if (System.nanoTime() - windDownAt > 0 || ticks - lastProgressTick > CHOP_STALL_TICKS) {
			giveUp(left, System.nanoTime() - windDownAt > 0 ? "out of time" : "stuck");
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
			digging = inReach.get(0);
			dig(mc, player, digging, true);
			return;
		}
		// nothing in reach: stand where the trunk was (its lowest log's spot), right under the rest
		boolean inColumn = player.blockPosition().getX() == base.getX() && player.blockPosition().getZ() == base.getZ();
		BlockPos highest = left.stream().max(Comparator.comparingInt(BlockPos::getY)).orElseThrow();
		boolean needsClimb = highest.getY() > Math.max(player.getEyeY(), base.getY() + player.getEyeHeight()) + 1;
		if (needsClimb && pillar.isEmpty() && climbingSlot(player) < 0 && fetchLogs(mc, player)) {
			// the logs cut so far are what it climbs on: pick them up first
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
		giveUp(left, climbingSlot(player) < 0 ? "nothing to climb with (dirt, cobblestone, planks or logs)"
			: !inColumn && trunkProblem != null ? "could not get onto the trunk's spot: " + trunkProblem : "out of reach");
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
		boolean sameLevel = Math.abs(player.getY() - spot.getY()) < 0.5 && player.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 2.5;
		if (nav == null || sameLevel) {
			// a step away on the same level (or slid to the edge of its pillar): walk in
			if (++trunkTicks > TRUNK_TICKS) {
				trunkFailed = true;
				return false;
			}
			ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(spot), 0.15);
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
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(base).inflate(SWEEP_RADIUS, 12, SWEEP_RADIUS), ItemEntity::isAlive)) {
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
			ActionRunner.walkToward(mc, player, to, 0.2);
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
		stopReason = why;
		setPhase(pillar.isEmpty() ? Phase.SWEEP : Phase.DESCEND);
	}

	/** One step up the trunk's spot: clear what is overhead, then jump and place a block underfoot. */
	private void climb(Minecraft mc, LocalPlayer player, List<BlockPos> left) {
		ClientLevel level = mc.level;
		BlockPos feet = player.blockPosition();
		BlockPos overhead = feet.above(2);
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
		if (!climbing) {
			// jump from the middle of the spot, standing still: a jump that drifts lands beside the pillar
			Vec3 middle = new Vec3(base.getX() + 0.5, player.getY(), base.getZ() + 0.5);
			double off = Math.hypot(middle.x - player.getX(), middle.z - player.getZ());
			double speed = player.getDeltaMovement().horizontalDistance();
			if (off > CENTERED || speed > STILL) {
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
		player.setXRot(90.0F);
		mc.options.keyJump.setDown(true);
		climbing = true;
		BlockPos place = new BlockPos(base.getX(), pillarTopY() + 1, base.getZ());
		if (player.getY() >= place.getY() + 1.05 && level.getBlockState(place).canBeReplaced()) {
			BlockPos below = place.below();
			Vec3 hit = new Vec3(below.getX() + 0.5, below.getY() + 1.0, below.getZ() + 0.5);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, below, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
		if (!level.getBlockState(place).getCollisionShape(level, place).isEmpty()) {
			pillar.add(place);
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
				setPhase(Phase.SWEEP);
			}
			return;
		}
		if (ticks - lastProgressTick > CHOP_STALL_TICKS) {
			// cannot take it down (knocked off it, say): leave the rest for the clean-up
			stopReason = "left " + pillar.size() + " pillar blocks";
			leavePillar(mc);
			setPhase(Phase.SWEEP);
			return;
		}
		BlockPos top = pillar.get(pillar.size() - 1);
		if (!player.onGround()) {
			return;
		}
		dig(mc, player, top, !top.equals(digging));
		digging = top;
	}

	// ---- afterwards -------------------------------------------------------------------------------------------------

	/** Pick up logs, saplings, apples, sticks and scaffold blocks lying around the tree. */
	private void tickSweep(Minecraft mc, LocalPlayer player) {
		ItemEntity nearest = null;
		Vec3 center = Vec3.atBottomCenterOf(base);
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(base).inflate(SWEEP_RADIUS, 12, SWEEP_RADIUS),
			ItemEntity::isAlive)) {
			if (wanted(item) && item.position().distanceTo(center) <= SWEEP_RADIUS + 4
				&& (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		if (nearest == null || phaseTicks > SWEEP_LIMIT_TICKS) {
			setPhase(Phase.REPLANT);
			return;
		}
		Vec3 to = nearest.position();
		if (Math.abs(to.y - player.getY()) < 1.2 && Guardian.safeToward(mc.level, player, to.subtract(player.position()))) {
			cancelNav();
			ActionRunner.walkToward(mc, player, to, 0.2);
			return;
		}
		Navigator nav = runner.navigator();
		if (nav != null && (!navStarted || nav.poll().phase() != Navigator.Phase.RUNNING)) {
			navStarted = true;
			nav.goTo(nearest.blockPosition(), 1);
		}
	}

	private boolean wanted(ItemEntity entity) {
		Housekeeping housekeeping = runner.housekeeping();
		if (housekeeping != null && housekeeping.recentlyThrown(entity)) {
			return false;
		}
		var stack = entity.getItem();
		return stack.is(logItem) || (sapling != null && stack.is(sapling)) || stack.is(Items.APPLE) || stack.is(Items.STICK) || Inventories.isScaffold(stack);
	}

	/** Plant a sapling where the trunk stood, if one is carried and the ground takes it. */
	private void tickReplant(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		BlockPos ground = base.below();
		boolean possible = Habits.replant && sapling != null && Inventories.count(player, sapling) > 0 && sapling instanceof BlockItem item
			&& item.getBlock().defaultBlockState().canSurvive(level, base) && level.getBlockState(base).isAir() && level.getBlockState(base.above()).isAir();
		if (!possible || phaseTicks > 200) {
			nextTree();
			return;
		}
		Vec3 hit = new Vec3(ground.getX() + 0.5, ground.getY() + 1.0, ground.getZ() + 0.5);
		double reach = player.blockInteractionRange() - ActionRunner.REACH_MARGIN;
		boolean onSpot = player.blockPosition().equals(base);
		if (player.getEyePosition().distanceTo(hit) > reach || onSpot) {
			// close enough, and not standing on the spot itself
			Vec3 toSpot = hit.subtract(player.position()).multiply(1, 0, 1);
			Vec3 stand = onSpot ? hit.add(1.5, 0, 0) : hit.subtract(toSpot.normalize().scale(1.5));
			ActionRunner.walkToward(mc, player, stand, 0.4);
			return;
		}
		ActionRunner.releaseMovement(mc);
		if (level.getBlockState(base).is(BlockTags.SAPLINGS) || level.getBlockState(base).is(Blocks.MANGROVE_PROPAGULE)) {
			replanted++;
			nextTree();
			return;
		}
		if (phaseTicks % 10 == 1) {
			Inventories.holdInMainHand(mc, player, sapling);
			player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, ground, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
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
		if (leftOutOfReach > 0) {
			message.append("; left ").append(leftOutOfReach).append(" log").append(leftOutOfReach == 1 ? "" : "s").append(" up a tree (").append(stopReason).append(")");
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

	/** Breaks a block like holding the attack key, with the best tool carried for it. */
	private void dig(Minecraft mc, LocalPlayer player, BlockPos pos, boolean start) {
		BlockState state = mc.level.getBlockState(pos);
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
