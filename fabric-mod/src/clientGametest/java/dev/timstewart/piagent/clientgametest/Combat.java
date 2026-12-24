package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * The guardian (the mod's combat reflex) against real mobs at night on normal difficulty: no agent drives these
 * fights, the reflex has to win them on its own. Mobs are spawned server-side without random equipment.
 */
final class Combat {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Combat() {
	}

	/** One zombie, a wooden sword in the inventory: kill it and keep most of the health. */
	static void fightZombie(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.WOODEN_SWORD));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID zombie = s.spawn(EntityTypes.ZOMBIE, 7, 1, null);
		JsonObject ended = s.waitForGuardianEnd(after, 1200);
		Check.that(!s.alive(zombie), "the zombie is still alive: %s", ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.equal("outcome", ended.get("outcome").getAsString(), "won");
		Check.that(ended.getAsJsonObject("killed").has("minecraft:zombie"), "the zombie is not among the kills: %s", ended);
		Check.that(s.npcHealth() >= 10, "health %.1f after one zombie with a sword", s.npcHealth());
		Check.that(s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getMainHandItem().is(Items.WOODEN_SWORD)), "the sword was not used");
	}

	/** A creeper, a stone sword: kill it without letting it explode (no crater, little damage). */
	static void fightCreeper(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID creeper = s.spawn(EntityTypes.CREEPER, 8, 0, null);
		JsonObject ended = s.waitForGuardianEnd(after, 1600);
		Check.that(!s.alive(creeper), "the creeper is still alive: %s", ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.equal("ground blocks blown up", craters(s, 24), 0);
		Check.that(ended.getAsJsonObject("killed").has("minecraft:creeper"), "the creeper exploded or was not killed: %s", ended);
		Check.that(s.npcHealth() >= 14, "health %.1f after a creeper", s.npcHealth());
	}

	/** A skeleton with a bow 12 blocks away, a stone sword: close in and kill it. */
	static void fightSkeleton(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID skeleton = s.spawn(EntityTypes.SKELETON, 12, 0, new ItemStack(Items.BOW));
		JsonObject ended = s.waitForGuardianEnd(after, 1600);
		Check.that(!s.alive(skeleton), "the skeleton is still alive: %s", ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(ended.getAsJsonObject("killed").has("minecraft:skeleton"), "the skeleton is not among the kills: %s", ended);
		Check.that(s.npcHealth() >= 8, "health %.1f after a skeleton", s.npcHealth());
	}

	/** A skeleton with a bow, a stone sword and a shield: the shield goes in the off-hand and takes most of the arrows. */
	static void fightSkeletonShield(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.SHIELD));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID skeleton = s.spawn(EntityTypes.SKELETON, 12, 0, new ItemStack(Items.BOW));
		JsonObject ended = s.waitForGuardianEnd(after, 1600);
		Check.that(!s.alive(skeleton), "the skeleton is still alive: %s", ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem().is(Items.SHIELD)), "the shield is not in the off-hand");
		Check.that(s.npcHealth() >= 14, "health %.1f after a skeleton, with a shield", s.npcHealth());
	}

	/** A zombie that drops what it holds: after the fight the item is picked up. */
	static void fightZombieLoot(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		long after = s.lastEventSeq();
		s.spawnDropping(EntityTypes.ZOMBIE, 7, -2, new ItemStack(Items.IRON_INGOT));
		JsonObject ended = s.waitForGuardianEnd(after, 1200);
		Check.equal("outcome", ended.get("outcome").getAsString(), "won");
		Check.that(ended.get("summary").getAsString().contains("picked up the drops"), "no loot in the summary: %s", ended);
		Check.equal("iron ingots picked up", s.serverCount(Items.IRON_INGOT), 1);
	}

	/** Three zombies, no weapon, a stack of dirt: pillar up out of reach and stay alive for a minute of game time. */
	static void zombiesPillarUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 16));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
		s.spawn(EntityTypes.ZOMBIE, -5, 4, null);
		s.spawn(EntityTypes.ZOMBIE, 0, -6, null);
		JsonObject ended = s.waitForGuardianEnd(after, 600);
		Check.equal("outcome", ended.get("outcome").getAsString(), "sheltered");
		s.ctx.waitTicks(1200);
		Check.equal("deaths", s.deaths(), deaths);
		double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(y >= GROUND + 2.9, "not up on a pillar: y %.2f", y);
		Check.that(s.npcHealth() >= 8, "health %.1f a minute after pillaring", s.npcHealth());
	}

	/**
	 * Four zombies at night, with dirt, a stone sword and a shield: it pillars up (a pack of four), and a skeleton with a
	 * bow comes along while it is up there with the zombies at its pillar's foot: the zombies below wait while the
	 * skeleton's arrows come at the shield raised (a pillar keeps off blows, not shots): at least half of the arrows that
	 * reach it up there, and it is alive after 20 s.
	 */
	static void pillarShieldFromArcher(PiAgentClientGameTests.Scenarios s) {
		// a run where no arrow reaches it while it is up on its pillar measures nothing (it beat the zombies one by one without
		// pillaring, the archers did not shoot, or it had come down): the scene is set again in a fresh area, three scenes at most
		for (int attempt = 1; ; attempt++) {
			java.util.List<ShotsTaken.Shot> up = archerAtPillar(s);
			if (up.isEmpty() && attempt < 3) {
				PiAgentClientGameTests.LOG.info("pillar shield from archer: no arrow reached it on its pillar; setting the scene again");
				continue;
			}
			long raisedUp = up.stream().filter(ShotsTaken.Shot::raised).count();
			// one striking the side of the body gets past a raised shield (it counts as from beside it): about 1 in 10, so the
			// shield's being up is checked, not every arrow's being blocked
			Check.that(!up.isEmpty(), "no arrow reached it on its pillar in three scenes, so the shield could not be measured: %s", ShotsTaken.shots());
			Check.that(raisedUp * 2 >= up.size(), "%d of the %d arrows that reached it on its pillar came at the shield raised: %s", raisedUp, up.size(), ShotsTaken.shots());
			return;
		}
	}

	/** One scene of {@link #pillarShieldFromArcher}: the arrows that reached it while its feet were 2+ above the ground. */
	private static java.util.List<ShotsTaken.Shot> archerAtPillar(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 16), new ItemStack(Items.STONE_SWORD), new ItemStack(Items.SHIELD));
		s.combatNight();
		int deaths = s.deaths();
		s.atNormalSpeed(() -> {
			// far enough off that the pillar is up before they get there (from 6-8 blocks they knocked it off the column at times)
			s.spawn(EntityTypes.ZOMBIE, 10, 0, null);
			s.spawn(EntityTypes.ZOMBIE, -9, 4, null);
			s.spawn(EntityTypes.ZOMBIE, 0, -10, null);
			s.spawn(EntityTypes.ZOMBIE, -6, -8, null);
			// up on its pillar within 15 s; one that beats the zombies one by one on the ground never pillars (2026-11-19: twice,
			// health 20): nothing to measure in this scene
			for (int i = 0; i < 15 && !s.ctx.computeOnClient(mc -> mc.player.getY() >= GROUND + 2.9 && mc.player.onGround()); i++) s.ctx.waitTicks(20);
			if (!s.ctx.computeOnClient(mc -> mc.player.getY() >= GROUND + 2.9)) return;
			s.spawn(EntityTypes.SKELETON, 12, 2, new ItemStack(Items.BOW));
			// until three arrows have reached it up there, at least 20 s and at most 60 s; a skeleton that walks up to the
			// pillar's foot among the zombies may not shoot at all (2026-11-19: 0 arrows in 60 s): a second one comes from
			// the other side after 20 s with none
			s.ctx.waitTicks(400);
			if (ShotsTaken.shots().stream().noneMatch(shot -> shot.feetAboveGround() >= 2)) s.spawn(EntityTypes.SKELETON, -12, -2, new ItemStack(Items.BOW));
			for (int i = 0; i < 40 && ShotsTaken.shots().stream().filter(shot -> shot.feetAboveGround() >= 2).count() < 3; i++) s.ctx.waitTicks(20);
		});
		java.util.List<ShotsTaken.Shot> up = ShotsTaken.shots().stream().filter(shot -> shot.feetAboveGround() >= 2).toList();
		PiAgentClientGameTests.LOG.info("pillar shield from archer: shots at it {}, on its pillar {} ({} at the shield raised, {} blocked), health {}, guardian {}", ShotsTaken.shots().size(),
			up.size(), up.stream().filter(ShotsTaken.Shot::raised).count(), up.stream().filter(ShotsTaken.Shot::blocked).count(), s.npcHealth(), s.guardianState());
		Check.equal("deaths", s.deaths(), deaths);
		return up;
	}
	/**
	 * Three zombies, no weapon and nothing to build with: run, and stay alive. At normal game speed: a sprinting client
	 * loads new terrain all the time and cannot keep up with a server running five times faster, which would make the
	 * zombies (simulated by the server) faster than the player.
	 */
	static void zombiesRunAway(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.BREAD, 4));
		s.combatNight();
		s.atNormalSpeed(() -> {
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.ZOMBIE, 5, 0, null);
			s.spawn(EntityTypes.ZOMBIE, -5, 2, null);
			s.spawn(EntityTypes.ZOMBIE, 1, -5, null);
			JsonObject ended = s.waitForGuardianEnd(after, 400);
			Check.equal("outcome", ended.get("outcome").getAsString(), "escaped");
			s.ctx.waitTicks(400);
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.npcHealth() >= 8, "health %.1f 20 s after running", s.npcHealth());
			double distance = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position().distanceTo(net.minecraft.world.phys.Vec3.atBottomCenterOf(s.area)));
			Check.that(distance >= 15, "only %.1f blocks from where the zombies were", distance);
		});
	}

	/**
	 * Getting away from three zombies (no blocks to pillar with) with a shield in the off-hand worn nearly through and a
	 * fresh one carried: the worn one is swapped for the fresh one.
	 */
	static void wornShieldSwapped(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		ItemStack worn = new ItemStack(Items.SHIELD);
		worn.setDamageValue(worn.getMaxDamage() - 20);
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SHIELD));
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, worn.copy()));
		s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getOffhandItem().getDamageValue() > 0, 100);
		s.combatNight();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.ZOMBIE, 7, 0, null);
			s.spawn(EntityTypes.ZOMBIE, -7, 2, null);
			s.spawn(EntityTypes.ZOMBIE, 1, -7, null);
			boolean[] swapped = {false};
			for (int t = 0; t < 400 && !swapped[0]; t += 5) {
				swapped[0] = s.server.computeOnServer(srv -> {
					ItemStack off = PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem();
					return off.is(Items.SHIELD) && off.getDamageValue() < off.getMaxDamage() / 2;
				});
				s.ctx.waitTicks(5);
			}
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			String offHand = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem().toString());
			Check.that(swapped[0], "the worn shield is still in the off-hand: %s", offHand);
		});
	}

	/**
	 * One drowned with a trident against an unarmoured player with a sword: each throw takes 8 of 20. The reflex reads
	 * how hard it is being hit and gets away before two more such hits would kill it, rather than trading blows to death.
	 */
	static void tridentDrowned(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BREAD, 4), new ItemStack(Items.DIRT, 16));
		s.combatNight();
		s.atNormalSpeed(() -> {
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.DROWNED, 10, 0, new ItemStack(Items.TRIDENT));
			JsonObject ended = s.waitForGuardianEnd(after, 1600);
			Check.that(!ended.get("outcome").getAsString().equals("died"), "died to one trident drowned: %s", ended);
			s.ctx.waitTicks(100);
			Check.equal("deaths", s.deaths(), deaths);
		});
	}

	/**
	 * The agent decides how much risk to take: with an iron sword two zombies are a fight by default; told to get away
	 * from packs of two by running, it runs.
	 */
	static void reflexPolicy(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.DIRT, 16));
		Api.Response set = s.api.act("{\"type\":\"reflex_policy\",\"fleeFromPackOf\":2,\"escape\":\"run\"}");
		Check.that(set.ok() && set.data().get("fleeFromPackOf").getAsInt() == 2 && set.data().get("escape").getAsString().equals("run"), "set: %s", set.json());
		s.combatNight();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
			s.spawn(EntityTypes.ZOMBIE, 6, 3, null);
			JsonObject ended = s.waitForGuardianEnd(after, 1200);
			Check.equal("outcome", ended.get("outcome").getAsString(), "escaped");
			Check.that(ended.has("gotAwayBecause") && ended.get("gotAwayBecause").getAsString().contains("your limit 2"), "says which limit: %s", ended);
		});
		JsonObject limits = s.api.get("/status").json().getAsJsonObject("guardian").getAsJsonObject("limits");
		Check.that(limits != null && limits.get("fleeFromPackOf").getAsInt() == 2, "status shows the limits: %s", limits);
		Api.Response reset = s.api.act("{\"type\":\"reflex_policy\",\"reset\":true}");
		Check.that(reset.ok() && reset.data().get("fleeFromPackOf").getAsInt() == 4 && reset.data().get("replant").getAsBoolean(), "reset: %s", reset.json());
	}

	/**
	 * Armed, but a pack of five drowned comes for it, one with a trident: it gets away (or shelters) instead of fighting
	 * on to the death (a trident hit takes 8 of an unarmoured player's 20 health), and once getting away it does not turn
	 * back to fight the one still in range (the trident thrower, which keeps aiming from afar) while the rest of the pack
	 * is about. Whether it survives the pack's next approach is down to luck without armour, so only the choice is checked.
	 */
	static void drownedPackSurvives(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BREAD, 4), new ItemStack(Items.DIRT, 16));
		s.combatNight();
		s.atNormalSpeed(() -> {
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.DROWNED, 12, 0, new ItemStack(Items.TRIDENT));
			s.spawn(EntityTypes.DROWNED, 11, 4, null);
			s.spawn(EntityTypes.DROWNED, 12, -4, null);
			s.spawn(EntityTypes.DROWNED, 14, 2, null);
			s.spawn(EntityTypes.DROWNED, 13, -2, null);
			// once getting away, it does not turn back to fight the one still in range while the rest of the pack is about
			boolean fled = false;
			String turnedBack = null;
			for (int t = 0; t < 1200 && s.findEvent(after, "guardian_ended") == null; t += 5) {
				String state = s.guardianState();
				fled |= state.equals("flee") || state.equals("pillar");
				if (fled && state.equals("fight") && turnedBack == null) {
					long about = s.server.computeOnServer(srv -> {
						var npc = PiAgentClientGameTests.Scenarios.npc(srv);
						return srv.overworld().getEntitiesOfClass(net.minecraft.world.entity.monster.zombie.Drowned.class, npc.getBoundingBox().inflate(64),
							drowned -> drowned.isAlive() && drowned.distanceTo(npc) <= 64).size();
					});
					if (about >= 4) {
						turnedBack = "turned back to fight after getting away, with " + about + " of the pack within 64 blocks at tick " + t;
					}
				}
				s.ctx.waitTicks(5);
			}
			JsonObject ended = s.waitForGuardianEnd(after, 1200);
			Check.that(Set.of("escaped", "sheltered").contains(ended.get("outcome").getAsString()), "did not get away from the pack: %s", ended);
			Check.that(turnedBack == null, "%s: %s", turnedBack, ended);
		});
	}

	/**
	 * The agent's long walk is interrupted by a zombie: the walk fails as interrupted by the guardian, chat still works
	 * mid-fight, movement is refused as busy until the fight is over, and walking works again afterwards. Runs at
	 * normal game speed so the fight lasts long enough to send requests into it.
	 */
	static void fightInterruptsActions(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		s.atNormalSpeed(() -> {
			BlockPos far = s.area.offset(40, 0, 0);
			CompletableFuture<HttpResponse<String>> walk = s.api.actLater("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}",
				far.getX(), far.getY(), far.getZ());
			s.ctx.waitTicks(10);
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.ZOMBIE, 9, 0, null);
			Api.Response walked = s.api.await(walk);
			PiAgentClientGameTests.LOG.info("fight-interrupts-actions walk: {}", walked.json());
			Check.that(!walked.ok() && walked.data().has("interruptedBy") && walked.data().get("interruptedBy").getAsString().equals("guardian"),
				"the walk was not interrupted by the guardian: %s", walked.json());
			// where the walk stopped, how far it came and how far is left, as a walk that fails says
			Check.that(walked.data().has("position") && walked.data().has("distanceMoved") && walked.data().has("distanceLeft")
				&& walked.message().contains("stopped at") && walked.message().contains("from the goal"), "the interrupted walk does not say where it stopped: %s", walked.json());
			JsonObject stoppedAt = walked.data().getAsJsonObject("position");
			double left = Math.hypot(far.getX() + 0.5 - stoppedAt.get("x").getAsDouble(), far.getZ() + 0.5 - stoppedAt.get("z").getAsDouble());
			Check.that(Math.abs(walked.data().get("distanceLeft").getAsDouble() - left) < 2 && walked.data().get("distanceLeft").getAsDouble() < 40.5,
				"distanceLeft does not match where it stopped: %s", walked.json());

			Api.Response said = s.api.act("{\"type\":\"chat\",\"message\":\"hold on, zombie\"}");
			Check.that(said.ok(), "chat during a fight: %s", said.json());
			Api.Response busy = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", far.getX(), far.getY(), far.getZ());
			Check.that(!busy.ok() && busy.data().has("busy"), "moving during a fight was not refused: %s", busy.json());
			Check.that(s.api.get("/status").json().getAsJsonObject("guardian").get("state").getAsString().equals("fight"), "status does not show the fight");

			JsonObject ended = s.waitForGuardianEnd(after, 600);
			Check.equal("outcome", ended.get("outcome").getAsString(), "won");
			Api.Response again = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}",
				s.area.getX() + 4, GROUND, s.area.getZ() + 4);
			Check.that(again.ok(), "walking after the fight: %s", again.json());
			Check.equal("status after the fight", s.api.get("/status").json().getAsJsonObject("guardian").get("state").getAsString(), "idle");
		});
	}

	/**
	 * Picking up things spread over the ground at night, a zombie interrupts it: the result says what it picked up so far
	 * and how many still lie where; after the fight the same pick-up gets the rest.
	 */
	static void pickUpInterrupted(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(20);
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		s.command("summon minecraft:item %d.5 %d %d.5 {Item:{id:\"minecraft:coal\",count:2},Motion:[0.0,0.0,0.0]}", s.area.getX() + 2, GROUND, s.area.getZ());
		for (int i = 0; i < 3; i++) {
			s.command("summon minecraft:item %d.5 %d %d.5 {Item:{id:\"minecraft:iron_ingot\",count:1},Motion:[0.0,0.0,0.0]}", s.area.getX() + 18 + i * 2, GROUND, s.area.getZ() + 4);
		}
		s.ctx.waitTicks(10);
		s.atNormalSpeed(() -> {
			CompletableFuture<HttpResponse<String>> pick = s.api.actLater("{\"type\":\"pick_up_items\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"radius\":24,\"timeoutMs\":60000}",
				s.area.getX(), GROUND, s.area.getZ());
			s.ctx.waitFor(mc -> mc.player.getInventory().countItem(Items.COAL) == 2, 200);
			long after = s.lastEventSeq();
			s.spawn(EntityTypes.ZOMBIE, 9, 2, null);
			Api.Response interrupted = s.api.await(pick);
			PiAgentClientGameTests.LOG.info("pick-up interrupted: {}", interrupted.json());
			Check.that(!interrupted.ok() && interrupted.data().has("interruptedBy"), "the pick-up was not interrupted: %s", interrupted.json());
			Check.that(interrupted.data().getAsJsonObject("pickedUp").get("minecraft:coal").getAsInt() == 2, "what it got so far is not in the result: %s", interrupted.json());
			Check.that(interrupted.data().get("left").getAsInt() == 3 && interrupted.message().contains("3 left"), "how many still lie there is not in the result: %s", interrupted.json());
			s.waitForGuardianEnd(after, 600);
		});
		Api.Response rest = s.api.act("{\"type\":\"pick_up_items\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"radius\":24,\"items\":[\"iron_ingot\"],\"timeoutMs\":60000}",
			s.area.getX(), GROUND, s.area.getZ());
		Check.that(rest.ok() && rest.data().get("left").getAsInt() == 0, "the rest after the fight: %s", rest.json());
		Check.equal("iron carried", s.serverCount(Items.IRON_INGOT), 3);
	}

	/** Air where the superflat's top layer should be, within {@code radius} of the area. */
	private static int craters(PiAgentClientGameTests.Scenarios s, int radius) {
		BlockPos center = s.area.below();
		return s.server.computeOnServer(srv -> {
			int holes = 0;
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					if (srv.overworld().getBlockState(center.offset(dx, 0, dz)).isAir()) {
						holes++;
					}
				}
			}
			return holes;
		});
	}

	/**
	 * A polar bear and a wolf are no monsters: right next to it and calm, they are left alone; once one goes for it (angry
	 * at it, hurting it), it is a fight like any other, with the same limits for getting away. No armour, an iron sword:
	 * a bear's hit takes 6 of 20 (two of them and it gets away), a wolf has 8 health. Against the last bear, the field
	 * player's unarmed limit means it must get away after the first hit.
	 */
	static void neutralAttackers(PiAgentClientGameTests.Scenarios s) {
		neutralAttackers(s, true);
	}

	/** The same fights at the default limit: a lone attacker can be beaten without ever meeting a retreat condition. */
	static void neutralAttackersDefault(PiAgentClientGameTests.Scenarios s) {
		neutralAttackers(s, false);
	}

	private static void neutralAttackers(PiAgentClientGameTests.Scenarios s, boolean fieldLimit) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD));
		s.combatNight();
		try {
			s.atNormalSpeed(() -> {
				int deaths = s.deaths();
				long after = s.lastEventSeq();
				UUID bear = s.spawn(EntityTypes.POLAR_BEAR, 2.5, 0, null);
				s.spawn(EntityTypes.WOLF, -2.5, 1, null);
				s.ctx.waitTicks(60);
				Check.that(s.findEvent(after, "guardian_started") == null, "a calm polar bear and wolf next to it started the guardian: %s", s.findEvent(after, "guardian_started"));
				angerAt(s, bear);
				JsonObject ended = s.waitForGuardianEnd(after, 1200);
				JsonObject started = s.findEvent(after, "guardian_started");
				Check.that(started != null && started.get("reason").getAsString().contains("polar_bear"), "not engaged with the polar bear: %s", started);
				Check.that(Set.of("won", "escaped", "sheltered").contains(ended.get("outcome").getAsString()), "neither won nor got away from the polar bear: %s", ended);
				Check.equal("deaths", s.deaths(), deaths);

				s.command("kill @e[type=minecraft:polar_bear]");
				s.command("kill @e[type=minecraft:wolf]");
				for (int waited = 0; waited < 400 && !s.guardianState().equals("idle"); waited += 5) {
					s.ctx.waitTicks(5);
				}
				s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(20));
				s.ctx.waitFor(mc -> mc.player.getHealth() >= 20, 100);
				long afterWolf = s.lastEventSeq();
				UUID wolf = s.server.computeOnServer(srv -> {
					var npc = PiAgentClientGameTests.Scenarios.npc(srv);
					var mob = EntityTypes.WOLF.create(srv.overworld(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
					mob.snapTo(npc.getX() + 4, npc.getY(), npc.getZ(), 0, 0);
					mob.setPersistenceRequired();
					srv.overworld().addFreshEntity(mob);
					return mob.getUUID();
				});
				angerAt(s, wolf);
				JsonObject wolfEnded = s.waitForGuardianEnd(afterWolf, 1200);
				JsonObject wolfStarted = s.findEvent(afterWolf, "guardian_started");
				Check.that(wolfStarted != null && wolfStarted.get("reason").getAsString().contains("wolf"), "not engaged with the wolf: %s", wolfStarted);
				Check.equal("outcome", wolfEnded.get("outcome").getAsString(), "won");
				Check.that(!s.alive(wolf), "the wolf is still alive: %s", wolfEnded);
				Check.equal("deaths", s.deaths(), deaths);

				unarmedBear(s, fieldLimit);
				Check.equal("deaths", s.deaths(), deaths);
			});
		} finally {
			s.command("kill @e[type=minecraft:polar_bear]");
			s.command("kill @e[type=minecraft:wolf]");
		}
	}

	private static void unarmedBear(PiAgentClientGameTests.Scenarios s, boolean fieldLimit) {
		s.giveOnly(new ItemStack(Items.SHIELD));
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(20));
		s.ctx.waitFor(mc -> mc.player.getHealth() >= 20, 100);
		JsonObject before = reflexLimits(s);
		int prior = before.get("unarmedFleeAtHealth").getAsInt();
		Check.equal("default unarmed retreat health", prior, 11);
		try {
			if (fieldLimit) setUnarmedHealthLimit(s, before, 15);
			long after = s.lastEventSeq();
			BearWatch watch = s.server.computeOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				Check.equal("server health before the unarmed fight", npc.getHealth(), 20.0f);
				var bear = EntityTypes.POLAR_BEAR.create(srv.overworld(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				bear.snapTo(npc.getX() + 3, npc.getY(), npc.getZ(), 0, 0);
				bear.setPersistenceRequired();
				srv.overworld().addFreshEntity(bear);
				return new BearWatch(bear.getUUID(), npc.getUUID(), bear.position(), bear.getHealth());
			});
			watchBear(watch);
			JsonObject ended;
			BearReport report;
			try {
				angerAt(s, watch.bear);
				ended = s.waitForGuardianEnd(after, 1200);
				// A real server-observed lapse may end an engagement clear. Never excuse a clear during the pursuit.
				for (int lapse = 0; lapse < 2 && lapsedJustBefore(ended, watch.lapsedAt); lapse++) {
					PiAgentClientGameTests.LOG.info("the polar bear stopped going for it by itself just before the fight ended clear; on to the next engagement");
					angerAt(s, watch.bear);
					ended = s.waitForGuardianEnd(ended.get("seq").getAsLong(), 1200);
				}
			} finally {
				watchedBear = null;
				report = s.server.computeOnServer(srv -> new BearReport(watch.lowest, watch.bearLowest,
					PiAgentClientGameTests.Scenarios.npc(srv).isAlive(), srv.overworld().getEntity(watch.bear) instanceof Mob bear && bear.isAlive(),
					watch.movedWhileAggressive, watch.killedByNpc, watch.blocks, List.copyOf(watch.hits)));
				PiAgentClientGameTests.LOG.info("unarmed bear at limit {}: {}", fieldLimit ? 15 : prior, report);
			}
			String outcome = ended.get("outcome").getAsString();
			String why = ended.has("gotAwayBecause") ? ended.get("gotAwayBecause").getAsString() : "";
			Check.that(report.npcAlive() && report.movedWhileAggressive() && !report.hits().isEmpty()
				&& report.hits().getFirst().equals(new BearHit(6, 14, true)),
				"expected a living NPC and an initial six-point hit from the moving attacker: %s", report);
			boolean retreated = Set.of("escaped", "sheltered").contains(outcome);
			if (fieldLimit) {
				Check.that(retreated && why.equals("unarmed with health 14 (your limit 15)") && report.bearAlive()
					&& report.hits().size() == 1 && report.lowest() >= 14, "did not get away unarmed at the chosen limit without another injury: %s; %s", ended, report);
			} else if (retreated) {
				// the bear may die by its hand as it turns to go: beaten after all, and the limit it left by was still met
				boolean beaten = report.killedByNpc() && ended.getAsJsonObject("killed").has("minecraft:polar_bear");
				Check.that((report.bearAlive() || beaten) && measuredBearRetreat(why, report.hits(), before),
					"unarmed retreat without a measured policy trigger, or from a bear that something else killed: %s; %s", ended, report);
			} else {
				var kills = ended.getAsJsonObject("killed");
				Check.that(outcome.equals("won") && kills.has("minecraft:polar_bear") && kills.get("minecraft:polar_bear").getAsInt() == 1
					&& report.killedByNpc() && !report.bearAlive() && report.lowest() > prior
					&& report.hits().stream().skip(1).allMatch(hit -> hit.health() > 2 * hit.damage())
					&& report.lowest() > before.get("fleeAtHealth").getAsInt() && !ended.has("gotAwayBecause"),
					"unarmed fight ended without a justified retreat or a verified win above the retreat limits: %s; %s", ended, report);
			}
		} finally {
			if (fieldLimit) setUnarmedHealthLimit(s, before, prior);
			Check.equal("restored original limits", reflexLimits(s), before);
		}
	}

	/** The reason must match a threshold actually crossed, not just mention a limit. */
	private static boolean measuredBearRetreat(String why, List<BearHit> hits, JsonObject limits) {
		int unarmed = limits.get("unarmedFleeAtHealth").getAsInt();
		int lowHealth = limits.get("fleeAtHealth").getAsInt();
		float hardest = 0;
		for (int i = 0; i < hits.size(); i++) {
			BearHit hit = hits.get(i);
			if (i > 0) hardest = Math.max(hardest, hit.damage()); // the first hit starts the fight, rather than landing during it
			int health = Math.round(hit.health());
			if (hit.health() <= lowHealth && why.equals("health " + health + " at or below your limit " + lowHealth)
				|| hit.health() <= unarmed && why.equals("unarmed with health " + health + " (your limit " + unarmed + ")")
				|| limits.get("fleeWhenTwoHitsFromDeath").getAsBoolean() && hardest >= 3 && hit.health() <= 2 * hardest
					&& why.equals("two more hits like the hardest so far (" + Math.round(hardest) + ") would kill (fleeWhenTwoHitsFromDeath)")) return true;
		}
		return false;
	}

	private static void setUnarmedHealthLimit(PiAgentClientGameTests.Scenarios s, JsonObject before, int health) {
		Api.Response set = s.api.act("{\"type\":\"reflex_policy\",\"unarmedFleeAtHealth\":%d}", health);
		Check.that(set.ok() && set.data().get("unarmedFleeAtHealth").getAsInt() == health, "setting the unarmed retreat limit: %s", set.json());
		JsonObject expected = before.deepCopy();
		expected.addProperty("unarmedFleeAtHealth", health);
		Check.equal("limits with only the unarmed health changed", reflexLimits(s), expected);
	}

	private static JsonObject reflexLimits(PiAgentClientGameTests.Scenarios s) {
		return s.api.get("/status").json().getAsJsonObject("guardian").getAsJsonObject("limits");
	}

	/** The same silent melee fight, after a real shooter has left clear range but is still in report memory. */
	static void delayedMeleeAfterRanged(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.SHIELD));
		s.combatNight();
		s.atNormalSpeed(() -> {
			BlockPos refuge = s.area.south(40);
			List<BlockPos> wall = new ArrayList<>();
			for (int x = -1; x <= 1; x++) {
				for (int y = 0; y < 3; y++) wall.add(refuge.offset(x, y, -1));
			}
			s.setBlocks(Blocks.STONE, wall.toArray(BlockPos[]::new));
			int before = s.ctx.computeOnClient(mc -> mc.player.tickCount);
			long after = s.lastEventSeq();
			UUID archer = s.spawn(EntityTypes.SKELETON, 0, 12, new ItemStack(Items.BOW));
			s.ctx.waitFor(mc -> findClient(mc, archer) instanceof Mob mob
				&& !mc.level.getEntitiesOfClass(Projectile.class, mc.player.getBoundingBox().inflate(24), arrow -> arrow.getOwner() == mob).isEmpty(), 160);
			JsonObject started = s.findEvent(after, "guardian_started");
			Check.that(started != null && started.get("reason").getAsString().contains("skeleton"),
				"the real arrow did not come from an engaged shooter: %s", started);
			Mob tracked = s.ctx.computeOnClient(mc -> (Mob)findClient(mc, archer));
			s.server.runOnServer(srv -> {
				ServerLevel level = srv.overworld();
				Mob mob = (Mob)level.getEntity(archer);
				for (Projectile arrow : level.getEntitiesOfClass(Projectile.class, mob.getBoundingBox().inflate(32), shot -> shot.getOwner() == mob)) {
					arrow.discard();
				}
				mob.stopUsingItem();
				mob.setTarget(null);
				mob.setAggressive(false);
				mob.setNoAi(true);
				mob.snapTo(refuge.getX() + 0.5, GROUND, refuge.getZ() + 0.5, 0, 0);
				mob.setYHeadRot(0);
			});
			s.ctx.waitFor(mc -> tracked.isAlive() && tracked.distanceTo(mc.player) > 24 && !mc.player.hasLineOfSight(tracked), 100);
			int hidden = s.ctx.computeOnClient(mc -> mc.player.tickCount);
			s.waitForGuardianEnd(after, 200);
			s.ctx.waitTicks(220);
			s.ctx.runOnClient(mc -> {
				int now = mc.player.tickCount;
				Check.that(findClient(mc, archer) == tracked && tracked.isAlive() && tracked.distanceTo(mc.player) > 24
					&& !mc.player.hasLineOfSight(tracked) && !tracked.isAggressive() && !tracked.isUsingItem(),
					"the former archer must still be loaded, alive, and unable to shoot at the player");
				Check.that(now - hidden > 200 && now - before < 700, "expected stale but unexpired shooter memory, age %s–%s ticks", now - hidden, now - before);
				PiAgentClientGameTests.LOG.info("former shooter {}: real arrow and engagement, same loaded skeleton hidden for {}–{} client ticks at {} blocks; prelude health {}",
					tracked.getId(), now - hidden, now - before, tracked.distanceTo(mc.player), mc.player.getHealth());
			});
		});
		delayedMeleeRetreat(s);
	}

	/** Real melee without a swing cue: several safe beats, a delayed one, and then room to get away. */
	static void delayedMeleeRetreat(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.SHIELD));
		s.combatNight();
		int deaths = s.deaths();
		JsonObject limits = reflexLimits(s);
		int prior = limits.get("unarmedFleeAtHealth").getAsInt();
		setUnarmedHealthLimit(s, limits, 15);
		try {
			s.atNormalSpeed(() -> {
				long after = s.lastEventSeq();
				DelayedMelee fight = s.server.computeOnServer(srv -> {
					ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
					Mob foe = EntityTypes.ZOMBIE.create(srv.overworld(), EntitySpawnReason.COMMAND);
					foe.snapTo(npc.getX() + 4, npc.getY(), npc.getZ(), 0, 0);
					foe.setNoAi(true);
					foe.setPersistenceRequired();
					foe.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
					foe.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(6);
					srv.overworld().addFreshEntity(foe);
					return new DelayedMelee(npc, foe);
				});
				try {
					s.ctx.waitFor(mc -> findClient(mc, fight.foe.getUUID()) != null
						&& mc.player.getAttributeValue(Attributes.MOVEMENT_SPEED) == 0, 100);
					Check.equal("before the first melee blow", s.guardianState(), "idle");
					if (!observingDelayedMelee) {
						ServerTickEvents.END_SERVER_TICK.register(srv -> {
							DelayedMelee active = delayedMelee;
							if (active != null) active.tick(srv.overworld(), srv.getTickCount());
						});
						observingDelayedMelee = true;
					}
					s.server.runOnServer(srv -> {
						fight.start = srv.getTickCount() + 1;
						delayedMelee = fight;
					});
					JsonObject ended = s.waitForGuardianEnd(after, 440);
					List<MeleeBlow> blows = s.server.computeOnServer(srv -> List.copyOf(fight.blows));
					Vec3 escaped = s.server.computeOnServer(srv -> fight.npc.position());
					double separation = s.server.computeOnServer(srv -> fight.foe.distanceTo(fight.npc));
					float foeHealth = s.server.computeOnServer(srv -> fight.foe.getHealth());
					BlockPos goal = BlockPos.containing(escaped).west(6);
					Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":20000}",
						PiAgentClientGameTests.Scenarios.posJson(goal));
					double walkLeft = s.server.computeOnServer(srv -> fight.npc.position().distanceTo(Vec3.atBottomCenterOf(goal)));
					PiAgentClientGameTests.LOG.info("delayed melee escape: separation {}, foe health {}, voluntary walk {} blocks left, blows {}",
						separation, foeHealth, walkLeft, blows);
					Check.equal("outcome", ended.get("outcome").getAsString(), "escaped");
					Check.equal("retreat reason", ended.get("gotAwayBecause").getAsString(), "unarmed with health 14 (your limit 15)");
					Check.that(walked.ok() && walkLeft <= 1.5 && separation >= 20 && foeHealth > 0 && foeHealth < 20,
						"expected separation from a living countered foe and control handed back: %s", walked.json());
					Check.equal("deaths", s.deaths(), deaths);
					Check.equal("number of real melee attempts", blows.size(), DelayedMelee.BEATS.length);
					Check.that(blows.stream().allMatch(b -> b.inReach() && !b.swing()), "not silent melee blows in reach: %s", blows);
					Check.equal("damage of first blow", blows.getFirst().damage(), 6.0f);
					Check.that(blows.stream().skip(1).allMatch(b -> b.blocking() && b.damage() == 0 && b.wear() > 0),
						"took another injury instead of blocking during retreat: %s", blows);
				} finally {
					s.server.runOnServer(srv -> {
						delayedMelee = null;
						fight.restoreMovement();
						fight.foe.discard();
					});
				}
			});
		} finally {
			setUnarmedHealthLimit(s, limits, prior);
		}
	}

	private record MeleeBlow(int beat, long wall, long worldTick, boolean inReach, boolean swing, boolean blocking, int wear, float damage, float health) {
	}

	private static volatile DelayedMelee delayedMelee;
	private static boolean observingDelayedMelee;

	private static final class DelayedMelee {
		// Fixed server beats; no reading the guardian, reacting to a counter, or forcing a shield state.
		static final int[] BEATS = {0, 23, 45, 80, 103, 126};
		final ServerPlayer npc;
		final Mob foe;
		final double speed, resistance;
		final List<MeleeBlow> blows = new ArrayList<>();
		int start;

		DelayedMelee(ServerPlayer npc, Mob foe) {
			this.npc = npc;
			this.foe = foe;
			speed = npc.getAttribute(Attributes.MOVEMENT_SPEED).getBaseValue();
			resistance = npc.getAttribute(Attributes.KNOCKBACK_RESISTANCE).getBaseValue();
			npc.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
			npc.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
		}

		void tick(ServerLevel level, int tick) {
			int age = tick - start;
			if (age == 141) restoreMovement();
			if (blows.size() >= BEATS.length || age != BEATS[blows.size()]) return;
			if (age == 0) {
				foe.snapTo(npc.getX() + 1.25, npc.getY(), npc.getZ(), 90, 0);
				foe.setTarget(npc);
				foe.setAggressive(true);
			}
			long wall = System.currentTimeMillis();
			boolean inReach = foe.isWithinMeleeAttackRange(npc) && foe.hasLineOfSight(npc);
			boolean blocking = npc.isBlocking();
			float hp = npc.getHealth();
			int wear = npc.getOffhandItem().getDamageValue();
			if (inReach) foe.doHurtTarget(level, npc);
			MeleeBlow blow = new MeleeBlow(age, wall, level.getGameTime(), inReach, foe.isSwinging(), blocking,
				npc.getOffhandItem().getDamageValue() - wear, hp - npc.getHealth(), npc.getHealth());
			blows.add(blow);
			PiAgentClientGameTests.LOG.info("delayed melee server: {}", blow);
		}

		void restoreMovement() {
			npc.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(speed);
			npc.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(resistance);
		}
	}

	private record BearHit(float damage, float health, boolean fromBear) {
	}

	private record BearReport(float lowest, float bearLowest, boolean npcAlive, boolean bearAlive, boolean movedWhileAggressive,
		boolean killedByNpc, int blocks, List<BearHit> hits) {
	}

	/** Scoped to one fight; only the timing of a real aggression lapse is read off the server thread. */
	private static final class BearWatch {
		final UUID bear, npc;
		final Vec3 origin;
		final List<BearHit> hits = new ArrayList<>();
		float lowest = 20, bearLowest;
		int blocks;
		boolean aggressive, movedWhileAggressive, killedByNpc;
		volatile long lapsedAt;

		BearWatch(UUID bear, UUID npc, Vec3 origin, float bearHealth) {
			this.bear = bear;
			this.npc = npc;
			this.origin = origin;
			bearLowest = bearHealth;
		}
	}

	private static volatile BearWatch watchedBear;
	private static boolean observingBears;

	/**
	 * One melee foe keeps coming within striking distance. Brief stalls between chances to strike must not add up to
	 * giving up the fight, nor may a slow return be mistaken for a stall. A foe that stays out of reach is left alone.
	 */
	static void meleeReturnsToReach(PiAgentClientGameTests.Scenarios s) {
		withStillMeleeFoe(s, (foe, after) -> {
			for (int round = 0; round < 4; round++) {
				placeMeleeFoe(s, foe, 5, false);
				s.ctx.waitTicks(24);
				placeMeleeFoe(s, foe, 2.6, true);
				s.ctx.waitTicks(10);
			}
			JsonObject premature = s.findEvent(after, "guardian_ended");
			Check.that(premature == null, "gave up between chances to strike: %s", premature);
			Check.equal("guardian state after approaches", s.guardianState(), "fight");

			placeMeleeFoe(s, foe, 7, false);
			long farAt = s.ctx.computeOnClient(mc -> mc.level.getGameTime());
			for (int tenths = 70; tenths >= 34; tenths -= 4) {
				if (tenths < 70) placeMeleeFoe(s, foe, tenths / 10.0, false);
				s.ctx.waitTicks(9);
			}
			long outside = s.ctx.computeOnClient(mc -> mc.level.getGameTime()) - farAt;
			Check.that(outside > 80, "the slow approach only lasted %d ticks out of reach", outside);
			placeMeleeFoe(s, foe, 2.6, true);
			s.ctx.waitTicks(48);
			premature = s.findEvent(after, "guardian_ended");
			PiAgentClientGameTests.LOG.info("melee-returns-to-reach: intermittent passed; slow re-close {} ticks outside, then 48 in reach; early end {}", outside, premature);
			Check.that(premature == null, "gave up during a progressing re-approach: %s", premature);
			Check.equal("guardian state after slow re-approach", s.guardianState(), "fight");

			placeMeleeFoe(s, foe, 5, false);
			s.ctx.waitTicks(50);
			Check.that(s.findEvent(after, "guardian_ended") == null, "gave up before the sustained stall");
			JsonObject ended = s.waitForGuardianEnd(after, 110);
			Check.equal("outcome after a sustained stall", ended.get("outcome").getAsString(), "clear");
		});
	}

	/** After actual contact, motion along an unreachable ledge must not start a fresh approach on every reversal. */
	static void meleeOscillatingStall(PiAgentClientGameTests.Scenarios s) {
		withStillMeleeFoe(s, (foe, after) -> {
			s.setBlocks(Blocks.STONE, s.area.offset(5, 4, 0), s.area.offset(6, 4, 0));
			placeMeleeFoe(s, foe, 6, 5, false);
			long start = s.ctx.computeOnClient(mc -> mc.level.getGameTime());
			JsonObject ended = null;
			long clearObserved = -1;
			for (int leg = 0; leg < 14; leg++) {
				placeMeleeFoe(s, foe, leg % 2 == 0 ? 5 : 6, 5, false);
				s.ctx.waitTicks(8);
				if (ended == null) {
					ended = s.findEvent(after, "guardian_ended");
					if (ended != null) clearObserved = s.ctx.computeOnClient(mc -> mc.level.getGameTime()) - start;
				}
			}
			PiAgentClientGameTests.LOG.info("melee-oscillating-stall: first end observed {} ticks into 14 legs: {}", clearObserved, ended);
			Check.that(ended != null && ended.get("outcome").getAsString().equals("clear") && clearObserved >= 90 && clearObserved <= 160,
				"expected a bounded clear while the foe was still oscillating: observed at %d ticks, %s", clearObserved, ended);
		});
	}

	private static void withStillMeleeFoe(PiAgentClientGameTests.Scenarios s, BiConsumer<UUID, Long> test) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.SHIELD));
		s.combatNight();
		int deaths = s.deaths();
		double speed = s.server.computeOnServer(srv -> {
			// Hold the player still so the distance in each part is fixed, even when it tries to close in.
			var movement = PiAgentClientGameTests.Scenarios.npc(srv).getAttribute(Attributes.MOVEMENT_SPEED);
			double old = movement.getBaseValue();
			movement.setBaseValue(0);
			return old;
		});
		try {
			s.ctx.waitFor(mc -> mc.player.getAttributeValue(Attributes.MOVEMENT_SPEED) == 0, 100);
			s.atNormalSpeed(() -> {
				long after = s.lastEventSeq();
				UUID foe = s.server.computeOnServer(srv -> {
					var npc = PiAgentClientGameTests.Scenarios.npc(srv);
					var level = srv.overworld();
					var mob = EntityTypes.ZOMBIE.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
					mob.snapTo(npc.getX() + 2.6, npc.getY(), npc.getZ(), 0, 0);
					mob.setNoAi(true);
					// Survive the whole test without being knocked off a measured spot.
					mob.getAttribute(Attributes.MAX_HEALTH).setBaseValue(80);
					mob.setHealth(80);
					mob.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
					mob.setPersistenceRequired();
					level.addFreshEntity(mob);
					mob.setTarget(npc);
					mob.setAggressive(true);
					return mob.getUUID();
				});
				try {
					placeMeleeFoe(s, foe, 2.6, true);
					s.ctx.waitTicks(10);
					Check.equal("initial guardian state", s.guardianState(), "fight");
					Check.equal("initial health", s.npcHealth(), 20.0f);
					test.accept(foe, after);
					Check.that(s.alive(foe), "the stalled foe was killed");
					Check.equal("health", s.npcHealth(), 20.0f);
					Check.equal("deaths", s.deaths(), deaths);
				} finally {
					s.server.runOnServer(srv -> {
						if (srv.overworld().getEntity(foe) instanceof Mob mob) mob.discard();
					});
				}
			});
		} finally {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(speed));
		}
	}

	private static void placeMeleeFoe(PiAgentClientGameTests.Scenarios s, UUID foe, double dx, boolean inReach) {
		placeMeleeFoe(s, foe, dx, 0, inReach);
	}

	private static void placeMeleeFoe(PiAgentClientGameTests.Scenarios s, UUID foe, double dx, double dy, boolean inReach) {
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			Mob mob = (Mob)srv.overworld().getEntity(foe);
			mob.snapTo(npc.getX() + dx, npc.getY() + dy, npc.getZ(), 0, 0);
		});
		s.ctx.waitFor(mc -> {
			if (!(findClient(mc, foe) instanceof Mob mob) || !mob.isAggressive() || Math.abs(mob.getX() - mc.player.getX() - dx) > 0.1
				|| Math.abs(mob.getY() - mc.player.getY() - dy) > 0.1) {
				return false;
			}
			double distance = Math.sqrt(mob.getBoundingBox().distanceToSqr(mc.player.getEyePosition()));
			return mc.player.hasLineOfSight(mob) && (distance <= mc.player.entityInteractionRange() - 0.25) == inReach;
		}, 40);
	}

	/** When the near foe falls, close in on the other one in the same engagement. */
	static void meleeSwitchesTarget(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		List<UUID> foes = s.server.computeOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			var level = srv.overworld();
			List<UUID> ids = new ArrayList<>();
			for (double dx : new double[] {2.6, -7}) {
				var mob = EntityTypes.ZOMBIE.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				mob.snapTo(npc.getX() + dx, npc.getY(), npc.getZ(), 0, 0);
				mob.setNoAi(true);
				mob.setHealth(4);
				level.addFreshEntity(mob);
				mob.setTarget(npc);
				mob.setAggressive(true);
				ids.add(mob.getUUID());
			}
			return ids;
		});
		JsonObject ended = s.waitForGuardianEnd(after, 600);
		Check.equal("outcome after switching targets", ended.get("outcome").getAsString(), "won");
		Check.equal("kills in the same engagement", ended.getAsJsonObject("killed").get("minecraft:zombie").getAsInt(), 2);
		Check.that(foes.stream().noneMatch(s::alive), "one of the two targets was left alive: %s", ended);
		Check.equal("deaths", s.deaths(), deaths);
	}

	private static void watchBear(BearWatch watch) {
		watchedBear = watch;
		if (observingBears) return;
		observingBears = true;
		ServerTickEvents.END_SERVER_TICK.register(srv -> {
			var seen = watchedBear;
			if (seen == null) return;
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			seen.lowest = Math.min(seen.lowest, npc.getHealth());
			if (srv.overworld().getEntity(seen.bear) instanceof Mob bear) {
				seen.bearLowest = Math.min(seen.bearLowest, bear.getHealth());
				if (seen.aggressive && !bear.isAggressive()) seen.lapsedAt = System.currentTimeMillis();
				seen.aggressive = bear.isAggressive();
				seen.movedWhileAggressive |= seen.aggressive && bear.getTargetUnchecked() == npc && bear.position().distanceToSqr(seen.origin) > 0.25;
			}
		});
		ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, dealt, blocked) -> {
			var seen = watchedBear;
			if (seen == null || !entity.getUUID().equals(seen.npc)) return;
			boolean fromBear = source.getEntity() != null && source.getEntity().getUUID().equals(seen.bear);
			if (fromBear && blocked) seen.blocks++;
			if (dealt > 0 && !blocked) seen.hits.add(new BearHit(dealt, entity.getHealth(), fromBear));
			seen.lowest = Math.min(seen.lowest, entity.getHealth());
		});
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			var seen = watchedBear;
			if (seen == null || !entity.getUUID().equals(seen.bear)) return;
			seen.bearLowest = 0;
			seen.killedByNpc = source.getEntity() != null && source.getEntity().getUUID().equals(seen.npc);
		});
	}

	/**
	 * An engagement that ended clear at most five seconds after the watched mob stopped going for the NPC by itself (the reflex
	 * ends a fight after two calm seconds; a lagging server stretches them).
	 */
	private static boolean lapsedJustBefore(JsonObject ended, long lapsedAt) {
		long since = ended.get("timestamp").getAsLong() - lapsedAt;
		return ended.get("outcome").getAsString().equals("clear") && lapsedAt > 0 && since >= -250 && since <= 5000;
	}

	/** Stops mobs where they stand (no AI), or lets them go again. */
	private static void freeze(PiAgentClientGameTests.Scenarios s, UUID[] ids, boolean frozen) {
		s.server.runOnServer(srv -> {
			for (UUID id : ids) {
				if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob mob) {
					mob.setNoAi(frozen);
					if (frozen) {
						mob.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
					}
				}
			}
		});
	}

	/** Makes a mob go for the NPC, as one the NPC hit would. */
	private static void angerAt(PiAgentClientGameTests.Scenarios s, UUID id) {
		s.server.runOnServer(srv -> {
			if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob mob) {
				mob.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
			}
		});
	}

	/** A zombie goes for another player (Buddy) 6 blocks away: the NPC steps in and kills it. */
	static void defendPlayer(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		double bx = s.area.getX() + 6.5;
		double bz = s.area.getZ() + 0.5;
		s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", bx, GROUND, bz));
		s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
		s.combatNight();
		s.command("effect give Buddy minecraft:resistance 120 4 true");
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID zombie = s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			var mob = EntityTypes.ZOMBIE.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(bx + 3, GROUND, bz + 2, 0, 0);
			mob.setPersistenceRequired();
			level.addFreshEntity(mob);
			mob.setTarget(srv.getPlayerList().getPlayerByName("Buddy"));
			return mob.getUUID();
		});
		JsonObject ended = s.waitForGuardianEnd(after, 1200);
		Check.that(!s.alive(zombie), "the zombie going for Buddy is still alive: %s", ended);
		Check.that(ended.get("reason").getAsString().contains("going for Buddy"), "not engaged as defending Buddy: %s", ended);
		Check.equal("deaths", s.deaths(), deaths);
	}

	/** Low on health with dirt carried and a skeleton shooting: a pillar is no shelter from arrows, so it runs instead. */
	static void lowHealthArcherRuns(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.giveOnly(new ItemStack(Items.WOODEN_SWORD), new ItemStack(Items.DIRT, 16));
		s.combatNight();
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(5));
		s.ctx.waitFor(mc -> mc.player.getHealth() <= 5, 100);
		long after = s.lastEventSeq();
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.SKELETON, 10, 0, new ItemStack(Items.BOW));
			JsonObject ended = s.waitForGuardianEnd(after, 1200);
			PiAgentClientGameTests.LOG.info("low-health archer: {} shots reached it ({} blocked), health {}; ended {}", ShotsTaken.shots().size(),
				ShotsTaken.shots().stream().filter(ShotsTaken.Shot::blocked).count(), s.npcHealth(), ended);
			Check.that(!ended.get("outcome").getAsString().equals("sheltered"), "pillared up under arrows: %s", ended);
		});
		int dirtPlaced = s.server.computeOnServer(srv -> {
			int found = 0;
			for (net.minecraft.core.BlockPos pos : net.minecraft.core.BlockPos.betweenClosed(s.area.offset(-30, 0, -30), s.area.offset(30, 4, 30))) {
				if (srv.overworld().getBlockState(pos).is(net.minecraft.world.level.block.Blocks.DIRT)) {
					found++;
				}
			}
			return found;
		});
		Check.equal("dirt pillar blocks", dirtPlaced, 0);
	}

	/**
	 * Running from a skeleton with a long wall off to one side: straight away is open ground, so it veers behind the wall
	 * (out of the archer's sight) rather than sprinting across the open under its arrows. The wall is long enough to give
	 * cover wherever the skeleton strafes to.
	 */
	static void archerRunsToCover(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.WOODEN_SWORD));
		s.combatNight();
		java.util.List<net.minecraft.core.BlockPos> wall = new java.util.ArrayList<>();
		for (int z = 1; z <= 14; z++) {
			for (int y = 0; y < 3; y++) {
				wall.add(s.area.offset(-3, y, z));
			}
		}
		s.setBlocks(net.minecraft.world.level.block.Blocks.STONE, wall.toArray(net.minecraft.core.BlockPos[]::new));
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(5));
		s.ctx.waitFor(mc -> mc.player.getHealth() <= 5, 100);
		long after = s.lastEventSeq();
		boolean[] behindWall = {false};
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.SKELETON, 10, 0, new ItemStack(Items.BOW));
			for (int waited = 0; waited < 1200 && s.findEvent(after, "guardian_ended") == null; waited += 5) {
				net.minecraft.world.phys.Vec3 at = s.ctx.computeOnClient(mc -> mc.player.position());
				double x = at.x - s.area.getX();
				double z = at.z - s.area.getZ();
				behindWall[0] |= x <= -4 && z >= 1.5 && z <= 14.5;
				s.ctx.waitTicks(5);
			}
		});
		s.setBlocks(net.minecraft.world.level.block.Blocks.AIR, wall.toArray(net.minecraft.core.BlockPos[]::new));
		Check.that(behindWall[0], "it never got behind the wall while running from the skeleton: %s", s.findEvent(after, "guardian_ended"));
	}

	/**
	 * A skeleton on top of a one-wide stone pillar 6 high, 8 blocks away (slowed so it stays up there), and a long wall
	 * off to the west: the archer is out of reach of a sword, so with nothing to shoot back with the NPC does not stand at
	 * the foot of the pillar under its arrows but gets behind the wall and hands back, alive.
	 */
	static void unreachableArcherTakesCover(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		java.util.List<BlockPos> built = archerTower(s);
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		s.atNormalSpeed(() -> {
			UUID skeleton = spawnOnTower(s);
			JsonObject ended = s.waitForGuardianEnd(after, 1200);
			Check.equal("outcome", ended.get("outcome").getAsString(), "took_cover");
			Check.that(ended.get("summary").getAsString().contains("could not reach"), "the summary does not say it could not reach the skeleton: %s", ended);
			Check.that(s.alive(skeleton), "the skeleton died (fell?): %s", ended);
			Check.that(s.server.computeOnServer(srv -> {
				net.minecraft.world.entity.Mob mob = (net.minecraft.world.entity.Mob)srv.overworld().getEntity(skeleton);
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				// hidden from it, or out of the range it shoots at
				return !mob.hasLineOfSight(npc) || mob.distanceTo(npc) > 16;
			}), "the skeleton can still see it and shoot: %s", ended);
			s.ctx.waitTicks(100);
		});
		Check.equal("deaths", s.deaths(), deaths);
		clearTower(s, built);
	}

	/** The same tower, with a bow and arrows: it shoots the skeleton down instead of taking cover. */
	static void unreachableArcherShot(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 32));
		s.combatNight();
		java.util.List<BlockPos> built = archerTower(s);
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		s.atNormalSpeed(() -> {
			UUID skeleton = spawnOnTower(s);
			JsonObject ended = s.waitForGuardianEnd(after, 1200);
			Check.that(!s.alive(skeleton), "the skeleton is still alive: %s", ended);
			Check.equal("outcome", ended.get("outcome").getAsString(), "won");
			Check.that(ended.getAsJsonObject("killed").has("minecraft:skeleton"), "the skeleton is not among the kills: %s", ended);
			Check.that(ended.get("summary").getAsString().contains("shot"), "the summary does not say it shot: %s", ended);
		});
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(s.serverCount(Items.ARROW) < 32, "no arrows were shot");
		clearTower(s, built);
	}

	/** A ghast hovering 4 blocks up (ghasts go for players within 4 blocks of their height), and a bow: it shoots the ghast down. */
	static void ghastShotDown(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 32), new ItemStack(Items.IRON_CHESTPLATE),
			new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.combatNight();
		// no fires from the fireballs: this is about shooting back, the fire escape has its own scenarios
		s.command("gamerule mob_griefing false");
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		s.atNormalSpeed(() -> {
			UUID ghast = s.server.computeOnServer(srv -> {
				var mob = EntityTypes.GHAST.create(srv.overworld(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				mob.snapTo(s.area.getX() + 12.5, GROUND + 4, s.area.getZ() + 0.5, 90, 0);
				mob.setPersistenceRequired();
				srv.overworld().addFreshEntity(mob);
				// a ghast picks players within 4 blocks of its own height; this one has picked the NPC
				mob.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
				return mob.getUUID();
			});
			for (int waited = 0; waited < 2400 && s.alive(ghast); waited += 20) {
				s.ctx.waitTicks(20);
			}
			Check.that(!s.alive(ghast), "the ghast is still alive; status %s", s.api.get("/status").json().get("guardian"));
			s.waitForGuardianEnd(after, 400);
			java.util.List<String> summaries = new java.util.ArrayList<>();
			for (var e : s.api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
				if (e.getAsJsonObject().get("type").getAsString().equals("guardian_ended")) {
					summaries.add(e.getAsJsonObject().get("summary").getAsString());
				}
			}
			Check.that(summaries.stream().anyMatch(summary -> summary.contains("shot") && summary.contains("ghast")), "no fight says it shot at the ghast: %s", summaries);
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * Under a roof 20 blocks up (as all over the Nether), a ghast 50 blocks off (they shoot from up to 64) hits it with a
	 * fireball; a stone sword only. It takes cover from the ghast: behind a wall (3 high, x 1 to 14, 3 blocks south) off
	 * to the side of straight away, where the ghast cannot see it. The ghast stands still (no AI); the hit is dealt as its
	 * fireball by command.
	 */
	static void ghastCoverUnderRoof(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		java.util.List<BlockPos> wall = new java.util.ArrayList<>();
		for (int x = 1; x <= 14; x++) {
			for (int y = 0; y < 3; y++) {
				wall.add(s.area.offset(x, y, -3));
			}
		}
		s.setBlocks(net.minecraft.world.level.block.Blocks.STONE, wall.toArray(BlockPos[]::new));
		BlockPos roofFrom = s.area.offset(-20, 20, -40);
		BlockPos roofTo = s.area.offset(20, 20, 14);
		s.fill(net.minecraft.world.level.block.Blocks.STONE, roofFrom, roofTo);
		int deaths = s.deaths();
		try {
			s.atNormalSpeed(() -> {
				UUID ghast = s.server.computeOnServer(srv -> {
					var mob = EntityTypes.GHAST.create(srv.overworld(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
					mob.snapTo(s.area.getX() + 0.5, GROUND + 4, s.area.getZ() + 50.5, 180, 0);
					mob.setPersistenceRequired();
					mob.setNoAi(true);
					srv.overworld().addFreshEntity(mob);
					return mob.getUUID();
				});
				clientEntity(s, ghast);
				long after = s.lastEventSeq();
				s.command("damage %s 3 minecraft:fireball by %s", PiAgentClientGameTests.NPC, ghast);
				JsonObject ended = s.waitForGuardianEnd(after, 600);
				JsonObject started = s.findEvent(after, "guardian_started");
				Check.that(started != null && started.get("reason").getAsString().contains("ghast"), "the fight was not about the ghast: %s", started);
				Check.equal("outcome", ended.get("outcome").getAsString(), "took_cover");
				Check.that(!ended.get("summary").getAsString().contains("found none"), "found no cover: %s", ended);
				Check.that(s.server.computeOnServer(srv -> {
					net.minecraft.world.entity.Mob mob = (net.minecraft.world.entity.Mob)srv.overworld().getEntity(ghast);
					return !mob.hasLineOfSight(PiAgentClientGameTests.Scenarios.npc(srv));
				}), "the ghast can still see it: %s", ended);
			});
		} finally {
			s.command("fill %d %d %d %d %d %d minecraft:air", roofFrom.getX(), roofFrom.getY(), roofFrom.getZ(), roofTo.getX(), roofTo.getY(), roofTo.getZ());
			s.setBlocks(net.minecraft.world.level.block.Blocks.AIR, wall.toArray(BlockPos[]::new));
		}
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * A one-wide stone pillar 6 high, 8 blocks east, standing in a lava moat (5 by 5, flush with the ground) so nobody gets to
	 * its foot, and a 4-high wall 3 blocks west running north (z 1 to 14).
	 */
	private static java.util.List<BlockPos> archerTower(PiAgentClientGameTests.Scenarios s) {
		java.util.List<BlockPos> built = new java.util.ArrayList<>();
		for (int y = 0; y < 6; y++) {
			built.add(s.area.offset(8, y, 0));
		}
		for (int z = 1; z <= 14; z++) {
			for (int y = 0; y < 4; y++) {
				built.add(s.area.offset(-3, y, z));
			}
		}
		java.util.List<BlockPos> moat = new java.util.ArrayList<>();
		for (int dx = 6; dx <= 10; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				if (dx != 8 || dz != 0) {
					moat.add(s.area.offset(dx, -1, dz));
				}
			}
		}
		s.setBlocks(net.minecraft.world.level.block.Blocks.STONE, built.toArray(BlockPos[]::new));
		s.setBlocks(net.minecraft.world.level.block.Blocks.LAVA, moat.toArray(BlockPos[]::new));
		built.addAll(moat);
		return built;
	}

	private static void clearTower(PiAgentClientGameTests.Scenarios s, java.util.List<BlockPos> built) {
		s.setBlocks(net.minecraft.world.level.block.Blocks.AIR, built.stream().filter(pos -> pos.getY() >= GROUND).toArray(BlockPos[]::new));
		s.setBlocks(net.minecraft.world.level.block.Blocks.GRASS_BLOCK, built.stream().filter(pos -> pos.getY() < GROUND).toArray(BlockPos[]::new));
	}

	/** A skeleton with a bow on top of the tower, slowed to a standstill so it cannot step off. */
	private static UUID spawnOnTower(PiAgentClientGameTests.Scenarios s) {
		return s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			var mob = EntityTypes.SKELETON.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(s.area.getX() + 8.5, GROUND + 6, s.area.getZ() + 0.5, 90, 0);
			mob.setPersistenceRequired();
			mob.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
			mob.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.SLOWNESS, 100_000, 9, false, false));
			level.addFreshEntity(mob);
			return mob.getUUID();
		});
	}

	/** A creeper and only a stone pickaxe: the pickaxe is better than a fist, so it fights (hit and back off) rather than running for ever. */
	static void creeperWithPickaxe(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID creeper = s.spawn(EntityTypes.CREEPER, 8, 0, null);
		JsonObject ended = s.waitForGuardianEnd(after, 2400);
		Check.equal("deaths", s.deaths(), deaths);
		Check.equal("ground blocks blown up", craters(s, 24), 0);
		Check.that(!s.alive(creeper) && ended.getAsJsonObject("killed").has("minecraft:creeper"), "the creeper was not killed: %s", ended);
	}

	/**
	 * A creeper at the bottom of a one-wide shaft five deep, the player on the rock beside the shaft: neither can get at
	 * the other. It leaves the creeper alone within seconds, saying where it is, does not take it up again while it stays
	 * down there, and the agent's own walk runs; put up on the rock nearer the player than it was, the creeper is taken
	 * up again.
	 */
	static void creeperOutOfReach(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		BlockPos c = s.area;
		s.fill(net.minecraft.world.level.block.Blocks.STONE, c.offset(-10, 0, -6), c.offset(6, 4, 6));
		s.fill(net.minecraft.world.level.block.Blocks.AIR, c.offset(3, 0, 0), c.offset(3, 4, 0));
		s.standOn(c.offset(0, 4, 0));
		s.combatNight();
		int deaths = s.deaths();
		try {
			s.atNormalSpeed(() -> {
				long after = s.lastEventSeq();
				UUID creeper = s.spawn(EntityTypes.CREEPER, 3, 0, null);
				JsonObject ended = s.waitForGuardianEnd(after, 2000);
				long endedSeq = ended.get("seq").getAsLong();
				s.ctx.waitTicks(200);
				JsonObject again = s.findEvent(endedSeq, "guardian_started");
				Check.that(again == null, "took the creeper up again at once: %s after %s", again, ended);
				Check.that(ended.get("seconds").getAsDouble() <= 20, "%s s on a creeper it cannot get at: %s", ended.get("seconds"), ended);
				Check.equal("outcome", ended.get("outcome").getAsString(), "left_alone");
				String where = (c.getX() + 3) + " " + PiAgentClientGameTests.GROUND + " " + c.getZ();
				Check.that(ended.get("summary").getAsString().contains("could not get at") && ended.get("summary").getAsString().contains(where),
					"the summary does not say it could not get at the creeper at %s: %s", where, ended);
				Check.that(s.alive(creeper), "the creeper died: %s", ended);

				// the agent's own actions run beside it
				Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":30000}",
					c.getX() - 3, PiAgentClientGameTests.GROUND + 5, c.getZ());
				Check.that(walked.ok(), "walking with the creeper left alone: %s", walked.json());

				// up on the rock, nearer than when it was left alone (on the side away from the shaft, so the hits do not knock it back
				// down; not yet within its fuse range of 3): it is taken up again and fought
				long before = s.lastEventSeq();
				s.server.runOnServer(srv -> {
					var npc = PiAgentClientGameTests.Scenarios.npc(srv);
					srv.overworld().getEntity(creeper).teleportTo(npc.getX() - 3.7, npc.getY(), npc.getZ());
				});
				JsonObject fought = s.waitForGuardianEnd(before, 1200);
				Check.that(s.findEvent(before, "guardian_started").get("reason").getAsString().contains("creeper"), "not taken up again: %s", fought);
				Check.that(!s.alive(creeper) && s.npcHealth() >= 14, "the creeper that came up is still alive or hurt it badly (health %.1f): %s", s.npcHealth(), fought);
			});
			Check.equal("deaths", s.deaths(), deaths);
		} finally {
			s.clearAround(10);
		}
	}

	/**
	 * Shot at by a skeleton it cannot see (it stands in a one-block shaft three high; the skeleton is 10 blocks off): the
	 * fight ends once nothing is in sight, and the report says the shooter is still there out of sight, not that the
	 * threat went away. Then, with the agent's pack limit at 2, a second hidden shooter makes a pack of two with the
	 * first, though only one is hurting it at a time: it gets away, saying so. The skeletons stand still (no AI), so the
	 * hits are dealt as theirs by command.
	 */
	static void shooterOutOfSight(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		java.util.List<BlockPos> shaft = new java.util.ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = 0; dy < 3; dy++) {
					if (dx != 0 || dz != 0) {
						shaft.add(s.area.offset(dx, dy, dz));
					}
				}
			}
		}
		s.setBlocks(net.minecraft.world.level.block.Blocks.STONE, shaft.toArray(BlockPos[]::new));
		try {
			UUID east = stillSkeleton(s, s.area.getX() + 10.5, GROUND, s.area.getZ() + 0.5);
			clientEntity(s, east);
			long after = s.lastEventSeq();
			s.command("damage %s 2 minecraft:arrow by %s", PiAgentClientGameTests.NPC, east);
			JsonObject ended = s.waitForGuardianEnd(after, 800);
			String summary = ended.get("summary").getAsString();
			Check.equal("outcome", ended.get("outcome").getAsString(), "lost_sight");
			Check.that(!summary.contains("went away"), "says the threat went away with the skeleton still there: %s", ended);
			Check.that(summary.contains("not over: lost sight of 1 skeleton shooting at it, ") && summary.contains("blocks away"), "the summary does not say where the shooter is: %s", ended);
			Check.that(ended.has("shootersOutOfSight") && ended.getAsJsonArray("shootersOutOfSight").size() == 1
				&& Math.abs(ended.getAsJsonArray("shootersOutOfSight").get(0).getAsJsonObject().get("distance").getAsDouble() - 10) < 1.5, "no shootersOutOfSight 10 blocks off: %s", ended);

			Api.Response set = s.api.act("{\"type\":\"reflex_policy\",\"fleeFromPackOf\":2}");
			Check.that(set.ok(), "set: %s", set.json());
			UUID west = stillSkeleton(s, s.area.getX() - 9.5, GROUND, s.area.getZ() + 0.5);
			clientEntity(s, west);
			long again = s.lastEventSeq();
			s.command("damage %s 2 minecraft:arrow by %s", PiAgentClientGameTests.NPC, east);
			// past the invulnerable ticks after a hit, so the second one counts
			s.ctx.waitTicks(25);
			s.command("damage %s 2 minecraft:arrow by %s", PiAgentClientGameTests.NPC, west);
			JsonObject pack = s.waitForGuardianEnd(again, 800);
			Check.that(pack.has("gotAwayBecause") && pack.get("gotAwayBecause").getAsString().contains("2 hostile mobs at once (1 of them shooting from out of sight)"),
				"two shooters, one out of sight, are not a pack of two: %s", pack);
		} finally {
			s.setBlocks(net.minecraft.world.level.block.Blocks.AIR, shaft.toArray(BlockPos[]::new));
		}
	}

	/**
	 * attack_entity on a skeleton up on the tower (6 high, in a lava moat: no way to within reach), carrying a bow and
	 * arrows: it shoots the skeleton dead and says how many arrows it shot and how many hit. The skeleton stands still (no
	 * AI): the reflex has no fight here, this is the agent's own attack.
	 */
	static void attackShootsOutOfReach(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 16));
		s.combatNight();
		java.util.List<BlockPos> built = archerTower(s);
		try {
			s.atNormalSpeed(() -> {
				UUID skeleton = stillSkeleton(s, s.area.getX() + 8.5, GROUND + 6, s.area.getZ() + 0.5);
				int id = clientEntity(s, skeleton);
				Api.Response attacked = s.api.act("{\"type\":\"attack_entity\",\"entityId\":%d,\"timeoutMs\":30000}", id);
				PiAgentClientGameTests.LOG.info("attack out of reach with a bow: {}", attacked.json());
				Check.that(attacked.ok() && attacked.data().get("killed").getAsBoolean(), "the skeleton was not shot dead: %s", attacked.json());
				Check.that(!s.alive(skeleton), "the server still has the skeleton alive: %s", attacked.json());
				Check.that(attacked.data().has("arrowsShot") && attacked.data().get("arrowsHit").getAsInt() >= 1, "no arrows shot and hit in the result: %s", attacked.json());
				Check.that(attacked.message().contains("arrow"), "the message does not say it shot: %s", attacked.json());
			});
			Check.that(s.serverCount(Items.ARROW) < 16, "no arrows were shot");
		} finally {
			clearTower(s, built);
		}
	}

	/** The same skeleton on the tower with only a sword: the attack fails within seconds, saying it is out of reach and no bow is carried. */
	static void attackOutOfReachNoBow(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD));
		s.combatNight();
		java.util.List<BlockPos> built = archerTower(s);
		try {
			s.atNormalSpeed(() -> {
				UUID skeleton = stillSkeleton(s, s.area.getX() + 8.5, GROUND + 6, s.area.getZ() + 0.5);
				int id = clientEntity(s, skeleton);
				long start = System.nanoTime();
				Api.Response attacked = s.api.act("{\"type\":\"attack_entity\",\"entityId\":%d,\"timeoutMs\":30000}", id);
				double seconds = (System.nanoTime() - start) / 1e9;
				PiAgentClientGameTests.LOG.info("attack out of reach without a bow ({} s): {}", seconds, attacked.json());
				Check.that(!attacked.ok() && attacked.message().contains("out of reach") && attacked.message().contains("no bow"),
					"the attack does not fail saying it is out of reach with no bow: %s", attacked.json());
				Check.that(seconds < 15, "took %.1f s to give up (the time limit is 30 s): %s", seconds, attacked.json());
				Check.that(s.alive(skeleton), "the skeleton died: %s", attacked.json());
			});
		} finally {
			clearTower(s, built);
		}
	}

	/** A skeleton with a bow that stands still (no AI: it neither moves nor shoots), at a spot; returns its id. */
	private static UUID stillSkeleton(PiAgentClientGameTests.Scenarios s, double x, double y, double z) {
		return s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			var mob = EntityTypes.SKELETON.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(x, y, z, 90, 0);
			mob.setPersistenceRequired();
			mob.setNoAi(true);
			mob.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
			level.addFreshEntity(mob);
			return mob.getUUID();
		});
	}

	/** The client's id for a server entity, once the client has it. */
	private static int clientEntity(PiAgentClientGameTests.Scenarios s, UUID uuid) {
		s.ctx.waitFor(mc -> findClient(mc, uuid) != null, 200);
		return s.ctx.computeOnClient(mc -> findClient(mc, uuid).getId());
	}

	/**
	 * Four pillagers with crossbows on open ground (no cover), as many as the agent's pack limit; a stone sword, a shield
	 * (carried, not held) and bread, food 12. Crossbow mobs show no aggression: it sees them aim (loading, loaded, head
	 * turned to it) and gets away before the first bolt lands. The pack keeps up with a sprint, so it walks away behind
	 * the shield whenever a bolt can come and runs between volleys: alive after 45 s, with half its health or more.
	 */
	static void crossbowPackRetreat(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BREAD, 8));
		s.combatNight();
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getFoodData().setFoodLevel(12));
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		Flight[] flight = new Flight[1];
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.PILLAGER, 10, -3, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 11, 0, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 10, 3, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 12, 1, new ItemStack(Items.CROSSBOW));
			flight[0] = watchFlight(s, 900, deaths);
		});
		JsonObject started = s.findEvent(after, "guardian_started");
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(started != null && started.get("health").getAsFloat() >= 20 && !started.get("reason").getAsString().startsWith("hurt"),
			"the reflex only started once a bolt hit: %s", started);
		Check.that(flight[0].blocked, "the shield never went up while getting away: %s", flight[0]);
		Check.that(s.npcHealth() >= 10, "health %.1f after 45 s of the pack: %s", s.npcHealth(), flight[0]);
	}

	/**
	 * As the live NPC died to a pillager patrol on its way to bed (2026-11-18: 15 armour, a shield held, its reflex
	 * settings a pack limit of 3 and escape by pillar; it pillared up in the open, was shot there with the shield down,
	 * and was hit 7 times getting away): walking across open ground in iron armour with an iron sword, a shield held,
	 * blocks and bread, four pillagers with crossbows come at it from ahead and ahead on both sides, 14-18 blocks off.
	 * Its own settings decide that it gets away and how (a pillar); what is tested is the shield there: up across the
	 * shots due while it stands on its pillar (a pillar keeps off blows, not shots), so at least half of the bolts that reach
	 * it up there while it keeps to its pillar (the guardian's pillar mode; once it runs it steps off) come at the shield
	 * raised, of 3 or more; and alive after 45 s, with half its health or more.
	 */
	static void crossbowAmbushWalking(PiAgentClientGameTests.Scenarios s) {
		// a scene where fewer than 3 bolts reach it while it stands on its pillar (it left the pillar for a run after the first,
		// or the patrol shot little) measures too little of the shield: set again a little way off, three scenes at most
		BlockPos home = s.area;
		try {
			for (int attempt = 1; ; attempt++) {
				java.util.List<ShotsTaken.Shot> up = ambushScene(s);
				if (up.size() < 3 && attempt < 3) {
					PiAgentClientGameTests.LOG.info("crossbow ambush: {} bolt(s) reached it on its pillar; setting the scene again", up.size());
					s.command("kill @e[type=minecraft:pillager]");
					for (int i = 0; i < 60 && !"idle".equals(s.guardianState()); i++) {
						s.ctx.waitTicks(5);
					}
					s.area = home.offset(0, 0, 64 * attempt);
					continue;
				}
				long raisedUp = up.stream().filter(ShotsTaken.Shot::raised).count();
				// one striking the side of the body gets past a raised shield (it counts as from beside it): about 1 in 10, so the
				// shield's being up is checked, not every bolt's being blocked
				Check.that(up.size() >= 3, "only %d bolts reached it on its pillar in three scenes, too few to measure the shield: %s", up.size(), ShotsTaken.shots());
				Check.that(raisedUp * 2 >= up.size(), "%d of the %d bolts that reached it on its pillar came at the shield raised: %s", raisedUp, up.size(), ShotsTaken.shots());
				return;
			}
		} finally {
			s.area = home;
		}
	}

	/** One scene of {@link #crossbowAmbushWalking}: the bolts that reached it while the guardian was in its pillar mode. */
	private static java.util.List<ShotsTaken.Shot> ambushScene(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BREAD, 8), new ItemStack(Items.COBBLESTONE, 32),
			new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			var inventory = npc.getInventory();
			for (int i = 0; i < inventory.getContainerSize(); i++) {
				if (inventory.getItem(i).is(Items.SHIELD)) {
					inventory.setItem(i, ItemStack.EMPTY);
				}
			}
			npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
		});
		s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
		s.combatNight();
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(), "the live NPC's reflex settings");
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		Flight[] flight = new Flight[1];
		s.atNormalSpeed(() -> {
			BlockPos far = s.area.offset(40, 0, 0);
			CompletableFuture<HttpResponse<String>> walk = s.api.actLater("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}",
				far.getX(), far.getY(), far.getZ());
			s.ctx.waitTicks(10);
			s.spawn(EntityTypes.PILLAGER, 15, -9, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 18, 2, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 14, 8, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 8, 13, new ItemStack(Items.CROSSBOW));
			flight[0] = watchFlight(s, 900, deaths);
			PiAgentClientGameTests.LOG.info("crossbow ambush walk: {}", s.api.await(walk).json());
		});
		java.util.List<ShotsTaken.Shot> up = ShotsTaken.shots().stream().filter(shot -> shot.mode().equals("pillar") && shot.feetAboveGround() >= 2).toList();
		PiAgentClientGameTests.LOG.info("crossbow ambush: {} health {}; shots at it {}, on its pillar in pillar mode {} ({} at the shield raised, {} blocked); ended {}", flight[0], s.npcHealth(),
			ShotsTaken.shots().size(), up.size(), up.stream().filter(ShotsTaken.Shot::raised).count(), up.stream().filter(ShotsTaken.Shot::blocked).count(),
			s.findEvent(after, "guardian_ended"));
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(flight[0].states().contains("pillar"), "it did not pillar up (its escape setting): %s", flight[0]);
		Check.that(s.npcHealth() >= 10, "health %.1f after 45 s of the patrol: %s", s.npcHealth(), flight[0]);
		return up;
	}

	/**
	 * As the live NPC was shot down by a pillager patrol on open ground (2026-11-20: iron armour and a shield, its reflex
	 * settings flee at health 6, when shot at health 10, a pack of 3 and escape by pillar; it backed away behind the
	 * raised shield with all of them 7-11 blocks off and was hit 8 times in 25 s, and later fled into water): three
	 * pillagers with crossbows 11-14 blocks off on open grass, a pond straight behind it, a short wall off to one side.
	 * Its settings decide that it gets away; what is tested is how: alive after 60 s with half its health or more, and
	 * not in the water while they shoot at it.
	 */
	static void crossbowOpenRetreat(PiAgentClientGameTests.Scenarios s) {
		openRetreat(s, 3);
	}

	/** The same with six pillagers (the live patrol was seven): no shield-walk keeps them all off. */
	static void crossbowPatrolOpen(PiAgentClientGameTests.Scenarios s) {
		openRetreat(s, 6);
	}

	private static void openRetreat(PiAgentClientGameTests.Scenarios s, int pillagers) {
		ShotsTaken.start();
		s.goToArea();
		s.clearAround(20);
		// the pond straight behind (away from the shooters), two deep, and a wall three high off to the left behind
		s.fill(net.minecraft.world.level.block.Blocks.WATER, s.area.offset(-12, -2, -7), s.area.offset(-3, -1, 7));
		s.fill(net.minecraft.world.level.block.Blocks.COBBLESTONE, s.area.offset(-3, 0, 8), s.area.offset(-3, 2, 10));
		try {
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BREAD, 8), new ItemStack(Items.COBBLESTONE, 32),
				new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				var inventory = npc.getInventory();
				for (int i = 0; i < inventory.getContainerSize(); i++) {
					if (inventory.getItem(i).is(Items.SHIELD)) {
						inventory.setItem(i, ItemStack.EMPTY);
					}
				}
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				s.spawn(EntityTypes.PILLAGER, 11, -4, new ItemStack(Items.CROSSBOW));
				s.spawn(EntityTypes.PILLAGER, 14, 1, new ItemStack(Items.CROSSBOW));
				s.spawn(EntityTypes.PILLAGER, 12, 5, new ItemStack(Items.CROSSBOW));
				for (int i = 3; i < pillagers; i++) {
					s.spawn(EntityTypes.PILLAGER, 13 + i % 2, -6 + 3 * i, new ItemStack(Items.CROSSBOW));
				}
				flight[0] = watchFlight(s, 1200, deaths);
			});
			long through = ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count();
			PiAgentClientGameTests.LOG.info("crossbow open retreat: {} health {}; shots at it {}, {} got through; ended {}", flight[0], s.npcHealth(),
				ShotsTaken.shots().size(), through, s.findEvent(after, "guardian_ended"));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(flight[0].wetTicks() <= 20, "%d ticks in the water while getting away from them: %s", flight[0].wetTicks(), flight[0]);
			Check.that(s.npcHealth() >= 10, "health %.1f after 60 s of the patrol: %s", s.npcHealth(), flight[0]);
		} finally {
			s.command("kill @e[type=minecraft:pillager]");
			s.clearAround(20);
		}
	}

	/**
	 * Down in a pond with a pillager patrol shooting at it (chased off its pillar it had run in, and swam along under the bank
	 * behind its raised shield for 17 s, sinking, shot at all the while: 2026-12-22): every way starts in water there, so none
	 * counted as open. It swims to the nearest bank it can climb out on first, and gets away from there.
	 */
	static void crossbowInPond(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.clearAround(20);
		s.fill(net.minecraft.world.level.block.Blocks.WATER, s.area.offset(-12, -2, -7), s.area.offset(-3, -1, 7));
		try {
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BREAD, 8), new ItemStack(Items.COBBLESTONE, 32),
				new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD)));
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				BlockPos in = s.area.offset(-7, -1, 4);
				s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(srv.overworld(), in.getX() + 0.5, in.getY(), in.getZ() + 0.5, Set.of(), 0, 0, true));
				s.ctx.waitFor(mc -> mc.player.isInWater(), 40);
				s.spawn(EntityTypes.PILLAGER, 4, -4, new ItemStack(Items.CROSSBOW));
				s.spawn(EntityTypes.PILLAGER, 6, 1, new ItemStack(Items.CROSSBOW));
				s.spawn(EntityTypes.PILLAGER, 5, 5, new ItemStack(Items.CROSSBOW));
				flight[0] = watchFlight(s, 400, deaths);
			});
			PiAgentClientGameTests.LOG.info("crossbow in pond: {} health {}; shots at it {}; ended {}", flight[0], s.npcHealth(), ShotsTaken.shots().size(),
				s.findEvent(after, "guardian_ended"));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(flight[0].wetTicks() <= 80, "%d ticks in the water with them shooting at it: %s", flight[0].wetTicks(), flight[0]);
		} finally {
			s.command("kill @e[type=minecraft:pillager]");
			s.clearAround(20);
		}
	}
	/**
	 * As the live NPC died to skeletons in a cave (2026-11-20 11:09Z): digging a one-wide tunnel in iron armour with a shield
	 * held, an iron sword, a bow, blocks and bread, its reflex settings flee at health 6, when shot at health 10, a pack of 3 and
	 * escape by pillar, it opened a hole up into a large dark cave at the end of its tunnel, zombies and skeletons in it,
	 * pillared up into the cave, ran from its pillar across the cave away from them (deeper in, 38 blocks), shot in the back
	 * with the shield down, and died in 22 s. The cave here is that cave, block for block (air or solid, from its Baritone
	 * cache: {@code scenes/cave-skeleton.txt}), its tunnel and the passage it came along open; it walks in to the tunnel's end,
	 * and three skeletons with bows, six zombies, a creeper and a spider in the cave come after it, on hard (the live
	 * server's). Its settings decide that it gets away; what is tested is how: alive after 60 s, never down to its own
	 * flee-at-health limit (6). The guardian of 87c350f failed it 3 times in 10 and died twice (2026-12-24: blown up by the
	 * creeper with the shield down, then shot); the one after it, 1 time in 20 (down to 4.8), with no death. It
	 * takes a minute and a half and is a fight with luck in it: on request only ({@code -Ponly=cave-skeletons}).
	 */
	static void caveSkeletons(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		Scene cave = Scene.load("/scenes/cave-skeleton.txt");
		// the scene's (x, y, z) of the end of its tunnel, where it stood digging, goes to the area; the scene's bottom a block
		// above the superflat's ground, under a stone floor, a stone roof over it
		int ox = s.area.getX() + 1273;
		int oz = s.area.getZ() + 172;
		int oy = GROUND + 1 - cave.y0;
		BlockPos stand = new BlockPos(ox - 1241, oy - 27, oz - 162);
		BlockPos dig = new BlockPos(ox - 1273, oy - 26, oz - 172);
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
			var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
			for (int y = cave.y0 - 1; y <= cave.y0 + cave.ys; y++) {
				for (int z = cave.z0 - 1; z <= cave.z0 + cave.zs; z++) {
					for (int x = cave.x0 - 1; x <= cave.x0 + cave.xs; x++) {
						level.setBlock(new BlockPos(ox + x, oy + y, oz + z), cave.air(x, y, z) ? air : stone, 2);
					}
				}
			}
			// its tunnel as it was dug, to the hole it opened at its end into the cave (closed again since: the cache has that block)
			for (int[] cell : new int[][] {{-1270, -168}, {-1271, -168}, {-1272, -168}, {-1273, -168}, {-1273, -169}, {-1273, -170}, {-1273, -171}, {-1273, -172}}) {
				for (int y = -26; y <= -25; y++) {
					level.setBlock(new BlockPos(ox + cell[0], oy + y, oz + cell[1]), air, 2);
				}
			}
			level.setBlock(new BlockPos(ox - 1273, oy - 24, oz - 172), air, 2);
			// the way it came to the tunnel from where it came down into the cave (it walked it without digging; the cache has blocks
			// put since in it): a passage one wide, two high
			var floor = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
			for (int x = -1269; x <= -1241; x++) {
				level.setBlock(new BlockPos(ox + x, oy - 27, oz - 168), floor, 2);
				level.setBlock(new BlockPos(ox + x, oy - 26, oz - 168), air, 2);
				level.setBlock(new BlockPos(ox + x, oy - 25, oz - 168), air, 2);
			}
			for (int z = -167; z <= -162; z++) {
				level.setBlock(new BlockPos(ox - 1241, oy - 27, oz + z), floor, 2);
				level.setBlock(new BlockPos(ox - 1241, oy - 26, oz + z), air, 2);
				level.setBlock(new BlockPos(ox - 1241, oy - 25, oz + z), air, 2);
			}
			PiAgentClientGameTests.Scenarios.npc(srv).teleportTo(level, stand.getX() + 0.5, stand.getY() + 1, stand.getZ() + 0.5, Set.of(), 180, 0, true);
		});
		try {
			s.standOn(stand);
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 16),
				new ItemStack(Items.BREAD, 8), new ItemStack(Items.COBBLED_DEEPSLATE, 64),
				new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				var inventory = npc.getInventory();
				for (int i = 0; i < inventory.getContainerSize(); i++) {
					if (inventory.getItem(i).is(Items.SHIELD)) {
						inventory.setItem(i, ItemStack.EMPTY);
					}
				}
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			// a creeper's blast still hurts; the cave stays as it is
			s.command("gamerule mob_griefing false");
			// the live server's difficulty: its hits on the NPC in iron (15 points) were a zombie's 2.2 and a spider's 1.4, which are
			// hard's 4.5 and 3 (normal's 3 and 2 come to 1.4 and 0.9 through that armour)
			s.command("difficulty hard");
			int deaths = s.deaths();
			// it walks from where the live NPC came down into the cave, along the cave's south side and its tunnel, to the end it was
			// digging at, under the hole (the way it came; the live NPC's last two moves)
			Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"timeoutMs\":90000}", PiAgentClientGameTests.Scenarios.posJson(dig));
			Check.that(walked.ok() && s.ctx.computeOnClient(mc -> mc.player.blockPosition().distManhattan(dig) <= 1), "did not walk to the end of its tunnel: %s", walked.json());
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				// in the cave above and around the hole, as the live NPC's were (a creeper 7 blocks off in the fight before; within 24
				// blocks 4 zombies and 2 skeletons, one 11 blocks off, when it began; 6 zombies, 3 skeletons, the creeper and a spider
				// within 64 when it died), all after it
				int[][] skeletons = {{-1267, -181}, {-1279, -185}, {-1298, -186}};
				int[][] zombies = {{-1266, -176}, {-1277, -179}, {-1284, -177}, {-1290, -183}, {-1256, -180}, {-1305, -186}};
				for (int[] at : skeletons) {
					caveMob(s, cave, ox, oy, oz, EntityTypes.SKELETON, at, new ItemStack(Items.BOW));
				}
				for (int[] at : zombies) {
					caveMob(s, cave, ox, oy, oz, EntityTypes.ZOMBIE, at, null);
				}
				caveMob(s, cave, ox, oy, oz, EntityTypes.CREEPER, new int[] {-1269, -178}, null);
				caveMob(s, cave, ox, oy, oz, EntityTypes.SPIDER, new int[] {-1294, -180}, null);
				// back in its tunnel: the part dug through the rock, from under the hole to where the passage it came along meets the cave
				flight[0] = watchFlight(s, 1200, deaths, p -> {
					int x = net.minecraft.util.Mth.floor(p.x) - ox;
					int y = net.minecraft.util.Mth.floor(p.y + 0.01) - oy;
					int z = net.minecraft.util.Mth.floor(p.z) - oz;
					return y == -26 && (x == -1273 && z >= -171 && z <= -169 || z == -168 && x >= -1273 && x <= -1265);
				});
			});
			net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
			long through = ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count();
			PiAgentClientGameTests.LOG.info("cave skeletons: {} health {}; shots at it {}, {} got through; at scene {} {} {}; ended {}", flight[0], s.npcHealth(),
				ShotsTaken.shots().size(), through, Math.round(at.x - ox), Math.round(at.y - oy), Math.round(at.z - oz), s.findEvent(after, "guardian_ended"));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			// whether it went back into its tunnel when it ran is logged (marked), not checked: on 5ff6a52 it ran deeper into the cave in
			// most runs and survived; going back along the way it came (tried 2026-11-20) got it cornered where that way ended (run12
			// cave-skeleton-report.md)
			Check.that(flight[0].lowest() >= 6, "health down to %.1f in the cave (now %.1f): %s", flight[0].lowest(), s.npcHealth(), flight[0]);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
				for (int y = cave.y0 - 1; y <= cave.y0 + cave.ys; y++) {
					for (int z = cave.z0 - 1; z <= cave.z0 + cave.zs; z++) {
						for (int x = cave.x0 - 1; x <= cave.x0 + cave.xs; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), air, 2);
						}
					}
				}
			});
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/** A mob of the cave scene on the floor of its column nearest the bottom, after the NPC. */
	private static void caveMob(PiAgentClientGameTests.Scenarios s, Scene cave, int ox, int oy, int oz,
		net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.Mob> type, int[] at, ItemStack held) {
		int feet = cave.floor(at[0], at[1]);
		Check.that(feet != Integer.MIN_VALUE, "no floor in the scene at %d %d", at[0], at[1]);
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var mob = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(ox + at[0] + 0.5, oy + feet, oz + at[1] + 0.5, 0, 0);
			mob.setPersistenceRequired();
			if (held != null) {
				mob.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, held.copy());
			}
			level.addFreshEntity(mob);
			mob.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
		});
	}

	/** Terrain from a scene file: air or solid per block, in the scene's own coordinates. */
	private record Scene(int x0, int z0, int y0, int xs, int zs, int ys, boolean[] open) {
		static Scene load(String resource) {
			try (var in = Combat.class.getResourceAsStream(resource)) {
				java.util.List<String> lines = new java.io.BufferedReader(new java.io.InputStreamReader(Check.notNull(in, "no %s", resource),
					java.nio.charset.StandardCharsets.UTF_8)).lines().filter(line -> !line.startsWith("# ")).toList();
				int[] head = java.util.Arrays.stream(lines.get(0).trim().split(" ")).mapToInt(Integer::parseInt).toArray();
				boolean[] open = new boolean[head[3] * head[4] * head[5]];
				for (int i = 0; i < head[4] * head[5]; i++) {
					String row = lines.get(1 + i);
					for (int x = 0; x < head[3]; x++) {
						open[i * head[3] + x] = row.charAt(x) != '#';
					}
				}
				return new Scene(head[0], head[1], head[2], head[3], head[4], head[5], open);
			} catch (java.io.IOException e) {
				throw new AssertionError(resource, e);
			}
		}

		boolean air(int x, int y, int z) {
			if (x < x0 || x >= x0 + xs || y < y0 || y >= y0 + ys || z < z0 || z >= z0 + zs) {
				return false;
			}
			return open[((y - y0) * zs + (z - z0)) * xs + (x - x0)];
		}

		/** The lowest feet height in a column with solid below and room for a body; MIN_VALUE if none. */
		int floor(int x, int z) {
			for (int y = y0 + 1; y < y0 + ys - 1; y++) {
				if (!air(x, y - 1, z) && air(x, y, z) && air(x, y + 1, z)) {
					return y;
				}
			}
			return Integer.MIN_VALUE;
		}

		/** The lowest feet height in a column with solid below and open sky's room above (4 clear: not a pocket under the ground); MIN_VALUE if none. */
		int ground(int x, int z) {
			for (int y = y0 + 1; y < y0 + ys - 4; y++) {
				if (!air(x, y - 1, z) && air(x, y, z) && air(x, y + 1, z) && air(x, y + 2, z) && air(x, y + 3, z)) {
					return y;
				}
			}
			return Integer.MIN_VALUE;
		}
	}

	/**
	 * Walking out through a doorway in a long wall onto open ground (low on health, a wooden sword), two skeletons come at
	 * it from ahead, a little to one side: with no cover near ahead or to the sides it would run across the open under
	 * their arrows; the way it came, back through the doorway, puts the wall between them. It gets behind the wall.
	 */
	static void archerBackThroughDoor(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.clearAround(24);
		s.giveOnly(new ItemStack(Items.WOODEN_SWORD));
		s.combatNight();
		// a wall 3 high from 18 north to 18 south, 3 blocks east of the area, with a doorway 2 high at its middle
		java.util.List<BlockPos> wall = new java.util.ArrayList<>();
		for (int z = -18; z <= 18; z++) {
			for (int y = 0; y < 3; y++) {
				if (z != 0 || y == 2) {
					wall.add(s.area.offset(3, y, z));
				}
			}
		}
		try {
			s.setBlocks(net.minecraft.world.level.block.Blocks.STONE, wall.toArray(BlockPos[]::new));
			// out through the doorway and a few steps on, south-east
			BlockPos out = s.area.offset(8, 0, 5);
			Api.Response walked = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"timeoutMs\":30000}", PiAgentClientGameTests.Scenarios.posJson(out));
			Check.that(walked.ok(), "did not walk out through the doorway: %s", walked.json());
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(5));
			s.ctx.waitFor(mc -> mc.player.getHealth() <= 5, 100);
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			boolean[] behindWall = {false};
			s.atNormalSpeed(() -> {
				s.spawn(EntityTypes.SKELETON, 16, -6, new ItemStack(Items.BOW));
				s.spawn(EntityTypes.SKELETON, 18, 4, new ItemStack(Items.BOW));
				for (int waited = 0; waited < 600 && s.deaths() == deaths && !behindWall[0]; waited += 5) {
					net.minecraft.world.phys.Vec3 at = s.ctx.computeOnClient(mc -> mc.player.position());
					behindWall[0] = at.x - s.area.getX() < 2.7;
					s.ctx.waitTicks(5);
				}
			});
			JsonObject ended = s.findEvent(after, "guardian_ended");
			PiAgentClientGameTests.LOG.info("archer back through door: behind the wall {}, health {}, shots at it {}; ended {}", behindWall[0], s.npcHealth(),
				ShotsTaken.shots().size(), ended);
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(behindWall[0], "it never got back behind the wall while running from the skeletons: %s", ended);
		} finally {
			s.command("kill @e[type=minecraft:skeleton]");
			s.setBlocks(net.minecraft.world.level.block.Blocks.AIR, wall.toArray(BlockPos[]::new));
		}
	}

	/**
	 * As the live NPC died to trident drowned (2026-11-21 12:55Z, hard): up on its escape pillar (feet 6 above the ground
	 * there) beside a lake at night, a zombie at the pillar's foot, health 12 and food 17 (no healing), in iron armour
	 * (15 points) with a shield in the off-hand, an iron sword in hand, a bow and 3 arrows, a few blocks, stone tools and no
	 * food, its reflex settings flee at health 6, when shot at health 10, a pack of 3 and escape by pillar: drowned with
	 * tridents in the lake 18-24 blocks off come for it. A trident through that armour takes 7.7, so two kill it from 12; a
	 * shield blocks about 26 of them before it breaks. It lives through 60 s of it and is never down to 3. The guardian of
	 * 7f7519c failed 9 of 10 (died in 5, down to 1.3 or less in 4 more): on the pillar's top it ran on the spot from them,
	 * and shot back, with the shield down; with the fix it walls itself in on their side and was at 12 in 10 of 10 (run12
	 * trident-pillar-report.md).
	 */
	static void pillarTridentDrowned(PiAgentClientGameTests.Scenarios s) {
		underFireOnColumn(s, "pillar trident drowned", 6, true, 12, 17, 3, new ItemStack[] {new ItemStack(Items.IRON_SWORD), new ItemStack(Items.STONE_PICKAXE),
			new ItemStack(Items.STONE_AXE), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 3), new ItemStack(Items.COBBLESTONE, 5), new ItemStack(Items.DIRT, 8),
			new ItemStack(Items.TORCH, 28), new ItemStack(Items.POISONOUS_POTATO)}, () -> java.util.List.of(
				// a zombie at the pillar's foot, waiting (it cannot reach up there), and the drowned out in the lake
				s.spawn(EntityTypes.ZOMBIE, -1, 1, null),
				s.spawn(EntityTypes.DROWNED, 22, 4, new ItemStack(Items.TRIDENT)),
				s.spawn(EntityTypes.DROWNED, 18, -9, new ItemStack(Items.TRIDENT))));
	}

	/**
	 * Up on a one-wide scaffold column (feet 8 above the ground), as when building something tall, in iron armour with a
	 * shield in the off-hand, an iron sword and the cobblestone it builds with, health 20 on hard, the live NPC's reflex
	 * settings: two skeletons 14-16 blocks off come for it at night. No step takes it off up there; it lives through 60 s
	 * and is never down to 10. The guardian of 7f7519c failed 6 of 10 (died in 2), running on the spot up there with the
	 * shield down between shots; with the fix 10 of 10, lowest 16.9.
	 */
	static void scaffoldSkeletons(PiAgentClientGameTests.Scenarios s) {
		underFireOnColumn(s, "scaffold skeletons", 8, false, 20, 20, 10, new ItemStack[] {new ItemStack(Items.IRON_SWORD), new ItemStack(Items.IRON_PICKAXE),
			new ItemStack(Items.COBBLESTONE, 32)}, () -> java.util.List.of(
				s.spawn(EntityTypes.SKELETON, 14, -3, new ItemStack(Items.BOW)),
				s.spawn(EntityTypes.SKELETON, -6, 15, new ItemStack(Items.BOW))));
	}

	/**
	 * Up on the same one-wide column with one skeleton on a ledge 11 blocks off that stands still, sees it over a wall two high and
	 * shoots every two seconds: between its shots it finishes its walls on that side (beside its block, at its feet, at its head), and then no shot reaches it, rather
	 * than standing behind the shield without a gap, which wears it and leaves its other sides open to the next archer
	 * (2026-12-24: 15 s on end in scaffold-skeletons, then shot off the column by the second, a death).
	 */
	static void columnArcherWalled(PiAgentClientGameTests.Scenarios s) {
		int height = 8;
		int[] late = new int[1];
		int[] walls = new int[1];
		underFireOnColumn(s, "column archer walled", height, false, 20, 20, 10, new ItemStack[] {new ItemStack(Items.IRON_SWORD), new ItemStack(Items.COBBLESTONE, 32)}, 400,
			() -> {
				BlockPos ledge = s.area.offset(11, 3, -3);
				s.fill(Blocks.DIRT, ledge.below(3), ledge);
				UUID archer = s.spawn(EntityTypes.SKELETON, 11, -3, new ItemStack(Items.BOW));
				s.server.runOnServer(srv -> {
					if (srv.overworld().getEntity(archer) instanceof Mob mob) {
						mob.teleportTo(ledge.getX() + 0.5, ledge.getY() + 1, ledge.getZ() + 0.5);
						mob.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
					}
				});
				return List.of(archer);
			}, () -> {
				late[0] = ShotsTaken.shots().size();
				walls[0] = s.server.computeOnServer(srv -> (int)java.util.stream.IntStream.rangeClosed(height - 1, height + 1)
					.filter(y -> !srv.overworld().getBlockState(s.area.offset(1, y, 0)).isAir()).count());
			});
		Check.equal("blocks of the wall on the archer's side", walls[0], 3);
		Check.that(late[0] <= 5, "%d shots reached it in 20 s: it never got its walls up", late[0]);
	}

	/**
	 * Two skeletons that hurt it are 38 blocks off to the west (far out of their range, standing still), three zombies come at it
	 * from 7 blocks to the east, on open ground: getting away, it runs from the zombies, not from the archers into them
	 * (2026-12-24, cave-skeletons: round and round in a pocket for 15 s with a zombie at it, away from two archers 34 and 43
	 * blocks off). The zombies are further off after a few seconds than when they came.
	 */
	static void farArchersNearZombies(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(20);
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS),
			new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD)));
		s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
		s.combatNight();
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"run\"}").ok(),
			"the live NPC's reflex settings, getting away on foot");
		int deaths = s.deaths();
		try {
			double[] gap = {99, 0};
			float[] lowest = {20};
			s.atNormalSpeed(() -> {
				List<UUID> archers = List.of(s.spawn(EntityTypes.SKELETON, -9, -2, new ItemStack(Items.BOW)), s.spawn(EntityTypes.SKELETON, -9, 2, new ItemStack(Items.BOW)));
				for (UUID id : archers) {
					s.server.runOnServer(srv -> {
						Mob archer = (Mob)srv.overworld().getEntity(id);
						archer.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
						archer.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
					});
				}
				// both seen shooting at it: it knows them for attackers from then on, near or far
				s.ctx.waitTicks(60);
				double x = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getX());
				double z = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getZ());
				s.server.runOnServer(srv -> {
					srv.overworld().getEntity(archers.get(0)).teleportTo(x - 38, GROUND, z - 4);
					srv.overworld().getEntity(archers.get(1)).teleportTo(x - 38, GROUND, z + 4);
				});
				List<UUID> zombies = new ArrayList<>();
				for (int dz = -2; dz <= 2; dz += 2) {
					zombies.add(s.spawn(EntityTypes.ZOMBIE, x - s.area.getX() - 0.5 + 7, z - s.area.getZ() - 0.5 + dz, null));
				}
				s.server.runOnServer(srv -> zombies.forEach(id -> ((Mob)srv.overworld().getEntity(id)).setTarget(PiAgentClientGameTests.Scenarios.npc(srv))));
				for (int t = 0; t < 100; t += 5) {
					s.ctx.waitTicks(5);
					// (all three still after it: one gone would be no sign that it got away)
					gap[1] = s.server.computeOnServer(srv -> zombies.stream().map(id -> srv.overworld().getEntity(id))
						.mapToDouble(zombie -> zombie == null || !zombie.isAlive() ? 0 : zombie.distanceTo(PiAgentClientGameTests.Scenarios.npc(srv))).min().orElse(0));
					gap[0] = Math.min(gap[0], gap[1]);
					lowest[0] = Math.min(lowest[0], s.npcHealth());
				}
			});
			PiAgentClientGameTests.LOG.info("far archers near zombies: nearest zombie {} at its nearest, {} after 5 s; lowest {}", gap[0], gap[1], lowest[0]);
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(gap[0] > 3.5 && gap[1] > 7, "it ran into the zombies: %.1f off at the nearest, %.1f after 5 s (lowest health %.1f)", gap[0], gap[1], lowest[0]);
		} finally {
			s.command("kill @e[type=!minecraft:player]");
		}
	}

	/**
	 * Boxed in with two skeletons in a stone room 4 by 3, its settings saying to get away from any that shoot, nothing to build with: there
	 * is nowhere to get to and they are within arm's length. It strikes them between their shots (behind the shield for each),
	 * and lives (2026-12-24, cave-skeletons: 60 s in one corner without a blow struck at two skeletons 1-2 blocks off).
	 */
	static void boxedInWithArchers(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.clearAround(20);
		s.fill(Blocks.STONE, s.area.offset(-1, 0, -1), s.area.offset(4, 3, 3));
		s.fill(Blocks.AIR, s.area.offset(0, 0, 0), s.area.offset(3, 2, 2));
		try {
			s.standOn(s.area.offset(0, -1, 1));
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS),
				new ItemStack(Items.IRON_BOOTS));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD)));
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":20,\"fleeFromPackOf\":2,\"escape\":\"run\"}").ok(),
				"reflex settings: away from any that shoot");
			s.command("difficulty hard");
			int deaths = s.deaths();
			Flight[] flight = new Flight[1];
			int[] left = new int[1];
			s.atNormalSpeed(() -> {
				List<UUID> archers = List.of(s.spawn(EntityTypes.SKELETON, 3, 0, new ItemStack(Items.BOW)), s.spawn(EntityTypes.SKELETON, 3, 2, new ItemStack(Items.BOW)));
				s.server.runOnServer(srv -> archers.forEach(id -> ((Mob)srv.overworld().getEntity(id)).setTarget(PiAgentClientGameTests.Scenarios.npc(srv))));
				flight[0] = watchFlight(s, 600, deaths);
				left[0] = (int)archers.stream().filter(s::alive).count();
			});
			PiAgentClientGameTests.LOG.info("boxed in with archers: {} health {}; {} of 2 left; shots at it {}, {} got through", flight[0], s.npcHealth(), left[0],
				ShotsTaken.shots().size(), ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count());
			Check.equal("deaths", s.deaths(), deaths);
			Check.equal("skeletons left after 30 s boxed in with them", left[0], 0);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.clearAround(20);
		}
	}

	/** What blasts took from the NPC ({@link #creeperInTunnel}): health lost to each, as the server counts it. */
	private static final List<Float> blasts = new ArrayList<>();
	private static boolean blastsRegistered;

	/**
	 * In a tunnel two wide and three high, three skeletons with bows (standing still) 9-13 blocks off at one end and a
	 * creeper 7 blocks off toward the dead end at the other, hard, iron armour, a shield held, the live NPC's reflex settings:
	 * getting away from the archers takes it to the creeper, which lights its fuse beside it. The blast is taken on the shield
	 * (faced and up before the fuse runs out, whatever else is about) or got away from, not in the back at full health
	 * (cave-skeletons, 2026-12-19: blown up from 20 health behind a shield turned to the others). It lives.
	 */
	static void creeperInTunnel(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		synchronized (blasts) {
			blasts.clear();
		}
		if (!blastsRegistered) {
			blastsRegistered = true;
			ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, taken, blocked) -> {
				if (entity instanceof ServerPlayer player && player.getGameProfile().name().equals(PiAgentClientGameTests.NPC)
					&& source.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION)) {
					PiAgentClientGameTests.LOG.info("blast at the NPC: {} of {} taken, shield {}, from {}", taken, base, blocked ? "blocked it" : "did not block it", source.getSourcePosition());
					synchronized (blasts) {
						blasts.add(taken);
					}
				}
			});
		}
		s.goToArea();
		s.clearAround(20);
		s.fill(Blocks.STONE, s.area.offset(-10, 0, -1), s.area.offset(16, 3, 2));
		s.fill(Blocks.AIR, s.area.offset(-8, 0, 0), s.area.offset(15, 2, 1));
		try {
			s.standOn(s.area.offset(0, -1, 0));
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.COBBLESTONE, 32), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET),
				new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD)));
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD), 100);
			s.combatNight();
			s.command("gamerule mob_griefing false");
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"run\"}").ok(),
				"the live NPC's reflex settings, getting away on foot");
			s.command("difficulty hard");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				List<UUID> mobs = List.of(s.spawn(EntityTypes.SKELETON, 9, 0, new ItemStack(Items.BOW)), s.spawn(EntityTypes.SKELETON, 11, 1, new ItemStack(Items.BOW)),
					s.spawn(EntityTypes.SKELETON, 13, 0, new ItemStack(Items.BOW)), s.spawn(EntityTypes.CREEPER, -7, 0, null));
				s.server.runOnServer(srv -> {
					var npc = PiAgentClientGameTests.Scenarios.npc(srv);
					for (UUID id : mobs) {
						if (srv.overworld().getEntity(id) instanceof Mob mob) {
							if (!(mob instanceof net.minecraft.world.entity.monster.Creeper)) {
								mob.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
							}
							mob.setTarget(npc);
						}
					}
				});
				flight[0] = watchFlight(s, 300, deaths);
			});
			List<Float> taken;
			synchronized (blasts) {
				taken = List.copyOf(blasts);
			}
			PiAgentClientGameTests.LOG.info("creeper in tunnel: {} health {}; blasts {}; shots at it {}, {} got through; ended {}", flight[0], s.npcHealth(), taken,
				ShotsTaken.shots().size(), ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count(), s.findEvent(after, "guardian_ended"));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(!taken.isEmpty(), "no blast near it: the creeper never came to it (%s)", flight[0]);
			Check.that(taken.stream().allMatch(health -> health < 4), "a creeper's blast taken without the shield: %s, %s", taken, flight[0]);
		} finally {
			s.command("difficulty normal");
			s.command("gamerule mob_griefing true");
			s.command("kill @e[type=!minecraft:player]");
			s.clearAround(20);
		}
	}

	/**
	 * As the live NPC died to three pillagers close by in a hollow (2026-11-22 00:12Z, hard: iron armour, a shield held,
	 * an iron sword, a bow, blocks and food, health 20, its reflex settings flee at health 6, when shot at health 10, a pack
	 * of 3 and escape by pillar): they kept within 2-8 blocks of it while it ran for 45 s, and 7 bolts got through, most
	 * with the shield rising or down, in the air at a sprint, three in the back. The hollow is that one, block for block
	 * (air or solid, from its Baritone cache: {@code scenes/pillager-hollow.txt}): a floor 12 by 6 some 16 blocks down,
	 * a cliff on its east side, a shelf 8 up on its north, a slope up its west side and a ramp out to the south. It stands
	 * where it died, in a nook at the floor's north-west corner, at a chest set in the wall and under a block jutting over
	 * its head (the live NPC was at a chest when they came, and ran rather than pillared); three pillagers with crossbows 6-7
	 * blocks off across the floor come for it. Its settings decide that it gets away; what is tested is how: alive after 60
	 * s, never down to its own flee-at-health limit (6). The guardian of 34b21a7 failed 9 of 10 (6 died): run in the back
	 * with the shield down (its look at a shooter below crossed the ground in reach, so the shield stayed down), or turned
	 * away from them on its pillar by its own blocked bolts bouncing back; with the fix 10 of 10, lowest 7.5 (run12
	 * pillager-close-report.md).
	 */
	static void pillagerTrioClose(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		Scene hollow = Scene.load("/scenes/pillager-hollow.txt");
		// the scene's (x, z) where it died goes to the area; the scene's bottom on the superflat's ground
		int ox = s.area.getX() + 1128;
		int oz = s.area.getZ() + 126;
		int oy = GROUND - hollow.y0;
		BlockPos nook = new BlockPos(ox - 1128, oy + 48, oz - 126);
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
			var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
			for (int y = hollow.y0; y < hollow.y0 + hollow.ys; y++) {
				for (int z = hollow.z0; z < hollow.z0 + hollow.zs; z++) {
					for (int x = hollow.x0; x < hollow.x0 + hollow.xs; x++) {
						level.setBlock(new BlockPos(ox + x, oy + y, oz + z), hollow.air(x, y, z) ? air : stone, 2);
					}
				}
			}
			// a chest set in the wall north of the nook, and a block over its head against the walls north and east of it
			level.setBlock(nook.above().north(), net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState()
				.setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.SOUTH), 2);
			level.setBlock(nook.above(3), stone, 2);
		});
		try {
			s.waitForBlock(nook.above().north(), net.minecraft.world.level.block.Blocks.CHEST);
			s.standOn(nook);
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 16), new ItemStack(Items.COBBLESTONE, 64),
				new ItemStack(Items.BAKED_POTATO, 12));
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
			s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			s.command("difficulty hard");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				// on the floor south-east of the nook, as the live three stood 4-6 blocks off when the first bolt hit it
				for (int[] at : new int[][] {{-1124, -122}, {-1121, -124}, {-1125, -120}}) {
					caveMob(s, hollow, ox, oy, oz, EntityTypes.PILLAGER, at, new ItemStack(Items.CROSSBOW));
				}
				flight[0] = watchFlight(s, 1200, deaths);
			});
			net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
			String shield = s.server.computeOnServer(srv -> {
				var off = PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem();
				return off.isEmpty() ? "none" : off.getItem() + " worn " + off.getDamageValue() + "/" + off.getMaxDamage();
			});
			long through = ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count();
			PiAgentClientGameTests.LOG.info("pillager trio close: {} lowest {} health {}; off-hand {}; shots at it {}, {} got through {}; at scene {} {} {}; ended {}", flight[0],
				flight[0].lowest(), s.npcHealth(), shield, ShotsTaken.shots().size(), through, ShotsTaken.shots(), Math.round(at.x - ox), Math.round(at.y - oy), Math.round(at.z - oz),
				s.findEvent(after, "guardian_ended"));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(flight[0].lowest() > 6, "health down to %.1f (now %.1f): %s", flight[0].lowest(), s.npcHealth(), flight[0]);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
				for (int y = hollow.y0; y <= hollow.y0 + hollow.ys + 4; y++) {
					for (int z = hollow.z0 - 1; z <= hollow.z0 + hollow.zs; z++) {
						for (int x = hollow.x0 - 1; x <= hollow.x0 + hollow.xs; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), air, 2);
						}
					}
				}
			});
			s.goToArea();
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/**
	 * As the live NPC died to a pillager patrol (2026-11-25 21:40Z, hard: iron armour, a shield held, an iron sword, a bow,
	 * blocks and food, health 20, its reflex settings flee at health 6, when shot at health 10, a pack of 3 and escape by
	 * pillar): with no room to pillar where they found it and a wall behind it, seven of them 5-8 blocks in front kept up
	 * with it, and some eleven bolts struck it with its shield logged as up while the shooter that loosed was within 10
	 * degrees of the way it faced: each came in a break-out run (2 s behind the shield gained nothing), the shield raised
	 * only for the bolt already in the air, still within its block delay (a quarter of a second) when the bolt landed. Here
	 * it stands in a nook in a wall (walls 3 high behind it and either side, a roof over it), five pillagers with crossbows
	 * 5-8 blocks in front of it on open ground, its blocks spent and a spare shield carried. Its settings decide that it
	 * gets away; what is tested is how: alive after 60 s, never down to its own flee-at-health limit (6), and no bolt strikes
	 * a shield it raised too late to block. The guardian of 5fa3c42 fails it 10 times in 10, all dead in 24-32 s, 7-11 bolts
	 * each on a shield up 1-4 of its 5 ticks. A guardian that keeps the shield up through a break-out run whenever a shot is
	 * due within the shield's block delay (and the round trip), with worn shields no longer swapped back and forth, blocks
	 * five times as many bolts, all but one in time, and lasts 58 s on average, but still died 4 times in 10 once both
	 * shields wore through (five crossbows loose some 100 bolts a minute into the nook), and got away worse from packs in
	 * the open (run12 shield-blocking-report.md). Held only once a run has got it no further (cornered), it still dies 10 in
	 * 10 but lasts 49 s rather than 17, blocks 86 bolts rather than 15, 3 rather than 10 on a late shield. It runs on request only
	 * ({@code -Ponly=pillager-pack-front}) until a guardian passes it.
	 */
	static void pillagerPackFront(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		buildNook(s);
		try {
			s.standOn(s.area.offset(-2, -1, 0));
			// its blocks spent (no walls: it gets away behind the shield or at a run), and a spare shield carried (a worn one is
			// swapped: five crossbows wear one through in under a minute, and what is tested here is whether a raised one blocks)
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 16), new ItemStack(Items.BAKED_POTATO, 12),
				new ItemStack(Items.SHIELD));
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
			s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			s.command("difficulty hard");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				// five of them, as the nearest of the live patrol: 5-8 blocks off within 35 degrees either side of straight ahead
				for (int[] at : new int[][] {{3, -2}, {4, 2}, {5, -3}, {6, 1}, {6, -1}}) {
					pillagerAt(s, s.area.getX() + at[0], GROUND, s.area.getZ() + at[1], false);
				}
				flight[0] = watchFlight(s, 1200, deaths);
			});
			String shield = s.server.computeOnServer(srv -> {
				var off = PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem();
				return off.isEmpty() ? "none" : off.getItem() + " worn " + off.getDamageValue() + "/" + off.getMaxDamage();
			});
			java.util.List<ShotsTaken.Shot> shots = ShotsTaken.shots();
			long through = shots.stream().filter(shot -> !shot.blocked()).count();
			long late = shots.stream().filter(ShotsTaken.Shot::late).count();
			PiAgentClientGameTests.LOG.info("pillager pack front: {} lowest {} health {}; off-hand {}; shots at it {}, {} blocked, {} got through, {} on a shield raised too late to block; ended {}",
				flight[0], flight[0].lowest(), s.npcHealth(), shield, shots.size(), shots.size() - through, through, late, guardianEnds(s, after));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(flight[0].lowest() > 6, "health down to %.1f (now %.1f): %s", flight[0].lowest(), s.npcHealth(), flight[0]);
			Check.that(late == 0, "%d of the %d bolts struck a shield raised too late to block (up less than its block delay)", late, shots.size());
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=minecraft:pillager]");
			// it may have run far off: back here once the reflex has ended, without it walking off to tidy up its walls meanwhile
			s.api.act("{\"type\":\"reflex_policy\",\"cleanUpWhenIdle\":false}");
			for (int i = 0; i < 60 && !s.guardianState().equals("idle"); i++) {
				s.ctx.waitTicks(5);
			}
			s.goToArea();
			s.clearAround(20);
			s.goToArea();
			s.command("kill @e[type=minecraft:item]");
			s.api.act("{\"type\":\"reflex_policy\",\"cleanUpWhenIdle\":true}");
		}
	}

	/**
	 * A nook in a wall at the test area (walls 3 high behind and either side of where it stands, 2 blocks behind the area, a
	 * roof over it: no pillar goes up, no running off behind), open toward the open ground east of it.
	 */
	private static void buildNook(PiAgentClientGameTests.Scenarios s) {
		s.clearAround(20);
		s.fill(net.minecraft.world.level.block.Blocks.STONE, s.area.offset(-5, 0, -3), s.area.offset(-5, 3, 3));
		s.fill(net.minecraft.world.level.block.Blocks.STONE, s.area.offset(-5, 0, -3), s.area.offset(-1, 3, -3));
		s.fill(net.minecraft.world.level.block.Blocks.STONE, s.area.offset(-5, 0, 3), s.area.offset(-1, 3, 3));
		s.fill(net.minecraft.world.level.block.Blocks.STONE, s.area.offset(-5, 3, -3), s.area.offset(-1, 3, 3));
	}

	/**
	 * Two worn shields, one in the off-hand and one carried, both past the point where a worn one is swapped (80% worn),
	 * the carried one a little fresher, and four pillagers with crossbows shooting into its nook ({@link #buildNook}): a
	 * shield is swapped only for one meaningfully fresher, so the two are not swapped back and forth with each bolt (the
	 * shield down and raised again each time, every bolt meanwhile through); the one held is used up and the spare goes in
	 * when it breaks. The guardian of a734179 swapped back and forth every second (run12 shield-blocking-report.md).
	 */
	static void wornShieldsNoFlip(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		buildNook(s);
		try {
			s.standOn(s.area.offset(-2, -1, 0));
			ItemStack held = new ItemStack(Items.SHIELD);
			held.setDamageValue(held.getMaxDamage() - 36);
			held.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("held"));
			ItemStack spare = new ItemStack(Items.SHIELD);
			spare.setDamageValue(spare.getMaxDamage() - 46);
			spare.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("spare"));
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BAKED_POTATO, 12), spare);
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, held.copy());
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
			s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			s.command("difficulty hard");
			int deaths = s.deaths();
			int[] swaps = {0};
			int[] blockedAtSpare = {-1};
			s.atNormalSpeed(() -> {
				for (int[] at : new int[][] {{3, -2}, {4, 2}, {5, -1}, {6, 1}}) {
					pillagerAt(s, s.area.getX() + at[0], GROUND, s.area.getZ() + at[1], false);
				}
				// which shield is in the off-hand, every 5 ticks: one swapped for the other while it is still whole (still carried)
				// counts as a swap; one put in after the other broke does not
				String last = "held";
				for (int t = 0; t < 800 && s.deaths() == deaths; t += 5) {
					String before = last;
					String[] now = s.server.computeOnServer(srv -> {
						var npc = PiAgentClientGameTests.Scenarios.npc(srv);
						ItemStack off = npc.getOffhandItem();
						boolean kept = false;
						for (int i = 0; i < npc.getInventory().getContainerSize(); i++) {
							ItemStack stack = npc.getInventory().getItem(i);
							kept |= stack != off && stack.is(Items.SHIELD) && stack.getHoverName().getString().equals(before);
						}
						return new String[] {off.is(Items.SHIELD) ? off.getHoverName().getString() : "none", String.valueOf(kept)};
					});
					if (!now[0].equals("none") && !now[0].equals(last)) {
						long blocked = ShotsTaken.shots().stream().filter(ShotsTaken.Shot::blocked).count();
						PiAgentClientGameTests.LOG.info("worn shields: {} in the off-hand at {} ticks, {} bolts blocked so far, the {} one {}", now[0], t, blocked, last,
							now[1].equals("true") ? "still carried" : "gone");
						if (now[1].equals("true")) {
							swaps[0]++;
						}
						if (now[0].equals("spare") && blockedAtSpare[0] < 0) {
							blockedAtSpare[0] = (int)blocked;
						}
						last = now[0];
					} else if (now[0].equals("none") && !last.equals("none")) {
						PiAgentClientGameTests.LOG.info("worn shields: the {} one broke at {} ticks", last, t);
						last = "none";
					}
					s.ctx.waitTicks(5);
				}
			});
			long blocked = ShotsTaken.shots().stream().filter(ShotsTaken.Shot::blocked).count();
			PiAgentClientGameTests.LOG.info("worn shields: {} swaps between two whole shields, the spare in after {} blocked bolts, {} blocked in all, health {}", swaps[0],
				blockedAtSpare[0], blocked, s.npcHealth());
			Check.that(blocked >= 6, "only %d bolts blocked: too few to wear the shields down", blocked);
			Check.that(swaps[0] <= 1, "%d swaps between the two worn shields (swapped back and forth)", swaps[0]);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=minecraft:pillager]");
			s.api.act("{\"type\":\"reflex_policy\",\"cleanUpWhenIdle\":false}");
			for (int i = 0; i < 60 && !s.guardianState().equals("idle"); i++) {
				s.ctx.waitTicks(5);
			}
			s.goToArea();
			s.clearAround(20);
			s.goToArea();
			s.command("kill @e[type=minecraft:item]");
			s.api.act("{\"type\":\"reflex_policy\",\"cleanUpWhenIdle\":true}");
		}
	}
	/**
	 * As the live NPC died to pillagers on a wooded hillside (2026-11-24 19:27-19:29Z, hard: iron armour, a shield held, a
	 * stone sword, a bow, 10 arrows, 18 cobblestone and 7 baked potatoes, health 20, its reflex settings flee at health 6,
	 * when shot at health 10, a pack of 3 and escape by pillar): it had gone at a camp of pillagers, killed two, three were
	 * left, and it ran north up a shelf of the hillside with one of them 1-13 blocks off and the others 11-39 blocks off to
	 * either side of it; bolt after bolt hit it with its shield raised toward the nearest (the others 20-75 degrees off the
	 * way it faced), it walled itself in on one side, came out and was shot dead at 60 s. The hillside is that one, block
	 * for block (air or solid, leaves solid too, from its Baritone cache: {@code scenes/pillager-hillside.txt}): a shelf at
	 * y 78-81 between tree-covered rises west and east. It stands at the shelf's north end, 7 blocks from where it died;
	 * pillagers with crossbows south of it with a line to it: one 6 blocks off, and three more 15, 26 and 29 blocks off,
	 * spread 60 degrees round it, their crossbows loaded (as the live ones had loaded when it went at them; a pillager
	 * loads only within 8 blocks, and a loaded one shoots as soon as it sees its target, from however far). Its settings
	 * decide that it gets away (a pillar where it has room, as here); what is tested is how: alive after 60 s, never down
	 * to its own flee-at-health limit (6). The guardian of 4007075 fails it 2 times in 10, 1 dead (run12 far-shooter-report.md: on its
	 * pillar with the four 5-7 blocks round it, bolts get through the raised shield from 95-145 degrees off, it walls one
	 * block, and when the shield breaks it runs off into them); walling in up there from the first shot, or staying to wall
	 * in once hurt, kept it in their range and did worse. It runs on request only ({@code -Ponly=pillager-far-flank}) until a
	 * guardian passes it.
	 */
	static void pillagerFarFlank(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		Scene hill = Scene.load("/scenes/pillager-hillside.txt");
		// the scene's (x, z) where it stands goes to the area; the scene's bottom on the superflat's ground
		int sx = -1048;
		int sz = -125;
		int ox = s.area.getX() - sx;
		int oz = s.area.getZ() - sz;
		int oy = GROUND - hill.y0;
		int feet = hill.ground(sx, sz);
		BlockPos stand = new BlockPos(ox + sx, oy + feet - 1, oz + sz);
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
			var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
			for (int y = hill.y0; y < hill.y0 + hill.ys; y++) {
				for (int z = hill.z0; z < hill.z0 + hill.zs; z++) {
					for (int x = hill.x0; x < hill.x0 + hill.xs; x++) {
						level.setBlock(new BlockPos(ox + x, oy + y, oz + z), hill.air(x, y, z) ? air : stone, 2);
					}
				}
			}
		});
		try {
			s.waitForBlock(stand, net.minecraft.world.level.block.Blocks.STONE);
			s.standOn(stand);
			s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 10), new ItemStack(Items.COBBLESTONE, 18),
				new ItemStack(Items.BAKED_POTATO, 7));
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
			s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			s.command("difficulty hard");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				hillPillager(s, hill, ox, oy, oz, -1048, -119, false);
				hillPillager(s, hill, ox, oy, oz, -1057, -113, true);
				hillPillager(s, hill, ox, oy, oz, -1039, -101, true);
				hillPillager(s, hill, ox, oy, oz, -1052, -96, true);
				flight[0] = watchFlight(s, 1200, deaths);
			});
			net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
			String shield = s.server.computeOnServer(srv -> {
				var off = PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem();
				return off.isEmpty() ? "none" : off.getItem() + " worn " + off.getDamageValue() + "/" + off.getMaxDamage();
			});
			long through = ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count();
			PiAgentClientGameTests.LOG.info("pillager far flank: {} lowest {} health {}; off-hand {}; shots at it {}, {} got through {}; at scene {} {} {}; ended {}", flight[0],
				flight[0].lowest(), s.npcHealth(), shield, ShotsTaken.shots().size(), through, ShotsTaken.shots(), Math.round(at.x - ox), Math.round(at.y - oy), Math.round(at.z - oz),
				guardianEnds(s, after));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(flight[0].lowest() > 6, "health down to %.1f (now %.1f): %s", flight[0].lowest(), s.npcHealth(), flight[0]);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
				for (int y = hill.y0; y <= hill.y0 + hill.ys + 4; y++) {
					for (int z = hill.z0 - 1; z <= hill.z0 + hill.zs; z++) {
						for (int x = hill.x0 - 1; x <= hill.x0 + hill.xs; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), air, 2);
						}
					}
				}
			});
			s.goToArea();
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/**
	 * A pillager with a crossbow on the hillside scene's ground at {@code (x, z)}, after the NPC; {@code loaded}: its crossbow
	 * loaded and its attack ready (one that loaded within 8 blocks of the NPC earlier and fell behind: it shoots as soon as it
	 * sees it, from however far).
	 */
	private static void hillPillager(PiAgentClientGameTests.Scenarios s, Scene hill, int ox, int oy, int oz, int x, int z, boolean loaded) {
		int feet = hill.ground(x, z);
		Check.that(feet != Integer.MIN_VALUE, "no ground in the scene at %d %d", x, z);
		pillagerAt(s, ox + x, oy + feet, oz + z, loaded);
	}

	/** A pillager with a crossbow standing at the block {@code (x, y, z)}, after the NPC; {@code loaded} as for {@link #hillPillager}. */
	private static void pillagerAt(PiAgentClientGameTests.Scenarios s, int x, int y, int z, boolean loaded) {
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var mob = EntityTypes.PILLAGER.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(x + 0.5, y, z + 0.5, 180, 0);
			mob.setPersistenceRequired();
			ItemStack crossbow = new ItemStack(Items.CROSSBOW);
			if (loaded) {
				crossbow.set(net.minecraft.core.component.DataComponents.CHARGED_PROJECTILES,
					net.minecraft.world.item.component.ChargedProjectiles.ofNonEmpty(java.util.List.of(new ItemStack(Items.ARROW))));
			}
			mob.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, crossbow);
			level.addFreshEntity(mob);
			mob.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
			if (loaded) {
				try {
					for (var wrapped : mob.getGoalSelector().getAvailableGoals()) {
						if (wrapped.getGoal() instanceof net.minecraft.world.entity.ai.goal.RangedCrossbowAttackGoal<?> goal) {
							java.lang.reflect.Field state = net.minecraft.world.entity.ai.goal.RangedCrossbowAttackGoal.class.getDeclaredField("crossbowState");
							state.setAccessible(true);
							for (Object value : state.getType().getEnumConstants()) {
								if (((Enum<?>)value).name().equals("READY_TO_ATTACK")) {
									state.set(goal, value);
								}
							}
						}
					}
				} catch (ReflectiveOperationException e) {
					throw new AssertionError("a pillager's crossbow goal", e);
				}
			}
		});
	}

	/**
	 * As the live NPC died to a zombie villager and two zombies at sunrise (2026-11-24 08:39Z, hard), where it was: just
	 * up from its bed in the room it sleeps in by its castle (2 high), its door open onto a stepped passage up south to the
	 * courtyard, block for block (air or solid, from its Baritone cache: {@code scenes/zombie-sunrise.txt}; a door is solid
	 * there). Its kit as then: iron armour (15 points), a shield in the off-hand, an iron sword in hand, a bow and arrows,
	 * cobblestone and food, health 20, its reflex settings flee at health 6, when shot at health 10, a pack of 3 and escape
	 * by pillar. A zombie villager comes at it down the passage from 9 blocks, a baby zombie (one was by where it died) and a
	 * zombie from the courtyard 14-17 blocks off, all alight (the sun keeps those in the open burning). Through iron on hard
	 * each blow takes 2.2, and a burning one's sets it alight. Its settings decide whether it fights or gets away; what is
	 * tested is how: alive after 60 s, never down to its own flee-at-health limit (6). The guardian of 0dc608d ran from the
	 * three with the shield down, the baby zombie at its back the whole way (it keeps up with a sprint), and died.
	 */
	static void zombieTrioSunrise(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		Scene castle = Scene.load("/scenes/zombie-sunrise.txt");
		// the scene's (x, z) where it got up from its bed goes to the area; the scene's bottom on the superflat's ground
		int ox = s.area.getX() + 1207;
		int oz = s.area.getZ() + 123;
		int oy = GROUND - castle.y0;
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
			var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
			for (int y = castle.y0; y < castle.y0 + castle.ys; y++) {
				for (int z = castle.z0; z < castle.z0 + castle.zs; z++) {
					for (int x = castle.x0; x < castle.x0 + castle.xs; x++) {
						level.setBlock(new BlockPos(ox + x, oy + y, oz + z), castle.air(x, y, z) ? air : stone, 2);
					}
				}
			}
		});
		BlockPos floor = new BlockPos(ox - 1207, oy + 63, oz - 124);
		// the room's doorway is a door (a door is solid in a Baritone cache), left open (live, the zombie villager came in through it
		// within 4 s: breaking a door down takes a zombie much longer)
		BlockPos door = new BlockPos(ox - 1207, oy + 64, oz - 121);
		s.server.runOnServer(srv -> {
			var lower = net.minecraft.world.level.block.Blocks.OAK_DOOR.defaultBlockState()
				.setValue(net.minecraft.world.level.block.DoorBlock.FACING, net.minecraft.core.Direction.NORTH)
				.setValue(net.minecraft.world.level.block.DoorBlock.OPEN, true);
			srv.overworld().setBlock(door, lower, 18);
			srv.overworld().setBlock(door.above(), lower.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
				net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), 18);
		});
		try {
			s.waitForBlock(floor, net.minecraft.world.level.block.Blocks.STONE);
			s.standOn(floor);
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 16), new ItemStack(Items.COBBLESTONE, 64),
				new ItemStack(Items.BAKED_POTATO, 12));
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
			s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			s.command("difficulty hard");
			// sunrise: the sun keeps those in the open burning
			s.command("time set 0");
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			float[] lowest = {20};
			int[] blows = {0};
			int[] landed = {0};
			int[] ignitions = {0};
			java.util.Set<String> states = new java.util.LinkedHashSet<>();
			s.atNormalSpeed(() -> {
				java.util.List<UUID> mobs = java.util.List.of(sceneMob(s, ox, oy, oz, EntityTypes.ZOMBIE_VILLAGER, -1206, 64, -114, false),
					sceneMob(s, ox, oy, oz, EntityTypes.ZOMBIE, -1203, 65, -109, true),
					sceneMob(s, ox, oy, oz, EntityTypes.ZOMBIE, -1196, 65, -110, false));
				// the blows at it (a new last-hurt-by-mob time, blocked ones too), those that hurt (a drop of more than a burn's 1), the times it was set alight
				int last = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getLastHurtByMobTimestamp());
				float before = 20;
				boolean alight = false;
				for (int t = 0; t < 1200 && s.deaths() == deaths; t += 2) {
					float[] now = s.server.computeOnServer(srv -> {
						var npc = PiAgentClientGameTests.Scenarios.npc(srv);
						return new float[] {npc.getLastHurtByMobTimestamp(), npc.isOnFire() ? 1 : 0, npc.getHealth(), npc.isBlocking() ? 1 : 0};
					});
					if ((int)now[0] != last) {
						blows[0]++;
					}
					if (before - now[2] > 1.5f) {
						landed[0]++;
						PiAgentClientGameTests.LOG.info("zombie trio {}: blow landed {} -> {}, blocking {}, {}", t, before, now[2], now[3] > 0, s.guardianState());
					}
					before = now[2];
					last = (int)now[0];
					ignitions[0] += now[1] == 1 && !alight ? 1 : 0;
					alight = now[1] == 1;
					lowest[0] = Math.min(lowest[0], now[2]);
					if (t % 20 == 0) {
						String state = s.guardianState();
						states.add(state);
						long left = s.server.computeOnServer(srv -> mobs.stream().filter(id -> srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.LivingEntity mob
							&& mob.isAlive()).count());
						net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
						String where = s.server.computeOnServer(srv -> mobs.stream().map(id -> srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob mob && mob.isAlive()
							? String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f%s%s%s", mob.getX() - ox, mob.getY() - oy, mob.getZ() - oz, mob.isAggressive() ? " aggressive" : "",
								mob.isOnFire() ? " alight" : "", mob.getNavigation().getPath() == null ? " nopath" : " path to " + mob.getNavigation().getPath().getEndNode().asBlockPos().offset(-ox, -oy, -oz).toShortString()
									+ (mob.getNavigation().getPath().canReach() ? "" : " partial") + (mob.getNavigation().isDone() ? " done" : "") + " target " + (mob.getTarget() != null)) : "dead").toList().toString());
						PiAgentClientGameTests.LOG.info("zombie trio {}: {} health {} blocking {} alight {}, {} mobs left, at scene {} {} {}; mobs {}", t, state, now[2], now[3] > 0, now[1] > 0,
							left, String.format(java.util.Locale.ROOT, "%.1f", at.x - ox), String.format(java.util.Locale.ROOT, "%.1f", at.y - oy),
							String.format(java.util.Locale.ROOT, "%.1f", at.z - oz), where);
						if (left == 0 && now[1] == 0 && state.equals("idle")) {
							break;
						}
					}
					s.ctx.waitTicks(2);
				}
			});
			PiAgentClientGameTests.LOG.info("zombie trio sunrise: lowest {} health {}; blows at it {}, {} hurt, set alight {} times; states {}; ended {}", lowest[0], s.npcHealth(),
				blows[0], landed[0], ignitions[0], states, guardianEnds(s, after));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(lowest[0] > 6, "health down to %.1f (now %.1f), %d of %d blows hurt, set alight %d times", lowest[0], s.npcHealth(), landed[0], blows[0], ignitions[0]);
		} finally {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
				for (int y = castle.y0; y <= castle.y0 + castle.ys + 4; y++) {
					for (int z = castle.z0 - 1; z <= castle.z0 + castle.zs; z++) {
						for (int x = castle.x0 - 1; x <= castle.x0 + castle.xs; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), air, 2);
						}
					}
				}
			});
			s.goToArea();
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/**
	 * As the live NPC died to a pack of zombies by its bed (2026-11-25 09:33-09:34Z, hard): up from its bed at dawn after a
	 * thunderstorm, it was set on by zombies, ran from three at once (its pack limit) with nowhere to pillar under the 2-high
	 * roof, took 8 blows running behind its shield (from ones it did not face, and while the shield came up) and died 7
	 * blocks off in the room north of the bed, 5 zombies killed and 1 left. The place is that one, block for block (air or
	 * solid, from its Baritone cache: {@code scenes/zombie-basement.txt}; the door south of the bed open as in
	 * zombie-trio-sunrise). Its kit as then: iron armour (15 points), a shield in the off-hand, an iron sword, a bow and
	 * arrows, cobblestone and food, health 20, its reflex settings flee at health 6, when shot at health 10, a pack of 3 and
	 * escape by pillar. Five zombies (one with an iron sword: live, one blow took 5.8 through its iron) come at it from
	 * 9-12 blocks off, up the passage from the south and from the courtyard east (the house's one way in is that door; dark,
	 * so none burns). Through iron on hard each plain blow takes 2.2. Its settings decide that it gets away; what is tested
	 * is how: alive after 60 s, never down to its own flee-at-health limit (6). The guardian of 4007075 fails it 3 times in
	 * 10, all 3 dead (run12 melee-hold-report.md): it runs from them into the room beyond, a dead end pitted with holes, and
	 * backs into a corner there with all five round it, the shield up but never a blow back, until the shield wears through.
	 */
	static void zombiePackBasement(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		Scene home = Scene.load("/scenes/zombie-basement.txt");
		// the scene's (x, z) where it got up from its bed goes to the area; the scene's bottom on the superflat's ground
		int ox = s.area.getX() + 1207;
		int oz = s.area.getZ() + 123;
		int oy = GROUND - home.y0;
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
			var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
			for (int y = home.y0; y < home.y0 + home.ys; y++) {
				for (int z = home.z0; z < home.z0 + home.zs; z++) {
					for (int x = home.x0; x < home.x0 + home.xs; x++) {
						level.setBlock(new BlockPos(ox + x, oy + y, oz + z), home.air(x, y, z) ? air : stone, 2);
					}
				}
			}
		});
		BlockPos bed = new BlockPos(ox - 1207, oy + 63, oz - 123);
		BlockPos door = new BlockPos(ox - 1207, oy + 64, oz - 121);
		s.server.runOnServer(srv -> {
			var lower = net.minecraft.world.level.block.Blocks.OAK_DOOR.defaultBlockState()
				.setValue(net.minecraft.world.level.block.DoorBlock.FACING, net.minecraft.core.Direction.NORTH)
				.setValue(net.minecraft.world.level.block.DoorBlock.OPEN, true);
			srv.overworld().setBlock(door, lower, 18);
			srv.overworld().setBlock(door.above(), lower.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
				net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), 18);
		});
		try {
			s.waitForBlock(bed, net.minecraft.world.level.block.Blocks.STONE);
			s.standOn(bed);
			packKit(s);
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			java.util.Set<String> states = new java.util.LinkedHashSet<>();
			float[][] watched = new float[1][];
			s.atNormalSpeed(() -> {
				java.util.List<UUID> mobs = java.util.List.of(packMob(s, ox, oy, oz, -1206, 63, -114, new ItemStack(Items.IRON_SWORD)),
					packMob(s, ox, oy, oz, -1203, 64, -113, null),
					packMob(s, ox, oy, oz, -1199, 66, -118, null),
					packMob(s, ox, oy, oz, -1201, 66, -113, null),
					packMob(s, ox, oy, oz, -1207, 66, -112, null));
				watched[0] = watchPack(s, "zombie pack", mobs, deaths, ox, oy, oz, states);
			});
			float lowest = watched[0][0];
			int landed = (int)watched[0][1];
			PiAgentClientGameTests.LOG.info("zombie pack basement: lowest {} health {}; {} blows hurt; states {}; ended {}", lowest, s.npcHealth(), landed, states,
				guardianEnds(s, after));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(lowest > 6, "health down to %.1f (now %.1f), %d blows hurt", lowest, s.npcHealth(), landed);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
				for (int y = home.y0; y <= home.y0 + home.ys + 4; y++) {
					for (int z = home.z0 - 1; z <= home.z0 + home.zs; z++) {
						for (int x = home.x0 - 1; x <= home.x0 + home.xs; x++) {
							level.setBlock(new BlockPos(ox + x, oy + y, oz + z), air, 2);
						}
					}
				}
			});
			s.goToArea();
			s.command("kill @e[type=minecraft:item]");
		}
	}

	/**
	 * The live NPC's kit and reflex settings in the zombie pack tests, on hard: iron armour (15 points), a shield in the
	 * off-hand, an iron sword in hand, a bow and arrows, cobblestone and food; flee at health 6, when shot at health 10, from
	 * a pack of 3, escape by pillar.
	 */
	private static void packKit(PiAgentClientGameTests.Scenarios s) {
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 16), new ItemStack(Items.COBBLESTONE, 64),
			new ItemStack(Items.BAKED_POTATO, 12));
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
			npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
			npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
			npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
			npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
		});
		s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
		s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
		s.combatNight();
		Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
			"the live NPC's reflex settings");
		s.command("difficulty hard");
	}

	/**
	 * Watches the NPC for 60 s (or until it dies, or the pack is dead and the reflex done) with {@code mobs} after it, every 2
	 * ticks on the server; logs each blow that hurt and, each second, where it and the mobs are relative to {@code ox, oy,
	 * oz}. Returns its lowest health and how many blows hurt.
	 */
	private static float[] watchPack(PiAgentClientGameTests.Scenarios s, String label, java.util.List<UUID> mobs, int deaths, int ox, int oy, int oz,
		java.util.Set<String> states) {
		float lowest = 20;
		int landed = 0;
		float before = 20;
		for (int t = 0; t < 1200 && s.deaths() == deaths; t += 2) {
			float[] now = s.server.computeOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				var off = npc.getOffhandItem();
				return new float[] {npc.getHealth(), npc.isBlocking() ? 1 : 0, off.is(Items.SHIELD) ? off.getMaxDamage() - off.getDamageValue() : -1};
			});
			if (before - now[0] > 1.5f) {
				landed++;
				PiAgentClientGameTests.LOG.info("{} {}: blow landed {} -> {}, blocking {}, shield left {}, {}", label, t, before, now[0], now[1] > 0, (int)now[2], s.guardianState());
			}
			before = now[0];
			lowest = Math.min(lowest, now[0]);
			if (t % 20 == 0) {
				String state = s.guardianState();
				states.add(state);
				long left = s.server.computeOnServer(srv -> mobs.stream().filter(id -> srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.LivingEntity mob
					&& mob.isAlive()).count());
				net.minecraft.world.phys.Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
				String where = s.server.computeOnServer(srv -> mobs.stream().map(id -> srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob mob && mob.isAlive()
					? String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f", mob.getX() - ox, mob.getY() - oy, mob.getZ() - oz) : "dead").toList().toString());
				PiAgentClientGameTests.LOG.info("{} {}: {} health {} blocking {} shield {}, {} mobs left, at scene {} {} {}; mobs {}", label, t, state, now[0], now[1] > 0, (int)now[2],
					left, String.format(java.util.Locale.ROOT, "%.1f", at.x - ox), String.format(java.util.Locale.ROOT, "%.1f", at.y - oy),
					String.format(java.util.Locale.ROOT, "%.1f", at.z - oz), where);
				if (left == 0 && state.equals("idle")) {
					break;
				}
			}
			s.ctx.waitTicks(2);
		}
		return new float[] {lowest, landed};
	}

	/**
	 * Five zombies (one with an iron sword) coming at it along a mine tunnel (3 wide, 2 high, stone all round: no room for a
	 * pillar) from 11-17 blocks down it, as it stands 3 blocks from the tunnel's dead end, by a 1-wide side tunnel 5 long
	 * (a branch dug off it, a dead end too); the live NPC's kit and settings ({@link #packKit}, hard, iron and a shield).
	 * Its settings decide that it gets away; what is tested is how: alive after 60 s, never down to its own flee-at-health
	 * limit (6). The guardian of 4007075 fails it 7 times in 8, all 7 dead (run12 melee-hold-report.md): it runs to the
	 * dead end and they crowd round it there.
	 */
	static void zombiePackTunnel(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(24);
		BlockPos a = s.area;
		try {
			s.fill(net.minecraft.world.level.block.Blocks.STONE, a.offset(-2, -1, -3), a.offset(2, 2, 22));
			s.fill(net.minecraft.world.level.block.Blocks.STONE, a.offset(-7, -1, 2), a.offset(-2, 2, 4));
			s.fill(net.minecraft.world.level.block.Blocks.AIR, a.offset(-1, 0, -2), a.offset(1, 1, 21));
			s.fill(net.minecraft.world.level.block.Blocks.AIR, a.offset(-6, 0, 3), a.offset(-2, 1, 3));
			s.standOn(a.offset(0, -1, 1));
			packKit(s);
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			java.util.Set<String> states = new java.util.LinkedHashSet<>();
			float[][] watched = new float[1][];
			s.atNormalSpeed(() -> {
				java.util.List<UUID> mobs = java.util.List.of(packMob(s, a.getX(), a.getY(), a.getZ(), -1, 0, 12, null),
					packMob(s, a.getX(), a.getY(), a.getZ(), 1, 0, 13, new ItemStack(Items.IRON_SWORD)),
					packMob(s, a.getX(), a.getY(), a.getZ(), -1, 0, 16, null),
					packMob(s, a.getX(), a.getY(), a.getZ(), 0, 0, 15, null),
					packMob(s, a.getX(), a.getY(), a.getZ(), 0, 0, 17, null));
				watched[0] = watchPack(s, "zombie tunnel", mobs, deaths, a.getX(), a.getY(), a.getZ(), states);
			});
			float lowest = watched[0][0];
			int landed = (int)watched[0][1];
			PiAgentClientGameTests.LOG.info("zombie pack tunnel: lowest {} health {}; {} blows hurt; states {}; ended {}", lowest, s.npcHealth(), landed, states,
				guardianEnds(s, after));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(s.findEvent(after, "guardian_started") != null, "the reflex never started");
			Check.that(lowest > 6, "health down to %.1f (now %.1f), %d blows hurt", lowest, s.npcHealth(), landed);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			s.clearAround(24);
			s.goToArea();
		}
	}

	/** An adult zombie after the NPC (holding {@code held}, if any), its feet at {@code (x, y, z)} of the scene placed at {@code ox, oy, oz}. */
	private static UUID packMob(PiAgentClientGameTests.Scenarios s, int ox, int oy, int oz, int x, int y, int z, ItemStack held) {
		return s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			var mob = EntityTypes.ZOMBIE.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(ox + x + 0.5, oy + y, oz + z + 0.5, 0, 0);
			mob.setPersistenceRequired();
			mob.setBaby(false);
			if (held != null) {
				mob.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, held.copy());
			}
			level.addFreshEntity(mob);
			mob.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
			return mob.getUUID();
		});
	}

	/** A zombie (or a baby one) alight, after the NPC, its feet at {@code (x, y, z)} of the scene placed at {@code ox, oy, oz}. */
	private static UUID sceneMob(PiAgentClientGameTests.Scenarios s, int ox, int oy, int oz, net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.monster.zombie.Zombie> type,
		int x, int y, int z, boolean baby) {
		return s.server.computeOnServer(srv -> {
			var level = srv.overworld();
			var mob = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(ox + x + 0.5, oy + y, oz + z + 0.5, 0, 0);
			mob.setPersistenceRequired();
			mob.setBaby(baby);
			level.addFreshEntity(mob);
			mob.igniteForSeconds(8);
			mob.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
			return mob.getUUID();
		});
	}

	/**
	 * Stands it on a one-wide dirt column {@code height} blocks high (a lake 3 deep from 3 blocks east of it on, 26 wide,
	 * with {@code lake}), with {@code kit}, iron armour (15 points) and a shield in the off-hand, at night on hard with the
	 * live NPC's reflex settings (flee at health 6, when shot at health 10, from a pack of 3, by pillar), {@code health} and
	 * {@code food}; then {@code spawn}s mobs after it and watches it for 60 s: it lives, and its health stays above
	 * {@code floor}.
	 */
	private static void underFireOnColumn(PiAgentClientGameTests.Scenarios s, String label, int height, boolean lake, float health, int food, float floor,
		ItemStack[] kit, java.util.function.Supplier<java.util.List<UUID>> spawn) {
		underFireOnColumn(s, label, height, lake, health, food, floor, kit, 1200, spawn, () -> {
		});
	}

	/** The same for {@code watch} ticks, {@code then} run while all of it still stands. */
	private static void underFireOnColumn(PiAgentClientGameTests.Scenarios s, String label, int height, boolean lake, float health, int food, float floor,
		ItemStack[] kit, int watch, java.util.function.Supplier<java.util.List<UUID>> spawn, Runnable then) {
		ShotsTaken.start();
		s.goToArea();
		s.clearAround(20);
		BlockPos lakeFrom = s.area.offset(3, -3, -13);
		BlockPos lakeTo = s.area.offset(30, -1, 13);
		java.util.List<BlockPos> column = new java.util.ArrayList<>();
		for (int y = 0; y < height; y++) {
			column.add(s.area.offset(0, y, 0));
		}
		try {
			if (lake) {
				s.fill(net.minecraft.world.level.block.Blocks.WATER, lakeFrom, lakeTo);
			}
			s.setBlocks(net.minecraft.world.level.block.Blocks.DIRT, column.toArray(BlockPos[]::new));
			s.standOn(s.area.offset(0, height - 1, 0));
			s.giveOnly(kit);
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
				npc.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			});
			s.ctx.waitFor(mc -> mc.player.getOffhandItem().is(Items.SHIELD) && mc.player.getArmorValue() == 15, 100);
			// the first of the kit in hand, picked as the player does (selected on the server alone, the client would not tell it of
			// its next pick)
			s.ctx.runOnClient(mc -> mc.player.getInventory().setSelectedSlot(0));
			s.combatNight();
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"fleeAtHealth\":6,\"fleeWhenShotAtHealth\":10,\"fleeFromPackOf\":3,\"escape\":\"pillar\"}").ok(),
				"the live NPC's reflex settings");
			s.command("difficulty hard");
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setHealth(health);
				npc.getFoodData().setFoodLevel(food);
			});
			s.ctx.waitFor(mc -> mc.player.getHealth() <= health, 100);
			int deaths = s.deaths();
			long after = s.lastEventSeq();
			Flight[] flight = new Flight[1];
			s.atNormalSpeed(() -> {
				java.util.List<UUID> mobs = spawn.get();
				s.server.runOnServer(srv -> {
					var npc = PiAgentClientGameTests.Scenarios.npc(srv);
					for (UUID id : mobs) {
						if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob mob) {
							mob.setTarget(npc);
						}
					}
				});
				flight[0] = watchFlight(s, watch, deaths);
				then.run();
			});
			String top = s.server.computeOnServer(srv -> {
				StringBuilder put = new StringBuilder();
				for (BlockPos pos : BlockPos.betweenClosed(s.area.offset(-1, height - 1, -1), s.area.offset(1, height + 1, 1))) {
					if (!srv.overworld().getBlockState(pos).isAir() && (pos.getX() != s.area.getX() || pos.getZ() != s.area.getZ())) {
						put.append(' ').append(pos.getX() - s.area.getX()).append(',').append(pos.getY() - GROUND).append(',').append(pos.getZ() - s.area.getZ());
					}
				}
				var off = PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem();
				return "blocks beside the top:" + put + "; off-hand " + (off.isEmpty() ? "none" : off.getItem() + " worn " + off.getDamageValue() + "/" + off.getMaxDamage());
			});
			long through = ShotsTaken.shots().stream().filter(shot -> !shot.blocked()).count();
			PiAgentClientGameTests.LOG.info("{}: {} lowest {} health {}; {}; shots at it {}, {} got through {}; ended {}", label, flight[0], flight[0].lowest(), s.npcHealth(), top,
				ShotsTaken.shots().size(), through, ShotsTaken.shots(), s.findEvent(after, "guardian_ended"));
			Check.equal("deaths", s.deaths(), deaths);
			Check.that(flight[0].lowest() > floor, "health down to %.1f (now %.1f): %s", flight[0].lowest(), s.npcHealth(), flight[0]);
		} finally {
			s.command("difficulty normal");
			s.command("kill @e[type=!minecraft:player]");
			if (lake) {
				s.command("fill %d %d %d %d %d %d minecraft:dirt", lakeFrom.getX(), lakeFrom.getY(), lakeFrom.getZ(), lakeTo.getX(), lakeTo.getY() - 1, lakeTo.getZ());
				s.command("fill %d %d %d %d %d %d minecraft:grass_block", lakeFrom.getX(), lakeTo.getY(), lakeFrom.getZ(), lakeTo.getX(), lakeTo.getY(), lakeTo.getZ());
			}
			s.clearAround(20);
		}
	}
	/**
	 * Two pillagers with crossbows, health 8 and food 10 (no healing below 18), a stone sword, a shield and bread: it
	 * gets away (shot at with little health), behind the shield while a bolt can come, and eats between their shots on
	 * the way rather than running on with nothing to heal it: alive after 45 s, with more health than it started with.
	 */
	static void crossbowFlightEats(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BREAD, 8));
		s.combatNight();
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			npc.setHealth(8);
			npc.getFoodData().setFoodLevel(10);
		});
		s.ctx.waitFor(mc -> mc.player.getHealth() <= 8 && mc.player.getFoodData().getFoodLevel() <= 10, 100);
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		Flight[] flight = new Flight[1];
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.PILLAGER, 10, -2, new ItemStack(Items.CROSSBOW));
			s.spawn(EntityTypes.PILLAGER, 11, 2, new ItemStack(Items.CROSSBOW));
			flight[0] = watchFlight(s, 900, deaths);
		});
		JsonObject ended = s.findEvent(after, "guardian_ended");
		PiAgentClientGameTests.LOG.info("flight eats: {} ended {}", flight[0], ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(flight[0].ateInFlight, "never ate while getting away: %s, %s", flight[0], ended);
		Check.that(s.npcHealth() > 8, "health %.1f after 45 s (it started at 8): %s, %s", s.npcHealth(), flight[0], ended);
	}

	/**
	 * Hurt (health 10) and food 10, a stone sword and bread: it kills a zombie, then eats until the food bar is at 18 or
	 * more (health only comes back from there), not just one bread that leaves it at 15 with no healing.
	 */
	static void fightEatsToHeal(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.BREAD, 4));
		s.combatNight();
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			npc.setHealth(10);
			npc.getFoodData().setFoodLevel(10);
		});
		s.ctx.waitFor(mc -> mc.player.getHealth() <= 10 && mc.player.getFoodData().getFoodLevel() <= 10, 100);
		long after = s.lastEventSeq();
		s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
		JsonObject ended = s.waitForGuardianEnd(after, 1200);
		Check.equal("outcome", ended.get("outcome").getAsString(), "won");
		Check.that(ended.get("food").getAsInt() >= 18, "stopped eating at food %d with health %.1f: %s", ended.get("food").getAsInt(), ended.get("health").getAsFloat(), ended);
		Check.that(s.serverCount(Items.BREAD) <= 2, "ate %d bread", 4 - s.serverCount(Items.BREAD));
	}

	/**
	 * Runs a job with the live NPC's eating habit (eatAtFood 17) and drops the food bar to 17 (health full: a hunger
	 * that can wait) once {@code midway} holds: the guardian eats and the same call carries on where it was, one result
	 * that names the meal (live Dobby 2026-11-22..25: 573 calls ended "interrupted: the bot stopped to eat" at food 17).
	 */
	private static Api.Response mealMidway(PiAgentClientGameTests.Scenarios s, java.util.function.BooleanSupplier midway, String format, Object... args) {
		// not peaceful: there the food bar fills up again by itself
		s.command("gamerule spawn_mobs false");
		s.command("difficulty easy");
		try {
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"eatAtFood\":17}").ok(), "reflex_policy eatAtFood 17");
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setHealth(npc.getMaxHealth());
				npc.getFoodData().setFoodLevel(20);
			});
			s.ctx.waitFor(mc -> mc.player.getFoodData().getFoodLevel() == 20, 100);
			CompletableFuture<HttpResponse<String>> job = s.api.actLater(format, args);
			for (int tick = 0; tick < 2000 && !job.isDone() && !midway.getAsBoolean(); tick++) {
				s.ctx.waitTick();
			}
			Check.that(!job.isDone(), "the job ended before it was part way: %s", job.isDone() ? job.join().body() : "");
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getFoodData().setFoodLevel(17));
			Api.Response done = s.api.await(job);
			PiAgentClientGameTests.LOG.info("meal midway: {}", done.json());
			JsonObject started = s.findEvent(after, "guardian_started");
			Check.that(started != null && started.get("kind").getAsString().equals("eat"), "the guardian did not eat: %s", started);
			Check.that(done.ok() && done.message().contains("stopped to eat on the way") && done.data().has("meal"),
				"the job did not carry on after the meal in the same call: %s", done.json());
			Check.that(s.ctx.computeOnClient(mc -> mc.player.getFoodData().getFoodLevel()) > 17, "food still 17 or less");
			return done;
		} finally {
			s.command("difficulty peaceful");
		}
	}

	/** A 40-block walk east, hungry at food 17 after 10: it eats and walks on to the goal in the same call. */
	static void mealMidWalk(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.command("fill %d %d %d %d %d %d minecraft:grass_block", s.area.getX() - 2, GROUND - 1, s.area.getZ() - 3, s.area.getX() + 44, GROUND - 1, s.area.getZ() + 3);
		s.command("fill %d %d %d %d %d %d minecraft:air", s.area.getX() - 2, GROUND, s.area.getZ() - 3, s.area.getX() + 44, GROUND + 4, s.area.getZ() + 3);
		s.giveOnly(new ItemStack(Items.BREAD, 3));
		BlockPos goal = s.area.offset(40, 0, 0);
		double startX = s.area.getX() + 0.5;
		Api.Response walked = mealMidway(s, () -> s.ctx.computeOnClient(mc -> mc.player.getX()) - startX >= 10,
			"{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}", goal.getX(), goal.getY(), goal.getZ());
		Vec3 at = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).position());
		Check.that(at.distanceTo(Vec3.atBottomCenterOf(goal)) < 2, "not at the goal (server): %s; %s", at, walked.json());
		Check.equal("bread eaten", 3 - s.serverCount(Items.BREAD), 1);
	}

	/** Twelve stone to collect, hungry at food 17 after four: it eats and collects the rest, the result counting all twelve. */
	static void mealMidCollect(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		s.giveOnly(new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.BREAD, 3));
		s.fill(Blocks.STONE, s.area.offset(4, 0, -1), s.area.offset(7, 0, 1));
		Api.Response got = mealMidway(s, () -> s.ctx.computeOnClient(mc -> mc.player.getInventory().countItem(Items.COBBLESTONE)) >= 4,
			"{\"type\":\"collect_block\",\"block\":\"minecraft:stone\",\"count\":12,\"radius\":16,\"timeoutMs\":120000}");
		Check.equal("collected in the result", got.data().get("collected").getAsInt(), 12);
		Check.equal("cobblestone carried (server)", s.serverCount(Items.COBBLESTONE), 12);
		Check.equal("stone left standing", (long)s.server.computeOnServer(srv -> BlockPos.betweenClosedStream(s.area.offset(4, 0, -1), s.area.offset(7, 0, 1))
			.filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.STONE)).count()), 0L);
	}

	/** A 2-high wall of 24 cobblestone to build, hungry at food 17 after six are down: it eats and builds the rest. */
	static void mealMidBuild(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		s.giveOnly(new ItemStack(Items.COBBLESTONE, 32), new ItemStack(Items.BREAD, 3));
		List<BlockPos> wall = new ArrayList<>();
		StringBuilder blocks = new StringBuilder();
		for (int dz = -6; dz <= 5; dz++) {
			for (int dy = 0; dy <= 1; dy++) {
				BlockPos pos = s.area.offset(4, dy, dz);
				wall.add(pos);
				blocks.append(blocks.isEmpty() ? "" : ",").append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"cobblestone\"}".formatted(pos.getX(), pos.getY(), pos.getZ()));
			}
		}
		java.util.function.LongSupplier placed = () -> s.server.computeOnServer(srv -> wall.stream().filter(pos -> srv.overworld().getBlockState(pos).is(Blocks.COBBLESTONE)).count());
		Api.Response built = mealMidway(s, () -> placed.getAsLong() >= 6, "{\"type\":\"build\",\"blocks\":[" + blocks + "],\"timeoutMs\":120000}");
		Check.equal("wall blocks placed (server)", placed.getAsLong(), (long)wall.size());
		Check.that(built.message().contains("placed"), "build result: %s", built.json());
	}

	/**
	 * Four blazes and the kit a player takes to the Nether (iron armour, an iron sword, a bow and arrows, a shield carried,
	 * bread), health 10: shot at with that little health it gets away, and blocks the fireballs (and the fire they set)
	 * with the shield on the way: alive after 30 s, never down to 3 health.
	 */
	static void blazePackRetreat(PiAgentClientGameTests.Scenarios s) {
		ShotsTaken.start();
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 32), new ItemStack(Items.BREAD, 8),
			new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.combatNight();
		// no fires on the ground: this is about the fireballs, the fire escape has its own scenarios
		s.command("gamerule mob_griefing false");
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			npc.setHealth(10);
			npc.getFoodData().setFoodLevel(14);
		});
		s.ctx.waitFor(mc -> mc.player.getHealth() <= 10, 100);
		int deaths = s.deaths();
		Flight[] flight = new Flight[1];
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.BLAZE, 10, -2, null);
			s.spawn(EntityTypes.BLAZE, 11, 1, null);
			s.spawn(EntityTypes.BLAZE, 10, 3, null);
			s.spawn(EntityTypes.BLAZE, 12, -1, null);
			flight[0] = watchFlight(s, 600, deaths);
		});
		PiAgentClientGameTests.LOG.info("blaze pack: {} health {}; {} shots reached it ({} blocked)", flight[0], s.npcHealth(), ShotsTaken.shots().size(),
			ShotsTaken.shots().stream().filter(ShotsTaken.Shot::blocked).count());
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(flight[0].lowest > 3, "down to health %.1f: %s", flight[0].lowest, flight[0]);
	}

	/**
	 * Morning, a zombie burning in the sun beside it, and set alight itself (a burning zombie's blow does that): with a
	 * pool of water 4 blocks off, it steps in and the fire on it is out within 2.5 s, then it deals with the zombie
	 * without trading blows with it (each can set it alight again), and lives.
	 */
	static void burningZombieDawn(PiAgentClientGameTests.Scenarios s) {
		burningZombie(s, true);
	}

	/**
	 * Morning, a zombie burning in the sun coming at it, nothing in its hands and no armor (its fists knock the zombie
	 * back but take many blows to kill it), no water about: it is hit as it comes in and kept beyond its arm's reach (its
	 * bare-handed blow sets the body alight), so it is never set alight, at most one blow lands, and the zombie dies.
	 */
	static void burningZombieKeepOff(PiAgentClientGameTests.Scenarios s) {
		burningZombie(s, false);
	}

	private static void burningZombie(PiAgentClientGameTests.Scenarios s, boolean alight) {
		s.goToArea();
		if (alight) {
			s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS),
				new ItemStack(Items.IRON_BOOTS));
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		} else {
			s.giveOnly();
		}
		BlockPos[] water = alight ? new BlockPos[] {s.area.offset(-4, -1, -1), s.area.offset(-4, -1, 0), s.area.offset(-4, -1, 1)} : new BlockPos[0];
		s.setBlocks(net.minecraft.world.level.block.Blocks.WATER, water);
		s.combatNight();
		s.command("time set 1000");
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		int[] firstBurn = {-1};
		int[] burnTicks = {0};
		int[] ignitions = {0};
		int[] zombieHits = {0};
		int[] zombieAlightNear = {0};
		boolean[] zombieAlive = {true};
		try {
			s.atNormalSpeed(() -> {
				UUID zombie = s.spawn(EntityTypes.ZOMBIE, alight ? 2 : 6, 0, null);
				// the sun lights it at random, 1 in 25 a tick (lit after 8 to 34 ticks in 4 runs): 100 ticks unlit is about
				// 1 in 60, as in a full suite run; so it is set alight at once, and the sun keeps it burning
				s.server.runOnServer(srv -> srv.overworld().getEntity(zombie).igniteForSeconds(8));
				s.server.waitFor(srv -> srv.overworld().getEntity(zombie) != null && srv.overworld().getEntity(zombie).isOnFire(), 100);
				if (alight) {
					s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).igniteForSeconds(8));
				}
				boolean was = false;
				int lastHit = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getLastHurtByMobTimestamp());
				for (int t = 0; t < 600 && s.deaths() == deaths; t++) {
					// the NPC's fire, the time of the last blow a mob landed on it and whether that mob is the zombie, the zombie
					// alight within 3 blocks of it
					int[] now = s.server.computeOnServer(srv -> {
						net.minecraft.server.level.ServerPlayer npc = PiAgentClientGameTests.Scenarios.npc(srv);
						net.minecraft.world.entity.Entity mob = srv.overworld().getEntity(zombie);
						return new int[] {npc.isOnFire() ? 1 : 0, npc.getLastHurtByMobTimestamp(),
							npc.getLastHurtByMob() != null && npc.getLastHurtByMob().getUUID().equals(zombie) ? 1 : 0,
							mob != null && mob.isAlive() && mob.isOnFire() && mob.distanceTo(npc) <= 3 ? 1 : 0};
					});
					boolean burning = now[0] == 1;
					if (now[1] != lastHit && now[2] == 1) {
						zombieHits[0]++;
					}
					lastHit = now[1];
					zombieAlightNear[0] += now[3];
					if (burning) {
						burnTicks[0]++;
						ignitions[0] += was ? 0 : 1;
					} else if (was && firstBurn[0] < 0) {
						firstBurn[0] = t;
					}
					was = burning;
					if (t >= 100 && !burning && !s.alive(zombie) && "idle".equals(s.guardianState())) {
						break;
					}
					s.ctx.waitTick();
				}
				zombieAlive[0] = s.alive(zombie);
				PiAgentClientGameTests.LOG.info("burning zombie: first fire out after {} ticks, {} ticks alight in {} burns, hit by the zombie {} times, the zombie alight within 3 blocks {} ticks, zombie alive {}, health {}, ended {}",
					firstBurn[0], burnTicks[0], ignitions[0], zombieHits[0], zombieAlightNear[0], zombieAlive[0], s.npcHealth(), s.findEvent(after, "guardian_ended"));
			});
			Check.equal("deaths", s.deaths(), deaths);
			if (alight) {
				Check.that(firstBurn[0] >= 0 && firstBurn[0] <= 50, "the fire on it burned %d ticks before it went out (%d ticks alight in all)", firstBurn[0], burnTicks[0]);
			}
			// kept off the burning zombie's blows: alight only as often as the test set it, the zombie dealt with
			Check.that(ignitions[0] == (alight ? 1 : 0) && zombieHits[0] <= 1, "set alight %d times (the test did it %d times), hit by the burning zombie %d times",
				ignitions[0], alight ? 1 : 0, zombieHits[0]);
			Check.that(!zombieAlive[0], "the burning zombie is still alive after 30 s");
		} finally {
			s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).clearFire());
			s.setBlocks(net.minecraft.world.level.block.Blocks.GRASS_BLOCK, water);
		}
	}
	/** What the body did over a fight: ate while getting away (food went up), blocked with the shield, lowest health, ticks in water getting away. */
	private record Flight(boolean ateInFlight, boolean blocked, float lowest, String states, int wetTicks, boolean marked) {
	}

	/** Watches the NPC for up to {@code ticks} (or until it dies), every 5 ticks. */
	private static Flight watchFlight(PiAgentClientGameTests.Scenarios s, int ticks, int deaths) {
		return watchFlight(s, ticks, deaths, at -> false);
	}

	/** {@link #watchFlight(PiAgentClientGameTests.Scenarios, int, int)}, noting whether it was ever at a spot {@code mark} accepts while getting away. */
	private static Flight watchFlight(PiAgentClientGameTests.Scenarios s, int ticks, int deaths, java.util.function.Predicate<net.minecraft.world.phys.Vec3> mark) {
		boolean marked = false;
		boolean ate = false;
		boolean blocked = false;
		float lowest = 20;
		int wet = 0;
		int lastFood = s.ctx.computeOnClient(mc -> mc.player.getFoodData().getFoodLevel());
		java.util.Set<String> states = new java.util.LinkedHashSet<>();
		for (int t = 0; t < ticks && s.deaths() == deaths; t += 5) {
			String state = s.guardianState();
			states.add(state);
			boolean away = state.equals("flee") || state.equals("cover");
			marked |= away && mark.test(s.ctx.computeOnClient(mc -> mc.player.position()));
			float[] now = s.ctx.computeOnClient(mc -> new float[] {mc.player.getFoodData().getFoodLevel(), mc.player.getHealth(), mc.player.isBlocking() ? 1 : 0,
				mc.player.isInWater() ? 1 : 0, (float)mc.player.getX(), (float)mc.player.getZ()});
			ate |= away && now[0] > lastFood;
			blocked |= away && now[2] > 0;
			wet += !state.equals("idle") && now[3] > 0 ? 5 : 0;
			lowest = Math.min(lowest, now[1]);
			lastFood = (int)now[0];
			if (t % 20 == 0) {
				PiAgentClientGameTests.LOG.info("flight {}: {} food {} health {} blocking {} water {} at {} {}", t, state, now[0], now[1], now[2] > 0, now[3] > 0,
					Math.round(now[4] - s.area.getX()), Math.round(now[5] - s.area.getZ()));
			}
			s.ctx.waitTicks(5);
		}
		return new Flight(ate, blocked, lowest, String.join(",", states), wet, marked);
	}

	private static net.minecraft.world.entity.Entity findClient(net.minecraft.client.Minecraft mc, UUID uuid) {
		for (net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering()) {
			if (entity.getUUID().equals(uuid)) {
				return entity;
			}
		}
		return null;
	}

	/**
	 * Calm endermen about with their eyes at the NPC's eye height (each stood a block lower, as on the End's uneven
	 * ground: in the field one 15 blocks east at the same eye height was angered while the NPC stood still): looking at a
	 * player in front of one, walking toward another and standing about after must not meet their eyes, which angers them.
	 */
	static void endermenLeftCalm(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD));
		double bx = s.area.getX() + 4.5;
		double bz = s.area.getZ() + 0.5;
		s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", bx, GROUND, bz));
		s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
		// Buddy faces the NPC, away from the endermen (a player's stare angers them too)
		s.server.runOnServer(srv -> {
			var buddy = srv.getPlayerList().getPlayerByName("Buddy");
			buddy.teleportTo(srv.overworld(), bx, GROUND, bz, Set.of(), 90, 0, true);
			buddy.setYHeadRot(90);
		});
		s.combatNight();
		s.command("gamerule mob_griefing false");
		java.util.List<BlockPos> pits = java.util.List.of(s.area.offset(16, -1, 0), s.area.offset(0, -1, -18), s.area.offset(11, -1, -13));
		try {
			s.setBlocks(net.minecraft.world.level.block.Blocks.AIR, pits.toArray(BlockPos[]::new));
			java.util.List<UUID> endermen = new java.util.ArrayList<>();
			for (BlockPos pit : pits) {
				endermen.add(stillEnderman(s, pit));
			}
			s.ctx.waitFor(mc -> mc.level.getEntitiesOfClass(net.minecraft.world.entity.monster.Enderman.class, mc.player.getBoundingBox().inflate(32)).size() == pits.size(), 200);
			long after = s.lastEventSeq();
			Api.Response look = s.api.act("{\"type\":\"look_at\",\"username\":\"Buddy\"}");
			Check.that(look.ok(), "look at Buddy: %s", look.json());
			s.ctx.waitTicks(100);
			Check.that(angered(s, endermen) == null, "looking at Buddy angered an enderman: %s (%s)", angered(s, endermen), look.json());
			Api.Response walk = s.api.act("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"range\":1,\"timeoutMs\":30000}",
				s.area.getX(), GROUND, s.area.getZ() - 7);
			Check.that(walk.ok(), "walk north: %s", walk.json());
			s.ctx.waitTicks(160);
			Check.that(angered(s, endermen) == null, "walking toward one and standing there angered an enderman: %s", angered(s, endermen));
			Check.that(s.findEvent(after, "guardian_started") == null, "the guardian started: %s", s.findEvent(after, "guardian_started"));
		} finally {
			s.command("kill @e[type=minecraft:enderman]");
			s.setBlocks(net.minecraft.world.level.block.Blocks.GRASS_BLOCK, pits.toArray(BlockPos[]::new));
		}
	}

	/** An enderman standing where it is put, its own AI otherwise (it angers, attacks and teleports as any). */
	private static UUID stillEnderman(PiAgentClientGameTests.Scenarios s, BlockPos feet) {
		return s.server.computeOnServer(srv -> {
			var mob = EntityTypes.ENDERMAN.create(srv.overworld(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			mob.snapTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0, 0);
			mob.setPersistenceRequired();
			mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED).setBaseValue(0);
			srv.overworld().addFreshEntity(mob);
			return mob.getUUID();
		});
	}

	/** Where the first enderman going for the NPC is, or null if none is. */
	private static String angered(PiAgentClientGameTests.Scenarios s, java.util.List<UUID> endermen) {
		return s.server.computeOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			for (UUID id : endermen) {
				if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.monster.Enderman enderman && enderman.getTarget() == npc) {
					return "the enderman at " + enderman.blockPosition().toShortString();
				}
			}
			return null;
		});
	}

	/** The End's kit: iron armour worn, an iron sword, a shield, a bow and arrows, bread and cobblestone. */
	private static void endKit(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 32), new ItemStack(Items.BREAD, 8),
			new ItemStack(Items.COBBLESTONE, 64), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS),
			new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.combatNight();
		s.command("gamerule mob_griefing false");
	}

	/**
	 * An enderman {@code dx, dz} from the area angry at the NPC as one provoked is (its anger set on the NPC: it takes
	 * the NPC as its target through its own look-for-player goal, as when stared at).
	 */
	private static UUID angryEnderman(PiAgentClientGameTests.Scenarios s, double dx, double dz) {
		UUID id = s.spawn(EntityTypes.ENDERMAN, dx, dz, null);
		s.server.runOnServer(srv -> {
			if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.monster.Enderman enderman) {
				enderman.setPersistentAngerTarget(net.minecraft.world.entity.EntityReference.of(PiAgentClientGameTests.Scenarios.npc(srv)));
				enderman.startPersistentAngerTimer();
			}
		});
		return id;
	}

	/**
	 * The End's kit against an angry enderman (in the field one took 15 of 20 health in iron armour before it died): the
	 * shield takes its blows, and it is killed with the sword, not shot at (arrows never hit an enderman).
	 */
	static void endermanFight(PiAgentClientGameTests.Scenarios s) {
		endKit(s);
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID[] enderman = new UUID[1];
		float[] lowest = {20};
		s.atNormalSpeed(() -> {
			enderman[0] = angryEnderman(s, 6, 0);
			for (int t = 0; t < 1200 && s.alive(enderman[0]) && s.deaths() == deaths; t += 10) {
				lowest[0] = Math.min(lowest[0], s.npcHealth());
				if (t % 40 == 0) {
					PiAgentClientGameTests.LOG.info("enderman {}: {} health {}; {}", t, s.guardianState(), s.npcHealth(), endermanState(s, enderman[0]));
				}
				s.ctx.waitTicks(10);
			}
		});
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(!s.alive(enderman[0]), "the enderman is still alive after a minute: %s", ended);
		Check.that(ended.stream().noneMatch(end -> end.has("shots")), "shot arrows: %s", ended);
		Check.that(lowest[0] >= 14, "down to health %.1f against one enderman, in iron with a shield: %s", lowest[0], ended);
	}

	/**
	 * Three zombies, no weapon, dirt: up on its pillar, a blow (from a zombie, as a flier's would be) knocks it off while the
	 * zombies are still at it. It does not stand on the ground among them as if still up: it pillars up again where it
	 * landed, and the report says it was knocked off and by what.
	 */
	static void pillarKnockedOff(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 32));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID zombie = s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
		s.spawn(EntityTypes.ZOMBIE, -5, 4, null);
		s.spawn(EntityTypes.ZOMBIE, 0, -6, null);
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround(), 600);
		s.server.runOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			var by = srv.overworld().getEntity(zombie);
			npc.hurtServer(srv.overworld(), srv.overworld().damageSources().mobAttack((net.minecraft.world.entity.LivingEntity)by), 2);
			npc.setDeltaMovement(0.6, 0.3, 0.2);
			npc.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(npc));
		});
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() < GROUND + 0.5, 100);
		boolean upAgain = false;
		for (int t = 0; t < 400 && !upAgain && s.deaths() == deaths; t += 5) {
			s.ctx.waitTicks(5);
			upAgain = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround());
		}
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(upAgain, "not up a pillar again 20 s after it was knocked off: y %.2f, guardian %s", s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY()), s.guardianState());
		for (int waited = 0; waited < 600 && !s.guardianState().equals("idle"); waited += 10) {
			s.ctx.waitTicks(10);
		}
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		Check.that(ended.stream().anyMatch(end -> end.get("summary").getAsString().contains("knocked off its pillar") && end.get("summary").getAsString().contains("by a zombie")),
			"no report says it was knocked off its pillar, and by what: %s", ended);
	}

	/**
	 * A ravager (2.2 tall), no weapon, dirt and bread, health 6: it pillars up out of its reach. Beside the pillar the
	 * ravager jumps at it; a pillar only a block higher than its head is within reach at the top of each jump. For 30 s
	 * up there it is not struck.
	 */
	static void pillarAboveRavager(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 8));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID ravager = s.spawn(EntityTypes.RAVAGER, 12, 0, null);
		s.server.runOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).setHealth(6));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround(), 600);
		float lowest = s.npcHealth();
		float[] was = {lowest};
		int struck = 0;
		for (int t = 0; t < 600 && s.deaths() == deaths; t += 2) {
			s.ctx.waitTicks(2);
			float health = s.npcHealth();
			if (health < was[0]) {
				struck++;
			}
			was[0] = health;
			lowest = Math.min(lowest, health);
		}
		double height = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() - GROUND);
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(s.alive(ravager), "the ravager is gone: nothing tested the pillar");
		Check.that(struck == 0, "struck %d times on its pillar %.1f up beside a ravager (down to %.1f): %s", struck, height, lowest, ended);
	}

	/**
	 * Three zombies right beside it and after it, no weapon, a shield and dirt: it pillars up (with a shield, at once). Their
	 * first blows knock it up into the air as it decides to get away; whether a pillar can go up is seen once it lands, so
	 * it pillars rather than running among them: up its pillar within 10 s, without running first.
	 */
	static void pillarWhenKnockedUp(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.SHIELD), new ItemStack(Items.DIRT, 32));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		boolean[] up = {false};
		boolean[] ran = {false};
		s.atNormalSpeed(() -> {
			UUID[] zombies = {s.spawn(EntityTypes.ZOMBIE, 1.5, 0, null), s.spawn(EntityTypes.ZOMBIE, -1.2, 1.2, null), s.spawn(EntityTypes.ZOMBIE, 0, -1.6, null)};
			s.server.runOnServer(srv -> {
				for (UUID id : zombies) {
					if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob zombie) {
						zombie.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
					}
				}
			});
			for (int t = 0; t < 200 && !up[0] && s.deaths() == deaths; t += 2) {
				s.ctx.waitTicks(2);
				ran[0] |= s.guardianState().equals("flee");
				up[0] = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround());
			}
		});
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		PiAgentClientGameTests.LOG.info("pillar when knocked up: up {}, ran {}; {}", up[0], ran[0], ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(!ran[0], "ran among the zombies instead of pillaring up (guardian %s): %s", s.guardianState(), ended);
		Check.that(up[0], "not up its pillar 10 s after the zombies came (guardian %s): %s", s.guardianState(), ended);
	}

	/**
	 * Three spiders at night, no weapon, dirt and bread: it gets away from them. Spiders climb walls, a pillar's sides
	 * too, so up a pillar they still get at it; it digs in instead. From 10 s on, for 30 s, it is not struck, and it lives.
	 */
	static void spiderPackShelter(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 8));
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		int[] struck = {0};
		float[] lowest = {20};
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.SPIDER, 6, 0, null);
			s.spawn(EntityTypes.SPIDER, -5, 4, null);
			s.spawn(EntityTypes.SPIDER, 0, -6, null);
			float was = s.npcHealth();
			for (int t = 0; t < 800 && s.deaths() == deaths; t += 2) {
				s.ctx.waitTicks(2);
				float health = s.npcHealth();
				if (t >= 200 && health < was) {
					struck[0]++;
					PiAgentClientGameTests.LOG.info("spiders: struck {} -> {} at {}: {} y {}", was, health, t, s.guardianState(),
						s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() - GROUND));
				}
				was = health;
				lowest[0] = Math.min(lowest[0], health);
			}
		});
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		PiAgentClientGameTests.LOG.info("spider pack: struck {}, lowest {}; {}", struck[0], lowest[0], ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(struck[0] == 0, "struck %d times from 10 s on by spiders (down to %.1f): %s", struck[0], lowest[0], ended);
	}

	/**
	 * Three zombies, no weapon, iron armour and dirt: up on its pillar, a dragon's fireball leaves its cloud of instant
	 * damage on the top of the pillar (where the bench's NPC died, pillaring and re-pillaring in it). It gets out of the
	 * cloud within 3 s (off the pillar if need be), stays out, lives through the zombies, and the report says it.
	 */
	static void pillarInHarmfulCloud(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 32), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS),
			new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		s.atNormalSpeed(() -> {
			s.spawn(EntityTypes.ZOMBIE, 6, 0, null);
			s.spawn(EntityTypes.ZOMBIE, -5, 4, null);
			s.spawn(EntityTypes.ZOMBIE, 0, -6, null);
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround(), 600);
			UUID cloud = Hazards.breathCloud(s);
			Hazards.watchCloud(s, cloud, after, 400, 15);
		});
		Check.equal("deaths", s.deaths(), deaths);
	}

	/**
	 * Three zombies, no weapon, iron armour, dirt, and a phantom overhead: up on its pillar, a blow from the phantom knocks
	 * it off. A pillar keeps off what walks, not what flies: with the escape left to it ("either") it does not pillar up
	 * again into the same flier but runs, and the report says it was knocked off by the phantom and ran instead.
	 */
	static void pillarKnockedOffByFlier(PiAgentClientGameTests.Scenarios s) {
		pillarKnockedOffByFlier(s, false);
	}

	/**
	 * As {@link #pillarKnockedOffByFlier}, the phantom's blow throwing it higher, and one of the zombies at the foot strikes
	 * it as it comes down, before it lands: the knock-off is still the phantom's (the blow it left the pillar by), not the
	 * zombie's (what hurt it last), and it runs.
	 */
	static void pillarKnockedOffByFlierStruckLanding(PiAgentClientGameTests.Scenarios s) {
		pillarKnockedOffByFlier(s, true);
	}

	private static void pillarKnockedOffByFlier(PiAgentClientGameTests.Scenarios s, boolean struckLanding) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.DIRT, 32), new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.IRON_LEGGINGS),
			new ItemStack(Items.IRON_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.IRON_BOOTS), 400);
		s.combatNight();
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		UUID[] zombies = {s.spawn(EntityTypes.ZOMBIE, 6, 0, null), s.spawn(EntityTypes.ZOMBIE, -5, 4, null), s.spawn(EntityTypes.ZOMBIE, 0, -6, null)};
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround(), 600);
		// the zombies at the foot of the pillar stand still from the phantom's blow until the NPC has landed and chosen what to
		// do: one striking it as it lands would be what hurt it last, and the knock-off theirs
		freeze(s, zombies, true);
		UUID phantom = s.spawn(EntityTypes.PHANTOM, 2, 2, null);
		s.server.runOnServer(srv -> {
			var by = srv.overworld().getEntity(phantom);
			by.teleportTo(by.getX(), GROUND + 7, by.getZ());
		});
		s.ctx.waitTicks(10);
		boolean[] struckInAir = {false};
		Runnable knock = () -> {
			long blowAt = s.server.computeOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				var by = srv.overworld().getEntity(phantom);
				npc.hurtServer(srv.overworld(), srv.overworld().damageSources().mobAttack((net.minecraft.world.entity.LivingEntity)by), 2);
				npc.setDeltaMovement(0.6, struckLanding ? 0.6 : 0.3, 0.2);
				npc.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(npc));
				return srv.overworld().getGameTime();
			});
			if (struckLanding) {
				// past the half second a blow keeps off a weaker one, coming down to the zombies: a zombie's blow, before it lands
				s.server.waitFor(srv -> srv.overworld().getGameTime() >= blowAt + 12 && PiAgentClientGameTests.Scenarios.npc(srv).getY() < GROUND + 2.5, 100);
				struckInAir[0] = s.server.computeOnServer(srv -> {
					var npc = PiAgentClientGameTests.Scenarios.npc(srv);
					if (npc.onGround() || !(srv.overworld().getEntity(zombies[0]) instanceof net.minecraft.world.entity.LivingEntity zombie)) {
						return false;
					}
					npc.hurtServer(srv.overworld(), srv.overworld().damageSources().mobAttack(zombie), 3);
					return true;
				});
			}
			s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() < GROUND + 0.5 && PiAgentClientGameTests.Scenarios.npc(srv).onGround(), 100);
		};
		if (struckLanding) {
			// in real time: the blow before it lands is timed in ticks
			s.atNormalSpeed(knock);
		} else {
			knock.run();
		}
		double landedY = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
		Check.that(struckInAir[0] || !struckLanding, "landed before the zombie's blow (y %.2f)", landedY);
		boolean ran = false;
		for (int t = 0; t < 40 && !ran; t += 5) {
			s.ctx.waitTicks(5);
			ran = s.guardianState().equals("flee");
		}
		freeze(s, zombies, false);
		boolean upAgain = false;
		for (int t = 0; t < 300 && !upAgain && s.deaths() == deaths; t += 5) {
			s.ctx.waitTicks(5);
			ran |= s.guardianState().equals("flee");
			upAgain = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY() >= GROUND + 2.9 && PiAgentClientGameTests.Scenarios.npc(srv).onGround());
		}
		s.command("kill @e[type=minecraft:phantom]");
		for (int waited = 0; waited < 600 && !s.guardianState().equals("idle"); waited += 10) {
			s.ctx.waitTicks(10);
		}
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(!upAgain, "pillared up again into the phantom that knocked it off: %s", ended);
		Check.that(ran, "did not run after the phantom knocked it off its pillar: %s", ended);
		Check.that(ended.stream().anyMatch(end -> end.get("summary").getAsString().contains("knocked off its pillar") && end.get("summary").getAsString().contains("by a phantom")
			&& end.get("summary").getAsString().contains("did not pillar up")), "no report says the phantom knocked it off and it ran instead: %s", ended);
	}

	/** For the log: where an enderman is from the NPC, whether it is after it, and how far the NPC's look is from its eyes. */
	private static String endermanState(PiAgentClientGameTests.Scenarios s, UUID id) {
		return s.server.computeOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			if (!(srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.monster.Enderman enderman)) {
				return "gone";
			}
			var to = new net.minecraft.world.phys.Vec3(enderman.getX() - npc.getX(), enderman.getEyeY() - npc.getEyeY(), enderman.getZ() - npc.getZ());
			double off = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, npc.getViewVector(1).dot(to.normalize())))));
			return String.format(java.util.Locale.ROOT, "%.1f away, %.1f up, target %s, aggressive %s, swinging %s, health %.0f, look %.0f deg off its eyes; NPC using %s, blocking %s, yaw %.0f, at %.1f %.1f %.1f",
				enderman.distanceTo(npc), enderman.getY() - npc.getY(), enderman.getTarget() == null ? "none" : enderman.getTarget().getName().getString(),
				enderman.isAggressive(), enderman.isSwinging(), enderman.getHealth(), off, npc.getUseItem().getItem(), npc.isBlocking(), npc.getYHeadRot(), npc.getX(), npc.getY(), npc.getZ());
		});
	}

	/**
	 * A zombie with an iron spear 7 blocks off, against a player in armour worth 12 with a stone sword and a shield (in the
	 * field one killed it so: the fight was called over as the zombie drew back for its next charge, the charge then
	 * struck twice while the reflex stood idle, and the shield never blocked). For a minute: it stays alive, keeps its
	 * health, and is never struck while the reflex thinks the fight over.
	 */
	static void spearZombieShield(PiAgentClientGameTests.Scenarios s) {
		spearFight(s, 7, 20, 8, 1200, false);
	}

	/** As {@link #spearZombieShield}, the zombie 16 blocks off: it comes in at a charge, the spear's hit as hard as it is fast. */
	static void spearZombieCharge(PiAgentClientGameTests.Scenarios s) {
		spearFight(s, 16, 20, 8, 1200, false);
	}

	/**
	 * As {@link #spearZombieShield}, health 6 (at the agent's limit) and too hungry to heal: it gets away, pillaring up as
	 * the zombie charges. A spear reaches further than an arm: up there its thrust from below must not reach it either.
	 */
	static void spearZombiePillar(PiAgentClientGameTests.Scenarios s) {
		spearFight(s, 10, 6, 4, 800, false);
	}

	/**
	 * Two zombified piglins provoked (no zombie: a neutral pack set on it, as by a stray hit in the Nether), one with a
	 * golden spear (one in twenty carries one), one with a golden sword, against the same kit (a pack this hard can take it
	 * low): for 40 s it lives, never struck while the reflex thinks the fight over (up a pillar the spear's thrust from
	 * below reached a 3-high top: struck idle, it died).
	 */
	static void piglinSpearProvoked(PiAgentClientGameTests.Scenarios s) {
		spearFight(s, 8, 20, 0, 800, true);
	}

	private static void spearFight(PiAgentClientGameTests.Scenarios s, double dx, float health, float floor, int ticks, boolean piglins) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.SHIELD), new ItemStack(Items.DIRT, 32), new ItemStack(Items.BREAD, 8),
			new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_LEGGINGS), new ItemStack(Items.LEATHER_BOOTS));
		s.server.waitFor(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).is(Items.LEATHER_BOOTS)
			&& PiAgentClientGameTests.Scenarios.npc(srv).getArmorValue() == 12, 400);
		s.combatNight();
		if (health < 20) {
			s.server.runOnServer(srv -> {
				var npc = PiAgentClientGameTests.Scenarios.npc(srv);
				npc.setHealth(health);
				// no natural healing: it stays at the limit
				npc.getFoodData().setFoodLevel(17);
				npc.getFoodData().setSaturation(0);
			});
			s.ctx.waitFor(mc -> mc.player.getHealth() <= health, 100);
			s.ctx.waitTicks(5);
		}
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		float[] lowest = {health};
		UUID[] zombie = new UUID[1];
		java.util.List<UUID> others = new java.util.ArrayList<>();
		s.atNormalSpeed(() -> {
			if (piglins) {
				zombie[0] = s.spawn(EntityTypes.ZOMBIFIED_PIGLIN, dx, 0, new ItemStack(Items.GOLDEN_SPEAR));
				others.add(s.spawn(EntityTypes.ZOMBIFIED_PIGLIN, dx + 1, 3, new ItemStack(Items.GOLDEN_SWORD)));
				s.server.runOnServer(srv -> {
					for (UUID id : java.util.List.of(zombie[0], others.get(0))) {
						if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.monster.zombie.ZombifiedPiglin piglin) {
							piglin.setPersistentAngerTarget(net.minecraft.world.entity.EntityReference.of(PiAgentClientGameTests.Scenarios.npc(srv)));
							piglin.startPersistentAngerTimer();
							piglin.setTarget(PiAgentClientGameTests.Scenarios.npc(srv));
						}
					}
				});
			} else {
				zombie[0] = s.spawn(EntityTypes.ZOMBIE, dx, 0, new ItemStack(Items.IRON_SPEAR));
			}
			s.server.runOnServer(srv -> {
				// client and server share one JVM here: the spear's default damage type may be bound to the client's registry,
				// which the server cannot send (a real server binds its own)
				if (srv.overworld().getEntity(zombie[0]) instanceof net.minecraft.world.entity.Mob mob) {
					mob.getMainHandItem().set(net.minecraft.core.component.DataComponents.DAMAGE_TYPE,
						srv.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE).getOrThrow(net.minecraft.world.damagesource.DamageTypes.SPEAR));
				}
			});
			float last = s.npcHealth();
			for (int t = 0; t < ticks && s.deaths() == deaths && s.alive(zombie[0]); t += 2) {
				float now = s.npcHealth();
				lowest[0] = Math.min(lowest[0], now);
				if (now < last || t % 40 == 0) {
					PiAgentClientGameTests.LOG.info("spear {} {}: {} health {}; {}", now < last ? "HURT" : "", t, s.guardianState(), now, spearState(s, zombie[0]));
				}
				last = now;
				s.ctx.waitTicks(2);
			}
		});
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		java.util.List<JsonObject> idleHurts = new java.util.ArrayList<>();
		for (var e : s.api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
			JsonObject event = e.getAsJsonObject();
			if (event.get("type").getAsString().equals("hurt")) {
				PiAgentClientGameTests.LOG.info("spear hurt: {}", event);
			}
			if (event.get("type").getAsString().equals("hurt") && !event.get("inFight").getAsBoolean()) {
				idleHurts.add(event);
			}
		}
		PiAgentClientGameTests.LOG.info("spear zombie: lowest {} now {}; {}", lowest[0], s.npcHealth(), ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(idleHurts.isEmpty(), "struck while the reflex thought the fight over: %s; %s", idleHurts, ended);
		Check.that(lowest[0] >= floor, "down to health %.1f against a spear, armour 12 and a shield: %s", lowest[0], ended);
		if (health < 20) {
			double y = s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getY());
			Check.that(y >= GROUND + 2.9 || ended.stream().anyMatch(end -> end.get("summary").getAsString().contains("pillared")), "did not pillar up: y %.1f, %s", y, ended);
		}
	}

	private static String spearState(PiAgentClientGameTests.Scenarios s, UUID id) {
		return s.server.computeOnServer(srv -> {
			var npc = PiAgentClientGameTests.Scenarios.npc(srv);
			if (!(srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.monster.zombie.Zombie zombie)) {
				return "gone";
			}
			return String.format(java.util.Locale.ROOT, "%.1f away, %.1f up, aggressive %s, using %s, speed %.2f, health %.0f; NPC blocking %s, using %s, y %.1f",
				zombie.distanceTo(npc), zombie.getY() - npc.getY(), zombie.isAggressive(), zombie.isUsingItem(), zombie.getDeltaMovement().horizontalDistance() * 20,
				zombie.getHealth(), npc.isBlocking(), npc.getUseItem().getItem(), npc.getY());
		});
	}

	/** Every guardian_ended event after a sequence number. */
	private static java.util.List<JsonObject> guardianEnds(PiAgentClientGameTests.Scenarios s, long after) {
		java.util.List<JsonObject> ends = new java.util.ArrayList<>();
		for (var e : s.api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
			if (e.getAsJsonObject().get("type").getAsString().equals("guardian_ended")) {
				ends.add(e.getAsJsonObject());
			}
		}
		return ends;
	}

	/**
	 * The End's kit against two angry endermen at once, the agent's limits as they come: it goes up on a pillar to fight
	 * them from there, for a minute stays alive with health to spare (8 or more: fought on the ground, 47 runs of 70), and
	 * never shoots at them.
	 */
	static void endermenPackSurvives(PiAgentClientGameTests.Scenarios s) {
		endKit(s);
		int deaths = s.deaths();
		long after = s.lastEventSeq();
		float[] lowest = {20};
		s.atNormalSpeed(() -> {
			java.util.List<UUID> endermen = java.util.List.of(angryEnderman(s, 6, 0), angryEnderman(s, -5, 4));
			float last = s.npcHealth();
			long lastServerTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
			for (int t = 0; t < 1200 && s.deaths() == deaths; t += 2) {
				float health = s.npcHealth();
				lowest[0] = Math.min(lowest[0], health);
				long serverTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
				if (health < last) {
					PiAgentClientGameTests.LOG.info("endermen HURT {} -> {} at client {} server +{} (over 2 client ticks): {}", last, health, t, serverTick - lastServerTick, s.guardianState());
					for (UUID id : endermen) {
						PiAgentClientGameTests.LOG.info("  {}", endermanState(s, id));
					}
				}
				last = health;
				lastServerTick = serverTick;
				if (t % 40 == 0) {
					PiAgentClientGameTests.LOG.info("endermen {}: {} health {}", t, s.guardianState(), health);
					for (UUID id : endermen) {
						PiAgentClientGameTests.LOG.info("  {}", endermanState(s, id));
					}
				}
				s.ctx.waitTicks(2);
			}
		});
		java.util.List<JsonObject> ended = guardianEnds(s, after);
		PiAgentClientGameTests.LOG.info("endermen pack: lowest {} now {}; {}", lowest[0], s.npcHealth(), ended);
		Check.equal("deaths", s.deaths(), deaths);
		Check.that(lowest[0] >= 8, "down to health %.1f against two endermen: %s", lowest[0], ended);
		Check.that(ended.stream().noneMatch(end -> end.has("shots")), "shot arrows: %s", ended);
	}
}
