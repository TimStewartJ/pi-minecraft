package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * The mod's block-edit hooks (called from its mixin, in another package): the areas guard for breaking (and the footing guard: no
 * break that drops the player more than three blocks); every block the
 * player breaks or places, confirmed a few ticks later (the server can refuse), goes into the change ledger
 * ({@link Changes}); placements pathfinding makes while digging a way out also go on the litter list; farmland under the
 * player that turns to dirt was trampled. Client thread.
 */
public final class WorldEdits {
	private record Pending(BlockPos at, BlockState before, Block expected, int tick, String cause, boolean foothold,
	                       Batch batch, Changes.Job job) {
		Pending(BlockPos at, BlockState before, Block expected, int tick, String cause, boolean foothold) {
			this(at, before, expected, tick, cause, foothold, PiAgentClient.runner().edits(), Changes.job(Minecraft.getInstance().level));
		}

		boolean happened(BlockState now) {
			if (expected == Blocks.AIR) return !now.is(before.getBlock());
			// One item may place different standing and wall blocks. Credit the state the server kept.
			return now != before && (now.is(expected) || (expected.asItem() != net.minecraft.world.item.Items.AIR
				&& now.getBlock().asItem() == expected.asItem()));
		}
	}

	private static final int CONFIRM_TICKS = 5;
	private static final int TRAMPLE_WATCH_TICKS = 40;
	private static final List<Pending> pending = new ArrayList<>();
	/** Farmland the player stood on lately, and when. */
	private static final Map<BlockPos, Integer> farmland = new HashMap<>();
	private static int clock;
	private static BlockState beforeUse;
	private static BlockPos useAt;
	private static Block useBlock;

	private WorldEdits() {
	}

	/** Forgets edits not yet confirmed and the farmland it stood on (the harness's {@code forget}). */
	static void forget() {
		pending.clear();
		farmland.clear();
		beforeUse = null;
		useAt = null;
		useBlock = null;
	}

	static int mark() {
		return clock;
	}

	static boolean confirming(BlockPos pos) {
		for (Pending edit : pending) {
			if (edit.at.equals(pos)) return true;
		}
		return false;
	}

	/** Edits belong to the action that made them, not the one running five ticks later. A parent and its
	 * workers measure from different marks without consulting the lifetime undo ledger. */
	static final class Batch {
		private record Edit(Pending change, BlockState after) { }
		private final List<Edit> confirmed = new ArrayList<>();

		/** Whether the last thing this action did at {@code pos} was to put a block there. */
		boolean placed(BlockPos pos) {
			for (int i = pending.size() - 1; i >= 0; i--) {
				if (pending.get(i).batch == this && pending.get(i).at.equals(pos)) return pending.get(i).expected != Blocks.AIR;
			}
			for (int i = confirmed.size() - 1; i >= 0; i--) {
				if (confirmed.get(i).change.at.equals(pos)) return confirmed.get(i).change.expected != Blocks.AIR;
			}
			return false;
		}

		List<Changes.Entry> net(ClientLevel level, int from, String cause) {
			List<Edit> seen = new ArrayList<>(confirmed);
			for (Pending p : pending) {
				if (p.batch == this && level.isLoaded(p.at)) {
					BlockState now = level.getBlockState(p.at);
					if (p.happened(now)) seen.add(new Edit(p, now));
				}
			}
			Map<BlockPos, Changes.Entry> net = new java.util.LinkedHashMap<>();
			for (Edit edit : seen) {
				Pending p = edit.change;
				if (p.tick < from) continue;
				// Pathfinding can put up what the worker takes down. Only filter by cause after netting both.
				Changes.Entry e = net.computeIfAbsent(p.at, pos -> new Changes.Entry("", pos,
					Changes.stateString(p.before), "", "", p.cause, 0, 0));
				e.cause = p.cause;
				e.current = Changes.stateString(level.isLoaded(p.at) ? level.getBlockState(p.at) : edit.after);
			}
			return net.values().stream().filter(e -> e.cause.equals(cause) && !Changes.restored(e, e.current)).toList();
		}
	}

	public static boolean mayBreak(BlockPos pos) {
		return Areas.mayBreak(pos) && Footing.mayBreak(pos);
	}

	/** The game is about to break a block (the player's own breaking, whoever drives it). */
	public static void beforeDestroy(BlockPos pos) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}
		BlockState state = mc.level.getBlockState(pos);
		SpawnBed.beforeDestroy(mc.level, pos);
		if (!state.isAir()) {
			pending.add(new Pending(pos.immutable(), state, Blocks.AIR, clock, Changes.cause(), false));
		}
	}

	/** Before a use of an item on a block: where a placed block would go, what is there now, and the block the item in that hand places. */
	public static void beforeUse(LocalPlayer player, net.minecraft.world.InteractionHand hand, BlockHitResult hit) {
		Minecraft mc = Minecraft.getInstance();
		useAt = null;
		useBlock = null;
		if (mc.level == null) {
			return;
		}
		BlockState clicked = mc.level.getBlockState(hit.getBlockPos());
		// a click on grass or snow puts the block in its place; otherwise beside the clicked face
		BlockPos at = clicked.canBeReplaced() ? hit.getBlockPos() : hit.getBlockPos().relative(hit.getDirection());
		BlockState there = mc.level.getBlockState(at);
		// the item is read now: placing the last of a stack empties the hand before the use returns
		if (there.canBeReplaced() && player != null && player.getItemInHand(hand).getItem() instanceof BlockItem item) {
			useAt = at.immutable();
			beforeUse = there;
			useBlock = item.getBlock();
		}
	}

	/** A use of an item on a block went through: a placed block is confirmed a few ticks later and recorded. */
	public static void used(BlockHitResult hit) {
		if (useAt == null || useBlock == null) {
			return;
		}
		Navigator nav = PiAgentClient.runner().navigatorIfReady();
		boolean foothold = nav instanceof BaritoneNavigator baritone && baritone.diggingOut();
		pending.add(new Pending(useAt, beforeUse, useBlock, clock, foothold ? "pathfinding" : Changes.cause(), foothold));
		useAt = null;
		useBlock = null;
	}

	static void tick(Minecraft mc) {
		clock++;
		Changes.tick();
		ClientLevel level = mc.level;
		if (level == null) {
			pending.clear();
			farmland.clear();
			return;
		}
		Litter litter = PiAgentClient.litter();
		for (Iterator<Pending> it = pending.iterator(); it.hasNext();) {
			Pending entry = it.next();
			if (clock - entry.tick < CONFIRM_TICKS) {
				continue;
			}
			it.remove();
			if (!level.isLoaded(entry.at)) {
				continue;
			}
			BlockState now = level.getBlockState(entry.at);
			if (!entry.happened(now)) {
				continue;
			}
			// a foothold put back into a hole the bot dug fills it in again: a repair, not something to take away
			boolean refill = Changes.dugOut(level, entry.at);
			if (entry.batch != null) entry.batch.confirmed.add(new Batch.Edit(entry, now));
			Changes.record(level, entry.at, Changes.stateString(entry.before), Changes.stateString(now), entry.cause, entry.job);
			if (entry.foothold && litter != null && !refill) {
				litter.add(level, entry.at, now.getBlock(), "pathfinding foothold");
			}
		}
		watchFarmland(level, mc.player);
	}

	/** Farmland turns to dirt when jumped or fallen on: the bot's own trampling is a change like any other. */
	private static void watchFarmland(ClientLevel level, LocalPlayer player) {
		if (player == null) {
			return;
		}
		BlockPos under = player.getOnPos();
		if (level.getBlockState(under).is(Blocks.FARMLAND)) {
			farmland.put(under.immutable(), clock);
		}
		for (Iterator<Map.Entry<BlockPos, Integer>> it = farmland.entrySet().iterator(); it.hasNext();) {
			Map.Entry<BlockPos, Integer> entry = it.next();
			BlockState state = level.getBlockState(entry.getKey());
			if (state.is(Blocks.DIRT)) {
				Changes.record(level, entry.getKey(), "minecraft:farmland[moisture=7]", Changes.stateString(state), "trampled", Changes.job(level));
				it.remove();
			} else if (clock - entry.getValue() > TRAMPLE_WATCH_TICKS) {
				it.remove();
			}
		}
	}
}
