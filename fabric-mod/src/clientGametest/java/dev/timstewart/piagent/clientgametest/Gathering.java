package dev.timstewart.piagent.clientgametest;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Digging and felling trees without leaving a mess: drops picked up, whole trees taken, scaffolding removed. */
final class Gathering {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Gathering() {
	}

	/** Talking and looking things up while walking: answered at once, and the walk carries on. */
	static void chatMidAction(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos far = s.area.offset(30, 0, 0);
		var walk = s.api.actLater("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}", far.getX(), far.getY(), far.getZ());
		s.ctx.waitTicks(10);
		Check.that(s.api.act("{\"type\":\"chat\",\"message\":\"on my way\"}").ok(), "chat while walking");
		Check.that(s.api.act("{\"type\":\"find_block\",\"block\":\"minecraft:grass_block\",\"radius\":8}").ok(), "find_block while walking");
		Api.Response walked = s.api.await(walk);
		Check.that(walked.ok(), "the walk did not carry on: %s", walked.json());
	}

	/** go_to_player for a player out of sight: walks to where they were last seen and says so. */
	static void goToLastSeen(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		double bx = s.area.getX() + 12.5;
		double bz = s.area.getZ() + 0.5;
		s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", bx, GROUND, bz));
		s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
		s.ctx.waitTicks(5);
		// far beyond what the client loads
		s.server.runOnServer(srv -> srv.getPlayerList().getPlayerByName("Buddy").teleportTo(srv.overworld(), bx + 400, GROUND, bz, java.util.Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.level.players().stream().noneMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
		Api.Response went = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Buddy\",\"timeoutMs\":30000}");
		Check.that(!went.ok() && went.message().contains("went to where they were last seen"), "go to a player out of sight: %s", went.json());
		double distance = s.ctx.computeOnClient(mc -> Math.hypot(mc.player.getX() - bx, mc.player.getZ() - bz));
		Check.that(distance <= 3.5, "ended %.1f blocks from where Buddy was last seen", distance);
		Api.Response nobody = s.api.act("{\"type\":\"go_to_player\",\"username\":\"Nobody\"}");
		Check.that(!nobody.ok() && nobody.message().contains("has not been seen"), "go to a player never seen: %s", nobody.json());
	}

	/** dig_block picks up what the block dropped (unless told not to). */
	static void digPicksUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		BlockPos block = s.area.offset(3, 1, 1);
		s.setBlocks(Blocks.DIRT, block);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", block.getX(), block.getY(), block.getZ());
		Check.that(dug.ok() && dug.data().has("pickedUp") && dug.data().get("pickedUp").getAsBoolean(), "dig and pick up: %s", dug.json());
		Check.equal("dirt carried after digging", s.serverCount(Items.DIRT), 1);
		Check.equal("dirt items left lying", itemsNear(s, block, 6, Items.DIRT), 0);

		BlockPos other = s.area.offset(-3, 1, 0);
		s.setBlocks(Blocks.DIRT, other);
		Api.Response left = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"pickup\":false}", other.getX(), other.getY(), other.getZ());
		Check.that(left.ok() && !left.data().has("pickedUp"), "dig without picking up: %s", left.json());
	}

	/** One request for one log takes the whole oak (no floating top), picks the logs up and plants a sapling there. */
	static void fellOak(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.OAK_SAPLING, 2));
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, 2);
			tree(s, base, Blocks.OAK_LOG, Blocks.OAK_LEAVES, 5);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:oak_log\",\"count\":1,\"radius\":16,\"timeoutMs\":120000}");
			Check.that(collected.ok() && collected.data().get("trees").getAsInt() == 1, "fell the oak: %s", collected.json());
			Check.equal("oak logs left standing", logsLeft(s, base, 5, Blocks.OAK_LOG), 0);
			Check.equal("oak logs carried", s.serverCount(Items.OAK_LOG), 5);
			Check.equal("oak logs left lying", itemsNear(s, base, 12, Items.OAK_LOG), 0);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(base).is(Blocks.OAK_SAPLING)), "no sapling planted where the oak stood: %s", collected.json());
		});
	}

	/** A birch too tall to reach from the ground: pillar up the trunk's spot with dirt, then take the pillar down. */
	static void fellTallBirch(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 16));
		withoutRandomTicks(s, () -> {
			BlockPos base = s.area.offset(4, 0, -2);
			int height = 11;
			tree(s, base, Blocks.BIRCH_LOG, Blocks.BIRCH_LEAVES, height);
			Api.Response collected = s.api.act("{\"type\":\"collect_block\",\"block\":\"minecraft:birch_log\",\"count\":2,\"radius\":16,\"timeoutMs\":180000}");
			Check.that(collected.ok() && !collected.data().has("leftOutOfReach"), "fell the tall birch: %s", collected.json());
			Check.equal("birch logs left standing", logsLeft(s, base, height, Blocks.BIRCH_LOG), 0);
			Check.equal("birch logs carried", s.serverCount(Items.BIRCH_LOG), height);
			int scaffold = s.server.computeOnServer(srv -> {
				int found = 0;
				for (int dy = 0; dy <= height; dy++) {
					if (srv.overworld().getBlockState(base.above(dy)).is(Blocks.DIRT)) {
						found++;
					}
				}
				return found;
			});
			Check.equal("pillar blocks left in the trunk's spot", scaffold, 0);
			Check.equal("dirt carried afterwards (the pillar came back)", s.serverCount(Items.DIRT), 16);
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
		});
	}

	/** A tree of fixed shape: a trunk and a canopy of natural (decaying, not player-placed) leaves. */
	static void tree(PiAgentClientGameTests.Scenarios s, BlockPos base, Block log, Block leaves, int height) {
		int top = base.getY() + height - 1;
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			BlockState leaf = leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 1);
			for (int y = base.getY(); y <= top; y++) {
				level.setBlockAndUpdate(new BlockPos(base.getX(), y, base.getZ()), log.defaultBlockState());
			}
			for (int y = top - 2; y <= top + 1; y++) {
				int r = y >= top ? 1 : 2;
				for (int dx = -r; dx <= r; dx++) {
					for (int dz = -r; dz <= r; dz++) {
						boolean corner = Math.abs(dx) == r && Math.abs(dz) == r;
						BlockPos pos = new BlockPos(base.getX() + dx, y, base.getZ() + dz);
						if ((corner && (r == 2 || y == top + 1)) || !level.getBlockState(pos).isAir()) {
							continue;
						}
						level.setBlockAndUpdate(pos, leaf);
					}
				}
			}
		});
		s.waitForBlock(base, log);
		s.waitForBlock(new BlockPos(base.getX(), top, base.getZ()), log);
		s.waitForBlock(new BlockPos(base.getX(), top + 1, base.getZ()), leaves);
	}

	/** No leaf decay or sapling growth while a test runs. */
	private static void withoutRandomTicks(PiAgentClientGameTests.Scenarios s, Runnable body) {
		s.command("gamerule random_tick_speed 0");
		try {
			body.run();
		} finally {
			s.command("gamerule random_tick_speed 3");
		}
	}

	private static int logsLeft(PiAgentClientGameTests.Scenarios s, BlockPos base, int height, Block log) {
		return s.server.computeOnServer(srv -> {
			int left = 0;
			for (int dy = 0; dy < height; dy++) {
				if (srv.overworld().getBlockState(base.above(dy)).is(log)) {
					left++;
				}
			}
			return left;
		});
	}

	static int itemsNear(PiAgentClientGameTests.Scenarios s, BlockPos pos, double radius, Item item) {
		s.ctx.waitTicks(3);
		return s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(radius),
			entity -> entity.isAlive() && entity.getItem().is(item)).stream().mapToInt(entity -> entity.getItem().getCount()).sum());
	}
}
