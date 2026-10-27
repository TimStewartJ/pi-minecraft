package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WallTorchBlock;

/**
 * Careful mode (the default: a world that matters) and leaving no mess: what the bot refuses, what mining leaves
 * alone, pillars and leftovers taken away, things got back after dying, worn tools, torches and beds.
 */
final class Tidiness {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Tidiness() {
	}

	/**
	 * Refused in careful mode: gathering building blocks, logs that are not a tree, fire on grass, TNT, hitting a
	 * named animal. Mining stone never breaks the planks shell around one of the stone blocks.
	 */
	static void carefulWorld(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		Check.that(s.api.get("/status").json().get("careful").getAsBoolean(), "careful mode is not on by default");
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.FLINT_AND_STEEL), new ItemStack(Items.TNT, 2), new ItemStack(Items.STONE_SWORD));

		s.setBlocks(Blocks.OAK_PLANKS, s.area.offset(5, 0, -3));
		Api.Response planks = s.api.act("{\"type\":\"collect_block\",\"block\":\"oak_planks\",\"count\":1,\"radius\":16}");
		Check.that(!planks.ok() && planks.message().contains("careful mode"), "collecting planks was not refused: %s", planks.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(s.area.offset(5, 0, -3)).is(Blocks.OAK_PLANKS)), "the planks were taken");

		// a log wall is a building, not a tree
		s.setBlocks(Blocks.OAK_LOG, s.area.offset(-5, 0, 0), s.area.offset(-5, 1, 0));
		Api.Response logs = s.api.act("{\"type\":\"collect_block\",\"block\":\"oak_log\",\"count\":1,\"radius\":16}");
		Check.that(!logs.ok() && logs.message().contains("only from trees"), "collecting logs from a wall was not refused: %s", logs.json());

		BlockPos grass = s.area.offset(3, -1, 3);
		Api.Response fire = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"flint_and_steel\",\"face\":\"up\"}",
			grass.getX(), grass.getY(), grass.getZ());
		Check.that(!fire.ok() && fire.message().contains("no fires"), "lighting grass was not refused: %s", fire.json());
		Check.that(s.server.computeOnServer(srv -> !srv.overworld().getBlockState(grass.above()).is(Blocks.FIRE)), "there is fire on the grass");

		Api.Response tnt = s.place(s.area.offset(2, 0, -2), "tnt");
		Check.that(!tnt.ok() && tnt.message().contains("careful mode"), "placing TNT was not refused: %s", tnt.json());
		Check.equal("TNT carried", s.serverCount(Items.TNT), 2);

		java.util.UUID cowId = s.spawn(EntityTypes.COW, 3, 0, null);
		s.server.runOnServer(srv -> srv.overworld().getEntity(cowId).setCustomName(Component.literal("Daisy")));
		int cow = s.waitForClientEntity("minecraft:cow");
		Api.Response hit = s.api.act("{\"type\":\"attack_entity\",\"entityId\":%d,\"timeoutMs\":10000}", cow);
		Check.that(!hit.ok() && hit.message().contains("Daisy"), "attacking a named cow was not refused: %s", hit.json());
		Check.that(s.alive(cowId), "Daisy was hurt");

		// stone in a planks shell, and stone in the open: only the open one is mined
		BlockPos shut = s.area.offset(8, 0, 4);
		List<BlockPos> shell = new ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dz = -1; dz <= 1; dz++) {
					if (dx != 0 || dy != 0 || dz != 0) {
						shell.add(shut.offset(dx, dy, dz));
					}
				}
			}
		}
		s.setBlocks(Blocks.OAK_PLANKS, shell.toArray(BlockPos[]::new));
		s.setBlocks(Blocks.STONE, shut, s.area.offset(-4, 0, 4));
		Api.Response mined = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":2,\"radius\":16,\"timeoutMs\":60000}");
		List<String> broken = s.server.computeOnServer(srv -> shell.stream().filter(pos -> !srv.overworld().getBlockState(pos).is(Blocks.OAK_PLANKS))
			.map(BlockPos::toShortString).toList());
		Check.that(broken.isEmpty(), "mining broke the planks shell at %s: %s", broken, mined.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(s.area.offset(-4, 0, 4)).isAir()), "the open stone was not mined: %s", mined.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(shut).is(Blocks.STONE)), "the shut-in stone was mined");
	}

	/**
	 * Pillared up away from three zombies; once they are gone (killed by the test), the bot comes back down by itself
	 * and takes the pillar away, picking the dirt up again.
	 */
	static void pillarCleanedUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 16));
		s.combatNight();
		long after = s.lastEventSeq();
		s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
		s.spawn(EntityTypes.ZOMBIE, -5, 4, null);
		s.spawn(EntityTypes.ZOMBIE, 0, -6, null);
		JsonObject ended = s.waitForGuardianEnd(after, 600);
		Check.equal("outcome", ended.get("outcome").getAsString(), "sheltered");
		BlockPos base = s.ctx.computeOnClient(mc -> mc.player.blockPosition()).below(3);
		JsonObject listed = s.api.get("/status").json().getAsJsonObject("litter");
		Check.that(listed != null && listed.getAsJsonArray("nearest").get(0).getAsJsonObject().get("distance").getAsDouble() < 5,
			"the pillar is not listed as litter: %s", listed);
		s.command("kill @e[type=minecraft:zombie]");
		s.ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() < GROUND + 0.5, 2400);
		List<String> left = s.server.computeOnServer(srv -> java.util.stream.IntStream.range(0, 3).mapToObj(base::above)
			.filter(pos -> !srv.overworld().getBlockState(pos).isAir()).map(BlockPos::toShortString).toList());
		s.ctx.waitTicks(100);
		Check.that(left.isEmpty(), "pillar blocks left standing at %s", left);
		Check.that(s.serverCount(Items.DIRT) >= 15, "dirt not picked up again: %d", s.serverCount(Items.DIRT));
		// leftovers of earlier scenarios far away stay listed; none may be left here
		JsonObject litter = s.api.get("/status").json().getAsJsonObject("litter");
		boolean near = litter != null && litter.getAsJsonArray("nearest").asList().stream().anyMatch(entry -> entry.getAsJsonObject().get("distance").getAsDouble() < 24);
		Check.that(!near, "litter still listed here: %s", litter);
	}

	/** Dies carrying things; status says where; pick_up_items there gets them back. */
	static void pickUpAfterDeath(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.COBBLESTONE, 20), new ItemStack(Items.BREAD, 3));
		// respawn a short walk away (the world spawn is far from the scenario areas)
		s.command("spawnpoint %s %d %d %d", PiAgentClientGameTests.NPC, s.area.getX() + 12, GROUND, s.area.getZ());
		s.command("kill %s", PiAgentClientGameTests.NPC);
		s.ctx.waitFor(mc -> mc.player != null && mc.player.isDeadOrDying(), 200);
		s.ctx.waitFor(mc -> mc.player != null && !mc.player.isDeadOrDying() && mc.gui.screen() == null, 400);
		s.ctx.waitTicks(20);
		JsonObject death = s.api.get("/status").json().getAsJsonObject("lastDeath");
		Check.notNull(death, "no lastDeath in the status");
		JsonObject at = death.getAsJsonObject("position");
		Check.that(Math.abs(at.get("x").getAsInt() - s.area.getX()) <= 1 && Math.abs(at.get("z").getAsInt() - s.area.getZ()) <= 1, "lastDeath is not where it died: %s", death);
		Api.Response picked = s.api.act("{\"type\":\"pick_up_items\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":120000}",
			at.get("x").getAsInt(), at.get("y").getAsInt(), at.get("z").getAsInt());
		Check.that(picked.ok(), "pick up after death: %s", picked.json());
		Check.equal("pickaxe back", s.serverCount(Items.IRON_PICKAXE), 1);
		Check.equal("cobblestone back", s.serverCount(Items.COBBLESTONE), 20);
		Check.equal("bread back", s.serverCount(Items.BREAD), 3);
	}

	/** A stone pickaxe with 5 uses left counts as worn out: collecting stone stops at once and says what tool it needs. */
	static void wornToolStops(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		ItemStack worn = new ItemStack(Items.STONE_PICKAXE);
		worn.setDamageValue(worn.getMaxDamage() - 5);
		s.giveOnly(worn);
		s.setBlocks(Blocks.STONE, s.area.offset(3, 0, 0), s.area.offset(3, 1, 0));
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"stone\",\"count\":2,\"radius\":16,\"timeoutMs\":30000}");
		Check.that(!got.ok() && got.data().has("needTool"), "collect with a worn pickaxe: %s", got.json());
		Check.equal("tool needed", got.data().get("needTool").getAsString(), "pickaxe");
		Check.equal("worn tool", got.data().get("worn").getAsString(), "minecraft:stone_pickaxe");
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(s.area.offset(3, 0, 0)).is(Blocks.STONE)), "it mined anyway");
	}

	/** In a dark stone room (no sky, no light), mining with torches carried puts torches down. */
	static void torchWhileMining(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos c = s.area;
		// a closed stone room: no sky light, no block light
		s.command("fill %d %d %d %d %d %d minecraft:stone hollow", c.getX() - 4, GROUND - 1, c.getZ() - 4, c.getX() + 4, GROUND + 3, c.getZ() + 4);
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(4, 3, 4)).is(Blocks.STONE), 1200);
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.TORCH, 8));
		s.setBlocks(Blocks.COAL_ORE, c.offset(3, 0, 3), c.offset(-3, 0, 3), c.offset(-3, 0, -3));
		// the client's light engine catches up with the new roof over a few ticks
		s.ctx.waitFor(mc -> mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, mc.player.blockPosition()) == 0, 1200);
		Api.Response got = s.api.act("{\"type\":\"collect_block\",\"block\":\"coal_ore\",\"count\":3,\"radius\":8,\"timeoutMs\":60000}");
		Check.that(got.ok(), "mine coal in the dark: %s", got.json());
		int torches = s.serverCount(Items.TORCH);
		Check.that(torches < 8, "no torch was put down (still %d)", torches);
		long placed = s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(c.offset(-3, 0, -3), c.offset(3, 2, 3))
			.filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.TORCH)).count());
		Check.that(placed >= 1, "no torch in the room");
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 4, GROUND, c.getZ() - 4, c.getX() + 4, GROUND + 3, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 4, GROUND - 1, c.getZ() - 4, c.getX() + 4, GROUND - 1, c.getZ() + 4);
	}

	/** A torch on the floor and one on a wall; a bed put down and taken back up. */
	static void torchAndBed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.TORCH, 4), new ItemStack(Items.BED.pick(net.minecraft.world.item.DyeColor.RED)));
		BlockPos floor = s.area.offset(2, 0, 2);
		s.placeAndCheck(floor, Blocks.TORCH);
		// against a wall with nothing under it: a wall torch
		BlockPos wall = s.area.offset(-3, 1, 0);
		s.setBlocks(Blocks.STONE, wall);
		BlockPos side = wall.east();
		Api.Response onWall = s.place(side, "torch");
		Check.that(onWall.ok(), "torch on a wall: %s", onWall.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(side).getBlock() instanceof WallTorchBlock), "no wall torch at %s", side);

		BlockPos bed = s.area.offset(0, 0, 4);
		Api.Response placed = s.place(bed, "red_bed");
		Check.that(placed.ok(), "place a bed: %s", placed.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(bed).is(Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED))), "no bed at %s", bed);
		Api.Response taken = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", bed.getX(), bed.getY(), bed.getZ());
		Check.that(taken.ok(), "take the bed back: %s", taken.json());
		Check.equal("bed carried again", s.serverCount(Items.BED.pick(net.minecraft.world.item.DyeColor.RED)), 1);
	}
}
