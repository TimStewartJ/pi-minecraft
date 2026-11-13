package dev.timstewart.piagent.client.mixin;

import dev.timstewart.piagent.client.Footing;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The game's own edge holding (what keeps a sneaking player from walking off a block) for the bot near a drop that
 * would hurt: whoever moves it (pathfinding stepping down into a notch with momentum, a straight walk, knockback), it is
 * held at an edge over more than three blocks, at full walking speed. {@code Footing.holdAtEdge} decides.
 */
@Mixin(Player.class)
abstract class EdgeGuardMixin {
	@Inject(method = "isStayingOnGroundSurface", at = @At("HEAD"), cancellable = true)
	private void piAgent$holdAtDeepEdges(CallbackInfoReturnable<Boolean> cir) {
		if ((Object)this instanceof LocalPlayer player && Footing.holdAtEdge(player)) {
			cir.setReturnValue(true);
		}
	}
}
