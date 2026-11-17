package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

/** Using items on mobs and blocks: shearing, breeding, milking, buckets, fire, farming, fishing and trading. */
final class Using {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Using() {
	}

	/** Shears on a sheep (wool), wheat on two cows (breeding), a bucket on a cow (milk). */
	/** A cow in a fenced pen two blocks across: fed from outside the fence, reaching over it as a player does. */
	static void feedOverFence(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.WHEAT, 2));
		BlockPos c = s.area.offset(5, 0, 0);
		s.command("fill %d %d %d %d %d %d minecraft:oak_fence", c.getX() - 2, GROUND, c.getZ() - 2, c.getX() + 2, GROUND, c.getZ() + 2);
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 1, GROUND, c.getZ() - 1, c.getX() + 1, GROUND, c.getZ() + 1);
		s.command("summon minecraft:cow %d %d %d {NoAI:1b,PersistenceRequired:1b}", c.getX(), GROUND, c.getZ());
		List<Integer> cows = waitForClientEntities(s, EntityTypes.COW, 1);
		Api.Response fed = s.api.act("{\"type\":\"interact_entity\",\"entityId\":%d,\"item\":\"wheat\",\"timeoutMs\":30000}", cows.get(0));
		Check.that(fed.ok(), "feed the penned cow over the fence: %s", fed.json());
		s.command("kill @e[type=minecraft:cow]");
		s.command("fill %d %d %d %d %d %d minecraft:air", c.getX() - 2, GROUND, c.getZ() - 2, c.getX() + 2, GROUND, c.getZ() + 2);
	}

	static void animals(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.SHEARS), new ItemStack(Items.WHEAT, 2), new ItemStack(Items.BUCKET));
		s.command("summon minecraft:sheep %d %d %d {NoAI:1b,PersistenceRequired:1b,Color:0b}", s.area.getX() + 4, GROUND, s.area.getZ() + 1);
		int sheep = s.waitForClientEntity("minecraft:sheep");
		Api.Response sheared = s.api.act("{\"type\":\"interact_entity\",\"entityId\":%d,\"item\":\"shears\"}", sheep);
		Check.that(sheared.ok() && sheared.data().get("sheared").getAsBoolean(), "shear the sheep: %s", sheared.json());
		Check.that(s.serverCount(Items.WOOL.pick(net.minecraft.world.item.DyeColor.WHITE)) >= 1, "no wool after shearing: %s", sheared.json());
		Api.Response again = s.api.act("{\"type\":\"interact_entity\",\"entityId\":%d,\"item\":\"shears\"}", sheep);
		Check.that(!again.ok() && again.message().contains("nothing happened"), "shearing a sheared sheep: %s", again.json());

		for (int dz : new int[] {-2, -4}) {
			s.command("summon minecraft:cow %d %d %d {NoAI:1b,PersistenceRequired:1b}", s.area.getX() + 4, GROUND, s.area.getZ() + dz);
		}
		List<Integer> cows = waitForClientEntities(s, EntityTypes.COW, 2);
		for (int cow : cows) {
			Api.Response fed = s.api.act("{\"type\":\"interact_entity\",\"entityId\":%d,\"item\":\"wheat\"}", cow);
			Check.that(fed.ok() && fed.data().getAsJsonObject("used").get("minecraft:wheat").getAsInt() == 1, "feed a cow wheat: %s", fed.json());
		}
		long inLove = s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(Cow.class, new net.minecraft.world.phys.AABB(s.area).inflate(12), Cow::isInLove).size());
		Check.equal("cows in love after the wheat", inLove, 2L);
		Check.equal("wheat left", s.serverCount(Items.WHEAT), 0);

		Api.Response milked = s.api.act("{\"type\":\"interact_entity\",\"entityId\":%d,\"item\":\"bucket\"}", cows.get(0));
		Check.that(milked.ok() && milked.data().getAsJsonObject("gained").has("minecraft:milk_bucket"), "milk a cow: %s", milked.json());
		Check.equal("milk buckets", s.serverCount(Items.MILK_BUCKET), 1);
	}

	/** A bucket fills from water and empties onto a block; flint and steel lights netherrack. */
	static void bucketAndFire(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.BUCKET), new ItemStack(Items.FLINT_AND_STEEL));
		BlockPos water = s.area.offset(3, -1, 0);
		BlockPos rack = s.area.offset(3, -1, 3);
		s.setBlocks(Blocks.WATER, water);
		s.setBlocks(Blocks.NETHERRACK, rack);
		Api.Response filled = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"bucket\"}", water.getX(), water.getY(), water.getZ());
		Check.that(filled.ok(), "fill the bucket: %s", filled.json());
		Check.equal("water buckets", s.serverCount(Items.WATER_BUCKET), 1);
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(water).isAir()), "the water source is still there");

		BlockPos target = s.area.offset(-3, -1, 0);
		Api.Response emptied = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"water_bucket\",\"face\":\"up\"}",
			target.getX(), target.getY(), target.getZ());
		Check.that(emptied.ok(), "empty the water bucket: %s", emptied.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getFluidState(target.above()).isSource()), "no water source on top of %s: %s", target, emptied.json());
		Check.equal("empty buckets", s.serverCount(Items.BUCKET), 1);

		Api.Response lit = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"flint_and_steel\",\"face\":\"up\"}",
			rack.getX(), rack.getY(), rack.getZ());
		Check.that(lit.ok(), "light the netherrack: %s", lit.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(rack.above()).is(Blocks.FIRE)), "no fire on the netherrack: %s", lit.json());
		s.setBlocks(Blocks.AIR, rack.above());
	}

	/**
	 * An empty bucket on a lava and a water source level with the feet, three blocks off, clicked on face up as the model
	 * does: a source is not a full block, so a look at the top of its block passes over it (bench 11-13/14 Nether runs:
	 * 68 "used minecraft:bucket on minecraft:lava/water: nothing happened (fail)").
	 */
	static void bucketFromLevelPool(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.BUCKET, 2));
		BlockPos lava = s.area.offset(3, 0, 0);
		BlockPos water = s.area.offset(0, 0, 3);
		for (BlockPos pool : new BlockPos[] {lava, water}) {
			s.setBlocks(Blocks.STONE, pool.east(), pool.west(), pool.north(), pool.south());
		}
		s.setBlocks(Blocks.LAVA, lava);
		s.setBlocks(Blocks.WATER, water);
		Api.Response scooped = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"bucket\",\"face\":\"up\"}", lava.getX(), lava.getY(), lava.getZ());
		Check.that(scooped.ok(), "scoop the lava level with the feet: %s", scooped.json());
		Check.equal("lava buckets", s.serverCount(Items.LAVA_BUCKET), 1);
		Api.Response filled = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"bucket\",\"face\":\"up\"}", water.getX(), water.getY(), water.getZ());
		Check.that(filled.ok(), "fill from the water level with the feet: %s", filled.json());
		Check.equal("water buckets", s.serverCount(Items.WATER_BUCKET), 1);
		s.giveOnly();
		for (BlockPos pool : new BlockPos[] {lava, water}) {
			s.setBlocks(Blocks.AIR, pool, pool.east(), pool.west(), pool.north(), pool.south());
		}
	}

	/**
	 * An empty bucket on the middle source of a pool 7 across, sunk one into level ground: no block beside it to stand
	 * on and every shore spot more than 4 blocks off, yet from the shore its surface is within arm's reach, as a player
	 * fills there (bench 11-13..15 Nether runs: 28 "could not reach ...: no walkable path" with an empty bucket on a
	 * source). Then a pool 9 across, whose middle is out of reach from every shore: it says so, not "no walkable path".
	 */
	static void bucketFromPoolMiddle(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(11);
		s.giveOnly(new ItemStack(Items.BUCKET, 2));
		try {
			s.fill(Blocks.LAVA, s.area.offset(2, -1, -3), s.area.offset(8, -1, 3));
			BlockPos lava = s.area.offset(5, -1, 0);
			Api.Response scooped = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"bucket\",\"face\":\"up\",\"timeoutMs\":30000}",
				PiAgentClientGameTests.Scenarios.posJson(lava));
			PiAgentClientGameTests.LOG.info("bucket on the middle of the lava pool: {}", scooped.json());
			Check.that(scooped.ok(), "fill from the middle of the lava pool: %s", scooped.json());
			Check.equal("lava buckets", s.serverCount(Items.LAVA_BUCKET), 1);

			s.clearAround(11);
			s.fill(Blocks.WATER, s.area.offset(2, -1, -4), s.area.offset(10, -1, 4));
			BlockPos water = s.area.offset(6, -1, 0);
			Api.Response tooFar = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"bucket\",\"face\":\"up\",\"timeoutMs\":30000}",
				PiAgentClientGameTests.Scenarios.posJson(water));
			PiAgentClientGameTests.LOG.info("bucket on the middle of the wide water pool: {}", tooFar.json());
			Check.that(!tooFar.ok() && tooFar.message().contains("surface") && !tooFar.message().contains("no walkable path"),
				"the middle of the wide pool is out of reach from every shore, and it says so: %s", tooFar.json());
			Check.equal("water buckets", s.serverCount(Items.WATER_BUCKET), 0);
		} finally {
			s.giveOnly();
			s.clearAround(11);
		}
	}

	/** Till grass with a hoe, plant seeds, grow them with bone meal and harvest the wheat. */
	static void farm(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.WOODEN_HOE), new ItemStack(Items.WHEAT_SEEDS, 2), new ItemStack(Items.BONE_MEAL, 16));
		BlockPos soil = s.area.offset(3, -1, 0);
		s.setBlocks(Blocks.WATER, s.area.offset(4, -1, 0));
		Api.Response tilled = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"wooden_hoe\",\"face\":\"up\"}", soil.getX(), soil.getY(), soil.getZ());
		Check.that(tilled.ok(), "till the grass: %s", tilled.json());
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(soil).is(Blocks.FARMLAND)), "no farmland after tilling: %s", tilled.json());

		Api.Response planted = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"wheat_seeds\",\"face\":\"up\"}", soil.getX(), soil.getY(), soil.getZ());
		Check.that(planted.ok(), "plant the seeds: %s", planted.json());
		BlockPos crop = soil.above();
		Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(crop).is(Blocks.WHEAT)), "no wheat planted: %s", planted.json());

		for (int i = 0; i < 8 && !mature(s, crop); i++) {
			Api.Response grown = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"bone_meal\"}", crop.getX(), crop.getY(), crop.getZ());
			Check.that(grown.ok(), "bone meal on the wheat: %s", grown.json());
		}
		Check.that(mature(s, crop), "the wheat did not grow with bone meal");
		Api.Response harvested = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", crop.getX(), crop.getY(), crop.getZ());
		Check.that(harvested.ok(), "harvest the wheat: %s", harvested.json());
		Check.that(s.serverCount(Items.WHEAT) >= 1, "no wheat after harvesting: %s", harvested.json());
	}

	private static boolean mature(PiAgentClientGameTests.Scenarios s, BlockPos crop) {
		return s.server.computeOnServer(srv -> srv.overworld().getBlockState(crop).getBlock() instanceof CropBlock block
			&& block.isMaxAge(srv.overworld().getBlockState(crop)));
	}

	/**
	 * With a shield in the off hand, as the guardian leaves it after a fight: an axe strips a log (activate_block and
	 * use_item aimed at it), a hoe tills dirt, a shovel makes a path of grass (dobby 11-15..17: 22 axe and hoe clicks
	 * "did nothing (pass)" for 30 hours behind a shield). An axe on a copper chest opens it and does not scrape it: the
	 * block's own use comes first, as for any player who does not sneak. The shield stays in the off hand.
	 */
	static void stripAndTillWithShield(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(6);
		s.giveOnly(new ItemStack(Items.STONE_AXE), new ItemStack(Items.WOODEN_HOE), new ItemStack(Items.STONE_SHOVEL), new ItemStack(Items.SHIELD));
		BlockPos log = s.area.offset(3, 0, 0);
		BlockPos log2 = s.area.offset(3, 0, 2);
		BlockPos dirt = s.area.offset(-3, -1, 0);
		BlockPos grass = s.area.offset(0, -1, 3);
		BlockPos chest = s.area.offset(-3, 0, -3);
		try {
			s.setBlocks(Blocks.SPRUCE_LOG, log, log2);
			s.setBlocks(Blocks.DIRT, dirt);
			s.command("setblock %d %d %d minecraft:exposed_copper_chest", chest.getX(), chest.getY(), chest.getZ());
			s.ctx.waitFor(mc -> mc.level.getBlockState(chest).getBlock() != Blocks.AIR, 200);
			Api.Response shield = s.api.act("{\"type\":\"equip_item\",\"item\":\"shield\",\"destination\":\"off-hand\"}");
			Check.that(shield.ok(), "a shield in the off hand: %s", shield.json());

			Api.Response stripped = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"stone_axe\"}", PiAgentClientGameTests.Scenarios.posJson(log));
			PiAgentClientGameTests.LOG.info("axe on a log, shield in the off hand: {}", stripped.json());
			Check.that(stripped.ok() && s.server.computeOnServer(srv -> srv.overworld().getBlockState(log).is(Blocks.STRIPPED_SPRUCE_LOG)),
				"strip the log with a shield in the off hand: %s", stripped.json());
			Api.Response tilled = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"wooden_hoe\",\"face\":\"up\"}", PiAgentClientGameTests.Scenarios.posJson(dirt));
			Check.that(tilled.ok() && s.server.computeOnServer(srv -> srv.overworld().getBlockState(dirt).is(Blocks.FARMLAND)),
				"till the dirt with a shield in the off hand: %s", tilled.json());
			Api.Response path = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"stone_shovel\",\"face\":\"up\"}", PiAgentClientGameTests.Scenarios.posJson(grass));
			Check.that(path.ok() && s.server.computeOnServer(srv -> srv.overworld().getBlockState(grass).is(Blocks.DIRT_PATH)),
				"make a path of the grass with a shield in the off hand: %s", path.json());
			// use_item does not walk: from the middle of the area the log is in arm's reach
			Check.that(s.api.act("{\"type\":\"move_to\",\"position\":%s,\"timeoutMs\":20000}", PiAgentClientGameTests.Scenarios.posJson(s.area)).ok(), "back to the middle");
			Api.Response used = s.api.act("{\"type\":\"use_item\",\"item\":\"stone_axe\",\"lookAt\":{\"x\":%s,\"y\":%s,\"z\":%s}}", log2.getX() + 0.5, log2.getY() + 0.5, log2.getZ() + 0.5);
			PiAgentClientGameTests.LOG.info("use_item axe aimed at a log, shield in the off hand: {}", used.json());
			Check.that(used.ok() && s.server.computeOnServer(srv -> srv.overworld().getBlockState(log2).is(Blocks.STRIPPED_SPRUCE_LOG)),
				"use_item with the axe aimed at a log strips it, shield in the off hand: %s", used.json());

			Api.Response opened = s.api.act("{\"type\":\"activate_block\",\"position\":%s,\"item\":\"stone_axe\"}", PiAgentClientGameTests.Scenarios.posJson(chest));
			Check.that(opened.ok() && opened.message().contains("opened a container screen")
				&& s.server.computeOnServer(srv -> net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(srv.overworld().getBlockState(chest).getBlock()).getPath().equals("exposed_copper_chest")),
				"an axe on a copper chest opens it, unscraped: %s", opened.json());
			Check.that(s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).getOffhandItem().is(Items.SHIELD)), "the shield is no longer in the off hand");
		} finally {
			s.giveOnly();
			s.clearAround(6);
		}
	}

	/** A fishing rod at a pond: cast, wait for a bite, reel in a catch. */
	static void fish(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.FISHING_ROD));
		List<BlockPos> pond = new java.util.ArrayList<>();
		for (int dx = 3; dx <= 8; dx++) {
			for (int dz = -3; dz <= 3; dz++) {
				for (int dy = -3; dy <= -1; dy++) {
					pond.add(s.area.offset(dx, dy, dz));
				}
			}
		}
		s.setBlocks(Blocks.WATER, pond.toArray(BlockPos[]::new));
		Api.Response fished = s.api.act("{\"type\":\"fish\",\"count\":2,\"timeoutMs\":180000}");
		Check.that(fished.ok() && fished.data().get("catches").getAsInt() == 2, "fish twice: %s", fished.json());
		JsonObject gained = fished.data().getAsJsonObject("gained");
		Check.that(!gained.isEmpty(), "caught nothing: %s", fished.json());
		Check.that(s.ctx.computeOnClient(mc -> mc.player.fishing == null), "the bobber is still out");
	}

	/** A farmer selling bread: list the offers, then buy bread twice with emeralds. */
	static void trade(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.EMERALD, 3));
		s.server.runOnServer(srv -> {
			var level = srv.overworld();
			Villager villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			villager.snapTo(s.area.getX() + 4.5, GROUND, s.area.getZ() + 1.5, 0, 0);
			villager.setNoAi(true);
			villager.setPersistenceRequired();
			villager.setVillagerData(villager.getVillagerData().withProfession(srv.registryAccess(), VillagerProfession.FARMER).withLevel(2));
			MerchantOffers offers = new MerchantOffers();
			offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 1), new ItemStack(Items.BREAD, 6), 12, 1, 0.05f));
			offers.add(new MerchantOffer(new ItemCost(Items.WHEAT, 20), new ItemStack(Items.EMERALD), 12, 1, 0.05f));
			villager.setOffers(offers);
			level.addFreshEntity(villager);
		});
		int villager = s.waitForClientEntity("minecraft:villager");
		Api.Response listed = s.api.act("{\"type\":\"trade\",\"entityId\":%d}", villager);
		Check.that(listed.ok() && listed.data().getAsJsonArray("offers").size() == 2, "list the offers: %s", listed.json());
		Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "the trade screen was left open");

		Api.Response bought = s.api.act("{\"type\":\"trade\",\"entityId\":%d,\"want\":\"bread\",\"times\":2}", villager);
		Check.that(bought.ok() && bought.data().get("trades").getAsInt() == 2, "buy bread twice: %s", bought.json());
		Check.equal("bread", s.serverCount(Items.BREAD), 12);
		Check.equal("emeralds left", s.serverCount(Items.EMERALD), 1);

		Api.Response poor = s.api.act("{\"type\":\"trade\",\"entityId\":%d,\"offer\":1}", villager);
		Check.that(!poor.ok() && poor.message().contains("not enough to pay"), "a trade it cannot pay for: %s", poor.json());
		Check.equal("emeralds after the refused trade", s.serverCount(Items.EMERALD), 1);
	}

	/**
	 * Villagers that do not trade say why, and observe shows what a player sees on them (village-bread 2026-11-16: 4
	 * villagers in a row answered "not a trader, or busy"): a child, an unemployed one and a nitwit.
	 */
	static void villagersThatDoNotTrade(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.EMERALD, 3));
		record Case(net.minecraft.resources.ResourceKey<VillagerProfession> profession, boolean baby, String why, String observed) {
		}
		List<Case> cases = List.of(
			new Case(VillagerProfession.FARMER, true, "it is a child, and children do not trade", "\"baby\":true"),
			new Case(VillagerProfession.NONE, false, "it has no profession", "\"profession\":\"none\""),
			new Case(VillagerProfession.NITWIT, false, "it is a nitwit, and nitwits never trade", "\"profession\":\"nitwit\""));
		for (Case c : cases) {
			s.command("kill @e[type=minecraft:villager]");
			s.ctx.waitFor(mc -> mc.level.getEntitiesOfClass(Villager.class, mc.player.getBoundingBox().inflate(32)).isEmpty(), 100);
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				Villager villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
				villager.snapTo(s.area.getX() + 3.5, GROUND, s.area.getZ() + 1.5, 0, 0);
				villager.setNoAi(true);
				villager.setPersistenceRequired();
				villager.setVillagerData(villager.getVillagerData().withProfession(srv.registryAccess(), c.profession()));
				if (c.baby()) {
					villager.setAge(-24000);
				}
				level.addFreshEntity(villager);
			});
			int villager = s.waitForClientEntity("minecraft:villager");
			s.ctx.waitTicks(5);
			Api.Response seen = s.api.post("/observe", "{\"radius\":8,\"maxBlocks\":0,\"maxEntities\":4}");
			String observed = seen.json().toString();
			Check.that(observed.contains(c.observed()), "observe shows %s: %s", c.observed(), observed);
			Api.Response trade = s.api.act("{\"type\":\"trade\",\"entityId\":%d,\"timeoutMs\":20000}", villager);
			Check.that(!trade.ok() && trade.message().contains(c.why()), "trade with %s: %s", c, trade.json());
		}
		s.command("kill @e[type=minecraft:villager]");
	}

	/** A wheat field, half ripe: harvests only the ripe plants and replants them; digging a young one is refused. */
	static void harvest(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
		s.command("gamerule random_tick_speed 0");
		try {
			List<BlockPos> ripe = List.of(s.area.offset(3, 0, -1), s.area.offset(3, 0, 1));
			List<BlockPos> young = List.of(s.area.offset(4, 0, -1), s.area.offset(4, 0, 1));
			s.server.runOnServer(srv -> {
				var level = srv.overworld();
				for (BlockPos pos : List.of(ripe.get(0), ripe.get(1), young.get(0), young.get(1))) {
					level.setBlockAndUpdate(pos.below(), Blocks.FARMLAND.defaultBlockState());
				}
				level.setBlockAndUpdate(s.area.offset(5, -1, 0), Blocks.WATER.defaultBlockState());
				ripe.forEach(pos -> level.setBlockAndUpdate(pos, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7)));
				young.forEach(pos -> level.setBlockAndUpdate(pos, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 2)));
			});
			young.forEach(pos -> s.waitForBlock(pos, Blocks.WHEAT));

			// with the replant habit off, one ripe plant harvested by hand is left unplanted
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"replant\":false}").ok(), "habit off");
			BlockPos unplanted = ripe.get(0);
			Api.Response bare = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", unplanted.getX(), unplanted.getY(), unplanted.getZ());
			Check.that(bare.ok() && !bare.data().has("replanted"), "dug without replanting: %s", bare.json());
			s.ctx.waitTicks(5);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(unplanted).isAir()), "replanted though the habit is off");
			Check.that(s.api.act("{\"type\":\"reflex_policy\",\"replant\":true}").ok(), "habit on");
			s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(unplanted, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7)));
			s.ctx.waitFor(mc -> mc.level.getBlockState(unplanted).is(Blocks.WHEAT) && mc.level.getBlockState(unplanted).getValue(CropBlock.AGE) == 7, 100);
			Api.Response harvested = s.api.act("{\"type\":\"collect_block\",\"block\":\"wheat\",\"count\":10,\"radius\":12,\"timeoutMs\":60000}");
			Check.that(harvested.ok() && harvested.data().get("harvested").getAsInt() == 2 && harvested.data().get("replanted").getAsInt() == 2,
				"harvest the ripe wheat: %s", harvested.json());
			Check.that(s.serverCount(Items.WHEAT) >= 2, "no wheat after harvesting: %s", harvested.json());
			for (BlockPos pos : ripe) {
				int age = s.server.computeOnServer(srv -> srv.overworld().getBlockState(pos).is(Blocks.WHEAT) ? srv.overworld().getBlockState(pos).getValue(CropBlock.AGE) : -1);
				Check.equal("replanted wheat age at " + pos.toShortString(), age, 0);
			}
			for (BlockPos pos : young) {
				int age = s.server.computeOnServer(srv -> srv.overworld().getBlockState(pos).is(Blocks.WHEAT) ? srv.overworld().getBlockState(pos).getValue(CropBlock.AGE) : -1);
				Check.equal("young wheat left alone at " + pos.toShortString(), age, 2);
			}
			// dug by hand when ripe: replanted too
			BlockPos byHand = young.get(1);
			s.server.runOnServer(srv -> srv.overworld().setBlockAndUpdate(byHand, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7)));
			s.ctx.waitFor(mc -> mc.level.getBlockState(byHand).is(Blocks.WHEAT) && mc.level.getBlockState(byHand).getValue(CropBlock.AGE) == 7, 100);
			Api.Response dug = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", byHand.getX(), byHand.getY(), byHand.getZ());
			Check.that(dug.ok() && dug.data().get("replanted").getAsBoolean(), "dig ripe wheat and replant: %s", dug.json());
			s.ctx.waitTicks(5);
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(byHand).is(Blocks.WHEAT)), "not replanted after dig_block");
			// breaking an unripe crop is the agent's call: it goes ahead and says so
			BlockPos unripe = young.get(0);
			Api.Response early = s.api.act("{\"type\":\"dig_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"pickup\":false}", unripe.getX(), unripe.getY(), unripe.getZ());
			Check.that(early.ok() && early.message().contains("still growing"), "digging young wheat: %s", early.json());
		} finally {
			s.command("gamerule random_tick_speed 3");
		}
	}
	/** Ids of client-side entities of a type, nearest first, once there are at least {@code count}. */
	static List<Integer> waitForClientEntities(PiAgentClientGameTests.Scenarios s, EntityType<?> type, int count) {
		s.ctx.waitFor(mc -> mc.level.getEntities((net.minecraft.world.entity.Entity)null, mc.player.getBoundingBox().inflate(32), e -> e.getType() == type).size() >= count, 200);
		return s.ctx.computeOnClient(mc -> mc.level.getEntities((net.minecraft.world.entity.Entity)null, mc.player.getBoundingBox().inflate(32), e -> e.getType() == type).stream()
			.sorted(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(mc.player))).map(net.minecraft.world.entity.Entity::getId).toList());
	}
}
