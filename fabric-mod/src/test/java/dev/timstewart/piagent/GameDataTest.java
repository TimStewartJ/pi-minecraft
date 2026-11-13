package dev.timstewart.piagent;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URL;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The lookup against the real data files of the game jar on the test classpath. */
class GameDataTest {
	private static GameData data;

	/** What the running game would add: a few blocks' hardness and whether they need the right tool to drop. */
	private static final GameData.Registry REGISTRY = new GameData.Registry() {
		private final Map<String, Float> hardness = Map.of("minecraft:obsidian", 50f, "minecraft:iron_ore", 3f, "minecraft:oak_log", 2f);

		@Override
		public boolean isItem(String id) {
			return false;
		}

		@Override
		public boolean isBlock(String id) {
			return false;
		}

		@Override
		public boolean isEntity(String id) {
			return false;
		}

		@Override
		public Collection<String> ids() {
			return List.of();
		}

		@Override
		public float hardness(String block) {
			return hardness.getOrDefault(block, Float.NaN);
		}

		@Override
		public Boolean requiresTool(String block) {
			return switch (block) {
				case "minecraft:obsidian", "minecraft:iron_ore", "minecraft:deepslate_iron_ore" -> true;
				case "minecraft:oak_log" -> false;
				default -> null;
			};
		}
	};

	@BeforeAll
	static void load() throws Exception {
		URL torch = GameDataTest.class.getClassLoader().getResource("data/minecraft/recipe/torch.json");
		assertTrue(torch != null, "the game jar's data is not on the test classpath");
		String jar = torch.toString().substring(0, torch.toString().indexOf("!/"));
		FileSystem fs = FileSystems.newFileSystem(URI.create(jar), Map.of());
		data = GameData.load(fs.getPath("/data/minecraft"));
	}

	private static String lookup(String name) {
		String text = data.lookup(name, REGISTRY);
		System.out.println("---- " + name + "\n" + text);
		return text;
	}

	private static void contains(String text, String... parts) {
		for (String part : parts) {
			assertTrue(text.contains(part), "missing '" + part + "' in:\n" + text);
		}
	}

	@Test
	void ironIngotIsSmeltedCraftedAndDroppedByGolems() {
		String text = lookup("iron_ingot");
		contains(text, "smelting raw_iron (furnace, 200 ticks)", "blasting raw_iron (blast_furnace, 200 ticks)",
			"crafting 3x3 (crafting table): 9 iron_nugget", "crafting shapeless (fits the 2x2 inventory grid): 1 iron_block -> 9",
			"bucket (crafting: 3 iron_ingot)", "iron_pickaxe, ", "Dropped by mobs", "iron_golem (3-5)");
		assertTrue(text.length() < 4000, "too long: " + text.length());
		contains(lookup("iron_pickaxe"), "crafting 3x3 (crafting table): 3 #iron_tool_materials + 2 stick; rows \"XXX\",\" # \",\" # \" (X=#iron_tool_materials, #=stick)",
			"#iron_tool_materials = any of");
	}

	@Test
	void breadIsShapedFromWheatAndOakLogDropsItself() {
		contains(lookup("Bread"), "crafting 3x1 (crafting table): 3 wheat; rows \"###\" (#=wheat)");
		contains(lookup("wheat"), "Mined, it drops: wheat (when age=7), wheat_seeds (unless age=7)", "bread (crafting: 3 wheat)");
		contains(lookup("oak_log"), "mined fastest with an axe", "drops when mined with any tool or by hand", "Mined, it drops: oak_log", "#logs");
	}

	@Test
	void obsidianNeedsAStrongPickaxe() {
		String text = lookup("minecraft:obsidian");
		contains(text, "(item, block)", "hardness 50", "mined fastest with a pickaxe", "drops nothing unless mined with a pickaxe, not gold, wooden, copper, stone or iron",
			"Mined, it drops: obsidian");
	}

	@Test
	void torchFromCoalOrCharcoalAndOreWithSilkTouch() {
		contains(lookup("torch"), "crafting 1x2 (fits the 2x2 inventory grid): 1 coal or charcoal + 1 stick -> 4; rows \"X\",\"#\" (X=coal or charcoal, #=stick)");
		contains(lookup("raw_iron"), "Mined from (2): deepslate_iron_ore (needs a pickaxe, not gold or wooden; without silk touch; more with fortune)",
			"iron_ingot (smelting: 1 raw_iron, 200 ticks)");
		contains(lookup("iron_ore"), "Mined, it drops: iron_ore (with silk touch), raw_iron (without silk touch; more with fortune)");
	}

	@Test
	void mobsTagsAndUnknownNames() {
		contains(lookup("zombie"), "(mob)", "Killed, it drops: rotten_flesh (0-2; more with looting)", "killed by a player");
		contains(lookup("cooked_beef"), "smelting beef", "cow (1-3; ", "when it dies burning");
		contains(lookup("#planks"), "#planks (item and block tag)", "oak_planks", "Recipes taking any of them");
		contains(lookup("iron ingots"), "Nothing called iron_ingots", "Similar names:", "iron_ingot");
		contains(lookup("string"), "Dropped by mobs", "spider", "Fishing", "cobweb (without shears and without silk touch)");
		contains(lookup("strength"), "(potion)", "brewing (brewing_stand): input potion(awkward) + reagent blaze_powder");
	}
}
