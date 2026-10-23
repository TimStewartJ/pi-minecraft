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
	private static final int RESPAWN_DELAY_TICKS = 20;
	private static final int FIRST_RETRY_TICKS = 100;
	private static final int MAX_RETRY_TICKS = 1_200;
	/** Connected this long, the next disconnect starts again from the shortest pause. */
	private static final int STABLE_TICKS = 1_200;

	private final boolean autoRespawn;
	private final boolean autoReconnect;
	private String lastServer;
	private boolean wantConnected;
	private int deathTicks;
	private int offlineTicks;
	private int retryTicks = FIRST_RETRY_TICKS;
	private int connectedTicks;

	ConnectionKeeper(boolean autoRespawn, boolean autoReconnect) {
		this.autoRespawn = autoRespawn;
		this.autoReconnect = autoReconnect;
	}

	void tick(Minecraft mc) {
		if (mc.level != null && mc.player != null) {
			offlineTicks = 0;
			if (mc.getCurrentServer() != null && !mc.isLocalServer()) {
				lastServer = mc.getCurrentServer().ip;
				wantConnected = true;
			}
			if (++connectedTicks >= STABLE_TICKS) {
				retryTicks = FIRST_RETRY_TICKS;
			}
			tickRespawn(mc);
			return;
		}
		connectedTicks = 0;
		deathTicks = 0;
		if (!autoReconnect || !wantConnected || lastServer == null || mc.gui.screen() instanceof ConnectScreen) {
			offlineTicks = 0;
			return;
		}
		if (++offlineTicks >= retryTicks) {
			offlineTicks = 0;
			PiAgentClient.LOG.info("pi-agent: rejoining {} (next pause {} s if this fails)", lastServer, Math.min(retryTicks * 2, MAX_RETRY_TICKS) / 20);
			retryTicks = Math.min(retryTicks * 2, MAX_RETRY_TICKS);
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
		retryTicks = FIRST_RETRY_TICKS;
		offlineTicks = 0;
		join(mc, server);
	}

	private static void join(Minecraft mc, String server) {
		ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(server), new ServerData(server, server, ServerData.Type.OTHER), false, null);
	}
}
