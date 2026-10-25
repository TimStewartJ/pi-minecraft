package dev.timstewart.pibotlogin;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA256(secret, "pi-bot-login-v1" 0 lowercase(name) 0 nonce). Must match the client's BotLogin.proof. */
public final class Proof {
	private Proof() {}

	public static byte[] compute(String secret, String name, byte[] nonce) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			mac.update("pi-bot-login-v1".getBytes(StandardCharsets.UTF_8));
			mac.update((byte) 0);
			mac.update(name.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
			mac.update((byte) 0);
			return mac.doFinal(nonce);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
