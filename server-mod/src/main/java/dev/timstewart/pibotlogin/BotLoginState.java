package dev.timstewart.pibotlogin;

import org.jspecify.annotations.Nullable;

/** Per-login state added to ServerLoginPacketListenerImpl by the mixin. */
public interface BotLoginState {
	boolean pibotlogin$isBotLogin();

	byte @Nullable [] pibotlogin$nonce();

	void pibotlogin$setNonce(byte @Nullable [] nonce);

	void pibotlogin$setProven();
}
