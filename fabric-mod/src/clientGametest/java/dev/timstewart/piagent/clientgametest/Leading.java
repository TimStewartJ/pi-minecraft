package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;

/** Walking animals on a lead with move_to: into a fenced pen through its shut gate, two at once, and a lead that breaks. */
final class Leading {
	private static final int GROUND = PiAgentClientGameTests.GROUND;
	private static final int PEN_HALF = 3;

	private Leading() {
	}

	/** A sheep on the lead, a pen 30 blocks off with a shut gate round the far side: one move_to into the pen. */
	static void leadIntoPen(PiAgentClientGameTests.Scenarios s) {
		leadIn(s, List.of(EntityTypes.SHEEP));
	}

	/** The same with a sheep and a cow on two leads. */
	static void leadTwoIntoPen(PiAgentClientGameTests.Scenarios s) {
		leadIn(s, List.of(EntityTypes.SHEEP, EntityTypes.COW));
	}

	private static void leadIn(PiAgentClientGameTests.Scenarios s, List<EntityType<? extends Mob>> kinds) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.LEAD));
		BlockPos c = s.area.offset(30, 0, 0);
		BlockPos gate = pen(s, c);
		List<UUID> animals = new ArrayList<>();
		for (int i = 0; i < kinds.size(); i++) {
			animals.add(leashed(s, kinds.get(i), -2, 2 * i - 1));
		}
		try {
			Api.Response led = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":150000}", PiAgentClientGameTests.Scenarios.posJson(c));
			PiAgentClientGameTests.LOG.info("lead into the pen: {}", led.json());
			for (UUID id : animals) {
				String where = where(s, id);
				PiAgentClientGameTests.LOG.info("animal {} after the walk: {}", id, where);
			}
			boolean open = s.server.computeOnServer(srv -> srv.overworld().getBlockState(gate).getValue(FenceGateBlock.OPEN));
			PiAgentClientGameTests.LOG.info("gate open after the walk: {}", open);
			Check.that(led.ok(), "lead into the pen: %s", led.json());
			for (UUID id : animals) {
				Check.that(s.server.computeOnServer(srv -> inPen(srv, id, c)), "not in the pen: %s; %s", where(s, id), led.json());
				Check.that(s.server.computeOnServer(srv -> heldByNpc(srv, id)), "not on the lead any more: %s", where(s, id));
			}
			Check.that(!open, "the gate was left open: %s", led.json());
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(gate).is(Blocks.OAK_FENCE_GATE)), "the gate is gone");
			Check.equal("fence posts standing", s.server.computeOnServer(srv -> ring(c).stream().filter(pos -> !pos.equals(gate)
				&& srv.overworld().getBlockState(pos).is(Blocks.OAK_FENCE)).count()), (long)ring(c).size() - 1);
			Check.equal("animals reported", led.data().getAsJsonArray("lead").size(), animals.size());
			for (JsonElement e : led.data().getAsJsonArray("lead")) {
				Check.equal("lead state reported", e.getAsJsonObject().get("heldBy").getAsString(), "you");
			}
		} finally {
			s.command("kill @e[type=!minecraft:player]");
			s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - PEN_HALF, GROUND, c.getZ() - PEN_HALF, c.getX() + PEN_HALF, GROUND + 1, c.getZ() + PEN_HALF);
		}
	}

	/**
	 * A sheep on the lead slips it partway (the lead comes off beside it): tied again with the lead carried and the walk
	 * goes on. Then it is taken far off and the lead snaps: the walk stops and says where the sheep is and that it is loose.
	 */
	static void leadBreaks(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.LEAD));
		BlockPos goal = s.area.offset(30, 0, 0);
		UUID sheep = leashed(s, EntityTypes.SHEEP, -2, 0);
		int startX = s.area.getX();
		try {
			CompletableFuture<HttpResponse<String>> walk = s.api.actLater("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":150000}",
				PiAgentClientGameTests.Scenarios.posJson(goal));
			waitForNpcX(s, startX + 8);
			s.server.runOnServer(srv -> ((Leashable)srv.overworld().getEntity(sheep)).removeLeash());
			boolean retied = false;
			for (int i = 0; i < 1200 && !retied && !walk.isDone(); i++) {
				s.ctx.waitTick();
				retied = s.server.computeOnServer(srv -> heldByNpc(srv, sheep));
			}
			Check.that(retied, "the loose sheep beside it was not tied again: %s", where(s, sheep));
			waitForNpcX(s, startX + 16);
			s.server.runOnServer(srv -> srv.overworld().getEntity(sheep).teleportTo(startX + 0.5, GROUND, s.area.getZ() + 40.5));
			Api.Response led = s.api.await(walk);
			PiAgentClientGameTests.LOG.info("lead breaks: {}", led.json());
			Check.that(!led.ok(), "the walk went on without the sheep: %s", led.json());
			JsonObject animal = led.data().getAsJsonArray("lead").get(0).getAsJsonObject();
			Check.equal("lead state reported", animal.get("heldBy").getAsString(), "nothing");
			Check.that(animal.get("distance").getAsDouble() > 20, "where the sheep is: %s", animal);
			Check.that(led.data().get("retied").getAsInt() >= 1, "the re-tie is not reported: %s", led.json());
			Check.that(led.message().contains("sheep"), "the result does not name the sheep: %s", led.json());
		} finally {
			s.command("kill @e[type=!minecraft:player]");
		}
	}

	private static void waitForNpcX(PiAgentClientGameTests.Scenarios s, int x) {
		for (int i = 0; i < 2400 && s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getX()) < x; i++) {
			s.ctx.waitTick();
		}
	}

	/** Spawns a mob {@code dx, dz} from the area and puts it on the NPC's lead; returns its id once the client sees the lead. */
	private static UUID leashed(PiAgentClientGameTests.Scenarios s, EntityType<? extends Mob> type, double dx, double dz) {
		UUID id = s.spawn(type, dx, dz, null);
		int networkId = s.server.computeOnServer(srv -> {
			Mob mob = (Mob)srv.overworld().getEntity(id);
			mob.setLeashedTo(PiAgentClientGameTests.Scenarios.npc(srv), true);
			return mob.getId();
		});
		s.ctx.waitFor(mc -> mc.level.getEntity(networkId) instanceof Leashable leashable && leashable.getLeashHolder() == mc.player, 200);
		return id;
	}

	/** A ring of oak fence {@link #PEN_HALF} out from {@code c} with a shut oak gate in its north side; returns the gate. */
	private static BlockPos pen(PiAgentClientGameTests.Scenarios s, BlockPos c) {
		BlockPos gate = c.offset(0, 0, -PEN_HALF);
		List<BlockPos> ring = ring(c);
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			for (BlockPos pos : ring) {
				level.setBlockAndUpdate(pos, pos.equals(gate)
					? Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.NORTH).setValue(FenceGateBlock.OPEN, false)
					: Blocks.OAK_FENCE.defaultBlockState());
			}
			// each post joined to its neighbours, as a player's placing does
			for (BlockPos pos : ring) {
				level.setBlockAndUpdate(pos, Block.updateFromNeighbourShapes(level.getBlockState(pos), level, pos));
			}
		});
		for (BlockPos pos : ring) {
			s.ctx.waitFor(mc -> !mc.level.getBlockState(pos).isAir(), 200);
		}
		return gate;
	}

	private static List<BlockPos> ring(BlockPos c) {
		List<BlockPos> ring = new ArrayList<>();
		for (int dx = -PEN_HALF; dx <= PEN_HALF; dx++) {
			for (int dz = -PEN_HALF; dz <= PEN_HALF; dz++) {
				if (Math.abs(dx) == PEN_HALF || Math.abs(dz) == PEN_HALF) {
					ring.add(c.offset(dx, 0, dz));
				}
			}
		}
		return ring;
	}

	private static String where(PiAgentClientGameTests.Scenarios s, UUID id) {
		return s.server.computeOnServer(srv -> describe(srv, id));
	}

	private static boolean inPen(MinecraftServer srv, UUID id, BlockPos c) {
		var entity = srv.overworld().getEntity(id);
		return entity != null && Math.abs(entity.getBlockX() - c.getX()) < PEN_HALF && Math.abs(entity.getBlockZ() - c.getZ()) < PEN_HALF;
	}

	private static boolean heldByNpc(MinecraftServer srv, UUID id) {
		return srv.overworld().getEntity(id) instanceof Leashable leashable && leashable.getLeashHolder() == PiAgentClientGameTests.Scenarios.npc(srv);
	}

	private static String describe(MinecraftServer srv, UUID id) {
		var entity = srv.overworld().getEntity(id);
		if (entity == null) {
			return "gone";
		}
		var holder = entity instanceof Leashable leashable ? leashable.getLeashHolder() : null;
		return EntityType.getKey(entity.getType()).getPath() + " at " + entity.blockPosition().toShortString() + ", "
			+ String.format(java.util.Locale.ROOT, "%.1f", entity.distanceTo(PiAgentClientGameTests.Scenarios.npc(srv))) + " from the NPC, lead held by "
			+ (holder == null ? "nothing" : EntityType.getKey(holder.getType()).getPath());
	}
}
