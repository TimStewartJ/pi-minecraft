package dev.timstewart.piagent.client.mixin;

import dev.timstewart.piagent.client.WorldEdits;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every block the player breaks or places goes through the game mode, whoever drives it (the agent's tasks, Baritone,
 * the reflexes). Breaking asks the agent's areas first ({@code Areas.mayBreak}), and is refused when it would take the
 * ground from under the player's feet over a drop ({@code Footing.mayBreak}); placing is noted so blocks pathfinding
 * puts down to climb out of a hole can be taken away again.
 */
@Mixin(MultiPlayerGameMode.class)
abstract class BreakGuardMixin {
	@Inject(method = "startDestroyBlock", at = @At("HEAD"), cancellable = true)
	private void piAgent$guardStart(BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
		if (!WorldEdits.mayBreak(pos)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "continueDestroyBlock", at = @At("HEAD"), cancellable = true)
	private void piAgent$guardContinue(BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
		if (!WorldEdits.mayBreak(pos)) {
			((MultiPlayerGameMode)(Object)this).stopDestroyBlock();
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "destroyBlock", at = @At("HEAD"))
	private void piAgent$noteBreak(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		WorldEdits.beforeDestroy(pos);
	}

	@Inject(method = "useItemOn", at = @At("HEAD"))
	private void piAgent$beforePlacement(LocalPlayer player, InteractionHand hand, BlockHitResult hit, CallbackInfoReturnable<InteractionResult> cir) {
		WorldEdits.beforeUse(player, hand, hit);
	}

	@Inject(method = "useItemOn", at = @At("RETURN"))
	private void piAgent$notePlacement(LocalPlayer player, InteractionHand hand, BlockHitResult hit, CallbackInfoReturnable<InteractionResult> cir) {
		if (cir.getReturnValue().consumesAction()) {
			WorldEdits.used(hit);
		}
	}
}
