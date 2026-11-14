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
			// what protects it: armor points worn (0 to 20; each cuts damage by about 4 %) and a shield in the off hand
			JsonObject protection = new JsonObject();
			protection.addProperty("armor", player.getArmorValue());
			protection.addProperty("shield", player.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD));
			json.add("protection", protection);
			if (mc.level != null) {
				net.minecraft.core.BlockPos feet = player.blockPosition();
				json.addProperty("dimension", mc.level.dimension().identifier().toString());
				// the time of day, and whether it is dark outside: what decides whether a bed can be slept in (night, or a
				// thunderstorm); left out where time stands still (the Nether, the End): there is no day or night there
				if (!mc.level.dimensionType().hasFixedTime()) {
					JsonObject time = new JsonObject();
					time.addProperty("day", Math.floorMod(mc.level.getDefaultClockTime(), 24_000L));
					time.addProperty("dark", mc.level.isDarkOutside());
					json.add("time", time);
				}
				json.addProperty("sleeping", player.isSleeping());
				JsonObject light = new JsonObject();
				// block light 0 is where monsters can spawn; sky 0 means underground
				light.addProperty("block", mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, feet));
				light.addProperty("sky", mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, feet));
				light.addProperty("now", mc.level.getRawBrightness(feet, mc.level.getSkyDarken()));
				json.add("light", light);
				Litter litter = PiAgentClient.litter();
				if (litter != null) {
					JsonObject left = litter.status(mc.level, player);
					if (left.get("count").getAsInt() > 0) {
						json.add("litter", left);
					}
				}
				JsonObject changes = Changes.status(mc.level);
				if (changes.get("spots").getAsInt() > 0 || changes.has("job")) {
					json.add("changes", changes);
				}
			}
			JsonObject death = Deaths.status(mc, player);
			if (death != null) {
				json.add("lastDeath", death);
			}
			JsonObject spawnBed = SpawnBed.status(mc, player);
			if (spawnBed != null) {
				json.add("spawnBed", spawnBed);
			}
			json.add("areas", Areas.status(player.blockPosition()));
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
