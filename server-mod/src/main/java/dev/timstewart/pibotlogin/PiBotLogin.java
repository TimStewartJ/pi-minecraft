package dev.timstewart.pibotlogin;

import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import io.netty.buffer.Unpooled;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.UserWhiteList;
import net.minecraft.server.players.UserWhiteListEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A login under the configured bot name skips Mojang authentication and gets the name's offline profile, but is held
 * in the login phase until the client answers a fresh 32-byte challenge with {@link Proof}. A missing or wrong answer
 * disconnects it before the whitelist check and before a player exists. Every other name authenticates exactly as on
 * a vanilla online-mode server. A proven bot then plays as a normal player, except that its chat (it has no Mojang
 * chat key) is relayed as server chat and it may skip the player limit.
 */
public final class PiBotLogin implements ModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("pi-bot-login");
	public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("pi_bot_login", "proof");
	private static final int NONCE_BYTES = 32;
	private static final SecureRandom RANDOM = new SecureRandom();
	/** Offline UUIDs that proved the secret. Only the bypass hands out the bot's offline UUID on an online server. */
	private static final Set<UUID> PROVEN = ConcurrentHashMap.newKeySet();
	private static volatile LoginConfig config = LoginConfig.DISABLED;

	@Override
	public void onInitialize() {
		reload();
		ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, synchronizer) -> {
			BotLoginState state = (BotLoginState) handler;
			if (!state.pibotlogin$isBotLogin()) {
				return;
			}
			byte[] nonce = new byte[NONCE_BYTES];
			RANDOM.nextBytes(nonce);
			state.pibotlogin$setNonce(nonce);
			FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
			buf.writeByteArray(nonce);
			sender.sendPacket(CHANNEL, buf);
		});
		ServerLoginNetworking.registerGlobalReceiver(CHANNEL, (server, handler, understood, buf, synchronizer, responseSender) -> {
			BotLoginState state = (BotLoginState) handler;
			byte[] nonce = state.pibotlogin$nonce();
			if (!state.pibotlogin$isBotLogin() || nonce == null) {
				return;
			}
			state.pibotlogin$setNonce(null);
			LoginConfig current = config;
			if (!understood) {
				LOGGER.warn("{} did not answer the bot login challenge", handler.getUserName());
				handler.disconnect(Component.literal("Bot login proof missing"));
				return;
			}
			byte[] answer = buf.readByteArray(64);
			if (!current.enabled() || !MessageDigest.isEqual(answer, Proof.compute(current.secret(), current.botName(), nonce))) {
				LOGGER.warn("{} answered the bot login challenge wrongly", handler.getUserName());
				handler.disconnect(Component.literal("Bot login proof invalid"));
				return;
			}
			state.pibotlogin$setProven();
			PROVEN.add(UUIDUtil.createOfflinePlayerUUID(current.botName()));
			LOGGER.info("{} proved the bot login secret", handler.getUserName());
		});
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommand(dispatcher));
	}

	private static String reload() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve(LoginConfig.FILE_NAME);
		try {
			config = LoginConfig.load(file);
		} catch (IOException | RuntimeException e) {
			config = LoginConfig.DISABLED;
			LOGGER.error("bot login disabled: could not use {}", file, e);
			return "Bot login disabled: " + e.getMessage();
		}
		String message = config.enabled()
			? "Bot login enabled for " + config.botName() + " (offline UUID " + botProfile().id() + "), from "
				+ (config.allowedAddresses().isEmpty() ? "any address" : String.join(", ", config.allowedAddresses()))
			: "Bot login disabled: no " + file;
		LOGGER.info(message);
		return message;
	}

	/** Called by the login mixin once the name was validated: should this login take the bot path? */
	public static boolean isBotLogin(String name, SocketAddress address) {
		LoginConfig current = config;
		if (!current.isBotName(name)) {
			return false;
		}
		String host = address instanceof InetSocketAddress inet && inet.getAddress() != null ? inet.getAddress().getHostAddress() : String.valueOf(address);
		if (!current.addressAllowed(host)) {
			LOGGER.warn("'{}' from {} is not on the bot address list; authenticating with Mojang instead", name, host);
			return false;
		}
		return true;
	}

	public static NameAndId botProfile() {
		LoginConfig current = config;
		return new NameAndId(UUIDUtil.createOfflinePlayerUUID(current.botName()), current.botName());
	}

	public static boolean isProvenBot(UUID id) {
		return PROVEN.contains(id);
	}

	public static boolean bypassesPlayerLimit(UUID id) {
		return config.bypassPlayerLimit() && isProvenBot(id);
	}

	private static void registerCommand(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("botlogin")
			.requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
			.executes(c -> status(c.getSource()))
			.then(Commands.literal("status").executes(c -> status(c.getSource())))
			.then(Commands.literal("reload").executes(c -> {
				String message = reload();
				c.getSource().sendSuccess(() -> Component.literal(message), true);
				return config.enabled() ? 1 : 0;
			}))
			.then(Commands.literal("whitelist")
				.then(Commands.literal("add").executes(c -> whitelist(c.getSource(), true)))
				.then(Commands.literal("remove").executes(c -> whitelist(c.getSource(), false)))));
	}

	private static int status(CommandSourceStack source) {
		LoginConfig current = config;
		if (!current.enabled()) {
			source.sendFailure(Component.literal("Bot login is disabled (config/" + LoginConfig.FILE_NAME + ")"));
			return 0;
		}
		NameAndId bot = botProfile();
		boolean listed = source.getServer().getPlayerList().getWhiteList().isWhiteListed(bot);
		source.sendSuccess(() -> Component.literal("Bot login: " + bot.name() + " (offline UUID " + bot.id() + "), "
			+ (listed ? "whitelisted" : "NOT whitelisted (/botlogin whitelist add)") + ", from "
			+ (current.allowedAddresses().isEmpty() ? "any address" : String.join(", ", current.allowedAddresses()))
			+ (current.bypassPlayerLimit() ? ", ignores the player limit" : "")), false);
		return 1;
	}

	/** The vanilla /whitelist looks names up with Mojang, which gives a real account's UUID; this adds the bot's own. */
	private static int whitelist(CommandSourceStack source, boolean add) {
		if (!config.enabled()) {
			source.sendFailure(Component.literal("Bot login is disabled (config/" + LoginConfig.FILE_NAME + ")"));
			return 0;
		}
		NameAndId bot = botProfile();
		UserWhiteList list = source.getServer().getPlayerList().getWhiteList();
		if (list.isWhiteListed(bot) == add) {
			source.sendFailure(Component.literal(bot.name() + (add ? " is already whitelisted" : " is not whitelisted")));
			return 0;
		}
		if (add) {
			list.add(new UserWhiteListEntry(bot));
		} else {
			list.remove(new UserWhiteListEntry(bot));
			source.getServer().kickUnlistedPlayers();
		}
		source.sendSuccess(() -> Component.literal((add ? "Whitelisted " : "Removed from the whitelist: ") + bot.name() + " (" + bot.id() + ")"), true);
		return 1;
	}
}
