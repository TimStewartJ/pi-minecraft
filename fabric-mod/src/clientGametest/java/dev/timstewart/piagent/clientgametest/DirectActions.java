package dev.timstewart.piagent.clientgametest;

import dev.timstewart.piagent.clientgametest.PiAgentClientGameTests.Scenarios;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

final class DirectActions {
	private DirectActions() {
	}

	private static Vec3 feet(Scenarios s) {
		return s.server.computeOnServer(srv -> Scenarios.npc(srv).position());
	}

	// Sample through settling: ending near the starting point does not rule out a detour.
	private static Api.Response check(Scenarios s, String type, BlockPos at, String options, boolean success) {
		Vec3 start = feet(s);
		boolean step = success && type.equals("move_to");
		Vec3 end = step ? Vec3.atBottomCenterOf(at) : start;
		var pending = s.api.actLater("{\"type\":\"%s_direct\",\"position\":%s,\"timeoutMs\":5000%s}", type, Scenarios.posJson(at), options);
		Vec3 outside = null;
		for (int settled = 0; settled < 12;) {
			s.ctx.waitTick();
			Vec3 p = feet(s);
			double slack = step ? 0.45 : 0.04;
			if (p.x < Math.min(start.x, end.x) - slack || p.x > Math.max(start.x, end.x) + slack
				|| p.z < Math.min(start.z, end.z) - slack || p.z > Math.max(start.z, end.z) + slack
				|| p.y < Math.min(start.y, end.y) - 0.04 || p.y > Math.max(start.y, end.y) + slack) {
				outside = p;
			}
			if (pending.isDone()) settled++;
		}
		Api.Response reply = s.api.await(pending);
		Check.that(outside == null, "%s at %s left the requested step/stance (%s to %s) via %s: %s", type, at, start, end, outside, reply.json());
		Check.that(reply.ok() == success && (success || reply.message().contains("direct")), "%s at %s: %s", type, at, reply.json());
		if (step) {
			Check.that(feet(s).distanceTo(end) < 0.30 && s.server.computeOnServer(srv -> Scenarios.npc(srv).onGround()), "did not settle at %s: %s", end, feet(s));
		}
		return reply;
	}

	static void step(Scenarios s) {
		s.goToArea();
		BlockPos a = s.area;
		try {
			s.fill(Blocks.STONE, a.offset(1, 0, -2), a.offset(1, 2, 2));
			check(s, "move_to", a.east(2), ",\"range\":0.5", false);
			check(s, "move_to", a.east(), "", false);
			Api.Response walk = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5}", Scenarios.posJson(a.east(2)));
			s.ctx.waitTicks(8);
			Check.that(walk.ok() && BlockPos.containing(feet(s)).equals(a.east(2)), "ordinary walk around wall: %s", walk.json());

			BlockPos ledge = a.west(3).above(6);
			s.setBlocks(Blocks.STONE, ledge.below(), ledge.east(), ledge.south().below(), ledge.above(2));
			s.standOn(ledge.below());
			check(s, "move_to", ledge.west(), "", false);
			check(s, "move_to", ledge.east().above(), "", false);
			s.setBlocks(Blocks.AIR, ledge.above(2));
			check(s, "move_to", ledge.east().above(), "", true);
			check(s, "move_to", ledge, "", true);
			check(s, "move_to", ledge.south(), "", true);
		} finally {
			s.clearAround(8);
			s.goToArea();
		}
	}

	static void hands(Scenarios s) {
		s.goToArea();
		BlockPos a = s.area;
		try {
			s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
			s.fill(Blocks.STONE, a.offset(1, 0, -2), a.offset(1, 2, 2));
			BlockPos hidden = a.east(3).above();
			s.setBlocks(Blocks.OAK_TRAPDOOR, hidden);
			check(s, "activate_block", hidden, "", false);
			Check.that(!s.server.computeOnServer(srv -> srv.overworld().getBlockState(hidden).getValue(BlockStateProperties.OPEN)), "clicked through wall");
			check(s, "dig_block", hidden, ",\"pickup\":false", false);
			Check.that(!s.serverAir(hidden), "dug through wall");
			s.setBlocks(Blocks.DIRT, a.west(6), a.west(3));
			check(s, "activate_block", a.west(6), "", false);
			check(s, "dig_block", a.west(6), "", false);
			check(s, "dig_block", a.below(), "", false);
			check(s, "dig_block", a.west(3), ",\"pickup\":true", true);
			Check.that(s.serverAir(a.west(3)) && !s.serverAir(a.below()) && !s.serverAir(a.west(6)), "stationary dig changed the wrong spot");

			// Center more than 4 away; a real ray can still reach the thin lower face.
			BlockPos shutter = a.offset(0, 5, 2);
			s.setBlocks(Blocks.OAK_TRAPDOOR, shutter);
			check(s, "activate_block", shutter, ",\"face\":\"up\"", false);
			check(s, "activate_block", shutter, ",\"face\":\"down\"", true);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(shutter).getValue(BlockStateProperties.OPEN)), "shutter did not open");
			// Within the door habit's scan and far enough to count as having passed it, without even moving.
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":true}").ok(), "enable door closing");
			BlockPos nearby = a.offset(-2, 1, -2);
			s.setBlocks(Blocks.OAK_TRAPDOOR, nearby);
			s.ctx.waitTicks(4);
			check(s, "activate_block", nearby, "", true);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(nearby).getValue(BlockStateProperties.OPEN)), "deliberate opening was undone");
			s.giveOnly(new ItemStack(Items.WATER_BUCKET));
			check(s, "activate_block", a.east(), ",\"item\":\"water_bucket\"", false);
			Check.equal("retained bucket", s.serverCount(Items.WATER_BUCKET), 1);
		} finally {
			s.clearAround(8);
			s.goToArea();
		}
	}
}
