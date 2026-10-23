package dev.timstewart.piagent;

import com.google.gson.JsonObject;

/** The outcome of an action, shaped like the TypeScript {@code ActionResult}. */
public record ActionResult(boolean ok, String action, String message, JsonObject data) {
	public static ActionResult ok(String action, String message, JsonObject data) {
		return new ActionResult(true, action, message, data);
	}

	public static ActionResult fail(String action, String message) {
		return new ActionResult(false, action, message, null);
	}

	/** A failure that still reports what happened, for example how many items were moved before it stopped. */
	public static ActionResult fail(String action, String message, JsonObject data) {
		return new ActionResult(false, action, message, data);
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("ok", ok);
		json.addProperty("action", action);
		if (message != null) {
			json.addProperty("message", message);
		}
		if (data != null) {
			json.add("data", data);
		}
		return json;
	}
}
