package dev.timstewart.piagent.client;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * How to place a block so it ends up in a wanted state (stairs facing north and upside down, a log lying east-west, a
 * top slab, a door facing out): which solid neighbor to click, where on its face, and which way to look. Found by asking
 * the block itself what it would become ({@code getStateForPlacement}) for every combination, the way the server will
 * decide it, so no block needs its own rules.
 */
record Placement(BlockPos reference, Direction face, Vec3 hit, float yaw, float pitch, boolean turn, BlockState predicted, int matched) {
	private static final Direction[] REFERENCE_ORDER = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
	private static final float[] YAWS = {0.0F, 90.0F, 180.0F, 270.0F};
	private static final float[] PITCHES = {0.0F, 80.0F, -80.0F};

	/** A block id with optional properties ({@code minecraft:oak_stairs[facing=north]}) and which properties were named. */
	record Wanted(BlockState state, Map<Property<?>, Comparable<?>> properties) {
		static Wanted parse(String spec) throws CommandSyntaxException {
			BlockStateParser.BlockResult result = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, spec, false);
			return new Wanted(result.blockState(), Map.copyOf(result.properties()));
		}

		boolean oriented() {
			return !properties.isEmpty();
		}

		/** The block, and every property that was named, match. */
		boolean matches(BlockState state) {
			return state.is(this.state.getBlock()) && matched(state) == properties.size();
		}

		int matched(BlockState state) {
			if (state == null || !state.is(this.state.getBlock())) {
				return -1;
			}
			int count = 0;
			for (Map.Entry<Property<?>, Comparable<?>> entry : properties.entrySet()) {
				if (state.hasProperty(entry.getKey()) && state.getValue(entry.getKey()).equals(entry.getValue())) {
					count++;
				}
			}
			return count;
		}

		String describe() {
			return BlockStateParser.serialize(state).replaceAll("\\[.*", "") + (properties.isEmpty() ? "" : properties.entrySet().stream()
				.map(entry -> entry.getKey().getName() + "=" + entry.getValue().toString().toLowerCase(java.util.Locale.ROOT))
				.sorted().collect(java.util.stream.Collectors.joining(",", "[", "]")));
		}
	}

	/**
	 * The best way to place {@code item} at {@code target} for {@code wanted} (all named properties if possible, else as
	 * many as possible), or null when it cannot be placed there at all (nothing to click, or the block refuses the spot).
	 * Without named properties: the first solid neighbor, looking at it, as before.
	 */
	static Placement plan(ClientLevel level, LocalPlayer player, BlockPos target, BlockItem item, Wanted wanted) {
		return plan(level, player, target, item, wanted, null);
	}

	/**
	 * Like {@link #plan(ClientLevel, LocalPlayer, BlockPos, BlockItem, Wanted)}, also clicking against {@code support} as if
	 * a block stood there (a temporary block a player would put down to place a log on its side or a stair the right way).
	 */
	static Placement plan(ClientLevel level, LocalPlayer player, BlockPos target, BlockItem item, Wanted wanted, BlockPos support) {
		Placement best = null;
		// a wall variant of the item's block (a torch on a wall): what the item puts down decides
		boolean wall = wanted != null && !wanted.state().is(item.getBlock());
		float yaw = player.getYRot();
		float pitch = player.getXRot();
		try {
			for (Direction direction : REFERENCE_ORDER) {
				BlockPos reference = target.relative(direction);
				boolean assumed = reference.equals(support);
				if (!assumed && level.getBlockState(reference).canBeReplaced()) {
					continue;
				}
				Direction face = direction.getOpposite();
				for (Vec3 hit : hits(reference, face)) {
					if (wanted == null || !wanted.oriented()) {
						BlockState predicted = predict(level, player, item, reference, face, hit, target, assumed, wall);
						if (predicted != null) {
							return new Placement(reference, face, hit, yaw, pitch, false, predicted, 0);
						}
						continue;
					}
					for (float tryYaw : YAWS) {
						for (float tryPitch : PITCHES) {
							player.setYRot(tryYaw);
							player.setXRot(tryPitch);
							BlockState predicted = predict(level, player, item, reference, face, hit, target, assumed, wall);
							int matched = wanted.matched(predicted);
							if (matched >= 0 && (best == null || matched > best.matched())) {
								best = new Placement(reference, face, hit, tryYaw, tryPitch, true, predicted, matched);
								if (matched == wanted.properties().size()) {
									return best;
								}
							}
						}
					}
				}
			}
		} finally {
			player.setYRot(yaw);
			player.setXRot(pitch);
		}
		return best;
	}

	/** The face's center, and for a side face also its lower and upper halves (top or bottom slabs and stairs). */
	private static Vec3[] hits(BlockPos reference, Direction face) {
		Vec3 center = BlockUse.faceCenter(reference, face);
		if (face.getAxis() == Direction.Axis.Y) {
			return new Vec3[] {center};
		}
		return new Vec3[] {center, center.add(0, -0.25, 0), center.add(0, 0.25, 0)};
	}

	private static BlockState predict(ClientLevel level, LocalPlayer player, BlockItem item, BlockPos reference, Direction face, Vec3 hit, BlockPos target,
		boolean assumed, boolean wall) {
		BlockHitResult hitResult = new BlockHitResult(hit, face, reference, false);
		if (assumed) {
			// the reference is still air: place as if clicking a block there (the game would otherwise put the block into it)
			BlockPlaceContext context = new BlockPlaceContext(level, player, InteractionHand.MAIN_HAND, new ItemStack(item), hitResult) {
				@Override
				public BlockPos getClickedPos() {
					return target;
				}
			};
			return level.getBlockState(target).canBeReplaced() ? state(item, context, wall) : null;
		}
		BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(item), hitResult);
		context = item.updatePlacementContext(context);
		if (context == null || !context.getClickedPos().equals(target) || !context.canPlace()) {
			return null;
		}
		return state(item, context, wall);
	}

	private static BlockState state(BlockItem item, BlockPlaceContext context, boolean wall) {
		return wall ? ((dev.timstewart.piagent.client.mixin.BlockItemPlacement) item).piAgent$placementState(context) : item.getBlock().getStateForPlacement(context);
	}
}
