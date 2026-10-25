package dev.timstewart.piagent.client;

import dev.timstewart.piagent.BotLogin;
import dev.timstewart.piagent.client.mixin.ClientHandshakeAccessor;
import io.netty.buffer.Unpooled;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.networking.v1.ClientLoginNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;

/** Answers the pi-bot-login challenge of a server listed in config/pi-agent-login.json (see {@link BotLogin}). */
final class BotLoginResponder {
	private static final Identifier CHANNEL = Identifier.fromNamespaceAndPath(BotLogin.CHANNEL_NAMESPACE, BotLogin.CHANNEL_PATH);
	private static final int NONCE_MAX_BYTES = 64;

	private BotLoginResponder() {}

	static void register() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve("pi-agent-login.json");
		ClientLoginNetworking.registerGlobalReceiver(CHANNEL, (mc, handler, buf, listenerAdder) -> {
			byte[] nonce = buf.readByteArray(NONCE_MAX_BYTES);
			ServerData server = ((ClientHandshakeAccessor) handler).piAgent$serverData();
			String address = server != null ? server.ip : null;
			Optional<String> secret;
			try {
				secret = BotLogin.secretFor(file, address);
			} catch (Exception e) {
				PiAgentClient.LOG.error("pi-agent: could not read {}; not answering the bot login challenge", file, e);
				secret = Optional.empty();
			}
			if (secret.isEmpty()) {
				PiAgentClient.LOG.info("pi-agent: {} asked for a bot login proof, but {} has no secret for it; declining", address, file.getFileName());
				return CompletableFuture.completedFuture(null);
			}
			FriendlyByteBuf answer = new FriendlyByteBuf(Unpooled.buffer());
			answer.writeByteArray(BotLogin.proof(secret.get(), mc.getUser().getName(), nonce));
			PiAgentClient.LOG.info("pi-agent: answered the bot login challenge of {}", address);
			return CompletableFuture.completedFuture(answer);
		});
	}
}
