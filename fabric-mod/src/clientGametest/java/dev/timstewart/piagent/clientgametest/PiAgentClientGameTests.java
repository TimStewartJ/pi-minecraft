package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.timstewart.piagent.AgentConfig;
import dev.timstewart.piagent.client.AgentHttpServer;
import dev.timstewart.piagent.client.PiAgentClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Walking skeleton check: a real client joins a survival dedicated server, and the agent API, called over real HTTP
 * with the real token, reports status and makes the player walk up to a block and break it by hand. The server must
 * agree the block is gone.
 */
public final class PiAgentClientGameTests implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("pi-agent-client-gametest");
	private static final int SERVER_PORT = 25591;
	/** The target block is this many blocks east of the player: beyond reach, so the player has to walk. */
	private static final int TARGET_DISTANCE = 7;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	private String baseUrl;
	private String token;

	@Override
	public void runTest(ClientGameTestContext ctx) {
		ctx.restoreDefaultGameOptions();
		ctx.runOnClient(mc -> {
			mc.options.pauseOnLostFocus = false;
			mc.options.renderDistance().set(6);
			mc.options.simulationDistance().set(6);
			mc.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
		});
		AgentHttpServer api = check(PiAgentClient.server(), "the pi-agent API did not start");
		baseUrl = "http://127.0.0.1:" + api.port();
		try {
			token = AgentConfig.load(FabricLoader.getInstance().getConfigDir().resolve("pi-agent.json")).token();
		} catch (Exception e) {
			throw new AssertionError("could not read the agent config", e);
		}

		Properties props = new Properties();
		props.setProperty("server-port", String.valueOf(SERVER_PORT));
		props.setProperty("gamemode", "survival");
		props.setProperty("difficulty", "peaceful");
		props.setProperty("view-distance", "6");
		props.setProperty("simulation-distance", "6");
		props.setProperty("max-tick-time", "-1");
		try (TestDedicatedServerContext server = ctx.worldBuilder().createServer(props);
			TestDedicatedServerConnection ignored = server.connect()) {
			ctx.waitFor(mc -> mc.player != null && mc.level != null && mc.player.onGround(), 1200);

			Response unauthorized = call(ctx, request("/status").GET().header("Authorization", "Bearer wrong").build());
			checkEqual("status without the token", unauthorized.status(), 401);

			Response status = call(ctx, authorized("/status").GET().build());
			checkEqual("status code", status.status(), 200);
			check(status.json().get("spawned").getAsBoolean(), "status says not spawned: %s", status.json());
			checkEqual("reported game mode", status.json().get("gameMode").getAsString(), "survival");
			checkEqual("server-side game mode", server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().gameMode.getGameModeForPlayer()), GameType.SURVIVAL);

			BlockPos feet = ctx.computeOnClient(mc -> mc.player.blockPosition());
			Vec3 start = ctx.computeOnClient(mc -> mc.player.position());
			BlockPos target = feet.east(TARGET_DISTANCE);
			server.runOnServer(s -> {
				s.overworld().setBlockAndUpdate(target, Blocks.DIRT.defaultBlockState());
				s.overworld().setBlockAndUpdate(target.above(), Blocks.AIR.defaultBlockState());
			});
			ctx.waitFor(mc -> mc.level.getBlockState(target).is(Blocks.DIRT), 200);

			Response unsupported = call(ctx, authorized("/act").POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"craft_item\",\"item\":\"oak_planks\"}")).build());
			checkEqual("unsupported action status", unsupported.status(), 200);
			check(!unsupported.json().get("ok").getAsBoolean(), "an unsupported action reported success: %s", unsupported.json());

			String dig = "{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":20000}"
				.formatted(target.getX(), target.getY(), target.getZ());
			Response dug = call(ctx, authorized("/act").POST(HttpRequest.BodyPublishers.ofString(dig)).build());
			LOG.info("dig_block answered {}: {}", dug.status(), dug.json());
			checkEqual("dig status code", dug.status(), 200);
			check(dug.json().get("ok").getAsBoolean(), "dig_block failed: %s", dug.json());
			checkEqual("block the agent reports it broke", dug.json().getAsJsonObject("data").get("block").getAsString(), "minecraft:dirt");
			check(server.computeOnServer(s -> s.overworld().getBlockState(target).isAir()), "the server still has a block at %s", target);
			double moved = ctx.computeOnClient(mc -> mc.player.position().distanceTo(start));
			check(moved >= 2.0, "the player only moved %.2f blocks; the target was out of reach and needed walking", moved);
			check(ctx.computeOnClient(mc -> !mc.options.keyUp.isDown() && !mc.options.keyJump.isDown()), "movement keys are still held after the action");

			Response after = call(ctx, authorized("/status").GET().build());
			check(!after.json().has("currentAction"), "an action is still running: %s", after.json());
			LOG.info("pi-agent walking skeleton passed: moved {} blocks and broke dirt at {}", "%.2f".formatted(moved), target.toShortString());
		}
	}

	private record Response(int status, JsonObject json) {
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(60));
	}

	private HttpRequest.Builder authorized(String path) {
		return request(path).header("Authorization", "Bearer " + token);
	}

	/** Sends without blocking the test thread: the client only ticks (and answers) while the test waits for ticks. */
	private Response call(ClientGameTestContext ctx, HttpRequest req) {
		CompletableFuture<HttpResponse<String>> pending = http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
		for (int ticks = 0; !pending.isDone(); ticks++) {
			check(ticks < 1200, "no HTTP answer to %s within 1200 ticks", req.uri());
			ctx.waitTick();
		}
		HttpResponse<String> response = pending.join();
		return new Response(response.statusCode(), JsonParser.parseString(response.body()).getAsJsonObject());
	}

	private static <T> T check(T value, String message) {
		if (value == null) {
			throw new AssertionError(message);
		}
		return value;
	}

	private static void check(boolean condition, String format, Object... args) {
		if (!condition) {
			throw new AssertionError(format.formatted(args));
		}
	}

	private static void checkEqual(String what, Object actual, Object expected) {
		if (!expected.equals(actual)) {
			throw new AssertionError(what + ": expected " + expected + " but was " + actual);
		}
	}
}
