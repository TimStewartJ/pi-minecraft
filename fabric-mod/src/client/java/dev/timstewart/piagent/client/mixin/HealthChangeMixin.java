package dev.timstewart.piagent.client.mixin;

import dev.timstewart.piagent.client.Hurts;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.syncher.EntityDataAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every change of the player's synced data, whichever packet brought it: {@code Hurts} takes each change of health. */
@Mixin(LocalPlayer.class)
abstract class HealthChangeMixin {
	@Inject(method = "onSyncedDataUpdated(Lnet/minecraft/network/syncher/EntityDataAccessor;)V", at = @At("TAIL"))
	private void piAgent$healthChanged(EntityDataAccessor<?> accessor, CallbackInfo ci) {
		Hurts.healthChanged((LocalPlayer)(Object)this);
	}
}
