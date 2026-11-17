package dev.timstewart.piagent.client.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The client's block predictions (a block it broke shows as air before the server has said so). */
@Mixin(ClientLevel.class)
public interface ClientLevelAccessor {
	@Invoker("getBlockStatePredictionHandler")
	BlockStatePredictionHandler piagent$predictions();
}
