package dev.timstewart.piagent.client;

import dev.timstewart.piagent.AgentConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PiAgentClient implements ClientModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("pi-agent");
	private static final ActionRunner RUNNER = new ActionRunner();
	private static volatile AgentHttpServer server;

	@Override
	public void onInitializeClient() {
		ClientTickEvents.END_CLIENT_TICK.register(RUNNER::tick);
		// an agent-driven client is usually in the background; the pause menu would stop it acting
		ClientLifecycleEvents.CLIENT_STARTED.register(mc -> mc.options.pauseOnLostFocus = false);
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
			AgentHttpServer running = server;
			if (running != null) {
				running.stop();
			}
		});
		try {
			AgentConfig config = AgentConfig.load(FabricLoader.getInstance().getConfigDir().resolve("pi-agent.json"));
			server = AgentHttpServer.start(config, RUNNER);
			LOG.info("pi-agent API listening on http://{}:{}", config.host(), server.port());
		} catch (Exception e) {
			LOG.error("pi-agent API failed to start; the agent cannot control this client", e);
		}
	}

	/** The running API, or null if it failed to start. */
	public static AgentHttpServer server() {
		return server;
	}

	public static ActionRunner runner() {
		return RUNNER;
	}
}
