package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Blocks an action broke by hand that a kind of tool, none of it carried, breaks faster: how many, about how long each
 * took by hand and which tool kind. A fact for the action's result (build, dig_block, collect_block); what to do about
 * it is the agent's choice.
 */
final class HandBreaking {
	/** A block that breaks by hand quicker than this (leaves, a flower pot) is not counted. */
	private static final double MIN_SECONDS = 0.5;

	private HandBreaking() {
	}

	/** About how long a bare hand takes to break {@code state}: 1.5 s per point of hardness, 5 s when it needs the tool to drop anything. */
	static double handSeconds(BlockState state) {
		return state.getBlock().defaultDestroyTime() * (state.requiresCorrectToolForDrops() ? 5 : 1.5);
	}

	/**
	 * The fact about {@code broken} as data ({@code count}, {@code secondsEach}, {@code blocks}, {@code fasterWith}); null
	 * when none of them counts or they took less than {@code mentionSeconds} in all.
	 */
	static JsonObject of(LocalPlayer player, Iterable<BlockState> broken, double mentionSeconds) {
		int count = 0;
		double seconds = 0;
		Set<String> blocks = new TreeSet<>();
		Set<String> tools = new TreeSet<>();
		for (BlockState state : broken) {
			double each = handSeconds(state);
			String tool = each < MIN_SECONDS ? null : Inventories.fasterToolNotCarried(player, state);
			if (tool == null) {
				continue;
			}
			count++;
			seconds += each;
			blocks.add(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath());
			tools.add(tool);
		}
		if (count == 0 || seconds < mentionSeconds) {
			return null;
		}
		JsonObject json = new JsonObject();
		json.addProperty("count", count);
		json.addProperty("secondsEach", (int)Math.max(1, Math.round(seconds / count)));
		json.addProperty("blocks", String.join(", ", blocks.stream().limit(4).toList()) + (blocks.size() > 4 ? " and more" : ""));
		json.addProperty("fasterWith", String.join(" or ", tools.stream().map(tool -> (tool.startsWith("a") ? "an " : "a ") + tool).toList()));
		return json;
	}

	/** The fact in words: {@code broke 12 by hand, about 3 s each (oak_log; an axe breaks them faster)}. */
	static String describe(JsonObject json) {
		int count = json.get("count").getAsInt();
		return "broke " + count + " by hand, about " + json.get("secondsEach").getAsInt() + " s" + (count == 1 ? "" : " each") + " ("
			+ json.get("blocks").getAsString() + "; " + json.get("fasterWith").getAsString() + " breaks " + (count == 1 ? "it" : "them") + " faster)";
	}

	/**
	 * What the blocks held that {@code cause} dug out here since {@code sinceMs} and are still open (from {@link Changes}),
	 * and those it broke in the last few ticks that the ledger has yet to confirm.
	 */
	static List<BlockState> dugSince(ClientLevel level, long sinceMs, String cause) {
		List<BlockState> dug = new ArrayList<>(WorldEdits.breaking(level, cause));
		for (Changes.Entry entry : Changes.here(level)) {
			if (entry.at >= sinceMs && entry.cause.equals(cause) && entry.kind() == Changes.Kind.DUG) {
				BlockState state = Changes.block(entry.original).defaultBlockState();
				if (!state.is(Blocks.AIR)) {
					dug.add(state);
				}
			}
		}
		return dug;
	}
}
