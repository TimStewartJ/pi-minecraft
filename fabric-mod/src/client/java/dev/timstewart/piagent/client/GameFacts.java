package dev.timstewart.piagent.client;

import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import dev.timstewart.piagent.GameData;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;

/**
 * The game's own data (recipes, loot tables, tags in the game jar the client runs), read once on first use, and the
 * lookup action that answers from it. The server sends the client only the recipes its recipe book has unlocked, so
 * the jar is where every recipe and drop is known.
 */
final class GameFacts {
	private static GameData data;
	private static boolean loaded;

	private GameFacts() {
	}

	/** The game's data, or null if the game jar's data folder was not found. */
	static synchronized GameData data() {
		if (!loaded) {
			loaded = true;
			Path root = FabricLoader.getInstance().getModContainer("minecraft").flatMap(game -> game.findPath("data/minecraft")).orElse(null);
			if (root == null) {
				PiAgentClient.LOG.warn("pi-agent: the game's data files were not found");
			} else {
				long start = System.nanoTime();
				try {
					data = GameData.load(root);
					PiAgentClient.LOG.info("pi-agent: read {} recipes and {} loot tables from the game's data in {} ms", data.recipeFiles().size(), data.lootTableCount(),
						(System.nanoTime() - start) / 1_000_000);
				} catch (IOException | RuntimeException e) {
					PiAgentClient.LOG.warn("pi-agent: could not read the game's data files", e);
				}
			}
		}
		return data;
	}

	static ActionResult lookup(AgentAction.Lookup lookup) {
		GameData game = data();
		if (game == null) {
			return ActionResult.fail(lookup.type(), "the game's data files were not found");
		}
		return ActionResult.ok(lookup.type(), game.lookup(lookup.name(), REGISTRY), null);
	}

	private static Identifier id(String id) {
		return Identifier.tryParse(id);
	}

	private static final GameData.Registry REGISTRY = new GameData.Registry() {
		@Override
		public boolean isItem(String id) {
			Identifier key = id(id);
			return key != null && BuiltInRegistries.ITEM.containsKey(key);
		}

		@Override
		public boolean isBlock(String id) {
			Identifier key = id(id);
			return key != null && BuiltInRegistries.BLOCK.containsKey(key);
		}

		@Override
		public boolean isEntity(String id) {
			Identifier key = id(id);
			return key != null && BuiltInRegistries.ENTITY_TYPE.containsKey(key);
		}

		@Override
		public Collection<String> ids() {
			List<String> ids = new ArrayList<>();
			BuiltInRegistries.ITEM.keySet().forEach(key -> ids.add(key.toString()));
			BuiltInRegistries.BLOCK.keySet().forEach(key -> ids.add(key.toString()));
			BuiltInRegistries.ENTITY_TYPE.keySet().forEach(key -> ids.add(key.toString()));
			return ids;
		}

		private Block block(String id) {
			return isBlock(id) ? BuiltInRegistries.BLOCK.getValue(id(id)) : null;
		}

		@Override
		public float hardness(String id) {
			Block block = block(id);
			return block == null ? Float.NaN : block.defaultDestroyTime();
		}

		@Override
		public Boolean requiresTool(String id) {
			Block block = block(id);
			return block == null ? null : block.defaultBlockState().requiresCorrectToolForDrops();
		}
	};
}
