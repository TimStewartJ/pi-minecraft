package dev.timstewart.piagent.clientgametest.mixin;

import dev.timstewart.piagent.clientgametest.StructureStandIn;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The test world generates no structures (every scenario gets the same flat ground), so the server finds none. While a
 * scenario has set a stand-in ({@link StructureStandIn}), a search for structures of its tag finds that spot instead;
 * what follows (a thrown item flying towards it) is the game's own.
 */
@Mixin(ServerLevel.class)
abstract class StructureStandInMixin {
	@Inject(method = "findNearestMapStructure", at = @At("HEAD"), cancellable = true)
	private void piAgentTest$standIn(TagKey<Structure> tag, BlockPos pos, int radius, boolean skipKnown, CallbackInfoReturnable<BlockPos> cir) {
		BlockPos standIn = StructureStandIn.at(tag);
		if (standIn != null) {
			cir.setReturnValue(standIn);
		}
	}
}
