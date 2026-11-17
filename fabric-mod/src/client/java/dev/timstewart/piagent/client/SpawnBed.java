package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.AgentAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The bed the player last slept in (or lay down in, which sets the respawn point by day too): where it comes back to
 * life while that bed stands. When the bed is broken, by the player or anyone, that is a fact the agent needs before it
 * next risks dying: the result of the action that broke it says so, and otherwise an event does, once the bed's spot is
 * in view and holds no bed (out of view nothing is known, and nothing is said). Kept for this run of the client only.
 * Client thread.
 */
final class SpawnBed {
	/** Game ticks after the player broke a half of the bed within which the bed's going counts as its doing. */
	private static final long BROKE_TICKS = 40;

	private static String place;
	private static String dimension;
	private static BlockPos bed;
	private static boolean slept;
	private static boolean gone;
	private static long bodyBrokeAt = Long.MIN_VALUE;
	/** The bed is gone and the running action broke it: told in that action's result. */
	private static String pendingNote;
	private static boolean wasSleeping;
	/**
	 * Ticks the bed must stay missing from its chunk in view before it counts as gone, unless the body broke it: a bed
	 * broken by someone else, or seen missing as its chunk comes into view after it went while out of view.
	 */
	private static final int MISSING_TICKS = 40;
	private static ClientLevel seenLevel;
	private static int missingTicks;

	private SpawnBed() {
	}

	/** Forgets the bed (the harness's {@code forget}). Returns whether there was one. */
	static boolean forget() {
		boolean had = bed != null;
		place = null;
		dimension = null;
		bed = null;
		slept = false;
		gone = false;
		bodyBrokeAt = Long.MIN_VALUE;
		pendingNote = null;
		missingTicks = 0;
		return had;
	}

	/** The game put the player in the bed (its head) or said the respawn point was set by lying down in it. */
	static void set(ClientLevel level, BlockPos head, boolean sleptIn) {
		String here = Changes.place(level);
		if (!gone && head.equals(bed) && here.equals(place) && (slept || !sleptIn)) {
			return;
		}
		place = here;
		dimension = level.dimension().identifier().toString();
		bed = head.immutable();
		slept = sleptIn;
		gone = false;
		pendingNote = null;
		PiAgentClient.LOG.info("pi-agent: respawn bed {} at {}", sleptIn ? "slept in" : "set", bed.toShortString());
	}

	/** The player is about to break {@code pos} (its own breaking, whoever drives it). */
	static void beforeDestroy(ClientLevel level, BlockPos pos) {
		if (bed == null || gone || !Changes.place(level).equals(place)) {
			return;
		}
		BlockState state = level.getBlockState(pos);
		if (state.getBlock() instanceof BedBlock && (pos.equals(bed) || pos.relative(BedBlock.getConnectedDirection(state)).equals(bed))) {
			bodyBrokeAt = level.getGameTime();
		}
	}

	/**
	 * Notes the bed the player lies in, and whether the respawn bed is still there. {@code agentAction}: an action the
	 * agent asked for is running (its result can carry the news). Cheap: one block looked at.
	 */
	static void check(Minecraft mc, boolean agentAction) {
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (player == null || level == null) {
			wasSleeping = false;
			return;
		}
		boolean sleeping = player.isSleeping();
		if (sleeping && !wasSleeping) {
			player.getSleepingPos().ifPresent(head -> set(level, head, true));
		}
		wasSleeping = sleeping;
		if (level != seenLevel) {
			seenLevel = level;
			missingTicks = 0;
		}
		if (bed == null || gone || !Changes.place(level).equals(place) || !inView(mc, level, player)) {
			missingTicks = 0;
			return;
		}
		if (level.getBlockState(bed).getBlock() instanceof BedBlock) {
			missingTicks = 0;
			return;
		}
		// the body broke it: known at once; gone some other way: once it stays gone
		boolean byBody = level.getGameTime() - bodyBrokeAt <= BROKE_TICKS;
		if (!byBody && ++missingTicks < MISSING_TICKS) {
			return;
		}
		gone = true;
		String fact = fact(level, player);
		PiAgentClient.LOG.info("pi-agent: {}", fact);
		if (byBody && agentAction) {
			pendingNote = fact;
			return;
		}
		JsonObject event = new JsonObject();
		event.add("position", pos(bed));
		event.addProperty("dimension", dimension);
		event.addProperty("slept", slept);
		if (byBody) {
			event.addProperty("byYou", true);
		}
		BlockPos spawn = level.getRespawnData().pos();
		event.add("worldSpawn", pos(spawn));
		event.addProperty("worldSpawnDistance", Math.round(Math.sqrt(player.blockPosition().distSqr(spawn))));
		event.addProperty("text", fact);
		PiAgentClient.events().add("spawn_bed_gone", event);
	}

	/** The news for the result of the action that broke the bed, once; null if there is none. */
	static String takeNote() {
		String note = pendingNote;
		pendingNote = null;
		return note;
	}

	/**
	 * Whether the client holds the bed's chunk as the server sent it, inside the view: only there does a block that is not
	 * a bed say the bed is gone. The client level counts every chunk as loaded (ClientLevel.hasChunk is always true in
	 * 26.3) and reads void air where it holds none, so the bed was told gone each time the body walked out of view of it (dobby
	 * 11-15..17: 25 of 25 false, each as it walked 60-150 blocks off; it slept there again and died back there) and on
	 * coming back from another dimension before the chunk came (a field bench, 3 runs on 2026-11-14).
	 */
	private static boolean inView(Minecraft mc, ClientLevel level, LocalPlayer player) {
		int x = SectionPos.blockToSectionCoord(bed.getX());
		int z = SectionPos.blockToSectionCoord(bed.getZ());
		if (!level.getChunkSource().hasChunk(x, z)) {
			return false;
		}
		int away = Math.max(Math.abs(x - SectionPos.blockToSectionCoord(player.getBlockX())), Math.abs(z - SectionPos.blockToSectionCoord(player.getBlockZ())));
		return away < mc.options.getEffectiveRenderDistance();
	}

	private static String fact(ClientLevel level, LocalPlayer player) {
		BlockPos spawn = level.getRespawnData().pos();
		return (slept ? "the bed you last slept in" : "the bed that set your respawn point") + " (" + bed.getX() + " " + bed.getY() + " " + bed.getZ()
			+ ") is gone: if you die you come back to life at the world spawn (" + spawn.getX() + " " + spawn.getY() + " " + spawn.getZ() + ", "
			+ Math.round(Math.sqrt(player.blockPosition().distSqr(spawn))) + " blocks from here) until you sleep in a bed again";
	}

	/** {@code spawnBed} for the status, or null before the player has lain in a bed this run. */
	static JsonObject status(Minecraft mc, LocalPlayer player) {
		if (bed == null) {
			return null;
		}
		JsonObject json = new JsonObject();
		json.add("position", pos(bed));
		json.addProperty("dimension", dimension);
		json.addProperty("slept", slept);
		ClientLevel level = mc.level;
		boolean here = level != null && Changes.place(level).equals(place);
		if (here) {
			json.addProperty("distance", Math.round(Math.sqrt(player.blockPosition().distSqr(bed))));
		}
		if (gone) {
			json.addProperty("gone", true);
			if (here) {
				json.add("worldSpawn", pos(level.getRespawnData().pos()));
			}
		}
		return json;
	}

	private static JsonObject pos(BlockPos pos) {
		return new AgentAction.IntPos(pos.getX(), pos.getY(), pos.getZ()).toJson();
	}
}
