package dev.timstewart.piagent.client;

import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

/**
 * What mining a block puts in the inventory (without Silk Touch): coal for coal ore, cobblestone for stone. collect_block
 * counts these, not the block's own item, which an ore never drops.
 */
final class Drops {
	private static final Map<String, String> DROPS = Map.ofEntries(
		Map.entry("coal_ore", "coal"), Map.entry("iron_ore", "raw_iron"), Map.entry("copper_ore", "raw_copper"),
		Map.entry("gold_ore", "raw_gold"), Map.entry("diamond_ore", "diamond"), Map.entry("emerald_ore", "emerald"),
		Map.entry("lapis_ore", "lapis_lazuli"), Map.entry("redstone_ore", "redstone"), Map.entry("nether_quartz_ore", "quartz"),
		Map.entry("nether_gold_ore", "gold_nugget"), Map.entry("stone", "cobblestone"), Map.entry("deepslate", "cobbled_deepslate"),
		Map.entry("grass_block", "dirt"), Map.entry("podzol", "dirt"), Map.entry("mycelium", "dirt"), Map.entry("dirt_path", "dirt"),
		Map.entry("clay", "clay_ball"), Map.entry("glowstone", "glowstone_dust"), Map.entry("snow_block", "snowball"),
		Map.entry("snow", "snowball"), Map.entry("melon", "melon_slice"), Map.entry("infested_stone", "cobblestone"));

	private Drops() {
	}

	/** The item mining this block yields. */
	static Item of(Block block) {
		String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
		String drop = DROPS.get(path.startsWith("deepslate_") && path.endsWith("_ore") ? path.substring("deepslate_".length()) : path);
		if (drop != null) {
			return BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(drop));
		}
		Item item = block.asItem();
		return item == Items.AIR ? Items.AIR : item;
	}
}
