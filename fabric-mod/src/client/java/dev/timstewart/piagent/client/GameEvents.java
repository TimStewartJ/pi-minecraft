package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import dev.timstewart.piagent.EventLog;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;

/**
 * Turns what the player hears and sees into agent events: chat (public, whispers to the player, server messages) and
 * players joining or leaving the tab list. The player's own messages are skipped.
 */
final class GameEvents {
	private final EventLog log;
	private final Map<UUID, String> onlinePlayers = new HashMap<>();
	private boolean trackingPlayers;

	GameEvents(EventLog log) {
		this.log = log;
	}

	void register() {
		ClientReceiveMessageEvents.CHAT.register(this::onChat);
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			// overlay messages are the action bar, not chat: kept for the action that caused one (a bed's refusal)
			if (overlay) {
				lastOverlay = message.getString();
				lastOverlayKey = message.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents translatable ? translatable.getKey() : null;
				lastOverlayAt = System.currentTimeMillis();
			} else {
				log.add("chat", chat("system", null, message.getString()));
			}
		});
	}

	private static volatile String lastOverlay;
	private static volatile String lastOverlayKey;
	private static volatile long lastOverlayAt;

	/** The latest action bar message shown since {@code sinceMillis}, or null. */
	static String overlaySince(long sinceMillis) {
		String text = lastOverlay;
		return text != null && lastOverlayAt >= sinceMillis ? text : null;
	}

	/**
	 * The latest action bar message since {@code sinceMillis} that is a bed's refusal (too far, not safe, only at
	 * night, occupied...), not the server's notice of who is sleeping; null if none.
	 */
	static String bedRefusalSince(long sinceMillis) {
		String key = lastOverlayKey;
		return key != null && key.startsWith("block.minecraft.bed.") ? overlaySince(sinceMillis) : null;
	}

	private void onChat(Component message, PlayerChatMessage signed, GameProfile sender, ChatType.Bound params, java.time.Instant receivedAt) {
		Minecraft mc = Minecraft.getInstance();
		if (sender != null && mc.player != null && sender.id().equals(mc.player.getUUID())) {
			return;
		}
		if (params.chatType().is(ChatType.MSG_COMMAND_OUTGOING) || params.chatType().is(ChatType.TEAM_MSG_COMMAND_OUTGOING)) {
			return;
		}
		boolean whisper = params.chatType().is(ChatType.MSG_COMMAND_INCOMING) || params.chatType().is(ChatType.TEAM_MSG_COMMAND_INCOMING);
		String username = sender != null ? sender.name() : params.name().getString();
		JsonObject event = chat(whisper ? "whisper" : "public", username, plainText(message, signed, params));
		// where the speaker is and what they look at, as they speak: what "this", "that" and "here" refer to
		JsonObject speaker = Pointing.ofSpeaker(mc.level, mc.player, sender == null ? null : sender.id(), username);
		if (speaker != null) {
			event.add("speaker", speaker);
		}
		log.add("chat", event);
	}

	/** The message without its decoration ("<name> ", "[Server] ", "name whispers to you: "). */
	static String plainText(Component message, PlayerChatMessage signed, ChatType.Bound params) {
		if (signed != null) {
			return signed.signedContent();
		}
		String full = message.getString();
		String prefix = params.decorate(Component.empty()).getString();
		return !prefix.isEmpty() && full.startsWith(prefix) ? full.substring(prefix.length()) : full;
	}

	private static JsonObject chat(String kind, String username, String message) {
		JsonObject json = new JsonObject();
		json.addProperty("kind", kind);
		if (username != null) {
			json.addProperty("username", username);
		}
		json.addProperty("message", message);
		return json;
	}

	/** Reports players joining or leaving the tab list since the last tick. Client thread. */
	void tick(Minecraft mc) {
		if (mc.getConnection() == null || mc.player == null) {
			onlinePlayers.clear();
			trackingPlayers = false;
			return;
		}
		Map<UUID, String> now = new HashMap<>();
		for (PlayerInfo info : mc.getConnection().getOnlinePlayers()) {
			now.put(info.getProfile().id(), info.getProfile().name());
		}
		if (trackingPlayers) {
			for (Map.Entry<UUID, String> entry : now.entrySet()) {
				if (!onlinePlayers.containsKey(entry.getKey()) && !entry.getKey().equals(mc.player.getUUID())) {
					log.add("player_joined", username(entry.getValue()));
				}
			}
			for (Map.Entry<UUID, String> entry : onlinePlayers.entrySet()) {
				if (!now.containsKey(entry.getKey())) {
					log.add("player_left", username(entry.getValue()));
				}
			}
		}
		onlinePlayers.clear();
		onlinePlayers.putAll(now);
		trackingPlayers = true;
	}

	private static JsonObject username(String name) {
		JsonObject json = new JsonObject();
		json.addProperty("username", name);
		return json;
	}
}
