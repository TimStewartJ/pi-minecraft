package dev.timstewart.pibotlogin.mixin;

import com.mojang.authlib.GameProfile;
import dev.timstewart.pibotlogin.BotLoginState;
import dev.timstewart.pibotlogin.PiBotLogin;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerImplMixin implements BotLoginState {
	@Shadow @Final private MinecraftServer server;
	@Shadow @Final private Connection connection;

	@Shadow
	protected abstract void startClientVerification(GameProfile profile);

	@Shadow
	public abstract void disconnect(Component component);

	@Unique private boolean botLogin;
	@Unique private boolean proven;
	@Unique private byte @Nullable [] nonce;

	/** Where vanilla chooses between Mojang authentication and an offline profile, after the name was validated. */
	@Inject(method = "handleHello", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;usesAuthentication()Z"), cancellable = true)
	private void pibotlogin$botLogin(ServerboundHelloPacket packet, CallbackInfo ci) {
		if (!this.server.usesAuthentication() || this.connection.isMemoryConnection()) {
			return;
		}
		if (!PiBotLogin.isBotLogin(packet.name(), this.connection.getRemoteAddress())) {
			return;
		}
		this.botLogin = true;
		PiBotLogin.LOGGER.info("bot login for '{}': no Mojang authentication, challenge follows", packet.name());
		this.startClientVerification(UUIDUtil.createOfflineProfile(PiBotLogin.botProfile().name()));
		ci.cancel();
	}

	/** Nothing past the login phase (whitelist, bans, player creation) happens for the bot without a valid proof. */
	@Inject(method = "verifyLoginAndFinishConnectionSetup", at = @At("HEAD"), cancellable = true)
	private void pibotlogin$requireProof(GameProfile profile, CallbackInfo ci) {
		if (this.botLogin && !this.proven) {
			this.disconnect(Component.literal("Bot login proof missing"));
			ci.cancel();
		}
	}

	@Override
	public boolean pibotlogin$isBotLogin() {
		return this.botLogin;
	}

	@Override
	public byte @Nullable [] pibotlogin$nonce() {
		return this.nonce;
	}

	@Override
	public void pibotlogin$setNonce(byte @Nullable [] nonce) {
		this.nonce = nonce;
	}

	@Override
	public void pibotlogin$setProven() {
		this.proven = true;
	}
}
