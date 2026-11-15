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
 * What a use of an item sent flying, as a player watching it would see it: a projectile of the player's (or of nobody's)
 * or a thrown thing that carries an item, appearing by the player within a moment of the use, is followed tick by tick
 * until it vanishes, comes to rest, goes out of sight or the watch ends. For each one: what it is, the bearing and compass
 * direction from where the player stood to where it ended, how far that is, where it ended or was last seen, what it hit
 * as it vanished, and the item lying where it ended afterwards (itself come down as an item, or something it left).
 * Client thread only.
 */
final class Flights {
	/** Something new within this many blocks of the eyes, within this many ticks of the launch, was launched by it. */
	private static final double LAUNCH_RADIUS = 8.0;
	private static final int LAUNCH_WINDOW_TICKS = 10;
	/** Staying within this many blocks of one spot for this many ticks, touching a block or a liquid: it has come to rest. */
	private static final double REST_BOX = 0.5;
	private static final int REST_TICKS = 30;
	/**
	 * After it vanished: an item that appears this close to where it ended within this many ticks is what it left. It is
	 * followed until it lies still on the ground, out of any block, within the longer window.
	 */
	private static final double ITEM_RADIUS = 2.5;
	private static final int ITEM_WINDOW_TICKS = 30;
	private static final int ITEM_FOLLOW_TICKS = 100;
	/** Gone this close to the edge of what the server sends the client: out of sight, not necessarily landed. */
	private static final double SIGHT_MARGIN = 8;
	/** The longest watch after the launch (15 s at the normal tick rate), and how many things at once. */
	private static final int MAX_TICKS = 300;
	private static final int MAX_FLIGHTS = 8;

	private enum End { VANISHED, CAME_TO_REST, OUT_OF_SIGHT, STILL_MOVING }

	private static final class Flight {
		final int id;
		final String type;
		final String item;
		final int seenAt;
		final double sightRange;
		Vec3 last;
		Vec3 motion = Vec3.ZERO;
		double highest;
		/** Where it has stayed near since {@link #anchorTick}. */
		Vec3 anchor;
		int anchorTick;
		/** Horizontal distance from the player at the last tick it was seen. */
		double fromPlayer;
		End end;
		int endedAt;
		String hit;
		BlockPos hitBlock;
		/** Where it met the block it hit (null: where it was last seen). */
		Vec3 landed;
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
			this.sightRange = sightRange;
			this.last = entity.position();
			this.highest = last.y;
			this.anchor = last;
			this.anchorTick = tick;
		}

		Vec3 where() {
			return landed != null ? landed : last;
		}

		boolean watchingForItem(int tick) {
			return end == End.VANISHED && !itemSettled && tick - endedAt <= (itemEntity >= 0 ? ITEM_FOLLOW_TICKS : ITEM_WINDOW_TICKS);
		}
	}

	private final Set<Integer> before = new HashSet<>();
	private final Set<Integer> claimed = new HashSet<>();
	private final List<Flight> flights = new ArrayList<>();
	private final long deadlineMs;
	private Vec3 from;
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

	/** The launch is now (a drawn bow let go): things appearing from here on count, measured from where the player stands. */
	void launched(LocalPlayer player) {
		launchedAt = ticks;
		from = player.position();
	}

	boolean any() {
		return !flights.isEmpty();
	}

	/** One tick of watching; true once there is nothing more to follow. */
	boolean tick(ClientLevel level, LocalPlayer player) {
		ticks++;
		boolean launching = ticks - launchedAt <= LAUNCH_WINDOW_TICKS;
		if (launching) {
			Vec3 eyes = player.getEyePosition();
			for (Entity entity : level.entitiesForRendering()) {
				if (flights.size() >= MAX_FLIGHTS) {
					break;
				}
				if (!before.contains(entity.getId()) && !claimed.contains(entity.getId()) && launchable(entity, player)
					&& entity.position().distanceTo(eyes) <= LAUNCH_RADIUS) {
					claimed.add(entity.getId());
					flights.add(new Flight(entity, ticks, sightRange(entity)));
				}
			}
		}
		boolean watching = launching;
		for (Flight flight : flights) {
			follow(level, player, flight);
			watching |= flight.end == null || flight.watchingForItem(ticks);
		}
		if (!watching) {
			return true;
		}
		if (ticks - launchedAt >= MAX_TICKS || System.currentTimeMillis() >= deadlineMs) {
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

	/** Something a player sends flying: their own projectile (or one nobody owns), or a flying thing carrying an item. */
	private static boolean launchable(Entity entity, LocalPlayer player) {
		if (entity == player || entity instanceof LivingEntity || entity instanceof ItemEntity) {
			return false;
		}
		if (entity instanceof Projectile projectile) {
			// another player's or a mob's arrow passing by is not this use's
			return projectile.getOwner() == null || projectile.getOwner() == player;
		}
		return entity instanceof ItemSupplier;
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
				if (flight.fromPlayer >= flight.sightRange - SIGHT_MARGIN) {
					flight.end = End.OUT_OF_SIGHT;
				} else {
					flight.end = End.VANISHED;
					hit(level, player, flight);
				}
				return;
			}
			Vec3 now = entity.position();
			if (now.distanceToSqr(flight.last) > 1e-6) {
				flight.motion = now.subtract(flight.last);
			}
			flight.last = now;
			flight.highest = Math.max(flight.highest, now.y);
			flight.fromPlayer = Math.hypot(now.x - player.getX(), now.z - player.getZ());
			if (now.distanceTo(flight.anchor) > REST_BOX || !supported(level, entity)) {
				flight.anchor = now;
				flight.anchorTick = ticks;
			} else if (ticks - flight.anchorTick >= REST_TICKS) {
				flight.end = End.CAME_TO_REST;
				flight.endedAt = flight.anchorTick;
			}
			return;
		}
		if (!flight.watchingForItem(ticks)) {
			return;
		}
		if (flight.itemEntity < 0) {
			for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(flight.where(), flight.where()).inflate(ITEM_RADIUS), ItemEntity::isAlive)) {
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
				// lying: on the ground, still, and out of any block (one dropped inside the ground is moved out by the
				// server, and the client has it where it was dropped until then)
				Vec3 now = item.position();
				flight.itemSettled = item.onGround() && flight.itemAt != null && now.distanceToSqr(flight.itemAt) < 1e-4
					&& level.noCollision(item, item.getBoundingBox().deflate(1.0E-7));
				flight.itemAt = now;
			}
		}
	}

	/** Touching a block or a liquid (stuck in the ground, floating): a thing hanging still in the open air is still in flight. */
	private static boolean supported(ClientLevel level, Entity entity) {
		AABB around = entity.getBoundingBox().inflate(0.1);
		return !level.noCollision(around) || level.containsAnyLiquid(around);
	}

	/**
	 * What it vanished against: the block or mob in its way within its last movement (the player's own body aside). One
	 * that was already inside a block (it passes through them) hit nothing that can be told.
	 */
	private static void hit(ClientLevel level, LocalPlayer player, Flight flight) {
		BlockPos inside = BlockPos.containing(flight.last);
		boolean inBlock = level.getBlockState(inside).getCollisionShape(level, inside).move(inside.getX(), inside.getY(), inside.getZ()).toAabbs().stream().anyMatch(box -> box.contains(flight.last));
		if (flight.motion.lengthSqr() < 1e-6 || inBlock) {
			return;
		}
		Vec3 ahead = flight.last.add(flight.motion.scale(1.5));
		BlockHitResult block = level.clip(new ClipContext(flight.last, ahead, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		if (block.getType() == HitResult.Type.BLOCK) {
			flight.hitBlock = block.getBlockPos();
			flight.hit = BuiltInRegistries.BLOCK.getKey(level.getBlockState(block.getBlockPos()).getBlock()).toString();
			flight.landed = block.getLocation();
			ahead = block.getLocation();
		}
		AABB path = new AABB(flight.last, ahead).inflate(0.5);
		for (Entity entity : level.getEntities(player, path, e -> e instanceof LivingEntity living && living.isAlive())) {
			flight.hitBlock = null;
			flight.landed = null;
			flight.hit = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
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

	private static String ending(Flight flight) {
		return switch (flight.end == null ? End.STILL_MOVING : flight.end) {
			case VANISHED -> "vanished";
			case CAME_TO_REST -> "came to rest";
			case OUT_OF_SIGHT -> "out of sight";
			case STILL_MOVING -> "still moving";
		};
	}

	JsonArray json() {
		JsonArray result = new JsonArray();
		for (Flight flight : flights) {
			Vec3 to = flight.where();
			JsonObject json = new JsonObject();
			json.addProperty("entity", flight.type);
			if (flight.item != null) {
				json.addProperty("item", flight.item);
			}
			json.addProperty("from", short3(from));
			int bearing = bearing(to);
			if (bearing >= 0) {
				json.addProperty("bearing", bearing);
				json.addProperty("compass", Views.compass(to.x - from.x, to.z - from.z));
			}
			json.addProperty("distance", round1(Math.hypot(to.x - from.x, to.z - from.z)));
			json.addProperty("rise", round1(to.y - from.y));
			json.addProperty("highest", round1(flight.highest));
			json.addProperty("ended", ending(flight));
			json.addProperty(flight.end == End.OUT_OF_SIGHT ? "lastSeen" : "at", short3(to));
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
					item.addProperty("at", short3(flight.itemAt == null ? to : flight.itemAt));
					if (!flight.itemSettled) {
						item.addProperty("stillMoving", true);
					}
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
			Vec3 to = flight.where();
			int bearing = bearing(to);
			double rise = to.y - from.y;
			StringBuilder text = new StringBuilder(flight.type.replace("minecraft:", "")).append(" flew ");
			if (bearing >= 0) {
				text.append(Views.compass(to.x - from.x, to.z - from.z)).append(" (bearing ").append(bearing).append(") ");
			}
			text.append(String.format(Locale.ROOT, "%.1f blocks", Math.hypot(to.x - from.x, to.z - from.z)));
			if (Math.abs(rise) >= 1) {
				text.append(String.format(Locale.ROOT, ", %s %.1f", rise > 0 ? "up" : "down", Math.abs(rise)));
			}
			switch (flight.end == null ? End.STILL_MOVING : flight.end) {
				case VANISHED -> {
					text.append(" and vanished at ").append(short3(to));
					if (flight.hit != null) {
						text.append(", hitting ").append(flight.hit.replace("minecraft:", ""));
						if (flight.hitBlock != null) {
							text.append(" at ").append(flight.hitBlock.getX()).append(' ').append(flight.hitBlock.getY()).append(' ').append(flight.hitBlock.getZ());
						}
					}
					text.append(flight.itemLeft == null ? "; no item lies there"
						: "; " + flight.itemLeft.replace("minecraft:", "") + (flight.itemSettled ? " lies as an item at " : " came down as an item, still moving at ")
							+ short3(flight.itemAt == null ? to : flight.itemAt));
				}
				case CAME_TO_REST -> text.append(" and came to rest at ").append(short3(to));
				case OUT_OF_SIGHT -> text.append(" and went out of sight, last seen at ").append(short3(to));
				case STILL_MOVING -> text.append(", still moving when the watch ended, at ").append(short3(to));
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
