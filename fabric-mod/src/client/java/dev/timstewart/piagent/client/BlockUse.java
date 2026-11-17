package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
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

	/**
	 * Where to look so an item's own ray that stops at a source (a bucket's, a bottle's) meets the source at {@code pos}:
	 * a point on its surface, which lies below the top of its block (a look at the block's top passes over a pool level
	 * with the feet). Null when {@code pos} holds no source or no point of its surface is in sight and reach.
	 */
	static Vec3 sourceAim(ClientLevel level, LocalPlayer player, BlockPos pos) {
		return sourceAim(level, player, player.getEyePosition(), pos, player.blockInteractionRange());
	}

	/** As {@link #sourceAim(ClientLevel, LocalPlayer, BlockPos)}, from eyes at {@code eye} (a spot it might stand on) and within {@code range}. */
	static Vec3 sourceAim(ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos pos, double range) {
		net.minecraft.world.level.material.FluidState fluid = level.getFluidState(pos);
		if (fluid.isEmpty() || !fluid.isSource()) {
			return null;
		}
		for (Vec3 aim : surfacePoints(level, pos)) {
			Vec3 end = eye.add(aim.subtract(eye).normalize().scale(range));
			BlockHitResult hit = sourceRay(level, player, eye, end);
			if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos)) {
				return aim;
			}
		}
		return null;
	}

	/** Points on the surface of the fluid at {@code pos} to aim at: its middle, then nearer its edges and corners. */
	static java.util.List<Vec3> surfacePoints(ClientLevel level, BlockPos pos) {
		double surface = pos.getY() + level.getFluidState(pos).getHeight(level, pos) - 0.05;
		java.util.List<Vec3> points = new java.util.ArrayList<>();
		for (double[] spot : new double[][] {{0.5, 0.5}, {0.2, 0.5}, {0.8, 0.5}, {0.5, 0.2}, {0.5, 0.8}, {0.2, 0.2}, {0.8, 0.2}, {0.2, 0.8}, {0.8, 0.8}}) {
			points.add(new Vec3(pos.getX() + spot[0], surface, pos.getZ() + spot[1]));
		}
		return points;
	}

	/** The ray of an item that stops at a source (a bucket's): blocks by their outline, fluids only where a source is. */
	static BlockHitResult sourceRay(ClientLevel level, LocalPlayer player, Vec3 eye, Vec3 end) {
		return level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player));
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

	/**
	 * What the item's block transformer (an axe strips or scrapes, a hoe tills, a shovel makes a path) turns the block at
	 * {@code pos} into when used on its {@code face} side, or null when it has no change for it there. Decided as the game
	 * does (BlockTransformer.transformBlock, 26.3): the first of its changes that allows that face and whose rule holds.
	 */
	static BlockState transformsTo(ClientLevel level, ItemStack stack, BlockPos pos, Direction face) {
		Holder<BlockTransformer> transformer = stack.get(DataComponents.BLOCK_TRANSFORMER);
		if (transformer == null) {
			return null;
		}
		for (BlockTransformer.BlockTransformData change : transformer.value().transforms()) {
			if (change.disallowedFaces().contains(face)) {
				continue;
			}
			BlockState to = change.blockStateProvider().value().getOptionalState(level, RandomSource.create(), pos);
			if (to != null) {
				return to;
			}
		}
		return null;
	}

	/**
	 * Whether a shield (any item that blocks attacks) in the off hand is what keeps the main hand's tool from changing the
	 * block at {@code pos}: 26.3 holds a block transformer back then unless the player sneaks
	 * (BlockTransformer.playerHasBlockingItemUseIntent), so a raised shield never strips a log by accident. Dobby
	 * 11-15..17: 22 axe and hoe clicks "did nothing (pass)" for 30 hours behind the shield the guardian equips for fights.
	 */
	static boolean shieldHoldsBack(ClientLevel level, LocalPlayer player, BlockPos pos, Direction face) {
		return player.getOffhandItem().has(DataComponents.BLOCKS_ATTACKS) && !player.isSecondaryUseActive()
			&& transformsTo(level, player.getMainHandItem(), pos, face) != null;
	}

	/**
	 * The click on a block again while sneaking, as a player holds shift to use a tool past the shield in the off hand.
	 * Only after a click without it passed: sneaking skips the block's own use (a chest opening, a door), and that use has
	 * just done nothing. The sneak reaches the server with the player's next input, so the click waits for it.
	 */
	static final class SneakClick {
		private static final int SNEAK_TICKS = 2;
		/** A body that cannot sneak (swimming, flying) clicks anyway after this long; the result says what happened. */
		private static final int LIMIT_TICKS = 10;
		private final BlockPos pos;
		private final Direction face;
		private final Vec3 hit;
		private int ticks;

		SneakClick(Minecraft mc, BlockPos pos, Direction face, Vec3 hit) {
			this.pos = pos;
			this.face = face;
			this.hit = hit;
			mc.options.keyShift.setDown(true);
		}

		/** Null until the sneak is in; then the click's result, with the key let go. */
		InteractionResult tick(Minecraft mc, LocalPlayer player) {
			if (++ticks < SNEAK_TICKS || !player.isShiftKeyDown() && ticks < LIMIT_TICKS) {
				return null;
			}
			InteractionResult result = use(mc, player, pos, face, hit);
			mc.options.keyShift.setDown(false);
			return result;
		}

		void stop(Minecraft mc) {
			mc.options.keyShift.setDown(false);
		}
	}

	/** What the result of a tool's click that did nothing says about why, or "" when there is nothing more to say. */
	static String toolPassed(ClientLevel level, LocalPlayer player, BlockPos pos, Direction face, boolean sneaked) {
		ItemStack held = player.getMainHandItem();
		if (held.get(DataComponents.BLOCK_TRANSFORMER) == null) {
			return "";
		}
		String item = Inventories.id(held.getItem());
		if (transformsTo(level, held, pos, face) == null) {
			return "; " + item + " has no change for this block here, used on its " + face.getName() + " side";
		}
		if (player.getOffhandItem().has(DataComponents.BLOCKS_ATTACKS)) {
			return sneaked ? "; it sneaked for the click (a tool changes a block past an off-hand " + Inventories.id(player.getOffhandItem().getItem())
				+ " only so) and still nothing happened" : "; the " + Inventories.id(player.getOffhandItem().getItem())
				+ " in the off hand keeps a tool from changing a block unless the player sneaks";
		}
		return "";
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
