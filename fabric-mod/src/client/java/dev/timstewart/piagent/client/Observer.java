package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ObserveRequest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * What the player can see, in the JSON shapes of the TypeScript {@code Observation}: inventory, players, entities,
 * nearby blocks (only blocks with an air side, so the result is the surfaces around the player rather than the ground
 * under it) and the block under the crosshair. Client thread only.
 */
final class Observer {
	private Observer() {
	}

	static JsonObject observe(Minecraft mc, ActionRunner runner, ObserveRequest request) {
		JsonObject json = new JsonObject();
		json.add("status", StatusSnapshot.capture(mc, runner));
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (player == null || level == null) {
			json.add("inventory", new JsonArray());
			json.add("players", new JsonArray());
			json.add("entities", new JsonArray());
			json.add("nearbyBlocks", new JsonArray());
			return json;
		}
		json.add("game", game(mc, level));
		json.add("inventory", inventory(player));
		json.add("players", players(mc, player, request.maxPlayers()));
		json.add("entities", entities(level, player, request.maxEntities()));
		json.add("nearbyBlocks", nearbyBlocks(level, player, request.radius(), request.maxBlocks()));
		String notLoaded = request.maxBlocks() > 0 ? Loaded.Coverage.circle(level, player.blockPosition(), request.radius()).note("within " + request.radius() + " blocks") : null;
		if (notLoaded != null) {
			JsonArray notes = new JsonArray();
			notes.add("nearbyBlocks: " + notLoaded);
			json.add("notes", notes);
		}
		if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
			json.add("blockAtCursor", block(level, hit.getBlockPos()));
		}
		return json;
	}

	/** The nearest loaded blocks of one type within {@code radius} blocks of the player, nearest first. */
	static JsonArray findBlocks(ClientLevel level, LocalPlayer player, Block target, int radius, int count) {
		return toJson(level, player, nearest(level, player, state -> state.is(target), radius, count));
	}

	/** Positions of the nearest loaded blocks matching {@code test}, nearest first. */
	static List<BlockPos> nearest(ClientLevel level, LocalPlayer player, Predicate<BlockState> test, int radius, int count) {
		return nearest(level, player, test, (pos, state) -> true, radius, count, Long.MAX_VALUE).found();
	}

	/** What a search found, nearest first, and how far it looked ({@code searched} is short of the radius when time ran out). */
	record Search(List<BlockPos> found, int searched) {
	}

	/**
	 * The {@code count} loaded blocks nearest the player's eyes within {@code radius} of it that match {@code sectionFilter}
	 * and {@code test}. Chunks are searched nearest first and the search ends once no further chunk can hold a nearer
	 * block, so a block found close by costs little whatever the radius; past {@code deadline} (System.nanoTime) it stops,
	 * reporting how far it had searched.
	 */
	static Search nearest(ClientLevel level, LocalPlayer player, Predicate<BlockState> sectionFilter, BlockTest test, int radius, int count, long deadline) {
		BlockPos center = player.blockPosition();
		Vec3 eye = player.getEyePosition();
		Comparator<BlockPos> byDistance = Comparator.comparingDouble(pos -> Vec3.atCenterOf(pos).distanceToSqr(eye));
		java.util.PriorityQueue<BlockPos> best = new java.util.PriorityQueue<>(byDistance.reversed());
		List<long[]> chunks = new ArrayList<>();
		for (int cx = (center.getX() - radius) >> 4; cx <= (center.getX() + radius) >> 4; cx++) {
			for (int cz = (center.getZ() - radius) >> 4; cz <= (center.getZ() + radius) >> 4; cz++) {
				double dx = Math.max(0, Math.max((cx << 4) - eye.x, eye.x - ((cx << 4) + 16)));
				double dz = Math.max(0, Math.max((cz << 4) - eye.z, eye.z - ((cz << 4) + 16)));
				chunks.add(new long[] {cx, cz, Double.doubleToLongBits(dx * dx + dz * dz)});
			}
		}
		chunks.sort(Comparator.comparingDouble(chunk -> Double.longBitsToDouble(chunk[2])));
		int searched = radius;
		for (long[] chunk : chunks) {
			double near = Double.longBitsToDouble(chunk[2]);
			if (best.size() >= count && near > Vec3.atCenterOf(best.peek()).distanceToSqr(eye)) {
				break;
			}
			if (System.nanoTime() > deadline) {
				searched = (int) Math.min(radius, Math.sqrt(near));
				break;
			}
			if (!Loaded.chunk(level, (int) chunk[0], (int) chunk[1])) {
				continue;
			}
			scanChunk(level, center, radius, level.getChunk((int) chunk[0], (int) chunk[1]), sectionFilter, (pos, state) -> {
				if (!test.test(pos, state)) {
					return false;
				}
				if (best.size() < count) {
					best.add(pos.immutable());
				} else if (byDistance.compare(pos, best.peek()) < 0) {
					best.poll();
					best.add(pos.immutable());
				}
				return false;
			}, null);
		}
		List<BlockPos> found = new ArrayList<>(best);
		found.sort(byDistance);
		return new Search(found, searched);
	}

	static JsonArray toJson(ClientLevel level, LocalPlayer player, List<BlockPos> positions) {
		Vec3 eye = player.getEyePosition();
		JsonArray result = new JsonArray();
		for (BlockPos pos : positions) {
			JsonObject block = block(level, pos);
			block.addProperty("distance", Math.sqrt(Vec3.atCenterOf(pos).distanceToSqr(eye)));
			result.add(block);
		}
		return result;
	}

	/**
	 * Adds to a found block how it lies: {@code exposed} sky (a side open to daylight), cave (open to dark air) or
	 * buried; for a fluid, whether it is a source.
	 */
	static void describeSurroundings(ClientLevel level, JsonObject block) {
		JsonObject position = block.getAsJsonObject("position");
		BlockPos pos = new BlockPos(position.get("x").getAsInt(), position.get("y").getAsInt(), position.get("z").getAsInt());
		BlockState state = level.getBlockState(pos);
		if (!state.getFluidState().isEmpty()) {
			block.addProperty("source", state.getFluidState().isSource());
			block.addProperty("openToSky", level.canSeeSky(pos.above()));
			return;
		}
		block.addProperty("exposed", switch (Terrain.exposure(level, pos)) {
			case 2 -> "sky";
			case 1 -> "cave";
			default -> "buried";
		});
	}

	/** Storage a player opens to move items: chests (all kinds), barrels, shulker boxes, hoppers, dispensers, droppers. */
	static boolean isStorageContainer(BlockState state) {
		String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		return path.endsWith("chest") || path.equals("barrel") || path.endsWith("shulker_box") || path.equals("hopper")
			|| path.equals("dispenser") || path.equals("dropper");
	}

	static JsonObject block(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		Block block = state.getBlock();
		JsonObject json = new JsonObject();
		json.addProperty("name", BuiltInRegistries.BLOCK.getKey(block).toString());
		json.addProperty("displayName", block.getName().getString());
		json.addProperty("type", BuiltInRegistries.BLOCK.getId(block));
		JsonObject position = new JsonObject();
		position.addProperty("x", pos.getX());
		position.addProperty("y", pos.getY());
		position.addProperty("z", pos.getZ());
		json.add("position", position);
		json.addProperty("diggable", state.getDestroySpeed(level, pos) >= 0);
		return json;
	}

	static JsonObject item(ItemStack stack, int slot) {
		JsonObject json = new JsonObject();
		json.addProperty("name", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
		json.addProperty("displayName", stack.getHoverName().getString());
		json.addProperty("type", BuiltInRegistries.ITEM.getId(stack.getItem()));
		json.addProperty("count", stack.getCount());
		json.addProperty("slot", slot);
		if (stack.isDamageableItem()) {
			// what the bar under a tool, weapon or armor piece shows a player
			json.addProperty("usesLeft", stack.getMaxDamage() - stack.getDamageValue());
			json.addProperty("usesNew", stack.getMaxDamage());
		}
		return json;
	}

	/** How many of an item the player carries, by registry id (for example minecraft:oak_log). */
	static int countItem(LocalPlayer player, Identifier itemId) {
		int total = 0;
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			ItemStack stack = player.getInventory().getItem(slot);
			if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).equals(itemId)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	private static JsonObject game(Minecraft mc, ClientLevel level) {
		JsonObject json = new JsonObject();
		json.addProperty("dimension", level.dimension().identifier().toString());
		if (mc.gameMode != null) {
			json.addProperty("gameMode", mc.gameMode.getPlayerMode().getName());
		}
		json.addProperty("difficulty", level.getDifficulty().getSerializedName());
		json.addProperty("timeOfDay", Math.floorMod(level.getDefaultClockTime(), 24_000L));
		json.addProperty("isDay", level.isBrightOutside());
		json.addProperty("isRaining", level.isRaining());
		return json;
	}

	private static JsonArray inventory(LocalPlayer player) {
		JsonArray items = new JsonArray();
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			ItemStack stack = player.getInventory().getItem(slot);
			if (!stack.isEmpty()) {
				items.add(item(stack, slot));
			}
		}
		return items;
	}

	private static JsonArray players(Minecraft mc, LocalPlayer self, int max) {
		List<JsonObject> players = new ArrayList<>();
		if (mc.getConnection() == null) {
			return new JsonArray();
		}
		for (PlayerInfo info : mc.getConnection().getOnlinePlayers()) {
			if (info.getProfile().id().equals(self.getUUID())) {
				continue;
			}
			JsonObject json = new JsonObject();
			json.addProperty("username", info.getProfile().name());
			json.addProperty("uuid", info.getProfile().id().toString());
			json.addProperty("ping", info.getLatency());
			if (info.getGameMode() != null) {
				json.addProperty("gamemode", info.getGameMode().getName());
			}
			AbstractClientPlayer entity = findPlayer(mc.level, info.getProfile().name());
			if (entity != null) {
				json.add("position", ActionRunner.vec(entity.position()));
				json.addProperty("distance", entity.position().distanceTo(self.position()));
				if (entity.isSleeping()) {
					json.addProperty("sleeping", true);
				}
			}
			players.add(json);
		}
		players.sort(Comparator.comparingDouble(json -> json.has("distance") ? json.get("distance").getAsDouble() : Double.MAX_VALUE));
		JsonArray result = new JsonArray();
		players.stream().limit(max).forEach(result::add);
		return result;
	}

	static AbstractClientPlayer findPlayer(ClientLevel level, String username) {
		if (level == null) {
			return null;
		}
		for (AbstractClientPlayer player : level.players()) {
			if (player.getGameProfile().name().equalsIgnoreCase(username)) {
				return player;
			}
		}
		return null;
	}

	private static JsonArray entities(ClientLevel level, LocalPlayer self, int max) {
		List<Entity> entities = new ArrayList<>();
		for (Entity entity : level.entitiesForRendering()) {
			if (entity != self && entity.isAlive()) {
				entities.add(entity);
			}
		}
		entities.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(self)));
		JsonArray result = new JsonArray();
		for (Entity entity : entities.subList(0, Math.min(max, entities.size()))) {
			EntityType<?> type = entity.getType();
			JsonObject json = new JsonObject();
			json.addProperty("id", entity.getId());
			json.addProperty("uuid", entity.getUUID().toString());
			json.addProperty("name", EntityType.getKey(type).toString());
			json.addProperty("type", kindOf(entity));
			json.addProperty("kind", entity.getName().getString());
			json.add("position", ActionRunner.vec(entity.position()));
			json.addProperty("distance", Math.sqrt(entity.distanceToSqr(self)));
			if (entity instanceof Player player) {
				json.addProperty("username", player.getGameProfile().name());
			}
			if (entity instanceof LivingEntity living) {
				json.addProperty("health", living.getHealth());
				// a child drops nothing when killed, and does not breed or trade until grown
				if (living.isBaby()) {
					json.addProperty("baby", true);
				}
			}
			if (entity instanceof net.minecraft.world.entity.npc.villager.VillagerDataHolder villager) {
				json.addProperty("profession", profession(villager));
			}
			if (entity instanceof ItemEntity itemEntity) {
				json.add("item", item(itemEntity.getItem(), -1));
			}
			result.add(json);
		}
		return result;
	}

	/** A villager's profession as the game shows it by its clothes: "farmer", "none" (unemployed), "nitwit"... */
	static String profession(net.minecraft.world.entity.npc.villager.VillagerDataHolder villager) {
		return villager.getVillagerData().profession().unwrapKey().map(key -> key.identifier().getPath()).orElse("unknown");
	}

	/** Coarse entity kind, using the words the survival watchdog understands. */
	static String kindOf(Entity entity) {
		if (entity instanceof Player) {
			return "player";
		}
		if (entity instanceof ItemEntity) {
			return "item";
		}
		MobCategory category = entity.getType().getCategory();
		return switch (category) {
			case MONSTER -> "hostile";
			case MISC -> "other";
			default -> "passive";
		};
	}

	private static JsonArray nearbyBlocks(ClientLevel level, LocalPlayer player, int radius, int max) {
		JsonArray result = new JsonArray();
		if (max <= 0) {
			return result;
		}
		List<BlockPos> found = scan(level, player.blockPosition(), radius, state -> !state.isAir(), (pos, state) -> hasAirSide(level, pos));
		Vec3 eye = player.getEyePosition();
		found.sort(Comparator.comparingDouble(pos -> Vec3.atCenterOf(pos).distanceToSqr(eye)));
		for (BlockPos pos : found.subList(0, Math.min(max, found.size()))) {
			result.add(block(level, pos));
		}
		return result;
	}

	private static boolean hasAirSide(ClientLevel level, BlockPos pos) {
		for (Direction direction : Direction.values()) {
			BlockPos next = pos.relative(direction);
			BlockState state = level.getBlockState(next);
			// a side in a chunk the client does not hold is not known to be open
			if (state.isAir() && !Loaded.unread(level, next, state)) {
				return true;
			}
		}
		return false;
	}

	interface BlockTest {
		boolean test(BlockPos pos, BlockState state);
	}

	/**
	 * Loaded blocks within a sphere of {@code radius} around {@code center} that pass {@code test}. Works section by
	 * section and skips 16x16x16 sections that are all air or cannot contain a match ({@code sectionFilter} is checked
	 * against the section's palette), so even a large radius stays fast.
	 */
	private static List<BlockPos> scan(ClientLevel level, BlockPos center, int radius, Predicate<BlockState> sectionFilter, BlockTest test) {
		List<BlockPos> found = new ArrayList<>();
		for (int cx = (center.getX() - radius) >> 4; cx <= (center.getX() + radius) >> 4; cx++) {
			for (int cz = (center.getZ() - radius) >> 4; cz <= (center.getZ() + radius) >> 4; cz++) {
				if (Loaded.chunk(level, cx, cz)) {
					scanChunk(level, center, radius, level.getChunk(cx, cz), sectionFilter, test, found);
				}
			}
		}
		return found;
	}

	/** One chunk of {@link #scan}: the blocks that pass go to {@code found} (when not null). */
	private static void scanChunk(ClientLevel level, BlockPos center, int radius, LevelChunk chunk, Predicate<BlockState> sectionFilter, BlockTest test,
		List<BlockPos> found) {
		long radiusSq = (long)radius * radius;
		int minY = Math.max(level.getMinY(), center.getY() - radius);
		int maxY = Math.min(level.getMaxY(), center.getY() + radius);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int cx = chunk.getPos().x();
		int cz = chunk.getPos().z();
		LevelChunkSection[] sections = chunk.getSections();
		for (int index = 0; index < sections.length; index++) {
			LevelChunkSection section = sections[index];
			int sectionY = level.getSectionYFromSectionIndex(index) << 4;
			if (section == null || section.hasOnlyAir() || sectionY + 15 < minY || sectionY > maxY || !section.maybeHas(sectionFilter)) {
				continue;
			}
			for (int ly = 0; ly < 16; ly++) {
				int y = sectionY + ly;
				if (y < minY || y > maxY) {
					continue;
				}
				long dy = y - center.getY();
				for (int lx = 0; lx < 16; lx++) {
					long dx = (cx << 4) + lx - center.getX();
					for (int lz = 0; lz < 16; lz++) {
						long dz = (cz << 4) + lz - center.getZ();
						if (dx * dx + dy * dy + dz * dz > radiusSq) {
							continue;
						}
						BlockState state = section.getBlockState(lx, ly, lz);
						cursor.set((cx << 4) + lx, y, (cz << 4) + lz);
						if (sectionFilter.test(state) && test.test(cursor, state) && found != null) {
							found.add(cursor.immutable());
						}
					}
				}
			}
		}
	}
}