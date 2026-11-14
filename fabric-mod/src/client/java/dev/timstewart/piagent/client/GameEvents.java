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
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.level.GameType;

/**
 * Turns what the player hears and sees into agent events: chat (public, whispers to the player, server messages), the
 * server's word on sleeping (who is asleep and how many must be for the night to pass) and players joining or leaving
 * the tab list. The player's own messages are skipped.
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
				TranslatableContents translatable = message.getContents() instanceof TranslatableContents contents ? contents : null;
				lastOverlay = message.getString();
				lastOverlayKey = translatable == null ? null : translatable.getKey();
				lastOverlayAt = System.currentTimeMillis();
				SleepNotice sleep = translatable == null ? null : SleepNotice.of(translatable, Minecraft.getInstance(), lastOverlayAt);
				if (sleep != null) {
					lastSleep = sleep;
					log.add("sleep_status", sleep.json());
				}
			} else {
				if (message.getContents() instanceof TranslatableContents contents && contents.getKey().equals("block.minecraft.set_spawn")) {
					lastSpawnSetAt = System.currentTimeMillis();
				}
				log.add("chat", chat("system", null, message.getString()));
			}
		});
	}

	private static volatile long lastSpawnSetAt;

	/** Whether the game said the respawn point was set (lying down in a bed sets it, by day too) since {@code sinceMillis}. */
	static boolean spawnSetSince(long sinceMillis) {
		return lastSpawnSetAt >= sinceMillis;
	}

	private static volatile String lastOverlay;
	private static volatile String lastOverlayKey;
	private static volatile long lastOverlayAt;
	private static volatile SleepNotice lastSleep;

	/** Forgets the last action bar message, word on sleeping and respawn point set (the harness's {@code forget}). */
	static void forget() {
		lastSpawnSetAt = 0;
		lastOverlay = null;
		lastOverlayKey = null;
		lastOverlayAt = 0;
		lastSleep = null;
	}

	/**
	 * What the server said about sleeping, which it says to everyone in the world whenever someone gets into or out of a
	 * bed: enough players are asleep for the night to pass, or how many are asleep and how many are needed. How many are
	 * needed is a server setting (the playersSleepingPercentage game rule) that a player cannot read otherwise.
	 *
	 * @param asleep players asleep, or -1 when the server only said there are enough
	 * @param needed players needed asleep for the night to pass, or -1 when not said
	 * @param active players in the tab list who are not spectators (the bot included): who the server counts, as far as
	 * a player can tell (it counts only those in the same world)
	 */
	record SleepNotice(boolean enough, boolean never, int asleep, int needed, int active, long at) {
		static SleepNotice of(TranslatableContents message, Minecraft mc, long at) {
			int active = activePlayers(mc);
			return switch (message.getKey()) {
				case "sleep.skipping_night" -> new SleepNotice(true, false, -1, -1, active, at);
				// the server is set so that sleeping never passes the night (said only to who lies down)
				case "sleep.not_possible" -> new SleepNotice(false, true, -1, -1, active, at);
				case "sleep.players_sleeping" -> {
					Object[] args = message.getArgs();
					int asleep = args.length > 0 ? number(args[0]) : -1;
					int needed = args.length > 1 ? number(args[1]) : -1;
					yield asleep < 0 || needed < 0 ? null : new SleepNotice(asleep >= needed, false, asleep, needed, active, at);
				}
				default -> null;
			};
		}

		/** The notice in plain words: what it means for the night. */
		String describe() {
			if (never) {
				return "the game says no amount of rest can pass this night: on this server sleeping never skips the night";
			}
			if (asleep < 0) {
				return "the game says enough players are asleep for the night to pass";
			}
			return "the game says " + asleep + " of the " + needed + " players needed for the night to pass " + (asleep == 1 ? "is" : "are") + " asleep";
		}

		JsonObject json() {
			JsonObject json = new JsonObject();
			json.addProperty("enough", enough);
			if (never) {
				json.addProperty("never", true);
			}
			if (asleep >= 0) {
				json.addProperty("asleep", asleep);
				json.addProperty("needed", needed);
			}
			json.addProperty("active", active);
			return json;
		}

		private static int number(Object arg) {
			String text = arg instanceof Number n ? Integer.toString(n.intValue()) : arg instanceof Component c ? c.getString() : String.valueOf(arg);
			try {
				return Integer.parseInt(text.trim());
			} catch (NumberFormatException e) {
				return -1;
			}
		}

		private static int activePlayers(Minecraft mc) {
			if (mc.getConnection() == null) {
				return 0;
			}
			int active = 0;
			for (PlayerInfo info : mc.getConnection().getOnlinePlayers()) {
				if (info.getGameMode() != GameType.SPECTATOR) {
					active++;
				}
			}
			return active;
		}
	}

	/** The server's latest word on sleeping since {@code sinceMillis}, or null. */
	static SleepNotice sleepSince(long sinceMillis) {
		SleepNotice sleep = lastSleep;
		return sleep != null && sleep.at() >= sinceMillis ? sleep : null;
	}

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
