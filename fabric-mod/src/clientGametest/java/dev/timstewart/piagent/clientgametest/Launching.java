package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Things a use sends flying (where they went and came down), and items put into blocks (a frame ring lit eye by eye). */
final class Launching {
	private static final int GROUND = PiAgentClientGameTests.GROUND;
	private static final org.slf4j.Logger LOG = PiAgentClientGameTests.LOG;

	private Launching() {
	}

	/** A snowball thrown east at a spot on the ground: its report says east, about how far, that it vanished on the ground, and no item. */
	static void throwReportsFlight(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.SNOWBALL, 4));
		BlockPos aim = s.area.offset(10, 0, 0);
		Api.Response thrown = s.api.act("{\"type\":\"use_item\",\"item\":\"snowball\",\"lookAt\":{\"x\":%s,\"y\":%d,\"z\":%s}}", aim.getX() + 0.5, GROUND, aim.getZ() + 0.5);
		Check.that(thrown.ok(), "throw the snowball: %s", thrown.json());
		LOG.info("snowball: {}", thrown.json());
		JsonObject flight = only(thrown);
		Check.equal("what flew", flight.get("entity").getAsString(), "minecraft:snowball");
		Check.equal("how it ended", flight.get("ended").getAsString(), "vanished");
		Check.equal("compass", flight.get("compass").getAsString(), "east");
		Check.that(Math.abs(flight.get("bearing").getAsInt() - 90) <= 10, "bearing of a throw due east: %s", flight);
		double distance = flight.get("distance").getAsDouble();
		Check.that(distance >= 6 && distance <= 14, "a throw at a spot 10 blocks away came down %s blocks away: %s", distance, flight);
		Check.equal("what it hit", flight.get("hit").getAsString(), "minecraft:grass_block");
		Check.equal("item left", flight.get("itemLeft").getAsString(), "none");
		Check.that(thrown.message().contains("snowball flew east"), "the message tells the flight: %s", thrown.message());
		Check.equal("snowballs left", s.serverCount(Items.SNOWBALL), 3);

		// an arrow shot at the ground sticks there: it comes to rest where it went in
		s.giveOnly(new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 2));
		BlockPos mark = s.area.offset(0, 0, 12);
		Api.Response shot = s.api.act("{\"type\":\"use_item\",\"item\":\"bow\",\"holdTicks\":22,\"lookAt\":{\"x\":%s,\"y\":%d,\"z\":%s}}", mark.getX() + 0.5, GROUND, mark.getZ() + 0.5);
		LOG.info("arrow: {}", shot.json());
		Check.that(shot.ok(), "shoot the bow: %s", shot.json());
		JsonObject arrow = only(shot);
		Check.equal("what flew", arrow.get("entity").getAsString(), "minecraft:arrow");
		Check.equal("how the arrow ended", arrow.get("ended").getAsString(), "came to rest");
		Check.equal("compass of the arrow", arrow.get("compass").getAsString(), "south");
		double away = arrow.get("distance").getAsDouble();
		Check.that(away >= 8 && away <= 16, "an arrow at a spot 12 blocks away came to rest %s blocks away: %s", away, arrow);
		s.command("kill @e[type=minecraft:arrow]");
	}

	/**
	 * A thrown eye flies towards the structure the game leads it to and comes down as an item or breaks: the report's
	 * bearing is the server's direction to that structure, and an item is reported where the server has it, on the ground
	 * (near the spot the eye goes down into the ground and drops inside it; the server moves the item out). The test
	 * world generates no structures, so the server is given a stand-in spot (StructureStandIn): far off to the
	 * north-west, then a few blocks away.
	 */
	static void eyeReportsFlight(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.ENDER_EYE, 3));
		try {
			StructureStandIn.set(StructureTags.EYE_OF_ENDER_LOCATED, s.area.offset(-260, -30, -150));
			throwEye(s, 10);
			s.command("kill @e[type=minecraft:item]");
			StructureStandIn.set(StructureTags.EYE_OF_ENDER_LOCATED, s.area.offset(6, -3, -5));
			throwEye(s, 25);
		} finally {
			StructureStandIn.clear();
			s.command("kill @e[type=minecraft:item]");
		}
	}

	private static void throwEye(PiAgentClientGameTests.Scenarios s, int tolerance) {
		BlockPos from = s.ctx.computeOnClient(mc -> mc.player.blockPosition());
		BlockPos target = s.server.computeOnServer(srv -> srv.overworld().findNearestMapStructure(StructureTags.EYE_OF_ENDER_LOCATED, from, 100, false));
		Check.that(target != null, "the server finds no structure an eye leads to near %s", from);
		double expected = Math.floorMod(Math.round(Math.toDegrees(Math.atan2(target.getX() - from.getX(), -(target.getZ() - from.getZ())))), 360);
		Api.Response thrown = s.api.act("{\"type\":\"use_item\",\"item\":\"ender_eye\"}");
		LOG.info("eye towards {} (bearing {}): {}", target.toShortString(), expected, thrown.json());
		Check.that(thrown.ok(), "throw the eye: %s", thrown.json());
		JsonObject flight = only(thrown);
		Check.equal("what flew", flight.get("entity").getAsString(), "minecraft:eye_of_ender");
		// near the spot it goes down into the ground: it may stay in view there until it breaks or drops
		String ended = flight.get("ended").getAsString();
		Check.that(ended.equals("vanished") || (tolerance > 10 && ended.equals("came to rest")), "how it ended: %s", flight);
		int bearing = flight.get("bearing").getAsInt();
		double off = Math.abs(((bearing - expected) % 360 + 540) % 360 - 180);
		Check.that(off <= tolerance, "bearing %s, the structure is at %s (bearing %s) from %s: %s", bearing, target, expected, from, flight);
		Check.that(flight.get("distance").getAsDouble() >= 3, "the eye flew only %s blocks: %s", flight.get("distance"), flight);
		s.ctx.waitTicks(20);
		List<ItemEntity> lying = s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(from).inflate(24), e -> e.getItem().is(Items.ENDER_EYE)));
		if (!ended.equals("vanished")) {
			Check.that(!flight.has("itemLeft"), "an item left by something still there: %s", flight);
		} else if (lying.isEmpty()) {
			Check.equal("item left by an eye that broke", flight.get("itemLeft").getAsString(), "none");
		} else {
			JsonObject left = flight.getAsJsonObject("itemLeft");
			Check.that(left != null && left.get("item").getAsString().equals("minecraft:ender_eye"), "the eye lies on the ground but the report says %s", flight);
			String[] at = left.get("at").getAsString().split(" ");
			ItemEntity item = lying.get(0);
			Check.that(Math.hypot(Double.parseDouble(at[0]) - item.getX(), Double.parseDouble(at[2]) - item.getZ()) < 1.5
				&& Math.abs(Double.parseDouble(at[1]) - item.getY()) < 1, "the eye lies at %s, the report says %s", item.position(), left);
		}
		Check.that(thrown.message().contains("eye_of_ender flew"), "the message tells the flight: %s", thrown.message());
	}

	/**
	 * A ring of twelve frames facing in, empty: the view of the blocks shows each one's state (no eye), an eye put into
	 * each with activate_block reports its new state, and the twelfth opens the 3x3 between them.
	 */
	static void frameRingLights(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.ENDER_EYE, 12));
		BlockPos center = s.area.offset(6, 0, 0);
		List<BlockPos> frames = new ArrayList<>();
		List<BlockState> states = new ArrayList<>();
		for (int i = -1; i <= 1; i++) {
			frames.add(center.offset(i, 0, -2));
			states.add(frame(Direction.SOUTH));
			frames.add(center.offset(i, 0, 2));
			states.add(frame(Direction.NORTH));
			frames.add(center.offset(-2, 0, i));
			states.add(frame(Direction.EAST));
			frames.add(center.offset(2, 0, i));
			states.add(frame(Direction.WEST));
		}
		List<BlockPos> inside = new ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				inside.add(center.offset(dx, 0, dz));
			}
		}
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			for (int i = 0; i < frames.size(); i++) {
				level.setBlockAndUpdate(frames.get(i), states.get(i));
			}
			// a pit under the middle, deep enough that a body in it is below where the opening forms
			for (BlockPos pos : inside) {
				for (int dy = 1; dy <= 3; dy++) {
					level.setBlockAndUpdate(pos.below(dy), Blocks.AIR.defaultBlockState());
				}
			}
		});
		frames.forEach(pos -> s.waitForBlock(pos, Blocks.END_PORTAL_FRAME));
		try {
			Api.Response seen = s.api.act("{\"type\":\"view\",\"mode\":\"blocks\",\"from\":%s,\"to\":%s}",
				PiAgentClientGameTests.Scenarios.posJson(center.offset(-2, 0, -2)), PiAgentClientGameTests.Scenarios.posJson(center.offset(2, 0, 2)));
			Check.that(seen.ok() && seen.data().getAsJsonObject("legend").toString().contains("end_portal_frame[eye=false,facing=south]"),
				"the view of the ring shows each frame's state: %s", seen.json());
			Api.Response found = s.api.act("{\"type\":\"find_block\",\"block\":\"end_portal_frame\",\"count\":12,\"radius\":16}");
			Check.that(found.ok() && found.json().toString().split("end_portal_frame", -1).length > 12, "find the twelve frames: %s", found.json());

			for (BlockPos pos : frames) {
				Api.Response put = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"ender_eye\",\"timeoutMs\":40000}", PiAgentClientGameTests.Scenarios.posJson(pos));
				LOG.info("eye into {}: {}", pos.toShortString(), put.message());
				Check.that(put.ok() && put.data().get("state").getAsString().contains("eye=true"), "an eye into the frame at %s: %s", pos.toShortString(), put.json());
				Check.that(put.message().contains("eye=true"), "the message says the frame's new state: %s", put.message());
			}
			Check.equal("eyes left", s.serverCount(Items.ENDER_EYE), 0);
			for (BlockPos pos : inside) {
				s.waitForBlock(pos, Blocks.END_PORTAL);
			}
			Api.Response after = s.api.act("{\"type\":\"view\",\"mode\":\"blocks\",\"from\":%s,\"to\":%s}",
				PiAgentClientGameTests.Scenarios.posJson(center.offset(-2, 0, -2)), PiAgentClientGameTests.Scenarios.posJson(center.offset(2, 0, 2)));
			String legend = after.data().getAsJsonObject("legend").toString();
			Check.that(legend.contains("eye=true") && !legend.contains("eye=false") && legend.contains("end_portal\""), "the view after: %s", legend);
			Check.that(s.server.computeOnServer(srv -> npcDimension(srv)).equals("minecraft:overworld"), "the body went through the opening");

			// walking into the opening as the agent's move_to would: the body goes where it opens to
			Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"stepIn\":true,\"timeoutMs\":30000}", PiAgentClientGameTests.Scenarios.posJson(center.offset(-1, 0, 0)));
			LOG.info("walk into the opening: {}", walked.json());
			for (int i = 0; i < 100 && s.server.computeOnServer(srv -> npcDimension(srv)).equals("minecraft:overworld"); i++) {
				s.ctx.waitTicks(5);
			}
			String went = s.server.computeOnServer(srv -> npcDimension(srv));
			Check.equal("dimension after walking into the opening (" + walked.json() + ")", went, "minecraft:the_end");
		} finally {
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				for (BlockPos pos : inside) {
					for (int dy = 0; dy <= 3; dy++) {
						level.setBlockAndUpdate(pos.below(dy), dy == 0 ? Blocks.AIR.defaultBlockState() : dy == 1 ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.DIRT.defaultBlockState());
					}
				}
				frames.forEach(pos -> level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState()));
			});
			if (!s.server.computeOnServer(srv -> npcDimension(srv)).equals("minecraft:overworld")) {
				s.goToArea();
			}
		}
	}

	/**
	 * move_to with stepIn from the top of a stone block five high: refused where the step is a fall of five onto grass and
	 * where lava lies three below; off the edge into a pool on the ground (in the water, about five below).
	 */
	static void stepIn(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos a = s.area;
		try {
			s.fill(Blocks.STONE, a.offset(-2, 0, -2), a.offset(2, 4, 2));
			s.fill(Blocks.STONE, a.offset(-1, 0, -4), a.offset(1, 2, -2));
			s.setBlocks(Blocks.LAVA, a.offset(0, 2, -3));
			s.setBlocks(Blocks.WATER, a.offset(-4, -1, -1), a.offset(-4, -1, 0), a.offset(-4, -1, 1), a.offset(-3, -1, -1), a.offset(-3, -1, 0), a.offset(-3, -1, 1));
			s.standOn(a.offset(0, 4, 0));
			Api.Response dry = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"stepIn\":true}", PiAgentClientGameTests.Scenarios.posJson(a.offset(3, 5, 0)));
			LOG.info("step off over grass: {}", dry.json());
			Check.that(!dry.ok() && dry.message().contains("a fall of 5 blocks"), "stepping off five above the grass: %s", dry.json());
			Api.Response hot = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"stepIn\":true}", PiAgentClientGameTests.Scenarios.posJson(a.offset(0, 5, -3)));
			LOG.info("step off over lava: {}", hot.json());
			Check.that(!hot.ok() && hot.message().contains("lava"), "stepping off over the lava: %s", hot.json());
			Check.that(s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY()) >= GROUND + 5, "the body left the top though both steps were refused");

			Api.Response wet = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"stepIn\":true,\"timeoutMs\":30000}", PiAgentClientGameTests.Scenarios.posJson(a.offset(-3, 5, 0)));
			LOG.info("step off into the pool: {}", wet.json());
			Check.that(wet.ok() && wet.message().contains("in water") && wet.data().get("dropped").getAsDouble() >= 4, "step off into the pool: %s", wet.json());
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(y < GROUND + 1, "the body is at y %s, not in the pool", y);
		} finally {
			s.clearAround(8);
			s.goToArea();
		}
	}
	/** Powder from a rod by hand, then two eyes from the powder and two pearls: what a run brings back from the Nether turned into eyes. */
	static void craftEyes(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.BLAZE_ROD), new ItemStack(Items.ENDER_PEARL, 2));
		Api.Response powder = s.api.act("{\"type\":\"craft_item\",\"item\":\"blaze_powder\",\"timeoutMs\":30000}");
		Check.that(powder.ok(), "craft blaze powder: %s", powder.json());
		Api.Response eyes = s.api.act("{\"type\":\"craft_item\",\"item\":\"ender_eye\",\"count\":2,\"timeoutMs\":30000}");
		LOG.info("craft eyes: {}", eyes.json());
		Check.that(eyes.ok(), "craft two eyes: %s", eyes.json());
		Check.equal("eyes", s.serverCount(Items.ENDER_EYE), 2);
		Check.equal("pearls left", s.serverCount(Items.ENDER_PEARL), 0);
	}

	private static String npcDimension(net.minecraft.server.MinecraftServer srv) {
		return PiAgentClientGameTests.Scenarios.npc(srv).level().dimension().identifier().toString();
	}

	private static BlockState frame(Direction facing) {
		return Blocks.END_PORTAL_FRAME.defaultBlockState().setValue(EndPortalFrameBlock.FACING, facing).setValue(EndPortalFrameBlock.HAS_EYE, false);
	}

	/** The one thing the use sent flying. */
	private static JsonObject only(Api.Response response) {
		JsonArray flew = response.data().getAsJsonArray("flew");
		Check.that(flew != null && flew.size() == 1, "one thing flew: %s", response.json());
		return flew.get(0).getAsJsonObject();
	}
}
