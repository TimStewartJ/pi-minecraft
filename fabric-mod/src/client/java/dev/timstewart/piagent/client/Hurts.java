package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.EventLog;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * What hurt the player and by how much, as the game tells the client: each drop in health with the kind of damage the
 * server sent with it (a fall and how far, an arrow and who shot it, drowning, fire, a cactus...). Kept for the actions
 * running then (their results say what hurt them) and logged as {@code hurt} events. Facts only: what to do about it is
 * the agent's call, but an action stops when the hurt brings health to the agent's own limit ({@link Habits}).
 * Client thread.
 */
public final class Hurts {
	/** One hit: when (wall clock), what kind, from what, how much, the health after, how far a fall was, during a fight. */
	record Hurt(long at, String cause, String by, float amount, float health, int fell, boolean inFight) {
		String describe() {
			String what = switch (cause) {
				case "fall" -> fell > 0 ? "fell " + fell + " blocks" : "a fall";
				case "mob_attack", "mob_attack_no_aggro", "player_attack" -> by != null ? "hit by " + by : "hit";
				case "arrow", "trident", "mob_projectile", "fireball", "wither_skull" -> cause.replace('_', ' ') + (by != null ? " from " + by : "");
				default -> cause.replace('_', ' ') + (by != null ? " (" + by + ")" : "");
			};
			return what + " (-" + Math.round(amount * 10) / 10.0 + ")";
		}

		JsonObject json() {
			JsonObject json = new JsonObject();
			json.addProperty("cause", cause);
			if (by != null) {
				json.addProperty("by", by);
			}
			json.addProperty("amount", Math.round(amount * 10) / 10.0);
			json.addProperty("health", Math.round(health * 10) / 10.0);
			if (fell > 0) {
				json.addProperty("fell", fell);
			}
			json.addProperty("inFight", inFight);
			json.addProperty("text", describe());
			return json;
		}
	}

	private record Drop(long at, String cause, String by, float amount, float health) {
	}

	private static final int KEPT = 64;
	private static final Deque<Hurt> RECENT = new ArrayDeque<>();
	/** Drops in health seen since the last tick, made into hits there. */
	private static final Deque<Drop> PENDING = new ArrayDeque<>();
	private static float lastHealth = -1;
	/** The highest point of the jump or fall going on now; NaN on the ground. */
	private static double airTop = Double.NaN;
	private static int lastFall;
	private static long lastFallAt;

	private Hurts() {
	}

	/** Forgets the hits and the last fall (the harness's {@code forget}). Returns how many hits there were. */
	static int forget() {
		int count = RECENT.size();
		RECENT.clear();
		lastFall = 0;
		lastFallAt = 0;
		return count;
	}

	/**
	 * Each change of the player's health as it arrives (the mixin on its synced data): a drop is a hit, of the kind the
	 * server's damage event (which comes ahead of the new health) named. Taken change by change, not once a tick: a
	 * client behind the server (under load) takes several server ticks' health in one of its own, a hit and the
	 * regeneration after it among them.
	 * Client thread.
	 */
	public static void healthChanged(LocalPlayer player) {
		if (player != Minecraft.getInstance().player) {
			return;
		}
		float health = player.getHealth();
		if (lastHealth >= 0 && health < lastHealth - 0.01f && health > 0) {
			DamageSource source = player.getLastDamageSource();
			String cause = source == null ? "unknown" : source.typeHolder().unwrapKey().map(key -> key.identifier().getPath()).orElse(source.getMsgId());
			PENDING.addLast(new Drop(System.currentTimeMillis(), cause.toLowerCase(Locale.ROOT), name(source == null ? null : source.getEntity()), lastHealth - health, health));
		}
		lastHealth = health;
	}

	static void tick(Minecraft mc, EventLog log, Guardian guardian) {
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null) {
			lastHealth = -1;
			airTop = Double.NaN;
			PENDING.clear();
			return;
		}
		// how far a fall was: from the top of the air time to where it landed (water, ladders and vines break a fall)
		boolean airborne = !player.onGround() && !player.isInWater() && !player.onClimbable() && !player.getAbilities().flying;
		if (airborne) {
			airTop = Double.isNaN(airTop) ? player.getY() : Math.max(airTop, player.getY());
		} else if (!Double.isNaN(airTop)) {
			lastFall = (int) Math.round(airTop - player.getY());
			lastFallAt = System.currentTimeMillis();
			airTop = Double.NaN;
		}
		healthChanged(player);
		while (!PENDING.isEmpty()) {
			Drop drop = PENDING.removeFirst();
			int fell = drop.cause().equals("fall") && System.currentTimeMillis() - lastFallAt < 2_000 ? lastFall : 0;
			Hurt hurt = new Hurt(drop.at(), drop.cause(), drop.by(), drop.amount(), drop.health(), fell, guardian != null && guardian.active());
			RECENT.addLast(hurt);
			while (RECENT.size() > KEPT) {
				RECENT.removeFirst();
			}
			log.add("hurt", hurt.json());
		}
	}

	/** The hits since {@code sinceMillis}, outside fights (the combat reflex reports those itself). */
	static List<Hurt> since(long sinceMillis) {
		List<Hurt> hurts = new ArrayList<>();
		for (Hurt hurt : RECENT) {
			if (hurt.at() >= sinceMillis && !hurt.inFight()) {
				hurts.add(hurt);
			}
		}
		return hurts;
	}

	/** "fell 7 blocks (-5), fell 6 blocks (-3)", the latest few. */
	static String describe(List<Hurt> hurts) {
		List<String> parts = new ArrayList<>();
		for (Hurt hurt : hurts.subList(Math.max(0, hurts.size() - 4), hurts.size())) {
			parts.add(hurt.describe());
		}
		return (hurts.size() > 4 ? (hurts.size() - 4) + " more, then " : "") + String.join(", ", parts);
	}

	private static String name(Entity entity) {
		if (entity == null) {
			return null;
		}
		if (entity instanceof Player player) {
			return player.getGameProfile().name();
		}
		return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath().replace('_', ' ');
	}
}
