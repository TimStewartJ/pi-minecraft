package dev.timstewart.piagent.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.world.TickRateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla clients follow a server's {@code /tick rate} only when it is slower than 20 per second; with a faster rate
 * the server runs ahead while the player still moves and digs at normal speed. An agent client follows the server
 * either way, so tests and benchmarks can run the whole game faster than real time. Normal servers run at 20, where
 * this changes nothing.
 */
@Mixin(Minecraft.class)
abstract class MinecraftTickRateMixin {
	@Inject(method = "getTickTargetMillis", at = @At("HEAD"), cancellable = true)
	private void piAgent$followFasterServerTickRate(float defaultTickTargetMillis, CallbackInfoReturnable<Float> cir) {
		Minecraft mc = (Minecraft)(Object)this;
		if (mc.level != null) {
			TickRateManager manager = mc.level.tickRateManager();
			if (manager.runsNormally()) {
				cir.setReturnValue(manager.millisecondsPerTick());
			}
		}
	}
}
