package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.ItemSupplier;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * What a use of an item sent flying, as a player watching it would see: anything that is neither a mob nor a dropped
 * item (a thrown item, an arrow, a rocket...) appearing by the player within a moment of the use is followed tick by
 * tick until it vanishes, comes to rest, goes out of sight or the watch ends. For each one: what it is, the bearing and
 * compass direction from where the player stood to where it ended, how far that is, where it ended or was last seen, what
 * it hit as it vanished, and any item lying where it ended afterwards (itself, come down as an item, or something else).
 * Client thread only.
 */
final class Flights {
	/** Something new within this many blocks of the eyes, within this many ticks of the use, was launched by it. */
	private static final double LAUNCH_RADIUS = 4.0;
	private static final int LAUNCH_WINDOW_TICKS = 10;
	/** Moving less than this (blocks a tick) for this many ticks: it has come to rest (stuck in the ground, floating). */
	private static final double STILL_SPEED = 0.01;
	private static final int STILL_TICKS = 60;
	/** After it vanished: an item that appears this close to its last position within this many ticks is what it left. */
	private static final double ITEM_RADIUS = 2.5;
	private static final int ITEM_WINDOW_TICKS = 30;
	/** The longest watch (15 s at the normal tick rate), and how many things at once. */
	private static final int MAX_TICKS = 300;
	private static final int MAX_FLIGHTS = 8;

	private enum End { VANISHED, CAME_TO_REST, OUT_OF_SIGHT, STILL_MOVING }

	private static final class Flight {
		final int id;
		final String type;
		final String item;
		final int seenAt;
		Vec3 last;
		Vec3 motion = Vec3.ZERO;
		double highest;
		int stillTicks;
		double lastDistance;
		double sightRange;
		End end;
		int endedAt;
		String hit;
		BlockPos hitBlock;
		/** An item that appeared where it ended: its entity, kind and where it lies. */
		int itemEntity = -1;
		String itemLeft;
		Vec3 itemAt;
		boolean itemSettled;

		Flight(Entity entity, int tick, double sightRange) {
			this.id = entity.getId();
			this.type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
			this.item = entity instanceof ItemSupplier supplier && !supplier.getItem().isEmpty() ? Inventories.id(supplier.getItem().getItem()) : null;
			this.seenAt = tick;
			this.last = entity.position();
			this.highest = last.y;
			this.sightRange = sightRange;
		}

		boolean watchingForItem(int tick) {
			return end == End.VANISHED && !itemSettled && tick - endedAt <= ITEM_WINDOW_TICKS;
		}
	}

	private final Set<Integer> before = new HashSet<>();
	private final Set<Integer> claimed = new HashSet<>();
	private final List<Flight> flights = new ArrayList<>();
	private final Vec3 from;
	private final long deadlineMs;
	private int ticks;
	private int launchedAt;

	private Flights(ClientLevel level, LocalPlayer player, long deadlineMs) {
		for (Entity entity : level.entitiesForRendering()) {
			before.add(entity.getId());
		}
		this.from = player.position();
		this.deadlineMs = deadlineMs;
	}

	/** Starts watching just before a use: what is already about is not counted as launched. */
	static Flights watch(ClientLevel level, LocalPlayer player, long deadlineMs) {
		return new Flights(level, player, deadlineMs);
	}

	/** The launch is now (a drawn bow let go): things appearing from here on count. */
	void launched() {
		launchedAt = ticks;
	}

	boolean any() {
		return !flights.isEmpty();
	}

	/** One tick of watching; true once there is nothing more to follow. */
	boolean tick(ClientLevel level, LocalPlayer player) {
		ticks++;
		if (ticks - launchedAt <= LAUNCH_WINDOW_TICKS) {
			Vec3 eyes = player.getEyePosition();
			for (Entity entity : level.entitiesForRendering()) {
				if (flights.size() >= MAX_FLIGHTS) {
					break;
				}
				if (before.contains(entity.getId()) || claimed.contains(entity.getId()) || !launchable(entity, player)) {
					continue;
				}
				if (entity.position().distanceTo(eyes) <= LAUNCH_RADIUS) {
					claimed.add(entity.getId());
					flights.add(new Flight(entity, ticks, sightRange(entity)));
				}
			}
		}
		boolean watching = ticks - launchedAt <= LAUNCH_WINDOW_TICKS;
		for (Flight flight : flights) {
			follow(level, player, flight);
			watching |= flight.end == null || flight.watchingForItem(ticks);
		}
		if (!watching) {
			return true;
		}
		if (ticks >= MAX_TICKS || System.currentTimeMillis() >= deadlineMs) {
			for (Flight flight : flights) {
				if (flight.end == null) {
					flight.end = End.STILL_MOVING;
					flight.endedAt = ticks;
				}
			}
			return true;
		}
		return false;
	}

	private static boolean launchable(Entity entity, LocalPlayer player) {
		if (entity == player || entity instanceof LivingEntity || entity instanceof ItemEntity || entity instanceof ExperienceOrb) {
			return false;
		}
		// another player's arrow or snowball passing by is not this use's
		return !(entity instanceof Projectile projectile) || projectile.getOwner() == null || projectile.getOwner() == player;
	}

	/** How far from the player the client is sent where it is: its kind's tracking range, within the view distance. */
	private static double sightRange(Entity entity) {
		int chunks = entity.getType().clientTrackingRange();
		int view = Minecraft.getInstance().options.getEffectiveRenderDistance();
		return Math.min(chunks, view) * 16.0;
	}

	private void follow(ClientLevel level, LocalPlayer player, Flight flight) {
		if (flight.end == null) {
			Entity entity = level.getEntity(flight.id);
			if (entity == null || entity.isRemoved()) {
				flight.endedAt = ticks;
				// gone near the edge of what the client is sent: out of sight, not necessarily landed
				if (flight.lastDistance >= flight.sightRange - 8) {
					flight.end = End.OUT_OF_SIGHT;
				} else {
					flight.end = End.VANISHED;
					hit(level, player, flight);
				}
				return;
			}
			Vec3 now = entity.position();
			Vec3 moved = now.subtract(flight.last);
			flight.stillTicks = moved.length() < STILL_SPEED ? flight.stillTicks + 1 : 0;
			if (moved.length() >= STILL_SPEED) {
				flight.motion = moved;
			}
			flight.last = now;
			flight.highest = Math.max(flight.highest, now.y);
			flight.lastDistance = now.distanceTo(player.position());
			if (flight.stillTicks >= STILL_TICKS) {
				flight.end = End.CAME_TO_REST;
				flight.endedAt = ticks;
			}
			return;
		}
		if (!flight.watchingForItem(ticks)) {
			return;
		}
		if (flight.itemEntity < 0) {
			for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(flight.last, flight.last).inflate(ITEM_RADIUS), ItemEntity::isAlive)) {
				if (!before.contains(item.getId()) && !claimed.contains(item.getId())) {
					claimed.add(item.getId());
					flight.itemEntity = item.getId();
					flight.itemLeft = Inventories.id(item.getItem().getItem());
					break;
				}
			}
		}
		if (flight.itemEntity >= 0) {
			Entity item = level.getEntity(flight.itemEntity);
			if (item == null || item.isRemoved()) {
				flight.itemSettled = true;
			} else {
				flight.itemAt = item.position();
				flight.itemSettled = item.onGround();
			}
		}
	}

	/** What it vanished against: the block or mob in its way along its last movement. */
	private static void hit(ClientLevel level, LocalPlayer player, Flight flight) {
		Vec3 ahead = flight.last.add(flight.motion.scale(3));
		if (flight.motion.length() >= STILL_SPEED) {
			BlockHitResult block = level.clip(new ClipContext(flight.last, ahead, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
			if (block.getType() == HitResult.Type.BLOCK) {
				flight.hitBlock = block.getBlockPos();
				flight.hit = BuiltInRegistries.BLOCK.getKey(level.getBlockState(block.getBlockPos()).getBlock()).toString();
				ahead = block.getLocation();
			}
		}
		AABB path = new AABB(flight.last, ahead).inflate(0.5);
		for (Entity entity : level.getEntities((Entity)null, path, e -> e instanceof LivingEntity living && living.isAlive() && e.getId() != flight.id)) {
			flight.hitBlock = null;
			flight.hit = entity == player ? "you" : BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
			break;
		}
	}

	/** Bearing in whole degrees clockwise from north (0 north, 90 east), or -1 when it ended right where the player stood. */
	private int bearing(Vec3 to) {
		double dx = to.x - from.x;
		double dz = to.z - from.z;
		if (Math.hypot(dx, dz) < 0.5) {
			return -1;
		}
		return (int)Math.floorMod(Math.round(Math.toDegrees(Math.atan2(dx, -dz))), 360);
	}

	JsonArray json() {
		JsonArray result = new JsonArray();
		for (Flight flight : flights) {
			JsonObject json = new JsonObject();
			json.addProperty("entity", flight.type);
			if (flight.item != null) {
				json.addProperty("item", flight.item);
			}
			json.addProperty("from", short3(from));
			int bearing = bearing(flight.last);
			if (bearing >= 0) {
				json.addProperty("bearing", bearing);
				json.addProperty("compass", Views.compass(flight.last.x - from.x, flight.last.z - from.z));
			}
			json.addProperty("distance", round1(Math.hypot(flight.last.x - from.x, flight.last.z - from.z)));
			json.addProperty("rise", round1(flight.last.y - from.y));
			json.addProperty("highest", round1(flight.highest));
			json.addProperty("ended", switch (flight.end == null ? End.STILL_MOVING : flight.end) {
				case VANISHED -> "vanished";
				case CAME_TO_REST -> "came to rest";
				case OUT_OF_SIGHT -> "out of sight";
				case STILL_MOVING -> "still moving";
			});
			json.addProperty(flight.end == End.OUT_OF_SIGHT ? "lastSeen" : "at", short3(flight.last));
			json.addProperty("seconds", round1((flight.endedAt - flight.seenAt) / 20.0));
			if (flight.hit != null) {
				json.addProperty("hit", flight.hit);
				if (flight.hitBlock != null) {
					json.addProperty("hitBlock", flight.hitBlock.getX() + " " + flight.hitBlock.getY() + " " + flight.hitBlock.getZ());
				}
			}
			if (flight.end == End.VANISHED) {
				if (flight.itemLeft != null) {
					JsonObject item = new JsonObject();
					item.addProperty("item", flight.itemLeft);
					item.addProperty("at", short3(flight.itemAt == null ? flight.last : flight.itemAt));
					json.add("itemLeft", item);
				} else {
					json.addProperty("itemLeft", "none");
				}
			}
			result.add(json);
		}
		return result;
	}

	/** One sentence per thing launched. */
	String describe() {
		List<String> parts = new ArrayList<>();
		for (Flight flight : flights) {
			String what = flight.type.replace("minecraft:", "");
			int bearing = bearing(flight.last);
			double distance = Math.hypot(flight.last.x - from.x, flight.last.z - from.z);
			double rise = flight.last.y - from.y;
			StringBuilder text = new StringBuilder(what).append(" flew ");
			if (bearing >= 0) {
				text.append(Views.compass(flight.last.x - from.x, flight.last.z - from.z)).append(" (bearing ").append(bearing).append("°) ");
			}
			text.append(String.format(Locale.ROOT, "%.1f blocks", distance));
			if (Math.abs(rise) >= 1) {
				text.append(String.format(Locale.ROOT, ", %s %.1f", rise > 0 ? "up" : "down", Math.abs(rise)));
			}
			switch (flight.end == null ? End.STILL_MOVING : flight.end) {
				case VANISHED -> {
					text.append(" and vanished at ").append(short3(flight.last));
					if (flight.hit != null) {
						text.append(", hitting ").append(flight.hit.replace("minecraft:", ""));
						if (flight.hitBlock != null) {
							text.append(" at ").append(flight.hitBlock.getX()).append(' ').append(flight.hitBlock.getY()).append(' ').append(flight.hitBlock.getZ());
						}
					}
					text.append(flight.itemLeft == null ? "; no item lies there"
						: "; " + flight.itemLeft.replace("minecraft:", "") + " lies as an item at " + short3(flight.itemAt == null ? flight.last : flight.itemAt));
				}
				case CAME_TO_REST -> text.append(" and came to rest at ").append(short3(flight.last));
				case OUT_OF_SIGHT -> text.append(" and went out of sight, last seen at ").append(short3(flight.last));
				case STILL_MOVING -> text.append(", still moving when the watch ended, at ").append(short3(flight.last));
			}
			text.append(String.format(Locale.ROOT, " (%.1f s)", (flight.endedAt - flight.seenAt) / 20.0));
			parts.add(text.toString());
		}
		return String.join("; ", parts);
	}

	private static String short3(Vec3 v) {
		return String.format(Locale.ROOT, "%.1f %.1f %.1f", v.x, v.y, v.z);
	}

	private static double round1(double value) {
		return Math.round(value * 10) / 10.0;
	}
}
