package dev.timstewart.piagent.client.mixin;

import dev.timstewart.piagent.client.WornOut;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The crack of an item breaking in someone's hand or on their body: {@code WornOut} takes the player's own. */
@Mixin(LivingEntity.class)
abstract class ItemBrokeMixin {
	@Inject(method = "breakItem(Lnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
	private void piAgent$itemBroke(ItemStack stack, CallbackInfo ci) {
		WornOut.broke((LivingEntity)(Object)this, stack);
	}
}