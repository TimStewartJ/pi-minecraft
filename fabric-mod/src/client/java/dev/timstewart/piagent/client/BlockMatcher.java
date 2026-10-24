package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What find_block and collect_block look for: a block id, a block tag ({@code #minecraft:logs}), the pseudo-tag
 * {@code #minecraft:ores} (every ore, which vanilla has no single tag for), or a comma-separated list of these.
 */
final class BlockMatcher {
	private final Predicate<BlockState> test;
	private final String description;
	private final Block single;

	private BlockMatcher(Predicate<BlockState> test, String description, Block single) {
		this.test = test;
		this.description = description;
		this.single = single;
	}

	/** The matcher, or empty with nothing matched when a name is unknown (the reason in {@link #unknown}). */
	static Optional<BlockMatcher> parse(String spec) {
		List<Predicate<BlockState>> parts = new ArrayList<>();
		Block single = null;
		String[] names = spec.split(",");
		for (String name : names) {
			if (name.startsWith("#")) {
				Identifier id = Identifier.tryParse(name.substring(1));
				if (id == null) {
					return Optional.empty();
				}
				if (id.getPath().equals("ores") && id.getNamespace().equals("minecraft")) {
					parts.add(state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().endsWith("_ore"));
					continue;
				}
				TagKey<Block> tag = TagKey.create(Registries.BLOCK, id);
				if (BuiltInRegistries.BLOCK.get(tag).isEmpty()) {
					return Optional.empty();
				}
				parts.add(state -> state.is(tag));
				continue;
			}
			Optional<Block> block = ActionRunner.resolveBlock(name);
			if (block.isEmpty()) {
				return Optional.empty();
			}
			parts.add(state -> state.is(block.get()));
			if (names.length == 1) {
				single = block.get();
			}
		}
		return Optional.of(new BlockMatcher(state -> parts.stream().anyMatch(part -> part.test(state)), spec, single));
	}

	boolean test(BlockState state) {
		return test.test(state);
	}

	Predicate<BlockState> predicate() {
		return test;
	}

	/** The one block named, or null for a tag or list. */
	Block single() {
		return single;
	}

	@Override
	public String toString() {
		return description;
	}
}
