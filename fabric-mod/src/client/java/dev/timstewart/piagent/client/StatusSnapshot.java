package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** What {@code GET /status} reports, shaped like the TypeScript {@code NpcStatus}. Client thread only. */
final class StatusSnapshot {
	private StatusSnapshot() {
	}

	static JsonObject capture(Minecraft mc, ActionRunner runner) {
		JsonObject json = new JsonObject();
		LocalPlayer player = mc.player;
		json.addProperty("connected", mc.getConnection() != null);
		json.addProperty("spawned", player != null && mc.level != null);
		json.addProperty("username", mc.getUser().getName());
		json.addProperty("version", FabricLoader.getInstance().getModContainer("minecraft")
			.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown"));
		if (player != null) {
			json.addProperty("health", player.getHealth());
			json.addProperty("food", player.getFoodData().getFoodLevel());
			json.add("position", ActionRunner.vec(player.position()));
			Housekeeping housekeeping = PiAgentClient.housekeeping();
			if (housekeeping != null) {
				json.add("inventory", housekeeping.status(player));
			}
			if (!player.getMainHandItem().isEmpty()) {
				json.addProperty("heldItem", Inventories.id(player.getMainHandItem().getItem()));
			}
		}
		if (mc.gameMode != null) {
			json.addProperty("gameMode", mc.gameMode.getPlayerMode().getName());
		}
		if (mc.getCurrentServer() != null) {
			json.addProperty("server", mc.getCurrentServer().ip);
		}
		String action = runner.currentType();
		if (action != null) {
			json.addProperty("currentAction", action);
		}
		if (runner.following() != null) {
			json.addProperty("following", runner.following());
		}
		Guardian guardian = PiAgentClient.guardian();
		if (guardian != null) {
			json.add("guardian", guardian.status());
		}
		Navigator navigator = runner.navigator();
		json.addProperty("pathfinding", navigator == null ? "none" : navigator.name());
		if (navigator != null) {
			json.addProperty("navigation", navigator.activity());
		}
		return json;
	}
}
