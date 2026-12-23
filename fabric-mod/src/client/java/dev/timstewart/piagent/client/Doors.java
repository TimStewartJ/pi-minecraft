package dev.timstewart.piagent.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Closing the doors and gates it walks through, as a player does (pathfinding opens them and walks on): a door or
 * gate that was shut when the bot came up to it and is open once the bot has gone through is shut again, unless
 * another player is next to it: a few steps on, or, where it stops nearer than that, once it stands still there.
 * With animals on the bot's lead it is held open until they are through too ({@link LeadTask} waits by it). The
 * {@code closeDoors} habit. Client thread.
 */
final class Doors {
	/** Doors and gates seen shut within this distance, with the tick they were last seen so. */
	private static final double NEAR = 2.5;
	private static final double GONE = 2.6;
	private static final int FORGET_TICKS = 200;
	/** Standing still this long just past a door, the bot has stopped there and shuts it (live, Dobby 12-23: in bed with it open). */
	private static final int STOPPED_TICKS = 10;
	private static final Map<BlockPos, Integer> shut = new HashMap<>();
	private static final Map<BlockPos, Integer> opened = new HashMap<>();
	/** The side of each opened door or gate the bot was on when it opened (see {@link #side}). */
	private static final Map<BlockPos, Double> openedFrom = new HashMap<>();
	private static int clock;
	private static Vec3 stoodAt = Vec3.ZERO;
	private static int stoodTicks;

	private Doors() {
	}

	/** Forgets the doors it saw shut and opened (the harness's {@code forget}). */
	static void forget() {
		shut.clear();
		opened.clear();
		openedFrom.clear();
	}

	static void tick(Minecraft mc) {
		clock++;
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (!Habits.closeDoors || player == null || level == null || mc.gameMode == null || player.isDeadOrDying()) {
			shut.clear();
			opened.clear();
			openedFrom.clear();
			return;
		}
		stoodTicks = player.position().distanceToSqr(stoodAt) < 1.0E-4 ? stoodTicks + 1 : 0;
		stoodAt = player.position();
		boolean stopped = stoodTicks >= STOPPED_TICKS && !player.isUsingItem() && !player.isSleeping() && player.containerMenu == player.inventoryMenu;
		BlockPos feet = player.blockPosition();
		for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-2, -1, -2), feet.offset(2, 1, 2))) {
			BlockState state = level.getBlockState(pos);
			if (!closable(state) || !lowerHalf(state)) {
				continue;
			}
			BlockPos at = pos.immutable();
			boolean open = state.getValue(BlockStateProperties.OPEN);
			if (!open) {
				shut.put(at, clock);
				opened.remove(at);
			} else if (shut.containsKey(at) && !opened.containsKey(at) && clock - shut.get(at) <= FORGET_TICKS) {
				opened.put(at, clock);
				openedFrom.put(at, side(at, state, player));
			}
		}
		List<Entity> herd = opened.isEmpty() ? List.of() : LeadTask.herd(level, player);
		for (Iterator<Map.Entry<BlockPos, Integer>> it = opened.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<BlockPos, Integer> entry = it.next();
			BlockPos pos = entry.getKey();
			BlockState state = level.getBlockState(pos);
			if (!closable(state) || !state.getValue(BlockStateProperties.OPEN) || clock - entry.getValue() > FORGET_TICKS * 3 && herd.isEmpty()) {
				it.remove();
				openedFrom.remove(pos);
				shut.remove(pos);
				continue;
			}
			Vec3 center = Vec3.atCenterOf(pos);
			double distance = player.position().distanceTo(center);
			// animals on the lead: once the bot is through, held open until they are through too, then shut as soon as nobody is in the way
			double side = side(pos, state, player);
			boolean past = side != 0 && side != openedFrom.getOrDefault(pos, 0.0) && !player.getBoundingBox().intersects(cell(pos));
			boolean clear = herd.isEmpty() || side == 0 ? distance >= GONE || past && stopped : past && through(player, pos, state, herd);
			if (!clear || distance > Reach.reach(player) - 0.3 || someoneElseAt(level, player, center)) {
				continue;
			}
			// through it and still within reach: shut it behind
			player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, center);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(center, Direction.UP, pos, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
			it.remove();
			openedFrom.remove(pos);
			shut.put(pos, clock);
			return;
		}
	}

	/** A door or gate it opened and went through that animals on its lead are still to come through (the nearest), or null. */
	static BlockPos heldOpen(ClientLevel level, LocalPlayer player) {
		List<Entity> herd = opened.isEmpty() ? List.of() : LeadTask.herd(level, player);
		BlockPos nearest = null;
		for (BlockPos pos : opened.keySet()) {
			BlockState state = level.getBlockState(pos);
			if (!herd.isEmpty() && isOpen(state) && !through(player, pos, state, herd)
				&& (nearest == null || player.distanceToSqr(Vec3.atCenterOf(pos)) < player.distanceToSqr(Vec3.atCenterOf(nearest)))) {
				nearest = pos;
			}
		}
		return nearest;
	}

	/** Doors and gates it opened on its way that are still open and within reach to shut (they are about to be). */
	static List<BlockPos> openBehind(ClientLevel level, LocalPlayer player) {
		List<BlockPos> open = new java.util.ArrayList<>();
		for (BlockPos pos : opened.keySet()) {
			if (isOpen(level.getBlockState(pos)) && player.position().distanceTo(Vec3.atCenterOf(pos)) <= Reach.reach(player) - 0.3) {
				open.add(pos);
			}
		}
		return open;
	}

	/**
	 * A door or gate it opened that it and the animals on its lead are all through, still open and out of reach to shut
	 * (they stopped beyond it), the nearest within {@code radius}; or null.
	 */
	static BlockPos toShut(ClientLevel level, LocalPlayer player, double radius) {
		List<Entity> herd = opened.isEmpty() ? List.of() : LeadTask.herd(level, player);
		BlockPos nearest = null;
		for (BlockPos pos : opened.keySet()) {
			BlockState state = level.getBlockState(pos);
			double distance = player.position().distanceTo(Vec3.atCenterOf(pos));
			if (isOpen(state) && side(pos, state, player) != 0 && side(pos, state, player) != openedFrom.getOrDefault(pos, 0.0) && through(player, pos, state, herd)
				&& distance > Reach.reach(player) - 0.3 && distance <= radius
				&& (nearest == null || distance < player.position().distanceTo(Vec3.atCenterOf(nearest)))) {
				nearest = pos;
			}
		}
		return nearest;
	}

	static boolean isOpen(BlockState state) {
		return closable(state) && state.getValue(BlockStateProperties.OPEN);
	}

	/**
	 * Whether every animal is on the player's side of the door or gate (along the way through it) and out of its block.
	 * A trapdoor is not walked through by animals.
	 */
	private static boolean through(LocalPlayer player, BlockPos pos, BlockState state, List<Entity> herd) {
		double side = side(pos, state, player);
		if (side == 0) {
			return true;
		}
		for (Entity animal : herd) {
			if (side(pos, state, animal) != side || animal.getBoundingBox().intersects(cell(pos))) {
				return false;
			}
		}
		return true;
	}

	/** Which side of a door or gate an entity is on along the way through it: -1 or 1 (0 for a trapdoor, walked over not through). */
	private static double side(BlockPos pos, BlockState state, Entity entity) {
		if (state.getBlock() instanceof TrapDoorBlock || !state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
			return 0;
		}
		Direction.Axis axis = state.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis();
		double middle = axis.choose(pos.getX(), pos.getY(), pos.getZ()) + 0.5;
		double side = Math.signum(axis.choose(entity.getX(), entity.getY(), entity.getZ()) - middle);
		return side == 0 ? 1 : side;
	}

	/** The space a door or gate swings in: its block and the one above (a door's upper half). */
	private static AABB cell(BlockPos pos) {
		return new AABB(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 2, pos.getZ() + 1);
	}

	private static boolean closable(BlockState state) {
		return (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock || state.getBlock() instanceof TrapDoorBlock)
			&& state.hasProperty(BlockStateProperties.OPEN) && !state.is(net.minecraft.world.level.block.Blocks.IRON_DOOR)
			&& !state.is(net.minecraft.world.level.block.Blocks.IRON_TRAPDOOR);
	}

	private static boolean lowerHalf(BlockState state) {
		return !state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
			|| state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER;
	}

	/** Forget the shut observation for this deliberate opening, not doors passed on the way to it. */
	static void used(BlockPos pos, BlockState state) {
		if (!isOpen(state)) return;
		BlockPos at = lowerHalf(state) ? pos : pos.below();
		shut.remove(at);
		opened.remove(at);
		openedFrom.remove(at);
	}

	private static boolean someoneElseAt(ClientLevel level, LocalPlayer self, Vec3 center) {
		for (Player other : level.players()) {
			if (other != self && other.position().distanceTo(center) < 2.5) {
				return true;
			}
		}
		return false;
	}
}
