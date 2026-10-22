package dev.timstewart.piagent.client;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import dev.timstewart.piagent.AgentConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.client.Minecraft;

/**
 * Localhost-only HTTP API for the agent. Every request needs {@code Authorization: Bearer <token>}.
 * <ul>
 * <li>{@code GET /status}: connection, player and current action.</li>
 * <li>{@code POST /act}: one action as JSON; answers when the action finishes, fails or times out.</li>
 * </ul>
 * Game state is only touched on the client thread; HTTP threads wait for it.
 */
public final class AgentHttpServer {
	private static final int MAX_BODY_BYTES = 64 * 1024;
	private static final long STATUS_TIMEOUT_MS = 5_000;
	private static final long ACTION_GRACE_MS = 5_000;
	private static final Gson GSON = new Gson();

	private final HttpServer http;
	private final ExecutorService executor;
	private final byte[] expectedAuth;
	private final ActionRunner runner;

	private AgentHttpServer(HttpServer http, ExecutorService executor, String token, ActionRunner runner) {
		this.http = http;
		this.executor = executor;
		this.expectedAuth = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
		this.runner = runner;
	}

	static AgentHttpServer start(AgentConfig config, ActionRunner runner) throws IOException {
		HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), config.port()), 0);
		ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
			Thread thread = new Thread(r, "pi-agent-http");
			thread.setDaemon(true);
			return thread;
		});
		AgentHttpServer server = new AgentHttpServer(http, executor, config.token(), runner);
		http.createContext("/status", server::handleStatus);
		http.createContext("/act", server::handleAct);
		http.setExecutor(executor);
		http.start();
		return server;
	}

	public int port() {
		return http.getAddress().getPort();
	}

	void stop() {
		http.stop(0);
		executor.shutdownNow();
	}

	private void handleStatus(HttpExchange exchange) throws IOException {
		try {
			if (!authorized(exchange) || !method(exchange, "GET")) {
				return;
			}
			JsonObject status = Minecraft.getInstance().submit(() -> StatusSnapshot.capture(Minecraft.getInstance(), runner))
				.get(STATUS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
			send(exchange, 200, status);
		} catch (TimeoutException e) {
			send(exchange, 503, error("the game did not answer within " + STATUS_TIMEOUT_MS + " ms"));
		} catch (Exception e) {
			PiAgentClient.LOG.warn("status request failed", e);
			send(exchange, 500, error("status failed: " + e));
		} finally {
			exchange.close();
		}
	}

	private void handleAct(HttpExchange exchange) throws IOException {
		try {
			if (!authorized(exchange) || !method(exchange, "POST")) {
				return;
			}
			AgentAction action;
			String type = "unknown";
			try {
				JsonObject body = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
				if (body.has("type") && body.get("type").isJsonPrimitive()) {
					type = body.get("type").getAsString();
				}
				action = AgentAction.parse(body);
			} catch (AgentAction.UnsupportedActionException e) {
				send(exchange, 200, ActionResult.fail(e.type(), e.getMessage()).toJson());
				return;
			} catch (IllegalArgumentException | IllegalStateException | JsonParseException | IOException e) {
				send(exchange, 400, ActionResult.fail(type, "bad request: " + e.getMessage()).toJson());
				return;
			}
			ActionResult result;
			try {
				result = runner.submit(action).get(action.timeoutMs() + ACTION_GRACE_MS, TimeUnit.MILLISECONDS);
			} catch (TimeoutException e) {
				runner.submit(new AgentAction.Cancel());
				result = ActionResult.fail(action.type(), "no answer from the game within the action's timeout");
			}
			send(exchange, 200, result.toJson());
		} catch (Exception e) {
			PiAgentClient.LOG.warn("action request failed", e);
			send(exchange, 500, error("action failed: " + e));
		} finally {
			exchange.close();
		}
	}

	private boolean authorized(HttpExchange exchange) throws IOException {
		String header = exchange.getRequestHeaders().getFirst("Authorization");
		if (header != null && MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), expectedAuth)) {
			return true;
		}
		send(exchange, 401, error("unauthorized"));
		return false;
	}

	private static boolean method(HttpExchange exchange, String expected) throws IOException {
		if (expected.equals(exchange.getRequestMethod())) {
			return true;
		}
		exchange.getResponseHeaders().set("Allow", expected);
		send(exchange, 405, error("use " + expected));
		return false;
	}

	private static String readBody(HttpExchange exchange) throws IOException {
		try (InputStream in = exchange.getRequestBody()) {
			byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
			if (body.length > MAX_BODY_BYTES) {
				throw new IOException("body larger than " + MAX_BODY_BYTES + " bytes");
			}
			return new String(body, StandardCharsets.UTF_8);
		}
	}

	private static JsonObject error(String message) {
		JsonObject json = new JsonObject();
		json.addProperty("ok", false);
		json.addProperty("message", message);
		return json;
	}

	private static void send(HttpExchange exchange, int status, JsonObject body) throws IOException {
		byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
	}
}
