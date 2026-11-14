package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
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

	/**
	 * The face of {@code pos} to click: the one most directly facing the eyes among those the eyes can see (a face
	 * against solid ground cannot be clicked through it), else {@link #faceToward}. Water and lava count as see-through,
	 * so for a pond it is the surface.
	 */
	static Direction visibleFace(ClientLevel level, LocalPlayer player, BlockPos pos) {
		Vec3 eye = player.getEyePosition();
		Direction best = null;
		double bestFacing = 0;
		for (Direction face : Direction.values()) {
			Vec3 center = faceCenter(pos, face);
			double facing = eye.subtract(center).normalize().dot(face.getUnitVec3());
			if (facing <= 0.01 || facing <= bestFacing) {
				continue;
			}
			// aim just short of the face, so the block itself does not count as in the way
			Vec3 end = center.add(eye.subtract(center).normalize().scale(0.05));
			BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
			if (hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos)) {
				best = face;
				bestFacing = facing;
			}
		}
		return best != null ? best : faceToward(player, pos);
	}

	static InteractionResult use(Minecraft mc, LocalPlayer player, BlockPos pos, Direction face) {
		return use(mc, player, pos, face, faceCenter(pos, face));
	}

	/** As {@link #use(Minecraft, LocalPlayer, BlockPos, Direction)}, looking at {@code hit} on the face (the item's own ray, a bucket's, goes that way). */
	static InteractionResult use(Minecraft mc, LocalPlayer player, BlockPos pos, Direction face, Vec3 hit) {
		player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
		InteractionResult result = mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, pos, false));
		if (result instanceof InteractionResult.Success success && success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
		return result;
	}

	/**
	 * Places by a {@link Placement}: look at the hit point, then (when the facing matters) turn to the planned direction and
	 * tell the server before clicking, since the server decides stairs, doors and logs by the player's rotation.
	 */
	static InteractionResult use(Minecraft mc, LocalPlayer player, Placement placement) {
		player.lookAt(EntityAnchorArgument.Anchor.EYES, placement.hit());
		if (placement.turn()) {
			player.setYRot(placement.yaw());
			player.setYHeadRot(placement.yaw());
			player.setXRot(placement.pitch());
			mc.getConnection().send(new ServerboundMovePlayerPacket.Rot(placement.yaw(), placement.pitch(), player.onGround(), player.horizontalCollision));
		}
		InteractionResult result = mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND,
			new BlockHitResult(placement.hit(), placement.face(), placement.reference(), false));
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
