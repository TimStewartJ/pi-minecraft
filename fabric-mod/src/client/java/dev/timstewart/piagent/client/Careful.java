package dev.timstewart.piagent.client;

import java.util.List;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Careful mode, for worlds that matter to their players (the default; {@code careful: false} in the config turns it
 * off for test worlds). Checked in the action path, not left to the agent's judgement:
 * <ul>
 * <li>collect_block gathers only what the world grows by itself ({@link #natural}); logs only from trees.</li>
 * <li>No fire (flint and steel, fire charges) except to light a portal, a campfire or a candle; no lava poured out
 * except into a cauldron; no TNT or end crystals.</li>
 * <li>Pets, named or leashed animals, villagers and golems are never attacked.</li>
 * <li>Blocks the bot put down only for itself (an escape pillar, say) are taken away again: see {@link Litter}.</li>
 * </ul>
 * Whatever the mode, pathfinding and mining never break building blocks on the way ({@link #building}).
 */
public final class Careful {
	private static volatile boolean enabled = true;

	private Careful() {
	}

	public static boolean enabled() {
		return enabled;
	}

	/** Tests switch it off for a scenario that is about something else. */
	public static void enabled(boolean on) {
		enabled = on;
	}

	/** Natural ground and stone a player may dig through or gather anywhere (never planks, bricks, cobblestone...). */
	private static final Set<String> GROUND = Set.of("stone", "deepslate", "dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol",
		"mycelium", "gravel", "sand", "red_sand", "suspicious_sand", "suspicious_gravel", "clay", "andesite", "diorite", "granite", "tuff", "calcite",
		"netherrack", "snow_block", "snow", "powder_snow", "ice", "packed_ice", "blue_ice", "mud", "moss_block", "pale_moss_block", "dripstone_block",
		"pointed_dripstone", "sandstone", "red_sandstone", "soul_sand", "soul_soil", "basalt", "blackstone", "magma_block", "end_stone",
		"smooth_basalt", "amethyst_block", "budding_amethyst", "small_amethyst_bud", "medium_amethyst_bud", "large_amethyst_bud", "amethyst_cluster",
		"sculk", "sculk_vein", "glowstone", "raw_iron_block", "raw_copper_block", "ancient_debris", "crimson_nylium", "warped_nylium",
		"short_grass", "tall_grass", "fern", "large_fern", "dead_bush", "seagrass", "tall_seagrass", "kelp", "kelp_plant", "sugar_cane", "cactus",
		"bamboo", "vine", "glow_lichen", "hanging_roots", "moss_carpet", "pale_moss_carpet", "big_dripleaf", "big_dripleaf_stem", "small_dripleaf",
		"spore_blossom", "sweet_berry_bush", "pumpkin", "melon", "brown_mushroom", "red_mushroom", "brown_mushroom_block", "red_mushroom_block",
		"mushroom_stem", "lily_pad", "cocoa", "leaf_litter", "bush", "short_dry_grass", "tall_dry_grass", "firefly_bush", "cobweb",
		"crimson_roots", "warped_roots", "nether_sprouts", "weeping_vines", "weeping_vines_plant", "twisting_vines", "twisting_vines_plant",
		"nether_wart_block", "warped_wart_block", "shroomlight", "crimson_fungus", "warped_fungus", "chorus_plant", "chorus_flower");

	/** Blocks the world makes by itself: ground, ores, plants and leaves. Logs only count in a tree ({@link TreeTask}). */
	static boolean natural(Block block) {
		String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
		return GROUND.contains(path) || path.endsWith("_ore") || path.endsWith("_leaves") || path.endsWith("_tulip") || isFlower(path);
	}

	private static final Set<String> FLOWERS = Set.of("dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "oxeye_daisy", "cornflower",
		"lily_of_the_valley", "sunflower", "lilac", "rose_bush", "peony", "torchflower", "pitcher_plant", "pink_petals", "wildflowers",
		"open_eyeblossom", "closed_eyeblossom", "cactus_flower");

	private static boolean isFlower(String path) {
		return FLOWERS.contains(path);
	}

	/**
	 * Blocks pathfinding and mining must never break on the way to something: everything that is not natural ground,
	 * ore or foliage. Logs are among them (a log house is not a tree); felling trees is the tree task's job.
	 */
	static List<Block> building() {
		return BuiltInRegistries.BLOCK.stream().filter(block -> !natural(block) && !block.defaultBlockState().isAir()
			&& !block.defaultBlockState().canBeReplaced()).toList();
	}

	/** Why using this item on this block (null: in the air) is refused in careful mode, or null if it is fine. */
	static String refuseItemUse(Item item, BlockState target) {
		if (!enabled) {
			return null;
		}
		if (item == Items.FLINT_AND_STEEL || item == Items.FIRE_CHARGE) {
			if (target != null && (target.is(Blocks.OBSIDIAN) || target.is(Blocks.NETHERRACK) || target.is(Blocks.SOUL_SAND) || target.is(Blocks.SOUL_SOIL)
				|| target.is(Blocks.CAMPFIRE) || target.is(Blocks.SOUL_CAMPFIRE) || BuiltInRegistries.BLOCK.getKey(target.getBlock()).getPath().contains("candle"))) {
				return null;
			}
			return "careful mode: no fires in this world (fire spreads to builds and trees); only portals, campfires and candles are lit";
		}
		if (item == Items.LAVA_BUCKET) {
			if (target != null && target.is(Blocks.CAULDRON)) {
				return null;
			}
			return "careful mode: lava is not poured out in this world (it burns and flows); only into a cauldron";
		}
		if (item == Items.TNT || item == Items.TNT_MINECART || item == Items.END_CRYSTAL) {
			return "careful mode: no explosives in this world";
		}
		return null;
	}

	/** Why placing this block is refused in careful mode, or null. */
	static String refusePlacing(Block block) {
		if (!enabled) {
			return null;
		}
		if (block == Blocks.TNT || block == Blocks.LAVA || block == Blocks.FIRE || block == Blocks.SOUL_FIRE) {
			return "careful mode: no " + BuiltInRegistries.BLOCK.getKey(block).getPath() + " in this world";
		}
		return null;
	}

	/** Why attacking this entity is refused in careful mode (someone's animal, a villager, a golem), or null. */
	static String refuseAttack(Entity entity) {
		if (!enabled) {
			return null;
		}
		String name = EntityType.getKey(entity.getType()).getPath();
		if (entity instanceof OwnableEntity owned && owned.getOwnerReference() != null) {
			return "careful mode: the " + name + " is someone's pet";
		}
		if (entity.hasCustomName()) {
			return "careful mode: the " + name + " has a name (" + entity.getCustomName().getString() + "): someone looks after it";
		}
		if (entity instanceof Leashable leashed && leashed.isLeashed()) {
			return "careful mode: the " + name + " is on a lead: someone looks after it";
		}
		if (entity instanceof AbstractVillager) {
			return "careful mode: villagers and traders are never attacked";
		}
		if (entity instanceof net.minecraft.world.entity.animal.golem.AbstractGolem && !(entity instanceof net.minecraft.world.entity.monster.Shulker)) {
			return "careful mode: golems guard villages and bases; never attacked";
		}
		return null;
	}
}
