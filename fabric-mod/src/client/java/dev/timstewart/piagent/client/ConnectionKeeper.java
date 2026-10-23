package dev.timstewart.piagent.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/**
 * Keeps an unattended NPC client in the game: presses Respawn a second after death, and after a kick or a lost
 * connection rejoins the last server with growing pauses (5 s doubling up to 60 s). A disconnect the agent asked for
 * turns rejoining off until the next {@link #connect}. Client thread only.
 */
final class ConnectionKeeper {
	/** Game ticks between death and pressing Respawn. */
	private static final int RESPAWN_DELAY_TICKS = 20;
	/** Rejoin pauses and the "stable" time are real time: off the server there is no game tick rate to follow. */
	private static final long FIRST_RETRY_MS = 5_000;
	private static final long MAX_RETRY_MS = 60_000;
	/** Connected this long, the next disconnect starts again from the shortest pause. */
	private static final long STABLE_MS = 60_000;

	private final boolean autoRespawn;
	private final boolean autoReconnect;
	private String lastServer;
	private boolean wantConnected;
	private int deathTicks;
	/** When the client was last seen off the server, or 0 while connected. */
	private long offlineSince;
	private long retryMs = FIRST_RETRY_MS;
	private long connectedSince;

	ConnectionKeeper(boolean autoRespawn, boolean autoReconnect) {
		this.autoRespawn = autoRespawn;
		this.autoReconnect = autoReconnect;
	}

	void tick(Minecraft mc) {
		long now = System.currentTimeMillis();
		if (mc.level != null && mc.player != null) {
			offlineSince = 0;
			if (mc.getCurrentServer() != null && !mc.isLocalServer()) {
				lastServer = mc.getCurrentServer().ip;
				wantConnected = true;
			}
			if (connectedSince == 0) {
				connectedSince = now;
			} else if (now - connectedSince >= STABLE_MS) {
				retryMs = FIRST_RETRY_MS;
			}
			tickRespawn(mc);
			return;
		}
		connectedSince = 0;
		deathTicks = 0;
		if (!autoReconnect || !wantConnected || lastServer == null || mc.gui.screen() instanceof ConnectScreen) {
			offlineSince = 0;
			return;
		}
		if (offlineSince == 0) {
			offlineSince = now;
		} else if (now - offlineSince >= retryMs) {
			offlineSince = 0;
			PiAgentClient.LOG.info("pi-agent: rejoining {} (next pause {} s if this fails)", lastServer, Math.min(retryMs * 2, MAX_RETRY_MS) / 1000);
			retryMs = Math.min(retryMs * 2, MAX_RETRY_MS);
			join(mc, lastServer);
		}
	}

	private void tickRespawn(Minecraft mc) {
		if (!autoRespawn || !(mc.gui.screen() instanceof DeathScreen) || !mc.player.isDeadOrDying()) {
			deathTicks = 0;
			return;
		}
		if (++deathTicks == RESPAWN_DELAY_TICKS) {
			PiAgentClient.LOG.info("pi-agent: respawning");
			mc.player.respawn();
		}
	}

	/** The agent left on purpose: stay out until told to connect again. */
	void disconnected() {
		wantConnected = false;
	}

	/** Joins a server now (and rejoins it after future kicks). */
	void connect(Minecraft mc, String server) {
		lastServer = server;
		wantConnected = true;
		retryMs = FIRST_RETRY_MS;
		offlineSince = 0;
		join(mc, server);
	}

	private static void join(Minecraft mc, String server) {
		ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(server), new ServerData(server, server, ServerData.Type.OTHER), false, null);
	}
}
