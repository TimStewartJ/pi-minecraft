package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/** Furnaces, building whole structures in one action, finding blocks by tag, and looking up the game's data. */
final class Building {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Building() {
	}

	/** Three raw iron and a coal in a furnace: three ingots out; dirt does not smelt and comes back. */
	static void smelt(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.RAW_IRON, 3), new ItemStack(Items.COAL, 1), new ItemStack(Items.DIRT, 2));
		BlockPos furnace = s.area.offset(4, 0, 1);
		s.setBlocks(Blocks.FURNACE, furnace);
		Api.Response smelted = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":3,\"timeoutMs\":90000}");
		Check.that(smelted.ok() && smelted.data().get("smelted").getAsInt() == 3, "smelt 3 raw iron: %s", smelted.json());
		Check.equal("iron ingots", s.serverCount(Items.IRON_INGOT), 3);
		Check.equal("raw iron left", s.serverCount(Items.RAW_IRON), 0);
		Check.equal("coal left", s.serverCount(Items.COAL), 0);
		Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "the furnace was left open");

		Api.Response dirt = s.api.act("{\"type\":\"smelt\",\"item\":\"dirt\",\"count\":1,\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", furnace.getX(), furnace.getY(), furnace.getZ());
		Check.that(!dirt.ok() && dirt.message().contains("does not smelt"), "smelting dirt: %s", dirt.json());
		Check.equal("dirt back in the inventory", s.serverCount(Items.DIRT), 2);

		Api.Response none = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_gold\"}");
		Check.that(!none.ok() && none.message().contains("no minecraft:raw_gold"), "smelting what it does not carry: %s", none.json());
	}

	/**
	 * A placed block that does not stay is reported as what became of it (snow-golem 2026-11-16, 2 runs of 2: "the server
	 * did not place the block" for the pumpkin that made the golem): a pumpkin on two snow blocks became a snow golem; a
	 * gravel block put against a wall over a gap fell.
	 */
	static void placeDidNotStay(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.CARVED_PUMPKIN), new ItemStack(Items.GRAVEL));
		BlockPos snow = s.area.offset(3, 0, 0);
		s.setBlocks(Blocks.SNOW_BLOCK, snow, snow.above());
		Api.Response golem = s.place(snow.above(2), "carved_pumpkin");
		Check.that(golem.ok() && golem.message().contains("became a minecraft:snow_golem"), "pumpkin on snow: %s", golem.json());
		s.command("kill @e[type=minecraft:snow_golem]");
		BlockPos wall = s.area.offset(4, 2, 3);
		s.setBlocks(Blocks.STONE, wall.below(2), wall.below(), wall);
		BlockPos gap = wall.west();
		Api.Response fell = s.place(gap, "gravel");
		Check.that(!fell.ok() && fell.message().contains("nothing held it up"), "gravel over a gap: %s", fell.json());
		s.clearAround(6);
		s.giveOnly();
	}

	/** A hut in one action: plank walls with a doorway, a roof, a dirt block in a wall's spot replaced, all from the ground. */
	/**
	 * A room too wide to roof from outside (9 by 9), its floor part of the same build, a doorway in one wall: the middle
	 * of the roof is placed from inside, standing on the new floor, as a player would.
	 */
	static void wideRoofFromInside(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64),
			new ItemStack(Items.COBBLESTONE, 64), new ItemStack(Items.COBBLESTONE, 64), new ItemStack(Items.DIRT, 32));
		BlockPos corner = s.area.offset(3, 0, -4);
		int size = 9;
		s.command("fill %d %d %d %d %d %d minecraft:air", corner.getX(), GROUND, corner.getZ(), corner.getX() + size - 1, GROUND + 6, corner.getZ() + size - 1);
		// as the backend sends a plan of boxes: floor, walls, roof, then the doorway cut in
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":300000,\"blocks\":[");
		java.util.function.BiConsumer<BlockPos, String> add = (pos, block) -> json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"},".formatted(pos.getX(), pos.getY(), pos.getZ(), block));
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				add.accept(corner.offset(x, -1, z), "cobblestone");
			}
		}
		for (int y = 0; y <= 3; y++) {
			for (int x = 0; x < size; x++) {
				for (int z = 0; z < size; z++) {
					if ((x == 0 || x == size - 1 || z == 0 || z == size - 1) && !(x == 0 && z == 4 && y <= 1)) {
						add.accept(corner.offset(x, y, z), "oak_planks");
					}
				}
			}
		}
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				add.accept(corner.offset(x, 4, z), "oak_planks");
			}
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString());
		Check.that(built.ok() && built.data().get("skipped").getAsInt() == 0, "build the wide room: %s", built.json());
		List<BlockPos> roof = new ArrayList<>();
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				roof.add(corner.offset(x, 4, z));
			}
		}
		Check.equal("roof placed", missing(s, roof, Blocks.OAK_PLANKS), List.of());
		s.command("fill %d %d %d %d %d %d minecraft:air", corner.getX(), GROUND, corner.getZ(), corner.getX() + size - 1, GROUND + 6, corner.getZ() + size - 1);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", corner.getX(), GROUND - 1, corner.getZ(), corner.getX() + size - 1, GROUND - 1, corner.getZ() + size - 1);
		s.command("kill @e[type=minecraft:item]");
	}

	/** Out of a hut through its door: the door is shut again behind it; with the closeDoors habit off it is left open. */
	static void closesDoorBehind(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area.offset(4, 0, 0);
		BlockPos door = c.offset(-2, 0, 0);
		for (boolean habit : new boolean[] {true, false}) {
			s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
			s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=lower]", door.getX(), door.getY(), door.getZ());
			s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=upper]", door.getX(), door.getY() + 1, door.getZ());
			s.ctx.waitFor(mc -> mc.level.getBlockState(door).is(Blocks.OAK_DOOR), 100);
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":%s}", habit).ok(), "habit");
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), c.getX() + 0.5, GROUND, c.getZ() + 0.5, java.util.Set.of(), 90, 0, true));
			s.ctx.waitFor(mc -> mc.player.getX() > c.getX() && mc.player.getX() < c.getX() + 1, 100);
			s.ctx.waitTicks(10);
			Api.Response out = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":30000}", c.getX() - 6, GROUND, c.getZ());
			Check.that(out.ok(), "walk out through the door: %s", out.json());
			s.ctx.waitTicks(30);
			boolean open = s.server.computeOnServer(srv -> srv.overworld().getBlockState(door).getValue(net.minecraft.world.level.block.DoorBlock.OPEN));
			Check.that(open != habit, habit ? "the door was left open" : "the door was shut with the habit off");
			s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 2, GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		}
		s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":true}");
		// walking out while building something outside: shut behind it too
		s.giveOnly(new ItemStack(Items.DIRT, 4));
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=lower]", door.getX(), door.getY(), door.getZ());
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=upper]", door.getX(), door.getY() + 1, door.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(door).is(Blocks.OAK_DOOR), 100);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), c.getX() + 0.5, GROUND, c.getZ() + 0.5, java.util.Set.of(), 90, 0, true));
		s.ctx.waitFor(mc -> mc.player.getX() > c.getX() && mc.player.getX() < c.getX() + 1, 100);
		BlockPos outside = c.offset(-9, 0, 0);
		Api.Response built = s.api.act("{\"type\":\"build\",\"timeoutMs\":60000,\"blocks\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"dirt\"}]}", outside.getX(), outside.getY(), outside.getZ());
		Check.that(built.ok(), "build outside: %s", built.json());
		s.ctx.waitTicks(30);
		Check.that(!s.server.computeOnServer(srv -> srv.overworld().getBlockState(door).getValue(net.minecraft.world.level.block.DoorBlock.OPEN)), "the door was left open after building outside");
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 2, GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		s.command("setblock %d %d %d minecraft:air", outside.getX(), outside.getY(), outside.getZ());
	}

	/**
	 * Home through a gate, a stop two blocks past it (at a chest there), and through a door to a spot right behind it
	 * (Dobby's refuge, live 2026-12-23: it stopped nearer to both than it shut them from, so they stood open while it
	 * slept), and out again: at every stop both are shut again, in every one of three rounds.
	 */
	static void closesGateAndDoorBehind(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area.offset(6, 0, 0);
		BlockPos door = c.offset(-2, 0, 0);
		BlockPos gate = c.offset(-6, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		for (int side : new int[] {-1, 1}) {
			s.command("fill %d %d %d %d %d %d minecraft:oak_planks", gate.getX(), GROUND, c.getZ() + side, door.getX() - 1, GROUND + 2, c.getZ() + side);
		}
		s.command("setblock %d %d %d minecraft:oak_fence_gate[facing=west]", gate.getX(), gate.getY(), gate.getZ());
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=lower]", door.getX(), door.getY(), door.getZ());
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=upper]", door.getX(), door.getY() + 1, door.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(door).is(Blocks.OAK_DOOR) && mc.level.getBlockState(gate).is(Blocks.OAK_FENCE_GATE), 100);
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":true}").ok(), "habit");
		BlockPos outside = c.offset(-10, 0, 0);
		BlockPos inside = c.offset(-1, 0, 0);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), outside.getX() + 0.5, GROUND, outside.getZ() + 0.5, java.util.Set.of(), -90, 0, true));
		s.ctx.waitFor(mc -> mc.player.blockPosition().equals(outside), 100);
		List<String> left = new ArrayList<>();
		BlockPos between = gate.offset(2, 0, 0);
		for (int round = 1; round <= 3; round++) {
			for (BlockPos to : new BlockPos[] {between, inside, outside}) {
				String stop = to == between ? "past the gate" : to == inside ? "behind the door" : "outside";
				Api.Response walk = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":0.5,\"timeoutMs\":30000}", to.getX(), GROUND, to.getZ());
				Check.that(walk.ok(), "walk to %s: %s", stop, walk.json());
				s.ctx.waitTicks(40);
				for (BlockPos pos : new BlockPos[] {gate, door}) {
					if (s.server.computeOnServer(srv -> srv.overworld().getBlockState(pos).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN))) {
						left.add("round %d, %s: the %s, %s".formatted(round, stop, pos == gate ? "gate" : "door", s.server.computeOnServer(srv -> srv.overworld().getBlockState(pos).toString())));
					}
				}
			}
		}
		s.command("fill %d %d %d %d %d %d minecraft:air", gate.getX(), GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND - 1, c.getZ() + 2);
		Check.equal("left open", left, List.of());
	}

	/**
	 * Using a barrel that is within reach from the doorway, from inside the room and from outside the gate (Dobby's
	 * refuge, live 2026-12-23: it stopped in the doorway to use the chest, stayed there a minute, and the door and gate
	 * stood open from then on): it goes on through, so both are shut while it stands at the barrel, after a long stay
	 * there, back in the room and outside, in both of two rounds.
	 */
	static void usesBarrelPastDoorway(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area.offset(6, 0, 0);
		BlockPos door = c.offset(-2, 0, 0);
		BlockPos gate = c.offset(-10, 0, 0);
		// four blocks on from both: within reach from the middle of the doorway and of the gateway, not before them
		BlockPos barrel = c.offset(-6, 0, 1);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		for (int side : new int[] {-1, 1}) {
			s.command("fill %d %d %d %d %d %d minecraft:oak_planks", gate.getX(), GROUND, c.getZ() + side, door.getX() - 1, GROUND + 2, c.getZ() + side);
		}
		s.command("setblock %d %d %d minecraft:barrel[facing=north]", barrel.getX(), barrel.getY(), barrel.getZ());
		s.command("setblock %d %d %d minecraft:oak_fence_gate[facing=west]", gate.getX(), gate.getY(), gate.getZ());
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=lower]", door.getX(), door.getY(), door.getZ());
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=upper]", door.getX(), door.getY() + 1, door.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(door).is(Blocks.OAK_DOOR) && mc.level.getBlockState(gate).is(Blocks.OAK_FENCE_GATE), 100);
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":true}").ok(), "habit");
		String walk = "{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":0.5,\"timeoutMs\":30000}";
		String inside = walk.formatted(c.getX() + 1, GROUND, c.getZ());
		String outside = walk.formatted(c.getX() - 14, GROUND, c.getZ());
		String use = "{\"type\":\"container_contents\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":30000}".formatted(barrel.getX(), barrel.getY(), barrel.getZ());
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), c.getX() + 1.5, GROUND, c.getZ() + 0.5, java.util.Set.of(), 90, 0, true));
		s.ctx.waitFor(mc -> mc.player.blockPosition().equals(c.offset(1, 0, 0)), 100);
		List<String> left = new ArrayList<>();
		String[][] steps = {{"at the barrel from inside", use, "40"}, {"a long stay there", null, "660"}, {"back inside", inside, "40"}, {"outside", outside, "40"},
			{"at the barrel from outside", use, "40"}, {"outside again", outside, "40"}, {"home", inside, "40"}};
		for (int round = 1; round <= 2; round++) {
			for (String[] step : steps) {
				if (step[1] != null) {
					Api.Response did = s.api.act("%s", step[1]);
					Check.that(did.ok(), "%s: %s", step[0], did.json());
				}
				s.ctx.waitTicks(Integer.parseInt(step[2]));
				for (BlockPos pos : new BlockPos[] {gate, door}) {
					if (s.server.computeOnServer(srv -> srv.overworld().getBlockState(pos).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN))) {
						left.add("round %d, %s: the %s (feet %s)".formatted(round, step[0], pos == gate ? "gate" : "door", s.ctx.computeOnClient(mc -> mc.player.position().subtract(c.getX(), GROUND, c.getZ()).toString())));
					}
				}
			}
		}
		s.command("fill %d %d %d %d %d %d minecraft:air", gate.getX(), GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND - 1, c.getZ() + 2);
		Check.equal("left open", left, List.of());
	}

	/**
	 * A walk to a spot in a shut room that something fills (Dobby's bed, live 2026-12-24: from its crafting table outside
	 * the bedroom it stayed where it was, the shut door counted as a wall): it goes in through the door and stops beside
	 * the spot, the door shut behind it. A shut iron door does not open by hand: there it stops outside.
	 */
	static void walksNearThroughDoor(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area.offset(6, 0, 0);
		BlockPos door = c.offset(-2, 0, 0);
		// from this near: from further off the path finder's own unfinished path already leads in
		BlockPos outside = c.offset(-4, 0, 0);
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":true}").ok(), "habit");
		try {
			for (String kind : new String[] {"oak_door", "iron_door"}) {
				s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
				s.command("setblock %d %d %d minecraft:hay_block", c.getX(), c.getY(), c.getZ());
				s.command("setblock %d %d %d minecraft:%s[facing=west,half=lower]", door.getX(), door.getY(), door.getZ(), kind);
				s.command("setblock %d %d %d minecraft:%s[facing=west,half=upper]", door.getX(), door.getY() + 1, door.getZ(), kind);
				s.ctx.waitFor(mc -> mc.level.getBlockState(door.above()).is(kind.equals("oak_door") ? Blocks.OAK_DOOR : Blocks.IRON_DOOR) && mc.level.getBlockState(c).is(Blocks.HAY_BLOCK), 100);
				s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), outside.getX() + 0.5, GROUND, outside.getZ() + 0.5, java.util.Set.of(), -90, 0, true));
				s.ctx.waitFor(mc -> mc.player.blockPosition().equals(outside), 100);
				Api.Response walk = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":0.5,\"timeoutMs\":30000}", c.getX(), GROUND, c.getZ());
				PiAgentClientGameTests.LOG.info("walk to the filled spot behind the {}: {}", kind, walk.json());
				s.ctx.waitTicks(40);
				net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
				Check.that(!walk.ok() && walk.message().contains("hay_block at ") && walk.message().contains("fills it"), "%s: does not say what fills the spot: %s", kind, walk.json());
				Check.that(walk.message().contains("went as near the goal as walking gets"), "%s: does not say it went as near as it could: %s", kind, walk.json());
				if (kind.equals("oak_door")) {
					Check.that(at.distanceTo(net.minecraft.world.phys.Vec3.atBottomCenterOf(c)) < 1.6, "not beside the spot (server): %s; %s", at, walk.json());
				} else {
					Check.that(at.x < door.getX(), "through an iron door (server): %s", at);
				}
				Check.that(!s.server.computeOnServer(srv -> srv.overworld().getBlockState(door).getValue(net.minecraft.world.level.block.DoorBlock.OPEN)), "the %s stands open", kind);
			}
		} finally {
			s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 2, GROUND, c.getZ() - 2, c.getX() + 2, GROUND + 3, c.getZ() + 2);
			s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 2, GROUND - 1, c.getZ() - 2, c.getX() + 2, GROUND - 1, c.getZ() + 2);
		}
	}

	/**
	 * Smelting at a furnace within reach from just past a gate (Dobby's refuge, live 2026-12-23: the gate stood open for
	 * the 160 s that 16 potatoes took, since a door is not shut with a screen open): the gate is shut before the furnace
	 * is opened, so it is shut for as long as the smelting takes.
	 */
	static void smeltsPastGate(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.RAW_IRON, 2), new ItemStack(Items.COAL, 1));
		BlockPos gate = s.area.offset(0, 0, 0);
		BlockPos furnace = gate.offset(4, 0, 1);
		for (int side : new int[] {-1, 1}) {
			s.command("fill %d %d %d %d %d %d minecraft:oak_planks", gate.getX(), GROUND, gate.getZ() + side, gate.getX() + 6, GROUND + 2, gate.getZ() + side);
		}
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks", gate.getX() + 6, GROUND, gate.getZ(), gate.getX() + 6, GROUND + 2, gate.getZ());
		s.command("setblock %d %d %d minecraft:furnace[facing=north]", furnace.getX(), furnace.getY(), furnace.getZ());
		s.command("setblock %d %d %d minecraft:oak_fence_gate[facing=west]", gate.getX(), gate.getY(), gate.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(gate).is(Blocks.OAK_FENCE_GATE) && mc.level.getBlockState(furnace).is(Blocks.FURNACE), 100);
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"closeDoors\":true}").ok(), "habit");
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), gate.getX() - 7.5, GROUND, gate.getZ() + 0.5, java.util.Set.of(), -90, 0, true));
		s.ctx.waitFor(mc -> mc.player.blockPosition().equals(gate.offset(-8, 0, 0)), 100);
		java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater(
			"{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":2,\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}", furnace.getX(), furnace.getY(), furnace.getZ());
		int screen = 0;
		int open = 0;
		double from = 0;
		while (!pending.isDone()) {
			s.ctx.waitTick();
			if (s.ctx.computeOnClient(mc -> mc.player.containerMenu != mc.player.inventoryMenu)) {
				screen++;
				from = s.ctx.computeOnClient(mc -> mc.player.position().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(gate)));
				if (s.server.computeOnServer(srv -> srv.overworld().getBlockState(gate).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN))) {
					open++;
				}
			}
		}
		Api.Response smelted = s.api.await(pending);
		s.command("fill %d %d %d %d %d %d minecraft:air", gate.getX(), GROUND, gate.getZ() - 1, gate.getX() + 6, GROUND + 2, gate.getZ() + 1);
		Check.that(smelted.ok() && smelted.data().get("smelted").getAsInt() == 2, "smelt past the gate: %s", smelted.json());
		Check.that(screen > 300, "the furnace was open only %d ticks", screen);
		Check.that(open == 0, "the gate stood open for %d of the %d ticks the furnace was open (%.2f blocks from it)", open, screen, from);
	}

	/**
	 * A closed plank room (7 by 7, a doorway in the west wall), the bot outside: clearing a strip of its ceiling with
	 * build, and one more ceiling block with dig_block, from inside standing on the floor, reaching up.
	 */
	static void clearCeilingFromInside(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_AXE));
		BlockPos c = s.area.offset(6, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND + 4, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ(), c.getX() - 3, GROUND + 1, c.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(0, 4, 0)).is(Blocks.OAK_PLANKS), 100);
		List<BlockPos> strip = List.of(c.offset(-1, 4, 0), c.offset(0, 4, 0), c.offset(1, 4, 0));
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[");
		for (BlockPos pos : strip) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"air\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response cleared = s.api.act(json.toString());
		Check.that(cleared.ok() && cleared.data().get("skipped").getAsInt() == 0, "clear the ceiling strip: %s", cleared.json());
		BlockPos one = c.offset(0, 4, 2);
		Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":40000}", one.getX(), one.getY(), one.getZ());
		Check.that(dug.ok(), "dig a ceiling block: %s", dug.json());
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ() - 3, c.getX() + 3, GROUND + 4, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND - 1, c.getZ() + 3);
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * A second storey on a house: plank walls and a plank roof on top of a 7 by 7 house with a stair-rimmed roof. Every
	 * block goes on, without wasting time on spots up on the old roof that walking cannot get to.
	 */
	static void storeyOnHouse(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.DIRT, 64));
		BlockPos c = s.area.offset(7, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND + 3, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", c.getX() - 4, GROUND + 4, c.getZ() - 4, c.getX() + 4, GROUND + 4, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_stairs[facing=east]", c.getX() - 4, GROUND + 4, c.getZ() - 4, c.getX() - 4, GROUND + 4, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_stairs[facing=west]", c.getX() + 4, GROUND + 4, c.getZ() - 4, c.getX() + 4, GROUND + 4, c.getZ() + 4);
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(4, 4, 0)).is(Blocks.SPRUCE_STAIRS), 100);
		List<BlockPos> wanted = new ArrayList<>();
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":300000,\"blocks\":[");
		for (int y = 5; y <= 8; y++) {
			for (int x = -3; x <= 3; x++) {
				for (int z = -3; z <= 3; z++) {
					if (y == 8 || x == -3 || x == 3 || z == -3 || z == 3) {
						BlockPos pos = c.offset(x, y, z);
						wanted.add(pos);
						json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"oak_planks\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
					}
				}
			}
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		long started = System.nanoTime();
		Api.Response built = s.api.act(json.toString());
		double seconds = (System.nanoTime() - started) / 1e9;
		PiAgentClientGameTests.LOG.info("storey-on-house: {} blocks in {} s: {}", wanted.size(), Math.round(seconds), built.message());
		Check.that(built.ok() && built.data().get("skipped").getAsInt() == 0, "build the storey: %s", built.json());
		Check.equal("storey placed", missing(s, wanted, Blocks.OAK_PLANKS), List.of());
		s.ctx.waitTicks(40);
		long dirt = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-7, 0, -7), c.offset(7, 12, 7)).filter(p -> srv.overworld().getBlockState(p).is(Blocks.DIRT)).count());
		Check.equal("scaffold dirt left standing", dirt, 0L);
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(y < GROUND + 0.5, "left up high: y %.1f", y);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 5, GROUND, c.getZ() - 5, c.getX() + 5, GROUND + 10, c.getZ() + 5);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 5, GROUND - 1, c.getZ() - 5, c.getX() + 5, GROUND - 1, c.getZ() + 5);
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * Taking the roof off a house (as for a storey on top): a 7 by 7 house with a plank roof rimmed by stairs and capped
	 * with slabs, a plan of air over the roof for the stairs and slabs only, broken by hand. Every one goes, the planks
	 * and walls stay, the climbing blocks are taken away, and it takes no longer than a player working across the roof.
	 */
	static void roofOffHouse(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 32), new ItemStack(Items.OAK_PLANKS, 64));
		BlockPos c = s.area.offset(9, 0, 0);
		int x0 = c.getX() - 3, x1 = c.getX() + 3, z0 = c.getZ() - 3, z1 = c.getZ() + 3;
		s.command("fill %d %d %d %d %d %d minecraft:cobblestone", x0, GROUND - 1, z0, x1, GROUND - 1, z1);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks outline", x0, GROUND, z0, x1, GROUND + 3, z1);
		s.command("fill %d %d %d %d %d %d minecraft:air", x0 + 1, GROUND, z0 + 1, x1 - 1, GROUND + 3, z1 - 1);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_planks", x0 - 1, GROUND + 4, z0 - 1, x1 + 1, GROUND + 4, z1 + 1);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_stairs[facing=east]", x0 - 1, GROUND + 4, z0 - 1, x0 - 1, GROUND + 4, z1 + 1);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_stairs[facing=west]", x1 + 1, GROUND + 4, z0 - 1, x1 + 1, GROUND + 4, z1 + 1);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_stairs[facing=south]", x0, GROUND + 4, z0 - 1, x1, GROUND + 4, z0 - 1);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_stairs[facing=north]", x0, GROUND + 4, z1 + 1, x1, GROUND + 4, z1 + 1);
		s.command("fill %d %d %d %d %d %d minecraft:spruce_slab[type=bottom]", x0, GROUND + 5, z0, x1, GROUND + 5, z1);
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=lower,hinge=left]", x0, GROUND, c.getZ());
		s.command("setblock %d %d %d minecraft:oak_door[facing=west,half=upper,hinge=left]", x0, GROUND + 1, c.getZ());
		s.waitForBlock(c.offset(0, 5, 0), Blocks.SPRUCE_SLAB);
		List<BlockPos> roof = new ArrayList<>();
		List<BlockPos> planks = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(c.offset(-4, 4, -4), c.offset(4, 5, 4))) {
			boolean rim = Math.abs(pos.getX() - c.getX()) == 4 || Math.abs(pos.getZ() - c.getZ()) == 4;
			if (pos.getY() == GROUND + 5 ? !rim : rim) {
				roof.add(pos.immutable());
			} else if (pos.getY() == GROUND + 4) {
				planks.add(pos.immutable());
			}
		}
		String parts = "[{\"from\":{\"x\":%d,\"y\":%d,\"z\":%d},\"to\":{\"x\":%d,\"y\":%d,\"z\":%d},\"block\":\"air\",\"only\":\"spruce_stairs,spruce_slab\"}]"
			.formatted(x0 - 1, GROUND + 4, z0 - 1, x1 + 1, GROUND + 5, z1 + 1);
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":%s,\"limit\":128,\"timeoutMs\":300000}", parts);
		long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
		PiAgentClientGameTests.LOG.info("roof-off-house: {} roof blocks in {} ticks ({} s of game time): {}", roof.size(), ticks, ticks / 20, built.message());
		Check.that(built.ok() && built.data().get("removed").getAsInt() == roof.size(), "take the roof off: %s", built.json());
		Check.equal("roof blocks left", missing(s, roof, Blocks.AIR), List.of());
		Check.equal("roof planks broken", missing(s, planks, Blocks.SPRUCE_PLANKS), List.of());
		List<BlockPos> walls = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(x0, GROUND, z0, x1, GROUND + 3, z1)) {
			boolean wall = pos.getX() == x0 || pos.getX() == x1 || pos.getZ() == z0 || pos.getZ() == z1;
			if (wall && !(pos.getX() == x0 && pos.getZ() == c.getZ() && pos.getY() <= GROUND + 1)) {
				walls.add(pos.immutable());
			}
		}
		Check.equal("walls broken on the way", missing(s, walls, Blocks.OAK_PLANKS), List.of());
		Check.that(!built.message().contains("outside the plan:"), "dug through blocks outside the plan: %s", built.message());
		// breaking them by hand takes about 68 ticks each: the rest (getting up there, moving about, picking up) stays a small part
		Check.that(ticks <= roof.size() * 70 * 3 / 2, "took %d ticks for %d blocks (more than 1.5 times breaking them by hand)", ticks, roof.size());
		Check.that(s.serverCount(Items.SPRUCE_SLAB) + s.serverCount(Items.SPRUCE_STAIRS) >= roof.size() - 3, "picked up %d slabs and %d stairs of %d",
			s.serverCount(Items.SPRUCE_SLAB), s.serverCount(Items.SPRUCE_STAIRS), roof.size());
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(y < GROUND + 0.5, "left up high: y %.1f", y);
		s.ctx.waitTicks(40);
		long cobble = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-9, 0, -9), c.offset(9, 12, 9)).filter(p -> srv.overworld().getBlockState(p).is(Blocks.COBBLESTONE)
			&& p.getY() >= GROUND).count());
		Check.equal("climbing blocks left standing", cobble, 0L);
		s.command("fill %d %d %d %d %d %d minecraft:air", x0 - 2, GROUND, z0 - 2, x1 + 2, GROUND + 8, z1 + 2);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", x0 - 2, GROUND - 1, z0 - 2, x1 + 2, GROUND - 1, z1 + 2);
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * The house the bench's add-floor scenario builds (offsets from where the bot starts: cobblestone base, oak plank walls
	 * with log corners from x 6 to 12 and z -3 to 3, a door facing west, windows, a chest, furnace, crafting table, bed and
	 * torches inside; a spruce plank roof one wider all round, rimmed by stairs and capped with slabs).
	 */
	private static void benchHouse(PiAgentClientGameTests.Scenarios s, BlockPos o) {
		int x0 = 6, x1 = 12, z0 = -3, z1 = 3;
		java.util.function.BiConsumer<int[], String> fill = (box, block) -> s.command("fill %d %d %d %d %d %d %s", o.getX() + box[0], GROUND + box[1], o.getZ() + box[2],
			o.getX() + box[3], GROUND + box[4], o.getZ() + box[5], block);
		java.util.function.BiConsumer<int[], String> set = (at, block) -> s.command("setblock %d %d %d %s", o.getX() + at[0], GROUND + at[1], o.getZ() + at[2], block);
		fill.accept(new int[] {x0, -1, z0, x1, -1, z1}, "minecraft:cobblestone");
		fill.accept(new int[] {x0 + 1, -1, z0 + 1, x1 - 1, -1, z1 - 1}, "minecraft:oak_planks");
		fill.accept(new int[] {x0, 0, z0, x1, 0, z1}, "minecraft:cobblestone outline");
		fill.accept(new int[] {x0 + 1, 0, z0 + 1, x1 - 1, 0, z1 - 1}, "minecraft:air");
		fill.accept(new int[] {x0, 1, z0, x1, 3, z1}, "minecraft:oak_planks outline");
		fill.accept(new int[] {x0 + 1, 1, z0 + 1, x1 - 1, 3, z1 - 1}, "minecraft:air");
		for (int[] corner : new int[][] {{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}}) {
			fill.accept(new int[] {corner[0], 0, corner[1], corner[0], 3, corner[1]}, "minecraft:oak_log");
		}
		fill.accept(new int[] {x0 - 1, 4, z0 - 1, x1 + 1, 4, z1 + 1}, "minecraft:spruce_planks");
		fill.accept(new int[] {x0 - 1, 4, z0 - 1, x0 - 1, 4, z1 + 1}, "minecraft:spruce_stairs[facing=east]");
		fill.accept(new int[] {x1 + 1, 4, z0 - 1, x1 + 1, 4, z1 + 1}, "minecraft:spruce_stairs[facing=west]");
		fill.accept(new int[] {x0, 4, z0 - 1, x1, 4, z0 - 1}, "minecraft:spruce_stairs[facing=south]");
		fill.accept(new int[] {x0, 4, z1 + 1, x1, 4, z1 + 1}, "minecraft:spruce_stairs[facing=north]");
		fill.accept(new int[] {x0, 5, z0, x1, 5, z1}, "minecraft:spruce_slab[type=bottom]");
		set.accept(new int[] {x0, 0, 0}, "minecraft:oak_door[facing=west,half=lower,hinge=left]");
		set.accept(new int[] {x0, 1, 0}, "minecraft:oak_door[facing=west,half=upper,hinge=left]");
		for (int x : new int[] {8, 10}) {
			set.accept(new int[] {x, 2, z0}, "minecraft:glass_pane");
			set.accept(new int[] {x, 2, z1}, "minecraft:glass_pane");
		}
		for (int z : new int[] {-1, 1}) {
			set.accept(new int[] {x1, 2, z}, "minecraft:glass_pane");
		}
		set.accept(new int[] {7, 0, -2}, "minecraft:chest[facing=south]");
		set.accept(new int[] {8, 0, -2}, "minecraft:furnace[facing=south]");
		set.accept(new int[] {9, 0, -2}, "minecraft:crafting_table");
		set.accept(new int[] {11, 0, -1}, "minecraft:red_bed[facing=north,part=foot]");
		set.accept(new int[] {11, 0, -2}, "minecraft:red_bed[facing=north,part=head]");
		set.accept(new int[] {7, 0, 2}, "minecraft:torch");
		set.accept(new int[] {11, 0, 2}, "minecraft:torch");
		s.waitForBlock(o.offset(9, 5, 0), Blocks.SPRUCE_SLAB);
	}

	/**
	 * The bench's add-floor work as one job: the plan an agent made for it (take the stair-rimmed, slab-capped roof off a
	 * house, walls and windows of a second storey on the old roof's planks, a new roof, a ladder inside from the floor up
	 * through a hole in the planks), worked by build job: true calls of 64 spots until it is done. The roof comes off
	 * (the slabs where the new walls go too), the ladder goes in from inside, the bot never falls more than three blocks
	 * and is not hurt, and it takes about as long as the breaking and placing themselves need.
	 */
	static void storeyJobOnHouse(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		benchHouse(s, o);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.COBBLESTONE, 32),
			new ItemStack(Items.OAK_LOG, 16), new ItemStack(Items.SPRUCE_PLANKS, 64), new ItemStack(Items.SPRUCE_STAIRS, 48), new ItemStack(Items.SPRUCE_SLAB, 48),
			new ItemStack(Items.GLASS_PANE, 8), new ItemStack(Items.LADDER, 8), new ItemStack(Items.OAK_STAIRS, 8));
		StringBuilder plan = new StringBuilder("[");
		java.util.function.BiConsumer<int[], String> box = (b, rest) -> plan.append(box(o.offset(b[0], b[1], b[2]), o.offset(b[3], b[4], b[5]), rest)).append(',');
		box.accept(new int[] {5, 4, -4, 13, 5, 4}, "\"block\":\"air\"");
		box.accept(new int[] {6, 4, -3, 12, 4, 3}, "\"block\":\"spruce_planks\"");
		box.accept(new int[] {6, 5, -3, 12, 7, 3}, "\"block\":\"oak_planks\",\"fill\":\"walls\"");
		for (int[] corner : new int[][] {{6, -3}, {12, -3}, {6, 3}, {12, 3}}) {
			box.accept(new int[] {corner[0], 5, corner[1], corner[0], 7, corner[1]}, "\"block\":\"oak_log[axis=y]\"");
		}
		box.accept(new int[] {6, 8, -3, 12, 8, 3}, "\"block\":\"spruce_planks\"");
		box.accept(new int[] {6, 9, -3, 12, 9, 3}, "\"block\":\"spruce_slab[type=bottom]\"");
		box.accept(new int[] {6, 8, -4, 12, 8, -4}, "\"block\":\"spruce_stairs[facing=south,half=bottom]\"");
		box.accept(new int[] {6, 8, 4, 12, 8, 4}, "\"block\":\"spruce_stairs[facing=north,half=bottom]\"");
		box.accept(new int[] {5, 8, -3, 5, 8, 3}, "\"block\":\"spruce_stairs[facing=east,half=bottom]\"");
		box.accept(new int[] {13, 8, -3, 13, 8, 3}, "\"block\":\"spruce_stairs[facing=west,half=bottom]\"");
		box.accept(new int[] {9, 0, 2, 9, 4, 2}, "\"block\":\"ladder[facing=north]\"");
		for (int[] pane : new int[][] {{8, -3}, {10, -3}, {8, 3}, {10, 3}, {6, -1}, {6, 1}, {12, -1}, {12, 1}}) {
			box.accept(new int[] {pane[0], 6, pane[1], pane[0], 6, pane[1]}, "\"block\":\"glass_pane\"");
		}
		box.accept(new int[] {5, 8, -4, 5, 8, -4}, "\"block\":\"spruce_stairs[facing=east,half=bottom]\"");
		box.accept(new int[] {13, 8, -4, 13, 8, -4}, "\"block\":\"spruce_stairs[facing=west,half=bottom]\"");
		box.accept(new int[] {5, 8, 4, 5, 8, 4}, "\"block\":\"spruce_stairs[facing=east,half=bottom]\"");
		box.accept(new int[] {13, 8, 4, 13, 8, 4}, "\"block\":\"spruce_stairs[facing=west,half=bottom]\"");
		plan.setLength(plan.length() - 1);
		plan.append(']');
		long[] ticks = storeyJob(s, o, plan.toString());
		// placing the storey once the old roof is off (233 blocks: walls, windows, a roof rimmed with stairs and capped with
		// slabs) took 7100-7200 ticks while each pillar served one spot or two of the roof's top (pillars of up to 9 planks
		// broken by hand); from a pillar up onto the roof it works across it
		Check.that(ticks[1] <= 6000, "placing took %d ticks", ticks[1]);
		List<BlockPos> ladders = between(o.offset(9, 0, 2), o.offset(9, 4, 2));
		Check.equal("ladders missing", missing(s, ladders, Blocks.LADDER), List.of());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.clearAround(16);
	}

	/**
	 * Works an open-for-a-storey job (a plan of boxes) by build job: true calls of 64 spots until it is done: never a fall
	 * of more than three blocks, not hurt, all done. The game ticks it took, all of it and the calls that only placed.
	 */
	private static long[] storeyJob(PiAgentClientGameTests.Scenarios s, BlockPos o, String plan) {
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"storey\",\"plan\":%s}", plan);
		Check.that(begin.ok(), "begin the job: %s", begin.json());
		long after = s.lastEventSeq();
		double fallen = 0;
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		long started = System.nanoTime();
		long placing = 0;
		Api.Response built = null;
		List<String> calls = new ArrayList<>();
		for (int call = 0; call < 8; call++) {
			long callStart = System.nanoTime();
			long callTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
			java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater("{\"type\":\"build\",\"job\":true,\"limit\":64,\"timeoutMs\":300000}");
			while (!pending.isDone()) {
				fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
				s.ctx.waitTick();
			}
			built = s.api.await(pending);
			long callTicks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - callTick;
			java.util.regex.Matcher removed = java.util.regex.Pattern.compile("^removed (\\d+)").matcher(built.message());
			if (removed.find() && Integer.parseInt(removed.group(1)) <= 1) {
				placing += callTicks;
			}
			BlockPos at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).blockPosition());
			String line = "call %d: %d s, %d ticks, ends at %s: %s".formatted(call + 1, Math.round((System.nanoTime() - callStart) / 1e9), callTicks, at.subtract(o).toShortString(),
				built.message());
			calls.add(line);
			PiAgentClientGameTests.LOG.info("storey-job-on-house {}", line);
			if (built.data().has("progress") && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0) {
				break;
			}
		}
		long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
		PiAgentClientGameTests.LOG.info("storey-job-on-house: {} ticks ({} in the calls that only placed), {} s: {}", ticks, placing, Math.round((System.nanoTime() - started) / 1e9),
			String.join(" | ", calls));
		Check.that(fallen <= 3.5, "fell %.1f blocks: %s", fallen, calls);
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt: %s; %s", hurt, calls);
		Check.that(built != null && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0, "the job is not done: %s", calls);
		return new long[] {ticks, placing};
	}

	/**
	 * The plan another add-floor run made (bench 20261114-125557 add-floor-4: walls four high, the ladder against the east
	 * wall, the old roof's stairs and slabs off) with a stone axe carried, as that agent crafted one: the job gets done
	 * without the time going into putting pillars up and taking them down again.
	 */
	static void storeyJobWithAxe(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		benchHouse(s, o);
		// that agent put planks in the window its ladder goes against
		s.command("setblock %d %d %d minecraft:oak_planks", o.getX() + 12, GROUND + 2, o.getZ() + 1);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.COBBLESTONE, 32),
			new ItemStack(Items.OAK_LOG, 16), new ItemStack(Items.SPRUCE_PLANKS, 64), new ItemStack(Items.SPRUCE_STAIRS, 48), new ItemStack(Items.SPRUCE_SLAB, 54),
			new ItemStack(Items.GLASS_PANE, 8), new ItemStack(Items.LADDER, 8), new ItemStack(Items.OAK_STAIRS, 8), new ItemStack(Items.STONE_AXE));
		StringBuilder plan = new StringBuilder("[");
		java.util.function.BiConsumer<int[], String> box = (b, rest) -> plan.append(box(o.offset(b[0], b[1], b[2]), o.offset(b[3], b[4], b[5]), rest)).append(',');
		box.accept(new int[] {6, 5, -3, 12, 5, 3}, "\"block\":\"air\",\"only\":\"spruce_slab\"");
		box.accept(new int[] {5, 4, -4, 13, 4, -4}, "\"block\":\"air\",\"only\":\"spruce_stairs\"");
		box.accept(new int[] {5, 4, 4, 13, 4, 4}, "\"block\":\"air\",\"only\":\"spruce_stairs\"");
		box.accept(new int[] {5, 4, -3, 5, 4, 3}, "\"block\":\"air\",\"only\":\"spruce_stairs\"");
		box.accept(new int[] {13, 4, -3, 13, 4, 3}, "\"block\":\"air\",\"only\":\"spruce_stairs\"");
		box.accept(new int[] {6, 5, -3, 12, 8, 3}, "\"block\":\"oak_planks\",\"fill\":\"walls\"");
		for (int[] corner : new int[][] {{6, -3}, {12, -3}, {6, 3}, {12, 3}}) {
			box.accept(new int[] {corner[0], 5, corner[1], corner[0], 8, corner[1]}, "\"block\":\"oak_log[axis=y]\"");
		}
		box.accept(new int[] {6, 9, -3, 12, 9, 3}, "\"block\":\"spruce_planks\"");
		box.accept(new int[] {6, 10, -3, 12, 10, 3}, "\"block\":\"spruce_slab[type=bottom]\"");
		box.accept(new int[] {6, 9, -4, 12, 9, -4}, "\"block\":\"spruce_stairs[facing=south,half=bottom]\"");
		box.accept(new int[] {6, 9, 4, 12, 9, 4}, "\"block\":\"spruce_stairs[facing=north,half=bottom]\"");
		box.accept(new int[] {5, 9, -3, 5, 9, 3}, "\"block\":\"spruce_stairs[facing=east,half=bottom]\"");
		box.accept(new int[] {13, 9, -3, 13, 9, 3}, "\"block\":\"spruce_stairs[facing=west,half=bottom]\"");
		box.accept(new int[] {11, 0, 1, 11, 5, 1}, "\"block\":\"ladder[facing=west]\"");
		for (int[] corner : new int[][] {{5, -4, 'e'}, {13, -4, 'w'}, {5, 4, 'e'}, {13, 4, 'w'}}) {
			box.accept(new int[] {corner[0], 9, corner[1], corner[0], 9, corner[1]},
				"\"block\":\"spruce_stairs[facing=%s,half=bottom]\"".formatted(corner[2] == 'e' ? "east" : "west"));
		}
		for (int[] pane : new int[][] {{8, -3}, {10, -3}, {8, 3}, {10, 3}, {6, -1}, {6, 1}, {12, -1}, {12, 1}}) {
			box.accept(new int[] {pane[0], 6, pane[1], pane[0], 6, pane[1]}, "\"block\":\"glass_pane\"");
		}
		plan.setLength(plan.length() - 1);
		plan.append(']');
		long[] ticks = storeyJob(s, o, plan.toString());
		PiAgentClientGameTests.LOG.info("storey-job-with-axe: {} ticks, {} placing", ticks[0], ticks[1]);
		// placing took 8300-8500 ticks with a pillar from the ground for each spot or two of the roof's rim and top
		Check.that(ticks[1] <= 6800, "placing took %d ticks", ticks[1]);
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.clearAround(16);
	}

	/**
	 * The plan of the bench's add-floor run that kept the old roof's rim (bench 20261114-125557 add-floor-1: its slabs
	 * off, walls three high with log corners on the old roof's planks, a roof of planks rimmed with stairs one out and
	 * capped with slabs, a ladder inside from the floor up through the old roof), worked by build job: true calls of 64
	 * spots. The old rim stays as an eave one block wide outside the new walls, five blocks over the ground under the new
	 * rim: in that run the bot was left standing on it, walled off, and spent 182 s of a call placing nothing. Here it
	 * gets the job done without a fall of more than three blocks or being hurt.
	 */
	static void storeyJobKeepingEave(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		benchHouse(s, o);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.COBBLESTONE, 32), new ItemStack(Items.OAK_LOG, 16),
			new ItemStack(Items.SPRUCE_PLANKS, 64), new ItemStack(Items.SPRUCE_STAIRS, 40), new ItemStack(Items.SPRUCE_SLAB, 64), new ItemStack(Items.LADDER, 8),
			new ItemStack(Items.BREAD, 4));
		StringBuilder plan = new StringBuilder("[");
		java.util.function.BiConsumer<int[], String> box = (b, rest) -> plan.append(box(o.offset(b[0], b[1], b[2]), o.offset(b[3], b[4], b[5]), rest)).append(',');
		box.accept(new int[] {6, 5, -3, 12, 5, 3}, "\"block\":\"air\"");
		box.accept(new int[] {6, 5, -3, 12, 7, 3}, "\"block\":\"oak_planks\",\"fill\":\"walls\"");
		for (int[] corner : new int[][] {{6, -3}, {12, -3}, {6, 3}, {12, 3}}) {
			box.accept(new int[] {corner[0], 5, corner[1], corner[0], 7, corner[1]}, "\"block\":\"oak_log[axis=y]\"");
		}
		box.accept(new int[] {6, 8, -3, 12, 8, 3}, "\"block\":\"spruce_planks\"");
		box.accept(new int[] {6, 9, -3, 12, 9, 3}, "\"block\":\"spruce_slab[type=bottom]\"");
		roofRim(o, 8).forEach((pos, block) -> plan.append(box(pos, pos, "\"block\":\"%s\"".formatted(block))).append(','));
		box.accept(new int[] {7, 0, 1, 7, 6, 1}, "\"block\":\"ladder[facing=east]\"");
		plan.setLength(plan.length() - 1);
		plan.append(']');
		long[] ticks = storeyJob(s, o, plan.toString());
		PiAgentClientGameTests.LOG.info("storey-job-keeping-eave: {} ticks, {} placing", ticks[0], ticks[1]);
		PiAgentClientGameTests.LOG.info("storey-job-keeping-eave changes: {}", s.api.act("{\"type\":\"changes\",\"radius\":16,\"job\":\"storey\"}").json());
		List<BlockPos> house = new ArrayList<>();
		for (BlockPos pos : between(o.offset(6, 1, -3), o.offset(12, 3, 3))) {
			int x = pos.getX() - o.getX(), y = pos.getY() - GROUND, z = pos.getZ() - o.getZ();
			boolean wall = x == 6 || x == 12 || z == -3 || z == 3;
			boolean corner = (x == 6 || x == 12) && (z == -3 || z == 3);
			boolean opening = (x == 6 && z == 0 && y == 1) || (y == 2 && ((z == -3 || z == 3) && (x == 8 || x == 10) || x == 12 && (z == -1 || z == 1)));
			if (wall && !corner && !opening) {
				house.add(pos);
			}
		}
		house.addAll(between(o.offset(7, -1, -2), o.offset(11, -1, 2)));
		Check.equal("the house's walls and floor broken", missing(s, house, Blocks.OAK_PLANKS), List.of());
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.clearAround(16);
	}

	/**
	 * The bench house with a second storey's walls ({@code high} blocks of oak planks, log corners) on the old roof's planks
	 * (its slabs gone; its rim of stairs kept as an eave one block wide outside the walls, or gone too) and the spruce planks
	 * of a new roof on top of them. Returns the height (offset from the ground) of the new roof's planks.
	 */
	private static int storeyWalls(PiAgentClientGameTests.Scenarios s, BlockPos o, int high, boolean keepEave) {
		int x0 = 6, x1 = 12, z0 = -3, z1 = 3, top = 4 + high;
		java.util.function.BiConsumer<int[], String> fill = (box, block) -> s.command("fill %d %d %d %d %d %d %s", o.getX() + box[0], GROUND + box[1], o.getZ() + box[2],
			o.getX() + box[3], GROUND + box[4], o.getZ() + box[5], block);
		fill.accept(new int[] {x0, 5, z0, x1, 5, z1}, "minecraft:air");
		if (!keepEave) {
			fill.accept(new int[] {x0 - 1, 4, z0 - 1, x1 + 1, 4, z1 + 1}, "minecraft:air replace minecraft:spruce_stairs");
		}
		fill.accept(new int[] {x0, 5, z0, x1, top, z1}, "minecraft:oak_planks");
		fill.accept(new int[] {x0 + 1, 5, z0 + 1, x1 - 1, top, z1 - 1}, "minecraft:air");
		for (int[] corner : new int[][] {{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}}) {
			fill.accept(new int[] {corner[0], 5, corner[1], corner[0], top, corner[1]}, "minecraft:oak_log");
		}
		fill.accept(new int[] {x0, top + 1, z0, x1, top + 1, z1}, "minecraft:spruce_planks");
		s.waitForBlock(o.offset(9, top + 1, 0), Blocks.SPRUCE_PLANKS);
		return top + 1;
	}

	/** The rim of stairs of a roof at offset height {@code y} round the storey's walls (x 6 to 12, z -3 to 3), one out, stepping up toward the middle. */
	private static Map<BlockPos, String> roofRim(BlockPos o, int y) {
		Map<BlockPos, String> rim = new java.util.LinkedHashMap<>();
		for (int z = -4; z <= 4; z++) {
			rim.put(o.offset(5, y, z), "spruce_stairs[facing=east,half=bottom]");
			rim.put(o.offset(13, y, z), "spruce_stairs[facing=west,half=bottom]");
		}
		for (int x = 6; x <= 12; x++) {
			rim.put(o.offset(x, y, -4), "spruce_stairs[facing=south,half=bottom]");
			rim.put(o.offset(x, y, 4), "spruce_stairs[facing=north,half=bottom]");
		}
		return rim;
	}

	/** Runs a build of these blocks, watching falls; the game ticks it took (and the result in {@code out[0]}), after checking it fell no more than three blocks and was not hurt. */
	private static long buildWatching(PiAgentClientGameTests.Scenarios s, String name, Map<BlockPos, String> blocks, Api.Response[] out) {
		return buildWatching(s, name, blocks, out, new int[1]);
	}

	/** As above, counting in {@code climbs[0]} the times it went up from the ground (server side: from under a block up to more than two up). */
	private static long buildWatching(PiAgentClientGameTests.Scenarios s, String name, Map<BlockPos, String> blocks, Api.Response[] out, int[] climbs) {
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":300000,\"blocks\":[");
		blocks.forEach((pos, block) -> json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"},".formatted(pos.getX(), pos.getY(), pos.getZ(), block)));
		json.setLength(json.length() - 1);
		json.append("]}");
		long after = s.lastEventSeq();
		double fallen = 0;
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater(json.toString());
		boolean low = true;
		while (!pending.isDone()) {
			fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			if (low && y > GROUND + 2.5) {
				climbs[0]++;
				low = false;
			} else if (y < GROUND + 1) {
				low = true;
			}
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
		PiAgentClientGameTests.LOG.info("{}: {} blocks in {} ticks, {} climbs from the ground: {}", name, blocks.size(), ticks, climbs[0], built.json());
		Check.that(fallen <= 3.5, "fell %.1f blocks: %s", fallen, built.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt: %s; %s", hurt, built.json());
		out[0] = built;
		return ticks;
	}

	/**
	 * After taking the roof off a house (as for the bench's add-floor): stairs of its rim lie on the ground outside the
	 * north wall, the bot is inside, and a slab lies up on the old roof where walking cannot get. Picking them up around
	 * the house's middle at the roof's height (where a plan's pick-up after removals looks): it walks round through the
	 * door to the ones outside (rather than into the wall at each in turn) and gets every one, leaves the one on the roof
	 * saying so, and is done in less than half a minute of game time. Before, it pushed against the wall for ten seconds
	 * an item and left them as "in a hole" or "out of reach".
	 */
	static void pickUpRoundTheWall(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		benchHouse(s, o);
		s.giveOnly(new ItemStack(Items.BREAD, 4));
		double[][] outside = {{7.5, -4.7}, {9.5, -5.4}, {11.4, -4.8}, {10.3, -6.3}};
		for (double[] at : outside) {
			s.command("summon minecraft:item %.2f %d %.2f {Item:{id:\"minecraft:spruce_stairs\",count:1},Motion:[0.0,0.0,0.0]}", o.getX() + at[0], GROUND, o.getZ() + at[1]);
		}
		s.command("summon minecraft:item %.2f %.2f %.2f {Item:{id:\"minecraft:spruce_slab\",count:1},Motion:[0.0,0.0,0.0]}", o.getX() + 9.5, GROUND + 5.6, o.getZ() + 0.5);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), o.getX() + 8.5, GROUND, o.getZ() - 0.5, java.util.Set.of(), 180, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && Math.abs(mc.player.getX() - (o.getX() + 8.5)) < 0.01, 100);
		s.ctx.waitFor(mc -> mc.level.getEntitiesOfClass(ItemEntity.class, new AABB(o.offset(0, 0, -10)).inflate(20), ItemEntity::isAlive).size() == 5, 100);
		s.ctx.waitTicks(20);
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		Api.Response picked = s.api.act("{\"type\":\"pick_up_items\",\"position\":%s,\"radius\":9,\"items\":[\"spruce_stairs\",\"spruce_slab\"],\"timeoutMs\":120000}",
			PiAgentClientGameTests.Scenarios.posJson(o.offset(9, 5, 0)));
		long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
		PiAgentClientGameTests.LOG.info("pick-up-round-the-wall: {} ticks: {}", ticks, picked.json());
		Check.equal("stairs picked up (" + picked.message() + ")", s.serverCount(Items.SPRUCE_STAIRS), outside.length);
		Check.that(picked.data().get("left").getAsInt() == 1 && picked.message().contains("up"), "the slab on the roof said to be left: %s", picked.json());
		Check.that(ticks <= 600, "took %d ticks: %s", ticks, picked.json());
		s.clearAround(16);
	}

	/**
	 * Stranded on the eave of a house (the old roof's rim of stairs, one block wide outside a second storey's walls, five
	 * blocks over the ground, the new roof's rim right overhead), as the bench's add-floor left it, with the middle of the
	 * new roof to finish: a plank and slabs. Every way down is a drop of five, with nothing under the eave's edge to step
	 * down on, and every way up is closed: it places what is in reach from the eave (walking round it) and says the rest is
	 * out of reach from where it is stuck, and why, rather than trying one walk down after another for each (in that run
	 * 182 s and nothing placed; here 6290 ticks before, under 300 after). Never a fall of more than three blocks, not hurt.
	 */
	static void buildOffTheEave(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		benchHouse(s, o);
		int roof = storeyWalls(s, o, 3, true);
		roofRim(o, roof).forEach((pos, block) -> s.command("setblock %d %d %d minecraft:%s", pos.getX(), pos.getY(), pos.getZ(), block));
		BlockPos middle = o.offset(9, roof, 0);
		s.command("setblock %d %d %d minecraft:air", middle.getX(), middle.getY(), middle.getZ());
		s.waitForBlock(o.offset(5, roof, 0), Blocks.SPRUCE_STAIRS);
		s.waitForBlock(middle, Blocks.AIR);
		s.giveOnly(new ItemStack(Items.SPRUCE_PLANKS, 4), new ItemStack(Items.SPRUCE_SLAB, 32), new ItemStack(Items.OAK_PLANKS, 32), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(5, 4, 0));
		Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
		blocks.put(middle, "spruce_planks");
		for (BlockPos pos : between(o.offset(7, roof + 1, -2), o.offset(11, roof + 1, 2))) {
			blocks.put(pos, "spruce_slab[type=bottom]");
		}
		Api.Response[] built = new Api.Response[1];
		long ticks = buildWatching(s, "build-off-the-eave", blocks, built);
		JsonObject data = built[0].data();
		Check.that(data.get("placed").getAsInt() + data.get("skipped").getAsInt() == blocks.size(), "every block placed or said: %s", built[0].json());
		Check.that(data.get("skipped").getAsInt() == 0 || built[0].message().contains("no way down"), "why the rest is out of reach: %s", built[0].json());
		Check.that(ticks <= 1200, "took %d ticks: %s", ticks, built[0].json());
		s.clearAround(16);
	}

	/**
	 * A floor of planks (four by three) six over a stone floor that stands four over the ground, with one hole in the
	 * stone, built from the ground under it, as the castle's upper floor over its lower one (live, 2026-11-17: 111 s, 9
	 * climbs and nothing placed, "skipped 13" for a plan of 12, the scaffolding listed as one of them). Nothing of the plan
	 * has anything to be placed against, so it needs a column of scaffolding on the stone: it climbs up through the hole
	 * once and puts the column up from up there, then the planks, rather than coming down and climbing again for each
	 * block of the column. Every plank placed, the scaffolding never listed as a block of the plan, none of it left.
	 */
	static void buildFloorOverFloor(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(14);
		BlockPos o = s.area;
		s.fill(Blocks.STONE, o.offset(2, 4, -4), o.offset(11, 4, 4));
		s.setBlocks(Blocks.AIR, o.offset(3, 4, 0));
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 12), new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(5, -1, 2));
		List<BlockPos> floor = between(o.offset(6, 10, -1), o.offset(9, 10, 1));
		Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
		floor.forEach(pos -> blocks.put(pos, "oak_planks"));
		Api.Response[] built = new Api.Response[1];
		int[] climbs = new int[1];
		long ticks = buildWatching(s, "build-floor-over-floor", blocks, built, climbs);
		Check.that(!built[0].json().toString().contains("\"scaffolding\""), "scaffolding listed as a block of the plan: %s", built[0].json());
		Check.equal("planks missing (" + built[0].message() + ")", missing(s, floor, Blocks.OAK_PLANKS), List.of());
		Check.that(climbs[0] <= 2, "went up from the ground %d times: %s", climbs[0], built[0].json());
		Check.that(ticks <= 2400, "took %d ticks: %s", ticks, built[0].json());
		s.ctx.waitTicks(40);
		Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-4, 0, -8), o.offset(14, 14, 8)), 0L);
		s.clearAround(14);
	}

	/**
	 * A block two out from the top of a post ten high, with nothing within six under it (live, 2026-11-17: tower posts
	 * skipped with "nothing within 6 blocks below to build it on", then about eight minutes of dirt towers by hand): as a
	 * player bridges out, a temporary block against the post's side, the block against that, and the temporary one taken
	 * away again.
	 */
	static void buildBridgedOut(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos o = s.area;
		BlockPos post = o.offset(5, 0, 0);
		s.fill(Blocks.OAK_PLANKS, post, post.above(9));
		BlockPos target = post.offset(2, 9, 0);
		s.giveOnly(new ItemStack(Items.STONE_BRICKS, 1), new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 4));
		Api.Response[] built = new Api.Response[1];
		long ticks = buildWatching(s, "build-bridged-out", Map.of(target, "stone_bricks"), built);
		JsonObject data = built[0].data();
		Check.that(built[0].ok() && data.get("placed").getAsInt() == 1 && data.get("skipped").getAsInt() == 0, "placed out from the post: %s", built[0].json());
		Check.equal("block missing", missing(s, List.of(target), Blocks.STONE_BRICKS), List.of());
		Check.that(ticks <= 1600, "took %d ticks: %s", ticks, built[0].json());
		s.ctx.waitTicks(40);
		Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-6, 0, -6), o.offset(14, 14, 6)), 0L);
		s.clearAround(12);
	}

	/**
	 * Up on a platform nine high with a low rim round it and a stair down the outside of one side (as on a wall walk), the
	 * plan's blocks on the ground: from the floor inside the rim no edge drops to anything and nothing under an edge takes
	 * a block to step down on, but a walk goes over the rim and down the stair (live, 2026-11-17: skipped as "no way down
	 * from the floor the player is stuck on", and a move_to walked down 14 s later in 3 s). None skipped as stranded; all
	 * placed.
	 */
	static void buildDownFromRim(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(18);
		BlockPos o = s.area;
		s.fill(Blocks.STONE_BRICKS, o.offset(5, 0, 0), o.offset(5, 7, 0));
		s.fill(Blocks.STONE_BRICKS, o.offset(2, 8, -3), o.offset(8, 9, 3));
		s.fill(Blocks.AIR, o.offset(3, 9, -2), o.offset(7, 9, 2));
		for (int step = 0; step <= 8; step++) {
			s.command("setblock %d %d %d minecraft:stone_brick_stairs[facing=west]", o.getX() + 9 + step, GROUND + 8 - step, o.getZ());
		}
		s.waitForBlock(o.offset(17, 0, 0), Blocks.STONE_BRICK_STAIRS);
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 3), new ItemStack(Items.DIRT, 16), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(5, 8, 1));
		List<BlockPos> spots = between(o.offset(-3, 0, -1), o.offset(-3, 0, 1));
		Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
		spots.forEach(pos -> blocks.put(pos, "cobblestone"));
		Api.Response[] built = new Api.Response[1];
		buildWatching(s, "build-down-from-rim", blocks, built);
		Check.that(!built[0].message().contains("no way down"), "skipped as stranded: %s", built[0].json());
		Check.equal("cobblestone missing (" + built[0].message() + ")", missing(s, spots, Blocks.COBBLESTONE), List.of());
		s.clearAround(18);
	}

	/**
	 * A floor of planks eight by eight, nine over open ground, between two walls (its only support) on two sides, built
	 * from the ground: it works along at that height from its pillar and from the floor itself as it goes, rather than
	 * coming down and climbing again for every few blocks (the castle's sessions, 2026-11-16: descending took 34% of
	 * building and placing 24%), and leaves no scaffolding.
	 */
	static void buildHighFloorBetweenWalls(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		s.fill(Blocks.STONE_BRICKS, o.offset(2, 0, -5), o.offset(11, 9, -5));
		s.fill(Blocks.STONE_BRICKS, o.offset(2, 0, -4), o.offset(2, 9, 4));
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.DIRT, 64), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(12, -1, 6));
		List<BlockPos> floor = between(o.offset(3, 9, -4), o.offset(10, 9, 3));
		Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
		floor.forEach(pos -> blocks.put(pos, "oak_planks"));
		Api.Response[] built = new Api.Response[1];
		int[] climbs = new int[1];
		long ticks = buildWatching(s, "build-high-floor-between-walls", blocks, built, climbs);
		Check.equal("planks missing (" + built[0].message() + ")", missing(s, floor, Blocks.OAK_PLANKS).size(), 0);
		Check.that(climbs[0] < 8, "went up from the ground %d times for 8 rows: %s", climbs[0], built[0].json());
		Check.that(ticks <= 6000, "took %d ticks: %s", ticks, built[0].json());
		s.ctx.waitTicks(40);
		Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-4, 0, -8), o.offset(16, 14, 10)), 0L);
		s.clearAround(16);
	}

	/**
	 * As {@link #buildHighFloorBetweenWalls}, the floor twelve over a pit three deep under it (fifteen over its bottom),
	 * as a castle's upper floor between its walls: the feet must get higher than twelve over the ground to get onto it
	 * (before, a pillar went no higher than twelve: 16 climbs from the ground and 9 planks skipped "too high to reach, and
	 * no room to climb").
	 */
	static void buildHighFloorBetweenWalls12(PiAgentClientGameTests.Scenarios s) {
		highFloorOverPit(s, "build-high-floor-between-walls-12", 12);
	}

	/** The same at fourteen (the history report's floor over a pit). */
	static void buildHighFloorBetweenWalls14(PiAgentClientGameTests.Scenarios s) {
		highFloorOverPit(s, "build-high-floor-between-walls-14", 14);
	}

	/**
	 * A floor of planks eight by eight {@code high} over the ground between two walls as high (its only support), over a
	 * pit three deep, built from the ground beside it: all of it placed in one call, fewer climbs from the ground than it
	 * has rows, no scaffolding left, no fall of more than three or hurt, within the time bound.
	 */
	private static void highFloorOverPit(PiAgentClientGameTests.Scenarios s, String name, int high) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		clearAbove(s, o, 16);
		s.fill(Blocks.STONE_BRICKS, o.offset(2, 0, -5), o.offset(11, high, -5));
		s.fill(Blocks.STONE_BRICKS, o.offset(2, 0, -4), o.offset(2, high, 4));
		s.fill(Blocks.AIR, o.offset(3, -3, -4), o.offset(10, -1, 3));
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.DIRT, 64), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(12, -1, 6));
		List<BlockPos> floor = between(o.offset(3, high, -4), o.offset(10, high, 3));
		Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
		floor.forEach(pos -> blocks.put(pos, "oak_planks"));
		Api.Response[] built = new Api.Response[1];
		int[] climbs = new int[1];
		long ticks = buildWatching(s, name, blocks, built, climbs);
		Check.equal("planks missing (" + built[0].message() + ")", missing(s, floor, Blocks.OAK_PLANKS).size(), 0);
		Check.that(climbs[0] < 8, "went up from the ground %d times for 8 rows: %s", climbs[0], built[0].json());
		Check.that(ticks <= 6000, "took %d ticks: %s", ticks, built[0].json());
		s.ctx.waitTicks(40);
		Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-4, 0, -8), o.offset(16, high + 6, 10)), 0L);
		long inPit = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(o.offset(3, -3, -4), o.offset(10, -1, 3)).filter(p -> srv.overworld().getBlockState(p).is(Blocks.DIRT)).count());
		Check.equal("scaffolding left standing in the pit", inPit, 0L);
		clearAbove(s, o, 16);
		s.clearAround(16);
	}

	/**
	 * Two blocks side by side ten over open ground, nothing within two blocks beside or below them and no ground within
	 * six under them (where bridging gives up: "nothing to bridge out from within 2 blocks beside or below it, and nothing
	 * within 6 blocks below to build it on"): as a player does, it pillars up beside the first to a step two under it,
	 * puts temporary blocks up from the side of the step to under it, places it on top of them and the other against it,
	 * and takes the temporary blocks and the pillar down again.
	 */
	static void buildUpFromStep(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos o = s.area;
		List<BlockPos> beam = List.of(o.offset(5, 10, 0), o.offset(6, 10, 0));
		s.giveOnly(new ItemStack(Items.STONE_BRICKS, 2), new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 4));
		Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
		beam.forEach(pos -> blocks.put(pos, "stone_bricks"));
		Api.Response[] built = new Api.Response[1];
		long ticks = buildWatching(s, "build-up-from-step", blocks, built);
		JsonObject data = built[0].data();
		Check.that(built[0].ok() && data.get("placed").getAsInt() == 2 && data.get("skipped").getAsInt() == 0, "placed up from a step: %s", built[0].json());
		Check.equal("blocks missing", missing(s, beam, Blocks.STONE_BRICKS), List.of());
		Check.that(ticks <= 1600, "took %d ticks: %s", ticks, built[0].json());
		s.ctx.waitTicks(40);
		Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-6, 0, -6), o.offset(14, 14, 6)), 0L);
		String lying = s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(o).inflate(16), ItemEntity::isAlive).stream()
			.map(item -> item.getItem() + " at " + item.position()).toList().toString());
		Check.equal("dirt carried again (lying: " + lying + ")", s.serverCount(Items.DIRT), 32);
		s.clearAround(12);
	}

	/**
	 * A plank under the middle of a stone ceiling two thick, seven up, with two holes through the ceiling to climb in:
	 * the one that scores best as a spot to climb from (nearest the player, five out) never gets the plank in reach, the
	 * other (three and two out) does. Before, the same climb was made three times and the plank skipped "3 climbs (from
	 * the same spot ×3) got it neither placed nor in reach" (live, 2026-11-16: the same climb eight times in 114 s); now a
	 * climb that came to nothing is not made again from there for it: placed from the other hole, two climbs.
	 */
	static void buildClimbsElsewhere(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos o = s.area;
		s.fill(Blocks.STONE, o.offset(-6, 8, -6), o.offset(6, 9, 6));
		s.fill(Blocks.AIR, o.offset(5, 8, 0), o.offset(5, 9, 0));
		s.fill(Blocks.AIR, o.offset(3, 8, 2), o.offset(3, 9, 2));
		BlockPos plank = o.offset(0, 7, 0);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 1), new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(8, -1, 0));
		Api.Response[] built = new Api.Response[1];
		int[] climbs = new int[1];
		long ticks = buildWatching(s, "build-climbs-elsewhere", Map.of(plank, "oak_planks"), built, climbs);
		JsonObject data = built[0].data();
		Check.that(built[0].ok() && data.get("placed").getAsInt() == 1 && data.get("skipped").getAsInt() == 0, "placed from the other hole: %s", built[0].json());
		Check.that(climbs[0] <= 2, "went up from the ground %d times: %s", climbs[0], built[0].json());
		Check.that(ticks <= 2400, "took %d ticks: %s", ticks, built[0].json());
		s.ctx.waitTicks(40);
		Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-8, 0, -8), o.offset(10, 14, 8)), 0L);
		s.clearAround(12);
	}

	/**
	 * A block six up against a stone post, climbed for on a pillar of odd blocks carried one of each (live, 2026-11-25
	 * 06:59Z: a pillar of the last andesite and the last oak plank carried; 11-22 22:58Z: of the last dirt and spruce
	 * plank): the pillar is the build's own and comes down again, so the change ledger of a job round it holds the placed
	 * block and nothing else. Before, a block put down from the last of a stack was not noted as placed (the hand was
	 * empty when the placement was noted), so taking the pillar down was noted as blocks broken outside the plan
	 * ("Builder broke oak plank -1215 56 -78 and andesite -1215 55 -78 outside plan"), which the agent then "restored".
	 */
	static void buildPillarOfLastBlocks(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		BlockPos o = s.area;
		s.fill(Blocks.STONE, o.offset(3, 0, 0), o.offset(3, 8, 0));
		BlockPos target = o.offset(2, 6, 0);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.STONE_BRICKS, 1), new ItemStack(Items.ANDESITE, 1), new ItemStack(Items.COBBLESTONE, 1),
			new ItemStack(Items.DIRT, 1), new ItemStack(Items.OAK_PLANKS, 1), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(-1, -1, 0));
		String job = "pillar-ledger";
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"%s\",\"from\":%s,\"to\":%s}", job,
			PiAgentClientGameTests.Scenarios.posJson(target), PiAgentClientGameTests.Scenarios.posJson(target));
		Check.that(begin.ok(), "begin the job: %s", begin.json());
		try {
			Api.Response[] built = new Api.Response[1];
			buildWatching(s, "build-pillar-of-last-blocks", Map.of(target, "stone_bricks"), built);
			Check.equal("block missing (" + built[0].message() + ")", missing(s, List.of(target), Blocks.STONE_BRICKS), List.of());
			s.ctx.waitTicks(20);
			Api.Response changes = s.api.act("{\"type\":\"changes\",\"radius\":12,\"job\":\"%s\"}", job);
			PiAgentClientGameTests.LOG.info("build-pillar-of-last-blocks: changes {}", changes.json());
			JsonObject kinds = changes.data().getAsJsonObject("byKind");
			Check.that(changes.ok() && changes.data().get("spots").getAsInt() == 1 && kinds.has("placed") && !kinds.has("dug"),
				"the ledger holds the placed block and nothing broken: %s (build: %s)", changes.json(), built[0].json());
			Check.that(built[0].data().has("brokenOutsidePlan") && built[0].data().get("brokenOutsidePlan").getAsInt() == 0,
				"the build says what it broke outside the plan (nothing): %s", built[0].json());
			long standing = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(o.offset(-6, 0, -6), o.offset(6, 8, 6))
				.filter(p -> !p.equals(target) && !srv.overworld().getBlockState(p).isAir() && !srv.overworld().getBlockState(p).is(Blocks.STONE)).count());
			Check.equal("blocks of its own left standing", standing, 0L);
		} finally {
			s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
			s.clearAround(10);
		}
	}

	/**
	 * The bot inside a pen of leaves two high, open only on the far side from a block to place outside it, out of reach
	 * from inside (live, 2026-11-25 11:33Z: a build of three logs "dug through 6 blocks outside the plan on the way", five
	 * red and one orange poplar leaves of a tree beside the work; 11-19 "builder roamed grove, dug spruce leaves"):
	 * walking to a spot within reach of it goes round through the opening, breaking no leaf. Before, pathfinding pushed
	 * through the hedge (it breaks leaves on any walk), and protected areas did not stop it in a build.
	 */
	static void buildWalksRoundLeaves(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos o = s.area;
		List<BlockPos> hedge = new ArrayList<>();
		for (int dx = -3; dx <= 3; dx++) {
			for (int dz = -3; dz <= 3; dz++) {
				if (Math.max(Math.abs(dx), Math.abs(dz)) == 3 && !(dx == 3 && Math.abs(dz) <= 1)) {
					hedge.add(o.offset(dx, 0, dz));
					hedge.add(o.offset(dx, 1, dz));
				}
			}
		}
		s.server.runOnServer(srv -> hedge.forEach(pos -> srv.overworld().setBlockAndUpdate(pos,
			Blocks.OAK_LEAVES.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true))));
		s.waitForBlock(hedge.get(hedge.size() - 1), Blocks.OAK_LEAVES);
		BlockPos target = o.offset(-8, 0, 0);
		s.giveOnly(new ItemStack(Items.STONE_BRICKS, 1), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(0, -1, 0));
		try {
			Api.Response[] built = new Api.Response[1];
			buildWatching(s, "build-walks-round-leaves", Map.of(target, "stone_bricks"), built);
			long leaves = s.server.computeOnServer(srv -> hedge.stream().filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_LEAVES)).count());
			Check.equal("leaves of the hedge still standing (" + built[0].message() + ")", leaves, (long) hedge.size());
			Check.equal("block missing (" + built[0].message() + ")", missing(s, List.of(target), Blocks.STONE_BRICKS), List.of());
			Check.that(built[0].data().has("brokenOutsidePlan") && built[0].data().get("brokenOutsidePlan").getAsInt() == 0,
				"the build says what it broke outside the plan (nothing): %s", built[0].json());
		} finally {
			s.clearAround(12);
		}
	}

	/**
	 * Up on a floor of stone bricks twenty over the ground with no way down and nothing carried to step down on, under a
	 * roof three over the feet that covers half of it, a row of stone bricks to put against the roof's open edge, one up
	 * from the roof's underside (live, 2026-11-25 00:25Z, the quarry roof 25 up: "could not get to -1213, 83, -87 to
	 * place -1215, 83, -85; no way down from -1213, 79, -87", 25 such rows each with one block skipped as "out of reach: no
	 * way down found from the floor", then placed by hand from the floor it stood on). The nearest spot within reach of
	 * the first block is up on the roof, where no walk gets; the build places it from the floor instead. All placed,
	 * none skipped.
	 */
	static void buildRowFromHighFloor(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		BlockPos o = s.area;
		Runnable clearHigh = () -> s.command("fill %d %d %d %d %d %d minecraft:air", o.getX() - 8, GROUND + 15, o.getZ() - 8, o.getX() + 8, GROUND + 26, o.getZ() + 8);
		clearHigh.run();
		s.fill(Blocks.STONE_BRICKS, o.offset(-6, 19, -4), o.offset(6, 19, 4));
		s.fill(Blocks.STONE_BRICKS, o.offset(0, 23, -4), o.offset(6, 23, 4));
		List<BlockPos> row = between(o.offset(-1, 23, -2), o.offset(-1, 23, 2));
		s.giveOnly(new ItemStack(Items.STONE_BRICKS, row.size()), new ItemStack(Items.BREAD, 4));
		s.standOn(o.offset(4, 19, 0));
		try {
			Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
			row.forEach(pos -> blocks.put(pos, "stone_bricks"));
			Api.Response[] built = new Api.Response[1];
			long ticks = buildWatching(s, "build-row-from-high-floor", blocks, built);
			JsonObject data = built[0].data();
			Check.that(!built[0].message().contains("no way down"), "skipped as stranded: %s", built[0].json());
			Check.that(data.get("skipped").getAsInt() == 0, "skipped: %s", built[0].json());
			Check.equal("bricks missing (" + built[0].message() + ")", missing(s, row, Blocks.STONE_BRICKS), List.of());
			Check.that(ticks <= 2400, "took %d ticks: %s", ticks, built[0].json());
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(y >= GROUND + 19.9, "still up on the floor: y %.1f", y);
		} finally {
			clearHigh.run();
			s.clearAround(10);
		}
	}

	/**
	 * A floor of dirt paths (a block lower than a full one, as farmland, mud and a stair's lower step are), a block six up
	 * against a stone post: it climbs from the floor and digs no block of it out (a path under a block put on it turns to
	 * dirt, as for any player). Before, a spot to climb from on top of such a block was never "arrived at" (the feet's block
	 * position is the low block's, not the spot's), so each walk to one ran out its time and was given up ("could not get
	 * to …"; 300 s and nothing placed on a slab floor), and a pillar put up where it stood took the low block as its own
	 * first block and broke it coming down (game test storey-job-on-house: "broke 1 block outside the plan: spruce_stairs",
	 * the roof rim stair it climbed from).
	 */
	static void buildClimbsFromLowFloor(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		BlockPos o = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:dirt_path", o.getX() - 6, GROUND, o.getZ() - 6, o.getX() + 6, GROUND, o.getZ() + 6);
		s.waitForBlock(o.offset(6, 0, 6), Blocks.DIRT_PATH);
		s.fill(Blocks.STONE, o.offset(3, 0, 0), o.offset(3, 8, 0));
		List<BlockPos> floor = between(o.offset(-6, 0, -6), o.offset(6, 0, 6)).stream().filter(pos -> !pos.equals(o.offset(3, 0, 0))).toList();
		BlockPos target = o.offset(2, 6, 0);
		s.giveOnly(new ItemStack(Items.STONE_BRICKS, 1), new ItemStack(Items.DIRT, 16), new ItemStack(Items.BREAD, 4));
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), o.getX() - 2.5, GROUND + 0.9375, o.getZ() + 0.5, java.util.Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && Math.abs(mc.player.getY() - (GROUND + 0.9375)) < 0.01, 200);
		try {
			Api.Response[] built = new Api.Response[1];
			long ticks = buildWatching(s, "build-climbs-from-low-floor", Map.of(target, "stone_bricks"), built);
			Check.equal("block missing (" + built[0].message() + ")", missing(s, List.of(target), Blocks.STONE_BRICKS), List.of());
			s.ctx.waitTicks(20);
			List<String> broken = s.server.computeOnServer(srv -> floor.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(Blocks.DIRT_PATH) && !srv.overworld().getBlockState(pos).is(Blocks.DIRT))
				.map(pos -> pos.toShortString() + " " + srv.overworld().getBlockState(pos)).toList());
			Check.equal("blocks of the floor dug out (" + built[0].message() + ")", broken, List.of());
			Check.that(built[0].data().get("brokenOutsidePlan").getAsInt() == 0, "the build says it broke nothing outside the plan: %s", built[0].json());
			Check.that(ticks <= 1600, "took %d ticks: %s", ticks, built[0].json());
			Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-8, 1, -8), o.offset(8, 10, 8)), 0L);
		} finally {
			s.clearAround(10);
		}
	}

	/**
	 * A tower nine by nine, its walls twenty high on a plinth two wide and a step high, a floor on top over the whole of it
	 * and no way up: the next two courses of its wall, on that floor round a corner (fifteen spots a course), put on in
	 * calls of five spots, as the live NPC built a castle tower's top (2026-11-27: calls of 3 to 5 spots on rings 16 to 21 over the
	 * ground, each spot a pillar of its own from the ground three or four out and a whole descent, 0.85 blocks placed a
	 * climb, 704 ticks a block; run12 build-climb-report.md). It works along at the courses' height from one pillar a call
	 * (climbing on, a short bridge of its own at the pillar's top, or the floor itself), rather than coming down and
	 * climbing again for the rest of a call. All placed, nothing of the tower broken, no fall of more than three blocks or
	 * hurt, no scaffolding left standing and nothing lying, one climb from the ground a call; the game ticks, climbs from
	 * the ground and blocks a climb are logged.
	 */
	static void buildTowerCourses(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		int high = 20;
		Runnable clearHigh = () -> s.command("fill %d %d %d %d %d %d minecraft:air", o.getX() - 10, GROUND + 15, o.getZ() - 10, o.getX() + 10, GROUND + high + 6, o.getZ() + 10);
		clearHigh.run();
		s.fill(Blocks.STONE_BRICKS, o.offset(-6, 0, -6), o.offset(6, 0, 6));
		s.command("fill %d %d %d %d %d %d minecraft:stone_bricks hollow", o.getX() - 4, GROUND + 1, o.getZ() - 4, o.getX() + 4, GROUND + high, o.getZ() + 4);
		s.waitForBlock(o.offset(4, high, 4), Blocks.STONE_BRICKS);
		s.waitForBlock(o.offset(-4, high, -4), Blocks.STONE_BRICKS);
		long towerBlocks = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(o.offset(-6, 0, -6), o.offset(6, high, 6))
			.filter(p -> srv.overworld().getBlockState(p).is(Blocks.STONE_BRICKS)).count());
		// round the corner: the east side north to south, then the north side west of the corner
		List<BlockPos> course = new ArrayList<>();
		for (int z = 4; z >= -4; z--) {
			course.add(new BlockPos(4, 0, z));
		}
		for (int x = 3; x >= -2; x--) {
			course.add(new BlockPos(x, 0, -4));
		}
		List<BlockPos> all = new ArrayList<>();
		s.giveOnly(new ItemStack(Items.STONE_BRICKS, 30), new ItemStack(Items.DIRT, 64), new ItemStack(Items.IRON_SHOVEL), new ItemStack(Items.BREAD, 8));
		s.standOn(o.offset(10, -1, 0));
		int calls = 0;
		long ticks = 0;
		int climbs = 0;
		try {
			for (int y = high + 1; y <= high + 2; y++) {
				for (int from = 0; from < course.size(); from += 5) {
					Map<BlockPos, String> blocks = new java.util.LinkedHashMap<>();
					for (BlockPos at : course.subList(from, Math.min(from + 5, course.size()))) {
						BlockPos pos = o.offset(at.getX(), y, at.getZ());
						blocks.put(pos, "stone_bricks");
						all.add(pos);
					}
					Api.Response[] built = new Api.Response[1];
					int[] up = new int[1];
					ticks += buildCountingClimbs(s, "build-tower-courses call " + (++calls), blocks, built, up, GROUND + 12);
					climbs += up[0];
					Check.that(built[0].ok() && built[0].data().get("skipped").getAsInt() == 0, "call %d: %s", calls, built[0].json());
				}
			}
			s.ctx.waitTicks(40);
			PiAgentClientGameTests.LOG.info("build-tower-courses: {} blocks in {} calls, {} ticks, {} climbs from the ground, {} blocks a climb", all.size(), calls, ticks, climbs,
				String.format(java.util.Locale.ROOT, "%.2f", all.size() / (double) Math.max(1, climbs)));
			Check.equal("courses missing", missing(s, all, Blocks.STONE_BRICKS), List.of());
			long standing = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(o.offset(-6, 0, -6), o.offset(6, high, 6))
				.filter(p -> srv.overworld().getBlockState(p).is(Blocks.STONE_BRICKS)).count());
			Check.equal("blocks of the tower broken", standing, towerBlocks);
			Check.equal("scaffolding left standing", dirtAbove(s, o.offset(-12, 0, -12), o.offset(12, high + 6, 12)), 0L);
			String lying = s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(o).inflate(16, 30, 16), ItemEntity::isAlive).stream()
				.map(item -> item.getItem() + " at " + item.position()).toList().toString());
			Check.equal("dropped items lying", lying, "[]");
			// before: two climbs from the ground a call (12 for 6 calls), 4794 to 5215 ticks; after: one a call, about 3450
			Check.that(climbs <= calls, "climbed from the ground %d times for %d calls of a few blocks each round a corner", climbs, calls);
			Check.that(ticks <= 4300, "took %d ticks", ticks);
		} finally {
			clearHigh.run();
			s.clearAround(16);
		}
	}

	/**
	 * Runs a build of these blocks, as {@link #buildWatching}, counting in {@code climbs[0]} the times it went from the ground
	 * (feet below {@code GROUND + 4}) to above {@code highY} (server side).
	 */
	private static long buildCountingClimbs(PiAgentClientGameTests.Scenarios s, String name, Map<BlockPos, String> blocks, Api.Response[] out, int[] climbs, int highY) {
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":300000,\"blocks\":[");
		blocks.forEach((pos, block) -> json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"},".formatted(pos.getX(), pos.getY(), pos.getZ(), block)));
		json.setLength(json.length() - 1);
		json.append("]}");
		long after = s.lastEventSeq();
		double fallen = 0;
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater(json.toString());
		boolean low = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY()) < GROUND + 4;
		while (!pending.isDone()) {
			fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			if (low && y > highY) {
				climbs[0]++;
				low = false;
			} else if (y < GROUND + 4) {
				low = true;
			}
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
		PiAgentClientGameTests.LOG.info("{}: {} blocks in {} ticks, {} climbs from the ground: {}", name, blocks.size(), ticks, climbs[0], built.json());
		Check.that(fallen <= 3.5, "fell %.1f blocks: %s", fallen, built.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt: %s; %s", hurt, built.json());
		out[0] = built;
		return ticks;
	}

	/**
	 * The top of a castle tower 28 over the ground, as the live NPC stood on it (2026-11-22 23:51Z, from its Baritone cache:
	 * {@code scenes/castle-tower-top.txt}): a corbelled ring of stone bricks and bottom slabs two wide round a hollow middle,
	 * the drop to the ground on both sides of it. With the live NPC's kit (iron tools and armour, a shield, stone bricks,
	 * cobblestone, logs, slabs), on the live server's difficulty, it puts the four slabs at its feet's height that it put
	 * just before, then a log in a corner at that height with nothing beside or under it (the build tool's way, one block,
	 * only air), as live. Live it placed the log and fell to its death (28 blocks) as the build ended: the temporary block
	 * the log went on was taken down into a cell sealed by the log, and it pushed at that drop round the ring's corner until
	 * it went over. The log placed, no fall of more than three blocks, not hurt, still up on the tower, no scaffolding left
	 * standing and nothing it put down left lying (before: the sealed drop left lying in 33 of 35, after pushing at it; run12
	 * build-fall-report.md).
	 */
	static void buildHighOnTower(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		TowerScene tower = TowerScene.load("/scenes/castle-tower-top.txt");
		// the tower's middle over the area; the scene's bottom layer on the superflat's ground
		int ox = s.area.getX() + 1203;
		int oz = s.area.getZ() + 102;
		int oy = GROUND - tower.y0;
		java.util.function.IntFunction<java.util.function.IntFunction<java.util.function.IntFunction<BlockPos>>> at = x -> y -> z -> new BlockPos(ox + x, oy + y, oz + z);
		BlockPos log = at.apply(-1206).apply(93).apply(-105);
		AABB box = new AABB(ox + tower.x0 - 6, GROUND - 1, oz + tower.z0 - 6, ox + tower.x0 + tower.xs + 6, oy + tower.y0 + tower.ys + 4, oz + tower.z0 + tower.zs + 6);
		try {
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				for (int y = tower.y0; y < tower.y0 + tower.ys + 4; y++) {
					for (int z = tower.z0 - 6; z < tower.z0 + tower.zs + 6; z++) {
						for (int x = tower.x0 - 6; x < tower.x0 + tower.xs + 6; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), tower.block(x, y, z), 2);
						}
					}
				}
			});
			s.command("kill @e[type=minecraft:item]");
			s.waitForBlock(at.apply(-1206).apply(92).apply(-106), Blocks.STONE_BRICKS);
			s.waitForBlock(at.apply(-1204).apply(92).apply(-107), Blocks.STONE_BRICK_SLAB);
			java.util.function.Function<String, net.minecraft.world.item.Item> item = id -> net.minecraft.core.registries.BuiltInRegistries.ITEM
				.getValue(net.minecraft.resources.Identifier.withDefaultNamespace(id));
			// what the live NPC carried (picked up again where it died)
			s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.WOODEN_AXE), new ItemStack(Items.STONE_SHOVEL),
				new ItemStack(Items.WOODEN_SHOVEL), new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 4), new ItemStack(Items.SHIELD),
				new ItemStack(Items.SHEARS), new ItemStack(Items.WOODEN_HOE), new ItemStack(Items.COBBLESTONE, 27), new ItemStack(Items.STONE_BRICKS, 64),
				new ItemStack(Items.STONE_BRICKS, 25), new ItemStack(Items.COBBLESTONE_WALL, 2), new ItemStack(item.apply("poplar_wood"), 9),
				new ItemStack(item.apply("poplar_log"), 4), new ItemStack(Items.STONE_BRICK_SLAB, 6), new ItemStack(Items.TORCH, 14), new ItemStack(Items.STICK, 27),
				new ItemStack(Items.BAKED_POTATO, 5), new ItemStack(item.apply("white_bed")), new ItemStack(Items.WHEAT_SEEDS), new ItemStack(Items.LEATHER_CHESTPLATE),
				new ItemStack(Items.GOLDEN_LEGGINGS), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_LEGGINGS),
				new ItemStack(Items.IRON_BOOTS));
			s.standOn(at.apply(-1202).apply(92).apply(-105));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
			s.server.runOnServer(srv -> {
				var inventory = PiAgentClientGameTests.Scenarios.npc(srv).getInventory();
				for (int i = 0; i < inventory.getContainerSize(); i++) {
					if (inventory.getItem(i).is(Items.SHIELD)) {
						inventory.setItem(i, ItemStack.EMPTY);
					}
				}
				PiAgentClientGameTests.Scenarios.npc(srv).setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
			s.command("difficulty hard");
			s.standOn(at.apply(-1202).apply(92).apply(-105));
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			double[] fallen = new double[1];
			double[] lowest = {Double.MAX_VALUE};
			Api.Response[] built = new Api.Response[1];
			// the live server is across the internet: about 60 ms there and back
			s.ctx.runOnClient(mc -> PiAgentClientGameTests.Scenarios.lag(mc, 30));
			s.atNormalSpeed(() -> {
				// the slabs it put in at its feet's height just before, one call each, as live
				for (int[] slab : new int[][] {{-1202, -105}, {-1204, -99}, {-1203, -99}, {-1202, -99}}) {
					BlockPos pos = at.apply(slab[0]).apply(93).apply(slab[1]);
					Api.Response placed = s.place(pos, "stone_brick_slab");
					PiAgentClientGameTests.LOG.info("build-high-on-tower: slab at scene {} {} {}: {}", slab[0], 93, slab[1], placed.json());
				}
				java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater(
					"{\"type\":\"build\",\"parts\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"poplar_log[axis=y]\",\"only\":\"air\"}],\"limit\":64,\"timeoutMs\":30000}",
					log.getX(), log.getY(), log.getZ());
				// and on after it ends: live the fall began as the build ended
				for (int afterwards = 0; !pending.isDone() || afterwards++ < 60;) {
					fallen[0] = Math.max(fallen[0], s.server.computeOnServer(srv -> (double)PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
					lowest[0] = Math.min(lowest[0], s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY()));
					s.ctx.waitTick();
				}
				built[0] = s.api.await(pending);
			});
			net.minecraft.world.phys.Vec3 end = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
			String lying = s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, box, ItemEntity::isAlive).stream()
				.map(entity -> entity.getItem() + " at scene %.1f %.1f %.1f".formatted(entity.getX() - ox, entity.getY() - oy, entity.getZ() - oz)).toList().toString());
			long cobble = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(box).filter(p -> srv.overworld().getBlockState(p).is(Blocks.COBBLESTONE)).count());
			PiAgentClientGameTests.LOG.info("build-high-on-tower: {}; fell {}, lowest scene y {}, ends at scene {} {} {}, health {}, lying {}, cobblestone standing {}",
				built[0].json(), fallen[0], lowest[0] - oy, end.x - ox, end.y - oy, end.z - oz, s.npcHealth(), lying, cobble);
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(fallen[0] <= 3.5, "fell %.1f blocks (lowest scene y %.1f): %s", fallen[0], lowest[0] - oy, built[0].json());
			JsonObject hurt = s.findEvent(after, "hurt");
			Check.that(hurt == null, "hurt: %s; %s", hurt, built[0].json());
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(log).is(item.apply("poplar_log") instanceof net.minecraft.world.item.BlockItem block
				? block.getBlock() : Blocks.AIR)), "the log is not there: %s", built[0].json());
			Check.that(end.y - oy >= 92, "not up on the tower: at scene y %.1f", end.y - oy);
			Check.equal("scaffolding left standing", cobble, 0L);
			Check.equal("dropped items lying (" + lying + ")", lying, "[]");
		} finally {
			s.ctx.runOnClient(mc -> PiAgentClientGameTests.Scenarios.lag(mc, 0));
			s.command("difficulty normal");
			s.command("kill @e[type=minecraft:item]");
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				var air = Blocks.AIR.defaultBlockState();
				for (int y = tower.y0; y < tower.y0 + tower.ys + 4; y++) {
					for (int z = tower.z0 - 6; z < tower.z0 + tower.zs + 6; z++) {
						for (int x = tower.x0 - 6; x < tower.x0 + tower.xs + 6; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), air, 2);
						}
					}
				}
			});
			s.clearAround(16);
		}
	}

	/** Blocks of a scene file: {@code .} air, {@code #} stone bricks, {@code !} a bottom slab of them, {@code t} a torch; in the scene's own coordinates. */
	private record TowerScene(int x0, int z0, int y0, int xs, int zs, int ys, char[] cells) {
		static TowerScene load(String resource) {
			try (var in = Building.class.getResourceAsStream(resource)) {
				List<String> lines = new java.io.BufferedReader(new java.io.InputStreamReader(Check.notNull(in, "no %s", resource),
					java.nio.charset.StandardCharsets.UTF_8)).lines().filter(line -> !line.startsWith("# ")).toList();
				int[] head = java.util.Arrays.stream(lines.get(0).trim().split(" ")).mapToInt(Integer::parseInt).toArray();
				char[] cells = new char[head[3] * head[4] * head[5]];
				for (int i = 0; i < head[4] * head[5]; i++) {
					lines.get(1 + i).getChars(0, head[3], cells, i * head[3]);
				}
				return new TowerScene(head[0], head[1], head[2], head[3], head[4], head[5], cells);
			} catch (java.io.IOException e) {
				throw new AssertionError(resource, e);
			}
		}

		net.minecraft.world.level.block.state.BlockState block(int x, int y, int z) {
			if (x < x0 || x >= x0 + xs || y < y0 || y >= y0 + ys || z < z0 || z >= z0 + zs) {
				return Blocks.AIR.defaultBlockState();
			}
			return switch (cells[((y - y0) * zs + (z - z0)) * xs + (x - x0)]) {
				case '#' -> Blocks.STONE_BRICKS.defaultBlockState();
				case '!' -> Blocks.STONE_BRICK_SLAB.defaultBlockState();
				case 't' -> Blocks.TORCH.defaultBlockState();
				default -> Blocks.AIR.defaultBlockState();
			};
		}
	}

	/** Air from fifteen to twenty-two over the ground within {@code radius} (above what {@code clearAround} puts back). */
	private static void clearAbove(PiAgentClientGameTests.Scenarios s, BlockPos o, int radius) {
		s.command("fill %d %d %d %d %d %d minecraft:air", o.getX() - radius, GROUND + 15, o.getZ() - radius, o.getX() + radius, GROUND + 22, o.getZ() + radius);
	}

	/** Dirt (the scaffolding carried) standing on or over the ground in the box, server side. */
	private static long dirtAbove(PiAgentClientGameTests.Scenarios s, BlockPos a, BlockPos b) {
		return s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(p -> p.getY() >= GROUND && srv.overworld().getBlockState(p).is(Blocks.DIRT)).count());
	}

	/** Oak planks around the bench house, server side (its walls are some; the rest are climbing blocks left standing). */
	private static long oakPlanks(PiAgentClientGameTests.Scenarios s, BlockPos o) {
		return s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(o.offset(0, 0, -9), o.offset(18, 14, 9)).filter(p -> srv.overworld().getBlockState(p).is(Blocks.OAK_PLANKS)).count());
	}

	/**
	 * The rim of a new roof (stairs one out from the walls, at the height of the roof's planks) and its slabs, on a
	 * storey four high (the walls and the roof's planks stand), the bot on the ground: rim spots are placed from up on the
	 * roof, as a player who got up there does, not each from a pillar of its own from the ground (with walls four high the
	 * first look round from the pillar was a block short of the roof's top, and every further rim spot got a pillar).
	 */
	static void roofRimFromUpHigh(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		BlockPos o = s.area;
		benchHouse(s, o);
		int roof = storeyWalls(s, o, 4, false);
		s.giveOnly(new ItemStack(Items.SPRUCE_STAIRS, 32), new ItemStack(Items.SPRUCE_SLAB, 64), new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.BREAD, 4));
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), o.getX() + 2.5, GROUND, o.getZ() + 0.5, java.util.Set.of(), 270, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && Math.abs(mc.player.getX() - (o.getX() + 2.5)) < 0.01, 100);
		long planks = oakPlanks(s, o);
		Map<BlockPos, String> blocks = roofRim(o, roof);
		List<BlockPos> rim = new ArrayList<>(blocks.keySet());
		List<BlockPos> slabs = between(o.offset(6, roof + 1, -3), o.offset(12, roof + 1, 3));
		slabs.forEach(pos -> blocks.put(pos, "spruce_slab[type=bottom]"));
		Api.Response[] built = new Api.Response[1];
		long ticks = buildWatching(s, "roof-rim-from-up-high", blocks, built);
		Check.that(built[0].ok() && built[0].data().get("skipped").getAsInt() == 0, "the rim and the slabs: %s", built[0].json());
		Check.equal("rim missing", missing(s, rim, Blocks.SPRUCE_STAIRS), List.of());
		Check.equal("slabs missing", missing(s, slabs, Blocks.SPRUCE_SLAB), List.of());
		// 2661 and 2704 ticks while the first pillar (for the rim) looked round for the roof's top only at its first stop, then
		// stalled 7 high and came down, and a second pillar from the ground went up for the roof; 2146 once neither happened
		Check.that(ticks <= 2400, "took %d ticks", ticks);
		s.ctx.waitTicks(40);
		Check.equal("climbing blocks left standing", oakPlanks(s, o), planks);
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(y < GROUND + 0.5, "left up high: y %.1f", y);
		s.clearAround(16);
	}

	/**
	 * Down into a closed room from its roof: a stone room seven across (four high inside, no door) with a hole in its
	 * ceiling beside the north wall, the bot standing on the roof, a plan of three planks on the floor along the south
	 * wall. Every way down from the roof is a drop of five. Walking there fails (nothing placed); the job's worker gets
	 * down as a player would, on blocks put down to step on against the wall, places the planks, never falls more than
	 * three blocks and is not hurt, and takes its steps away again.
	 */
	static void stepDownIntoRoom(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		BlockPos c = s.area.offset(6, 0, 0);
		s.fill(Blocks.STONE, c.offset(-3, -1, -3), c.offset(3, 4, 3));
		s.fill(Blocks.AIR, c.offset(-2, 0, -2), c.offset(2, 3, 2));
		BlockPos hole = c.offset(0, 4, -2);
		s.setBlocks(Blocks.AIR, hole);
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 16), new ItemStack(Items.COBBLESTONE, 16), new ItemStack(Items.BREAD, 4));
		s.standOn(c.offset(2, 4, 0));
		List<BlockPos> spots = List.of(c.offset(-1, 0, 2), c.offset(0, 0, 2), c.offset(1, 0, 2));
		Api.Response walk = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":20000}", PiAgentClientGameTests.Scenarios.posJson(c));
		Check.that(!walk.ok(), "walked down into the room without placing anything: %s", walk.json());
		StringBuilder plan = new StringBuilder("[");
		for (BlockPos spot : spots) {
			plan.append(box(spot, spot, "\"block\":\"oak_planks\"")).append(',');
		}
		plan.setLength(plan.length() - 1);
		plan.append(']');
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"room\",\"plan\":%s}", plan);
		Check.that(begin.ok(), "begin the job: %s", begin.json());
		long after = s.lastEventSeq();
		double fallen = 0;
		java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater("{\"type\":\"build\",\"job\":true,\"timeoutMs\":120000}");
		while (!pending.isDone()) {
			fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("step-down-into-room: {}", built.json());
		Check.that(fallen <= 3.5, "fell %.1f blocks: %s", fallen, built.json());
		JsonObject hurt = s.findEvent(after, "hurt");
		Check.that(hurt == null, "hurt getting down: %s; %s", hurt, built.json());
		Check.that(built.ok() && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0, "place every plank: %s", built.json());
		Check.equal("planks missing", missing(s, spots, Blocks.OAK_PLANKS), List.of());
		s.ctx.waitTicks(40);
		long cobble = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-6, 0, -6), c.offset(6, 8, 6)).filter(p -> !spots.contains(p)
			&& (srv.overworld().getBlockState(p).is(Blocks.COBBLESTONE) || srv.overworld().getBlockState(p).is(Blocks.OAK_PLANKS))).count());
		Check.equal("steps left standing", cobble, 0L);
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		// move_to with dig: true down into the room from the roof: on steps, not through the roof or the walls
		s.command("kill @e[type=minecraft:item]");
		s.setBlocks(Blocks.AIR, spots.toArray(BlockPos[]::new));
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 16), new ItemStack(Items.BREAD, 4));
		s.standOn(c.offset(2, 4, 0));
		after = s.lastEventSeq();
		fallen = 0;
		pending = s.api.actLater("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"dig\":true,\"timeoutMs\":60000}", PiAgentClientGameTests.Scenarios.posJson(c.offset(0, 0, 1)));
		while (!pending.isDone()) {
			fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			s.ctx.waitTick();
		}
		Api.Response walked = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("step-down-into-room move_to: {}", walked.json());
		Check.that(walked.ok(), "move_to with dig down into the room: %s", walked.json());
		Check.that(fallen <= 3.5, "fell %.1f blocks: %s", fallen, walked.json());
		Check.that(s.findEvent(after, "hurt") == null, "hurt walking down: %s", walked.json());
		List<BlockPos> shell = new ArrayList<>(between(c.offset(-3, 4, -3), c.offset(3, 4, 3)));
		shell.remove(hole);
		for (BlockPos pos : between(c.offset(-3, 0, -3), c.offset(3, 3, 3))) {
			if (Math.abs(pos.getX() - c.getX()) == 3 || Math.abs(pos.getZ() - c.getZ()) == 3) {
				shell.add(pos);
			}
		}
		Check.equal("roof and walls broken on the way", missing(s, shell, Blocks.STONE), List.of());
		Api.Response cleaned = s.api.act("{\"type\":\"clean_up\",\"radius\":12,\"timeoutMs\":60000}");
		s.ctx.waitTicks(20);
		long left = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-6, 0, -6), c.offset(6, 8, 6)).filter(p -> srv.overworld().getBlockState(p).is(Blocks.OAK_PLANKS)).count());
		Check.equal("steps left standing after clean_up: " + cleaned.message(), left, 0L);
		// and off the roof to the ground outside: on a step against the wall under the edge
		s.command("kill @e[type=minecraft:item]");
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 16), new ItemStack(Items.BREAD, 4));
		s.standOn(c.offset(-2, 4, 0));
		after = s.lastEventSeq();
		fallen = 0;
		pending = s.api.actLater("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"dig\":true,\"timeoutMs\":60000}", PiAgentClientGameTests.Scenarios.posJson(c.offset(-6, 0, 0)));
		while (!pending.isDone()) {
			fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
			s.ctx.waitTick();
		}
		Api.Response off = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("step-down-into-room off the roof: {}", off.json());
		Check.that(off.ok(), "move_to with dig off the roof: %s", off.json());
		Check.that(fallen <= 3.5, "fell %.1f blocks off the roof: %s", fallen, off.json());
		Check.that(s.findEvent(after, "hurt") == null, "hurt getting off the roof: %s", off.json());
		Check.equal("roof and walls broken getting off", missing(s, shell, Blocks.STONE), List.of());
		cleaned = s.api.act("{\"type\":\"clean_up\",\"radius\":12,\"timeoutMs\":60000}");
		s.ctx.waitTicks(20);
		left = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-6, 0, -6), c.offset(6, 8, 6)).filter(p -> srv.overworld().getBlockState(p).is(Blocks.OAK_PLANKS)).count());
		Check.equal("steps left standing outside after clean_up: " + cleaned.message(), left, 0L);
		s.clearAround(12);
	}

	private static String box(BlockPos from, BlockPos to, String rest) {
		return "{\"from\":%s,\"to\":%s,%s}".formatted(PiAgentClientGameTests.Scenarios.posJson(from), PiAgentClientGameTests.Scenarios.posJson(to), rest);
	}

	private static List<BlockPos> between(BlockPos a, BlockPos b) {
		List<BlockPos> list = new ArrayList<>();
		BlockPos.betweenClosed(a, b).forEach(pos -> list.add(pos.immutable()));
		return list;
	}

	/** Standing on a bed in a corner of a room, it walks out of the door like anyone would (stepping off the bed first). */
	static void walkOffBed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area.offset(5, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:oak_planks hollow", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND + 3, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ(), c.getX() - 3, GROUND + 1, c.getZ());
		s.command("setblock %d %d %d minecraft:red_bed[facing=north,part=foot]", c.getX() + 2, GROUND, c.getZ() - 1);
		s.command("setblock %d %d %d minecraft:red_bed[facing=north,part=head]", c.getX() + 2, GROUND, c.getZ() - 2);
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(2, 0, -2)).is(net.minecraft.tags.BlockTags.BEDS), 100);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), c.getX() + 2.5, GROUND + 0.5625, c.getZ() - 1.5, java.util.Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> Math.abs(mc.player.getX() - (c.getX() + 2.5)) < 0.2 && mc.player.onGround(), 100);
		Api.Response out = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":30000}", c.getX() - 7, GROUND, c.getZ());
		Check.that(out.ok(), "walk out from on the bed: %s", out.json());
		// wedged half into a window hole cut in the wall above the bed's head (as it was after putting windows in)
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() + 2, GROUND + 1, c.getZ() - 3, c.getX() + 2, GROUND + 2, c.getZ() - 3);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), c.getX() + 2.49, GROUND + 0.5625, c.getZ() - 2.137, java.util.Set.of(), 0, 0, true));
		s.ctx.waitTicks(20);
		Api.Response wedged = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":40000}", c.getX() - 7, GROUND, c.getZ());
		Check.that(wedged.ok(), "walk out from wedged in the window: %s", wedged.json());
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ() - 3, c.getX() + 3, GROUND + 3, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 3, GROUND - 1, c.getZ() - 3, c.getX() + 3, GROUND - 1, c.getZ() + 3);
		s.command("kill @e[type=minecraft:item]");
	}

	static void buildHut(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.OAK_PLANKS, 16), new ItemStack(Items.STONE_SHOVEL));
		BlockPos corner = s.area.offset(3, 0, -2);
		s.setBlocks(Blocks.DIRT, corner.offset(2, 0, 0));
		List<int[]> blocks = new ArrayList<>();
		List<BlockPos> planks = new ArrayList<>();
		List<BlockPos> doorway = List.of(corner.offset(0, 0, 2), corner.offset(0, 1, 2));
		for (int y = 0; y <= 3; y++) {
			for (int x = 0; x <= 4; x++) {
				for (int z = 0; z <= 4; z++) {
					boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
					BlockPos pos = corner.offset(x, y, z);
					if ((y == 3 || wall) && !doorway.contains(pos)) {
						planks.add(pos);
					}
				}
			}
		}
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":240000,\"blocks\":[");
		for (BlockPos pos : planks) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"oak_planks\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		for (BlockPos pos : doorway) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"air\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString().replace("%", "%%"));
		Check.that(built.ok() && built.data().get("skipped").getAsInt() == 0, "build the hut: %s", built.json());
		Check.equal("planks placed", missing(s, planks, Blocks.OAK_PLANKS), List.of());
		Check.equal("doorway left open", missing(s, doorway, Blocks.AIR), List.of());
		Check.equal("planks left over", s.serverCount(Items.OAK_PLANKS), 80 - planks.size());
		Check.equal("items left lying around", itemsAround(s, corner, 10), 0);

		Api.Response short_ = s.api.act("{\"type\":\"build\",\"blocks\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"stone_bricks\"}]}", corner.getX() - 3, GROUND, corner.getZ());
		Check.that(!short_.ok() && short_.message().contains("not enough materials"), "building without the materials: %s", short_.json());
	}

	/** A floating lantern post: a block 4 up with nothing under it needs a scaffold column, taken away afterwards. */
	static void buildFloating(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.GLASS, 2), new ItemStack(Items.DIRT, 8));
		BlockPos high = s.area.offset(4, 3, 0);
		BlockPos side = high.east();
		Api.Response built = s.api.act("{\"type\":\"build\",\"blocks\":[{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"glass\"},{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"glass\"}]}",
			high.getX(), high.getY(), high.getZ(), side.getX(), side.getY(), side.getZ());
		Check.that(built.ok() && built.data().get("placed").getAsInt() == 2, "build floating glass: %s", built.json());
		Check.equal("glass placed", missing(s, List.of(high, side), Blocks.GLASS), List.of());
		List<BlockPos> column = new ArrayList<>();
		for (int dy = 0; dy < 3; dy++) {
			column.add(s.area.offset(4, dy, 0));
			column.add(s.area.offset(5, dy, 0));
		}
		Check.equal("scaffolding taken down", missing(s, column, Blocks.AIR), List.of());
		Check.equal("dirt carried again", s.serverCount(Items.DIRT), 8);
	}

	/** A cobblestone tower 8 high: the top is out of reach from the ground, so it pillars up beside it and comes back down. */
	static void buildTower(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 8), new ItemStack(Items.DIRT, 16));
		List<BlockPos> tower = new ArrayList<>();
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[");
		for (int dy = 0; dy < 8; dy++) {
			BlockPos pos = s.area.offset(4, dy, 0);
			tower.add(pos);
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"cobblestone\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString().replace("%", "%%"));
		Check.that(built.ok() && built.data().get("placed").getAsInt() == 8, "build the tower: %s", built.json());
		Check.equal("tower blocks placed", missing(s, tower, Blocks.COBBLESTONE), List.of());
		Check.that(s.serverCount(Items.DIRT) == 16, "dirt carried afterwards %d, not 16 (the pillar did not come down): %s", s.serverCount(Items.DIRT), built.json());
		int dirtLeft = s.server.computeOnServer(srv -> {
			int found = 0;
			for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-2, 0, -4), s.area.offset(8, 12, 4))) {
				if (srv.overworld().getBlockState(pos).is(Blocks.DIRT)) {
					found++;
				}
			}
			return found;
		});
		Check.equal("pillar blocks left standing", dirtLeft, 0);
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
	}

	/**
	 * A glass tower 8 high with planks and cobblestone to climb on and a stone pickaxe: the pillar is of the block that
	 * comes down fastest with what is carried (cobblestone with the pickaxe, a quarter of the time planks take by hand).
	 */
	static void buildTowerFastScaffold(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		s.giveOnly(new ItemStack(Items.GLASS, 8), new ItemStack(Items.OAK_PLANKS, 16), new ItemStack(Items.COBBLESTONE, 16), new ItemStack(Items.STONE_PICKAXE));
		List<BlockPos> tower = between(s.area.offset(4, 0, 0), s.area.offset(4, 7, 0));
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[");
		for (BlockPos pos : tower) {
			json.append(entry(pos, "glass")).append(',');
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		BlockPos a = s.area.offset(-4, 0, -6);
		BlockPos b = s.area.offset(10, 12, 6);
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		var pending = s.api.actLater(json.toString().replace("%", "%%"));
		long planksSeen = 0;
		while (!pending.isDone()) {
			planksSeen = Math.max(planksSeen, s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS)).count()));
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
		PiAgentClientGameTests.LOG.info("build-tower-fast-scaffold: {} ticks: {}", ticks, built.json());
		Check.that(built.ok() && built.data().get("placed").getAsInt() == 8, "build the tower: %s", built.json());
		Check.equal("tower blocks placed", missing(s, tower, Blocks.GLASS), List.of());
		Check.equal("planks put up to climb on", planksSeen, 0L);
		long left = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.COBBLESTONE)).count());
		Check.equal("pillar blocks left standing", left, 0L);
		Check.equal("cobblestone carried again", s.serverCount(Items.COBBLESTONE), 16);
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f", y);
	}

	/**
	 * A tall pillar comes down in the time given, and one it is stopped on is said and taken away later (live Dobby
	 * 2026-11-17: a 90 s build timed out up a pillar of planks 15 high at -1193, 73..87, -110, the 15 s it kept to come down
	 * a fifth of what that takes by hand; the result said only "timed out", and the pillar went on the litter list only
	 * when the build stopped). Glass to put on a stone post (not the bot's) 12 high, only planks to climb on and no axe:
	 * three seconds a block to take down at 20 ticks a second. With 25 s it comes down in time, skipping what it has no time left for, and the
	 * pillar is on the litter list while it stands; a build cancelled up its pillar says where and how high it left it,
	 * and clean_up takes it away, the post and the glass the build put on staying.
	 */
	static void buildTallPillarDown(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		s.command("fill %d %d %d %d %d %d minecraft:air", s.area.getX() - 10, GROUND + 15, s.area.getZ() - 10, s.area.getX() + 10, GROUND + 30, s.area.getZ() + 10);
		BlockPos post = s.area.offset(4, 0, 0);
		List<BlockPos> stone = between(post, post.above(11));
		s.setBlocks(Blocks.STONE, stone.toArray(BlockPos[]::new));
		List<BlockPos> top = between(post.above(12), post.above(16));
		s.giveOnly(new ItemStack(Items.GLASS, 10), new ItemStack(Items.OAK_PLANKS, 40));
		BlockPos a = s.area.offset(-8, 0, -8);
		BlockPos b = s.area.offset(10, 30, 8);
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":25000,\"blocks\":[");
		for (BlockPos pos : top) {
			json.append(entry(pos, "glass")).append(',');
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		int earlier = litterCount(s);
		var pending = s.api.actLater(json.toString().replace("%", "%%"));
		long planksSeen = 0;
		int listedSeen = 0;
		int tick = 0;
		while (!pending.isDone()) {
			if (tick++ % 10 == 0) {
				planksSeen = Math.max(planksSeen, s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS)).count()));
				listedSeen = Math.max(listedSeen, litterCount(s) - earlier);
			}
			s.ctx.waitTick();
		}
		Api.Response built = s.api.await(pending);
		PiAgentClientGameTests.LOG.info("build-tall-pillar-down: {} planks up at most, {} listed at most: {}", planksSeen, listedSeen, built.json());
		Check.that(planksSeen >= 5, "it never pillared up: %d planks at most: %s", planksSeen, built.json());
		Check.that(!built.message().startsWith("timed out"), "ran out of time up its pillar: %s", built.json());
		long left = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS)).count());
		Check.equal("pillar blocks left standing", left, 0L);
		Check.that(listedSeen >= 5, "the pillar was not on the litter list while it stood (%d listed at most): %s", listedSeen, built.json());
		Check.equal("the post's stone", missing(s, stone, Blocks.STONE), List.of());
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(Math.abs(y - GROUND) < 0.6, "not back on the ground: y %.2f: %s", y, built.json());
		Check.equal("litter listed here afterwards", litterCount(s) - earlier, 0);

		// cancelled up the pillar: the result says what it left standing, where and how high; clean_up takes it away. The
		// first build may have put up all the glass (a builder that wastes no climbs finishes in its 25 s), so it is taken
		// away again and there is work up there for this one
		s.command("fill %d %d %d %d %d %d minecraft:air", top.get(0).getX(), top.get(0).getY(), top.get(0).getZ(), top.get(top.size() - 1).getX(),
			top.get(top.size() - 1).getY(), top.get(top.size() - 1).getZ());
		s.giveOnly(new ItemStack(Items.GLASS, 10), new ItemStack(Items.OAK_PLANKS, 40));
		var again = s.api.actLater(json.toString().replace("%", "%%").replace("\"timeoutMs\":25000", "\"timeoutMs\":120000"));
		s.ctx.waitFor(mc -> mc.player.getY() >= GROUND + 6 && mc.player.onGround(), 1200);
		Api.Response cancelled = s.api.act("{\"type\":\"cancel\"}");
		Check.that(cancelled.ok(), "cancel: %s", cancelled.json());
		Api.Response stopped = s.api.await(again);
		PiAgentClientGameTests.LOG.info("build-tall-pillar-down: cancelled: {}", stopped.json());
		List<BlockPos> glass = s.server.computeOnServer(srv -> top.stream().filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.GLASS)).toList());
		long standing = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS)).count());
		Check.that(standing >= 5 && stopped.message().contains("left standing what it put up only for itself: a column " + standing + " high at "),
			"the cancelled build does not say the pillar of %d it left: %s", standing, stopped.json());
		Check.equal("listed after the cancel", (long) (litterCount(s) - earlier), standing);
		Api.Response cleaned = s.api.act("{\"type\":\"clean_up\",\"radius\":24,\"timeoutMs\":120000}");
		PiAgentClientGameTests.LOG.info("build-tall-pillar-down: clean_up: {}", cleaned.json());
		Check.that(cleaned.ok(), "clean up: %s", cleaned.json());
		long after = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(a, b).filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS)).count());
		Check.equal("pillar blocks left after clean_up", after, 0L);
		Check.equal("the post's stone after clean_up", missing(s, stone, Blocks.STONE), List.of());
		Check.equal("the build's glass after clean_up", missing(s, glass, Blocks.GLASS), List.of());
	}

	/** How many leftovers the litter list holds (in this world). */
	private static int litterCount(PiAgentClientGameTests.Scenarios s) {
		JsonObject litter = s.api.get("/status").json().getAsJsonObject("litter");
		return litter == null ? 0 : litter.get("count").getAsInt();
	}

	static void findByTag(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos oak = s.area.offset(3, 0, 0);
		BlockPos birch = s.area.offset(6, 0, 2);
		BlockPos gold = s.area.offset(-4, 0, 0);
		s.setBlocks(Blocks.OAK_LOG, oak);
		s.setBlocks(Blocks.BIRCH_LOG, birch);
		s.setBlocks(Blocks.GOLD_BLOCK, gold);
		Api.Response logs = s.api.act("{\"type\":\"find_block\",\"block\":\"#logs\",\"radius\":16,\"count\":5}");
		Check.that(logs.ok(), "find #logs: %s", logs.json());
		JsonArray found = logs.data().getAsJsonArray("blocks");
		Check.equal("logs found", found.size(), 2);
		Check.that(PiAgentClientGameTests.Scenarios.samePos(found.get(0).getAsJsonObject(), oak), "nearest log first: %s", found);
		Api.Response list = s.api.act("{\"type\":\"find_block\",\"block\":\"gold_block, birch_log\",\"radius\":16,\"count\":5}");
		Check.equal("gold and birch found", list.data().getAsJsonArray("blocks").size(), 2);
		Api.Response unknown = s.api.act("{\"type\":\"find_block\",\"block\":\"#not_a_tag\"}");
		Check.that(!unknown.ok() && unknown.message().contains("not_a_tag"), "unknown tag: %s", unknown.json());

		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		s.setBlocks(Blocks.COAL_ORE, s.area.offset(-3, 0, 3));
		s.setBlocks(Blocks.DEEPSLATE_COAL_ORE, s.area.offset(-3, 0, -3));
		Api.Response ore = s.api.act("{\"type\":\"collect_block\",\"block\":\"#coal_ores\",\"count\":2,\"radius\":16,\"timeoutMs\":60000}");
		Check.that(ore.ok() && ore.data().get("collected").getAsInt() == 2, "collect #coal_ores: %s", ore.json());
		Check.equal("coal from both ores", s.serverCount(Items.COAL), 2);
	}

	/** The game's own data, looked up by name: recipes making and using a thing, what drops it, which tool a block needs. */
	static void lookup(PiAgentClientGameTests.Scenarios s) {
		String ingot = lookedUp(s, "iron_ingot");
		Check.that(ingot.contains("smelting raw_iron (furnace, 200 ticks)") && ingot.contains("blasting raw_iron (blast_furnace")
			&& ingot.contains("crafting 3x3 (crafting table): 9 iron_nugget") && ingot.contains("1 iron_block -> 9"), "iron_ingot recipes: %s", ingot);
		Check.that(ingot.matches("(?s).*Used in \\d+ recipes.*bucket \\(crafting: 3 iron_ingot\\).*") && ingot.contains("iron_golem (3-5)"), "iron_ingot uses and drops: %s", ingot);
		String bread = lookedUp(s, "Bread");
		Check.that(bread.contains("crafting 3x1 (crafting table): 3 wheat; rows \"###\" (#=wheat)"), "bread: %s", bread);
		String obsidian = lookedUp(s, "minecraft:obsidian");
		Check.that(obsidian.contains("(item, block)") && obsidian.contains("hardness 50") && obsidian.contains("mined fastest with a pickaxe")
			&& obsidian.matches("(?s).*drops nothing unless mined with a pickaxe, not [^.]*stone or iron\\..*") && obsidian.contains("Mined, it drops: obsidian"), "obsidian: %s", obsidian);
		String torch = lookedUp(s, "torch");
		Check.that(torch.contains("1 coal or charcoal + 1 stick -> 4; rows \"X\",\"#\"") && torch.contains("drops when mined with any tool or by hand"), "torch: %s", torch);
		String ore = lookedUp(s, "iron_ore");
		Check.that(ore.contains("drops nothing unless mined with a pickaxe, not gold or wooden") && ore.contains("raw_iron (without silk touch; more with fortune)"), "iron_ore: %s", ore);
		String unknown = lookedUp(s, "iron ingots");
		Check.that(unknown.startsWith("Nothing called iron_ingots") && unknown.contains("iron_ingot"), "a name that is nothing: %s", unknown);
	}

	private static String lookedUp(PiAgentClientGameTests.Scenarios s, String name) {
		Api.Response answer = s.api.act("{\"type\":\"lookup\",\"name\":\"%s\"}", name);
		Check.that(answer.ok(), "lookup %s: %s", name, answer.json());
		PiAgentClientGameTests.LOG.info("lookup {}:\n{}", name, answer.message());
		return answer.message();
	}

	/** Blocks placed the right way round: stairs, a log on its side, a top slab, a door, a bed (two entries, one bed), a furnace. */
	static void buildOriented(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.OAK_STAIRS, 2), new ItemStack(Items.OAK_LOG, 2), new ItemStack(Items.OAK_SLAB, 1), new ItemStack(Items.OAK_DOOR, 1),
			new ItemStack(Items.BED.pick(net.minecraft.world.item.DyeColor.RED), 1), new ItemStack(Items.FURNACE, 1), new ItemStack(Items.DIRT, 8));
		BlockPos base = s.area.offset(3, 0, -3);
		// something to put the slab against, at the side
		s.setBlocks(Blocks.STONE, base.offset(6, 1, 0));
		record Entry(BlockPos pos, String block) {
		}
		List<Entry> entries = List.of(
			new Entry(base, "oak_stairs[facing=north]"),
			new Entry(base.offset(1, 0, 0), "oak_stairs[facing=east,half=top]"),
			new Entry(base.offset(2, 0, 0), "oak_log[axis=x]"),
			new Entry(base.offset(3, 0, 0), "oak_log[axis=z]"),
			new Entry(base.offset(5, 1, 0), "oak_slab[type=top]"),
			new Entry(base.offset(0, 0, 3), "oak_door[facing=south]"),
			new Entry(base.offset(2, 0, 3), "red_bed"),
			new Entry(base.offset(3, 0, 3), "red_bed"),
			new Entry(base.offset(5, 0, 3), "furnace[facing=west]"));
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[");
		for (Entry entry : entries) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"},".formatted(entry.pos().getX(), entry.pos().getY(), entry.pos().getZ(), entry.block()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString().replace("%", "%%"));
		Check.that(built.ok() && built.data().get("skipped").getAsInt() == 0, "build oriented blocks: %s", built.json());
		List<String> wrong = s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			List<String> found = new ArrayList<>();
			for (Entry entry : entries) {
				String state = net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(level.getBlockState(entry.pos()));
				String block = entry.block().replaceAll("\\[.*", "");
				String[] properties = entry.block().contains("[") ? entry.block().replaceAll(".*\\[|]", "").split(",") : new String[0];
				boolean ok = state.startsWith("minecraft:" + block);
				for (String property : properties) {
					ok &= state.contains(property);
				}
				if (!ok) {
					found.add(entry.block() + " -> " + state);
				}
			}
			return found;
		});
		Check.equal("blocks not as wanted", wrong, List.of());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(base.offset(0, 1, 3)).is(Blocks.OAK_DOOR)), "no upper half of the door");
		var bed = s.server.computeOnServer(srv -> srv.overworld().getBlockState(base.offset(3, 0, 3)));
		Check.that(bed.is(Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED)) && bed.getValue(net.minecraft.world.level.block.BedBlock.PART) == net.minecraft.world.level.block.state.properties.BedPart.HEAD,
			"the bed's head is not on the second spot: %s", bed);
		Check.equal("beds used", 1 - s.serverCount(Items.BED.pick(net.minecraft.world.item.DyeColor.RED)), 1);
		Check.equal("dirt back after the temporary supports", s.serverCount(Items.DIRT), 8);
	}

	/** The last block of a box seals the player in: it opens a way out, steps out, and closes the box again from outside. */
	static void buildNotShutIn(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 8), new ItemStack(Items.STONE_PICKAXE));
		List<BlockPos> box = new ArrayList<>();
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				for (int dy = 0; dy <= 3; dy++) {
					boolean wall = Math.abs(dx) == 2 || Math.abs(dz) == 2;
					if (wall || dy == 3) {
						box.add(s.area.offset(dx, dy, dz));
					}
				}
			}
		}
		BlockPos gap = s.area.offset(2, 1, 0);
		s.setBlocks(Blocks.COBBLESTONE, box.stream().filter(pos -> !pos.equals(gap)).toArray(BlockPos[]::new));
		StringBuilder json = new StringBuilder("{\"type\":\"build\",\"timeoutMs\":120000,\"blocks\":[");
		for (BlockPos pos : box) {
			json.append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"cobblestone\"},".formatted(pos.getX(), pos.getY(), pos.getZ()));
		}
		json.setLength(json.length() - 1);
		json.append("]}");
		Api.Response built = s.api.act(json.toString().replace("%", "%%"));
		Check.that(built.ok(), "close the box: %s", built.json());
		Check.equal("box blocks missing", missing(s, box, Blocks.COBBLESTONE), List.of());
		BlockPos at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).blockPosition());
		boolean inside = Math.abs(at.getX() - s.area.getX()) < 2 && Math.abs(at.getZ() - s.area.getZ()) < 2;
		Check.that(!inside, "shut inside the box at %s: %s", at.toShortString(), built.json());
	}

	/** No furnace around, one carried: put it down, smelt, and take it back. */
	static void smeltPlacesFurnace(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.RAW_IRON, 1), new ItemStack(Items.COAL, 1), new ItemStack(Items.FURNACE), new ItemStack(Items.STONE_PICKAXE));
		Api.Response smelted = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":1,\"timeoutMs\":60000}");
		Check.that(smelted.ok() && smelted.data().has("placedFurnace"), "smelt with a carried furnace: %s", smelted.json());
		Check.equal("iron ingots", s.serverCount(Items.IRON_INGOT), 1);
		Check.equal("furnace back in the inventory", s.serverCount(Items.FURNACE), 1);
		int furnaces = s.server.computeOnServer(srv -> {
			int found = 0;
			for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-4, -1, -4), s.area.offset(4, 2, 4))) {
				if (srv.overworld().getBlockState(pos).is(Blocks.FURNACE)) {
					found++;
				}
			}
			return found;
		});
		Check.equal("furnaces left standing", furnaces, 0);
	}

	/**
	 * At the bottom of a 1x1 shaft (as collect_block leaves it after digging down to ore), with no crafting table or
	 * furnace near, the carried ones go over the head against the shaft's walls, as a player puts them, and are taken back
	 * (benches 11-14: 23 "no free spot with ground beside the NPC" / "no room to place the one carried"). Before, a spot
	 * two blocks off behind the shaft's wall was taken, out of sight: the table was put and dug up through the wall and
	 * its drop left lying outside.
	 */
	static void craftAndSmeltInShaft(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		List<BlockPos> walls = new java.util.ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-1, 0, -1), s.area.offset(1, 3, 1))) {
			if (pos.getX() != s.area.getX() || pos.getZ() != s.area.getZ()) {
				walls.add(pos.immutable());
			}
		}
		s.setBlocks(Blocks.STONE, walls.toArray(BlockPos[]::new));
		s.giveOnly(new ItemStack(Items.CRAFTING_TABLE), new ItemStack(Items.OAK_PLANKS, 3), new ItemStack(Items.STICK, 2), new ItemStack(Items.FURNACE),
			new ItemStack(Items.RAW_IRON, 1), new ItemStack(Items.COAL, 1));
		// put to work mid-jump (as after walking into the shaft's wall to pick something up): it lands before choosing the spot
		s.ctx.waitFor(mc -> mc.player.onGround(), 100);
		s.ctx.runOnClient(mc -> mc.player.jumpFromGround());
		Api.Response crafted = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\",\"count\":1,\"timeoutMs\":60000}");
		Check.that(crafted.ok(), "craft at the bottom of a shaft: %s", crafted.json());
		Check.equal("wooden pickaxes", s.serverCount(Items.WOODEN_PICKAXE), 1);
		Check.that(s.serverCount(Items.CRAFTING_TABLE) == 1, "crafting table taken back: %s", crafted.json());
		// picking up the table's drop it can walk into the shaft's wall and jump, so it may still be in the air here (it was
		// in 3 of 8 runs; once the smelt began before it landed and found no room)
		s.ctx.waitFor(mc -> mc.player.onGround(), 100);
		s.ctx.runOnClient(mc -> mc.player.jumpFromGround());
		Api.Response smelted = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":1,\"timeoutMs\":60000}");
		Check.that(smelted.ok() && smelted.data().has("placedFurnace"), "smelt at the bottom of a shaft: %s", smelted.json());
		Check.equal("iron ingots", s.serverCount(Items.IRON_INGOT), 1);
		Check.equal("furnace taken back", s.serverCount(Items.FURNACE), 1);
		s.setBlocks(Blocks.AIR, walls.toArray(BlockPos[]::new));
		s.giveOnly();
	}
	/**
	 * container_contents on a furnace lists its input, fuel and output, as a player opening it sees them (benches: 21
	 * "furnace ... is not a storage container", the agent looking whether its smelting was done).
	 */
	static void furnaceContents(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos at = s.area.offset(2, 0, 1);
		s.setBlocks(Blocks.FURNACE, at);
		s.server.runOnServer(srv -> {
			if (srv.overworld().getBlockEntity(at) instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace) {
				furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
				furnace.setItem(2, new ItemStack(Items.IRON_INGOT, 3));
			}
		});
		Api.Response listed = s.api.act("{\"type\":\"container_contents\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", at.getX(), at.getY(), at.getZ());
		Check.that(listed.ok(), "list the furnace: %s", listed.json());
		String items = listed.data().getAsJsonObject("container").getAsJsonArray("items").toString();
		Check.that(items.contains("\"name\":\"minecraft:raw_iron\"") && items.contains("\"role\":\"input\"") && items.contains("\"name\":\"minecraft:iron_ingot\"")
			&& items.contains("\"role\":\"output\"") && !items.contains("\"role\":\"fuel\""), "furnace items: %s", items);
		s.setBlocks(Blocks.AIR, at);
	}

	/** Smelting at a spot where there is no furnace yet, carrying one: it is put down there and stays (the agent chose the spot). */
	static void smeltAtSpot(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.RAW_IRON, 1), new ItemStack(Items.COAL, 1), new ItemStack(Items.FURNACE), new ItemStack(Items.STONE_PICKAXE));
		BlockPos spot = s.area.offset(2, 0, 2);
		Api.Response smelted = s.api.act("{\"type\":\"smelt\",\"item\":\"raw_iron\",\"count\":1,\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}",
			spot.getX(), spot.getY(), spot.getZ());
		Check.that(smelted.ok(), "smelt at a chosen spot: %s", smelted.json());
		Check.equal("iron ingots", s.serverCount(Items.IRON_INGOT), 1);
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(spot).is(Blocks.FURNACE)), "no furnace at the chosen spot");
	}

	/** The hut as the model plans it: a raised dirt floor, two-high plank walls, a roof, a doorway of air and a door in it. */
	static void buildHutWithDoor(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.OAK_PLANKS, 64), new ItemStack(Items.DIRT, 32), new ItemStack(Items.OAK_DOOR, 1));
		BlockPos c = s.area.offset(3, 0, -2);
		String json = ("{\"type\":\"build\",\"timeoutMs\":180000,\"blocks\":[%s]}").formatted(String.join(",", hutBlocks(c)));
		Api.Response built = s.api.act(json.replace("%", "%%"));
		Check.that(built.ok() && built.data().get("skipped").getAsInt() == 0, "build the hut with a door: %s", built.json());
		BlockPos door = c.offset(1, 1, 0);
		var lower = s.server.computeOnServer(srv -> srv.overworld().getBlockState(door));
		var upper = s.server.computeOnServer(srv -> srv.overworld().getBlockState(door.above()));
		Check.that(lower.is(Blocks.OAK_DOOR) && upper.is(Blocks.OAK_DOOR), "no door in the doorway: %s / %s (%s)", lower, upper, built.json());
		BlockPos at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).blockPosition());
		boolean inside = at.getX() > c.getX() && at.getX() < c.getX() + 3 && at.getZ() > c.getZ() && at.getZ() < c.getZ() + 3;
		Check.that(!inside, "ended inside the hut at %s", at.toShortString());
	}

	/** Floor y0 dirt 4x4, walls y1-2 planks, roof y3 planks, doorway air at (1,1..2,0) then a door facing north there. */
	private static List<String> hutBlocks(BlockPos c) {
		List<String> blocks = new ArrayList<>();
		for (int x = 0; x <= 3; x++) {
			for (int z = 0; z <= 3; z++) {
				blocks.add(entry(c.offset(x, 0, z), "dirt"));
				for (int y = 1; y <= 2; y++) {
					if (x == 0 || x == 3 || z == 0 || z == 3) {
						blocks.add(entry(c.offset(x, y, z), "oak_planks"));
					}
				}
				blocks.add(entry(c.offset(x, 3, z), "oak_planks"));
			}
		}
		blocks.add(entry(c.offset(1, 1, 0), "air"));
		blocks.add(entry(c.offset(1, 2, 0), "air"));
		blocks.add(entry(c.offset(1, 1, 0), "oak_door[facing=north]"));
		return blocks;
	}

	private static String entry(BlockPos pos, String block) {
		return "{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"}".formatted(pos.getX(), pos.getY(), pos.getZ(), block);
	}
	/** The positions that do not hold {@code block} on the server, relative to nothing (absolute). */
	static List<String> missing(PiAgentClientGameTests.Scenarios s, List<BlockPos> positions, Block block) {
		return s.server.computeOnServer(srv -> positions.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(block))
			.map(pos -> pos.toShortString() + "=" + srv.overworld().getBlockState(pos).getBlock()).toList());
	}

	private static int itemsAround(PiAgentClientGameTests.Scenarios s, BlockPos pos, double radius) {
		s.ctx.waitTicks(3);
		return s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(radius), ItemEntity::isAlive).size());
	}
}
