package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * An item lying where no player can get to it: sealed in a one-block pocket, or at the bottom of a hole capped at head
 * height, with nowhere to stand beside it. A player opens the one block in the way and steps in; this does the same
 * (one dig, in sight and outside protected areas), then the pickup carries on. Client thread.
 */
final class Pocket {
	private final ActionRunner runner;
	private BlockPos opening;
	private boolean digStarted;
	private boolean navStarted;
	private int ticks;

	Pocket(ActionRunner runner) {
		this.runner = runner;
	}

	/**
	 * The block to open so {@code item} can be reached, or null when it can be reached already: from beside it, or by
	 * stepping or dropping into its cell (or when the block in the way may not be opened).
	 */
	static BlockPos openingFor(ClientLevel level, ItemEntity item) {
		BlockPos at = item.blockPosition();
		// a player picks up what lies within a block of it sideways, from its feet' level up to two blocks above them
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = 0; dy <= 2; dy++) {
					if ((dx != 0 || dz != 0) && canStand(level, at.offset(dx, -dy, dz))) {
						return null;
					}
				}
			}
		}
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos side = at.relative(direction);
			if (canStand(level, at) && free(level, side) && free(level, side.above())) {
				return null;
			}
		}
		BlockPos open;
		if (!free(level, at.above())) {
			open = at.above();
		} else if (!canStand(level, at)) {
			return null;
		} else if (!free(level, at.above(2))) {
			open = at.above(2);
		} else {
			return null;
		}
		BlockState state = level.getBlockState(open);
		if (state.getDestroySpeed(level, open) < 0 || Areas.protecting(open) != null || level.getBlockEntity(open) != null) {
			return null;
		}
		return open;
	}

	/**
	 * Whether {@code item} lies lower than the player in a cell it can stand in but not beside it: a one-wide hole it has
	 * to drop into. Walking straight at it stops on the rim (out of reach) or steps back out, so the pathfinder is sent
	 * to that exact cell instead.
	 */
	static boolean dropInto(ClientLevel level, LocalPlayer player, ItemEntity item) {
		BlockPos cell = item.blockPosition();
		return item.getY() < player.getY() - 0.5 && !player.blockPosition().equals(cell.atY(player.blockPosition().getY())) && canStand(level, cell);
	}

	/** The pathfinder's range to get to {@code item}: its exact cell when it has to be dropped into, else next to it. */
	static double range(ClientLevel level, LocalPlayer player, ItemEntity item) {
		return dropInto(level, player, item) ? 0 : 1;
	}

	static boolean canStand(ClientLevel level, BlockPos pos) {
		return free(level, pos) && free(level, pos.above()) && !level.getBlockState(pos.below()).getCollisionShape(level, pos.below()).isEmpty();
	}

	static boolean free(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getCollisionShape(level, pos).isEmpty() && !state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA);
	}

	/** Whether it is busy opening a pocket for {@code item} this tick (call while chasing an item that is not being picked up). */
	boolean tick(Minecraft mc, LocalPlayer player, ItemEntity item) {
		if (opening == null) {
			opening = item == null ? null : openingFor(mc.level, item);
			ticks = 0;
			if (opening == null) {
				return false;
			}
		}
		if (++ticks > 200 || free(mc.level, opening)) {
			stop(mc);
			opening = null;
			return false;
		}
		if (!Reach.inReach(player, opening) || Reach.blockingSight(mc.level, player, opening) != null) {
			Navigator nav = runner.navigator();
			if (nav == null) {
				stop(mc);
				opening = null;
				return false;
			}
			if (!navStarted || nav.poll().phase() != Navigator.Phase.RUNNING) {
				if (navStarted && nav.poll().phase() == Navigator.Phase.FAILED) {
					stop(mc);
					opening = null;
					return false;
				}
				navStarted = true;
				nav.goToReach(opening);
			}
			return true;
		}
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
			navStarted = false;
		}
		ActionRunner.releaseMovement(mc);
		Vec3 center = Vec3.atCenterOf(opening);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (!digStarted) {
			int tool = Inventories.bestTool(player, mc.level.getBlockState(opening));
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			}
			mc.gameMode.startDestroyBlock(opening, face);
			digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(opening, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		return true;
	}

	boolean busy() {
		return opening != null;
	}

	void stop(Minecraft mc) {
		if (digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		digStarted = false;
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
	}
}
