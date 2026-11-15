package dev.timstewart.piagent.clientgametest;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Where the server finds structures of one tag while a scenario says so (see StructureStandInMixin); none otherwise. */
public final class StructureStandIn {
	private static volatile TagKey<Structure> tag;
	private static volatile BlockPos at;

	private StructureStandIn() {
	}

	static void set(TagKey<Structure> tag, BlockPos at) {
		StructureStandIn.at = at;
		StructureStandIn.tag = tag;
	}

	static void clear() {
		tag = null;
		at = null;
	}

	public static BlockPos at(TagKey<Structure> asked) {
		TagKey<Structure> current = tag;
		return current != null && current.equals(asked) ? at : null;
	}
}
