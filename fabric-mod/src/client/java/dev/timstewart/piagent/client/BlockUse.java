package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Right-clicking a block face, the way vanilla's use key does it (look, use the item on the block, swing). */
final class BlockUse {
	private BlockUse() {
	}

	/** Center of {@code face} on the block at {@code pos}. */
	static Vec3 faceCenter(BlockPos pos, Direction face) {
		return Vec3.atCenterOf(pos).add(face.getUnitVec3().scale(0.5));
	}

	/** The face of {@code pos} that points most directly at the player's eyes. */
	static Direction faceToward(LocalPlayer player, BlockPos pos) {
		return ActionRunner.facing(player.getEyePosition().subtract(Vec3.atCenterOf(pos)));
	}

	static InteractionResult use(Minecraft mc, LocalPlayer player, BlockPos pos, Direction face) {
		Vec3 hit = faceCenter(pos, face);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
		InteractionResult result = mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, pos, false));
		if (result instanceof InteractionResult.Success success && success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
		return result;
	}

	static String describe(InteractionResult result) {
		if (result instanceof InteractionResult.Success) {
			return "success";
		}
		if (result instanceof InteractionResult.Fail) {
			return "fail";
		}
		if (result instanceof InteractionResult.Pass) {
			return "pass";
		}
		return result.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
	}
}
