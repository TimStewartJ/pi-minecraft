package dev.timstewart.piagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

class EventLogTest {
	private static JsonObject chat(String message) {
		JsonObject json = new JsonObject();
		json.addProperty("message", message);
		return json;
	}

	@Test
	void returnsEventsAfterASequenceNumberInOrder() throws Exception {
		EventLog log = new EventLog();
		log.add("chat", chat("a"));
		log.add("chat", chat("b"));
		log.add("player_joined", null);

		JsonObject all = log.since(0, 0);
		assertEquals(3, all.getAsJsonArray("events").size());
		assertEquals(3, all.get("last").getAsLong());
		assertFalse(all.get("dropped").getAsBoolean());

		JsonObject rest = log.since(1, 0);
		assertEquals(2, rest.getAsJsonArray("events").size());
		assertEquals("b", rest.getAsJsonArray("events").get(0).getAsJsonObject().get("message").getAsString());
		assertEquals("player_joined", rest.getAsJsonArray("events").get(1).getAsJsonObject().get("type").getAsString());
	}

	@Test
	void waitsForTheNextEvent() throws Exception {
		EventLog log = new EventLog();
		Thread producer = new Thread(() -> {
			try {
				Thread.sleep(50);
			} catch (InterruptedException ignored) {
			}
			log.add("chat", chat("late"));
		});
		long start = System.nanoTime();
		producer.start();
		JsonObject result = log.since(0, 5_000);
		long elapsedMs = (System.nanoTime() - start) / 1_000_000;
		assertEquals(1, result.getAsJsonArray("events").size());
		assertTrue(elapsedMs < 2_000, "returned as soon as the event arrived, took " + elapsedMs + " ms");
	}

	@Test
	void reportsEventsThatFellOutOfTheBuffer() throws Exception {
		EventLog log = new EventLog();
		for (int i = 0; i < EventLog.CAPACITY + 10; i++) {
			log.add("chat", chat("m" + i));
		}
		JsonObject result = log.since(0, 0);
		assertEquals(EventLog.CAPACITY, result.getAsJsonArray("events").size());
		assertTrue(result.get("dropped").getAsBoolean());
		assertFalse(log.since(log.lastSeq() - 1, 0).get("dropped").getAsBoolean());
	}
}
