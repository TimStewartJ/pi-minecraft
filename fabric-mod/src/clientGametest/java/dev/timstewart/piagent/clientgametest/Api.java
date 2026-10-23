package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** The agent API over real HTTP. Calls never block the test thread: the client only ticks while the test waits. */
final class Api {
	record Response(int status, JsonObject json) {
		boolean ok() {
			return json.has("ok") && json.get("ok").getAsBoolean();
		}

		String message() {
			return json.has("message") ? json.get("message").getAsString() : "";
		}

		JsonObject data() {
			return json.has("data") && json.get("data").isJsonObject() ? json.getAsJsonObject("data") : new JsonObject();
		}
	}

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	private final ClientGameTestContext ctx;
	private final String baseUrl;
	private final String token;

	Api(ClientGameTestContext ctx, int port, String token) {
		this.ctx = ctx;
		this.baseUrl = "http://127.0.0.1:" + port;
		this.token = token;
	}

	Response get(String path) {
		return call(request(path, token).GET().build());
	}

	Response getWithToken(String path, String otherToken) {
		return call(request(path, otherToken).GET().build());
	}

	Response post(String path, String body) {
		return call(request(path, token).POST(HttpRequest.BodyPublishers.ofString(body)).build());
	}

	Response act(String json) {
		return post("/act", json);
	}

	Response act(String format, Object... args) {
		return act(String.format(java.util.Locale.ROOT, format, args));
	}

	/** Starts an action without waiting for its answer; {@link #await} gets it later. */
	CompletableFuture<HttpResponse<String>> actLater(String format, Object... args) {
		String body = String.format(java.util.Locale.ROOT, format, args);
		return http.sendAsync(request("/act", token).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest.Builder request(String path, String bearer) {
		return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(150)).header("Authorization", "Bearer " + bearer);
	}

	private Response call(HttpRequest request) {
		return await(http.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
	}

	Response await(CompletableFuture<HttpResponse<String>> pending) {
		// real time, not ticks: the test may run the game faster than normal
		long deadline = System.nanoTime() + 150_000_000_000L;
		while (!pending.isDone()) {
			Check.that(System.nanoTime() - deadline < 0, "no HTTP answer within 150 s");
			ctx.waitTick();
		}
		HttpResponse<String> response = pending.join();
		return new Response(response.statusCode(), JsonParser.parseString(response.body()).getAsJsonObject());
	}
}
