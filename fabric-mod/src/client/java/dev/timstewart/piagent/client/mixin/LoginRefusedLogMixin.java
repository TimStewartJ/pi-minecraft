package dev.timstewart.piagent.client.mixin;

import dev.timstewart.piagent.client.PiAgentClient;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla only shows why a server refused the login on a screen nobody sees on a headless client. Logging it lets the
 * launcher report "not white-listed" or a failed bot login proof instead of retrying silently.
 */
@Mixin(ClientHandshakePacketListenerImpl.class)
abstract class LoginRefusedLogMixin {
	@Inject(method = "handleDisconnect", at = @At("HEAD"))
	private void piAgent$logRefusal(ClientboundLoginDisconnectPacket packet, CallbackInfo ci) {
		PiAgentClient.LOG.warn("pi-agent: the server refused the login: {}", packet.reason().getString());
	}
}
