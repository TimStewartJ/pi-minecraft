package dev.timstewart.pibotlogin.mixin;

import dev.timstewart.pibotlogin.PiBotLogin;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The proven bot does not take a player slot (bypassPlayerLimit, default on). */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
	@Redirect(method = "canPlayerLogin", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/players/PlayerList;canBypassPlayerLimit(Lnet/minecraft/server/players/NameAndId;)Z"))
	private boolean pibotlogin$botSkipsLimit(PlayerList list, NameAndId nameAndId) {
		return PiBotLogin.bypassesPlayerLimit(nameAndId.id()) || list.canBypassPlayerLimit(nameAndId);
	}
}
