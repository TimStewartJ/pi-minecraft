package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.PowerParticleOption;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownLingeringPotion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** The guardian's other reflexes: wearing the best armor, getting out of lava and water, keeping away from ledges. */
final class Hazards {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Hazards() {
	}

	/** Armor in the inventory goes on while idle, the better piece winning per slot. */
	static void wearArmor(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.LEATHER_HELMET), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.GOLDEN_BOOTS), new ItemStack(Items.DIAMOND_BOOTS));
		s.server.waitFor(srv -> {
			ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
			return npc.getItemBySlot(EquipmentSlot.HEAD).is(Items.LEATHER_HELMET) && npc.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE)
				&& npc.getItemBySlot(EquipmentSlot.FEET).is(Items.DIAMOND_BOOTS);
		}, 400);
		Check.equal("golden boots still in the inventory", s.serverCount(Items.GOLDEN_BOOTS), 1);
	}

	/** Dropped in a lava pool: out onto dry ground at once, alive. */
	static void escapeLava(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		List<BlockPos> pool = new ArrayList<>();
		for (int dx = 2; dx <= 6; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				pool.add(s.area.offset(dx, -1, dz));
			}
		}
		s.setBlocks(Blocks.LAVA, pool.toArray(BlockPos[]::new));
		int deaths = s.deaths();
		s.command("effect give %s minecraft:resistance 60 1 true", PiAgentClientGameTests.NPC);
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			double x = s.area.getX() + 4.5;
			double z = s.area.getZ() + 0.5;
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), x, GROUND - 1, z, Set.of(), 0, 0, true));
			JsonObject ended = s.waitForGuardianEnd(after, 700);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isInLava()), "still in the lava: %s", ended);
			// no water near: it stays clear of the lava until the fire on it is out, and only then says it is safe
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isOnFire()), "said safe while still burning: %s", ended);
			Check.that(ended.get("summary").getAsString().contains("until the fire on it went out"), "summary: %s", ended);
		});
		s.command("effect clear %s", PiAgentClientGameTests.NPC);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.setBlocks(Blocks.GRASS_BLOCK, pool.toArray(BlockPos[]::new));
	}

	/**
	 * Dropped in the west end of a lava pool with a pool of water a few blocks west of it: out of the lava, and on into
	 * the water to put out the fire on it, and only then safe.
	 */
	static void escapeLavaToWater(PiAgentClientGameTests.Scenarios s) {
		escapeLavaToDouse(s, false);
	}

	/**
	 * The same with a cauldron of water a few blocks west instead of the pool: out of the lava, it gets into the cauldron
	 * (a level of its water goes on the fire) rather than burn on for seconds.
	 */
	static void escapeLavaToCauldron(PiAgentClientGameTests.Scenarios s) {
		escapeLavaToDouse(s, true);
	}

	private static void escapeLavaToDouse(PiAgentClientGameTests.Scenarios s, boolean cauldron) {
		s.goToArea();
		s.giveOnly();
		List<BlockPos> pool = new ArrayList<>();
		for (int dx = 2; dx <= 6; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				pool.add(s.area.offset(dx, -1, dz));
			}
		}
		BlockPos[] water = cauldron ? new BlockPos[] {s.area.offset(-2, 0, 0)} : new BlockPos[] {s.area.offset(-2, -1, -1), s.area.offset(-2, -1, 0), s.area.offset(-2, -1, 1)};
		s.setBlocks(Blocks.LAVA, pool.toArray(BlockPos[]::new));
		if (cauldron) {
			s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(water[0],
				Blocks.WATER_CAULDRON.defaultBlockState().setValue(net.minecraft.world.level.block.LayeredCauldronBlock.LEVEL, 3)));
			s.waitForBlock(water[0], Blocks.WATER_CAULDRON);
		} else {
			s.setBlocks(Blocks.WATER, water);
		}
		int deaths = s.deaths();
		s.command("effect give %s minecraft:resistance 60 1 true", PiAgentClientGameTests.NPC);
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			double x = s.area.getX() + 2.5;
			double z = s.area.getZ() + 0.5;
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), x, GROUND - 1, z, Set.of(), 90, 0, true));
			JsonObject ended = s.waitForGuardianEnd(after, 400);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isInLava()), "still in the lava: %s", ended);
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isOnFire()), "said safe while still burning: %s", ended);
			if (cauldron) {
				net.minecraft.world.level.block.state.BlockState state = s.server.computeOnServer(srv -> srv.overworld().getBlockState(water[0]));
				PiAgentClientGameTests.LOG.info("out of the lava to a cauldron: {} after {} s, the cauldron {}", ended.get("summary").getAsString(), ended.get("seconds"), state);
				Check.that(state.is(Blocks.WATER_CAULDRON) && state.getValue(net.minecraft.world.level.block.LayeredCauldronBlock.LEVEL) < 3,
					"did not get into the cauldron (%s): %s", state, ended);
				Check.that(ended.get("seconds").getAsDouble() <= 8, "took %s s (the fire from lava burns 15 s): %s", ended.get("seconds"), ended);
			} else {
				Check.that(ended.get("summary").getAsString().contains("put out the fire on it in the water"), "summary: %s", ended);
			}
		});
		s.command("effect clear %s", PiAgentClientGameTests.NPC);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.setBlocks(Blocks.GRASS_BLOCK, pool.toArray(BlockPos[]::new));
		s.setBlocks(cauldron ? Blocks.AIR : Blocks.GRASS_BLOCK, water);
	}

	/**
	 * A lava bucket emptied onto the grass right beside it: it first steps to where the lava's spread (3 blocks across
	 * level ground) cannot reach it, pours, says where the lava went, and is never in the lava or on fire while it
	 * spreads.
	 */
	static void pourLavaStandsClear(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(8);
		s.giveOnly(new ItemStack(Items.LAVA_BUCKET));
		BlockPos ground = s.area.offset(1, -1, 0);
		BlockPos cell = ground.above();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		try {
			Api.Response poured = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"lava_bucket\",\"face\":\"up\",\"timeoutMs\":30000}",
				PiAgentClientGameTests.Scenarios.posJson(ground));
			Check.that(poured.ok(), "pour the lava: %s", poured.json());
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getFluidState(cell).isSource()), "no lava source at %s", cell);
			// lava creeps a block every 30 game ticks: watch it spread as far as it goes
			boolean touched = false;
			for (int i = 0; i < 80 && !touched; i++) {
				touched = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isInLava() || PiAgentClientGameTests.Scenarios.npc(srv).isOnFire());
				s.ctx.waitTicks(2);
			}
			Check.that(!touched, "the lava reached it: %s; poured: %s", s.api.get("/status").json(), poured.json());
			Check.that(s.findEvent(after, "guardian_started") == null, "it had to escape: %s", s.findEvent(after, "guardian_started"));
			Check.equal("deaths", s.deaths(), deaths);
			JsonObject info = Check.notNull(poured.data().getAsJsonObject("poured"), "no poured in %s", poured.json());
			JsonObject source = info.get("source").isJsonObject() ? info.getAsJsonObject("source") : null;
			Check.that(source != null && source.get("x").getAsInt() == cell.getX() && source.get("y").getAsInt() == cell.getY() && source.get("z").getAsInt() == cell.getZ(),
				"the lava source is not reported at %s: %s", cell, poured.json());
			Check.that(!info.get("reachesYou").getAsBoolean() && !poured.message().contains("can reach where you stand"), "its spread reaches the body: %s", poured.json());
			PiAgentClientGameTests.LOG.info("poured: {}", poured.json());
		} finally {
			s.clearAround(8);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		}
	}

	/**
	 * The shape of three lava deaths while casting obsidian: walled into one cell (obsidian at feet and head height on
	 * all four sides, nothing to build with), told to empty a lava bucket onto the top of the ground block two south
	 * and one east. Every line from its eyes to that face first meets the wall south of its head, whose north face
	 * opens onto its own head cell: the bucket would put the lava there. It must not pour, keep the bucket, and say
	 * where the lava would have gone.
	 */
	static void pourLavaAimBlocked(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(8);
		s.giveOnly(new ItemStack(Items.LAVA_BUCKET));
		BlockPos[] walls = {s.area.offset(-1, 0, 0), s.area.offset(-1, 1, 0), s.area.offset(1, 0, 0), s.area.offset(1, 1, 0),
			s.area.offset(0, 0, -1), s.area.offset(0, 1, -1), s.area.offset(0, 0, 1), s.area.offset(0, 1, 1)};
		s.setBlocks(Blocks.OBSIDIAN, walls);
		BlockPos ground = s.area.offset(1, -1, 2);
		BlockPos head = s.area.above();
		int deaths = s.deaths();
		s.command("effect give %s minecraft:fire_resistance 120 0 true", PiAgentClientGameTests.NPC);
		try {
			java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater(
				"{\"type\":\"activate_block\",\"position\":%s,\"item\":\"lava_bucket\",\"face\":\"up\",\"timeoutMs\":30000}", PiAgentClientGameTests.Scenarios.posJson(ground));
			boolean touched = false;
			while (!pending.isDone()) {
				touched |= s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isInLava());
				s.ctx.waitTick();
			}
			Api.Response poured = s.api.await(pending);
			PiAgentClientGameTests.LOG.info("pour with the aim blocked: {}", poured.json());
			for (int i = 0; i < 40 && !touched; i++) {
				touched = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isInLava());
				s.ctx.waitTick();
			}
			List<BlockPos> lava = s.server.computeOnServer(srv -> {
				List<BlockPos> found = new ArrayList<>();
				for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-4, -1, -4), s.area.offset(4, 3, 5))) {
					if (srv.overworld().getFluidState(pos).isSource()) {
						found.add(pos.immutable());
					}
				}
				return found;
			});
			Check.that(lava.isEmpty(), "lava was poured, sources at %s (its head is at %s): %s", lava, head, poured.json());
			Check.that(!touched, "it was in lava: %s", poured.json());
			Check.that(!poured.ok(), "said it poured: %s", poured.json());
			Check.equal("lava buckets kept", s.serverCount(Items.LAVA_BUCKET), 1);
			String at = head.getX() + " " + head.getY() + " " + head.getZ();
			Check.that(poured.message().contains(at), "the refusal does not say the lava would go to %s, its head: %s", at, poured.json());
			// use_item on the block aims the same way
			Api.Response used = s.api.act("{\"type\":\"use_item\",\"item\":\"lava_bucket\",\"block\":%s,\"timeoutMs\":30000}", PiAgentClientGameTests.Scenarios.posJson(ground));
			PiAgentClientGameTests.LOG.info("use_item with the aim blocked: {}", used.json());
			Check.that(!used.ok() && used.message().contains(at), "use_item did not refuse saying the lava would go to %s: %s", at, used.json());
			Check.equal("lava buckets kept after use_item", s.serverCount(Items.LAVA_BUCKET), 1);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getFluidState(head).isEmpty()), "use_item poured lava at its head");
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.command("effect clear %s", PiAgentClientGameTests.NPC);
			s.clearAround(8);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		}
	}

	/** Put down in the middle of a burning patch of netherrack (a fire that never goes out): it steps out, alive. */
	static void escapeFire(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		List<BlockPos> ground = new ArrayList<>();
		List<BlockPos> flames = new ArrayList<>();
		for (int dx = 2; dx <= 6; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				ground.add(s.area.offset(dx, -1, dz));
				flames.add(s.area.offset(dx, 0, dz));
			}
		}
		s.setBlocks(Blocks.NETHERRACK, ground.toArray(BlockPos[]::new));
		s.setBlocks(Blocks.FIRE, flames.toArray(BlockPos[]::new));
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			double x = s.area.getX() + 4.5;
			double z = s.area.getZ() + 0.5;
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), x, GROUND, z, Set.of(), 0, 0, true));
			JsonObject ended = s.waitForGuardianEnd(after, 400);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(s.server.computeOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				return !srv.overworld().getBlockState(npc.blockPosition()).is(Blocks.FIRE);
			}), "still standing in the fire: %s", ended);
		});
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.setBlocks(Blocks.AIR, flames.toArray(BlockPos[]::new));
		s.setBlocks(Blocks.GRASS_BLOCK, ground.toArray(BlockPos[]::new));
	}

	/**
	 * Set alight standing idle on dry grass with no water about, a water bucket carried (a sword in hand): it empties the
	 * bucket at its feet, the fire is out within 1.5 s, and it takes the water back up (the bucket full again, no water
	 * left on the ground).
	 */
	static void douseBucket(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.WATER_BUCKET));
		int deaths = s.deaths();
		try {
			s.atNormalSpeed(() -> {
				long after = s.lastEventSeq();
				int out = ticksAlight(s, 120, null);
				JsonObject ended = s.waitForGuardianEnd(after, 200);
				// flowing water left by a source taken back drains away within a second or two
				s.ctx.waitTicks(40);
				List<BlockPos> wet = waterAround(s, 4);
				int full = s.serverCount(Items.WATER_BUCKET);
				int empty = s.serverCount(Items.BUCKET);
				PiAgentClientGameTests.LOG.info("douse with a bucket: fire out after {} ticks, water buckets {}, empty buckets {}, water left {}, ended {}", out, full, empty, wet, ended);
				Check.that(out >= 0 && out <= 30, "the fire on it burned %d ticks (-1: over 120) with a water bucket carried", out);
				Check.that(full == 1 && empty == 0, "the water was not taken back up: %d water buckets, %d empty", full, empty);
				Check.that(wet.isEmpty(), "water left on the ground at %s", wet);
			});
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			clearWater(s, 4);
		}
	}

	/**
	 * Set alight with a cauldron of water 4 blocks off (nothing else to put it out with): it gets into the cauldron (a
	 * level of its water goes on the fire) and the fire is out within 2.5 s.
	 */
	static void douseCauldron(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD));
		BlockPos cauldron = s.area.offset(4, 0, 0);
		s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(cauldron,
			Blocks.WATER_CAULDRON.defaultBlockState().setValue(net.minecraft.world.level.block.LayeredCauldronBlock.LEVEL, 3)));
		s.waitForBlock(cauldron, Blocks.WATER_CAULDRON);
		int deaths = s.deaths();
		try {
			s.atNormalSpeed(() -> {
				int out = ticksAlight(s, 120, null);
				s.ctx.waitTicks(5);
				net.minecraft.world.level.block.state.BlockState state = s.server.computeOnServer(srv -> srv.overworld().getBlockState(cauldron));
				int level = state.is(Blocks.WATER_CAULDRON) ? state.getValue(net.minecraft.world.level.block.LayeredCauldronBlock.LEVEL) : 0;
				PiAgentClientGameTests.LOG.info("douse in a cauldron: fire out after {} ticks, the cauldron {} (water level {}), at {}", out, state, level,
					s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position()));
				Check.that(out >= 0 && out <= 50, "the fire on it burned %d ticks (-1: over 120) with a cauldron of water 4 blocks off", out);
				Check.that(level < 3, "the cauldron's water was not used (level %d, %s): the fire went out some other way", level, state);
			});
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			s.setBlocks(Blocks.AIR, cauldron);
		}
	}

	/** Set alight with powder snow 3 blocks off (nothing else to put it out with): it steps in and the fire is out within 2.5 s. */
	static void dousePowderSnow(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD));
		BlockPos snow = s.area.offset(3, 0, 0);
		s.setBlocks(Blocks.POWDER_SNOW, snow);
		int deaths = s.deaths();
		try {
			s.atNormalSpeed(() -> {
				int out = ticksAlight(s, 120, null);
				PiAgentClientGameTests.LOG.info("douse in powder snow: fire out after {} ticks, at {}", out,
					s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position()));
				Check.that(out >= 0 && out <= 50, "the fire on it burned %d ticks (-1: over 120) with powder snow 3 blocks off", out);
			});
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			s.setBlocks(Blocks.AIR, snow);
		}
	}

	/**
	 * Raining, set alight under a small roof (open sky 2 blocks off), a water bucket carried: it steps out into the rain,
	 * which puts the fire out, and never empties the bucket (nothing to take back up, no water put down).
	 */
	static void douseRainKeepsBucket(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.WATER_BUCKET));
		List<BlockPos> roof = new ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				roof.add(s.area.offset(dx, 2, dz));
			}
		}
		s.setBlocks(Blocks.STONE, roof.toArray(BlockPos[]::new));
		int deaths = s.deaths();
		try {
			s.command("weather rain");
			BlockPos open = s.area.offset(2, 0, 0);
			s.server.waitFor(srv -> srv.overworld().isRainingAt(open), 200);
			s.ctx.waitFor(mc -> mc.level.isRainingAt(open) && !mc.level.isRainingAt(s.area) && !mc.level.isRainingAt(s.area.above()), 200);
			s.atNormalSpeed(() -> {
				boolean[] poured = {false};
				int out = ticksAlight(s, 120, () -> poured[0] |= s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getInventory().countItem(Items.WATER_BUCKET) != 1));
				s.ctx.waitTicks(20);
				List<BlockPos> wet = waterAround(s, 4);
				PiAgentClientGameTests.LOG.info("douse in the rain: fire out after {} ticks, bucket emptied {}, water put down {}, at {}", out, poured[0], wet,
					s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position()));
				Check.that(out >= 0 && out <= 40, "the fire on it burned %d ticks (-1: over 120) with the rain 2 blocks off", out);
				Check.that(!poured[0] && wet.isEmpty(), "emptied its bucket with the rain 2 blocks off (water put down: %s)", wet);
			});
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.command("weather clear");
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			clearWater(s, 4);
			s.setBlocks(Blocks.AIR, roof.toArray(BlockPos[]::new));
		}
	}

	/**
	 * Sets it alight (8 s of fire, server side) where it stands and counts the ticks until the fire on it is out; -1 if it
	 * still burns after {@code maxTicks}. {@code each} (if any) runs every tick meanwhile.
	 */
	private static int ticksAlight(PiAgentClientGameTests.Scenarios s, int maxTicks, Runnable each) {
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).igniteForSeconds(8));
		for (int t = 0; t < maxTicks; t++) {
			if (each != null) {
				each.run();
			}
			if (!s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isOnFire())) {
				return t;
			}
			s.ctx.waitTick();
		}
		return -1;
	}

	/** Water (source or flowing) on the server within {@code radius} of the area, from the ground's top block to head height. */
	private static List<BlockPos> waterAround(PiAgentClientGameTests.Scenarios s, int radius) {
		return s.server.computeOnServer(srv -> {
			List<BlockPos> wet = new ArrayList<>();
			for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-radius, -1, -radius), s.area.offset(radius, 1, radius))) {
				if (!srv.overworld().getFluidState(pos).isEmpty()) {
					wet.add(pos.immutable());
				}
			}
			return wet;
		});
	}

	private static void clearWater(PiAgentClientGameTests.Scenarios s, int radius) {
		BlockPos a = s.area.offset(-radius, 0, -radius);
		BlockPos b = s.area.offset(radius, 1, radius);
		s.command("fill %d %d %d %d %d %d minecraft:air replace minecraft:water", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
	}

	/**
	 * Left pressed against a cactus with nothing to do (benches: green-dye, after digging the one above it, was pricked to
	 * death in 15 s while it crafted): it steps away from it after a prick or two and is not pricked again.
	 */
	static void stepOffCactus(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos cactus = s.area.offset(2, 0, 0);
		s.setBlocks(Blocks.SAND, cactus.below());
		s.setBlocks(Blocks.CACTUS, cactus);
		s.atNormalSpeed(() -> {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(20f));
			long after = s.lastEventSeq();
			// its box against the cactus's side (1/16 in from its block's), as walking into it leaves it
			double x = cactus.getX() + 0.0625 - 0.3;
			double z = cactus.getZ() + 0.5;
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), x, GROUND, z, Set.of(), 90, 0, true));
			s.ctx.waitTicks(100);
			int pricks = 0;
			for (com.google.gson.JsonElement e : s.api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
				JsonObject event = e.getAsJsonObject();
				if (event.get("type").getAsString().equals("hurt") && event.get("cause").getAsString().equals("cactus")) {
					pricks++;
				}
			}
			double maxX = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getBoundingBox().maxX);
			Check.that(pricks >= 1 && pricks <= 3 && maxX < cactus.getX(), "pricked %d times in 5 s, its side at x %.3f (the cactus's block starts at %d)", pricks, maxX, cactus.getX());
		});
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(20f));
		s.setBlocks(Blocks.AIR, cactus);
		s.setBlocks(Blocks.GRASS_BLOCK, cactus.below());
	}

	/**
	 * A cloud of instant damage put down where it stands, as a dragon's fireball leaves one (radius 3 growing to 7 over
	 * 30 s, 6 damage a second to whatever stands in it, harmless for its first second): it steps out before the cloud has
	 * hurt it more than once, stays out as the cloud grows, and the report says it got out of a harmful cloud.
	 */
	static void escapeHarmfulCloud(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		s.combatNight();
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			UUID cloud = breathCloud(s);
			watchCloud(s, cloud, after, 300, 14);
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/** A cloud as a dragon's fireball leaves one, at the NPC's feet wherever it stands; its id. */
	static UUID breathCloud(PiAgentClientGameTests.Scenarios s) {
		return s.server.computeOnServer(srv -> {
			ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
			AreaEffectCloud breath = new AreaEffectCloud(srv.overworld(), npc.getX(), npc.getY(), npc.getZ());
			breath.setCustomParticle(PowerParticleOption.create(ParticleTypes.DRAGON_BREATH, 1.0f));
			breath.setRadius(3.0f);
			breath.setDuration(600);
			breath.setRadiusPerTick((7.0f - 3.0f) / 600);
			breath.setPotionDurationScale(0.25f);
			breath.addEffect(new MobEffectInstance(MobEffects.INSTANT_DAMAGE, 1, 1));
			srv.overworld().addFreshEntity(breath);
			return breath.getUUID();
		});
	}

	/**
	 * A lingering potion of strong harming thrown (by a player or a dispenser) breaks beside it: a cloud of radius 3 that
	 * hurts 6 a second once it has settled for half a second. It steps out before the cloud has hurt it more than once.
	 */
	static void escapeLingeringCloud(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		s.combatNight();
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				ItemStack potion = PotionContents.createItemStack(Items.LINGERING_POTION, Potions.STRONG_HARMING);
				ThrownLingeringPotion thrown = new ThrownLingeringPotion(srv.overworld(), npc.getX() + 1.0, npc.getY() + 0.6, npc.getZ(), potion);
				thrown.setDeltaMovement(0, -0.3, 0);
				srv.overworld().addFreshEntity(thrown);
			});
			UUID[] cloud = new UUID[1];
			for (int waited = 0; waited < 100 && cloud[0] == null; waited++) {
				s.ctx.waitTick();
				cloud[0] = s.server.computeOnServer(srv -> {
					for (var entity : srv.overworld().getAllEntities()) {
						if (entity instanceof AreaEffectCloud found && found.distanceTo(PiAgentClientGameTests.Scenarios.npc(srv)) < 4) {
							return found.getUUID();
						}
					}
					return null;
				});
			}
			Check.notNull(cloud[0], "the thrown potion left no cloud");
			watchCloud(s, cloud[0], after, 300, 14);
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * Watches the NPC and a harmful cloud for {@code ticks}: out of it within 3 s and not back in, health never below
	 * {@code minHealth}, and a guardian report says it got out of a harmful cloud. Removes the cloud.
	 */
	static void watchCloud(PiAgentClientGameTests.Scenarios s, UUID cloud, long after, int ticks, float minHealth) {
		// out: 10 ticks in a row out of it (in the air over it, mid-jump, its disc does not touch the body, and does again when it lands)
		int out = -1;
		int run = 0;
		int backIn = 0;
		float lowest = 20;
		try {
			for (int t = 0; t < ticks; t++) {
				s.ctx.waitTick();
				boolean in = s.server.computeOnServer(srv -> {
					ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
					if (!(srv.overworld().getEntity(cloud) instanceof AreaEffectCloud found)) {
						return false;
					}
					double dx = npc.getX() - found.getX();
					double dz = npc.getZ() - found.getZ();
					return npc.getBoundingBox().intersects(found.getBoundingBox()) && dx * dx + dz * dz <= found.getRadius() * found.getRadius();
				});
				lowest = Math.min(lowest, s.npcHealth());
				if (!in) {
					if (++run == 10 && out < 0) {
						out = t - 9;
					}
				} else {
					if (out >= 0 && run > 0) {
						backIn++;
					}
					run = 0;
				}
				if (t % 20 == 0) {
					PiAgentClientGameTests.LOG.info("cloud {}: in {}, health {}, guardian {}", t, in, s.npcHealth(), s.guardianState());
				}
			}
		} finally {
			s.server.runOnServer(srv -> {
				if (srv.overworld().getEntity(cloud) instanceof AreaEffectCloud found) {
					found.discard();
				}
			});
		}
		java.util.List<String> summaries = new ArrayList<>();
		for (int waited = 0; waited < 600 && !s.guardianState().equals("idle"); waited += 10) {
			s.ctx.waitTicks(10);
		}
		for (var e : s.api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
			if (e.getAsJsonObject().get("type").getAsString().equals("guardian_ended")) {
				summaries.add(e.getAsJsonObject().get("summary").getAsString());
			}
		}
		Check.that(out >= 0 && out <= 60, "still in the cloud (out after %d ticks, back in %d times); health %.1f; %s", out, backIn, s.npcHealth(), summaries);
		Check.equal("times back in the cloud", backIn, 0);
		Check.that(lowest >= minHealth, "down to health %.1f; %s", lowest, summaries);
		Check.that(summaries.stream().anyMatch(summary -> summary.contains("had to get out of a harmful cloud")), "no report says it got out of a harmful cloud: %s", summaries);
	}

	/**
	 * A harmful cloud hanging over the ground west of it (as one left on top of a pillar it got down from), its underside
	 * above a body walking under it and below one jumping, and three zombies coming from the east with nothing to fight
	 * them with: it runs west, under the cloud, never into it (the sprint's jumps stop under it).
	 */
	static void fleeUnderHarmfulCloud(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(16);
		s.giveOnly(new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.combatNight();
		int deaths = s.deaths();
		UUID cloud = s.server.computeOnServer(srv -> {
			AreaEffectCloud breath = new AreaEffectCloud(srv.overworld(), s.area.getX() - 5.5, GROUND + 2.2, s.area.getZ() + 0.5);
			breath.setCustomParticle(PowerParticleOption.create(ParticleTypes.DRAGON_BREATH, 1.0f));
			breath.setRadius(4.0f);
			breath.setDuration(600);
			breath.setPotionDurationScale(0.25f);
			breath.addEffect(new MobEffectInstance(MobEffects.INSTANT_DAMAGE, 1, 1));
			srv.overworld().addFreshEntity(breath);
			return breath.getUUID();
		});
		int[] in = {0};
		java.util.Set<String> states = new java.util.LinkedHashSet<>();
		try {
			s.atNormalSpeed(() -> {
				s.spawn(EntityTypes.ZOMBIE, 4, 0, null);
				s.spawn(EntityTypes.ZOMBIE, 5, 2, null);
				s.spawn(EntityTypes.ZOMBIE, 5, -2, null);
				for (int t = 0; t < 200 && s.deaths() == deaths; t++) {
					s.ctx.waitTick();
					states.add(s.guardianState());
					boolean inside = s.server.computeOnServer(srv -> {
						ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
						if (!(srv.overworld().getEntity(cloud) instanceof AreaEffectCloud found)) {
							return false;
						}
						double dx = npc.getX() - found.getX();
						double dz = npc.getZ() - found.getZ();
						return npc.getBoundingBox().intersects(found.getBoundingBox()) && dx * dx + dz * dz <= found.getRadius() * found.getRadius();
					});
					in[0] += inside ? 1 : 0;
				}
			});
		} finally {
			s.server.runOnServer(srv -> {
				if (srv.overworld().getEntity(cloud) instanceof AreaEffectCloud found) {
					found.discard();
				}
			});
		}
		double x = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getX());
		PiAgentClientGameTests.LOG.info("flee under a cloud: {} ticks in it, states {}, x {} (cloud at {})", in[0], states, x, s.area.getX() - 5.5);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(states.contains("flee"), "never ran: %s", states);
		Check.that(x < s.area.getX() - 2, "did not run west, toward the cloud and under it: x %.1f", x);
		Check.equal("ticks in the cloud", in[0], 0);
	}

	/**
	 * Beside a fire rather than in it, its body (wider than a block) reaching into the burning block: that burns too, so
	 * it steps away.
	 */
	static void escapeFireEdge(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos rack = s.area.offset(4, -1, 0);
		BlockPos flame = s.area.offset(4, 0, 0);
		s.setBlocks(Blocks.NETHERRACK, rack);
		s.setBlocks(Blocks.FIRE, flame);
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			// standing in the block west of the fire, right at its edge: the body's box reaches 0.2 blocks into the fire
			double x = s.area.getX() + 3.9;
			double z = s.area.getZ() + 0.5;
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), x, GROUND, z, Set.of(), 90, 0, true));
			JsonObject ended = s.waitForGuardianEnd(after, 400);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(ended.get("summary").getAsString().contains("got out of the fire"), "summary: %s", ended);
		});
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.setBlocks(Blocks.AIR, flame);
		s.setBlocks(Blocks.GRASS_BLOCK, rack);
	}

	/**
	 * In a lava lake (one deep, flush with the ground) cut in two by a one-wide strip of grass, two blocks from the strip:
	 * it gets out onto the strip and stays there, instead of carrying on over it into the lava on the other side (the
	 * soul-sand ridges between lava in the Nether).
	 */
	static void escapeLavaOntoStrip(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos a = s.area.offset(-5, -1, -5);
		BlockPos b = s.area.offset(5, -1, 5);
		s.command("fill %d %d %d %d %d %d minecraft:lava", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", s.area.getX(), a.getY(), a.getZ(), s.area.getX(), b.getY(), b.getZ());
		s.waitForBlock(s.area.offset(2, -1, 0), Blocks.LAVA);
		s.waitForBlock(s.area.offset(0, -1, 3), Blocks.GRASS_BLOCK);
		int deaths = s.deaths();
		s.command("effect give %s minecraft:resistance 60 1 true", PiAgentClientGameTests.NPC);
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 2.5, GROUND - 1, s.area.getZ() + 0.5, Set.of(), 0, 0, true));
			int[] lava = watchLava(s, after, 400);
			JsonObject ended = s.findEvent(after, "guardian_ended");
			Check.notNull(ended, "the guardian did not finish");
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.equal("times it went into the lava (the first time is the drop)", lava[0], 1);
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isInLava()), "still in the lava: %s", ended);
		});
		s.command("effect clear %s", PiAgentClientGameTests.NPC);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
	}

	/**
	 * Deep in a lava pool walled by a rim a block higher than the lava (too high to climb out of the lava), with one gap
	 * where the ground is level with it on the far side: it swims to the gap rather than at the nearest bit of dry ground
	 * it cannot climb onto. Fire resistance: this is about finding the way out, not about the damage.
	 */
	static void escapeLavaPastHighShore(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() - 5, GROUND - 4, c.getZ() - 5, c.getX() + 5, GROUND, c.getZ() + 5);
		s.command("fill %d %d %d %d %d %d minecraft:lava", c.getX() - 3, GROUND - 3, c.getZ() - 3, c.getX() + 3, GROUND - 1, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ() - 3, c.getX() + 3, GROUND, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() + 4, GROUND, c.getZ() - 1, c.getX() + 5, GROUND, c.getZ() + 1);
		s.waitForBlock(c.offset(0, -1, 0), Blocks.LAVA);
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(4, 0, 0)).isAir() && mc.level.getBlockState(c.offset(0, 0, 0)).isAir() && mc.level.getBlockState(c.offset(-4, 0, 0)).is(Blocks.STONE), 200);
		int deaths = s.deaths();
		s.command("effect give %s minecraft:fire_resistance 120 0 true", PiAgentClientGameTests.NPC);
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), c.getX() - 1.5, GROUND - 2, c.getZ() + 0.5, Set.of(), 0, 0, true));
			watchLava(s, after, 700);
			JsonObject ended = s.findEvent(after, "guardian_ended");
			Check.notNull(ended, "the guardian did not get it out within 35 s; status %s", s.api.get("/status").json().get("guardian"));
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isInLava()), "still in the lava: %s", ended);
		});
		s.command("effect clear %s", PiAgentClientGameTests.NPC);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", c.getX() - 5, GROUND - 4, c.getZ() - 5, c.getX() + 5, GROUND - 2, c.getZ() + 5);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 5, GROUND - 1, c.getZ() - 5, c.getX() + 5, GROUND - 1, c.getZ() + 5);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 5, GROUND, c.getZ() - 5, c.getX() + 5, GROUND, c.getZ() + 5);
	}

	/**
	 * Fighting a zombie with a lava pool (two deep, flush with the ground) behind it, and knocked back hard into the
	 * lava mid-fight: it gets out at once, finishes the fight and lives.
	 */
	static void fightKnockedIntoLava(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_HELMET),
			new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		BlockPos a = s.area.offset(2, -2, -3);
		BlockPos b = s.area.offset(7, -1, 3);
		s.command("fill %d %d %d %d %d %d minecraft:lava", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.waitForBlock(s.area.offset(4, -1, 0), Blocks.LAVA);
		s.combatNight();
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			UUID zombie = s.spawn(EntityTypes.ZOMBIE, -6, 0, null);
			for (int waited = 0; waited < 400 && !"fight".equals(s.guardianState()); waited += 2) {
				s.ctx.waitTicks(2);
			}
			Check.equal("guardian state before the knock", s.guardianState(), "fight");
			s.ctx.waitTicks(10);
			// a hard knock east, a block and a half into the pool (the client moves its own player, as with a real hit); kept up for
			// a few ticks so a swing of its own in the same tick (which slows a sprinting player) does not cancel it
			for (int tick = 0; tick < 3; tick++) {
				boolean first = tick == 0;
				s.ctx.runOnClient(mc -> mc.player.setDeltaMovement((s.area.getX() + 3.5 - mc.player.getX()) / 7, first ? 0.42 : mc.player.getDeltaMovement().y, 0));
				s.ctx.waitTick();
			}
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isInLava(), 100);
			JsonObject ended = s.waitForGuardianEnd(after, 1600);
			Check.that(!ended.get("outcome").getAsString().equals("died"), "died: %s", ended);
			Check.that(ended.get("summary").getAsString().contains("lava mid-fight"), "the summary does not say it got out of the lava: %s", ended);
			s.ctx.waitTicks(40);
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isInLava()), "still in the lava: %s", ended);
			Check.that(!s.alive(zombie), "the zombie is still alive: %s", ended);
		});
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
		Check.equal("deaths", s.deaths(), deaths);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY() - 1, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), b.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
	}

	/**
	 * Digging obsidian beside a lava pool (one deep, flush with the ground), knocked into the pool mid-dig: it gets out
	 * and on to where there is no lava in or beside the cells its body is in (out at the pool's edge, a slip or a knock
	 * puts it straight back in), and the dig ends interrupted, saying so. Fire resistance: this is about where it ends
	 * up, not about the damage.
	 */
	static void escapeLavaMovesClear(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		s.giveOnly(new ItemStack(Items.DIAMOND_PICKAXE));
		BlockPos c = s.area;
		BlockPos a = c.offset(2, -1, -2);
		BlockPos b = c.offset(5, -1, 2);
		BlockPos obsidian = c.offset(1, 0, -1);
		s.command("fill %d %d %d %d %d %d minecraft:lava", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.waitForBlock(c.offset(3, -1, 0), Blocks.LAVA);
		s.setBlocks(Blocks.OBSIDIAN, obsidian);
		s.standOn(c.offset(1, -1, 0));
		int deaths = s.deaths();
		s.command("effect give %s minecraft:fire_resistance 120 0 true", PiAgentClientGameTests.NPC);
		try {
			s.atNormalSpeed(() -> {
				long after = s.lastEventSeq();
				var dig = s.api.actLater("{\"type\":\"dig_block\",\"position\":%s,\"pickup\":false,\"timeoutMs\":60000}", PiAgentClientGameTests.Scenarios.posJson(obsidian));
				s.ctx.waitTicks(20);
				// a knock east, a block and a half into the pool, as in fight-knocked-into-lava
				for (int tick = 0; tick < 3; tick++) {
					boolean first = tick == 0;
					s.ctx.runOnClient(mc -> mc.player.setDeltaMovement((c.getX() + 3.5 - mc.player.getX()) / 7, first ? 0.42 : mc.player.getDeltaMovement().y, 0));
					s.ctx.waitTick();
				}
				s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isInLava(), 100);
				Api.Response dug = s.api.await(dig);
				PiAgentClientGameTests.LOG.info("dig: {}", dug.json());
				Check.that(!dug.ok() && dug.data().has("interruptedBy") && dug.message().contains("in lava"), "the dig was not interrupted by the lava: %s", dug.json());
				JsonObject ended = s.waitForGuardianEnd(after, 600);
				Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
				// where it stood when it said so (the pool does not change): the cells its body was in, and those beside them
				JsonObject at = ended.getAsJsonObject("position");
				double x = at.get("x").getAsDouble();
				double z = at.get("z").getAsDouble();
				int y = (int)Math.floor(at.get("y").getAsDouble() + 0.01);
				BlockPos lava = s.server.computeOnServer(srv -> {
					for (int bx = (int)Math.floor(x - 0.3); bx <= (int)Math.floor(x + 0.3); bx++) {
						for (int bz = (int)Math.floor(z - 0.3); bz <= (int)Math.floor(z + 0.3); bz++) {
							for (int dy = -1; dy <= 1; dy++) {
								for (int[] d : new int[][] {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
									BlockPos pos = new BlockPos(bx + d[0], y + dy, bz + d[1]);
									if (srv.overworld().getFluidState(pos).is(net.minecraft.tags.FluidTags.LAVA)) {
										return pos;
									}
								}
							}
						}
					}
					return null;
				});
				Check.that(lava == null, "said safe with lava at %s in or beside where it stood: %s", lava, ended);
			});
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.command("effect clear %s", PiAgentClientGameTests.NPC);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			s.clearAround(10);
		}
	}
	/**
	 * Watches the NPC (server side) until the guardian's next {@code guardian_ended} or {@code ticks}: how many times it
	 * went into lava, and for how many ticks it was in it.
	 */
	private static int[] watchLava(PiAgentClientGameTests.Scenarios s, long after, int ticks) {
		int[] lava = {0, 0};
		boolean was = false;
		for (int waited = 0; waited <= ticks && s.findEvent(after, "guardian_ended") == null; waited += 2) {
			boolean in = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).isInLava());
			if (in && !was) {
				lava[0]++;
			}
			if (in) {
				lava[1] += 2;
			}
			was = in;
			s.ctx.waitTicks(2);
		}
		PiAgentClientGameTests.LOG.info("lava: went in {} time(s), {} ticks in it", lava[0], lava[1]);
		return lava;
	}

	/** At the bottom of a pond, nearly out of air: up and out before drowning. */
	/**
	 * Short of breath in the middle of a wide lake, no shore within reach of a swim: it comes up for air, and once its
	 * breath is back it hands the body back instead of treading water until the reflex gives up.
	 */
	static void afloatFarFromShore(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos a = s.area.offset(-26, -3, -26);
		BlockPos b = s.area.offset(26, -1, 26);
		s.command("fill %d %d %d %d %d %d minecraft:water", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
		s.waitForBlock(s.area.offset(0, -3, 0), Blocks.WATER);
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), s.area.getX() + 0.5, GROUND - 3, s.area.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(90);
			});
			JsonObject ended = s.waitForGuardianEnd(after, 900);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(Double.parseDouble(ended.get("seconds").toString()) < 30, "took %s s", ended.get("seconds"));
		});
		Check.equal("deaths", s.deaths(), deaths);
		s.command("fill %d %d %d %d %d %d minecraft:dirt", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY() - 1, b.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), b.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
	}

	/**
	 * A cave full of water under a stone hill, its only way out the one-wide shaft straight up (the shaft it fell down),
	 * and a dry pocket nearer as the crow flies but behind rock: low on air, it swims the way the water goes, up the
	 * shaft, rather than at the pocket.
	 */
	static void drowningInFloodedCave(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		floodedCave(s);
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), s.area.getX() - 1.5, GROUND + 1, s.area.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(90);
			});
			JsonObject ended = s.waitForGuardianEnd(after, 900);
			Check.that(!ended.get("outcome").getAsString().equals("died"), "drowned in the cave: %s", ended);
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isUnderWater()), "still under water: %s", ended);
		});
		Check.equal("deaths", s.deaths(), deaths);
		clearFloodedCave(s);
	}

	/**
	 * A stone hill (offsets -7..4, 0..10, -4..4 from the area) with a cave full of water inside (-3..3, 1..5, -3..3), a
	 * one-wide shaft from the cave's roof up through the top at 0, 6..10, 0, and a dry two-high pocket at -6, 1..2, 0
	 * walled off from the cave.
	 */
	static void floodedCave(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() - 7, GROUND, c.getZ() - 4, c.getX() + 4, GROUND + 10, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:water", c.getX() - 3, GROUND + 1, c.getZ() - 3, c.getX() + 3, GROUND + 5, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX(), GROUND + 6, c.getZ(), c.getX(), GROUND + 10, c.getZ());
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 6, GROUND + 1, c.getZ(), c.getX() - 6, GROUND + 2, c.getZ());
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(0, 5, 0)).is(Blocks.WATER) && mc.level.getBlockState(c.offset(0, 10, 0)).isAir(), 600);
	}

	static void clearFloodedCave(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 7, GROUND, c.getZ() - 4, c.getX() + 4, GROUND + 12, c.getZ() + 4);
		s.command("kill @e[type=minecraft:item]");
	}

	/**
	 * Under the ice of a frozen pond (water two deep under a lid of ice, no air anywhere under it) and low on air: it
	 * breaks the ice above its head and comes up, as a player would.
	 */
	static void drowningUnderIce(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area.offset(4, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() - 4, GROUND - 1, c.getZ() - 4, c.getX() + 4, GROUND + 3, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:water", c.getX() - 3, GROUND, c.getZ() - 3, c.getX() + 3, GROUND + 1, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:ice", c.getX() - 3, GROUND + 2, c.getZ() - 3, c.getX() + 3, GROUND + 2, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 4, GROUND + 3, c.getZ() - 4, c.getX() + 4, GROUND + 3, c.getZ() + 4);
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(0, 2, 0)).is(Blocks.ICE) && mc.level.getBlockState(c.offset(0, 1, 0)).is(Blocks.WATER), 600);
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), c.getX() + 0.5, GROUND, c.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(90);
			});
			JsonObject ended = s.waitForGuardianEnd(after, 900);
			Check.that(!ended.get("outcome").getAsString().equals("died") && !ended.get("outcome").getAsString().equals("gave_up"), "under the ice: %s", ended);
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isUnderWater()), "still under water: %s", ended);
		});
		Check.equal("deaths", s.deaths(), deaths);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 4, GROUND, c.getZ() - 4, c.getX() + 4, GROUND + 3, c.getZ() + 4);
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", c.getX() - 4, GROUND - 1, c.getZ() - 4, c.getX() + 4, GROUND - 1, c.getZ() + 4);
	}

	/**
	 * A one-wide tunnel through a stone hill, flooded two deep with a one-high gap of air under its roof and sealed at
	 * both ends (an aquifer it dug into); dry ground lies just outside, behind rock. Low on air at the bottom: it comes
	 * up into the gap and, its breath back, hands the body back at once (saying where the dry ground is) instead of
	 * bobbing toward the ground it cannot reach until the 90 s limit; sinking again, it leaves the agent's turn alone
	 * until the air runs low again.
	 */
	static void breathInAirGap(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		floodedTunnel(s, true);
		breathBackAndHold(s);
		clearFloodedTunnel(s);
	}

	/**
	 * The same tunnel flooded to its roof, no air anywhere it can swim to, a stone pickaxe carried: it digs out the
	 * block over its head, comes up into the hole for air and hands back with its breath back, rather than holding the
	 * body for 90 s.
	 */
	static void floodedTunnelDigsUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		floodedTunnel(s, false);
		breathBackAndHold(s);
		clearFloodedTunnel(s);
	}

	/**
	 * The same tunnel flooded to its roof and nothing carried to dig the stone with: low on air and not yet hurt, it
	 * hands back at once with no way out, saying where the nearest air is; once the air has run out it takes the body
	 * again (drowning protection: digging by hand is all that is left).
	 */
	static void floodedTunnelNoWayOut(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		floodedTunnel(s, false);
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), s.area.getX() + 0.5, GROUND + 1, s.area.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(90);
			});
			JsonObject ended = s.waitForGuardianEnd(after, 200);
			Check.equal("outcome", ended.get("outcome").getAsString(), "no_way_out");
			Check.that(ended.get("seconds").getAsDouble() < 5, "held the body %s s: %s", ended.get("seconds"), ended);
			Check.that(ended.has("nearestAir") && ended.get("summary").getAsString().contains("nearest air"), "no nearest air: %s", ended);
			long endedSeq = ended.get("seq").getAsLong();
			JsonObject again = null;
			for (int waited = 0; waited < 200 && again == null; waited += 5) {
				s.ctx.waitTicks(5);
				again = s.findEvent(endedSeq, "guardian_started");
			}
			Check.that(again != null, "did not act again once the air ran out");
			long againSeq = again.get("seq").getAsLong();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), s.area.getX() + 0.5, GROUND + 6, s.area.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(npc.getMaxAirSupply());
			});
			s.waitForGuardianEnd(againSeq, 200);
		});
		Check.equal("deaths", s.deaths(), deaths);
		clearFloodedTunnel(s);
	}

	private static void breathBackAndHold(PiAgentClientGameTests.Scenarios s) {
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), s.area.getX() + 0.5, GROUND + 1, s.area.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(90);
			});
			JsonObject ended = s.waitForGuardianEnd(after, 600);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(ended.get("seconds").getAsDouble() < 20, "held the body %s s: %s", ended.get("seconds"), ended);
			// sinking back to the bottom with its breath just back: the reflex leaves the body to the agent for now
			long endedSeq = ended.get("seq").getAsLong();
			for (int waited = 0; waited < 220; waited += 10) {
				s.ctx.waitTicks(10);
				JsonObject again = s.findEvent(endedSeq, "guardian_started");
				Check.that(again == null, "took the body again %d ticks after handing back: %s", waited + 10, again);
			}
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * A stone hill (offsets -6..6, 0..5, -3..3 from the area) with a one-wide tunnel inside along x (-4..4, z 0) flooded
	 * at 1..2, the cell above (3) air when {@code gap}, else stone; dry grass ground all round the hill.
	 */
	static void floodedTunnel(PiAgentClientGameTests.Scenarios s, boolean gap) {
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() - 6, GROUND, c.getZ() - 3, c.getX() + 6, GROUND + 5, c.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:water", c.getX() - 4, GROUND + 1, c.getZ(), c.getX() + 4, GROUND + 2, c.getZ());
		if (gap) {
			s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 4, GROUND + 3, c.getZ(), c.getX() + 4, GROUND + 3, c.getZ());
		}
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(0, 2, 0)).is(Blocks.WATER)
			&& mc.level.getBlockState(c.offset(0, 3, 0)).is(gap ? Blocks.AIR : Blocks.STONE), 600);
	}

	static void clearFloodedTunnel(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 6, GROUND, c.getZ() - 3, c.getX() + 6, GROUND + 6, c.getZ() + 3);
		s.command("kill @e[type=minecraft:item]");
	}

	static void escapeDrowning(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		List<BlockPos> pond = new ArrayList<>();
		for (int dx = 2; dx <= 4; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -3; dy <= -1; dy++) {
					pond.add(s.area.offset(dx, dy, dz));
				}
			}
		}
		s.setBlocks(Blocks.WATER, pond.toArray(BlockPos[]::new));
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> {
				ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.teleportTo(srv.overworld(), s.area.getX() + 3.5, GROUND - 3, s.area.getZ() + 0.5, Set.of(), 0, 0, true);
				npc.setAirSupply(90);
			});
			JsonObject ended = s.waitForGuardianEnd(after, 600);
			Check.equal("outcome", ended.get("outcome").getAsString(), "safe");
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isUnderWater()), "still under water: %s", ended);
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * A lake twelve deep in a stone basin, its shore a stone bank level with the water: move_to a spot on the bottom from
	 * the bank gets there (diving, as a player swims down) and says it is under water and how much air is left; move_to
	 * the bank again comes up and climbs out.
	 */
	static void diveToLakeBed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area;
		try {
			lake(s, null);
			diveAndBack(s, c.offset(8, 0, 0), false);
		} finally {
			clearLake(s);
		}
	}

	/**
	 * The same lake frozen over (a sheet of ice one thick on eleven of water): move_to a spot on the bottom says the ice is
	 * in the way and that dig: true breaks through; with dig: true it breaks the ice above the spot, dives, and comes back
	 * up through the hole to the bank.
	 */
	static void diveUnderIce(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area;
		try {
			lake(s, Blocks.ICE);
			diveAndBack(s, c.offset(8, 0, 0), true);
		} finally {
			clearLake(s);
		}
	}

	/**
	 * The same lake under packed ice (broken over water it leaves air, and the water's top too far below the rim to climb
	 * out), with a strip of ice three blocks off: it breaks through the ice rather than the packed ice right over the spot,
	 * swims under the packed ice to the spot, and comes back out through its hole.
	 */
	static void diveUnderPackedIce(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly();
		BlockPos c = s.area;
		try {
			lake(s, Blocks.PACKED_ICE);
			s.fill(Blocks.ICE, c.offset(11, 11, -4), c.offset(12, 11, 4));
			diveAndBack(s, c.offset(8, 0, 0), true);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(c.offset(8, 11, 0)).is(Blocks.PACKED_ICE)), "broke the packed ice over the spot");
		} finally {
			clearLake(s);
		}
	}

	private static void diveAndBack(PiAgentClientGameTests.Scenarios s, BlockPos bed, boolean ice) {
		BlockPos bank = s.area.offset(-1, 12, 0);
		s.standOn(bank.below());
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			if (ice) {
				Api.Response refused = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":40000}", PiAgentClientGameTests.Scenarios.posJson(bed));
				PiAgentClientGameTests.LOG.info("move_to under the ice without dig: {}", refused.json());
				Check.that(!refused.ok() && refused.message().contains("ice") && refused.message().contains("dig: true"),
					"without dig the answer does not say the ice is in the way and dig: true breaks it: %s", refused.json());
			}
			Api.Response down = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"dig\":%s,\"timeoutMs\":40000}",
				PiAgentClientGameTests.Scenarios.posJson(bed), ice);
			PiAgentClientGameTests.LOG.info("move_to the bed: {}", down.json());
			Check.that(down.ok(), "move_to the bed failed: %s", down.json());
			Check.that(down.message().contains("under water") && down.message().contains("air"), "the answer does not say it is under water and its air: %s", down.json());
			Check.that(down.data() != null && down.data().has("air"), "no air in the data: %s", down.json());
			Check.that(!ice || down.message().contains("to go in"), "the answer does not say what it broke to go in: %s", down.json());
			net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
			Check.that(at.distanceTo(net.minecraft.world.phys.Vec3.atBottomCenterOf(bed)) < 1.8, "not at the bed %s: at %s", bed, at);
			Api.Response up = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":40000}", PiAgentClientGameTests.Scenarios.posJson(bank));
			PiAgentClientGameTests.LOG.info("move_to the bank: {}", up.json());
			Check.that(up.ok(), "move_to the bank failed: %s", up.json());
			Check.that(s.server.computeOnServer(srv -> !PiAgentClientGameTests.Scenarios.npc(srv).isInWater()
				&& PiAgentClientGameTests.Scenarios.npc(srv).getY() > GROUND + 11.5), "not out on the bank: %s", up.json());
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * A stone basin (offsets 1..13, 0..11, -5..5 from the area) holding water at 2..12, 0..11, -4..4 (the top layer
	 * {@code lid} instead when there is one), and a stone bank at -3..0, 0..11, -2..2 level with its rim.
	 */
	private static void lake(PiAgentClientGameTests.Scenarios s, net.minecraft.world.level.block.Block lid) {
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() + 1, GROUND, c.getZ() - 5, c.getX() + 13, GROUND + 11, c.getZ() + 5);
		s.command("fill %d %d %d %d %d %d minecraft:stone", c.getX() - 3, GROUND, c.getZ() - 2, c.getX(), GROUND + 11, c.getZ() + 2);
		s.command("fill %d %d %d %d %d %d minecraft:water", c.getX() + 2, GROUND, c.getZ() - 4, c.getX() + 12, GROUND + 11, c.getZ() + 4);
		if (lid != null) {
			s.command("fill %d %d %d %d %d %d %s", c.getX() + 2, GROUND + 11, c.getZ() - 4, c.getX() + 12, GROUND + 11, c.getZ() + 4,
				net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(lid));
		}
		s.ctx.waitFor(mc -> mc.level.getBlockState(c.offset(8, 0, 0)).is(Blocks.WATER) && mc.level.getBlockState(c.offset(8, 11, 0)).is(lid != null ? lid : Blocks.WATER)
			&& mc.level.getBlockState(c.offset(-1, 11, 0)).is(Blocks.STONE), 600);
	}

	private static void clearLake(PiAgentClientGameTests.Scenarios s) {
		BlockPos c = s.area;
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 3, GROUND, c.getZ() - 5, c.getX() + 13, GROUND + 13, c.getZ() + 5);
		s.command("kill @e[type=minecraft:item]");
		s.goToArea();
	}

	/** A zombie on a narrow platform 6 up: the fight is won without falling off the edge. */
	static void fightOnLedge(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		int top = GROUND + 5;
		List<BlockPos> platform = new ArrayList<>();
		for (int dx = -1; dx <= 5; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				platform.add(s.area.offset(dx, 5, dz));
			}
		}
		s.setBlocks(Blocks.STONE, platform.toArray(BlockPos[]::new));
		s.combatNight();
		int deaths = s.deaths();
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), s.area.getX() + 0.5, top + 1, s.area.getZ() + 0.5, Set.of(), 0, 0, true));
		s.ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() > top, 200);
		long after = s.lastEventSeq();
		double[] lowest = {Double.MAX_VALUE};
		UUID zombie = s.server.computeOnServer(srv -> {
			Zombie mob = EntityTypes.ZOMBIE.create(srv.overworld(), EntitySpawnReason.COMMAND);
			mob.snapTo(s.area.getX() + 4.5, top + 1, s.area.getZ() + 0.5, 90, 0);
			mob.setPersistenceRequired();
			srv.overworld().addFreshEntity(mob);
			return mob.getUUID();
		});
		JsonObject ended = null;
		for (int waited = 0; waited <= 1600 && ended == null; waited += 5) {
			lowest[0] = Math.min(lowest[0], s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY()));
			for (var e : s.api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
				if (e.getAsJsonObject().get("type").getAsString().equals("guardian_ended")) {
					ended = e.getAsJsonObject();
				}
			}
			s.ctx.waitTicks(5);
		}
		Check.notNull(ended, "the guardian did not finish the fight");
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(lowest[0] > top + 0.5, "fell off the platform (lowest y %.1f, platform top %d): %s", lowest[0], top + 1, ended);
		Check.that(!s.alive(zombie) || s.server.computeOnServer(srv -> srv.overworld().getEntity(zombie).getY() < top), "the zombie is still up there: %s", ended);
	}
}
