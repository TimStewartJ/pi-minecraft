package dev.timstewart.piagent.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Closing the doors and gates it walks through, as a player does (pathfinding opens them and walks on): a door or
 * gate that was shut when the bot came up to it and is open once the bot has gone through is shut again, unless
 * another player is next to it. The {@code closeDoors} habit. Client thread.
 */
final class Doors {
	/** Doors and gates seen shut within this distance, with the tick they were last seen so. */
	private static final double NEAR = 2.5;
	private static final double GONE = 2.6;
	private static final int FORGET_TICKS = 200;
	private static final Map<BlockPos, Integer> shut = new HashMap<>();
	private static final Map<BlockPos, Integer> opened = new HashMap<>();
	private static int clock;

	private Doors() {
	}

	/** Forgets the doors it saw shut and opened (the harness's {@code forget}). */
	static void forget() {
		shut.clear();
		opened.clear();
	}

	static void tick(Minecraft mc) {
		clock++;
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (!Habits.closeDoors || player == null || level == null || mc.gameMode == null || player.isDeadOrDying()) {
			shut.clear();
			opened.clear();
			return;
		}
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
			} else if (shut.containsKey(at) && !opened.containsKey(at) && clock - shut.get(at) <= FORGET_TICKS && !deliberate(at)) {
				opened.put(at, clock);
			}
		}
		for (Iterator<Map.Entry<BlockPos, Integer>> it = opened.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<BlockPos, Integer> entry = it.next();
			BlockPos pos = entry.getKey();
			BlockState state = level.getBlockState(pos);
			if (!closable(state) || !state.getValue(BlockStateProperties.OPEN) || clock - entry.getValue() > FORGET_TICKS * 3) {
				it.remove();
				shut.remove(pos);
				continue;
			}
			Vec3 center = Vec3.atCenterOf(pos);
			double distance = player.position().distanceTo(center);
			if (distance < GONE || distance > Reach.reach(player) - 0.3 || someoneElseAt(level, player, center)) {
				continue;
			}
			// through it and still within reach: shut it behind
			player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, center);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(center, Direction.UP, pos, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
			it.remove();
			shut.put(pos, clock);
			return;
		}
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

	/** The agent's own use of a door (activate_block): its choice, left as it is. Walking through while building is not. */
	private static boolean deliberate(BlockPos pos) {
		return "activate_block".equals(PiAgentClient.runner().currentType());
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
