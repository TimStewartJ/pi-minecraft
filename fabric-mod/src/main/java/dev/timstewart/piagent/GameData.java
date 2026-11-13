package dev.timstewart.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The game's own data about items and blocks (its recipe, loot table and tag files, read from the game jar) and the
 * facts it gives a player: how a thing is made, what it is used in, what drops it, and which tool mines a block. Plain
 * JSON, so it reads the same files in the client and in tests; what only the running game knows (which ids exist,
 * a block's hardness, whether it needs the right tool to drop anything) comes from a {@link Registry}.
 */
public final class GameData {
	/** What the running game knows beyond the data files. */
	public interface Registry {
		boolean isItem(String id);

		boolean isBlock(String id);

		boolean isEntity(String id);

		/** Every item, block and entity id, for suggesting names. */
		Collection<String> ids();

		/** The block's hardness (-1 unbreakable), or NaN when unknown. */
		float hardness(String block);

		/** Whether the block drops nothing unless mined with the right tool, or null when unknown. */
		Boolean requiresTool(String block);
	}

	/** Most recipes listed in full under "made by", and in short under "used in" (names only after those). */
	static final int MAX_MADE_BY = 12;
	static final int MAX_USED_IN = 12;
	static final int MAX_USED_IN_NAMES = 40;
	static final int MAX_SOURCES = 10;
	static final int TAG_EXAMPLES = 4;

	private static final String[] TOOLS = {"pickaxe", "axe", "shovel", "hoe"};

	private final Map<String, JsonObject> recipeFiles = new TreeMap<>();
	private final Map<String, JsonObject> lootTables = new TreeMap<>();
	private final Map<String, JsonArray> itemTagFiles = new HashMap<>();
	private final Map<String, JsonArray> blockTagFiles = new HashMap<>();
	private final Map<String, Set<String>> itemTags = new HashMap<>();
	private final Map<String, Set<String>> blockTags = new HashMap<>();
	private List<Recipe> recipes;

	private GameData() {
	}

	/** Reads {@code data/minecraft} (the folder holding recipe, loot_table and tags). */
	public static GameData load(Path root) throws IOException {
		GameData data = new GameData();
		data.readAll(root.resolve("recipe"), (name, json) -> data.recipeFiles.put(name, json.getAsJsonObject()));
		data.readAll(root.resolve("loot_table"), (name, json) -> data.lootTables.put(name, json.getAsJsonObject()));
		data.readAll(root.resolve("tags").resolve("item"), (name, json) -> data.itemTagFiles.put("minecraft:" + name, values(json)));
		data.readAll(root.resolve("tags").resolve("block"), (name, json) -> data.blockTagFiles.put("minecraft:" + name, values(json)));
		return data;
	}

	private interface Reader {
		void read(String name, JsonElement json);
	}

	private void readAll(Path dir, Reader reader) throws IOException {
		if (!Files.isDirectory(dir)) {
			return;
		}
		try (Stream<Path> files = Files.walk(dir)) {
			for (Path file : files.filter(path -> path.toString().endsWith(".json")).toList()) {
				String name = dir.relativize(file).toString().replace('\\', '/').replaceAll("\\.json$", "");
				try {
					reader.read(name, JsonParser.parseString(Files.readString(file)));
				} catch (RuntimeException e) {
					// a file this does not understand: left out
				}
			}
		}
	}

	private static JsonArray values(JsonElement json) {
		JsonArray values = json.getAsJsonObject().getAsJsonArray("values");
		return values == null ? new JsonArray() : values;
	}

	/** The recipe files by name ({@code torch}, {@code brewing/...}). */
	public Map<String, JsonObject> recipeFiles() {
		return recipeFiles;
	}

	public int lootTableCount() {
		return lootTables.size();
	}

	/** The items of an item tag ({@code minecraft:planks}), nested tags included. */
	public Set<String> itemTag(String tag) {
		return resolve(tag, itemTagFiles, itemTags, new LinkedHashSet<>());
	}

	/** The blocks of a block tag ({@code minecraft:mineable/pickaxe}), nested tags included. */
	public Set<String> blockTag(String tag) {
		return resolve(tag, blockTagFiles, blockTags, new LinkedHashSet<>());
	}

	private static Set<String> resolve(String tag, Map<String, JsonArray> files, Map<String, Set<String>> cache, Set<String> visiting) {
		Set<String> cached = cache.get(tag);
		if (cached != null) {
			return cached;
		}
		Set<String> members = new LinkedHashSet<>();
		JsonArray values = files.get(tag);
		if (values != null && visiting.add(tag)) {
			for (JsonElement value : values) {
				String id = value.isJsonObject() ? value.getAsJsonObject().get("id").getAsString() : value.getAsString();
				if (id.startsWith("#")) {
					members.addAll(resolve(id.substring(1), files, cache, visiting));
				} else {
					members.add(id);
				}
			}
		}
		cache.put(tag, members);
		return members;
	}

	// ---- recipes ----

	/** What fits one recipe slot: item ids and #tags, one of which is needed; potion names the potion it must hold. */
	record Ingredient(List<String> options, String potion) {
		boolean matches(GameData data, String item) {
			for (String option : options) {
				if (option.equals(item) || option.startsWith("#") && data.itemTag(option.substring(1)).contains(item)) {
					return true;
				}
			}
			return false;
		}

		String label() {
			List<String> names = new ArrayList<>();
			for (String option : options) {
				names.add(option.startsWith("#") ? "#" + shortId(option.substring(1)) : shortId(option));
			}
			if (names.size() > 4) {
				names = List.of(names.get(0), names.get(1), names.get(2), (names.size() - 3) + " others");
			}
			return String.join(" or ", names) + (potion == null ? "" : "(" + shortId(potion) + ")");
		}
	}

	/** An ingredient a recipe needs {@code count} of; role names its slot where the recipe names slots (smithing: base). */
	record Part(String role, Ingredient ingredient, int count) {
	}

	/** A recipe: its type, what it makes (null: changes the input in place), the parts, and for shaped ones the grid. */
	record Recipe(String id, String type, String result, String resultPotion, int count, List<Part> parts, List<String> rows,
		Map<Character, Ingredient> key, int cookTicks) {
		String kind() {
			return shortId(type).replaceFirst("^crafting_special_", "crafting_");
		}

		String resultLabel() {
			if (result == null) {
				for (Part part : parts) {
					if ("base".equals(part.role())) {
						return "(changes " + part.ingredient().label() + ")";
					}
				}
				return "(changes the input)";
			}
			return shortId(result) + (resultPotion == null ? "" : "(" + shortId(resultPotion) + ")");
		}

		boolean uses(GameData data, String item) {
			for (Part part : parts) {
				if (part.ingredient().matches(data, item)) {
					return true;
				}
			}
			return false;
		}

		boolean usesTag(String tag) {
			for (Part part : parts) {
				if (part.ingredient().options().contains("#" + tag)) {
					return true;
				}
			}
			return false;
		}

		boolean makes(String item) {
			return item.equals(result) || item.equals(resultPotion);
		}

		/** "3 iron_ingot + 2 stick", or "base x + addition y" for recipes with named slots. */
		String inputs() {
			List<String> out = new ArrayList<>();
			for (Part part : parts) {
				String what = part.ingredient().label();
				if (part.role() != null) {
					out.add(part.role() + " " + what);
				} else {
					out.add(part.count() + " " + what);
				}
			}
			return String.join(" + ", out);
		}

		private String countSuffix() {
			return count > 1 ? " -> " + count : "";
		}

		/** The recipe in full: how to make it and where. */
		String describe() {
			String kind = kind();
			switch (type) {
				case "minecraft:crafting_shaped" -> {
					int width = rows.stream().mapToInt(String::length).max().orElse(0);
					StringBuilder grid = new StringBuilder();
					for (String row : rows) {
						grid.append(grid.isEmpty() ? "" : ",").append('"').append(row).append('"');
					}
					List<String> legend = new ArrayList<>();
					key.forEach((symbol, ingredient) -> legend.add(symbol + "=" + ingredient.label()));
					String where = width <= 2 && rows.size() <= 2 ? "fits the 2x2 inventory grid" : "crafting table";
					return "crafting " + width + "x" + rows.size() + " (" + where + "): " + inputs() + countSuffix() + "; rows " + grid + " (" + String.join(", ", legend) + ")";
				}
				case "minecraft:crafting_shapeless" -> {
					int cells = parts.stream().mapToInt(Part::count).sum();
					return "crafting shapeless (" + (cells <= 4 ? "fits the 2x2 inventory grid" : "crafting table") + "): " + inputs() + countSuffix();
				}
				case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking" -> {
					String station = switch (type) {
						case "minecraft:smelting" -> "furnace";
						case "minecraft:blasting" -> "blast_furnace";
						case "minecraft:smoking" -> "smoker";
						default -> "campfire";
					};
					return kind + " " + parts.get(0).ingredient().label() + " (" + station + ", " + cookTicks + " ticks)" + countSuffix();
				}
				case "minecraft:stonecutting" -> {
					return "stonecutting " + parts.get(0).ingredient().label() + " (stonecutter)" + countSuffix();
				}
				case "minecraft:smithing_transform", "minecraft:smithing_trim" -> {
					return "smithing (smithing_table): " + inputs() + countSuffix();
				}
				case "minecraft:brewing" -> {
					return "brewing (brewing_stand): " + inputs() + countSuffix();
				}
				default -> {
					return kind + ": " + inputs() + countSuffix();
				}
			}
		}

		/** The recipe in short, for a list of uses. */
		String summary() {
			String cooked = cookTicks > 0 ? ", " + cookTicks + " ticks" : "";
			return resultLabel() + (count > 1 ? " x" + count : "") + " (" + kind().replaceFirst("^crafting_(shaped|shapeless)$", "crafting") + ": " + inputs() + cooked + ")";
		}
	}

	List<Recipe> recipes() {
		if (recipes == null) {
			List<Recipe> parsed = new ArrayList<>();
			recipeFiles.forEach((id, json) -> {
				try {
					Recipe recipe = parseRecipe(id, json);
					if (recipe != null) {
						parsed.add(recipe);
					}
				} catch (RuntimeException e) {
					// a recipe shape this does not understand: left out
				}
			});
			recipes = parsed;
		}
		return recipes;
	}

	private static final Set<String> NOT_INGREDIENTS = Set.of("type", "group", "category", "result", "pattern", "key", "cookingtime",
		"experience", "show_notification", "output");

	static Recipe parseRecipe(String id, JsonObject json) {
		String type = json.get("type").getAsString();
		String result = null;
		String resultPotion = null;
		int count = 1;
		JsonObject out = json.has("result") && json.get("result").isJsonObject() ? json.getAsJsonObject("result")
			: json.has("output") && json.get("output").isJsonObject() ? json.getAsJsonObject("output") : null;
		if (out != null && out.has("id")) {
			result = out.get("id").getAsString();
			count = out.has("count") ? out.get("count").getAsInt() : 1;
			resultPotion = potionOf(out);
		}
		if (result == null && !type.equals("minecraft:smithing_trim")) {
			return null;
		}
		int cook = json.has("cookingtime") ? json.get("cookingtime").getAsInt() : 0;
		if (cook == 0 && type.matches("minecraft:(smelting|blasting|smoking|campfire_cooking)")) {
			cook = switch (type) {
				case "minecraft:smelting" -> 200;
				case "minecraft:campfire_cooking" -> 600;
				default -> 100;
			};
		}
		List<Part> parts = new ArrayList<>();
		List<String> rows = List.of();
		Map<Character, Ingredient> key = new LinkedHashMap<>();
		switch (type) {
			case "minecraft:crafting_shaped" -> {
				rows = new ArrayList<>();
				for (JsonElement row : json.getAsJsonArray("pattern")) {
					rows.add(row.getAsString());
				}
				Map<Character, Integer> counts = new LinkedHashMap<>();
				for (String row : rows) {
					for (char symbol : row.toCharArray()) {
						if (symbol != ' ') {
							counts.merge(symbol, 1, Integer::sum);
						}
					}
				}
				JsonObject keys = json.getAsJsonObject("key");
				for (Map.Entry<Character, Integer> entry : counts.entrySet()) {
					Ingredient ingredient = ingredient(keys.get(String.valueOf(entry.getKey())));
					key.put(entry.getKey(), ingredient);
					parts.add(new Part(null, ingredient, entry.getValue()));
				}
			}
			case "minecraft:crafting_shapeless" -> {
				Map<String, Integer> counts = new LinkedHashMap<>();
				Map<String, Ingredient> byLabel = new LinkedHashMap<>();
				for (JsonElement element : json.getAsJsonArray("ingredients")) {
					Ingredient ingredient = ingredient(element);
					counts.merge(ingredient.label(), 1, Integer::sum);
					byLabel.putIfAbsent(ingredient.label(), ingredient);
				}
				counts.forEach((label, n) -> parts.add(new Part(null, byLabel.get(label), n)));
			}
			case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking", "minecraft:stonecutting" ->
				parts.add(new Part(null, ingredient(json.get("ingredient")), 1));
			default -> {
				// slots by name: smithing (template, base, addition), brewing (input, reagent), transmute, special crafting
				for (Map.Entry<String, JsonElement> field : json.entrySet()) {
					if (NOT_INGREDIENTS.contains(field.getKey())) {
						continue;
					}
					if (field.getValue().isJsonObject() && !field.getValue().getAsJsonObject().has("item")) {
						for (Map.Entry<String, JsonElement> option : field.getValue().getAsJsonObject().entrySet()) {
							parts.add(new Part(field.getKey() + "." + option.getKey(), ingredient(option.getValue()), 1));
						}
					} else {
						parts.add(new Part(field.getKey(), ingredient(field.getValue()), 1));
					}
				}
			}
		}
		return new Recipe(id, type, result, resultPotion, count, List.copyOf(parts), List.copyOf(rows), key, cook);
	}

	/** An ingredient: an item id, a #tag, a list of them, or an object naming an item (and the potion it holds). */
	static Ingredient ingredient(JsonElement element) {
		if (element.isJsonArray()) {
			List<String> options = new ArrayList<>();
			for (JsonElement option : element.getAsJsonArray()) {
				options.addAll(ingredient(option).options());
			}
			return new Ingredient(List.copyOf(options), null);
		}
		if (element.isJsonObject()) {
			JsonObject object = element.getAsJsonObject();
			JsonElement item = object.has("item") ? object.get("item") : object.get("id");
			Ingredient inner = ingredient(item);
			return new Ingredient(inner.options(), potionOf(object));
		}
		String text = element.getAsString();
		String id = text.startsWith("#") ? text.substring(1) : text;
		return new Ingredient(List.of((text.startsWith("#") ? "#" : "") + (id.contains(":") ? id : "minecraft:" + id)), null);
	}

	private static String potionOf(JsonObject object) {
		JsonObject contents = object.has("potion_contents") ? object.getAsJsonObject("potion_contents") : null;
		if (contents == null && object.has("components") && object.getAsJsonObject("components").has("minecraft:potion_contents")) {
			contents = object.getAsJsonObject("components").getAsJsonObject("minecraft:potion_contents");
		}
		if (contents == null) {
			return null;
		}
		JsonElement potion = contents.has("potion") ? contents.get("potion") : contents.get("potions");
		if (potion == null) {
			return null;
		}
		if (potion.isJsonArray()) {
			List<String> names = new ArrayList<>();
			potion.getAsJsonArray().forEach(name -> names.add(name.getAsString()));
			return String.join(" or ", names);
		}
		return potion.getAsString();
	}

	// ---- loot ----

	/** One way a loot table gives an item: the item, how many, and the conditions on the way to it. */
	record Drop(String table, String item, String count, List<String> conditions) {
		String describe(boolean withItem) {
			List<String> notes = new ArrayList<>();
			if (!count.equals("1")) {
				notes.add(count);
			}
			notes.addAll(conditions);
			String head = withItem ? shortId(item) : sourceName(table);
			return notes.isEmpty() ? head : head + " (" + String.join("; ", notes) + ")";
		}
	}

	/** Every way the table gives the target (or, with target null, every item it gives). */
	List<Drop> drops(String table, String target) {
		JsonObject json = lootTables.get(table);
		List<Drop> out = new ArrayList<>();
		if (json == null) {
			return out;
		}
		JsonArray pools = json.getAsJsonArray("pools");
		if (pools == null) {
			return out;
		}
		try {
			for (JsonElement pool : pools) {
				JsonObject object = pool.getAsJsonObject();
				List<String> conditions = conditions(object);
				for (JsonElement entry : object.getAsJsonArray("entries")) {
					entry(table, entry.getAsJsonObject(), conditions, target, out);
				}
			}
		} catch (RuntimeException e) {
			// a table shape this does not understand: what was read so far stands
		}
		return out;
	}

	private void entry(String table, JsonObject entry, List<String> outer, String target, List<Drop> out) {
		List<String> conditions = new ArrayList<>(outer);
		conditions.addAll(conditions(entry));
		String type = entry.has("type") ? entry.get("type").getAsString() : "";
		switch (type) {
			case "minecraft:item" -> {
				String name = entry.get("name").getAsString();
				List<String> notes = new ArrayList<>(conditions);
				String count = count(entry, notes);
				String smelted = null;
				for (JsonObject modifier : modifiers(entry)) {
					if (modifier.has("type") && modifier.get("type").getAsString().equals("minecraft:furnace_smelt")) {
						smelted = smeltResult(name);
					}
				}
				if (target == null || name.equals(target)) {
					if (smelted != null) {
						notes.add("as " + shortId(smelted) + " when it dies burning");
					}
					out.add(new Drop(table, name, count, dedupe(notes)));
				} else if (target.equals(smelted)) {
					notes.add("when it dies burning, else " + shortId(name));
					out.add(new Drop(table, smelted, count, dedupe(notes)));
				}
			}
			case "minecraft:tag" -> {
				String tag = (entry.has("items") ? entry.get("items") : entry.get("name")).getAsString().replaceFirst("^#", "");
				if (target == null || itemTag(tag).contains(target)) {
					List<String> notes = new ArrayList<>(conditions);
					String count = count(entry, notes);
					out.add(new Drop(table, target == null ? "#" + tag : target, count, dedupe(notes)));
				}
			}
			case "minecraft:loot_table" -> {
				if (target == null && entry.get("value").isJsonPrimitive()) {
					String value = entry.get("value").getAsString().replaceFirst("^minecraft:", "");
					out.add(new Drop(table, "loot table " + value, "1", dedupe(conditions)));
				}
			}
			case "minecraft:alternatives", "minecraft:group", "minecraft:sequence" -> {
				List<String> otherwise = new ArrayList<>();
				for (JsonElement child : entry.getAsJsonArray("children")) {
					JsonObject object = child.getAsJsonObject();
					List<String> inner = new ArrayList<>(conditions);
					inner.addAll(otherwise);
					entry(table, object, inner, target, out);
					if (type.equals("minecraft:alternatives")) {
						for (String condition : conditions(object)) {
							otherwise.add(negate(condition));
						}
					}
				}
			}
			default -> {
			}
		}
	}

	private static List<String> dedupe(List<String> notes) {
		return List.copyOf(new LinkedHashSet<>(notes));
	}

	private String smeltResult(String item) {
		for (Recipe recipe : recipes()) {
			if (recipe.type().equals("minecraft:smelting") && recipe.parts().get(0).ingredient().matches(this, item)) {
				return recipe.result();
			}
		}
		return null;
	}

	private static List<JsonObject> modifiers(JsonObject object) {
		List<JsonObject> list = new ArrayList<>();
		for (String field : new String[] {"modifier", "functions"}) {
			JsonElement element = object.get(field);
			if (element == null) {
				continue;
			}
			if (element.isJsonArray()) {
				element.getAsJsonArray().forEach(each -> {
					if (each.isJsonObject()) {
						list.add(each.getAsJsonObject());
					}
				});
			} else if (element.isJsonObject()) {
				list.add(element.getAsJsonObject());
			}
		}
		return list;
	}

	/** How many the entry gives ("1", "2-5"), adding notes such as "more with fortune". */
	private static String count(JsonObject entry, List<String> notes) {
		String count = "1";
		for (JsonObject modifier : modifiers(entry)) {
			String type = modifier.has("type") ? modifier.get("type").getAsString() : modifier.has("function") ? modifier.get("function").getAsString() : "";
			switch (type) {
				case "minecraft:set_count" -> {
					String value = number(modifier.get("count"));
					boolean add = modifier.has("add") && modifier.get("add").getAsBoolean();
					if (!conditions(modifier).isEmpty()) {
						notes.add((add ? "+" : "") + value + " " + String.join(", ", conditions(modifier)));
					} else {
						count = add ? count + "+" + value : value;
					}
				}
				case "minecraft:apply_bonus", "minecraft:enchanted_count_increase" -> {
					if (modifier.has("enchantment")) {
						notes.add("more with " + shortId(modifier.get("enchantment").getAsString()));
					}
				}
				default -> {
				}
			}
		}
		return count;
	}

	/** A number provider: 3, "2-5" (uniform), "0-3" (binomial). */
	private static String number(JsonElement element) {
		if (element == null) {
			return "1";
		}
		if (element.isJsonPrimitive()) {
			return format(element.getAsDouble());
		}
		JsonObject object = element.getAsJsonObject();
		String type = object.has("type") ? object.get("type").getAsString() : "";
		if (object.has("min") && object.has("max")) {
			return number(object.get("min")) + "-" + number(object.get("max"));
		}
		if (type.equals("minecraft:binomial") && object.has("n")) {
			return "0-" + number(object.get("n"));
		}
		if (object.has("value")) {
			return number(object.get("value"));
		}
		return "some";
	}

	private static String format(double value) {
		return value == Math.rint(value) ? String.valueOf((long) value) : String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "");
	}

	private static String percent(double chance) {
		return format(Math.round(chance * 1000) / 10.0) + "%";
	}

	private static List<String> conditions(JsonObject object) {
		List<String> out = new ArrayList<>();
		for (String field : new String[] {"condition", "conditions"}) {
			JsonElement element = object.get(field);
			if (element == null) {
				continue;
			}
			if (element.isJsonArray()) {
				element.getAsJsonArray().forEach(each -> add(out, condition(each)));
			} else {
				add(out, condition(element));
			}
		}
		return out;
	}

	private static void add(List<String> out, String text) {
		if (text != null && !text.isEmpty()) {
			out.add(text);
		}
	}

	private static String negate(String condition) {
		if (condition.contains(" or ")) {
			List<String> parts = new ArrayList<>();
			for (String part : condition.split(" or ")) {
				parts.add(negate(part));
			}
			return parts.contains("otherwise") ? "otherwise" : String.join(" and ", parts);
		}
		if (condition.contains("; ")) {
			return "otherwise";
		}
		if (condition.startsWith("with ")) {
			return "without " + condition.substring(5);
		}
		if (condition.startsWith("without ")) {
			return "with " + condition.substring(8);
		}
		if (condition.startsWith("when ")) {
			return "unless " + condition.substring(5);
		}
		return "otherwise";
	}

	/** A loot condition in a few words, or null for one that does not matter to a player (surviving an explosion). */
	private static String condition(JsonElement element) {
		if (element.isJsonPrimitive()) {
			return named(element.getAsString());
		}
		JsonObject object = element.getAsJsonObject();
		String type = object.has("type") ? object.get("type").getAsString() : object.has("condition") ? object.get("condition").getAsString() : "";
		switch (type) {
			case "minecraft:survives_explosion" -> {
				return null;
			}
			case "minecraft:inverted" -> {
				String inner = condition(object.get("term"));
				return inner == null ? null : negate(inner).equals("otherwise") ? "not " + inner : negate(inner);
			}
			case "minecraft:any_of", "minecraft:all_of" -> {
				List<String> terms = new ArrayList<>();
				for (JsonElement term : object.getAsJsonArray("terms")) {
					add(terms, condition(term));
				}
				return String.join(type.equals("minecraft:any_of") ? " or " : "; ", terms);
			}
			case "minecraft:match_tool" -> {
				return "with " + predicate(object.get("predicate"));
			}
			case "minecraft:table_bonus" -> {
				JsonArray chances = object.getAsJsonArray("chances");
				return percent(chances.get(0).getAsDouble()) + " chance, more with " + shortId(object.get("enchantment").getAsString());
			}
			case "minecraft:random_chance" -> {
				JsonElement chance = object.get("chance");
				return (chance != null && chance.isJsonPrimitive() ? percent(chance.getAsDouble()) : "a") + " chance";
			}
			case "minecraft:random_chance_with_enchanted_bonus" -> {
				JsonElement chance = object.get("unenchanted_chance");
				String enchantment = object.has("enchantment") ? shortId(object.get("enchantment").getAsString()) : "an enchantment";
				return (chance != null && chance.isJsonPrimitive() ? percent(chance.getAsDouble()) : "a") + " chance, more with " + enchantment;
			}
			case "minecraft:killed_by_player" -> {
				return "killed by a player";
			}
			case "minecraft:match_block", "minecraft:block_state_property" -> {
				JsonElement state = object.has("state") ? object.get("state") : object.get("properties");
				return state == null ? null : "when " + flatten(state, "").replace(", ", " and ");
			}
			case "minecraft:entity_properties" -> {
				String who = object.has("entity") ? object.get("entity").getAsString() : "this";
				return "if " + (who.equals("this") ? "the mob" : who.replace('_', ' ')) + " " + predicate(object.get("predicate"));
			}
			case "minecraft:damage_source_properties" -> {
				return "if the damage is " + predicate(object.get("predicate"));
			}
			case "minecraft:location_check" -> {
				return "in a particular place";
			}
			default -> {
				return named(type);
			}
		}
	}

	private static String named(String type) {
		return switch (type) {
			case "minecraft:tool/can_silk_touch" -> "with silk touch";
			case "minecraft:tool/can_shear" -> "with shears";
			case "minecraft:survives_explosion" -> null;
			default -> "if " + shortId(type);
		};
	}

	/** A predicate as short key=value facts ("flags.is_on_fire=true"). */
	private static String predicate(JsonElement element) {
		if (element == null) {
			return "matching";
		}
		if (element.isJsonObject() && element.getAsJsonObject().has("items")) {
			JsonElement items = element.getAsJsonObject().get("items");
			List<String> names = new ArrayList<>();
			if (items.isJsonArray()) {
				items.getAsJsonArray().forEach(item -> names.add(shortId(item.getAsString())));
			} else {
				names.add(shortId(items.getAsString()));
			}
			String rest = flatten(withoutKey(element.getAsJsonObject(), "items"), "");
			return String.join(" or ", names) + (rest.isEmpty() ? "" : " (" + rest + ")");
		}
		String text = flatten(element, "");
		return text.isEmpty() ? "matching" : text;
	}

	private static JsonObject withoutKey(JsonObject object, String key) {
		JsonObject copy = object.deepCopy();
		copy.remove(key);
		return copy;
	}

	private static String flatten(JsonElement element, String prefix) {
		List<String> out = new ArrayList<>();
		flatten(element, prefix, out);
		return String.join(", ", out.subList(0, Math.min(out.size(), 4)));
	}

	private static void flatten(JsonElement element, String prefix, List<String> out) {
		if (element.isJsonObject()) {
			for (Map.Entry<String, JsonElement> field : element.getAsJsonObject().entrySet()) {
				String key = field.getKey().replaceFirst("^minecraft:", "");
				flatten(field.getValue(), prefix.isEmpty() ? key : prefix + "." + key, out);
			}
		} else if (element.isJsonArray()) {
			for (JsonElement each : element.getAsJsonArray()) {
				flatten(each, prefix, out);
			}
		} else if (element.isJsonPrimitive()) {
			String value = element.getAsString().replaceFirst("^#?minecraft:", element.getAsString().startsWith("#") ? "#" : "");
			out.add(prefix.isEmpty() ? value : prefix + "=" + value);
		}
	}

	/** "zombie", "sheep/white", "fishing (junk)", "chest village/village_weaponsmith". */
	static String sourceName(String table) {
		if (table.startsWith("blocks/") || table.startsWith("entities/")) {
			return table.substring(table.indexOf('/') + 1);
		}
		if (table.startsWith("gameplay/fishing")) {
			return table.equals("gameplay/fishing") ? "fishing" : "fishing (" + table.substring("gameplay/fishing/".length()) + ")";
		}
		if (table.startsWith("chests/")) {
			return table.substring("chests/".length());
		}
		return table;
	}

	// ---- blocks ----

	/** Which tool mines the block fastest and which tiers fail to make it drop anything. */
	String toolFacts(String block, Registry registry) {
		List<String> facts = new ArrayList<>();
		float hardness = registry.hardness(block);
		if (hardness < 0) {
			facts.add("unbreakable");
			return String.join("; ", facts);
		}
		if (!Float.isNaN(hardness)) {
			facts.add("hardness " + format(hardness));
		}
		List<String> tools = new ArrayList<>();
		for (String tool : TOOLS) {
			if (blockTag("minecraft:mineable/" + tool).contains(block)) {
				tools.add(tool);
			}
		}
		facts.add(tools.isEmpty() ? "no tool mines it faster than a hand" : "mined fastest with " + String.join(" or ", tools.stream().map(tool -> "a" + (tool.startsWith("a") ? "n " : " ") + tool).toList()));
		Boolean requires = registry.requiresTool(block);
		List<String> failing = failingTiers(block);
		if (Boolean.TRUE.equals(requires)) {
			String tool = tools.isEmpty() ? "the right tool" : "a " + tools.get(0);
			facts.add("drops nothing unless mined with " + tool + (failing.isEmpty() ? "" : ", not " + orList(failing)));
		} else if (Boolean.FALSE.equals(requires)) {
			facts.add("drops when mined with any tool or by hand");
		} else if (!failing.isEmpty()) {
			facts.add("tool tiers too low for it: " + orList(failing));
		}
		return String.join("; ", facts);
	}

	/** The tool tiers (wooden, stone, ...) whose "incorrect for" tag holds the block, weakest first. */
	private List<String> failingTiers(String block) {
		Map<String, Integer> sizes = new HashMap<>();
		List<String> failing = new ArrayList<>();
		for (String tag : new TreeSet<>(blockTagFiles.keySet())) {
			java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("minecraft:incorrect_for_(.+)_tool").matcher(tag);
			if (matcher.matches()) {
				Set<String> members = blockTag(tag);
				sizes.put(matcher.group(1), members.size());
				if (members.contains(block)) {
					failing.add(matcher.group(1));
				}
			}
		}
		failing.sort(Comparator.comparing((String tier) -> -sizes.get(tier)).thenComparing(tier -> tier));
		return failing;
	}

	private static String orList(List<String> items) {
		if (items.size() <= 1) {
			return String.join("", items);
		}
		return String.join(", ", items.subList(0, items.size() - 1)) + " or " + items.get(items.size() - 1);
	}

	// ---- the answer ----

	/** What the game's data says about the named item, block, mob, potion or #tag, as short lines for the agent. */
	public String lookup(String name, Registry registry) {
		String raw = name.strip().toLowerCase(Locale.ROOT).replace(' ', '_');
		if (raw.startsWith("#")) {
			return lookupTag(qualify(raw.substring(1)));
		}
		String id = qualify(raw);
		boolean item = registry.isItem(id) || knownItem(id);
		boolean block = registry.isBlock(id) || lootTables.containsKey("blocks/" + path(id));
		boolean entity = registry.isEntity(id) || lootTables.containsKey("entities/" + path(id));
		List<Recipe> makes = recipes().stream().filter(recipe -> recipe.makes(id)).toList();
		if (!item && !block && !entity && makes.isEmpty()) {
			return "Nothing called " + shortId(id) + " in the game's data." + suggestions(path(id), registry);
		}
		Set<String> tags = new LinkedHashSet<>();
		List<String> lines = new ArrayList<>();
		List<String> what = new ArrayList<>();
		if (item) {
			what.add("item");
		}
		if (block) {
			what.add("block");
		}
		if (entity) {
			what.add("mob");
		}
		if (what.isEmpty()) {
			what.add("potion");
		}
		lines.add(shortId(id) + " (" + String.join(", ", what) + "), from the game's data:");
		if (block) {
			lines.add("Mining it: " + toolFacts(id, registry) + ".");
			List<Drop> drops = drops("blocks/" + path(id), null);
			if (!drops.isEmpty()) {
				lines.add("Mined, it drops: " + String.join(", ", new LinkedHashSet<>(drops.stream().map(drop -> drop.describe(true)).toList())) + ".");
			}
		}
		if (entity) {
			List<Drop> drops = drops("entities/" + path(id), null);
			lines.add(drops.isEmpty() ? "Killed, it drops nothing." : "Killed, it drops: " + String.join(", ", new LinkedHashSet<>(drops.stream().map(drop -> drop.describe(true)).toList())) + ".");
		}
		if (item || !makes.isEmpty()) {
			madeBy(makes, lines, tags);
			usedIn(id, lines, tags);
			obtained(id, registry, lines, block);
		}
		for (String tag : tags) {
			Set<String> members = itemTag(tag);
			if (!members.isEmpty()) {
				List<String> examples = members.stream().limit(TAG_EXAMPLES).map(GameData::shortId).toList();
				lines.add("#" + shortId(tag) + " = any of " + members.size() + ": " + String.join(", ", examples) + (members.size() > TAG_EXAMPLES ? ", ..." : "") + ".");
			}
		}
		return String.join("\n", lines);
	}

	private void madeBy(List<Recipe> makes, List<String> lines, Set<String> tags) {
		if (makes.isEmpty()) {
			lines.add("Made by: no recipe makes it.");
			return;
		}
		lines.add("Made by (" + makes.size() + " recipe" + (makes.size() == 1 ? "" : "s") + "):");
		List<Recipe> sorted = new ArrayList<>(makes);
		sorted.sort(Comparator.comparing(GameData::kindOrder).thenComparing(Recipe::id));
		for (Recipe recipe : sorted.subList(0, Math.min(sorted.size(), MAX_MADE_BY))) {
			lines.add("- " + (recipe.resultPotion() != null ? recipe.resultLabel() + ": " : "") + recipe.describe());
			collectTags(recipe, tags);
		}
		if (sorted.size() > MAX_MADE_BY) {
			lines.add("- and " + (sorted.size() - MAX_MADE_BY) + " more.");
		}
	}

	private static int kindOrder(Recipe recipe) {
		return switch (recipe.type()) {
			case "minecraft:crafting_shaped", "minecraft:crafting_shapeless" -> 0;
			case "minecraft:smelting" -> 1;
			case "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking" -> 2;
			case "minecraft:stonecutting" -> 3;
			default -> 4;
		};
	}

	private void usedIn(String id, List<String> lines, Set<String> tags) {
		List<Recipe> uses = new ArrayList<>(recipes().stream().filter(recipe -> recipe.uses(this, id)).toList());
		if (uses.isEmpty()) {
			lines.add("Used in: no recipe.");
			return;
		}
		uses.sort(Comparator.comparing((Recipe recipe) -> recipe.resultLabel().startsWith("(")).thenComparing(Recipe::resultLabel).thenComparing(Recipe::id));
		// recipes of one kind making the same thing (a trim per template, a dye per color) are shown once
		Map<String, List<Recipe>> groups = new LinkedHashMap<>();
		for (Recipe recipe : uses) {
			groups.computeIfAbsent(recipe.kind() + " " + recipe.resultLabel(), key -> new ArrayList<>()).add(recipe);
		}
		List<String> details = new ArrayList<>();
		List<String> names = new ArrayList<>();
		for (List<Recipe> group : groups.values()) {
			Recipe first = group.get(0);
			if (details.size() < MAX_USED_IN) {
				details.add(first.summary() + (group.size() > 1 ? " and " + (group.size() - 1) + " similar" : ""));
				collectTags(first, tags);
			} else if (!names.contains(first.resultLabel())) {
				names.add(first.resultLabel());
			}
		}
		String line = "Used in " + uses.size() + " recipe" + (uses.size() == 1 ? "" : "s") + " (by name): " + String.join("; ", details);
		if (!names.isEmpty()) {
			List<String> shown = names.subList(0, Math.min(names.size(), MAX_USED_IN_NAMES));
			line += "; also " + String.join(", ", shown) + (names.size() > shown.size() ? " and " + (names.size() - shown.size()) + " more" : "");
		}
		lines.add(line + ".");
	}

	private static void collectTags(Recipe recipe, Set<String> tags) {
		for (Part part : recipe.parts()) {
			for (String option : part.ingredient().options()) {
				if (option.startsWith("#")) {
					tags.add(option.substring(1));
				}
			}
		}
	}

	/** Blocks, mobs, fishing, chests and other loot that give the item. */
	private void obtained(String id, Registry registry, List<String> lines, boolean isBlock) {
		Map<String, List<String>> groups = new LinkedHashMap<>();
		for (String group : new String[] {"blocks", "entities", "fishing", "chests", "other"}) {
			groups.put(group, new ArrayList<>());
		}
		for (String table : lootTables.keySet()) {
			if (isBlock && table.equals("blocks/" + path(id))) {
				continue;
			}
			List<Drop> drops = drops(table, id);
			if (drops.isEmpty()) {
				continue;
			}
			String group = table.startsWith("blocks/") ? "blocks" : table.startsWith("entities/") ? "entities"
				: table.startsWith("gameplay/fishing") ? "fishing" : table.startsWith("chests/") ? "chests" : "other";
			Set<String> described = new LinkedHashSet<>();
			for (Drop drop : drops) {
				List<String> notes = new ArrayList<>();
				if (!drop.count().equals("1")) {
					notes.add(drop.count());
				}
				notes.addAll(drop.conditions());
				described.add(String.join("; ", notes));
			}
			String source = sourceName(table);
			if (group.equals("blocks")) {
				String block = "minecraft:" + table.substring("blocks/".length());
				if (Boolean.TRUE.equals(registry.requiresTool(block)) && !block.equals(id)) {
					List<String> failing = failingTiers(block);
					List<String> tools = new ArrayList<>();
					for (String tool : TOOLS) {
						if (blockTag("minecraft:mineable/" + tool).contains(block)) {
							tools.add(tool);
						}
					}
					String needs = "needs " + (tools.isEmpty() ? "the right tool" : "a " + tools.get(0)) + (failing.isEmpty() ? "" : ", not " + orList(failing));
					described = prefix(described, needs);
				}
			}
			String notes = String.join(" | ", described.stream().filter(text -> !text.isEmpty()).toList());
			groups.get(group).add(notes.isEmpty() ? source : source + " (" + notes + ")");
		}
		String[][] labels = {{"blocks", "Mined from"}, {"entities", "Dropped by mobs"}, {"fishing", "Fishing"}, {"chests", "In chest loot"}, {"other", "Other loot"}};
		boolean any = false;
		for (String[] label : labels) {
			List<String> found = groups.get(label[0]);
			if (found.isEmpty()) {
				continue;
			}
			any = true;
			int cap = label[0].equals("chests") || label[0].equals("other") ? 6 : MAX_SOURCES;
			if (label[0].equals("chests") || label[0].equals("other")) {
				found = found.stream().map(text -> text.replaceFirst(" \\(.*$", "")).toList();
			}
			String list = String.join(", ", found.subList(0, Math.min(found.size(), cap)));
			lines.add(label[1] + " (" + found.size() + "): " + list + (found.size() > cap ? ", and " + (found.size() - cap) + " more" : "") + ".");
		}
		if (!any) {
			lines.add(isBlock ? "No other block, mob or loot table gives it." : "No block, mob or loot table gives it.");
		}
	}

	private static Set<String> prefix(Set<String> notes, String first) {
		Set<String> out = new LinkedHashSet<>();
		for (String note : notes) {
			out.add(note.isEmpty() ? first : first + "; " + note);
		}
		return out;
	}

	private String lookupTag(String tag) {
		Set<String> items = itemTag(tag);
		Set<String> blocks = blockTag(tag);
		if (items.isEmpty() && blocks.isEmpty()) {
			return "No item or block tag #" + shortId(tag) + " in the game's data.";
		}
		List<String> lines = new ArrayList<>();
		Set<String> members = new LinkedHashSet<>(items);
		members.addAll(blocks);
		List<String> shown = members.stream().limit(30).map(GameData::shortId).toList();
		lines.add("#" + shortId(tag) + " (" + (items.isEmpty() ? "block" : blocks.isEmpty() ? "item" : "item and block") + " tag), " + members.size() + " members: "
			+ String.join(", ", shown) + (members.size() > shown.size() ? ", ..." : "") + ".");
		List<Recipe> uses = recipes().stream().filter(recipe -> recipe.usesTag(tag)).sorted(Comparator.comparing(Recipe::resultLabel)).toList();
		if (!uses.isEmpty()) {
			Set<String> names = new LinkedHashSet<>(uses.stream().map(Recipe::resultLabel).toList());
			lines.add("Recipes taking any of them (" + uses.size() + "): " + String.join(", ", names.stream().limit(MAX_USED_IN_NAMES).toList()) + (names.size() > MAX_USED_IN_NAMES ? ", ..." : "") + ".");
		}
		return String.join("\n", lines);
	}

	private boolean knownItem(String id) {
		for (Recipe recipe : recipes()) {
			if (id.equals(recipe.result()) || recipe.uses(this, id)) {
				return true;
			}
		}
		return false;
	}

	private String suggestions(String term, Registry registry) {
		Set<String> names = new TreeSet<>();
		Collection<String> ids = registry.ids();
		if (ids.isEmpty()) {
			ids = new TreeSet<>();
			for (Recipe recipe : recipes()) {
				if (recipe.result() != null) {
					ids.add(recipe.result());
				}
			}
		}
		String[] pieces = term.split("_");
		for (String id : ids) {
			String path = path(id);
			boolean all = true;
			for (String piece : pieces) {
				all &= piece.length() >= 3 && path.contains(piece);
			}
			if (path.contains(term) || all) {
				names.add(shortId(id));
			}
		}
		if (names.isEmpty()) {
			for (String id : ids) {
				for (String piece : pieces) {
					if (piece.length() >= 4 && path(id).contains(piece)) {
						names.add(shortId(id));
					}
				}
			}
		}
		if (names.isEmpty()) {
			return "";
		}
		List<String> shown = names.stream().sorted(Comparator.comparingInt(String::length).thenComparing(n -> n)).limit(12).toList();
		return " Similar names: " + String.join(", ", shown) + ".";
	}

	private static String qualify(String id) {
		return id.contains(":") ? id : "minecraft:" + id;
	}

	private static String path(String id) {
		return id.substring(id.indexOf(':') + 1);
	}

	static String shortId(String id) {
		if (id.startsWith("#minecraft:")) {
			return "#" + id.substring("#minecraft:".length());
		}
		return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
	}
}
