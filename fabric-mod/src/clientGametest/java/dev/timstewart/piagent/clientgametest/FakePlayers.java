package dev.timstewart.piagent.clientgametest;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.Set;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;

/**
 * A second player on the test server without a second client (the way Carpet's fake players work): a real
 * {@link ServerPlayer} whose connection writes into an in-memory channel. The test client sees it like any player.
 */
final class FakePlayers {
	private FakePlayers() {
	}

	private static final class FakeConnection extends Connection {
		FakeConnection() {
			super(PacketFlow.SERVERBOUND);
			try {
				Field channel = Connection.class.getDeclaredField("channel");
				channel.setAccessible(true);
				channel.set(this, new EmbeddedChannel());
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException("cannot give the fake player a channel", e);
			}
		}

		@Override
		public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T listener) {
		}

		@Override
		public void setupOutboundProtocol(ProtocolInfo<?> protocol) {
		}

		@Override
		public void setReadOnly() {
		}

		@Override
		public void handleDisconnection() {
		}
	}

	static ServerPlayer spawn(MinecraftServer server, String name, double x, double y, double z) {
		GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
		ServerLevel level = server.overworld();
		ServerPlayer player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
		server.getPlayerList().placeNewPlayer(new FakeConnection(), player, CommonListenerCookie.createInitial(profile, false));
		player.teleportTo(level, x, y, z, Set.of(), 0, 0, true);
		return player;
	}

	static void remove(MinecraftServer server, String name) {
		ServerPlayer player = server.getPlayerList().getPlayerByName(name);
		if (player != null) {
			server.getPlayerList().remove(player);
		}
	}
}
