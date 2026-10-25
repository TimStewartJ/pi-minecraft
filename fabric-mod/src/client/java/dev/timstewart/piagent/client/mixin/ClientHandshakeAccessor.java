package dev.timstewart.piagent.client.mixin;

import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.ServerData;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The server being joined, during login (Minecraft.getCurrentServer() only knows it once in the game). */
@Mixin(ClientHandshakePacketListenerImpl.class)
public interface ClientHandshakeAccessor {
	@Accessor("serverData")
	@Nullable ServerData piAgent$serverData();
}
