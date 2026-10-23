package dev.timstewart.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Events for the agent (chat, players joining and leaving, disconnects), kept in a bounded buffer with increasing
 * sequence numbers. {@code GET /events?after=N&waitMs=M} returns everything after N, waiting up to M ms for the
 * first one, so a caller polling in a loop sees each event once and with little delay.
 */
public final class EventLog {
	static final int CAPACITY = 500;
	static final long MAX_WAIT_MS = 25_000;

	private final Deque<JsonObject> events = new ArrayDeque<>();
	private long nextSeq = 1;

	/** Adds an event of the given type; {@code fields} are copied into it. Any thread. */
	public synchronized void add(String type, JsonObject fields) {
		JsonObject event = fields == null ? new JsonObject() : fields.deepCopy();
		event.addProperty("seq", nextSeq++);
		event.addProperty("type", type);
		event.addProperty("timestamp", System.currentTimeMillis());
		events.addLast(event);
		while (events.size() > CAPACITY) {
			events.removeFirst();
		}
		notifyAll();
	}

	/** The newest sequence number handed out so far (0 if none). */
	public synchronized long lastSeq() {
		return nextSeq - 1;
	}

	/**
	 * Events with a sequence number above {@code after}, waiting up to {@code waitMs} if there are none yet. The result
	 * also carries {@code last} (the newest sequence number) and {@code dropped}: true when events after {@code after}
	 * fell out of the buffer before they were read.
	 */
	public synchronized JsonObject since(long after, long waitMs) throws InterruptedException {
		long deadline = System.currentTimeMillis() + Math.max(0, Math.min(waitMs, MAX_WAIT_MS));
		while (lastSeqLocked() <= after) {
			long remaining = deadline - System.currentTimeMillis();
			if (remaining <= 0) {
				break;
			}
			wait(remaining);
		}
		JsonArray list = new JsonArray();
		long oldest = events.isEmpty() ? nextSeq : events.peekFirst().get("seq").getAsLong();
		for (JsonObject event : events) {
			if (event.get("seq").getAsLong() > after) {
				list.add(event.deepCopy());
			}
		}
		JsonObject result = new JsonObject();
		result.add("events", list);
		result.addProperty("last", lastSeqLocked());
		result.addProperty("dropped", after + 1 < oldest && lastSeqLocked() > after);
		return result;
	}

	private long lastSeqLocked() {
		return nextSeq - 1;
	}
}
