package dev.timstewart.piagent.client.mixin;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * What placing a block item would put down, as the item itself decides it: a torch, sign, banner or head becomes its wall
 * variant when clicked against a wall (the item's block alone only knows the standing one).
 */
@Mixin(BlockItem.class)
public interface BlockItemPlacement {
	@Invoker("getPlacementState")
	BlockState piAgent$placementState(BlockPlaceContext context);
}
