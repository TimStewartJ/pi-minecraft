package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Vanilla crafting recipes as a player knows them, read from the game's own data (the recipe files in the game jar):
 * for crafting by hand, placing each ingredient in the grid, when the recipe book has not unlocked a recipe yet (the
 * server only tells the client about unlocked ones; a chest unlocks only once ten inventory slots are filled). The
 * server still checks the grid like any player's, so this is no shortcut.
 */
final class ManualRecipes {
	/** One cell of a recipe: what fits there, and how to describe it. */
	record Cell(Predicate<ItemStack> accepts, String name) {
	}

	/** A shaped recipe (width x height, null cells empty) or a shapeless one (width 0: the cells in any free grid slots). */
	record Recipe(String id, int width, int height, List<Cell> cells, int count) {
		boolean shapeless() {
			return width == 0;
		}

		boolean fitsInventoryGrid() {
			return shapeless() ? cells.size() <= 4 : width <= 2 && height <= 2;
		}

		/** Inventory indices to take each non-empty cell's item from (in cell order), or null if something is missing. */
		List<Integer> allocate(LocalPlayer player) {
			int[] left = new int[Inventories.MAIN_SIZE];
			for (int i = 0; i < Inventories.MAIN_SIZE; i++) {
				left[i] = player.getInventory().getItem(i).getCount();
			}
			List<Integer> sources = new ArrayList<>();
			for (Cell cell : cells) {
				if (cell == null) {
					sources.add(null);
					continue;
				}
				int found = -1;
				for (int i = 0; i < Inventories.MAIN_SIZE && found < 0; i++) {
					ItemStack stack = player.getInventory().getItem(i);
					if (left[i] > 0 && !stack.isEmpty() && cell.accepts().test(stack)) {
						found = i;
					}
				}
				if (found < 0) {
					return null;
				}
				left[found]--;
				sources.add(found);
			}
			return sources;
		}

		/** "8 #minecraft:planks" style ingredient list. */
		String describe() {
			Map<String, Integer> counts = new LinkedHashMap<>();
			for (Cell cell : cells) {
				if (cell != null) {
					counts.merge(cell.name(), 1, Integer::sum);
				}
			}
			List<String> parts = new ArrayList<>();
			counts.forEach((name, count) -> parts.add(count + " " + name));
			return String.join(", ", parts);
		}
	}

	private static Map<Item, List<Recipe>> byResult;

	private ManualRecipes() {
	}

	static List<Recipe> forItem(Item item) {
		if (byResult == null) {
			byResult = load();
		}
		return byResult.getOrDefault(item, List.of());
	}

	private static Map<Item, List<Recipe>> load() {
		Map<Item, List<Recipe>> recipes = new HashMap<>();
		Path dir = FabricLoader.getInstance().getModContainer("minecraft").flatMap(game -> game.findPath("data/minecraft/recipe")).orElse(null);
		if (dir == null) {
			PiAgentClient.LOG.warn("pi-agent: the game's recipe files were not found; crafting uses the recipe book only");
			return recipes;
		}
		try (Stream<Path> files = Files.list(dir)) {
			for (Path file : files.filter(path -> path.toString().endsWith(".json")).toList()) {
				try {
					JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
					Recipe recipe = parse(file.getFileName().toString().replace(".json", ""), json);
					if (recipe != null) {
						Item result = BuiltInRegistries.ITEM.getValue(Identifier.parse(json.getAsJsonObject("result").get("id").getAsString()));
						recipes.computeIfAbsent(result, key -> new ArrayList<>()).add(recipe);
					}
				} catch (RuntimeException | IOException e) {
					// a recipe type or shape this does not understand: the recipe book may still know it
				}
			}
		} catch (IOException e) {
			PiAgentClient.LOG.warn("pi-agent: could not read the game's recipe files", e);
		}
		PiAgentClient.LOG.info("pi-agent: {} crafting recipes known for crafting by hand", recipes.values().stream().mapToInt(List::size).sum());
		return recipes;
	}

	static Recipe parse(String id, JsonObject json) {
		String type = json.get("type").getAsString();
		int count = json.getAsJsonObject("result").has("count") ? json.getAsJsonObject("result").get("count").getAsInt() : 1;
		if (type.equals("minecraft:crafting_shaped")) {
			JsonArray pattern = json.getAsJsonArray("pattern");
			JsonObject key = json.getAsJsonObject("key");
			int height = pattern.size();
			int width = 0;
			for (JsonElement row : pattern) {
				width = Math.max(width, row.getAsString().length());
			}
			List<Cell> cells = new ArrayList<>();
			for (JsonElement row : pattern) {
				String line = row.getAsString();
				for (int x = 0; x < width; x++) {
					char symbol = x < line.length() ? line.charAt(x) : ' ';
					cells.add(symbol == ' ' ? null : cell(key.get(String.valueOf(symbol))));
				}
			}
			return new Recipe(id, width, height, cells, count);
		}
		if (type.equals("minecraft:crafting_shapeless")) {
			List<Cell> cells = new ArrayList<>();
			for (JsonElement ingredient : json.getAsJsonArray("ingredients")) {
				cells.add(cell(ingredient));
			}
			return cells.size() <= 9 ? new Recipe(id, 0, 0, cells, count) : null;
		}
		return null;
	}

	/** An ingredient: an item id, a #tag, or a list of item ids. */
	private static Cell cell(JsonElement ingredient) {
		if (ingredient.isJsonArray()) {
			List<Predicate<ItemStack>> options = new ArrayList<>();
			List<String> names = new ArrayList<>();
			for (JsonElement option : ingredient.getAsJsonArray()) {
				Cell one = cell(option);
				options.add(one.accepts());
				names.add(one.name());
			}
			return new Cell(stack -> options.stream().anyMatch(option -> option.test(stack)), String.join(" or ", names));
		}
		String text = ingredient.getAsString();
		if (text.startsWith("#")) {
			TagKey<Item> tag = TagKey.create(Registries.ITEM, Identifier.parse(text.substring(1)));
			return new Cell(stack -> stack.is(tag), text);
		}
		Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(text));
		return new Cell(stack -> stack.is(item), text);
	}
}
