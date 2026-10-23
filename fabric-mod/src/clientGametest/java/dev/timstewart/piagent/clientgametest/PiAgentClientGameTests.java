package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.AgentConfig;
import dev.timstewart.piagent.client.AgentHttpServer;
import dev.timstewart.piagent.client.PiAgentClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The pi-agent mod in a real client on a survival dedicated server, driven over its real HTTP API with the real token.
 * One server for all scenarios (fast); each scenario gets its own area of the flat world, runs isolated (a failure is
 * recorded and the next one still runs), and the run fails at the end if any failed. Results go to the log and to
 * {@code build/client-gametest/pi-agent-results.txt}. {@code -Dpiagent.gametest.only=observe,chat-in} picks scenarios.
 */
public final class PiAgentClientGameTests implements FabricClientGameTest {
	static final Logger LOG = LoggerFactory.getLogger("pi-agent-client-gametest");
	private static final int SERVER_PORT = 25591;
	/** Players stand on the superflat grass at this y. */
	static final int GROUND = -60;
	static final String NPC = "PiAgentTester";

	interface Body {
		void run(Scenarios s) throws Exception;
	}

	record Scenario(String name, Body body) {
	}

	static List<Scenario> scenarios() {
		return List.of(
			new Scenario("status", Scenarios::status),
			new Scenario("observe", Scenarios::observe),
			new Scenario("find-block", Scenarios::findBlock),
			new Scenario("chat-in", Scenarios::chatIn),
			new Scenario("chat-out", Scenarios::chatOut),
			new Scenario("path-around-wall", Scenarios::pathAroundWall),
			new Scenario("dig-behind-wall", Scenarios::digBehindWall),
			new Scenario("collect-logs", Scenarios::collectLogs),
			new Scenario("go-to-and-follow-player", Scenarios::goToAndFollowPlayer),
			new Scenario("disconnect", Scenarios::disconnect));
	}

	@Override
	public void runTest(ClientGameTestContext ctx) {
		Set<String> only = Arrays.stream(System.getProperty("piagent.gametest.only", "").split(","))
			.map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
		ctx.restoreDefaultGameOptions();
		ctx.runOnClient(mc -> {
			mc.options.pauseOnLostFocus = false;
			mc.options.renderDistance().set(6);
			mc.options.simulationDistance().set(6);
			mc.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
		});
		AgentHttpServer agent = Check.notNull(PiAgentClient.server(), "the pi-agent API did not start");
		String token;
		try {
			token = AgentConfig.load(FabricLoader.getInstance().getConfigDir().resolve("pi-agent.json")).token();
		} catch (IOException e) {
			throw new AssertionError("could not read the agent config", e);
		}
		List<String> serverChat = new CopyOnWriteArrayList<>();
		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> serverChat.add(sender.getGameProfile().name() + ": " + message.signedContent()));

		Properties props = new Properties();
		props.setProperty("server-port", String.valueOf(SERVER_PORT));
		props.setProperty("gamemode", "survival");
		props.setProperty("difficulty", "peaceful");
		props.setProperty("view-distance", "6");
		props.setProperty("simulation-distance", "6");
		props.setProperty("spawn-protection", "0");
		props.setProperty("max-tick-time", "-1");

		List<String> results = new ArrayList<>();
		List<String> failures = new ArrayList<>();
		long suiteStart = System.nanoTime();
		try (TestDedicatedServerContext server = ctx.worldBuilder().createServer(props);
			TestDedicatedServerConnection ignored = server.connect()) {
			ctx.waitFor(mc -> mc.player != null && mc.level != null && mc.player.onGround(), 1200);
			Scenarios s = new Scenarios(ctx, server, new Api(ctx, agent.port(), token), token, serverChat);
			List<Scenario> selected = scenarios().stream().filter(sc -> only.isEmpty() || only.contains(sc.name())).toList();
			for (int index = 0; index < selected.size(); index++) {
				Scenario scenario = selected.get(index);
				s.area = new BlockPos(100 * (index + 1), GROUND, 0);
				long start = System.nanoTime();
				String outcome;
				try {
					LOG.info("[{}] starting", scenario.name());
					scenario.body().run(s);
					outcome = "PASS";
				} catch (Throwable t) {
					outcome = "FAIL " + t;
					failures.add(scenario.name() + ": " + t);
					LOG.error("[{}] failed", scenario.name(), t);
				} finally {
					s.cleanUp();
				}
				String line = String.format(Locale.ROOT, "%-26s %5.1f s  %s", scenario.name(), (System.nanoTime() - start) / 1e9, outcome);
				results.add(line);
				LOG.info("[{}] {}", scenario.name(), line);
			}
			results.add(String.format(Locale.ROOT, "total %.1f s, %d failed", (System.nanoTime() - suiteStart) / 1e9, failures.size()));
			writeResults(results);
		}
		results.forEach(line -> LOG.info("pi-agent result: {}", line));
		if (!failures.isEmpty()) {
			throw new AssertionError(failures.size() + " scenario(s) failed:\n" + String.join("\n", failures));
		}
	}

	private static void writeResults(List<String> results) {
		try {
			Path file = Path.of("pi-agent-results.txt").toAbsolutePath();
			Files.write(file, results);
		} catch (IOException e) {
			LOG.warn("could not write the results file", e);
		}
	}

	/** Everything the scenarios share; {@link #area} is a fresh spot of the world for the current scenario. */
	static final class Scenarios {
		final ClientGameTestContext ctx;
		final TestDedicatedServerContext server;
		final Api api;
		final String token;
		final List<String> serverChat;
		BlockPos area;

		Scenarios(ClientGameTestContext ctx, TestDedicatedServerContext server, Api api, String token, List<String> serverChat) {
			this.ctx = ctx;
			this.server = server;
			this.api = api;
			this.token = token;
			this.serverChat = serverChat;
		}

		// ---- scenarios ------------------------------------------------------------------------------------------

		static void status(Scenarios s) {
			Check.equal("status without the token", s.api.getWithToken("/status", "wrong").status(), 401);
			Api.Response status = s.api.get("/status");
			Check.equal("status code", status.status(), 200);
			Check.that(status.json().get("spawned").getAsBoolean(), "not spawned: %s", status.json());
			Check.equal("game mode", status.json().get("gameMode").getAsString(), "survival");
			Check.equal("pathfinding", status.json().get("pathfinding").getAsString(), "baritone");
			Check.equal("server-side game mode", s.server.computeOnServer(srv -> npc(srv).gameMode.getGameModeForPlayer()), GameType.SURVIVAL);
		}

		static void observe(Scenarios s) {
			s.goToArea();
			BlockPos gold = s.area.offset(3, 0, 1);
			s.server.runOnServer(srv -> {
				npc(srv).getInventory().add(new ItemStack(Items.OAK_LOG, 5));
				npc(srv).getInventory().add(new ItemStack(Items.BREAD, 3));
				srv.overworld().setBlockAndUpdate(gold, Blocks.GOLD_BLOCK.defaultBlockState());
			});
			s.command("summon minecraft:cow %d %d %d {NoAI:1b,PersistenceRequired:1b}", s.area.getX() - 3, GROUND, s.area.getZ());
			s.waitForBlock(gold, Blocks.GOLD_BLOCK);
			s.ctx.waitFor(mc -> mc.level.getEntitiesOfClass(net.minecraft.world.entity.animal.Animal.class, mc.player.getBoundingBox().inflate(8)).size() == 1, 200);

			Api.Response obs = s.api.post("/observe", "{\"radius\":8,\"maxBlocks\":64,\"maxEntities\":8}");
			Check.equal("observe status", obs.status(), 200);
			JsonObject json = obs.json();
			Check.equal("dimension", json.getAsJsonObject("game").get("dimension").getAsString(), "minecraft:overworld");
			Check.equal("game mode", json.getAsJsonObject("game").get("gameMode").getAsString(), "survival");
			Check.equal("oak logs in inventory", countItem(json.getAsJsonArray("inventory"), "minecraft:oak_log"), 5);
			Check.equal("bread in inventory", countItem(json.getAsJsonArray("inventory"), "minecraft:bread"), 3);
			JsonObject cow = find(json.getAsJsonArray("entities"), e -> e.get("name").getAsString().equals("minecraft:cow"));
			Check.notNull(cow, "no cow among entities: %s", json.getAsJsonArray("entities"));
			Check.equal("cow kind", cow.get("type").getAsString(), "passive");
			Check.that(cow.get("distance").getAsDouble() < 5, "cow distance %s", cow.get("distance"));
			Check.notNull(find(json.getAsJsonArray("nearbyBlocks"), b -> b.get("name").getAsString().equals("minecraft:gold_block") && samePos(b, gold)),
				"gold block not among nearby blocks: %s", json.getAsJsonArray("nearbyBlocks"));
			Check.equal("other players", json.getAsJsonArray("players").size(), 0);
		}

		static void findBlock(Scenarios s) {
			s.goToArea();
			BlockPos near = s.area.offset(4, 0, 0);
			BlockPos middle = s.area.offset(9, 0, 2);
			BlockPos far = s.area.offset(25, 0, -5);
			s.setBlocks(Blocks.DIAMOND_BLOCK, near, middle, far);

			Api.Response two = s.api.act("{\"type\":\"find_block\",\"block\":\"diamond_block\",\"radius\":32,\"count\":2}");
			Check.that(two.ok(), "find_block failed: %s", two.json());
			JsonArray blocks = two.data().getAsJsonArray("blocks");
			Check.equal("blocks found", blocks.size(), 2);
			Check.that(samePos(blocks.get(0).getAsJsonObject(), near), "nearest first: %s", blocks);
			Check.that(samePos(blocks.get(1).getAsJsonObject(), middle), "second nearest: %s", blocks);

			Api.Response inSmallRadius = s.api.act("{\"type\":\"find_block\",\"block\":\"minecraft:diamond_block\",\"radius\":6,\"count\":5}");
			Check.equal("within radius 6", inSmallRadius.data().getAsJsonArray("blocks").size(), 1);

			Api.Response unknown = s.api.act("{\"type\":\"find_block\",\"block\":\"minecraft:not_a_block\"}");
			Check.that(!unknown.ok() && unknown.message().contains("unknown block"), "unknown block answer: %s", unknown.json());
			Check.equal("malformed block id", s.api.act("{\"type\":\"find_block\",\"block\":\"Bad Block!\"}").status(), 400);
		}

		static void chatIn(Scenarios s) {
			long after = s.api.get("/events?after=0&waitMs=0").json().get("last").getAsLong();
			s.command("say hello %s", NPC);
			s.command("tellraw @a {\"text\":\"server notice\"}");
			s.command("msg %s please come here", NPC);
			List<JsonObject> chats = new ArrayList<>();
			for (int i = 0; i < 40 && chats.size() < 3; i++) {
				JsonObject page = s.api.get("/events?after=" + after + "&waitMs=0").json();
				for (JsonElement e : page.getAsJsonArray("events")) {
					if (e.getAsJsonObject().get("type").getAsString().equals("chat")) {
						chats.add(e.getAsJsonObject());
					}
				}
				after = page.get("last").getAsLong();
				s.ctx.waitTicks(5);
			}
			JsonObject say = find(chats, c -> c.get("kind").getAsString().equals("public"));
			Check.notNull(say, "no public chat event: %s", chats);
			Check.equal("say text", say.get("message").getAsString(), "hello " + NPC);
			Check.equal("say sender", say.get("username").getAsString(), "Server");
			JsonObject system = find(chats, c -> c.get("kind").getAsString().equals("system"));
			Check.notNull(system, "no system chat event: %s", chats);
			Check.equal("system text", system.get("message").getAsString(), "server notice");
			JsonObject whisper = find(chats, c -> c.get("kind").getAsString().equals("whisper"));
			Check.notNull(whisper, "no whisper event: %s", chats);
			Check.equal("whisper text", whisper.get("message").getAsString(), "please come here");
		}

		static void chatOut(Scenarios s) {
			s.serverChat.clear();
			Api.Response said = s.api.act("{\"type\":\"chat\",\"message\":\"hello from pi\"}");
			Check.that(said.ok(), "chat failed: %s", said.json());
			s.ctx.waitFor(mc -> s.serverChat.contains(NPC + ": hello from pi"), 100);

			Api.Response command = s.api.act("{\"type\":\"chat\",\"message\":\"/op %s\"}", NPC);
			Check.equal("slash command refused", command.status(), 400);
			Check.that(command.message().contains("slash commands"), "refusal message: %s", command.json());
			Check.equal("section sign refused", s.api.act("{\"type\":\"chat\",\"message\":\"\u00a7cred\"}").status(), 400);
			s.ctx.waitTicks(20);
			Check.equal("messages the server received", s.serverChat, List.of(NPC + ": hello from pi"));
		}

		static void pathAroundWall(Scenarios s) {
			s.goToArea();
			List<BlockPos> wall = s.buildWall(4);
			BlockPos target = s.area.offset(8, 0, 0);
			Api.Response moved = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":40000}",
				target.getX(), target.getY(), target.getZ());
			Check.that(moved.ok(), "move_to failed: %s", moved.json());
			Vec3 at = s.ctx.computeOnClient(mc -> mc.player.position());
			double horizontal = Math.hypot(at.x - (target.getX() + 0.5), at.z - (target.getZ() + 0.5));
			Check.that(horizontal <= 1.8, "ended %.2f blocks from the target", horizontal);
			s.checkWallIntact(wall);
		}

		static void digBehindWall(Scenarios s) {
			s.goToArea();
			List<BlockPos> wall = s.buildWall(4);
			BlockPos target = s.area.offset(8, 0, 1);
			s.setBlocks(Blocks.OAK_PLANKS, target);
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":40000}",
				target.getX(), target.getY(), target.getZ());
			Check.that(dug.ok(), "dig_block failed: %s", dug.json());
			Check.equal("block broken", dug.data().get("block").getAsString(), "minecraft:oak_planks");
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(target).isAir()), "the server still has the planks at %s", target);
			s.checkWallIntact(wall);
		}

		static void collectLogs(Scenarios s) {
			s.goToArea();
			int before = s.server.computeOnServer(srv -> npc(srv).getInventory().countItem(Items.OAK_LOG));
			List<BlockPos> logs = List.of(s.area.offset(5, 0, 2), s.area.offset(6, 0, -3), s.area.offset(9, 0, 1));
			s.setBlocks(Blocks.OAK_LOG, logs.toArray(BlockPos[]::new));
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"oak_log\",\"count\":3,\"radius\":32,\"timeoutMs\":90000}");
			Check.that(collected.ok(), "collect_block failed: %s", collected.json());
			Check.that(collected.data().get("collected").getAsInt() >= 3, "collected: %s", collected.json());
			for (BlockPos log : logs) {
				Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(log).isAir()), "log still at %s", log);
			}
			int after = s.server.computeOnServer(srv -> npc(srv).getInventory().countItem(Items.OAK_LOG));
			Check.that(after >= before + 3, "server-side oak logs %d -> %d", before, after);

			Api.Response none = s.api.act("{\"type\":\"collect_block\",\"block\":\"emerald_ore\",\"radius\":16}");
			Check.that(!none.ok() && none.message().contains("no minecraft:emerald_ore"), "collect without targets: %s", none.json());
		}

		static void goToAndFollowPlayer(Scenarios s) {
			s.goToArea();
			long after = s.api.get("/events?after=0&waitMs=0").json().get("last").getAsLong();
			BlockPos buddyAt = s.area.offset(12, 0, 6);
			s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", buddyAt.getX() + 0.5, GROUND, buddyAt.getZ() + 0.5));
			s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
			s.waitForEvent(after, "player_joined", "Buddy");

			Api.Response missing = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Nobody\"}");
			Check.that(!missing.ok() && missing.message().contains("not visible"), "go_to_player Nobody: %s", missing.json());

			Api.Response went = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Buddy\",\"range\":2,\"timeoutMs\":40000}");
			Check.that(went.ok(), "go_to_player failed: %s", went.json());
			Check.that(went.data().get("distanceToPlayer").getAsDouble() <= 3, "distance after go_to_player: %s", went.json());

			Api.Response follow = s.api.act("{\"type\":\"follow_player\",\"username\":\"Buddy\",\"range\":2}");
			Check.that(follow.ok(), "follow_player failed: %s", follow.json());
			Check.equal("status following", s.api.get("/status").json().get("following").getAsString(), "Buddy");
			BlockPos moved = s.area.offset(26, 0, -8);
			s.server.runOnServer(srv -> srv.getPlayerList().getPlayerByName("Buddy").teleportTo(srv.overworld(), moved.getX() + 0.5, GROUND, moved.getZ() + 0.5, Set.of(), 0, 0, true));
			s.ctx.waitFor(mc -> {
				var buddy = mc.level.players().stream().filter(p -> p.getGameProfile().name().equals("Buddy")).findFirst();
				return buddy.isPresent() && buddy.get().position().distanceTo(Vec3.atBottomCenterOf(moved)) < 0.5 && mc.player.distanceTo(buddy.get()) <= 4;
			}, 800);

			Api.Response cancelled = s.api.act("{\"type\":\"cancel\"}");
			Check.that(cancelled.ok() && cancelled.message().contains("follow_player"), "cancel: %s", cancelled.json());
			JsonObject status = s.api.get("/status").json();
			Check.that(!status.has("following"), "still following after cancel: %s", status);
			Check.equal("navigation after cancel", status.get("navigation").getAsString(), "idle");

			s.server.runOnServer(srv -> FakePlayers.remove(srv, "Buddy"));
			s.waitForEvent(after, "player_left", "Buddy");
		}

		static void disconnect(Scenarios s) {
			Api.Response left = s.api.act("{\"type\":\"disconnect\"}");
			Check.that(left.ok(), "disconnect failed: %s", left.json());
			s.server.waitFor(srv -> srv.getPlayerList().getPlayerByName(NPC) == null, 200);
			s.ctx.waitFor(mc -> mc.getConnection() == null, 200);
			Check.that(!s.api.get("/status").json().get("connected").getAsBoolean(), "status still says connected");

			// the client keeps running after a graceful disconnect: join again (the test harness also expects it)
			String address = "localhost:" + SERVER_PORT;
			s.ctx.runOnClient(mc -> ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address),
				new ServerData("pi-agent test", address, ServerData.Type.OTHER), false, null));
			s.ctx.waitFor(mc -> mc.player != null && mc.level != null && mc.player.onGround(), 1200);
			Check.that(s.api.get("/status").json().get("spawned").getAsBoolean(), "not spawned again after rejoining");
		}

		// ---- helpers --------------------------------------------------------------------------------------------

		static ServerPlayer npc(MinecraftServer server) {
			return Check.notNull(server.getPlayerList().getPlayerByName(NPC), "%s is not on the server", NPC);
		}

		/** Teleports the NPC to this scenario's area and waits until the client has it and the terrain around it. */
		void goToArea() {
			BlockPos to = area;
			server.runOnServer(srv -> npc(srv).teleportTo(srv.overworld(), to.getX() + 0.5, GROUND, to.getZ() + 0.5, Set.of(), 0, 0, true));
			ctx.waitFor(mc -> mc.player.position().distanceToSqr(to.getX() + 0.5, GROUND, to.getZ() + 0.5) < 0.01 && chunksLoaded(mc, to, 3), 600);
			ctx.waitTicks(10);
		}

		private static boolean chunksLoaded(Minecraft mc, BlockPos center, int radius) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					if (!mc.level.hasChunk((center.getX() >> 4) + dx, (center.getZ() >> 4) + dz)) {
						return false;
					}
				}
			}
			return true;
		}

		void setBlocks(Block block, BlockPos... positions) {
			server.runOnServer(srv -> {
				for (BlockPos pos : positions) {
					srv.overworld().setBlockAndUpdate(pos, block.defaultBlockState());
				}
			});
			for (BlockPos pos : positions) {
				waitForBlock(pos, block);
			}
		}

		void waitForBlock(BlockPos pos, Block block) {
			ctx.waitFor(mc -> mc.level.getBlockState(pos).is(block), 200);
		}

		/** A stone wall 3 high and 13 wide across the straight line east of the area, {@code dx} blocks away. */
		List<BlockPos> buildWall(int dx) {
			List<BlockPos> wall = new ArrayList<>();
			for (int dz = -6; dz <= 6; dz++) {
				for (int dy = 0; dy <= 2; dy++) {
					wall.add(area.offset(dx, dy, dz));
				}
			}
			setBlocks(Blocks.STONE, wall.toArray(BlockPos[]::new));
			return wall;
		}

		void checkWallIntact(List<BlockPos> wall) {
			long intact = server.computeOnServer(srv -> wall.stream().filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.STONE)).count());
			Check.equal("wall blocks still in place (pathfinding must not break blocks)", intact, (long)wall.size());
		}

		void command(String format, Object... args) {
			String command = format.formatted(args);
			server.runOnServer(srv -> srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack(), command));
		}

		void waitForEvent(long after, String type, String username) {
			for (int i = 0; i < 40; i++) {
				for (JsonElement e : api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
					JsonObject event = e.getAsJsonObject();
					if (event.get("type").getAsString().equals(type) && username.equals(event.has("username") ? event.get("username").getAsString() : null)) {
						return;
					}
				}
				ctx.waitTicks(5);
			}
			throw new AssertionError("no " + type + " event for " + username);
		}

		/** After every scenario: stop whatever the agent is doing and remove test entities and players. */
		void cleanUp() {
			try {
				if (ctx.computeOnClient(mc -> mc.getConnection() != null)) {
					api.act("{\"type\":\"cancel\"}");
				}
				server.runOnServer(srv -> FakePlayers.remove(srv, "Buddy"));
				command("kill @e[type=!minecraft:player]");
			} catch (Throwable t) {
				LOG.warn("clean-up after a scenario failed", t);
			}
		}

		// ---- JSON helpers -------------------------------------------------------------------------------------

		interface JsonTest {
			boolean test(JsonObject json);
		}

		static JsonObject find(Iterable<?> list, JsonTest test) {
			for (Object item : list) {
				JsonObject json = item instanceof JsonElement e ? e.getAsJsonObject() : (JsonObject)item;
				if (test.test(json)) {
					return json;
				}
			}
			return null;
		}

		static int countItem(JsonArray inventory, String name) {
			int total = 0;
			for (JsonElement e : inventory) {
				if (e.getAsJsonObject().get("name").getAsString().equals(name)) {
					total += e.getAsJsonObject().get("count").getAsInt();
				}
			}
			return total;
		}

		static boolean samePos(JsonObject block, BlockPos pos) {
			JsonObject p = block.getAsJsonObject("position");
			return p.get("x").getAsInt() == pos.getX() && p.get("y").getAsInt() == pos.getY() && p.get("z").getAsInt() == pos.getZ();
		}
	}
}
