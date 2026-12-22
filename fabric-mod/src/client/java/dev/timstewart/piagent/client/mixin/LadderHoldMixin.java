package dev.timstewart.piagent.client.mixin;

import dev.timstewart.piagent.client.Footing;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The game's own ladder holding (what keeps a sneaking player from sliding down) for the bot hanging on a ladder with
 * nothing moving it. {@code Footing.holdOn} decides; scaffolding is left out by the game itself.
 */
@Mixin(LivingEntity.class)
abstract class LadderHoldMixin {
	@Inject(method = "isSuppressingSlidingDownLadder", at = @At("HEAD"), cancellable = true)
	private void piAgent$holdOnToLadders(CallbackInfoReturnable<Boolean> cir) {
		if ((Object)this instanceof LocalPlayer player && Footing.holdOn(player)) {
			cir.setReturnValue(true);
		}
	}
}