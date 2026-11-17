package dev.timstewart.piagent.client.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Positions whose shown state is the client's prediction, not yet confirmed by the server (by packed position): once
 * the server answers, the position leaves this map and shows what the server has there.
 */
@Mixin(BlockStatePredictionHandler.class)
public interface BlockStatePredictionAccessor {
	@Accessor("serverVerifiedStates")
	Long2ObjectOpenHashMap<?> piagent$unconfirmed();
}
