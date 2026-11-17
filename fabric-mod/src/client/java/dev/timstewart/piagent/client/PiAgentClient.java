package dev.timstewart.piagent.client;

import dev.timstewart.piagent.AgentConfig;
import dev.timstewart.piagent.EventLog;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PiAgentClient implements ClientModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("pi-agent");
	private static final ActionRunner RUNNER = new ActionRunner();
	private static final EventLog EVENTS = new EventLog();
	private static final GameEvents GAME_EVENTS = new GameEvents(EVENTS);
	private static volatile AgentHttpServer server;
	private static ConnectionKeeper keeper;
	private static Guardian guardian;
	private static Housekeeping housekeeping;
	private static Litter litter;

	@Override
	public void onInitializeClient() {
		Thread gameMainThread = Thread.currentThread();
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			// reflexes first: a fight starting this tick interrupts the agent's action before it moves again
			if (guardian != null) {
				guardian.tick(mc);
			}
			Hurts.tick(mc, EVENTS, guardian);
			if (housekeeping != null) {
				housekeeping.tick(mc);
			}
			Deaths.tick(mc);
			SpawnBed.check(mc, RUNNER.agentActionRunning());
			WorldEdits.tick(mc);
		Doors.tick(mc);
			Sightings.tick(mc);
			Seen.tick(mc);
			RUNNER.tick(mc);
			if (litter != null) {
				litter.tick(mc);
			}
			GAME_EVENTS.tick(mc);
			if (keeper != null) {
				keeper.tick(mc);
			}
			// last: whatever turned the head this tick, the look the server gets keeps off endermen's eyes
			Gaze.tick(mc);
		});
		GAME_EVENTS.register();
		ClientChunkEvents.CHUNK_LOAD.register(Seen::chunkLoaded);
		BotLoginResponder.register();
		// an agent-driven client is usually in the background; the pause menu would stop it acting
		ClientLifecycleEvents.CLIENT_STARTED.register(mc -> mc.options.pauseOnLostFocus = false);
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
			AgentHttpServer running = server;
			if (running != null) {
				running.stop();
			}
			if (FabricLoader.getInstance().isModLoaded("baritone")) {
				exitWhenMainThreadEnds(gameMainThread);
			}
		});
		try {
			AgentConfig config = AgentConfig.load(FabricLoader.getInstance().getConfigDir().resolve("pi-agent.json"));
			keeper = new ConnectionKeeper(config.autoRespawn(), config.autoReconnect());
			RUNNER.connectionKeeper(keeper);
			guardian = new Guardian(RUNNER, EVENTS, config.guardian());
			RUNNER.guardian(guardian);
			housekeeping = new Housekeeping(RUNNER, EVENTS);
			RUNNER.housekeeping(housekeeping);
			litter = new Litter(RUNNER, FabricLoader.getInstance().getConfigDir().resolve("pi-agent-litter.json"));
			Changes.load(FabricLoader.getInstance().getConfigDir().resolve("pi-agent-changes.json"));
			Seen.load(FabricLoader.getInstance().getConfigDir().resolve("pi-agent-seen.json"));
			server = AgentHttpServer.start(config, RUNNER, EVENTS);
			LOG.info("pi-agent API listening on http://{}:{}", config.host(), server.port());
		} catch (Exception e) {
			LOG.error("pi-agent API failed to start; the agent cannot control this client", e);
		}
	}

	/**
	 * Baritone's path-calculation pool uses non-daemon threads that are never shut down, so after a normal quit the JVM
	 * would stay alive until vanilla's shutdown watchdog crashes it (exit code -8 and a crash report). Once the game's
	 * main thread has finished (everything is saved by then), exit normally instead. Crashes are unaffected: they exit
	 * with their own code before the main thread returns.
	 */
	private static void exitWhenMainThreadEnds(Thread gameMainThread) {
		Thread exiter = new Thread(() -> {
			try {
				gameMainThread.join();
				Thread.sleep(1_000);
			} catch (InterruptedException e) {
				return;
			}
			LOG.info("pi-agent: exiting after a normal quit (Baritone's worker threads would otherwise keep the JVM alive)");
			System.exit(0);
		}, "pi-agent-exit");
		exiter.setDaemon(true);
		exiter.start();
	}

	/** The running API, or null if it failed to start. */
	public static AgentHttpServer server() {
		return server;
	}

	static Housekeeping housekeeping() {
		return housekeeping;
	}

	static Guardian guardian() {
		return guardian;
	}

	static Litter litter() {
		return litter;
	}

	public static ActionRunner runner() {
		return RUNNER;
	}

	public static EventLog events() {
		return EVENTS;
	}
}
