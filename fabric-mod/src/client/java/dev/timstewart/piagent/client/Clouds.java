package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.phys.AABB;

/**
 * Lingering clouds (area effect clouds) that hurt what stands in them, told apart as a player tells them: by their
 * particles. One left by a lingering potion shows the potion's colour, and a colour only potions with a harmful effect
 * have marks it; one of dragon's breath (the game makes every such cloud with instant damage) hurts too. A cloud acts
 * on what its flat disc touches: its radius across, measured to the middle of the body, and half a block high.
 */
final class Clouds {
	/** How far past a cloud's edge (blocks, to the body's middle) the body counts as walking into it. */
	static final double NEAR = 0.3;
	/** A spot to stand on is this far (blocks) past a cloud's edge from anywhere in its block, plus the cloud's growth over {@link #GROWTH_TICKS}. */
	private static final double CLEAR = 1.0 + 0.71;
	/** Ticks of growth (a fireball's cloud grows by 4 blocks over 30 s) a spot to stand on keeps ahead of. */
	private static final int GROWTH_TICKS = 200;

	/** A harmful cloud as seen this tick: where, how wide, how fast it grows (blocks a tick, never below 0), and what it does. */
	record Cloud(int id, double x, double y, double z, float radius, double growth, String effects) {
		/** Whether its disc touches a box, with {@code margin} blocks more radius. */
		boolean touches(AABB box, double margin) {
			if (box.minY >= y + AreaEffectCloud.HEIGHT || box.maxY <= y) {
				return false;
			}
			double dx = (box.minX + box.maxX) / 2 - x;
			double dz = (box.minZ + box.maxZ) / 2 - z;
			double reach = radius + margin;
			return dx * dx + dz * dz <= reach * reach;
		}

		/** Whether a body anywhere in this block (as feet or head), with room for the growth to come, would be in it. */
		boolean inCell(BlockPos pos) {
			if (pos.getY() >= y + AreaEffectCloud.HEIGHT || pos.getY() + 1 <= y) {
				return false;
			}
			double dx = pos.getX() + 0.5 - x;
			double dz = pos.getZ() + 0.5 - z;
			double reach = radius + CLEAR + growth * GROWTH_TICKS;
			return dx * dx + dz * dz <= reach * reach;
		}

		String describe() {
			return "a harmful cloud (" + effects + ")";
		}
	}

	private static ClientLevel seenLevel;
	private static long seenTick = Long.MIN_VALUE;
	private static List<Cloud> seen = List.of();
	/** Each cloud's radius when first seen and the tick then, for its growth. */
	private static final Map<Integer, double[]> firstSeen = new HashMap<>();
	private static Object colorsFor;
	/** The colour (RGB) of each potion with a harmful effect, to those effects' names. */
	private static Map<Integer, String> harmfulColors = Map.of();

	private Clouds() {
	}

	/** The harmful clouds in the level this tick. */
	static List<Cloud> harmful(ClientLevel level) {
		long now = level.getGameTime();
		if (level == seenLevel && now == seenTick) {
			return seen;
		}
		if (level != seenLevel) {
			firstSeen.clear();
		}
		seenLevel = level;
		seenTick = now;
		List<Cloud> clouds = new ArrayList<>();
		Set<Integer> ids = new java.util.HashSet<>();
		for (Entity entity : level.entitiesForRendering()) {
			if (!(entity instanceof AreaEffectCloud cloud) || cloud.isRemoved()) {
				continue;
			}
			String effects = effects(level, cloud);
			if (effects == null) {
				continue;
			}
			ids.add(cloud.getId());
			double[] first = firstSeen.computeIfAbsent(cloud.getId(), id -> new double[] {cloud.getRadius(), now});
			double growth = now - first[1] >= 10 ? Math.max(0, (cloud.getRadius() - first[0]) / (now - first[1])) : 0;
			clouds.add(new Cloud(cloud.getId(), cloud.getX(), cloud.getY(), cloud.getZ(), cloud.getRadius(), growth, effects));
		}
		firstSeen.keySet().retainAll(ids);
		seen = List.copyOf(clouds);
		return seen;
	}

	/** The first harmful cloud whose disc touches a box (with {@code margin} blocks more radius), or null. */
	static Cloud touching(ClientLevel level, AABB box, double margin) {
		for (Cloud cloud : harmful(level)) {
			if (cloud.touches(box, margin)) {
				return cloud;
			}
		}
		return null;
	}

	/** Whether a body in this block (feet or head) would be in a harmful cloud, or close enough that it soon would be. */
	static boolean inCell(ClientLevel level, BlockPos pos) {
		for (Cloud cloud : harmful(level)) {
			if (cloud.inCell(pos)) {
				return true;
			}
		}
		return false;
	}

	/** The harmful effects a cloud shows by its particles ("instant damage", "poison"...), or null when it shows none. */
	private static String effects(ClientLevel level, AreaEffectCloud cloud) {
		ParticleOptions particle = cloud.getParticle();
		if (particle.getType() == ParticleTypes.DRAGON_BREATH) {
			return "instant damage";
		}
		if (particle instanceof ColorParticleOption color && color.getType() == ParticleTypes.ENTITY_EFFECT) {
			int rgb = Math.round(color.getRed() * 255) << 16 | Math.round(color.getGreen() * 255) << 8 | Math.round(color.getBlue() * 255);
			return colors(level).get(rgb);
		}
		return null;
	}

	private static Map<Integer, String> colors(ClientLevel level) {
		if (colorsFor != level.registryAccess()) {
			colorsFor = level.registryAccess();
			Map<Integer, Set<String>> names = new HashMap<>();
			level.registryAccess().lookupOrThrow(Registries.POTION).listElements().forEach(potion -> {
				PotionContents contents = new PotionContents(potion);
				for (MobEffectInstance effect : contents.getAllEffects()) {
					if (effect.getEffect().value().getCategory() == MobEffectCategory.HARMFUL) {
						String name = effect.getEffect().unwrapKey().map(key -> key.identifier().getPath().replace('_', ' ')).orElse("harmful effect");
						names.computeIfAbsent(contents.getColor() & 0xFFFFFF, color -> new LinkedHashSet<>()).add(name);
					}
				}
			});
			Map<Integer, String> joined = new HashMap<>();
			names.forEach((color, effects) -> joined.put(color, String.join(", ", effects)));
			harmfulColors = joined;
		}
		return harmfulColors;
	}
}
