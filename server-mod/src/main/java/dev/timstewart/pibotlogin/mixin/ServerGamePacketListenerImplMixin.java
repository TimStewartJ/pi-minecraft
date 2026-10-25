package dev.timstewart.pibotlogin.mixin;

import dev.timstewart.pibotlogin.PiBotLogin;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.chat.SignedMessageChain;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Secure chat, for the proven bot only. Its client has no Mojang chat key, so with secure chat enforced the server
 * would refuse its messages. They are relayed as server-originated ("disguised") chat instead, which every client
 * shows as "<Dobby> text"; everyone else's chat stays signed.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {
	@Shadow public ServerPlayer player;

	@Redirect(method = "<init>", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/network/chat/SignedMessageChain$Decoder;unsigned(Ljava/util/UUID;Ljava/util/function/BooleanSupplier;)Lnet/minecraft/network/chat/SignedMessageChain$Decoder;"))
	private SignedMessageChain.Decoder pibotlogin$botDecoder(UUID id, BooleanSupplier enforcesSecureChat) {
		if (PiBotLogin.isProvenBot(id)) {
			return (signature, body) -> PlayerChatMessage.system(body.content());
		}
		return SignedMessageChain.Decoder.unsigned(id, enforcesSecureChat);
	}

	/** Lets the bot's /msg and /me through (their text arguments would need a signature). */
	@Redirect(method = "performUnsignedChatCommand", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;enforceSecureProfile()Z"))
	private boolean pibotlogin$botCommands(MinecraftServer server) {
		return !PiBotLogin.isProvenBot(this.player.getUUID()) && server.enforceSecureProfile();
	}
}
