package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.AgentConfig;
import dev.timstewart.piagent.client.AgentHttpServer;
import dev.timstewart.piagent.client.PiAgentClient;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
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
import net.minecraft.world.entity.EquipmentSlot;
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
	/** The test server's port: -PgametestPort=N (two worktrees can run their game tests side by side). */
	private static final int SERVER_PORT = Integer.getInteger("piagent.gametest.port", 25591);
	/** Players stand on the superflat grass at this y. */
	static final int GROUND = -60;
	static final String NPC = "PiAgentTester";

	interface Body {
		void run(Scenarios s) throws Exception;
	}

	record Scenario(String name, Body body) {
	}

	/**
	 * Focused regressions, scenarios measuring a failure no guardian handles yet, or long measurements:
	 * run only when named with {@code -Ponly}, not in the whole suite.
	 */
	static final Set<String> ON_REQUEST = Set.of("cave-skeletons", "pillager-far-flank", "castle-slice", "pillager-pack-front", "melee-switches-target",
		"melee-oscillating-stall", "delayed-melee-retreat", "delayed-melee-after-ranged");

	static List<Scenario> scenarios() {
		return List.of(
			new Scenario("status", Scenarios::status),
			new Scenario("observe", Scenarios::observe),
			new Scenario("find-block", Scenarios::findBlock),
			new Scenario("find-block-remembers", Gathering::findBlockRemembers),
			new Scenario("seen-on-natural-land", Gathering::seenOnNaturalLand),
			new Scenario("chat-in", Scenarios::chatIn),
			new Scenario("chat-pointing", Scenarios::chatPointing),
			new Scenario("chat-out", Scenarios::chatOut),
			new Scenario("chat-mid-action", Gathering::chatMidAction),
			new Scenario("path-around-wall", Scenarios::pathAroundWall),
			new Scenario("walk-failure-says-where", Scenarios::walkFailureSaysWhere),
			new Scenario("walk-as-near-as-it-gets", Scenarios::walkAsNearAsItGets),
			new Scenario("walk-goal-spot-said", Scenarios::walkGoalSpotSaid),
			new Scenario("walk-names-own-blocks", Scenarios::walkNamesOwnBlocks),
			new Scenario("reach-failure-says-how-far", Scenarios::reachFailureSaysHowFar),
			new Scenario("walk-out-of-leaves", Gathering::walkOutOfLeaves),
			new Scenario("dig-out-when-allowed", Gathering::digOutWhenAllowed),
			new Scenario("dig-behind-wall", Scenarios::digBehindWall),
			new Scenario("dig-far-up", s -> Gathering.digFar(s, true, 40, new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 64))),
			new Scenario("dig-far-down", s -> Gathering.digFar(s, false, 40, new ItemStack(Items.STONE_PICKAXE), new ItemStack(Items.DIRT, 64))),
			new Scenario("dig-picks-up", Gathering::digPicksUp),
			new Scenario("collect-logs", Scenarios::collectLogs),
			new Scenario("collect-ore", Gathering::collectOre),
			new Scenario("fell-oak", Gathering::fellOak),
			new Scenario("fell-oak-low-leaves", Gathering::fellOakLowLeaves),
			new Scenario("hand-breaking", Gathering::handBreaking),
			new Scenario("dig-timeout-says-why", Gathering::digTimeoutSaysWhy),
			new Scenario("dig-liquid", Gathering::digLiquid),
			new Scenario("dig-comes-back", Gathering::digComesBack),
			new Scenario("dig-server-refuses", Gathering::digServerRefuses),
			new Scenario("fell-tall-birch", Gathering::fellTallBirch),
			new Scenario("fell-oak-on-litter", Gathering::fellOakOnLitter),
			new Scenario("fell-tree-on-rise", Gathering::fellTreeOnRise),
			new Scenario("fell-dark-oak", Gathering::fellDarkOak),
			new Scenario("fell-mega-spruce", Gathering::fellMegaSpruce),
			new Scenario("fell-short-mega-spruce", Gathering::fellShortMegaSpruce),
			new Scenario("fell-giant-spruce-one-sapling", Gathering::fellGiantSpruceOneSapling),
			new Scenario("fell-tall-spruce", Gathering::fellTallSpruce),
			new Scenario("fell-hanging-spruce", Gathering::fellHangingSpruce),
			new Scenario("fell-tree-in-two-calls", Gathering::fellTreeInTwoCalls),
			new Scenario("fell-mega-jungle", Gathering::fellMegaJungle),
			new Scenario("fell-jungle-branches", Gathering::fellJungleBranches),
			new Scenario("collect-until", Gathering::collectUntil),
			new Scenario("collect-fetches-drops", Gathering::collectFetchesDrops),
			new Scenario("collect-below-walk-back", Gathering::collectBelowWalkBack),
			new Scenario("collect-ore-worn-pickaxe", Gathering::collectOreWornPickaxe),
			new Scenario("collect-lost-drop-picked-up", Gathering::collectLostDropPickedUp),
			new Scenario("go-to-and-follow-player", Scenarios::goToAndFollowPlayer),
			new Scenario("go-to-last-seen", Gathering::goToLastSeen),
			new Scenario("equip-and-place", Scenarios::equipAndPlace),
			new Scenario("craft", Scenarios::craft),
			new Scenario("craft-by-hand", Gathering::craftByHand),
			new Scenario("chest", Scenarios::chest),
			new Scenario("hurt-report", Scenarios::hurtReport),
			new Scenario("dig-no-fall", Scenarios::digNoFall),
			new Scenario("collect-no-fall", Scenarios::collectNoFall),
			new Scenario("walk-no-fall", Scenarios::walkNoFall),
			new Scenario("drop-and-look", Scenarios::dropAndLook),
			new Scenario("eat", Scenarios::eat),
			new Scenario("attack-and-retreat", Scenarios::attackAndRetreat),
			new Scenario("fight-zombie", Combat::fightZombie),
			new Scenario("fight-creeper", Combat::fightCreeper),
			new Scenario("creeper-with-pickaxe", Combat::creeperWithPickaxe),
			new Scenario("fight-skeleton", Combat::fightSkeleton),
			new Scenario("fight-skeleton-shield", Combat::fightSkeletonShield),
			new Scenario("fight-zombie-loot", Combat::fightZombieLoot),
			new Scenario("zombies-pillar-up", Combat::zombiesPillarUp),
			new Scenario("zombies-run-away", Combat::zombiesRunAway),
			new Scenario("drowned-pack-survives", Combat::drownedPackSurvives),
			new Scenario("reflex-policy", Combat::reflexPolicy),
			new Scenario("trident-drowned", Combat::tridentDrowned),
			new Scenario("low-health-archer-runs", Combat::lowHealthArcherRuns),
			new Scenario("archer-runs-to-cover", Combat::archerRunsToCover),
		new Scenario("unreachable-archer-cover", Combat::unreachableArcherTakesCover),
		new Scenario("unreachable-archer-bow", Combat::unreachableArcherShot),
		new Scenario("creeper-out-of-reach", Combat::creeperOutOfReach),
		new Scenario("ghast-shot-down", Combat::ghastShotDown),
		new Scenario("ghast-cover-under-roof", Combat::ghastCoverUnderRoof),
		new Scenario("shooter-out-of-sight", Combat::shooterOutOfSight),
		new Scenario("attack-shoots-out-of-reach", Combat::attackShootsOutOfReach),
		new Scenario("attack-out-of-reach-no-bow", Combat::attackOutOfReachNoBow),
			new Scenario("fight-interrupts-actions", Combat::fightInterruptsActions),
			new Scenario("neutral-attackers", Combat::neutralAttackers),
			new Scenario("neutral-attackers-default", Combat::neutralAttackersDefault),
			new Scenario("delayed-melee-retreat", Combat::delayedMeleeRetreat),
			new Scenario("delayed-melee-after-ranged", Combat::delayedMeleeAfterRanged),
			new Scenario("melee-returns-to-reach", Combat::meleeReturnsToReach),
			new Scenario("melee-oscillating-stall", Combat::meleeOscillatingStall),
			new Scenario("melee-switches-target", Combat::meleeSwitchesTarget),
			new Scenario("crossbow-pack-retreat", Combat::crossbowPackRetreat),
			new Scenario("crossbow-ambush-walking", Combat::crossbowAmbushWalking),
			new Scenario("crossbow-open-retreat", Combat::crossbowOpenRetreat),
			new Scenario("crossbow-patrol-open", Combat::crossbowPatrolOpen),
			new Scenario("crossbow-in-pond", Combat::crossbowInPond),
			new Scenario("cave-skeletons", Combat::caveSkeletons),
			new Scenario("archer-back-through-door", Combat::archerBackThroughDoor),
			new Scenario("pillar-trident-drowned", Combat::pillarTridentDrowned),
			new Scenario("scaffold-skeletons", Combat::scaffoldSkeletons),
			new Scenario("column-archer-walled", Combat::columnArcherWalled),
			new Scenario("creeper-in-tunnel", Combat::creeperInTunnel),
			new Scenario("far-archers-near-zombies", Combat::farArchersNearZombies),
			new Scenario("boxed-in-with-archers", Combat::boxedInWithArchers),
			new Scenario("pillager-trio-close", Combat::pillagerTrioClose),
			new Scenario("pillager-far-flank", Combat::pillagerFarFlank),
			new Scenario("pillager-pack-front", Combat::pillagerPackFront),
		new Scenario("zombie-trio-sunrise", Combat::zombieTrioSunrise),
		new Scenario("zombie-pack-basement", Combat::zombiePackBasement),
		new Scenario("zombie-pack-tunnel", Combat::zombiePackTunnel),
		new Scenario("worn-shield-swapped", Combat::wornShieldSwapped),
		new Scenario("worn-shields-no-flip", Combat::wornShieldsNoFlip),
			new Scenario("pillar-shield-from-archer", Combat::pillarShieldFromArcher),
			new Scenario("crossbow-flight-eats", Combat::crossbowFlightEats),
			new Scenario("fight-eats-to-heal", Combat::fightEatsToHeal),
			new Scenario("meal-mid-walk", Combat::mealMidWalk),
			new Scenario("meal-mid-collect", Combat::mealMidCollect),
			new Scenario("meal-mid-build", Combat::mealMidBuild),
			new Scenario("blaze-pack-retreat", Combat::blazePackRetreat),
			new Scenario("burning-zombie-dawn", Combat::burningZombieDawn),
			new Scenario("burning-zombie-keep-off", Combat::burningZombieKeepOff),
			new Scenario("wear-armor", Hazards::wearArmor),
			new Scenario("escape-lava", Hazards::escapeLava),
			new Scenario("escape-fire", Hazards::escapeFire),
			new Scenario("douse-bucket", Hazards::douseBucket),
			new Scenario("douse-cauldron", Hazards::douseCauldron),
			new Scenario("douse-powder-snow", Hazards::dousePowderSnow),
			new Scenario("douse-rain-keeps-bucket", Hazards::douseRainKeepsBucket),
			new Scenario("step-off-cactus", Hazards::stepOffCactus),
		new Scenario("escape-lava-onto-strip", Hazards::escapeLavaOntoStrip),
		new Scenario("escape-lava-past-high-shore", Hazards::escapeLavaPastHighShore),
		new Scenario("fight-knocked-into-lava", Hazards::fightKnockedIntoLava),
		new Scenario("escape-lava-moves-clear", Hazards::escapeLavaMovesClear),
			new Scenario("escape-fire-edge", Hazards::escapeFireEdge),
			new Scenario("escape-harmful-cloud", Hazards::escapeHarmfulCloud),
			new Scenario("escape-lingering-cloud", Hazards::escapeLingeringCloud),
			new Scenario("pillar-in-harmful-cloud", Combat::pillarInHarmfulCloud),
			new Scenario("flee-under-harmful-cloud", Hazards::fleeUnderHarmfulCloud),
			new Scenario("escape-lava-to-water", Hazards::escapeLavaToWater),
			new Scenario("escape-lava-to-cauldron", Hazards::escapeLavaToCauldron),
			new Scenario("pour-lava-stands-clear", Hazards::pourLavaStandsClear),
			new Scenario("pour-lava-aim-blocked", Hazards::pourLavaAimBlocked),
			new Scenario("escape-drowning", Hazards::escapeDrowning),
			new Scenario("afloat-far-from-shore", Hazards::afloatFarFromShore),
			new Scenario("fight-on-ledge", Hazards::fightOnLedge),
			new Scenario("defend-player", Combat::defendPlayer),
			new Scenario("endermen-left-calm", Combat::endermenLeftCalm),
			new Scenario("enderman-fight", Combat::endermanFight),
			new Scenario("endermen-pack-survives", Combat::endermenPackSurvives),
			new Scenario("pillar-knocked-off", Combat::pillarKnockedOff),
			new Scenario("pillar-above-ravager", Combat::pillarAboveRavager),
			new Scenario("spear-zombie-shield", Combat::spearZombieShield),
			new Scenario("spear-zombie-charge", Combat::spearZombieCharge),
			new Scenario("spear-zombie-pillar", Combat::spearZombiePillar),
			new Scenario("piglin-spear-provoked", Combat::piglinSpearProvoked),
			new Scenario("spider-pack-shelter", Combat::spiderPackShelter),
			new Scenario("pillar-when-knocked-up", Combat::pillarWhenKnockedUp),
			new Scenario("pillar-knocked-off-by-flier", Combat::pillarKnockedOffByFlier),
			new Scenario("pillar-knocked-off-by-flier-struck-landing", Combat::pillarKnockedOffByFlierStruckLanding),
			new Scenario("find-by-tag", Building::findByTag),
			new Scenario("lookup", Building::lookup),
			new Scenario("animals", Using::animals),
			new Scenario("bucket-and-fire", Using::bucketAndFire),
			new Scenario("bucket-from-level-pool", Using::bucketFromLevelPool),
			new Scenario("bucket-from-pool-middle", Using::bucketFromPoolMiddle),
			new Scenario("farm", Using::farm),
			new Scenario("strip-and-till-with-shield", Using::stripAndTillWithShield),
			new Scenario("fish", Using::fish),
			new Scenario("trade", Using::trade),
			new Scenario("villagers-that-do-not-trade", Using::villagersThatDoNotTrade),
			new Scenario("throw-reports-flight", Launching::throwReportsFlight),
			new Scenario("eye-reports-flight", Launching::eyeReportsFlight),
			new Scenario("frame-ring-lights", Launching::frameRingLights),
			new Scenario("step-in", Launching::stepIn),
			new Scenario("direct-step", DirectActions::step),
			new Scenario("direct-hands", DirectActions::hands),
			new Scenario("craft-eyes", Launching::craftEyes),
			new Scenario("smelt", Building::smelt),
			new Scenario("place-did-not-stay", Building::placeDidNotStay),
			new Scenario("build-hut", Building::buildHut),
			new Scenario("build-floating", Building::buildFloating),
			new Scenario("build-tower", Building::buildTower),
			new Scenario("build-tower-fast-scaffold", Building::buildTowerFastScaffold),
			new Scenario("build-tall-pillar-down", Building::buildTallPillarDown),
			new Scenario("build-oriented", Building::buildOriented),
			new Scenario("build-hut-with-door", Building::buildHutWithDoor),
			new Scenario("build-not-shut-in", Building::buildNotShutIn),
			new Scenario("smelt-places-furnace", Building::smeltPlacesFurnace),
			new Scenario("craft-and-smelt-in-shaft", Building::craftAndSmeltInShaft),
			new Scenario("furnace-contents", Building::furnaceContents),
			new Scenario("smelt-at-spot", Building::smeltAtSpot),
			new Scenario("harvest", Using::harvest),
			new Scenario("pockets-tidy-while-collecting", Pockets::tidiesWhileCollecting),
			new Scenario("pockets-put-away", Pockets::putAwayAtChest),
			new Scenario("pockets-rules-full-stop", Pockets::rulesAndFullStop),
			new Scenario("pockets-craft-makes-room", Pockets::craftMakesRoom),
			new Scenario("activate-lever", Scenarios::activateLever),
			new Scenario("respawn", Scenarios::respawn),
			new Scenario("dimension", Scenarios::dimension),
			new Scenario("survey-and-areas", Tidiness::surveyAndAreas),
			new Scenario("mine-area", Tidiness::mineArea),
			new Scenario("pillar-cleaned-up", Tidiness::pillarCleanedUp),
			new Scenario("pick-up-after-death", Tidiness::pickUpAfterDeath),
			new Scenario("worn-tool-stops", Tidiness::wornToolStops),
			new Scenario("worn-tool-drop-told", Tidiness::wornToolDropTold),
			new Scenario("sword-spared-on-leaves", Tidiness::swordSparedOnLeaves),
			new Scenario("tool-wear-told", Tidiness::toolWearTold),
			new Scenario("ladder-tower-cleared", Tidiness::ladderTowerCleared),
			new Scenario("foothold-beside-ladder", Tidiness::footholdBesideLadder),
			new Scenario("ladder-from-walkway", Tidiness::ladderFromWalkway),
			new Scenario("ladder-holds-still", Tidiness::ladderHoldsStill),
			new Scenario("torch-while-mining", Tidiness::torchWhileMining),
			new Scenario("torch-while-digging-a-way", Tidiness::torchWhileDiggingAWay),
			new Scenario("torch-while-job-digs", Tidiness::torchWhileJobDigs),
			new Scenario("survey-dark-floor", Tidiness::surveyDarkFloor),
			new Scenario("survey-dark-groups", Tidiness::surveyDarkGroups),
			new Scenario("torch-and-bed", Tidiness::torchAndBed),
			new Scenario("sleep-in-bed", Tidiness::sleepInBed),
			new Scenario("spawn-bed-gone", Tidiness::spawnBedGone),
			new Scenario("ledger-and-undo", Mess::ledgerAndUndo),
			new Scenario("review-own-leftovers", Mess::reviewOwnLeftovers),
			new Scenario("clean-up-left-behind", Mess::cleanUpLeftBehind),
			new Scenario("fill-holes-by-building", Mess::fillHoles),
			new Scenario("follow-ground-and-only-empty", Mess::followGroundAndOnlyEmpty),
			new Scenario("exposed-first", Mess::exposedFirst),
			new Scenario("trampled-farmland", Mess::trampledFarmland),
			new Scenario("map-and-views", Mess::mapImage),
			new Scenario("not-loaded-is-unknown", Mess::notLoadedIsUnknown),
			new Scenario("fell-with-logs", Mess::fellWithLogs),
			new Scenario("chosen-blocks", Mess::chosenBlocks),
			new Scenario("dig-in-sight", Mess::digInSight),
			new Scenario("drop-in-shaft", Mess::dropInShaft),
			new Scenario("drop-in-pocket", Mess::dropInPocket),
			new Scenario("drop-on-ledge", Mess::dropOnLedge),
			new Scenario("drop-in-hole", Mess::dropInHole),
			new Scenario("drop-on-low-ledge", Mess::dropOnLowLedge),
			new Scenario("drop-on-leaves", Mess::dropOnLeaves),
			new Scenario("pick-up-interrupted", Combat::pickUpInterrupted),
			new Scenario("collect-says-why", Mess::collectSaysWhy),
			new Scenario("place-says-why", Mess::placeSaysWhy),
			new Scenario("place-steps-aside", Mess::placeStepsAside),
			new Scenario("craft-carried-table", Mess::craftWithCarriedTable),
			new Scenario("feed-over-fence", Using::feedOverFence),
			new Scenario("lead-into-pen", Leading::leadIntoPen),
			new Scenario("lead-two-into-pen", Leading::leadTwoIntoPen),
			new Scenario("lead-breaks", Leading::leadBreaks),
			new Scenario("wide-roof-from-inside", Building::wideRoofFromInside),
			new Scenario("closes-door-behind", Building::closesDoorBehind),
			new Scenario("closes-gate-and-door-behind", Building::closesGateAndDoorBehind),
			new Scenario("uses-barrel-past-doorway", Building::usesBarrelPastDoorway),
			new Scenario("smelts-past-gate", Building::smeltsPastGate),
			new Scenario("walk-near-through-door", Building::walksNearThroughDoor),
			new Scenario("clear-ceiling-from-inside", Building::clearCeilingFromInside),
			new Scenario("storey-on-house", Building::storeyOnHouse),
			new Scenario("roof-off-house", Building::roofOffHouse),
			new Scenario("storey-job-on-house", Building::storeyJobOnHouse),
			new Scenario("storey-job-with-axe", Building::storeyJobWithAxe),
			new Scenario("pick-up-round-the-wall", Building::pickUpRoundTheWall),
			new Scenario("build-off-the-eave", Building::buildOffTheEave),
			new Scenario("build-floor-over-floor", Building::buildFloorOverFloor),
			new Scenario("build-bridged-out", Building::buildBridgedOut),
			new Scenario("build-down-from-rim", Building::buildDownFromRim),
			new Scenario("build-high-floor-between-walls", Building::buildHighFloorBetweenWalls),
			new Scenario("build-high-floor-between-walls-12", Building::buildHighFloorBetweenWalls12),
			new Scenario("build-high-floor-between-walls-14", Building::buildHighFloorBetweenWalls14),
			new Scenario("build-up-from-step", Building::buildUpFromStep),
			new Scenario("build-climbs-elsewhere", Building::buildClimbsElsewhere),
			new Scenario("build-high-on-tower", Building::buildHighOnTower),
			new Scenario("build-pillar-of-last-blocks", Building::buildPillarOfLastBlocks),
			new Scenario("build-walks-round-leaves", Building::buildWalksRoundLeaves),
			new Scenario("build-row-from-high-floor", Building::buildRowFromHighFloor),
			new Scenario("build-climbs-from-low-floor", Building::buildClimbsFromLowFloor),
			new Scenario("build-tower-courses", Building::buildTowerCourses),
			new Scenario("storey-job-keeping-eave", Building::storeyJobKeepingEave),
			new Scenario("roof-rim-from-up-high", Building::roofRimFromUpHigh),
			new Scenario("step-down-into-room", Building::stepDownIntoRoom),
			new Scenario("walk-off-bed", Building::walkOffBed),
			new Scenario("plan-cellar-keep", Planning::cellarWithKeptGround),
			new Scenario("plan-own-build-protected", Planning::ownBuildProtected),
		new Scenario("plan-only-rule", Planning::onlyRule),
			new Scenario("plan-floor-only-air", Planning::floorOnlyAir),
			new Scenario("plan-rim-no-fall", Planning::rimNoFall),
			new Scenario("plan-quarry-no-fall", Planning::quarryNoFall),
			new Scenario("plan-pit-reach", Planning::pitReach),
			new Scenario("plan-ledge-down", Planning::ledgeDown),
			new Scenario("schematic-hut-turned", Schematics::hutTurned),
			new Scenario("schematic-formats-agree", Schematics::formatsAgree),
			new Scenario("plan-both-halves-named", Schematics::bothHalvesNamed),
			new Scenario("schematic-over-protected-area", Schematics::overProtectedArea),
			new Scenario("schematic-progress", Schematics::schematicProgress),
			new Scenario("castle-slice", Schematics::castleSlice),
			new Scenario("climb-out-of-own-shaft", Mess::climbOutOfOwnShaft),
			new Scenario("drowning-in-flooded-cave", Hazards::drowningInFloodedCave),
			new Scenario("drowning-under-ice", Hazards::drowningUnderIce),
			new Scenario("dive-to-lake-bed", Hazards::diveToLakeBed),
			new Scenario("dive-under-ice", Hazards::diveUnderIce),
			new Scenario("dive-under-packed-ice", Hazards::diveUnderPackedIce),
			new Scenario("breath-in-air-gap", Hazards::breathInAirGap),
			new Scenario("flooded-tunnel-digs-up", Hazards::floodedTunnelDigsUp),
			new Scenario("flooded-tunnel-no-way-out", Hazards::floodedTunnelNoWayOut),
			new Scenario("clean-up-over-flooded-shaft", Tidiness::cleanUpOverFloodedShaft),
			new Scenario("ledger-reused-spots", Mess::ledgerReusedSpots),
			new Scenario("ledger-box-edges", Mess::ledgerBoxEdges),
			new Scenario("forget", Tidiness::forget),
			new Scenario("disconnect", Scenarios::disconnect));
	}

	@Override
	public void runTest(ClientGameTestContext ctx) {
		Set<String> only = Arrays.stream(System.getProperty("piagent.gametest.only", "").split(","))
			.map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
		ctx.restoreDefaultGameOptions();
		ctx.runOnClient(mc -> {
			mc.options.pauseOnLostFocus = false;
			// the test window is on the desktop: no sound
			mc.options.getSoundSourceOptionInstance(net.minecraft.sounds.SoundSource.MASTER).set(0.0);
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
		// -Pnatural=true: a normal world of a fixed seed instead of the superflat (for the natural-land scenarios)
		var world = Boolean.getBoolean("piagent.gametest.natural")
			? ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(state -> state.setSeed("8675309")) : ctx.worldBuilder();
		try (TestDedicatedServerContext server = world.createServer(props);
			TestDedicatedServerConnection ignored = server.connect()) {
			ctx.waitFor(mc -> mc.player != null && mc.level != null && mc.player.onGround(), 1200);
			Scenarios s = new Scenarios(ctx, server, new Api(ctx, agent.port(), token), token, serverChat);
			// the whole game faster than real time (the client follows the server's rate through the mod's mixin)
			int tickRate = Integer.getInteger("piagent.gametest.tickRate", 20);
			if (tickRate != 20) {
				s.command("tick rate %d", tickRate);
				ctx.waitFor(mc -> Math.abs(mc.level.tickRateManager().tickrate() - tickRate) < 0.01f, 100);
				LOG.info("running at tick rate {}", tickRate);
			}
			List<Scenario> once = scenarios().stream().filter(sc -> only.isEmpty() ? !ON_REQUEST.contains(sc.name()) : only.contains(sc.name())).toList();
			// -Prepeat=8 runs the selection that many times over (for flaky scenarios)
			List<Scenario> selected = new ArrayList<>();
			for (int round = Math.max(1, Integer.getInteger("piagent.gametest.repeat", 1)); round > 0; round--) {
				selected.addAll(once);
			}
			for (int index = 0; index < selected.size(); index++) {
				Scenario scenario = selected.get(index);
				s.area = new BlockPos(100 * (index + 1), GROUND, 0);
				long start = System.nanoTime();
				String outcome;
				try {
					LOG.info("[{}] starting", scenario.name());
					s.rejoinIfDropped();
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

		/** A player looking at something as they speak: the chat event says where they are and what their eyes point at. */
		static void chatPointing(Scenarios s) {
			s.goToArea();
			BlockPos chest = s.area.offset(5, 0, 4);
			s.setBlocks(Blocks.CHEST, chest);
			BlockPos buddyAt = s.area.offset(1, 0, 4);
			Vec3 buddyEye = new Vec3(buddyAt.getX() + 0.5, GROUND + 1.62, buddyAt.getZ() + 0.5);
			s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", buddyEye.x, GROUND, buddyEye.z));
			s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);

			JsonObject atChest = s.speakLookingAt("Buddy", buddyEye, Vec3.atCenterOf(chest), "put this away", true);
			JsonObject speaker = Check.notNull(atChest.getAsJsonObject("speaker"), "no speaker in %s", atChest);
			Check.that(samePos(speaker, buddyAt), "speaker position: %s", speaker);
			Check.equal("speaker facing", speaker.get("facing").getAsString(), "east");
			JsonObject looking = Check.notNull(speaker.getAsJsonObject("lookingAt"), "no lookingAt: %s", speaker);
			Check.equal("block looked at", looking.get("block").getAsString(), "minecraft:chest");
			Check.that(samePos(looking, chest), "chest position: %s", looking);
			Check.that(Math.abs(looking.get("distance").getAsDouble() - 3.5) < 0.6, "distance to the chest: %s", looking);

			Vec3 npcEye = s.ctx.computeOnClient(mc -> mc.player.getEyePosition());
			JsonObject atNpc = s.speakLookingAt("Buddy", buddyEye, npcEye, "you there", false);
			JsonObject entity = Check.notNull(atNpc.getAsJsonObject("speaker").getAsJsonObject("lookingAtEntity"), "no lookingAtEntity: %s", atNpc);
			Check.equal("entity looked at", entity.get("type").getAsString(), "minecraft:player");
			Check.that(entity.has("you") && entity.get("you").getAsBoolean(), "the NPC should be marked as you: %s", entity);

			s.setBlocks(Blocks.AIR, chest);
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

		/**
		 * A walk to a spot inside a sealed stone box 10 blocks east: there is no walkable way in, and the failure says where
		 * the body stopped, how far it came and how far is left, and what is in the way: how high the wall is and where along
		 * it it is lower (a notch, its end), and a wall 2 high said to be 2 high.
		 */
		static void walkFailureSaysWhere(Scenarios s) {
			s.goToArea();
			s.clearAround(16);
			s.fill(Blocks.STONE, s.area.offset(10, 0, -2), s.area.offset(14, 4, 2));
			s.fill(Blocks.AIR, s.area.offset(11, 0, -1), s.area.offset(13, 3, 1));
			try {
				BlockPos target = s.area.offset(12, 0, 0);
				Api.Response moved = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":40000}", posJson(target));
				LOG.info("walk into the sealed box: {}", moved.json());
				Check.that(!moved.ok(), "walked into a sealed box: %s", moved.json());
				Check.that(moved.message().startsWith("stopped at ") && moved.message().contains("from where it started and ") && moved.message().contains("no walkable path"),
					"the failure does not say where it stopped and why: %s", moved.json());
				JsonObject data = Check.notNull(moved.data(), "no data: %s", moved.json());
				Check.that(data.has("position") && data.has("distanceMoved") && data.has("distanceLeft"), "no position or distances: %s", moved.json());
				Vec3 at = s.ctx.computeOnClient(mc -> mc.player.position());
				double left = at.distanceTo(Vec3.atBottomCenterOf(target));
				Check.that(Math.abs(data.get("distanceLeft").getAsDouble() - left) < 0.5, "distanceLeft %s, really %.1f: %s", data.get("distanceLeft"), left, moved.json());
				Check.that(Math.abs(data.get("distanceMoved").getAsDouble() - at.distanceTo(Vec3.atBottomCenterOf(s.area))) < 0.5, "distanceMoved: %s", moved.json());
				Check.that(data.has("inTheWay") && data.get("inTheWay").getAsString().startsWith("stone in the way at "), "does not say the stone is in the way: %s", moved.json());
				// how high the wall is, and where along it is lower (the box's wall ends 3 blocks to either side)
				Check.that(data.get("inTheWay").getAsString().contains("(5 blocks high; a gap in it 3 blocks to the "), "does not say how high the wall is and where it ends: %s", moved.json());

				// a notch cut 2 high either side of the way in
				s.fill(Blocks.AIR, s.area.offset(10, 2, -1), s.area.offset(10, 4, -1));
				s.fill(Blocks.AIR, s.area.offset(10, 2, 1), s.area.offset(10, 4, 1));
				Api.Response notched = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":40000}", posJson(target));
				LOG.info("walk into the notched box: {}", notched.json());
				Check.that(!notched.ok() && notched.message().contains("(5 blocks high; 2 high 1 block to the "), "does not say where the wall is lower: %s", notched.json());

				// the whole wall 2 high: no jump gets over it
				s.fill(Blocks.AIR, s.area.offset(10, 2, -2), s.area.offset(10, 4, 2));
				Api.Response low = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":1,\"timeoutMs\":40000}", posJson(target));
				LOG.info("walk over the 2-high wall: {}", low.json());
				Check.that(!low.ok() && low.message().contains("stone in the way at ") && low.message().contains("(2 blocks high"), "does not say the wall is 2 high: %s", low.json());
			} finally {
				s.fill(Blocks.AIR, s.area.offset(10, 0, -2), s.area.offset(14, 4, 2));
			}
		}

		/**
		 * A walk to the top of a stone ledge 3 high, 6 blocks east, with no way up on foot (live Dobby 2026-11-22..25: 232 of
		 * 377 walks that found no path ended where they began, most a few blocks short of a spot up a wall or a scaffold): it
		 * walks to the foot of the ledge, as near the goal as walking gets, and the failure says so and that the goal is up.
		 */
		static void walkAsNearAsItGets(Scenarios s) {
			s.goToArea();
			s.clearAround(12);
			s.fill(Blocks.STONE, s.area.offset(5, 0, -1), s.area.offset(7, 2, 1));
			try {
				BlockPos goal = s.area.offset(6, 3, 0);
				Api.Response moved = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"timeoutMs\":30000}", posJson(goal));
				LOG.info("walk up a ledge with no way up: {}", moved.json());
				Check.that(!moved.ok() && moved.message().contains("no walkable path"), "the failure does not say why: %s", moved.json());
				Check.that(moved.message().contains("went as near the goal as walking gets"), "does not say it went as near as it could: %s", moved.json());
				Vec3 at = s.server.computeOnServer(srv -> npc(srv).position());
				Check.that(Math.abs(at.x - (s.area.getX() + 4.5)) < 0.8 && Math.abs(at.z - (s.area.getZ() + 0.5)) < 0.8 && Math.abs(at.y - GROUND) < 0.1,
					"not at the foot of the ledge (server): %s; %s", at, moved.json());
			} finally {
				s.fill(Blocks.AIR, s.area.offset(5, 0, -1), s.area.offset(7, 2, 1));
			}
		}

		/**
		 * Walks to a spot no body can stand in (live Dobby: the floor block given as the spot, a ceiling block over it, air
		 * under it; 122 of 377 walks with no path said nothing about why): the result says what is wrong with the spot itself.
		 */
		static void walkGoalSpotSaid(Scenarios s) {
			s.goToArea();
			s.clearAround(12);
			BlockPos block = s.area.offset(4, 0, -3);
			BlockPos roofed = s.area.offset(4, 0, 0);
			BlockPos pit = s.area.offset(4, 0, 3);
			s.setBlocks(Blocks.STONE, block, roofed.above());
			s.fill(Blocks.AIR, pit.below(3), pit.below());
			try {
				Api.Response solid = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"timeoutMs\":30000}", posJson(block));
				LOG.info("walk into a block: {}", solid.json());
				Check.that(!solid.ok() && solid.message().contains("the goal spot: stone at " + block.getX() + " " + block.getY() + " " + block.getZ() + " fills it (standing on it is "
					+ block.getX() + " " + (block.getY() + 1) + " " + block.getZ() + ")"), "does not say the goal is a solid block: %s", solid.json());
				s.goToArea();
				Api.Response head = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"timeoutMs\":30000}", posJson(roofed));
				LOG.info("walk under a 1-high roof: {}", head.json());
				Check.that(!head.ok() && head.message().contains("the goal spot: stone at head height, at " + roofed.getX() + " " + (roofed.getY() + 1) + " " + roofed.getZ()),
					"does not say there is a block at head height: %s", head.json());
				s.goToArea();
				Api.Response air = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"timeoutMs\":30000}", posJson(pit));
				LOG.info("walk to a spot over a pit: {}", air.json());
				Check.that(!air.ok() && air.message().contains("the goal spot: nothing to stand on (") && air.message().contains("4 blocks under it"),
					"does not say there is nothing to stand on: %s", air.json());
			} finally {
				s.setBlocks(Blocks.AIR, block, roofed.above());
				s.fill(Blocks.DIRT, pit.below(3), pit.below(2));
				s.setBlocks(Blocks.GRASS_BLOCK, pit.below());
			}
		}

		/**
		 * A walk into a ring of cobblestone the bot built itself (live Dobby: of 334 blocks it dug by hand to get through after
		 * a walk with no path, 204 were its own, put there with place_block): the failure says the wall in the way is its own.
		 */
		static void walkNamesOwnBlocks(Scenarios s) {
			s.goToArea();
			s.clearAround(12);
			s.giveOnly(new ItemStack(Items.COBBLESTONE, 32));
			BlockPos inside = s.area.offset(6, 0, 0);
			StringBuilder blocks = new StringBuilder();
			List<BlockPos> ring = new ArrayList<>();
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					if (dx == 0 && dz == 0) {
						continue;
					}
					for (int dy = 0; dy <= 1; dy++) {
						BlockPos pos = inside.offset(dx, dy, dz);
						ring.add(pos);
						blocks.append(blocks.isEmpty() ? "" : ",").append("{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"cobblestone\"}".formatted(pos.getX(), pos.getY(), pos.getZ()));
					}
				}
			}
			try {
				Api.Response built = s.api.act("{\"type\":\"build\",\"blocks\":[" + blocks + "],\"timeoutMs\":120000}");
				Check.that(built.ok(), "build the ring: %s", built.json());
				s.goToArea();
				Api.Response moved = s.api.act("{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"timeoutMs\":30000}", posJson(inside));
				LOG.info("walk into its own ring: {}", moved.json());
				Check.that(!moved.ok() && moved.message().contains("cobblestone in the way at ") && moved.message().contains("placed by you"),
					"does not say the wall in the way is its own: %s", moved.json());
			} finally {
				s.setBlocks(Blocks.AIR, ring.toArray(BlockPos[]::new));
			}
		}

		/**
		 * A block on top of a stone column 6 high, out of reach from the ground and with no walkable way up: dig_block and
		 * activate_block fail saying where they stopped, how far above the feet the block is and how far from the eyes,
		 * against the reach.
		 */
		static void reachFailureSaysHowFar(Scenarios s) {
			s.goToArea();
			s.clearAround(8);
			s.giveOnly();
			s.fill(Blocks.STONE, s.area.offset(3, 0, 0), s.area.offset(3, 5, 0));
			BlockPos top = s.area.offset(3, 6, 0);
			s.setBlocks(Blocks.DIRT, top);
			try {
				for (String type : List.of("dig_block", "activate_block")) {
					Api.Response tried = s.api.act("{\"type\":\"%s\",\"position\":%s,\"timeoutMs\":30000}", type, posJson(top));
					LOG.info("{} on the column: {}", type, tried.json());
					Check.that(!tried.ok() && tried.message().contains("could not reach") && tried.message().contains("6 above the feet")
						&& tried.message().contains("from the eyes (reach "), "%s does not say how far out of reach the block is: %s", type, tried.json());
				}
				Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(top).is(Blocks.DIRT)), "the dirt on the column is gone");
			} finally {
				s.fill(Blocks.AIR, s.area.offset(3, 0, 0), s.area.offset(3, 6, 0));
			}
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
			// a sword in hand must not be used (and worn down) to chop wood
			s.server.runOnServer(srv -> npc(srv).getInventory().setItem(npc(srv).getInventory().getSelectedSlot(), new ItemStack(Items.STONE_SWORD)));
			s.ctx.waitFor(mc -> mc.player.getMainHandItem().is(Items.STONE_SWORD), 100);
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
			int swordDamage = s.server.computeOnServer(srv -> npc(srv).getInventory().getNonEquipmentItems().stream()
				.filter(stack -> stack.is(Items.STONE_SWORD)).mapToInt(ItemStack::getDamageValue).sum());
			Check.equal("sword damage after chopping (it must not be used)", swordDamage, 0);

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

		static void equipAndPlace(Scenarios s) {
			s.goToArea();
			s.giveOnly(new ItemStack(Items.OAK_PLANKS, 10), new ItemStack(Items.IRON_HELMET), new ItemStack(Items.SHIELD), new ItemStack(Items.STONE_SWORD));

			Api.Response helmet = s.api.act("{\"type\":\"equip_item\",\"item\":\"iron_helmet\",\"destination\":\"head\"}");
			Check.that(helmet.ok(), "equip helmet: %s", helmet.json());
			Check.that(s.server.computeOnServer(srv -> npc(srv).getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET)), "the server has no helmet on the NPC");
			Api.Response shield = s.api.act("{\"type\":\"equip_item\",\"item\":\"shield\",\"destination\":\"off-hand\"}");
			Check.that(shield.ok(), "equip shield: %s", shield.json());
			Check.that(s.server.computeOnServer(srv -> npc(srv).getOffhandItem().is(Items.SHIELD)), "the server has no shield in the off-hand");
			Api.Response sword = s.api.act("{\"type\":\"equip_item\",\"item\":\"Stone Sword\"}");
			Check.that(sword.ok(), "equip sword: %s", sword.json());
			Check.that(s.server.computeOnServer(srv -> npc(srv).getMainHandItem().is(Items.STONE_SWORD)), "the server has no sword in the main hand");
			Api.Response wear = s.api.act("{\"type\":\"equip_item\",\"item\":\"oak_planks\",\"destination\":\"feet\"}");
			Check.that(!wear.ok() && wear.message().contains("cannot be worn"), "wearing planks: %s", wear.json());

			BlockPos near = s.area.offset(2, 0, 0);
			s.placeAndCheck(near, Blocks.OAK_PLANKS);
			BlockPos far = s.area.offset(9, 0, 3);
			s.placeAndCheck(far, Blocks.OAK_PLANKS);
			BlockPos chest = s.area.offset(5, 0, -2);
			s.setBlocks(Blocks.CHEST, chest);
			s.placeAndCheck(chest.above(), Blocks.OAK_PLANKS);
			Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "placing on a chest opened it");

			Api.Response occupied = s.place(near, "oak_planks");
			Check.that(!occupied.ok() && occupied.message().contains("occupied"), "placing into a block: %s", occupied.json());
			Api.Response floating = s.place(s.area.offset(3, 4, 3), "oak_planks");
			Check.that(!floating.ok() && floating.message().contains("nothing solid"), "placing in mid-air: %s", floating.json());
			Api.Response none = s.place(s.area.offset(3, 0, 3), "cobblestone");
			Check.that(!none.ok() && none.message().contains("no minecraft:cobblestone"), "placing what is not carried: %s", none.json());
			Check.equal("planks left on the server", s.serverCount(Items.OAK_PLANKS), 7);
		}

		static void craft(Scenarios s) {
			s.goToArea();
			s.giveOnly(new ItemStack(Items.OAK_LOG, 2));
			// recipes unlock (and reach the client's recipe book) when the server sees an ingredient in the inventory
			s.ctx.waitTicks(20);

			Api.Response planks = s.api.act("{\"type\":\"craft_item\",\"item\":\"oak_planks\",\"count\":8}");
			Check.that(planks.ok(), "craft planks: %s", planks.json());
			Check.equal("planks crafted", planks.data().get("crafted").getAsInt(), 8);
			Check.equal("planks on the server", s.serverCount(Items.OAK_PLANKS), 8);
			Check.equal("logs on the server", s.serverCount(Items.OAK_LOG), 0);
			s.ctx.waitTicks(10);

			Api.Response table = s.api.act("{\"type\":\"craft_item\",\"item\":\"crafting_table\"}");
			Check.that(table.ok() && !table.data().get("usedCraftingTable").getAsBoolean(), "craft table: %s", table.json());
			Api.Response sticks = s.api.act("{\"type\":\"craft_item\",\"item\":\"stick\",\"count\":4}");
			Check.that(sticks.ok(), "craft sticks: %s", sticks.json());
			Check.equal("sticks on the server", s.serverCount(Items.STICK), 4);
			Check.equal("planks on the server after table and sticks", s.serverCount(Items.OAK_PLANKS), 2);
			s.server.runOnServer(srv -> npc(srv).getInventory().add(new ItemStack(Items.OAK_PLANKS, 1)));
			s.ctx.waitTicks(10);

			Api.Response noTable = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\",\"useCraftingTable\":false}");
			Check.that(!noTable.ok() && noTable.message().contains("needs a crafting table"), "3x3 recipe without a table: %s", noTable.json());
			Api.Response carried = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\"}");
			Check.that(carried.ok() && carried.data().get("placedCarriedCraftingTable").getAsBoolean() && carried.data().get("craftingTableTakenBack").getAsBoolean(),
				"3x3 recipe with no table placed, one carried: %s", carried.json());
			Check.equal("crafting table carried again", s.serverCount(Items.CRAFTING_TABLE), 1);
			s.server.runOnServer(srv -> npc(srv).getInventory().add(new ItemStack(Items.OAK_PLANKS, 3)));
			s.server.runOnServer(srv -> npc(srv).getInventory().add(new ItemStack(Items.STICK, 2)));
			s.ctx.waitTicks(10);

			BlockPos tableAt = s.area.offset(6, 0, 2);
			s.placeAndCheck(tableAt, Blocks.CRAFTING_TABLE);
			Api.Response pickaxe = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\"}");
			Check.that(pickaxe.ok() && pickaxe.data().get("usedCraftingTable").getAsBoolean() && !pickaxe.data().has("placedCarriedCraftingTable"),
				"craft pickaxe at the table: %s", pickaxe.json());
			Check.equal("pickaxes on the server", s.serverCount(Items.WOODEN_PICKAXE), 2);
			Check.equal("sticks left", s.serverCount(Items.STICK), 2);
			Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "the crafting table was left open");
			Check.that(s.server.computeOnServer(srv -> npc(srv).inventoryMenu.getCraftSlots().isEmpty()), "items left in the 2x2 grid");

			Api.Response missing = s.api.act("{\"type\":\"craft_item\",\"item\":\"wooden_pickaxe\"}");
			Check.that(!missing.ok() && missing.message().contains("missing ingredients"), "craft without ingredients: %s", missing.json());
			Api.Response locked = s.api.act("{\"type\":\"craft_item\",\"item\":\"diamond_pickaxe\"}");
			// a locked recipe is crafted by hand; without diamonds it says what it needs
			Check.that(!locked.ok() && locked.message().contains("missing ingredients") && locked.message().contains("diamond"), "craft a locked recipe: %s", locked.json());
		}

		static void chest(Scenarios s) {
			s.goToArea();
			s.giveOnly(new ItemStack(Items.COBBLESTONE, 20));
			BlockPos chest = s.area.offset(5, 0, 1);
			s.setBlocks(Blocks.CHEST, chest);
			String at = "\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}".formatted(chest.getX(), chest.getY(), chest.getZ());

			Api.Response found = s.api.act("{\"type\":\"find_container\",\"radius\":16}");
			Check.that(found.ok() && samePos(found.data().getAsJsonArray("blocks").get(0).getAsJsonObject(), chest), "find_container: %s", found.json());

			Api.Response five = s.api.act("{\"type\":\"deposit_item\"," + at + ",\"item\":\"cobblestone\",\"count\":5}");
			Check.that(five.ok() && five.data().get("deposited").getAsInt() == 5, "deposit 5: %s", five.json());
			Check.equal("cobblestone in the chest", s.chestCount(chest, Items.COBBLESTONE), 5);
			Check.equal("cobblestone carried", s.serverCount(Items.COBBLESTONE), 15);
			Check.that(s.ctx.computeOnClient(mc -> mc.player.containerMenu == mc.player.inventoryMenu), "the chest was left open");

			Api.Response rest = s.api.act("{\"type\":\"deposit_item\"," + at + ",\"item\":\"cobblestone\"}");
			Check.that(rest.ok() && rest.data().get("deposited").getAsInt() == 15, "deposit the rest: %s", rest.json());
			Check.equal("cobblestone in the chest", s.chestCount(chest, Items.COBBLESTONE), 20);

			Api.Response seven = s.api.act("{\"type\":\"withdraw_item\"," + at + ",\"item\":\"cobblestone\",\"count\":7}");
			Check.that(seven.ok() && seven.data().get("withdrawn").getAsInt() == 7, "withdraw 7: %s", seven.json());
			Check.equal("cobblestone carried after withdrawing", s.serverCount(Items.COBBLESTONE), 7);
			Check.equal("cobblestone left in the chest", s.chestCount(chest, Items.COBBLESTONE), 13);

			Api.Response contents = s.api.act("{\"type\":\"container_contents\"," + at + "}");
			Check.that(contents.ok(), "contents: %s", contents.json());
			Check.equal("listed cobblestone", countItem(contents.data().getAsJsonObject("container").getAsJsonArray("items"), "minecraft:cobblestone"), 13);
			Api.Response nothing = s.api.act("{\"type\":\"withdraw_item\"," + at + ",\"item\":\"diamond\"}");
			Check.that(!nothing.ok() && nothing.message().contains("no minecraft:diamond in the container"), "withdraw what is not there: %s", nothing.json());
			Api.Response notChest = s.api.act("{\"type\":\"container_contents\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", chest.getX(), GROUND - 1, chest.getZ());
			Check.that(!notChest.ok() && notChest.message().contains("not a storage container"), "contents of grass: %s", notChest.json());

			// several items in one opening: everything but tools and food, then two of them back
			s.giveOnly(new ItemStack(Items.DIRT, 30), new ItemStack(Items.ANDESITE, 12), new ItemStack(Items.COBBLESTONE, 9), new ItemStack(Items.STONE_PICKAXE),
				new ItemStack(Items.BREAD, 3));
			Api.Response batch = s.api.act("{\"type\":\"deposit_item\"," + at + ",\"item\":\"@all\",\"keep\":[\"@tools\",\"@food\"]}");
			Check.that(batch.ok() && batch.data().getAsJsonObject("deposited").get("minecraft:dirt").getAsInt() == 30
				&& batch.data().getAsJsonObject("deposited").get("minecraft:andesite").getAsInt() == 12, "deposit all but tools and food: %s", batch.json());
			Check.equal("dirt carried after the batch", s.serverCount(Items.DIRT), 0);
			Check.equal("pickaxe kept", s.serverCount(Items.STONE_PICKAXE), 1);
			Check.equal("bread kept", s.serverCount(Items.BREAD), 3);
			Check.equal("cobblestone in the chest after the batch", s.chestCount(chest, Items.COBBLESTONE), 13 + 9);
			Api.Response back = s.api.act("{\"type\":\"withdraw_item\"," + at + ",\"item\":\"dirt, andesite\"}");
			Check.that(back.ok() && back.message().contains("30 minecraft:dirt") && back.message().contains("12 minecraft:andesite"), "withdraw two at once: %s", back.json());
			Check.equal("cobblestone stays in the chest", s.chestCount(chest, Items.COBBLESTONE), 22);
			Api.Response none = s.api.act("{\"type\":\"deposit_item\"," + at + ",\"item\":\"#logs\"}");
			Check.that(!none.ok() && none.message().contains("nothing matching #logs"), "deposit what is not carried: %s", none.json());
		}

		/**
		 * What hurt it is told, by name: a hit outside a fight goes on the result of the action running then, and one that
		 * brings health to the agent's limit (stopWhenHurtAtHealth, 8 by default) stops the action, saying why. Each hit is
		 * told by its own amount, also when the client takes it in one tick with a later hit and the regeneration between.
		 */
		static void hurtReport(Scenarios s) {
			s.goToArea();
			s.giveOnly();
			s.server.runOnServer(srv -> {
				npc(srv).setHealth(20f);
				npc(srv).getFoodData().setFoodLevel(20);
				npc(srv).getFoodData().setSaturation(20f);
			});
			s.ctx.waitFor(mc -> mc.player.getHealth() >= 20f, 40);
			BlockPos far = s.area.offset(30, 0, 0);
			s.atNormalSpeed(() -> {
				// a client behind the server, as under load: its connection reads nothing while the server deals two hits 15
				// ticks apart (past the 10 after a hit in which a smaller one does not count) and regenerates after each, then
				// it takes all of it in one tick
				s.server.runOnServer(srv -> npc(srv).setHealth(14f));
				s.ctx.waitTicks(5);
				long behind = s.lastEventSeq();
				s.ctx.runOnClient(mc -> reading(mc, false));
				try {
					s.command("damage @p 3 minecraft:cactus");
					s.ctx.waitTicks(15);
					s.command("damage @p 4 minecraft:fall");
					s.ctx.waitTicks(15);
				} finally {
					s.ctx.runOnClient(mc -> reading(mc, true));
				}
				s.ctx.waitTicks(5);
				List<String> hits = new ArrayList<>();
				for (JsonElement e : s.api.get("/events?after=" + behind + "&waitMs=0").json().getAsJsonArray("events")) {
					JsonObject event = e.getAsJsonObject();
					if (event.get("type").getAsString().equals("hurt")) {
						hits.add(event.get("cause").getAsString() + " " + event.get("amount").getAsDouble());
					}
				}
				Check.equal("hits taken in one tick with the regeneration between them", hits, List.of("cactus 3.0", "fall 4.0"));
				s.server.runOnServer(srv -> npc(srv).setHealth(20f));
				s.ctx.waitFor(mc -> mc.player.getHealth() >= 20f, 40);

				long after = s.lastEventSeq();
				CompletableFuture<HttpResponse<String>> walk = s.api.actLater("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}",
					far.getX(), far.getY(), far.getZ());
				s.ctx.waitTicks(10);
				s.command("damage @p 3 minecraft:cactus");
				Api.Response walked = s.api.await(walk);
				Check.that(walked.ok() && walked.message().matches("(?s).*\\[hurt during this: cactus \\(-3\\.0\\); health .*"), "a hit on the way: %s", walked.json());
				JsonObject hurt = s.findEvent(after, "hurt");
				Check.that(hurt != null && hurt.get("cause").getAsString().equals("cactus") && !hurt.get("inFight").getAsBoolean(), "hurt event: %s", hurt);

				CompletableFuture<HttpResponse<String>> back = s.api.actLater("{\"type\":\"move_to\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"timeoutMs\":60000}",
					s.area.getX(), GROUND, s.area.getZ());
				s.ctx.waitTicks(10);
				s.command("damage @p 14 minecraft:fall");
				Api.Response stopped = s.api.await(back);
				Check.that(!stopped.ok() && stopped.message().startsWith("stopped: hurt while doing this (a fall (-14.0))") && stopped.message().contains("limit 8"),
					"stopped at the limit: %s", stopped.json());
			});
			// healed and fed, with full saturation: the exhaustion all this healing left would otherwise eat into the food
			// level of the next scenarios
			s.server.runOnServer(srv -> {
				npc(srv).setHealth(20f);
				npc(srv).getFoodData().setFoodLevel(20);
				npc(srv).getFoodData().setSaturation(20f);
			});
		}

		/**
		 * Breaking where a fall would hurt (on a server's quarry rim it fell 4 and 7 blocks digging): on a ledge seven up,
		 * the block under its own feet is broken from beside it; a lone block seven up that it stands on is refused, saying
		 * why; the top of a pillar it stands on is dug as ever (a one-block drop onto the next). Every part runs and the
		 * problems are reported together.
		 */
		static void digNoFall(Scenarios s) {
			s.goToArea();
			s.clearAround(12);
			s.giveOnly(new ItemStack(Items.STONE_PICKAXE));
			int top = GROUND + 6;
			s.fill(Blocks.STONE, s.area.offset(2, 6, -2), s.area.offset(6, 6, 2));
			BlockPos lone = s.area.offset(-4, 6, 0);
			s.setBlocks(Blocks.STONE, lone);
			s.fill(Blocks.STONE, s.area.offset(-8, 0, 0), s.area.offset(-8, 6, 0));
			long after = s.lastEventSeq();
			List<String> problems = new ArrayList<>();

			BlockPos ledge = s.area.offset(4, 6, 0);
			s.standOn(ledge);
			double[] lowest = {Double.MAX_VALUE};
			Api.Response fromSide = s.actWatchingY(lowest, "{\"type\":\"dig_block\",\"position\":%s,\"pickup\":false,\"timeoutMs\":40000}", posJson(ledge));
			if (!fromSide.ok() || !s.serverAir(ledge)) {
				problems.add("the ledge block under its feet was not dug: " + fromSide.json());
			}
			if (lowest[0] < top + 0.5) {
				problems.add(String.format(Locale.ROOT, "fell digging the ledge block under its feet (lowest y %.1f, ledge top %d): %s", lowest[0], top + 1, fromSide.json()));
			}

			s.standOn(lone);
			lowest[0] = Double.MAX_VALUE;
			Api.Response refused = s.actWatchingY(lowest, "{\"type\":\"dig_block\",\"position\":%s,\"pickup\":false,\"timeoutMs\":40000}", posJson(lone));
			if (refused.ok() || !refused.message().contains("would drop 7 blocks")) {
				problems.add("digging the lone block under its feet was not refused with the drop: " + refused.json());
			}
			if (lowest[0] < top + 0.5 || s.serverAir(lone)) {
				problems.add(String.format(Locale.ROOT, "dug the lone block under its feet (lowest y %.1f, top %d): %s", lowest[0], top + 1, refused.json()));
			}

			BlockPos pillarTop = s.area.offset(-8, 6, 0);
			s.standOn(pillarTop);
			lowest[0] = Double.MAX_VALUE;
			Api.Response down = s.actWatchingY(lowest, "{\"type\":\"dig_block\",\"position\":%s,\"pickup\":false,\"timeoutMs\":40000}", posJson(pillarTop));
			if (!down.ok() || !s.serverAir(pillarTop)) {
				problems.add("the pillar top under its feet (a one-block drop) was not dug: " + down.json());
			}
			if (lowest[0] < top - 0.5) {
				problems.add(String.format(Locale.ROOT, "fell further than onto the pillar (lowest y %.1f, pillar now tops at %d)", lowest[0], top));
			}

			JsonObject hurt = s.findEvent(after, "hurt");
			if (hurt != null) {
				problems.add("hurt: " + hurt);
			}
			Check.that(problems.isEmpty(), "%s", String.join("\n", problems));
		}

		/**
		 * Walking down into a notch in the rim of a seven-block drop, open on the far side (where a block on the rim was
		 * dug out), with a ten-block run-up: pathfinding steps down into it with momentum and must stop there, not carry on
		 * over the edge (before the edge guard it did).
		 */
		static void walkNoFall(Scenarios s) {
			s.goToArea();
			s.clearAround(12);
			int top = GROUND + 6;
			s.fill(Blocks.STONE, s.area.offset(-11, 0, -3), s.area.offset(1, 6, 3));
			BlockPos notch = s.area.offset(1, 6, 0);
			s.setBlocks(Blocks.AIR, notch);
			long after = s.lastEventSeq();
			double[] lowest = {Double.MAX_VALUE};
			for (int attempt = 0; attempt < 3; attempt++) {
				s.standOn(s.area.offset(-10, 6, 0));
				Api.Response walked = s.actWatchingY(lowest, "{\"type\":\"move_to\",\"position\":%s,\"range\":0.5,\"timeoutMs\":30000}", posJson(notch));
				Check.that(lowest[0] > top - 0.5, "walked off the rim (lowest y %.1f, the notch floor at %d): %s", lowest[0], top, walked.json());
				Check.that(walked.ok(), "move_to into the notch: %s", walked.json());
			}
			JsonObject hurt = s.findEvent(after, "hurt");
			Check.that(hurt == null, "hurt walking on the rim: %s", hurt);
		}

		/**
		 * collect_block on the rim of a drop: the blocks it names overhang a seven-block drop and it starts standing on the
		 * first. Each is broken from beside it, never from on top (their drops fall out of reach), and the one on solid
		 * ground is collected as ever; nothing it broke is left lying in reach.
		 */
		static void collectNoFall(Scenarios s) {
			s.goToArea();
			s.clearAround(12);
			s.giveOnly(new ItemStack(Items.STONE_SHOVEL));
			int top = GROUND + 6;
			s.fill(Blocks.STONE, s.area.offset(-3, 0, -3), s.area.offset(1, 6, 3));
			s.fill(Blocks.DIRT, s.area.offset(2, 6, -1), s.area.offset(4, 6, 1));
			BlockPos rim = s.area.offset(1, 6, 0);
			s.setBlocks(Blocks.DIRT, rim);
			List<BlockPos> chosen = List.of(s.area.offset(4, 6, 0), s.area.offset(3, 6, 0), s.area.offset(2, 6, 0), rim);
			s.standOn(chosen.get(0));
			long after = s.lastEventSeq();
			double[] lowest = {Double.MAX_VALUE};
			Api.Response got = s.actWatchingY(lowest, "{\"type\":\"collect_block\",\"block\":\"dirt\",\"count\":4,\"positions\":[%s],\"timeoutMs\":120000}",
				chosen.stream().map(Scenarios::posJson).collect(Collectors.joining(",")));
			// on the rim block itself it may break it underfoot: a one-block drop, no more
			Check.that(lowest[0] > top - 0.5, "fell collecting on the rim (lowest y %.1f, rim top %d): %s", lowest[0], top + 1, got.json());
			JsonObject hurt = s.findEvent(after, "hurt");
			Check.that(hurt == null, "hurt collecting on the rim: %s; %s", hurt, got.json());
			for (BlockPos pos : chosen) {
				Check.that(s.serverAir(pos), "dirt still at %s: %s", pos, got.json());
			}
			// nothing it broke is left lying up here, in its reach
			List<net.minecraft.world.phys.Vec3> upTop = s.server.computeOnServer(srv -> srv.overworld()
				.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(s.area).inflate(12),
					item -> item.getItem().is(Items.DIRT) && item.getY() > GROUND + 3).stream().map(net.minecraft.world.entity.Entity::position).toList());
			Check.that(upTop.isEmpty(), "dirt left lying on the rim at %s: %s", upTop, got.json());
			Check.that(got.ok() && got.data().get("collected").getAsInt() >= 1, "collect on the rim: %s", got.json());
		}

		static void dropAndLook(Scenarios s) {
			s.goToArea();
			s.giveOnly(new ItemStack(Items.DIRT, 10), new ItemStack(Items.STICK, 3));
			Api.Response three = s.api.act("{\"type\":\"drop_item\",\"item\":\"dirt\",\"count\":3}");
			Check.that(three.ok() && three.data().get("dropped").getAsInt() == 3, "drop 3 dirt: %s", three.json());
			Check.equal("dirt left on the server", s.serverCount(Items.DIRT), 7);

			BlockPos target = s.area.offset(0, 0, 6);
			Api.Response look = s.api.act("{\"type\":\"look_at\",\"block\":{\"x\":%d,\"y\":%d,\"z\":%d}}", target.getX(), target.getY(), target.getZ());
			Check.that(look.ok(), "look_at: %s", look.json());
			float yaw = s.ctx.computeOnClient(mc -> net.minecraft.util.Mth.wrapDegrees(mc.player.getYRot()));
			Check.that(Math.abs(yaw) < 5, "looking south should be yaw 0, was %.1f", yaw);
			Api.Response nobody = s.api.act("{\"type\":\"look_at\",\"username\":\"Nobody\"}");
			Check.that(!nobody.ok(), "look_at an absent player: %s", nobody.json());

			Api.Response all = s.api.act("{\"type\":\"drop_inventory\"}");
			Check.that(all.ok() && all.data().get("dropped").getAsInt() == 10, "drop_inventory: %s", all.json());
			s.ctx.waitTicks(3);
			Check.that(s.server.computeOnServer(srv -> npc(srv).getInventory().getNonEquipmentItems().stream().allMatch(ItemStack::isEmpty)), "items left after drop_inventory");
		}

		static void eat(Scenarios s) {
			s.goToArea();
			s.giveOnly(new ItemStack(Items.ROTTEN_FLESH, 3), new ItemStack(Items.BREAD, 3));
			// not peaceful: there the food bar fills by one every 10 ticks, and a level set to 8 could read 9 before the
			// client heard of it (the wait below timed out in full suites, 2026-11-14/15, depending on tick timing)
			s.command("difficulty easy");
			try {
				eatOn(s);
			} finally {
				s.command("difficulty peaceful");
			}
		}

		private static void eatOn(Scenarios s) {
			// starving: the guardian eats on its own (below 7 a player cannot sprint away from anything)
			long after = s.lastEventSeq();
			s.server.runOnServer(srv -> npc(srv).getFoodData().setFoodLevel(3));
			JsonObject ended = s.waitForGuardianEnd(after, 400);
			Check.equal("guardian outcome when starving", ended.get("outcome").getAsString(), "ate");
			Check.equal("bread left after the reflex", s.serverCount(Items.BREAD), 2);

			s.server.runOnServer(srv -> npc(srv).getFoodData().setFoodLevel(8));
			s.ctx.waitFor(mc -> mc.player.getFoodData().getFoodLevel() <= 8, 200);
			Api.Response ate = s.api.act("{\"type\":\"eat\"}");
			Check.that(ate.ok() && ate.data().get("item").getAsString().equals("minecraft:bread"), "eat the best food: %s", ate.json());
			Check.equal("bread left on the server", s.serverCount(Items.BREAD), 1);
			Check.equal("rotten flesh untouched", s.serverCount(Items.ROTTEN_FLESH), 3);

			s.server.runOnServer(srv -> npc(srv).getFoodData().setFoodLevel(20));
			s.ctx.waitFor(mc -> mc.player.getFoodData().getFoodLevel() == 20, 100);
			Api.Response full = s.api.act("{\"type\":\"eat\"}");
			Check.that(!full.ok() && full.message().contains("not hungry"), "eat when full: %s", full.json());
		}

		static void attackAndRetreat(Scenarios s) {
			s.goToArea();
			s.giveOnly(new ItemStack(Items.STONE_SWORD));
			s.command("summon minecraft:pig %d %d %d {NoAI:1b,Tags:[\"target\"]}", s.area.getX() + 6, GROUND, s.area.getZ() + 2);
			int pig = s.waitForClientEntity("minecraft:pig");
			Api.Response killed = s.api.act("{\"type\":\"attack_entity\",\"entityId\":%d,\"timeoutMs\":30000}", pig);
			Check.that(killed.ok() && killed.data().get("killed").getAsBoolean(), "attack the pig: %s", killed.json());
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getEntitiesOfClass(net.minecraft.world.entity.animal.pig.Pig.class,
				new net.minecraft.world.phys.AABB(s.area).inflate(20)).stream().noneMatch(net.minecraft.world.entity.LivingEntity::isAlive)), "the server still has a live pig");
			Check.that(s.server.computeOnServer(srv -> npc(srv).getMainHandItem().is(Items.STONE_SWORD)), "the sword was not used");

			s.command("summon minecraft:cow %d %d %d {NoAI:1b}", s.area.getX() + 12, GROUND, s.area.getZ() - 4);
			int cow = s.waitForClientEntity("minecraft:cow");
			Api.Response noChase = s.api.act("{\"type\":\"attack_entity\",\"entityId\":%d,\"chase\":false}", cow);
			Check.that(!noChase.ok() && noChase.message().contains("out of reach"), "attack out of reach without chasing: %s", noChase.json());

			s.server.runOnServer(srv -> FakePlayers.spawn(srv, "Buddy", s.area.getX() + 1.5, GROUND, s.area.getZ() + 0.5));
			s.ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals("Buddy")), 200);
			int buddy = s.ctx.computeOnClient(mc -> mc.level.players().stream().filter(p -> p.getGameProfile().name().equals("Buddy")).findFirst().orElseThrow().getId());
			Api.Response player = s.api.act("{\"type\":\"attack_entity\",\"entityId\":%d}", buddy);
			Check.that(!player.ok() && player.message().contains("players is not allowed"), "attack a player: %s", player.json());

			Vec3 from = s.ctx.computeOnClient(mc -> mc.player.position());
			Api.Response fled = s.api.act("{\"type\":\"retreat\",\"from\":{\"x\":%.2f,\"y\":%d,\"z\":%.2f},\"distance\":8,\"timeoutMs\":8000}", from.x + 1, GROUND, from.z);
			Check.that(fled.ok(), "retreat: %s", fled.json());
			Vec3 to = s.ctx.computeOnClient(mc -> mc.player.position());
			Check.that(Math.hypot(to.x - (from.x + 1), to.z - from.z) >= 6, "retreat ended only %.1f blocks away", Math.hypot(to.x - (from.x + 1), to.z - from.z));
		}

		static void activateLever(Scenarios s) {
			s.goToArea();
			BlockPos lever = s.area.offset(4, 0, 2);
			s.command("setblock %d %d %d minecraft:lever[face=floor]", lever.getX(), lever.getY(), lever.getZ());
			s.waitForBlock(lever, Blocks.LEVER);
			Api.Response used = s.api.act("{\"type\":\"activate_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d}}", lever.getX(), lever.getY(), lever.getZ());
			Check.that(used.ok() && used.data().get("stateChanged").getAsBoolean(), "activate the lever: %s", used.json());
			Check.that(s.server.computeOnServer(srv -> srv.overworld().getBlockState(lever).getValue(net.minecraft.world.level.block.LeverBlock.POWERED)),
				"the server's lever is not on");
		}

		static void respawn(Scenarios s) {
			s.goToArea();
			s.command("kill %s", NPC);
			s.ctx.waitFor(mc -> mc.player != null && mc.player.isDeadOrDying(), 200);
			s.ctx.waitFor(mc -> mc.player != null && !mc.player.isDeadOrDying() && mc.gui.screen() == null, 400);
			Check.that(s.server.computeOnServer(srv -> npc(srv).isAlive()), "the server has no living NPC after respawning");
			Check.that(s.api.get("/status").json().get("spawned").getAsBoolean(), "status after respawning");
		}

		static void dimension(Scenarios s) {
			s.goToArea();
			JsonObject home = s.api.get("/status").json();
			Check.equal("dimension at home", home.get("dimension").getAsString(), "minecraft:overworld");
			Check.that(home.has("time"), "no time of day in the overworld: %s", home);
			// on the roof of the Nether: solid bedrock underfoot wherever the world is generated
			s.server.runOnServer(srv -> npc(srv).teleportTo(srv.getLevel(net.minecraft.world.level.Level.NETHER), 0.5, 128, 0.5, Set.of(), 0, 0, true));
			s.ctx.waitFor(mc -> mc.player != null && mc.level != null && mc.level.dimension().equals(net.minecraft.world.level.Level.NETHER) && mc.level.getChunkSource().hasChunk(0, 0), 1200);
			JsonObject there = s.api.get("/status").json();
			Check.that(there.get("spawned").getAsBoolean(), "not spawned in the nether: %s", there);
			Check.equal("dimension there", there.get("dimension").getAsString(), "minecraft:the_nether");
			Check.that(!there.has("time"), "a time of day where time stands still: %s", there);
			s.goToArea();
			Check.equal("dimension back home", s.api.get("/status").json().get("dimension").getAsString(), "minecraft:overworld");
		}

		static void disconnect(Scenarios s) {
			Api.Response left = s.api.act("{\"type\":\"disconnect\"}");
			Check.that(left.ok(), "disconnect failed: %s", left.json());
			s.server.waitFor(srv -> srv.getPlayerList().getPlayerByName(NPC) == null, 200);
			s.ctx.waitFor(mc -> mc.getConnection() == null, 200);
			Check.that(!s.api.get("/status").json().get("connected").getAsBoolean(), "status still says connected");

			// the client keeps running after a graceful disconnect: join again (the test harness also expects it)
			s.join();
			Check.that(s.api.get("/status").json().get("spawned").getAsBoolean(), "not spawned again after rejoining");
		}

		// ---- helpers --------------------------------------------------------------------------------------------

		private void join() {
			String address = "localhost:" + SERVER_PORT;
			ctx.runOnClient(mc -> ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address),
				new ServerData("pi-agent test", address, ServerData.Type.OTHER), false, null));
			ctx.waitFor(mc -> mc.player != null && mc.level != null && mc.player.onGround(), 1200);
		}

		/**
		 * The connection timed out in an earlier scenario (the PC slept, 2026-12-23: that one and the 194 after it
		 * failed): joins again, so only the scenario it happened in fails.
		 */
		void rejoinIfDropped() {
			if (ctx.computeOnClient(mc -> mc.getConnection() == null)) {
				LOG.warn("the connection to the test server was lost: joining again");
				server.waitFor(srv -> srv.getPlayerList().getPlayerByName(NPC) == null, 1200);
				join();
			}
		}

		static ServerPlayer npc(MinecraftServer server) {
			return Check.notNull(server.getPlayerList().getPlayerByName(NPC), "%s is not on the server", NPC);
		}

		/**
		 * Holds everything the client sends and receives for {@code ms} milliseconds each way, in order, as a server across
		 * the internet does (0 takes it away again).
		 */
		static void lag(Minecraft mc, int ms) {
			net.minecraft.network.Connection connection = mc.getConnection().getConnection();
			try {
				for (java.lang.reflect.Field field : net.minecraft.network.Connection.class.getDeclaredFields()) {
					if (io.netty.channel.Channel.class.isAssignableFrom(field.getType())) {
						field.setAccessible(true);
						io.netty.channel.ChannelPipeline pipeline = ((io.netty.channel.Channel)field.get(connection)).pipeline();
						if (pipeline.get("pi_test_lag") != null) {
							pipeline.remove("pi_test_lag");
						}
						if (ms > 0) {
							pipeline.addFirst("pi_test_lag", new io.netty.channel.ChannelDuplexHandler() {
								@Override
								public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) {
									ctx.executor().schedule(() -> ctx.fireChannelRead(msg), ms, java.util.concurrent.TimeUnit.MILLISECONDS);
								}

								@Override
								public void channelReadComplete(io.netty.channel.ChannelHandlerContext ctx) {
									ctx.executor().schedule(() -> ctx.fireChannelReadComplete(), ms, java.util.concurrent.TimeUnit.MILLISECONDS);
								}

								@Override
								public void write(io.netty.channel.ChannelHandlerContext ctx, Object msg, io.netty.channel.ChannelPromise promise) {
									ctx.executor().schedule(() -> ctx.write(msg, promise), ms, java.util.concurrent.TimeUnit.MILLISECONDS);
								}

								@Override
								public void flush(io.netty.channel.ChannelHandlerContext ctx) {
									ctx.executor().schedule(() -> ctx.flush(), ms, java.util.concurrent.TimeUnit.MILLISECONDS);
								}
							});
						}
						return;
					}
				}
			} catch (IllegalAccessException e) {
				throw new AssertionError("the connection's channel", e);
			}
			throw new AssertionError("no channel on the connection");
		}

		/** Stops or resumes the client reading its connection (what the server sends waits, then comes all at once). */
		static void reading(Minecraft mc, boolean on) {
			net.minecraft.network.Connection connection = mc.getConnection().getConnection();
			try {
				for (java.lang.reflect.Field field : net.minecraft.network.Connection.class.getDeclaredFields()) {
					if (io.netty.channel.Channel.class.isAssignableFrom(field.getType())) {
						field.setAccessible(true);
						((io.netty.channel.Channel)field.get(connection)).config().setAutoRead(on);
						return;
					}
				}
			} catch (IllegalAccessException e) {
				throw new AssertionError("the connection's channel", e);
			}
			throw new AssertionError("no channel on the connection");
		}

		/**
		 * Teleports the NPC to this scenario's area and waits until the client has it and the terrain around it. A body still
		 * running from the last scenario's fight steps off the spot once it is there: it is put back until it stays.
		 * A block on the spot (a round's own wall, still standing) pushes it out beside it: at rest there will do.
		 */
		void goToArea() {
			BlockPos to = area;
			Vec3 last = null;
			for (int waited = 0; ; waited += 5) {
				if (waited % 100 == 0 && !ctx.computeOnClient(mc -> standsAt(mc, to))) {
					server.runOnServer(srv -> npc(srv).teleportTo(srv.overworld(), to.getX() + 0.5, GROUND, to.getZ() + 0.5, Set.of(), 0, 0, true));
				}
				ctx.waitTicks(5);
				Vec3 now = ctx.computeOnClient(mc -> mc.player.position());
				boolean beside = waited >= 20 && now.equals(last) && now.distanceToSqr(to.getX() + 0.5, GROUND, to.getZ() + 0.5) < 1;
				last = now;
				if (ctx.computeOnClient(mc -> (beside || standsAt(mc, to)) && chunksLoaded(mc, to, 3))) {
					break;
				}
				Check.that(waited < 1200, "not at the scenario's area %s with its terrain loaded: at %s", to, now);
			}
			ctx.waitTicks(10);
		}

		private static boolean standsAt(Minecraft mc, BlockPos to) {
			return mc.player.position().distanceToSqr(to.getX() + 0.5, GROUND, to.getZ() + 0.5) < 0.01;
		}

		/** The client holds the chunks within {@code radius} of {@code center} (ClientLevel.hasChunk is always true: it cannot tell). */
		private static boolean chunksLoaded(Minecraft mc, BlockPos center, int radius) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					if (!mc.level.getChunkSource().hasChunk((center.getX() >> 4) + dx, (center.getZ() >> 4) + dz)) {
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

		/** The world outlives a run: puts the superflat back within {@code radius} of the area (grass and dirt, air above) and clears items. */
		void clearAround(int radius) {
			BlockPos a = area.offset(-radius, 0, -radius);
			BlockPos b = area.offset(radius, 0, radius);
			command("fill %d %d %d %d %d %d minecraft:dirt", a.getX(), GROUND - 3, a.getZ(), b.getX(), GROUND - 2, b.getZ());
			command("fill %d %d %d %d %d %d minecraft:grass_block", a.getX(), GROUND - 1, a.getZ(), b.getX(), GROUND - 1, b.getZ());
			command("fill %d %d %d %d %d %d minecraft:air", a.getX(), GROUND, a.getZ(), b.getX(), GROUND + 14, b.getZ());
			command("kill @e[type=minecraft:item]");
		}

		/** Fills the box between two corners with a block, once the client has it. */
		void fill(Block block, BlockPos from, BlockPos to) {
			command("fill %d %d %d %d %d %d %s", from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ(),
				net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block));
			waitForBlock(from, block);
			waitForBlock(to, block);
		}

		/** Teleports the NPC onto the middle of a block's top and waits until it stands there. */
		void standOn(BlockPos block) {
			double x = block.getX() + 0.5;
			double y = block.getY() + 1;
			double z = block.getZ() + 0.5;
			server.runOnServer(srv -> npc(srv).teleportTo(srv.overworld(), x, y, z, Set.of(), 0, 0, true));
			ctx.waitFor(mc -> mc.player.onGround() && mc.player.position().distanceToSqr(x, y, z) < 0.01, 200);
			ctx.waitTicks(5);
		}

		/** Runs an action, keeping in {@code lowest[0]} the lowest the NPC stood (server side) while it ran and until it lands after. */
		Api.Response actWatchingY(double[] lowest, String format, Object... args) {
			CompletableFuture<HttpResponse<String>> pending = api.actLater(format, args);
			while (!pending.isDone()) {
				lowest[0] = Math.min(lowest[0], server.computeOnServer(srv -> npc(srv).getY()));
				ctx.waitTick();
			}
			// an action can end as the ground goes from under the feet: watch the fall that follows too
			for (int tick = 0; tick < 100 && (tick < 10 || !ctx.computeOnClient(mc -> mc.player.onGround())); tick++) {
				lowest[0] = Math.min(lowest[0], server.computeOnServer(srv -> npc(srv).getY()));
				ctx.waitTick();
			}
			lowest[0] = Math.min(lowest[0], server.computeOnServer(srv -> npc(srv).getY()));
			Api.Response response = api.await(pending);
			LOG.info("{} -> {} (lowest y {})", format.formatted(args), response.json(), lowest[0]);
			return response;
		}

		boolean serverAir(BlockPos pos) {
			return server.computeOnServer(srv -> srv.overworld().getBlockState(pos).isAir());
		}

		static String posJson(BlockPos pos) {
			return "{\"x\":%d,\"y\":%d,\"z\":%d}".formatted(pos.getX(), pos.getY(), pos.getZ());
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

		/** Empties the NPC's whole inventory (armor too) and gives it exactly these stacks. */
		void giveOnly(ItemStack... stacks) {
			server.runOnServer(srv -> {
				ServerPlayer npc = npc(srv);
				npc.getInventory().clearContent();
				for (ItemStack stack : stacks) {
					npc.getInventory().add(stack.copy());
				}
			});
			java.util.Map<net.minecraft.world.item.Item, Integer> counts = new java.util.HashMap<>();
			for (ItemStack stack : stacks) {
				counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
			// and nothing else: what an earlier scenario left carried is gone on the client too (a count taken now is not stale)
			int total = counts.values().stream().mapToInt(Integer::intValue).sum();
			ctx.waitFor(mc -> counts.entrySet().stream().allMatch(entry -> mc.player.getInventory().countItem(entry.getKey()) == entry.getValue())
				&& java.util.stream.IntStream.range(0, mc.player.getInventory().getContainerSize()).map(slot -> mc.player.getInventory().getItem(slot).getCount()).sum() == total, 100);
		}

		int serverCount(net.minecraft.world.item.Item item) {
			ctx.waitTicks(3);
			return server.computeOnServer(srv -> {
				ServerPlayer npc = npc(srv);
				return npc.getInventory().countItem(item);
			});
		}

		int chestCount(BlockPos pos, net.minecraft.world.item.Item item) {
			return server.computeOnServer(srv -> srv.overworld().getBlockEntity(pos) instanceof net.minecraft.world.Container container ? container.countItem(item) : -1);
		}

		Api.Response place(BlockPos pos, String item) {
			return api.act("{\"type\":\"place_block\",\"position\":{\"x\":%d,\"y\":%d,\"z\":%d},\"item\":\"%s\",\"timeoutMs\":40000}", pos.getX(), pos.getY(), pos.getZ(), item);
		}

		void placeAndCheck(BlockPos pos, Block block) {
			String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
			Api.Response placed = place(pos, id);
			Check.that(placed.ok(), "place %s at %s: %s", id, pos, placed.json());
			Check.that(server.computeOnServer(srv -> srv.overworld().getBlockState(pos).is(block)), "the server has no %s at %s", id, pos);
		}

		/** Id of the nearest client-side entity of a type, once the client has it. */
		int waitForClientEntity(String type) {
			ctx.waitFor(mc -> nearestEntity(mc, type) != null, 200);
			return ctx.computeOnClient(mc -> nearestEntity(mc, type).getId());
		}

		private static net.minecraft.world.entity.Entity nearestEntity(Minecraft mc, String type) {
			net.minecraft.world.entity.Entity best = null;
			for (net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering()) {
				if (net.minecraft.world.entity.EntityType.getKey(entity.getType()).toString().equals(type) && entity.isAlive()
					&& (best == null || entity.distanceToSqr(mc.player) < best.distanceToSqr(mc.player))) {
					best = entity;
				}
			}
			return best;
		}

		/**
		 * Turns a (fake) player to look from its eyes at a point, waits until the client sees it so, has it say something
		 * and returns the chat event the mod reported for it. asPlayer: player chat (what typing in chat sends), else
		 * /say run as the player (disguised chat: only the name comes with it).
		 */
		JsonObject speakLookingAt(String name, Vec3 eye, Vec3 target, String message, boolean asPlayer) {
			Vec3 d = target.subtract(eye);
			float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90);
			float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
			server.runOnServer(srv -> {
				ServerPlayer player = srv.getPlayerList().getPlayerByName(name);
				player.teleportTo(srv.overworld(), eye.x, GROUND, eye.z, Set.of(), yaw, pitch, true);
				player.setYHeadRot(yaw);
			});
			// rotations travel as bytes (1.4 degree steps)
			ctx.waitFor(mc -> mc.level.players().stream().anyMatch(p -> p.getGameProfile().name().equals(name)
				&& Math.abs(net.minecraft.util.Mth.wrapDegrees(p.getYHeadRot() - yaw)) < 2 && Math.abs(p.getXRot() - pitch) < 2), 200);
			long after = api.get("/events?after=0&waitMs=0").json().get("last").getAsLong();
			if (asPlayer) {
				server.runOnServer(srv -> {
					ServerPlayer player = srv.getPlayerList().getPlayerByName(name);
					srv.getPlayerList().broadcastChatMessage(net.minecraft.network.chat.PlayerChatMessage.unsigned(player.getUUID(), message), player,
						net.minecraft.network.chat.ChatType.bind(net.minecraft.network.chat.ChatType.CHAT, player));
				});
			} else {
				command("execute as %s run say %s", name, message);
			}
			for (int i = 0; i < 40; i++) {
				for (JsonElement e : api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
					JsonObject event = e.getAsJsonObject();
					if (event.get("type").getAsString().equals("chat") && event.has("username") && event.get("username").getAsString().equals(name)
						&& event.get("message").getAsString().equals(message)) {
						return event;
					}
				}
				ctx.waitTicks(5);
			}
			throw new AssertionError("no chat event from " + name + ": " + message);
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
					api.act("{\"type\":\"inventory_policy\",\"reset\":true}");
					api.act("{\"type\":\"area_policy\",\"areas\":[],\"onlyMineInMineAreas\":false}");
					api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
					api.act("{\"type\":\"reflex_policy\",\"reset\":true}");
				}
				server.runOnServer(srv -> FakePlayers.remove(srv, "Buddy"));
				command("kill @e[type=!minecraft:player]");
				if (combat) {
					combat = false;
					// peaceful also removes any hostile left over
					command("difficulty peaceful");
					command("time set 1000");
				}
				// it died in this one: the next scenario starts once it is back (a teleport before the respawn goes to the dead body)
				for (int i = 0; i < 100 && !(server.computeOnServer(srv -> srv.getPlayerList().getPlayerByName(NPC) != null && srv.getPlayerList().getPlayerByName(NPC).isAlive())
					&& ctx.computeOnClient(mc -> mc.player != null && mc.player.isAlive())); i++) {
					ctx.waitTicks(5);
				}
				server.runOnServer(srv -> {
					ServerPlayer npc = srv.getPlayerList().getPlayerByName(NPC);
					if (npc != null && npc.isAlive()) {
						npc.setHealth(npc.getMaxHealth());
						npc.getFoodData().setFoodLevel(20);
					}
				});
				// A retreat can turn into a meal. Wait after the food reset reaches the client,
				// so a stale hunger reading cannot start that meal during the next scenario.
				if (ctx.computeOnClient(mc -> mc.getConnection() != null && mc.player != null && mc.player.isAlive())) {
					ctx.waitFor(mc -> mc.player.getFoodData().getFoodLevel() == 20, 100);
					for (int i = 0; !"idle".equals(guardianState()); i++) {
						Check.that(i < 200, "guardian still busy after scenario reset");
						ctx.waitTicks(5);
					}
				}
			} catch (Throwable t) {
				LOG.warn("clean-up after a scenario failed", t);
			}
		}

		/** Set by {@link #combatNight()}; {@link #cleanUp()} puts the world back to a peaceful day. */
		boolean combat;

		/** Normal difficulty at midnight (no sunlight burning the mobs), with no natural spawns: only the test's mobs. */
		void combatNight() {
			combat = true;
			command("gamerule spawn_mobs false");
			command("gamerule advance_time false");
			command("gamerule mob_griefing true");
			command("difficulty normal");
			command("time set 18000");
			server.runOnServer(srv -> {
				ServerPlayer npc = npc(srv);
				npc.setHealth(npc.getMaxHealth());
				npc.getFoodData().setFoodLevel(20);
			});
			ctx.waitFor(mc -> mc.player.getHealth() >= mc.player.getMaxHealth(), 100);
		}

		/** Spawns a mob server-side (no random equipment or babies), {@code dx, dz} from the area; returns its id. */
		java.util.UUID spawn(net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.Mob> type, double dx, double dz, ItemStack mainHand) {
			return server.computeOnServer(srv -> {
				net.minecraft.server.level.ServerLevel level = srv.overworld();
				net.minecraft.world.entity.Mob mob = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				mob.snapTo(area.getX() + 0.5 + dx, GROUND, area.getZ() + 0.5 + dz, 0, 0);
				mob.setPersistenceRequired();
				if (mainHand != null) {
					mob.setItemSlot(EquipmentSlot.MAINHAND, mainHand.copy());
				}
				level.addFreshEntity(mob);
				return mob.getUUID();
			});
		}

		/** Like {@link #spawn}, holding an item it always drops when it dies. */
		java.util.UUID spawnDropping(net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.Mob> type, double dx, double dz, ItemStack held) {
			java.util.UUID id = spawn(type, dx, dz, held);
			server.runOnServer(srv -> {
				if (srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.Mob mob) {
					mob.setGuaranteedDrop(EquipmentSlot.MAINHAND);
				}
			});
			return id;
		}

		boolean alive(java.util.UUID id) {
			return server.computeOnServer(srv -> srv.overworld().getEntity(id) instanceof net.minecraft.world.entity.LivingEntity living && living.isAlive());
		}

		int deaths() {
			return server.computeOnServer(srv -> npc(srv).getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.DEATHS)));
		}

		float npcHealth() {
			return server.computeOnServer(srv -> npc(srv).getHealth());
		}

		/** Runs part of a scenario at 20 ticks per second (whatever the suite's rate), then restores the rate. */
		void atNormalSpeed(Runnable body) {
			int rate = ctx.computeOnClient(mc -> Math.round(mc.level.tickRateManager().tickrate()));
			command("tick rate 20");
			ctx.waitFor(mc -> Math.abs(mc.level.tickRateManager().tickrate() - 20) < 0.01f, 100);
			try {
				body.run();
			} finally {
				command("tick rate %d", rate);
				ctx.waitFor(mc -> Math.abs(mc.level.tickRateManager().tickrate() - rate) < 0.01f, 100);
			}
		}

		String guardianState() {
			JsonObject status = api.get("/status").json();
			return status.has("guardian") ? status.getAsJsonObject("guardian").get("state").getAsString() : "idle";
		}

		long lastEventSeq() {
			return api.get("/events?after=0&waitMs=0").json().get("last").getAsLong();
		}

		/** The first event of a type after a sequence number, or null. */
		JsonObject findEvent(long after, String type) {
			for (JsonElement e : api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
				JsonObject event = e.getAsJsonObject();
				if (event.get("type").getAsString().equals(type)) {
					return event;
				}
			}
			return null;
		}

		/** The guardian's next {@code guardian_ended} event after a sequence number, waiting up to {@code ticks}. */
		JsonObject waitForGuardianEnd(long after, int ticks) {
			for (int waited = 0; waited <= ticks; waited += 5) {
				for (JsonElement e : api.get("/events?after=" + after + "&waitMs=0").json().getAsJsonArray("events")) {
					JsonObject event = e.getAsJsonObject();
					if (event.get("type").getAsString().equals("guardian_ended")) {
						LOG.info("guardian: {}", event);
						return event;
					}
				}
				ctx.waitTicks(5);
			}
			throw new AssertionError("the guardian did not finish within " + ticks + " ticks; status " + api.get("/status").json().get("guardian"));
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
