package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.AABB;

/** The {@code job} action: begin a job (with its box and plan), review it, or finish it. Client thread. */
final class Jobs {
	private Jobs() {
	}

	static ActionResult act(ClientLevel level, AgentAction.Job job) {
		switch (job.mode()) {
			case "begin" -> {
				if (job.name().isEmpty()) {
					return ActionResult.fail(job.type(), "a job needs a name");
				}
				AABB area = null;
				if (job.from() != null && job.to() != null) {
					area = new AABB(Math.min(job.from().x(), job.to().x()), Math.min(job.from().y(), job.to().y()), Math.min(job.from().z(), job.to().z()),
						Math.max(job.from().x(), job.to().x()) + 1, Math.max(job.from().y(), job.to().y()) + 1, Math.max(job.from().z(), job.to().z()) + 1);
				}
				Plan plan = null;
				if (!job.plan().isEmpty()) {
					try {
						plan = Plan.freeze(level, job.plan());
					} catch (IllegalArgumentException e) {
						return ActionResult.fail(job.type(), "the plan: " + e.getMessage() + " (no job begun)");
					}
				}
				JsonObject data = Changes.begin(level, job.name(), area, plan);
				String box = data.has("area") ? " (its area: " + data.get("area") + ")" : "";
				String planned = plan == null ? "" : "; its plan: " + Plan.summary(data.getAsJsonObject("progress"))
					+ (plan.leftOut > 0 ? "; " + plan.leftOut + " spots of parts with only lay in chunks not loaded and were left out" : "");
				return ActionResult.ok(job.type(), "began job " + job.name() + box + planned
					+ (data.has("previousJobReview") ? "; the previous job was finished: see previousJobReview" : ""), data);
			}
			default -> {
				boolean end = job.mode().equals("finish");
				JsonObject review = Changes.review(level, end);
				if (review.get("job").getAsString().equals("none")) {
					return ActionResult.ok(job.type(), review.get("message").getAsString(), review);
				}
				JsonArray problems = review.getAsJsonArray("problems");
				String summary = problems.isEmpty() ? "tidy: nothing changed outside its area and nothing left behind"
					: String.join("; ", problems.asList().stream().map(JsonElement::getAsString).toList());
				if (review.has("inside") && review.getAsJsonObject("inside").size() > 0) {
					// what the job left changed in its own area: the work itself, and any hole dug on the way
					summary += "; inside its area, spots still changed: " + String.join(", ", review.getAsJsonObject("inside").entrySet().stream()
						.map(entry -> entry.getValue().getAsInt() + " " + entry.getKey()).toList());
				}
				if (review.has("progress")) {
					summary += "; its plan: " + Plan.summary(review.getAsJsonObject("progress"));
				}
				return ActionResult.ok(job.type(), (end ? "finished" : "reviewed") + " job " + review.get("job").getAsString() + ": " + summary, review);
			}
		}
	}
}
