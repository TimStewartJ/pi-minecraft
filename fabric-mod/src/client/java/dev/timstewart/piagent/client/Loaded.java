package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Which of the world the client holds: a chunk the server sent and still sends to it, within the view. Only there is a
 * block read a fact; elsewhere nothing is known (not seen from here). The client level counts every chunk as loaded
 * (ClientLevel.hasChunk, and with it hasChunkAt, is always true in 26.3: javap iconst_1; ireturn), and where it holds
 * none Level.getChunk gives an empty stand-in chunk that reads as void air, so a check on it let spots out of view pass
 * for air: a bed was told gone each time the body walked off (dobby 11-15..17, 25 of 25 false), and the map, survey_area
 * and observe took what lay beyond the view for empty ground. The chunk source's hasChunk (as Level.isLoaded asks it)
 * is sound, and so is looking for the stand-in; this is the one check for both. Cheap: an array lookup and the view
 * distance, fit for every tick and every column of a map. Client thread.
 */
final class Loaded {
	private Loaded() {
	}

	/**
	 * Whether the client holds chunk {@code chunkX, chunkZ} within the view: the effective render distance and the ring
	 * past it that the server sends along (ChunkTrackingView), around the player's chunk.
	 */
	static boolean chunk(ClientLevel level, int chunkX, int chunkZ) {
		if (!level.getChunkSource().hasChunk(chunkX, chunkZ)) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || player.level() != level) {
			return true;
		}
		int away = Math.max(Math.abs(chunkX - SectionPos.blockToSectionCoord(player.getBlockX())), Math.abs(chunkZ - SectionPos.blockToSectionCoord(player.getBlockZ())));
		return away <= Math.max(2, mc.options.getEffectiveRenderDistance()) + 1;
	}

	/** Whether the client holds the column of block {@code x, z}. */
	static boolean column(ClientLevel level, int x, int z) {
		return chunk(level, SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
	}

	static boolean at(ClientLevel level, BlockPos pos) {
		return column(level, pos.getX(), pos.getZ());
	}

	/**
	 * For a search that found fewer than asked within {@code radius} of {@code center}: "; " and how much of that it could
	 * not look at, or "" when the client holds all of it.
	 */
	static String unsearched(ClientLevel level, BlockPos center, int radius) {
		String note = Coverage.circle(level, center, radius).note("within " + radius + " blocks");
		return note == null ? "" : "; " + note;
	}

	/**
	 * Whether {@code state}, read at {@code pos}, comes from no chunk at all: the void air the level gives for a chunk the
	 * client does not hold (within the build height a held chunk never has it). For neighbours of a block being looked
	 * at, where a whole chunk check per side would cost more than the look.
	 */
	static boolean unread(ClientLevel level, BlockPos pos, BlockState state) {
		return state.is(Blocks.VOID_AIR) && !level.isOutsideBuildHeight(pos);
	}

	/**
	 * How much of the columns within {@code radius} of {@code center} (a square, or a circle when {@code round}) the
	 * client holds, chunk by chunk, and the extent of what it holds there.
	 */
	record Coverage(int chunks, int notLoaded, int fromX, int fromZ, int toX, int toZ) {
		static Coverage square(ClientLevel level, BlockPos center, int radius) {
			return of(level, center, radius, false);
		}

		static Coverage circle(ClientLevel level, BlockPos center, int radius) {
			return of(level, center, radius, true);
		}

		private static Coverage of(ClientLevel level, BlockPos center, int radius, boolean round) {
			int minX = center.getX() - radius, minZ = center.getZ() - radius, maxX = center.getX() + radius, maxZ = center.getZ() + radius;
			long radiusSq = (long) radius * radius;
			int chunks = 0;
			int missing = 0;
			int fromX = Integer.MAX_VALUE, fromZ = Integer.MAX_VALUE, toX = Integer.MIN_VALUE, toZ = Integer.MIN_VALUE;
			for (int cx = SectionPos.blockToSectionCoord(minX); cx <= SectionPos.blockToSectionCoord(maxX); cx++) {
				for (int cz = SectionPos.blockToSectionCoord(minZ); cz <= SectionPos.blockToSectionCoord(maxZ); cz++) {
					long dx = Math.max(0, Math.max((cx << 4) - center.getX(), center.getX() - ((cx << 4) + 15)));
					long dz = Math.max(0, Math.max((cz << 4) - center.getZ(), center.getZ() - ((cz << 4) + 15)));
					if (round && dx * dx + dz * dz > radiusSq) {
						continue;
					}
					chunks++;
					if (!chunk(level, cx, cz)) {
						missing++;
						continue;
					}
					fromX = Math.min(fromX, Math.max(minX, cx << 4));
					fromZ = Math.min(fromZ, Math.max(minZ, cz << 4));
					toX = Math.max(toX, Math.min(maxX, (cx << 4) + 15));
					toZ = Math.max(toZ, Math.min(maxZ, (cz << 4) + 15));
				}
			}
			return new Coverage(chunks, missing, fromX, fromZ, toX, toZ);
		}

		boolean complete() {
			return notLoaded == 0;
		}

		/** What is not known, as a sentence ({@code within}: "within 48 blocks"); null when all of it is loaded. */
		String note(String within) {
			if (complete()) {
				return null;
			}
			String note = notLoaded + " of " + chunks + " chunks " + within + " are not loaded (the client holds nothing there, so what is there is not seen from here)";
			return notLoaded == chunks ? note : note + "; what is loaded spans x " + fromX + ".." + toX + ", z " + fromZ + ".." + toZ;
		}

		/** The not-loaded part for a result's data; null when all of it is loaded. */
		JsonObject toJson() {
			if (complete()) {
				return null;
			}
			JsonObject json = new JsonObject();
			json.addProperty("chunks", notLoaded);
			json.addProperty("ofChunks", chunks);
			if (notLoaded < chunks) {
				JsonObject loaded = new JsonObject();
				loaded.addProperty("fromX", fromX);
				loaded.addProperty("toX", toX);
				loaded.addProperty("fromZ", fromZ);
				loaded.addProperty("toZ", toZ);
				json.add("loadedSpans", loaded);
			}
			json.addProperty("meaning", "the client holds nothing there: not seen from here, nothing known (not empty)");
			return json;
		}
	}
}
