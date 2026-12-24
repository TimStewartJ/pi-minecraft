package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import dev.timstewart.piagent.EventLog;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.monster.zombie.ZombifiedPiglin;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The NPC's combat reflex, run every client tick like a player's own reactions: a model thinks in seconds, a fight is
 * decided in ticks. When a hostile mob comes for the player (chasing it, right next to it, a creeper close by, or
 * whatever just hurt it, a polar bear or a wolf too), the guardian takes over the body until the fight is over: the agent's running action ends
 * as interrupted, and new movement actions are refused as busy while it lasts.
 * <ul>
 * <li><b>Fight</b> melee and ranged mobs: best weapon in hand, full-strength hits, stepping back while the swing
 * recharges so a zombie never gets in range, closing in on archers; a lunge (a spear lowered, coming on) is stood against
 * behind the shield, faced, and the lunger hit once it draws back.</li>
 * <li><b>Creepers</b>: hit and sprint away so the fuse never runs out; unarmed, keep away.</li>
 * <li><b>Escape</b> when outmatched (low health, several mobs, no weapon): pillar up three blocks with blocks carried
 * (melee mobs cannot reach up; higher against a tall mob or one whose weapon thrusts up; knocked off, it starts another, and keeps to that against mobs that teleport after
 * it), dig in (two down, a block overhead) from ones that climb the pillar after it, or run.</li>
 * <li><b>Out of reach</b> (flying, up on a pillar or across lava or a drop): never chased; shot with a bow or crossbow
 * carried with arrows, else a shooter is run from to cover and the body handed back. Up where no step takes it off (a
 * pillar higher than a harmless drop), it does not run: behind the shield while a shot can come, it walls itself in on the
 * shooters' side between their shots.</li>
 * <li><b>Hazards</b> (lava, fire, drowning, a knock out over lava, a lingering cloud that harms) come first, mid-fight
 * too: out along a way it can swim or climb, standing still once on dry ground (past a cloud's edge by the room its
 * growth needs). Alight (a burning mob's blow, a burning arrow) with water, rain, powder snow or a cauldron of water a
 * few steps off, or a water bucket carried, it puts the fire out at once and goes back to what it was doing; a burning
 * mob is hit only as it comes in, never walked up to. Short of air with no dry ground it can get to: its breath back
 * where it is, or no way out, it hands back and says where the nearest air and dry ground are.</li>
 * <li>Afterwards <b>eat</b> to heal, and report: {@code guardian_started} / {@code guardian_ended} events, and
 * {@code guardian} in the status.</li>
 * </ul>
 * Never attacks players, nor a mob that is no monster unless it hurt the player; never uses commands; every move is a key press, a look or a click.
 */
final class Guardian {
	enum Mode { IDLE, FIGHT, CREEPER, PILLAR, DIG, FLEE, COVER, LOOT, EAT, ESCAPE, DESCEND }

	private static final double SCAN_RADIUS = 24;
	/** Mobs that hurt the player are tracked this far (a shooter out of the usual radius): a ghast shoots from up to 64 blocks. */
	private static final double ATTACKER_RADIUS = 64;

	/**
	 * When the reflex stops fighting and gets away: the agent's own settings ({@code reflex_policy}), since how much risk
	 * to take is its call (armoured and armed, or weak and alone). Fighting itself stays a reflex: it needs tick speed.
	 */
	static final class Policy {
		static volatile int fleeAtHealth = 6;
		static volatile int fleeWhenShotAtHealth = 10;
		static volatile int fleeFromPackOf = 4;
		/** either (pillar up when it can, else run), pillar, run. */
		static volatile String escape = "either";
		/** Get away when two more hits as hard as the hardest so far would kill. */
		static volatile boolean fleeWhenTwoHitsFromDeath = true;
		/** Without a weapon: get away from this many melee mobs at once, and at this health or less. */
		static volatile int unarmedFleeFrom = 2;
		static volatile int unarmedFleeAtHealth = 11;

		static void reset() {
			fleeAtHealth = 6;
			fleeWhenShotAtHealth = 10;
			fleeFromPackOf = 4;
			escape = "either";
			fleeWhenTwoHitsFromDeath = true;
			unarmedFleeFrom = 2;
			unarmedFleeAtHealth = 11;
		}

		static JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("fleeAtHealth", fleeAtHealth);
			json.addProperty("fleeWhenShotAtHealth", fleeWhenShotAtHealth);
			json.addProperty("fleeFromPackOf", fleeFromPackOf);
			json.addProperty("escape", escape);
			json.addProperty("fleeWhenTwoHitsFromDeath", fleeWhenTwoHitsFromDeath);
			json.addProperty("unarmedFleeFrom", unarmedFleeFrom);
			json.addProperty("unarmedFleeAtHealth", unarmedFleeAtHealth);
			return json;
		}
	}
	/** A melee mob that is chasing the player engages within this distance; any hostile right next to it does. */
	private static final double CHASE_RADIUS = 10;
	private static final double CONTACT_RADIUS = 3.5;
	/**
	 * A mob holding a weapon it charges with (a spear) draws back between charges, up to about 11 blocks (further on a
	 * mount), and comes on again from there: while it is after the player it is in the fight this far off.
	 */
	private static final double CHARGE_RADIUS = 16;
	private static final double CREEPER_RADIUS = 7;
	/**
	 * Running goes on until every chaser is this far behind, and keeps going through the calm ticks after that: a zombie
	 * keeps chasing at under half a sprint, so this leaves a gap of 25 blocks or so, which is reported to the agent.
	 */
	private static final double FLEE_CLEAR_RADIUS = 20;
	/** Ticks with nothing engaging before a fight counts as over. */
	private static final int CALM_TICKS = 40;
	private static final int REPLAN_TICKS = 10;
	/** Real time after which the guardian gives control back whatever is happening (a mob it cannot reach). */
	private static final long MAX_ENGAGEMENT_NANOS = 90_000_000_000L;
	/** Ticks of approaching without getting closer before an unreachable mob is left alone. */
	private static final int STUCK_TICKS = 60;
	private static final int IGNORE_TICKS = 200;
	/** A shooter it took cover from is left to the agent this long, unless it hurts the player again. */
	private static final int LEFT_ALONE_TICKS = 1200;
	/**
	 * A mob it gave up on (one it could not get at, or still there when a fight ran out of time) is left alone this long,
	 * across engagements, unless it hurts the player, comes {@link #GIVEN_UP_NEARER} blocks nearer than it was, or (a
	 * creeper) lights its fuse.
	 */
	private static final int GIVEN_UP_TICKS = 6000;
	private static final double GIVEN_UP_NEARER = 1.5;
	/** A creeper not coming any nearer this long, the player waiting with the swing charged: it steps in (where it is safe to). */
	private static final int CREEPER_WAIT_TICKS = 20;
	/** A creeper neither in reach nor any nearer for this long, not lit: one it cannot get at from here. */
	private static final int CREEPER_STUCK_TICKS = 100;
	/** Running for cover this long with a shooter still in sight: no cover near; it hands back. */
	private static final int COVER_TICKS = 200;
	/**
	 * Shooters this close and in sight can hit it. Getting away with a shield, while one of them is about to loose at it
	 * (a loaded crossbow, a drawn bow) the shield is up toward it and the body walks away backwards; it runs between
	 * shots. It eats on the way only out of their range, or between their shots.
	 */
	private static final double SHIELD_RANGE = 24;
	/** A melee mob this close catches up with a body walking behind a shield or eating: it runs instead. */
	private static final double MELEE_CLOSE = 6;
	/**
	 * A burning mob (its bare-handed blow sets the body alight too) is kept at least this far off (feet to feet) while
	 * the swing recharges, just beyond its arm (a zombie's reaches about 1.4) and within the sword's; and is waited for,
	 * not walked up to, from this near.
	 */
	private static final double BURNING_FOE_KEEP_OFF = 3.0;
	private static final double BURNING_FOE_WAIT = 6;
	/** Getting away, it eats at this health or less, or at this food or less (a player cannot sprint then). */
	private static final float FLIGHT_EAT_HEALTH = 10;
	private static final int SPRINT_FOOD = 6;
	/** At this health or less a meal does not wait for the agent's action: it ends it, as when starving. */
	private static final float URGENT_MEAL_HEALTH = 10;
	/** The next eat engagement pauses the agent's action rather than ending it (see {@link ActionRunner#mealFit}). */
	private boolean mealPause;
	/** After a fight, hurt, it eats until the food bar is this full (health only comes back from 18 up), at most this many items. */
	private static final int REGEN_FOOD = 18;
	private static final int MAX_MEALS = 4;
	/** A shooter with its head turned at most this far from the player, loading or holding a loaded weapon: aiming at it. */
	private static final double AIM_DEGREES = 25;
	/** A crossbow mob holds a loaded crossbow at least this long before it shoots; a bow or trident is drawn this long. */
	private static final int CROSSBOW_HOLD_TICKS = 20;
	private static final int DRAW_TICKS = 20;
	/**
	 * The shield goes up when a shot can come within this many ticks (a shield only blocks a quarter of a second after it
	 * is raised), and stays up while one can come within the second; a meal (32 ticks) starts only with no shot possible
	 * for this long.
	 */
	private static final int SHIELD_LEAD_TICKS = 10;
	private static final int SHIELD_HOLD_TICKS = 20;
	private static final int MEAL_CLEAR_TICKS = 40;
	/** The shield stays up this long after a shot was last due: the bolt loosed is still in the air. */
	private static final int SHIELD_AFTER_TICKS = 8;
	/** Two shooters this far apart (seen from the player) or more are faced in between. */
	private static final double SHIELD_SPREAD_DEGREES = 70;
	/**
	 * Standing still behind the shield (on its pillar), the shots due are all faced at once, across their middle, while
	 * they come from at most this far apart. A raised shield covers a half circle, but a bolt counts as coming from the
	 * point on the body it strikes: one striking the side of the body from 45 degrees off the way it faces counts as
	 * from beside it (after a hit through a raised shield from in front, the server put it 92 to 120 degrees off).
	 */
	private static final double SHIELD_SPAN_DEGREES = 80;
	/**
	 * Getting away from shooters in sight with no cover near: it runs this far off straight away, to one side and then
	 * the other, changing sides this often. A mob aims an arrow or bolt at where the body is as it looses (it does not
	 * lead): run straight away, the shot comes along the line it runs and lands; run across that line, the body has
	 * moved a block or more aside by the time a shot from 8 blocks or more gets there.
	 */
	private static final double DODGE_DEGREES = 45;
	private static final int DODGE_TICKS = 30;
	/** The heading it runs side to side about is kept while straight away stays within this of it. */
	private static final double DODGE_HEADING_DEGREES = 30;
	/** Running from shooters, a way is open when this far of it is free at head height, with nothing harmful and no water underfoot. */
	private static final double OPEN_WAY = 6;
	/**
	 * Walking behind the shield getting away: after this long without a break (a gap of more than this many ticks between)
	 * it checks that it got at least this far further from the threats; if not, it runs (across their line of fire with
	 * no cover near) this long before the shield may go up again, or, Baritone finding it a way (down off its pillar),
	 * this long.
	 */
	private static final int SHIELD_WALK_TICKS = 40;
	private static final int SHIELD_WALK_GAP = 10;
	private static final double SHIELD_WALK_GAIN = 1.5;
	private static final int BREAK_OUT_TICKS = 30;
	private static final int BREAK_OUT_NAV_TICKS = 40;
	private static final int PILLAR_HEIGHT = 3;
	/**
	 * A mob beside the pillar jumps at it (its way to the player ends there): its top comes up about a block and a quarter
	 * above where it stands. A pillar is built at least this much higher than the tallest melee mob after it, so only the
	 * last of a jump could reach the feet (as a zombie's does at 3); an enderman (2.9 tall) reached over 3 blocks at every jump.
	 */
	private static final double MOB_JUMP = 1.0;
	private static final int PILLAR_STALL_TICKS = 30;
	/** Pillars begun in one engagement (knocked off one while building, it starts again where it landed) before it runs instead. */
	private static final int PILLAR_TRIES = 3;
	/**
	 * Without a shield, a pillar is begun with melee mobs at least this far off: a zombie walks about 2.3 blocks a second,
	 * and one that comes within reach before the first block is under the feet knocks it off the column (knocked off a
	 * pillar with zombies 1-2 blocks off, a pillar begun where it landed was knocked over in 7 of 12 tries).
	 */
	private static final double PILLAR_ROOM = 4;
	/** Running this long for that room without getting it, it pillars anyway. */
	private static final int PILLAR_ROOM_TICKS = 40;
	/** Sprint this long away from a creeper after hitting it: well past its 7-block fuse range. */
	private static final int CREEPER_RUN_TICKS = 14;
	/** Eat on its own at this food level: below 7 a player can no longer sprint away. */

	private static final int ARMOR_CHECK_TICKS = 40;
	/** Running out of air below this share of the air bar is a hazard. */
	private static final double AIR_HAZARD = 0.4;
	/** Head out of the water with a full air bar and no dry ground it can get to: the air escape hands back after this many ticks. */
	private static final int BREATH_BACK_TICKS = 20;
	/** Under water with no air it can swim to and nothing over its head it can dig, not hurt: it hands back after this many ticks. */
	private static final int NO_WAY_TICKS = 60;
	/** An air escape still going after this many ticks, not hurt for the last {@link #HURT_RECENT_TICKS}: it is getting nowhere and hands back. */
	private static final int AIR_ESCAPE_TICKS = 400;
	private static final int HURT_RECENT_TICKS = 100;
	/**
	 * After an air escape handed back, the next starts only at this share of the air bar (with no way out: only once the
	 * air has run out), or once drowning (or anything) hurts, for this many ticks: the agent's next action gets to run.
	 */
	private static final double AIR_HAZARD_HELD = 0.15;
	private static final int AIR_HOLD_TICKS = 600;
	private static final int SAFE_SPOT_RADIUS = 10;
	/** A drop at least this deep next to the player during a fight counts as a ledge to keep away from. */
	private static final int LEDGE_DROP = 4;
	/** Mob drops are picked up within this distance after a won fight, for at most this many ticks. */
	private static final double LOOT_RADIUS = 10;
	private static final int LOOT_TICKS = 200;
	private static final Set<String> RANGED = Set.of("minecraft:witch", "minecraft:blaze", "minecraft:ghast", "minecraft:breeze", "minecraft:shulker",
		"minecraft:llama", "minecraft:trader_llama");
	/**
	 * A mob that is no monster (a polar bear, a wolf, an iron golem, a llama) counts as a threat once it hurts the player,
	 * and again within this many ticks of that while it is still at it: what it targets is not visible to a player.
	 */
	private static final int PROVOKED_TICKS = 600;
	/**
	 * In a fight, a mob that is no monster and still aggressive this near is still at it, whether its blows hurt or not: with
	 * every one of them on the shield for 30 s, a polar bear was taken for gone and the shield came down in front of it
	 * (2026-12-24, neutral-attackers-default 2 of 10).
	 */
	private static final double STILL_AT_IT_RADIUS = 8;
	private static final Set<String> HAZARDS = Set.of("minecraft:fire", "minecraft:soul_fire", "minecraft:magma_block", "minecraft:cactus",
		"minecraft:sweet_berry_bush", "minecraft:powder_snow", "minecraft:campfire", "minecraft:soul_campfire", "minecraft:wither_rose");
	/** Stepping away from a cactus or magma block that hurt it: at most this many ticks at a time, within this long of the hurt. */
	private static final int PRICK_STEP_TICKS = 30;
	private static final long PRICKED_MS = 1500;
	private int prickSteps;
	private boolean stepping;
	private final ActionRunner runner;
	private final EventLog events;
	private final boolean enabled;

	private Mode mode = Mode.IDLE;
	private String kind;
	private String reason;
	private long startedNanos;
	private float startHealth;
	/** Which of the agent's limits made it get away, this engagement. */
	private String gotAwayBecause;
	private int afloatTicks;
	/** Health a tick ago, and the hardest single hit taken in this engagement: how hard this fight hits. */
	private float lastHealth;
	private float hardestHit;
	private int ticks;
	/** While running from shooters: the way to cover, and when it was chosen. */
	private Vec3 coverDir;
	private int coverAt;
	/** The way chosen is only the next step out of where it is hemmed in ({@link #dryStep}). */
	private boolean hemmedIn;
	/** The last cover decision logged (logged when it changes). */
	private String coverLogged;
	/** Running across the shooters' line of fire: the side (1 or -1) it runs to now, since when, and the heading it runs side to side about. */
	private int dodgeSide = 1;
	private int dodgeFrom;
	private Vec3 dodgeHeading;
	/**
	 * Getting away behind the shield: since when it has walked behind it without a break (-1: not), how far it was from
	 * the threats then, when it last did; and until when it runs instead.
	 */
	private int shieldWalkAt = -1;
	private Gap shieldWalkGap;
	private int shieldUpAt;
	private int runUntil;
	/** The break-out run under way: when it began (-1 for none) and how far from each of them it was then; cornered until this tick. */
	private int breakOutAt = -1;
	private Gap breakOutGap;
	private int corneredUntil;
	/** A break-out run that got it no further from them leaves it cornered this long (the next run that gains ends it). */
	private static final int CORNERED_TICKS = 200;
	/** Getting away from shooters, running or behind the shield: since when it last checked its gain on them (-1: not), and how far off it was then. */
	private int gainAt = -1;
	private Gap gainGap;

	/** How far off each of those it runs from was at a moment. */
	private record Gap(Map<Mob, Double> from) {
		static Gap of(List<Threat> threats) {
			Map<Mob, Double> from = new HashMap<>();
			threats.forEach(threat -> from.put(threat.mob(), threat.distance()));
			return new Gap(from);
		}

		/**
		 * How much further off, on average, those same ones still about are now: one that joined or fell out of the chase
		 * meanwhile is no step nearer or further. With none of them left, it got away from them.
		 */
		double gained(LocalPlayer player) {
			return from.entrySet().stream().filter(entry -> entry.getKey().isAlive() && !entry.getKey().isRemoved())
				.mapToDouble(entry -> entry.getKey().distanceTo(player) - entry.getValue()).average().orElse(SHIELD_WALK_GAIN);
		}
	}
	private int calmTicks;
	private boolean weaponChosen;
	private boolean fled;
	private Mob target;
	private final Map<Integer, Mob> hit = new HashMap<>();
	private final Map<String, Integer> killed = new LinkedHashMap<>();
	private final Map<Integer, Integer> ignoredUntil = new HashMap<>();
	private int clock;
	private double bestApproach;
	private int approachTicks;
	private boolean awaitingInwardLeg;
	private int runTicks;
	private BlockPos pillarBase;
	/** How high this engagement's pillar goes ({@link #pillarHeightFor}). */
	private int pillarHeight = PILLAR_HEIGHT;
	private int pillarTop;
	private int pillarStall;
	private boolean pillarDone;
	/** Came back down after a pillar fight, taking the pillar away. */
	private boolean descended;
	private int descendTicks;
	private boolean descendDigging;
	/** Digging in: the cell the feet were in when it began (the block overhead goes there), how far it is, ticks at that. */
	private BlockPos digBase;
	private DigStage digStage;
	private int digStageTicks;
	/** The block being dug or broken now; a block put beside the hole's top to set the one overhead against; what was dug. */
	private BlockPos digging;
	private BlockPos digSide;
	private final List<BlockState> dugOut = new ArrayList<>();
	private int digTries;
	private int digCalm;
	/** Sealed in its hole this engagement; came back up and filled it in. */
	private boolean dugIn;
	private boolean climbedOut;

	private enum DigStage { SIDE, DIG, CAP, IN, OUT_CAP, OUT_FILL, OUT_SIDE }
	private boolean fleeNav;
	private Vec3 fleeFrom;
	/** Toward the chasers when last seen; running continues away from there once they are out of range. */
	private Vec3 fleeAway;
	private int fleeCheck;
	private EatTask eat;
	private String ate;
	/** Items eaten after this fight (it eats on until health comes back); eaten while getting away, by item. */
	private int meals;
	private final Map<String, Integer> ateMidFight = new LinkedHashMap<>();
	/** The shield was looked for (and put in the off-hand) this engagement, for getting away; the engagement tick a shot was last due. */
	private boolean shieldReady;
	private int shotDueAt = -1000;
	/** The engagement tick a lunge was last seen coming ({@link #lunger}), and from what. */
	private int lungeAt = -1000;
	private Mob lungeFrom;
	private JsonObject lastEnded;
	private String escapeReason;
	private int escapeSafeTicks;
	private BlockPos escapeTarget;
	/** In water with shooters about: the way to the bank it makes for, and the engagement tick it was looked for. */
	private List<BlockPos> ashore;
	private int ashoreAt = NOT_LOOKED;
	private static final int NOT_LOOKED = -1000;
	private List<BlockPos> airRoute;
	/** Ticks of this escape; ticks of it under water with nothing to swim to or dig; the engagement tick of the last hurt. */
	private int escapeTicks;
	private int noWayTicks;
	private int lastHurtTick;
	/** How an air escape that handed back left things (its breath back where it is, or no way out), for the summary. */
	private String escapeNote;
	private JsonObject escapeWhere;
	/** Clock tick until which a new air escape waits for the air to run lower (or a hurt); the health then; no way out. */
	private int airHoldUntil;
	private float airHoldHealth;
	private boolean airHoldNoWay;
	private BlockPos lidDigging;
	private boolean shieldUp;
	/** The guardian's own bow (or crossbow) work: a draw in progress. */
	private final Archery archery = new Archery();
	/** This engagement: arrows shot at each kind of mob, what it took cover from, how often it had to get out of lava or fire mid-fight. */
	private final Map<String, Integer> shots = new LinkedHashMap<>();
	private final Set<String> tookCoverFrom = new java.util.LinkedHashSet<>();
	/** Blocks put up this engagement to wall itself in from shooters where it could not step off ({@link #wallOff}). */
	private int walled;
	private final Map<String, Integer> hazardsMidFight = new LinkedHashMap<>();
	private int coverTicks;
	/** Ran for cover and found none: handed back to the agent, and shooters out of reach leave the reflex alone until this clock tick. */
	private boolean coverFailed;
	private int handBackUntil;
	/** Mobs it could not get at (a gap, lava, a wall in the way), until this clock tick. */
	private final Map<Integer, Integer> outOfReachUntil = new HashMap<>();
	private int refusedTicks;
	/** Mobs that hurt the player this engagement, and shooters that aimed at it (they are at it between shots too). */
	private final Set<Integer> attackers = new java.util.HashSet<>();
	private final Set<Integer> aimers = new java.util.HashSet<>();
	/** Mobs that were at it when (and while) it got away this engagement: they count toward the pack while alive, until it got away. */
	private final Set<Integer> fledFrom = new java.util.HashSet<>();
	/** Mobs that are no monsters and hurt the player, and the clock tick they last did, for {@link #PROVOKED_TICKS} (outlives the engagement). */
	private final Map<Integer, Integer> provokedAt = new HashMap<>();
	/**
	 * Shooters seen at it (engaging: in sight and after it, or hurting it) and the clock tick last seen so, across
	 * engagements: once out of its sight they still count toward the pack for {@link #SHOOTER_MEMORY_TICKS}, and in the
	 * report for {@link #SHOOTER_REPORT_TICKS}, while alive and near.
	 */
	private final Map<Integer, Shooter> shooters = new HashMap<>();
	private record Shooter(Mob mob, int seenAt) {
	}
	/** Crossbow mobs in range: the clock tick each crossbow was seen to become loaded, or {@link #UNLOADED} or {@link #UNKNOWN}. */
	private final Map<Integer, Integer> loadedAt = new HashMap<>();
	private static final int UNLOADED = -1;
	private static final int UNKNOWN = Integer.MIN_VALUE;
	/**
	 * Shots seen leaving a mob (a projectile first seen near the mob that owns it): the clock tick of its last, and the
	 * shortest gap seen between two of its shots. A mob that keeps its weapon raised between throws (a trident held ready)
	 * shows nothing before the next: that comes at its own pace, no sooner than that gap after the last.
	 */
	private final Map<Integer, Integer> shotSeenAt = new HashMap<>();
	private final Map<Integer, Integer> shotGap = new HashMap<>();
	private final Set<Integer> projectilesSeen = new java.util.HashSet<>();
	/** Shots closer together than this (several loosed at once) are one shot. */
	private static final int SAME_SHOT_TICKS = 5;
	/**
	 * Up where no step takes it off ({@link #noWayOff}), as of the last scan; and the block it stood in when it found that
	 * so: still there, it still is, whatever it has walled itself in with since (a block put beside is no way down).
	 */
	private boolean stuckUp;
	private BlockPos stuckAt;
	/**
	 * On the ground, getting away from shooters on their feet that keep up with it (behind the shield it got no further
	 * off) with blocks to build with: the block it stands in, where it stands its ground behind the shield and walls itself
	 * in on their side between their shots ({@link #wallOff}) rather than run with its back to them. Kept while it stays in
	 * that block (a later fight there takes up where this one left off); null when not.
	 */
	private BlockPos standAt;
	/** Ticks standing its ground in a shooter's sight with nothing left to wall; stands taken this engagement. */
	private int standOpenTicks;
	private int stands;
	/** In their sight this long (between shots) with its walls up and nothing more to put, it runs again. */
	private static final int STAND_OPEN_TICKS = 40;
	/** Stands taken in one engagement, after which it runs as before. */
	private static final int STAND_TRIES = 3;
	/** Clock tick of the last block put up by {@link #wallOff}: a player's held right click puts one every 4 ticks. */
	private int wallPlacedAt = Integer.MIN_VALUE / 2;
	private static final int WALL_PLACE_TICKS = 4;
	private static final int SHOOTER_MEMORY_TICKS = 200;
	private static final int SHOOTER_REPORT_TICKS = 1200;
	/**
	 * Getting away from melee mobs that walk: a spot near it they can only come at from one side ({@link #holdSpot}), where it
	 * holds behind the shield; the way the shield faces there; the way there; the engagement tick it looks again; since when
	 * none came close; until when it runs as before instead.
	 */
	private BlockPos holdAt;
	private Vec3 holdFacing;
	private List<BlockPos> holdPath = List.of();
	private int holdCheckAt;
	private int holdQuietFrom;
	private int holdOffUntil;
	/** How many sides they can come at the spot from, and the blocks beside it they stand in to strike it, as last looked at. */
	private int holdWays;
	private List<BlockPos> holdGates = List.of();
	/** Blocks put in the way in to a spot held this engagement ({@link #closeGate}); the clock tick of the last. */
	private int gatesClosed;
	private int gateClosedAt = Integer.MIN_VALUE / 2;
	/** Where it last held them off this engagement, for the summary. */
	private BlockPos heldAt;
	/** Clock tick a worn shield was last swapped for a fresher one carried. */
	private int shieldSwapAt = Integer.MIN_VALUE / 2;
	/** Shooters it took cover from: left alone while idle, unless they hurt it again, until this clock tick (outlives the engagement). */
	private final Map<Integer, Integer> leftAloneUntil = new HashMap<>();
	/** Mobs it gave up on: until when, and how far away they were then (outlives the engagement). */
	private final Map<Integer, GivenUp> givenUp = new HashMap<>();
	private record GivenUp(int until, double distance) {
	}
	/** This engagement: the mobs it gave up on, where they were and why, for the report. */
	private final List<JsonObject> leftAlone = new ArrayList<>();
	/** Melee mobs and the clock tick they last swung an arm, as a player sees a blow coming or blocked. */
	private final Map<Integer, Integer> swungAt = new HashMap<>();
	private final Set<Integer> swinging = new java.util.HashSet<>();
	/** The clock tick of its last swing at a melee mob it holds a shield against: the shield comes down for a blow only between theirs, unless that starves it. */
	private int struckAt;
	private record HeelGuard(int foe, ItemStack shield, int raisedAt, int sampledAt, int blockedAt) {
	}
	private HeelGuard heelGuard;
	/** This engagement: where it was knocked off its pillar and by what, for the report. */
	private final List<String> knockedOff = new ArrayList<>();
	/**
	 * The flier (entity id) that last knocked it off a pillar, or -1, and the clock tick of that. A pillar keeps off what
	 * walks, not what flies: while it is about (for {@link #FLIER_MEMORY_TICKS}), the escape (by the agent's "either") is
	 * to run for cover rather than up another pillar.
	 */
	private int knockedOffByFlier = -1;
	private int knockedOffByFlierAt;
	private static final int FLIER_MEMORY_TICKS = 1200;
	/**
	 * Off its pillar (or its column) and not landed yet: whether it has left it, and what hurt it last as it did (the blow
	 * that knocked it off, not one that meets it as it lands among the mobs at the foot).
	 */
	private boolean offPillarNoted;
	private Entity offPillarBy;
	/** Pillars begun this engagement. */
	private int pillarTries;
	/** Running to get room for a pillar (see {@link #pillarWithRoom}), since this tick. */
	private boolean pillarWanted;
	private int pillarRoomFrom;
	/** Out of the lava or fire: the way on to a spot with none in or beside it, and how long it has been at that. */
	private List<BlockPos> clearRoute;
	private int clearTicks;
	private boolean clearFailed;
	private String clearWhy;
	/** Lava or fire still in or beside a cell the body stands in when the escape ended (no clear spot it could get to). */
	private BlockPos heatLeft;
	/** Whether the escape is from lava or fire (stand still once out) rather than water. */
	private boolean escapeHot;
	private List<BlockPos> escapeRoute;
	/** Out of the lava or fire but still alight: the way to water to put it out (or further from the heat), recomputed as it goes. */
	private List<BlockPos> fireRoute;
	/** The water it headed for to put the fire out, if any; the engagement tick it began standing still while the fire burned out. */
	private BlockPos fireWater;
	private int burnWaitFrom = -1;
	private int fireNextCheck;
	/** How the fire on it went out ("in the water at ..."), for the summary; set with {@link #fireWater}. */
	private String fireDoused;
	/** On the way into a cauldron of water from beside it: in the air then counts as out of the heat. */
	private boolean cauldronJump;
	/**
	 * Alight: whether there is a way to put it out near (looked at every few ticks while it burns), and after an escape
	 * that found none after all, the clock tick before which it is not looked for again.
	 */
	private boolean douseNear;
	private int douseCheckAt;
	private int douseHoldUntil;
	/** Water emptied from a carried bucket at the feet to put the fire out, still to be taken back up; ticks at that. */
	private BlockPos bucketWater;
	private int bucketTicks;
	/** Water from a bucket it could not take back up, for the report. */
	private BlockPos bucketLeft;
	/** {@link #hazardsMidFight} key for putting out the fire on it mid-fight. */
	private static final String ON_FIRE = "the fire on it";
	private final java.util.Set<Integer> itemsBefore = new java.util.HashSet<>();
	private boolean looted;
	private boolean lootFound;
	private boolean lootNav;
	private int lootTicks;

	Guardian(ActionRunner runner, EventLog events, boolean enabled) {
		this.runner = runner;
		this.events = events;
		this.enabled = enabled;
	}

	/** Whether the guardian has the body right now. Client thread. */
	boolean active() {
		return mode != Mode.IDLE;
	}

	/** Whether it has the body only to eat, standing (or hanging) where it is. Client thread. */
	boolean eating() {
		return mode == Mode.EAT;
	}

	/** One line for a refused action: what the guardian is busy with. */
	String describe() {
		String what = switch (mode) {
			case IDLE -> "idle";
			case FIGHT -> "fighting";
			case CREEPER -> "dealing with a creeper";
			case PILLAR -> "pillaring up to escape";
			case DIG -> digStage == DigStage.IN ? "dug in, waiting for them to go" : digStage.ordinal() > DigStage.IN.ordinal() ? "coming out of its hole" : "digging in to escape";
			case DESCEND -> "coming down from its pillar";
			case FLEE -> "running away";
			case COVER -> "taking cover";
			case LOOT -> "picking up the drops";
			case ESCAPE -> "getting to safety (" + escapeReason + ")";
			case EAT -> "eating";
		};
		return target != null && mode != Mode.EAT && mode != Mode.IDLE ? what + " (" + name(target) + ")" : what;
	}

	/** {@code guardian} for the status: what it is doing now and how the last engagement ended. */
	JsonObject status() {
		JsonObject json = new JsonObject();
		json.addProperty("enabled", enabled);
		json.addProperty("state", mode.name().toLowerCase(Locale.ROOT));
		if (mode != Mode.IDLE) {
			json.addProperty("doing", describe());
			json.addProperty("reason", reason);
		}
		if (lastEnded != null) {
			json.add("last", lastEnded.deepCopy());
		}
		// the agent's own settings (minecraft_reflexes), so they are a visible choice
		json.add("limits", Policy.toJson());
		json.add("habits", Habits.toJson());
		return json;
	}

	/**
	 * Forgets the past (the harness's {@code forget}, only while idle): how the last engagement ended, the shooters seen,
	 * the mobs left alone or out of reach, and a hand-back's hold on air. Returns whether there was a last engagement.
	 */
	boolean forget() {
		boolean had = lastEnded != null;
		lastEnded = null;
		kind = null;
		reason = null;
		defended.clear();
		gotAwayBecause = null;
		target = null;
		hit.clear();
		killed.clear();
		ignoredUntil.clear();
		shots.clear();
		tookCoverFrom.clear();
		hazardsMidFight.clear();
		knockedOffByFlier = -1;
		outOfReachUntil.clear();
		attackers.clear();
		aimers.clear();
		loadedAt.clear();
		fledFrom.clear();
		provokedAt.clear();
		shooters.clear();
		leftAloneUntil.clear();
		itemsBefore.clear();
		handBackUntil = 0;
		coverFailed = false;
		airHoldUntil = 0;
		airHoldNoWay = false;
		escapeNote = null;
		escapeWhere = null;
		ate = null;
		ateMidFight.clear();
		return had;
	}

	void tick(Minecraft mc) {
		clock++;
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.gameMode == null) {
			if (mode != Mode.IDLE) {
				finish(mc, null, "left the world");
			}
			return;
		}
		if (!enabled) {
			return;
		}
		if (player.isDeadOrDying()) {
			if (mode != Mode.IDLE) {
				finish(mc, player, "died");
			}
			return;
		}
		GameType gameType = mc.gameMode.getPlayerMode();
		if (gameType != GameType.SURVIVAL && gameType != GameType.ADVENTURE) {
			if (mode != Mode.IDLE) {
				finish(mc, player, "game mode changed");
			}
			return;
		}
		trackKills();
		if (airHoldUntil != 0 && (clock >= airHoldUntil || player.getHealth() < airHoldHealth)) {
			airHoldUntil = 0;
		}
		String hazard = hazard(player, mode != Mode.IDLE, airHoldUntil == 0 ? AIR_HAZARD : airHoldNoWay ? 0 : AIR_HAZARD_HELD);
		if (hazard == null && mode != Mode.ESCAPE && burning(player) && clock >= douseHoldUntil && douseNear(mc, player)) {
			// alight (a burning mob's blow, a burning arrow, a step through fire) with water near: a player puts it out at once,
			// mid-fight too, rather than burn for seconds more
			hazard = "on fire";
		}
		if (hazard != null && mode != Mode.ESCAPE) {
			// lava, fire or running out of air comes before anything else, a fight included: at once, whatever it was doing
			if (mode == Mode.IDLE) {
				begin(mc, player, "escape", hazard, List.of());
			} else {
				stopNav();
				release(mc);
				lowerShield(mc, player);
				stopDrawing(mc, player);
				if (eat != null) {
					eat.stop(mc);
					eat = null;
				}
				hazardsMidFight.merge(hazard.equals("running out of air") ? "water" : hazard.contains("harmful cloud") ? "a harmful cloud" : hazard.equals("on fire") ? ON_FIRE
					: hazard.contains("fire") ? "fire" : "lava", 1, Integer::sum);
				PiAgentClient.LOG.info("pi-agent guardian: {} mid-fight, getting out first", hazard);
			}
			mode = Mode.ESCAPE;
			escapeReason = hazard;
			escapeHot = !hazard.equals("running out of air");
			afloatTicks = 0;
			escapeSafeTicks = 0;
			escapeTicks = 0;
			noWayTicks = 0;
			lastHurtTick = -HURT_RECENT_TICKS;
			escapeTarget = null;
			escapeRoute = null;
			airRoute = null;
			fireRoute = null;
			fireWater = null;
			fireDoused = null;
			cauldronJump = false;
			burnWaitFrom = -1;
			fireNextCheck = 0;
			clearRoute = null;
			clearTicks = 0;
			clearFailed = false;
			heatLeft = null;
			return;
		}
		List<Threat> threats = scan(mc.level, player);
		watchSwings(threats);
		if (mode == Mode.IDLE) {
			if (clock % ARMOR_CHECK_TICKS == 0) {
				wearBestArmor(mc, player);
			}
			List<Threat> engaging = engaging(threats, player);
			if (!engaging.isEmpty()) {
				stopStepping(mc);
				begin(mc, player, "fight", describeThreat(engaging.get(0)), engaging);
			} else if (stepOffPricks(mc, player)) {
				return;
			} else if (player.getFoodData().getFoodLevel() <= Habits.eatAtFood && Inventories.bestFood(player) >= 0 && nearest(threats) > CHASE_RADIUS) {
				// a hunger that can wait (fed enough to sprint, not badly hurt) does not end the agent's action: a walk, a
				// collection or a build stops for the meal and is taken up again where it was; anything else ends first
				boolean urgent = player.getFoodData().getFoodLevel() <= SPRINT_FOOD || player.getHealth() <= URGENT_MEAL_HEALTH;
				ActionRunner.MealFit fit = urgent ? ActionRunner.MealFit.FREE : runner.mealFit();
				if (fit == ActionRunner.MealFit.WAIT) {
					return;
				}
				mealPause = fit == ActionRunner.MealFit.PAUSE;
				begin(mc, player, "eat", "hungry (food " + player.getFoodData().getFoodLevel() + "/20)", List.of());
				startEating(mc);
			}
			return;
		}
		ticks++;
		float now = player.getHealth();
		boolean hitHard = false;
		if (now < lastHealth) {
			hardestHit = Math.max(hardestHit, lastHealth - now);
			hitHard = true;
			lastHurtTick = ticks;
			logHit(player, lastHealth - now);
		}
		lastHealth = now;
		if (hitHard && mode == Mode.FIGHT || hitHard && mode == Mode.CREEPER) {
			// a hit just landed: decide again now rather than at the next replan
			List<Threat> hitBy = engaging(scan(mc.level, player), player);
			if (!hitBy.isEmpty()) {
				replan(mc, player, hitBy);
			}
		}
		if (System.nanoTime() - startedNanos > MAX_ENGAGEMENT_NANOS) {
			if (mode == Mode.ESCAPE && !escapeHot) {
				holdAir(player, false);
			}
			if (kind.equals("fight") && mode != Mode.ESCAPE) {
				// still there after all that: not taken up again straight away (it would be the same fight over again)
				for (Threat threat : engaging(threats, player)) {
					leaveAlone(player, threat.mob(), "still there when the fight ran out of time");
				}
			}
			finish(mc, player, "gave up");
			return;
		}
		if (mode != Mode.FIGHT && mode != Mode.COVER && mode != Mode.FLEE && mode != Mode.PILLAR && mode != Mode.DIG) {
			lowerShield(mc, player);
		}
		if (mode != Mode.FIGHT) {
			stopDrawing(mc, player);
		}
		if (mode == Mode.ESCAPE) {
			tickEscape(mc, player);
			return;
		}
		if (mode == Mode.LOOT) {
			tickLoot(mc, player, threats);
			return;
		}
		if (mode == Mode.EAT) {
			tickEat(mc, player, threats);
			return;
		}
		if (mode == Mode.DESCEND) {
			if (!engaging(threats, player).isEmpty()) {
				// back to the fight; whatever is left of the pillar still helps
				stopDescendDig(mc);
				mode = Mode.PILLAR;
				calmTicks = 0;
				replan(mc, player, engaging(threats, player));
				return;
			}
			tickDescend(mc, player);
			return;
		}
		List<Threat> engaging = engaging(threats, player);
		noteDefense(engaging);
		if (mode == Mode.DIG) {
			tickDig(mc, player, threats, engaging);
			return;
		}
		if (engaging.isEmpty()) {
			if (mode == Mode.PILLAR && !pillarDone) {
				tickPillar(mc, player, engaging);
				return;
			}
			lowerShield(mc, player);
			if (eat != null) {
				// a meal begun while getting away is finished first
				stopNav();
				eatInFlight(mc, player, mode == Mode.FLEE ? fleeAway : null);
				return;
			}
			if (mode == Mode.FLEE && fleeAway != null && standAt == null && holdAt == null) {
				// keep the pace up while the chasers fall behind: stopping at the edge lets them close straight back in
				stopNav();
				runAway(mc, player, fleeAway);
			} else {
				release(mc);
				stopNav();
			}
			if (++calmTicks >= CALM_TICKS) {
				afterFight(mc, player);
			}
			return;
		}
		calmTicks = 0;
		if (ticks == 1 || ticks % REPLAN_TICKS == 0) {
			replan(mc, player, engaging);
		}
		switch (mode) {
			case FIGHT, CREEPER -> tickFight(mc, player, engaging);
			case PILLAR -> tickPillar(mc, player, engaging);
			case FLEE, COVER -> tickFlee(mc, player, engaging);
			default -> {
			}
		}
	}

	// ---- sensing ----------------------------------------------------------------------------------------------------

	/** {@code defending}: the player the mob is going for, when that is a friend rather than this player. */
	/**
	 * {@code unreachable}: a melee mob that cannot reach the player (below it on a pillar); {@code outOfReach}: one the
	 * player cannot reach to hit (flying, or up where no step gets it within arm's length).
	 */
	private record Threat(Mob mob, double distance, boolean creeper, boolean ranged, boolean hurtUs, boolean unreachable, String defending, boolean outOfReach) {
	}

	/** Other players this close to the player are friends it stands up for. */
	private static final double FRIEND_RADIUS = 16;
	/** A hostile mob this close to a friend (and after someone) is going for them. */
	private static final double DEFEND_RADIUS = 4;
	private final Map<Integer, Threat> defended = new LinkedHashMap<>();

	private void noteDefense(List<Threat> engaging) {
		for (Threat threat : engaging) {
			if (threat.defending() != null) defended.put(threat.mob().getId(), threat);
		}
	}

	/** An attacker's aggression flag can drop between blows even as it keeps striking the same friend. */
	private boolean stillStriking(Mob mob, Player friend) {
		Threat seen = defended.get(mob.getId());
		if (mode == Mode.IDLE || seen == null || seen.mob() != mob || !friend.getGameProfile().name().equals(seen.defending())) {
			return false;
		}
		Integer at = swungAt.get(mob.getId());
		return mob.isSwinging() || (at != null && clock - at <= BLOW_TICKS);
	}

	private List<Threat> scan(ClientLevel level, LocalPlayer player) {
		Entity attacker = attacker(player);
		List<Player> friends = new ArrayList<>();
		for (Player other : level.players()) {
			if (Habits.defendPlayers && other != player && other.isAlive() && !other.isSpectator() && !other.isCreative() && other.distanceTo(player) <= FRIEND_RADIUS) {
				friends.add(other);
			}
		}
		if (attacker != null && mode != Mode.IDLE) {
			attackers.add(attacker.getId());
		}
		if (attacker != null && !(attacker instanceof Enemy)) {
			provokedAt.put(attacker.getId(), clock);
		}
		if (mode != Mode.IDLE) {
			provokedAt.replaceAll((id, at) -> level.getEntity(id) instanceof Mob mob && mob.isAlive() && mob.isAggressive() && mob.distanceTo(player) <= STILL_AT_IT_RADIUS ? clock : at);
		}
		provokedAt.values().removeIf(at -> clock - at > PROVOKED_TICKS);
		List<Threat> threats = new ArrayList<>();
		Set<Integer> crossbows = new java.util.HashSet<>();
		// a shooter that hurt it (or aimed at it) counts from further away: some shoot from 60 blocks
		double radius = attackers.isEmpty() && aimers.isEmpty() && attacker == null ? SCAN_RADIUS : ATTACKER_RADIUS;
		// shut in by blocks all round (dug in under a block overhead): nothing's blow gets at it
		boolean sealed = sealedIn(level, player);
		if (noWayOff(level, player)) {
			stuckAt = standingIn(player);
		} else if (stuckAt != null) {
			BlockPos at = standingIn(player);
			if (at.getX() != stuckAt.getX() || at.getZ() != stuckAt.getZ() || at.getY() < stuckAt.getY() || at.getY() > stuckAt.getY() + 1) {
				stuckAt = null;
			}
		}
		stuckUp = stuckAt != null;
		if (standAt != null) {
			BlockPos at = standingIn(player);
			if (at.getX() != standAt.getX() || at.getZ() != standAt.getZ() || Math.abs(at.getY() - standAt.getY()) > 1) {
				standAt = null;
			}
		}
		watchShots(level, player);
		for (Mob mob : level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(radius), m -> m.isAlive() && (m instanceof Enemy || provokedAt.containsKey(m.getId())))) {
			if (mob.getMainHandItem().is(Items.CROSSBOW)) {
				crossbows.add(mob.getId());
				watchCrossbow(mob);
			}
			double distance = mob.distanceTo(player);
			if (distance > SCAN_RADIUS && (distance > ATTACKER_RADIUS || mob != attacker && !attackers.contains(mob.getId()) && !aimers.contains(mob.getId()))) {
				continue;
			}
			boolean hurtUs = mob == attacker;
			if (!hurtUs && !hostileNow(mob)) {
				continue;
			}
			boolean creeper = mob instanceof Creeper;
			boolean ranged = isRanged(mob);
			// a melee mob's attack reaches sideways only: from below it cannot hit a player standing on a pillar, unless what it
			// holds thrusts (a spear: its reach goes up as well; a charge at the pillar's foot struck its top from 3 below)
			boolean unreachable = !ranged && !creeper && (sealed || mob.getBoundingBox().maxY <= player.getBoundingBox().minY + 0.05 && !thrustReaches(mob, player));
			String defending = null;
			if (!hurtUs && !ranged && mob instanceof Enemy) {
				for (Player friend : friends) {
					if (mob.distanceTo(friend) <= DEFEND_RADIUS && mob.distanceTo(friend) < distance
						&& (creeper || mob.isAggressive() || stillStriking(mob, friend))) {
						defending = friend.getGameProfile().name();
						break;
					}
				}
			}
			threats.add(new Threat(mob, distance, creeper, ranged, hurtUs, unreachable, defending, outOfReach(level, player, mob)));
		}
		// one out of sight may shoot and load again unseen: what was seen of it no longer holds
		loadedAt.keySet().retainAll(crossbows);
		threats.sort((a, b) -> Double.compare(a.distance(), b.distance()));
		return threats;
	}

	/**
	 * Notes when a crossbow mob's crossbow was seen to become loaded (seen unloaded, then loaded): it holds a loaded
	 * crossbow at least {@link #CROSSBOW_HOLD_TICKS} before it shoots. One first seen already loaded may shoot at once.
	 */
	private void watchCrossbow(Mob mob) {
		if (!CrossbowItem.isCharged(mob.getMainHandItem())) {
			loadedAt.put(mob.getId(), UNLOADED);
		} else if (loadedAt.getOrDefault(mob.getId(), UNKNOWN) == UNLOADED) {
			loadedAt.put(mob.getId(), clock);
		} else {
			loadedAt.putIfAbsent(mob.getId(), UNKNOWN);
		}
	}

	/**
	 * {@link #ticksToShot}, knowing more of a loaded crossbow: one seen being loaded {@code n} ticks ago cannot shoot for
	 * another {@link #CROSSBOW_HOLD_TICKS} minus {@code n}. One that has kept its weapon raised since its last shot (a
	 * trident held ready between throws: it looks ready all along) shoots at its own pace: not before the shortest gap
	 * seen between its shots has passed since the last ({@link #watchShots}).
	 */
	private int shotIn(Mob mob) {
		int ticks = ticksToShot(mob);
		int loaded = loadedAt.getOrDefault(mob.getId(), UNKNOWN);
		if (ticks == 0 && mob.getMainHandItem().is(Items.CROSSBOW) && loaded != UNKNOWN && loaded != UNLOADED) {
			return Math.max(0, CROSSBOW_HOLD_TICKS - (clock - loaded));
		}
		if (ticks == 0 && paced(mob)) {
			return Math.max(0, shotSeenAt.get(mob.getId()) + shotGap.get(mob.getId()) - clock);
		}
		return ticks;
	}

	/** Whether its next shot can be told from its pace alone: raised since its last shot, with a gap between two of them seen. */
	private boolean paced(Mob mob) {
		Integer last = shotSeenAt.get(mob.getId());
		return last != null && shotGap.containsKey(mob.getId()) && mob.isUsingItem() && mob.getTicksUsingItem() > clock - last;
	}

	/** Notes the shots leaving mobs about ({@link #shotSeenAt}, {@link #shotGap}), as a player sees each one go. */
	private void watchShots(ClientLevel level, LocalPlayer player) {
		for (Projectile projectile : level.getEntitiesOfClass(Projectile.class, player.getBoundingBox().inflate(ATTACKER_RADIUS), Entity::isAlive)) {
			if (!projectilesSeen.add(projectile.getId())) {
				continue;
			}
			// just loosed: first seen within a few blocks of its owner (one flying in from further off was loosed out of sight)
			if (projectile.getOwner() instanceof Mob owner && projectile.distanceTo(owner) < 4) {
				Integer last = shotSeenAt.get(owner.getId());
				if (last != null && clock - last < SAME_SHOT_TICKS) {
					continue;
				}
				shotSeenAt.put(owner.getId(), clock);
				if (last != null) {
					shotGap.merge(owner.getId(), clock - last, Math::min);
				}
			}
		}
		if (clock % 100 == 0) {
			projectilesSeen.removeIf(id -> level.getEntity(id) == null);
			shotSeenAt.keySet().removeIf(id -> !(level.getEntity(id) instanceof Mob mob) || !mob.isAlive());
			shotGap.keySet().retainAll(shotSeenAt.keySet());
		}
	}

	/** The mob behind the latest damage (the archer for an arrow), within the last two seconds. */
	private static Entity attacker(LocalPlayer player) {
		DamageSource source = player.getLastDamageSource();
		Entity entity = source == null ? null : source.getEntity();
		return entity instanceof Mob ? entity : null;
	}

	/**
	 * Neutral mobs count only once provoked: an angry enderman, an aggressive piglin or spider; a mob that is no monster
	 * only once it hurt the player (within {@link #PROVOKED_TICKS}) and while it is still at it: aggressive, or a shooter
	 * that hurt it this engagement.
	 */
	private boolean hostileNow(Mob mob) {
		if (!(mob instanceof Enemy)) {
			return provokedAt.containsKey(mob.getId()) && (mob.isAggressive() || isRanged(mob) && attackers.contains(mob.getId()));
		}
		if (mob instanceof Enderman enderman) {
			return enderman.isCreepy();
		}
		if (mob instanceof ZombifiedPiglin || mob instanceof Piglin || mob instanceof Spider) {
			return mob.isAggressive();
		}
		return true;
	}

	private static boolean isRanged(Mob mob) {
		ItemStack held = mob.getMainHandItem();
		return held.is(Items.BOW) || held.is(Items.CROSSBOW) || held.is(Items.TRIDENT) || RANGED.contains(EntityType.getKey(mob.getType()).toString());
	}

	/** Holds a weapon it charges with (a spear): lowered and coming on, its thrust strikes as hard as it comes fast. */
	private static boolean chargeArmed(Mob mob) {
		return mob.getMainHandItem().has(DataComponents.KINETIC_WEAPON);
	}

	/**
	 * How far a charge weapon's thrust reaches from the mob's eyes, in any direction (up at a pillar's top too), by the
	 * weapon's own reach as the game gives it to mobs; 0 for anything else (an arm's or a sword's blow reaches only
	 * sideways, about a block past its body).
	 */
	private static double thrustReach(Mob mob) {
		if (!chargeArmed(mob)) {
			return 0;
		}
		AttackRange range = mob.getMainHandItem().get(DataComponents.ATTACK_RANGE);
		return range == null ? 3.0 : range.effectiveMaxRange(mob) + range.hitboxMargin();
	}

	/** Whether its thrust gets at the player's body from where it is, at the top of a jump. */
	private static boolean thrustReaches(Mob mob, LocalPlayer player) {
		double reach = thrustReach(mob);
		return reach > 0 && Math.sqrt(player.getBoundingBox().distanceToSqr(mob.getEyePosition().add(0, MOB_JUMP, 0))) <= reach;
	}

	/** How fast (blocks a second) the player goes toward the mob, from where it was a tick ago; negative going away. */
	private static double movingToward(LocalPlayer player, Mob mob) {
		Vec3 to = mob.position().subtract(player.position()).multiply(1, 0, 1);
		return to.lengthSqr() < 1e-6 ? 0 : player.position().subtract(player.xo, player.yo, player.zo).multiply(1, 0, 1).dot(to.normalize()) * 20;
	}

	/** How fast (blocks a second) the mob comes nearer the player, from where it was a tick ago; negative going away. */
	private static double closing(Mob mob, LocalPlayer player) {
		Vec3 to = player.position().subtract(mob.position()).multiply(1, 0, 1);
		if (to.lengthSqr() < 1e-6) {
			return 0;
		}
		return mob.position().subtract(mob.xo, mob.yo, mob.zo).multiply(1, 0, 1).dot(to.normalize()) * 20;
	}

	/**
	 * The nearest mob lunging at it: a charge weapon lowered, coming on (a thrust only hurts that way), near enough that
	 * a shield raised later would be too late: within its thrust's reach by the time a shield raised now blocks
	 * ({@link #LUNGE_LEAD_TICKS}, at its speed, or {@link #LUNGE_SPEED} if it is only setting off). Null for none.
	 */
	private static Mob lunger(List<Threat> engaging, LocalPlayer player) {
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (threat.ranged() || threat.creeper() || threat.unreachable() || !mob.isUsingItem() || !chargeArmed(mob)) {
				continue;
			}
			double closing = closing(mob, player);
			double flat = mob.position().subtract(player.position()).horizontalDistance();
			double thrust = mob.getBbWidth() / 2 + player.getBbWidth() / 2 + thrustReach(mob);
			// within its thrust's reach, it is a danger until plainly drawing back (what the client sees of its speed lags the server's)
			boolean coming = flat <= thrust + LUNGE_MIN_SPEED ? closing > -LUNGE_MIN_SPEED
				: closing >= LUNGE_MIN_SPEED && flat <= thrust + Math.max(closing, LUNGE_SPEED) * LUNGE_LEAD_TICKS / 20.0;
			if (coming) {
				return mob;
			}
		}
		return null;
	}

	/** A lunge closing in slower than this (blocks a second) does no harm: a thrust's force comes from its speed. */
	private static final double LUNGE_MIN_SPEED = 0.5;
	/** A charge comes on at about this speed (blocks a second) once under way. */
	private static final double LUNGE_SPEED = 5;
	/** A lunge due within this many ticks: the shield goes up (it blocks a quarter of a second after it is raised). */
	private static final int LUNGE_LEAD_TICKS = 10;

	/**
	 * How soon, at the earliest, a shooter can loose its next shot, in ticks, as a player can tell by looking at it: a
	 * crossbow is loaded for over a second and held loaded a second or more before it is shot; a bow or trident is
	 * drawn for a second; one that shoots without a weapon in hand lights up first.
	 */
	static int ticksToShot(Mob mob) {
		ItemStack held = mob.getMainHandItem();
		if (held.is(Items.CROSSBOW)) {
			if (CrossbowItem.isCharged(held)) {
				return 0;
			}
			int load = CrossbowItem.getChargeDuration(held, mob);
			return (mob.isUsingItem() ? Math.max(0, load - mob.getTicksUsingItem()) : load) + CROSSBOW_HOLD_TICKS;
		}
		if (held.is(Items.BOW) || held.is(Items.TRIDENT)) {
			return mob.isUsingItem() ? Math.max(0, DRAW_TICKS - mob.getTicksUsingItem()) : DRAW_TICKS;
		}
		return mob.isOnFire() ? 0 : DRAW_TICKS;
	}

	/**
	 * A shooter loading, drawing or holding a loaded weapon (or, one that shoots without a weapon, lit up to fire) with
	 * its head turned to the player, which it can see: aiming at it.
	 */
	private static boolean aimingAt(Mob mob, LocalPlayer player) {
		ItemStack held = mob.getMainHandItem();
		boolean ready = held.is(Items.CROSSBOW) ? CrossbowItem.isCharged(held) || mob.isUsingItem()
			: held.is(Items.BOW) || held.is(Items.TRIDENT) ? mob.isUsingItem() : ticksToShot(mob) == 0;
		if (!ready) {
			return false;
		}
		Vec3 to = player.getEyePosition().subtract(mob.getEyePosition());
		float yaw = (float)(Mth.atan2(to.z, to.x) * Mth.RAD_TO_DEG) - 90.0F;
		return Math.abs(Mth.wrapDegrees(yaw - mob.getYHeadRot())) <= AIM_DEGREES && mob.hasLineOfSight(player);
	}

	/**
	 * Whether a hit cannot get at the mob from where it can go: not within arm's length now, and flying (nothing to stand
	 * on under it), or right up above where no step brings it within reach (a pillar, a ledge), or found out of reach
	 * while closing in (lava or a drop in the way, no way nearer).
	 */
	private boolean outOfReach(ClientLevel level, LocalPlayer player, Mob mob) {
		double reach = player.entityInteractionRange() - 0.25;
		if (Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition())) <= reach) {
			return false;
		}
		Integer until = outOfReachUntil.get(mob.getId());
		if (until != null && until > clock) {
			return true;
		}
		if (stuckUp) {
			// up where no step takes it off (its pillar's top): nothing out of arm's length can be closed in on from here
			return true;
		}
		double above = mob.getBoundingBox().minY - player.getY();
		double flat = mob.position().subtract(player.position()).horizontalDistance();
		if (hovering(level, mob) || above > player.getEyeHeight() + reach - 0.3 && flat < 4) {
			// it stays so a while (a flier dips, the player backs away from the pillar): no flip-flopping between chasing and not
			outOfReachUntil.put(mob.getId(), clock + IGNORE_TICKS);
			return true;
		}
		return false;
	}

	/** In the air with nothing to stand on within two blocks under it: a flier, not a mob jumping. */
	static boolean hovering(ClientLevel level, Entity mob) {
		if (mob.onGround() || mob.isInWater() || mob.isInLava() || mob.isPassenger() || mob instanceof net.minecraft.world.entity.LivingEntity living && living.onClimbable()) {
			return false;
		}
		net.minecraft.world.phys.AABB box = mob.getBoundingBox();
		int fromY = Mth.floor(box.minY - 1.0e-4);
		for (double x : new double[] {box.minX + 0.05, (box.minX + box.maxX) / 2, box.maxX - 0.05}) {
			for (double z : new double[] {box.minZ + 0.05, (box.minZ + box.maxZ) / 2, box.maxZ - 0.05}) {
				for (int y = fromY; y >= fromY - 2; y--) {
					BlockPos pos = BlockPos.containing(x, y, z);
					BlockState state = level.getBlockState(pos);
					if (!state.getCollisionShape(level, pos).isEmpty() || !state.getFluidState().isEmpty()) {
						return false;
					}
				}
			}
		}
		return true;
	}

	private List<Threat> engaging(List<Threat> threats, LocalPlayer player) {
		double chase = mode == Mode.FLEE ? FLEE_CLEAR_RADIUS : CHASE_RADIUS;
		List<Threat> result = new ArrayList<>();
		for (Threat threat : threats) {
			Integer until = ignoredUntil.get(threat.mob().getId());
			if (until != null && until > clock && !threat.hurtUs()) {
				continue;
			}
			GivenUp given = givenUp.get(threat.mob().getId());
			if (given != null) {
				// one it gave up on stays given up until it comes for the player after all
				boolean back = threat.hurtUs() || given.until() <= clock || threat.distance() <= given.distance() - GIVEN_UP_NEARER
					|| threat.mob() instanceof Creeper creeper && lit(creeper);
				if (!back) {
					continue;
				}
				givenUp.remove(threat.mob().getId());
			}
			Integer alone = leftAloneUntil.get(threat.mob().getId());
			if (mode == Mode.IDLE && threat.outOfReach() && threat.ranged() && handBackUntil > clock) {
				continue;
			}
			if (mode == Mode.IDLE && alone != null && alone > clock && !threat.hurtUs()) {
				// it took cover from this one and handed back: the agent decides what to do about it now
				continue;
			}
			boolean engages;
			if (threat.defending() != null) {
				// standing up for a friend: a mob on them is this player's fight too (if it can be got at)
				engages = threat.creeper() || !threat.unreachable();
			} else if (threat.creeper()) {
				engages = threat.distance() <= CREEPER_RADIUS;
			} else if (threat.ranged()) {
				// one that shot at it this engagement is still at it while it can see the player (not every shooter shows aggression,
				// and a crossbow is aimed without it)
				if (mode != Mode.IDLE && aimingAt(threat.mob(), player)) {
					aimers.add(threat.mob().getId());
				}
				engages = threat.hurtUs() || ((threat.mob().isAggressive() || attackers.contains(threat.mob().getId()) || aimers.contains(threat.mob().getId())
					|| aimingAt(threat.mob(), player)) && player.hasLineOfSight(threat.mob()));
			} else {
				// an angry enderman below its feet cannot strike it, but one within reach of a sword is still at it: struck from above
				boolean struckFromAbove = threat.unreachable() && threat.mob() instanceof Enderman && player.hasLineOfSight(threat.mob())
					&& Math.sqrt(threat.mob().getBoundingBox().distanceToSqr(player.getEyePosition())) <= player.entityInteractionRange() - 0.25;
				engages = (!threat.unreachable() || struckFromAbove)
					&& (threat.hurtUs() || threat.distance() <= CONTACT_RADIUS
						|| (threat.mob().isAggressive() && threat.distance() <= (chargeArmed(threat.mob()) ? Math.max(chase, CHARGE_RADIUS) : chase))
						// an enderman hit this fight that stands still (looked at, it freezes) is still in it
						|| threat.mob() instanceof Enderman && hit.containsKey(threat.mob().getId()) && threat.distance() <= chase);
			}
			if (engages) {
				result.add(threat);
				if (threat.ranged()) {
					shooters.put(threat.mob().getId(), new Shooter(threat.mob(), clock));
				}
			}
		}
		return result;
	}

	/**
	 * Shooters that were at it within {@code ticks}, still alive and within {@link #ATTACKER_RADIUS}, that are not among
	 * {@code engaging} (out of its sight now, or between shots).
	 */
	private List<Mob> recentShooters(List<Threat> engaging, LocalPlayer player, int ticks) {
		shooters.values().removeIf(shooter -> !shooter.mob().isAlive() || shooter.mob().isRemoved() || clock - shooter.seenAt() > SHOOTER_REPORT_TICKS);
		Set<Integer> now = new java.util.HashSet<>();
		engaging.forEach(threat -> now.add(threat.mob().getId()));
		List<Mob> result = new ArrayList<>();
		for (Shooter shooter : shooters.values()) {
			if (!now.contains(shooter.mob().getId()) && clock - shooter.seenAt() <= ticks && shooter.mob().distanceTo(player) <= ATTACKER_RADIUS) {
				result.add(shooter.mob());
			}
		}
		return result;
	}

	private static double nearest(List<Threat> threats) {
		return threats.isEmpty() ? Double.MAX_VALUE : threats.get(0).distance();
	}

	// ---- engagement -------------------------------------------------------------------------------------------------

	private void begin(Minecraft mc, LocalPlayer player, String kind, String reason, List<Threat> engaging) {
		this.kind = kind;
		this.reason = reason;
		defended.clear();
		noteDefense(engaging);
		mode = kind.equals("eat") ? Mode.EAT : kind.equals("escape") ? Mode.ESCAPE : Mode.FIGHT;
		startedNanos = System.nanoTime();
		startHealth = player.getHealth();
		gotAwayBecause = null;
		lastHealth = player.getHealth();
		hardestHit = 0;
		ticks = 0;
		corneredUntil = 0;
		breakOutAt = -1;
		calmTicks = 0;
		weaponChosen = false;
		fled = false;
		target = null;
		hit.clear();
		killed.clear();
		ignoredUntil.clear();
		runTicks = 0;
		pillarBase = null;
		pillarDone = false;
		offPillarNoted = false;
		offPillarBy = null;
		descended = false;
		descendTicks = 0;
		digBase = null;
		digging = null;
		digSide = null;
		dugOut.clear();
		digTries = 0;
		dugIn = false;
		climbedOut = false;
		fleeNav = false;
		eat = null;
		ate = null;
		meals = 0;
		ateMidFight.clear();
		shieldReady = false;
		shotDueAt = -1000;
		lungeAt = -1000;
		lungeFrom = null;
		looted = false;
		lootFound = false;
		lootNav = false;
		itemsBefore.clear();
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(SCAN_RADIUS), ItemEntity::isAlive)) {
			itemsBefore.add(item.getId());
		}
		bestApproach = Double.MAX_VALUE;
		approachTicks = 0;
		awaitingInwardLeg = false;
		shots.clear();
		tookCoverFrom.clear();
		walled = 0;
		stands = 0;
		standOpenTicks = 0;
		hazardsMidFight.clear();
		outOfReachUntil.clear();
		refusedTicks = 0;
		attackers.clear();
		aimers.clear();
		fledFrom.clear();
		coverTicks = 0;
		coverFailed = false;
		escapeNote = null;
		escapeWhere = null;
		fireRoute = null;
		fireWater = null;
		fireDoused = null;
		cauldronJump = false;
		bucketLeft = null;
		burnWaitFrom = -1;
		fireNextCheck = 0;
		clearRoute = null;
		clearTicks = 0;
		clearFailed = false;
		heatLeft = null;
		leftAlone.clear();
		knockedOff.clear();
		pillarTries = 0;
		pillarWanted = false;
		holdAt = null;
		holdPath = List.of();
		holdCheckAt = 0;
		holdOffUntil = 0;
		heldAt = null;
		gatesClosed = 0;
		holdGates = List.of();
		aloftSince.clear();
		struckAt = clock;
		givenUp.values().removeIf(given -> given.until() <= clock);
		Inventories.closeContainer(player);
		String why = kind.equals("eat") ? "stopped to eat: " + reason : kind.equals("escape") ? "had to get to safety: " + reason : "had to defend itself: " + reason;
		boolean pause = mealPause && kind.equals("eat");
		mealPause = false;
		String interrupted = pause ? runner.pauseForMeal(mc, why) : runner.interruptForGuardian(mc, why);
		JsonObject event = new JsonObject();
		event.addProperty("kind", kind);
		event.addProperty("reason", reason);
		event.addProperty("health", player.getHealth());
		event.addProperty("food", player.getFoodData().getFoodLevel());
		event.add("threats", threatsJson(engaging));
		if (interrupted != null) {
			event.addProperty(pause ? "paused" : "interrupted", interrupted);
		}
		events.add("guardian_started", event);
		PiAgentClient.LOG.info("pi-agent guardian: {} ({})", kind, reason);
	}

	private void replan(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		// a pillar keeps melee mobs off, not arrows or tridents
		boolean shotAt = engaging.stream().anyMatch(threat -> threat.ranged() && !threat.unreachable());
		if (mode == Mode.PILLAR) {
			if (shotAt && engaging.stream().anyMatch(threat -> threat.ranged() && threat.hurtUs())) {
				startFlee();
			}
			return;
		}
		int melee = 0;
		int pack = 0;
		for (Threat threat : engaging) {
			if (!threat.creeper() && !threat.ranged()) {
				melee++;
			}
			if (!threat.creeper()) {
				pack++;
			}
		}
		// shooters that were at it a moment ago are still there out of its sight, and shoot again wherever they see it
		List<Mob> hiddenShooters = recentShooters(engaging, player, SHOOTER_MEMORY_TICKS);
		int hidden = hiddenShooters.size();
		pack += hidden;
		shotAt |= hidden > 0;
		// and what it is getting away from is still on its heels when it falls out of range: turning to fight the one left in
		// range only runs it back into the rest, and one that fell far behind or gave up meanwhile comes back on the way to
		// that fight. So the pack it got away from counts, while alive, until it has got away (nothing at it for a while)
		int behind = 0;
		Set<Integer> counted = new java.util.HashSet<>();
		engaging.forEach(threat -> counted.add(threat.mob().getId()));
		hiddenShooters.forEach(mob -> counted.add(mob.getId()));
		for (int id : fledFrom) {
			if (!counted.contains(id) && mc.level.getEntity(id) instanceof Mob mob && mob.isAlive() && !(mob instanceof Creeper)) {
				behind++;
			}
		}
		pack += behind;
		boolean armed = Inventories.armed(player);
		float health = player.getHealth();
		// a pack counts archers and trident throwers too: five drowned are a pack whatever they hold
		// an arrow or a trident takes up to 8: at 10 or less, being shot at is a reason to get away
		// the agent's thresholds; an unarmed body cannot hold off two at once whatever the settings
		// and two more hits as hard as the hardest so far would kill: get away while it still can
		boolean twoHitsFromDeath = Policy.fleeWhenTwoHitsFromDeath && hardestHit >= 3 && health <= 2 * hardestHit;
		String why = health <= Policy.fleeAtHealth ? "health " + Math.round(health) + " at or below your limit " + Policy.fleeAtHealth
			: shotAt && health <= Policy.fleeWhenShotAtHealth ? "shot at with health " + Math.round(health) + " (your limit " + Policy.fleeWhenShotAtHealth + ")"
			: pack >= Policy.fleeFromPackOf ? pack + " hostile mobs at once" + (hidden > 0 ? " (" + hidden + " of them shooting from out of sight)" : "")
				+ (behind > 0 ? " (" + behind + " of them it is getting away from)" : "") + " (your limit " + Policy.fleeFromPackOf + ")"
			: twoHitsFromDeath ? "two more hits like the hardest so far (" + Math.round(hardestHit) + ") would kill (fleeWhenTwoHitsFromDeath)"
			: !armed && melee >= Policy.unarmedFleeFrom ? "unarmed against " + melee + " (your limit " + Policy.unarmedFleeFrom + ")"
			: !armed && health <= Policy.unarmedFleeAtHealth ? "unarmed with health " + Math.round(health) + " (your limit " + Policy.unarmedFleeAtHealth + ")"
			: null;
		boolean outmatched = why != null;
		if (outmatched && !engaging.isEmpty() && engaging.stream().allMatch(threat -> threat.unreachable() && !threat.ranged() && !threat.creeper())) {
			// all of them below its feet (up on its pillar): none can strike it, there is nothing to get away from
			outmatched = false;
		}
		if (outmatched && gotAwayBecause == null) {
			gotAwayBecause = why;
		}
		Threat first = pick(engaging);
		if (outmatched) {
			engaging.forEach(threat -> fledFrom.add(threat.mob().getId()));
			if (mode != Mode.FLEE && standAt != null && shotAt && !meleeClose(engaging) && !shootersAllRound(player, engaging)) {
				// still where it stood its ground from shooters (behind the walls it put up there): it takes up its stand again
				// rather than build up out of its walls into their sight
				startFlee();
				return;
			}
			if (mode != Mode.FLEE && !player.onGround() && !player.isInWater() && !player.isInLava() && !player.onClimbable() && !Policy.escape.equals("run")
				&& (!shotAt || Policy.escape.equals("pillar"))) {
				// knocked up into the air by a blow: whether a pillar can go up here is seen once it lands, not from mid-air
				// (where it would run, though the pillar was the way)
				return;
			}
			boolean pillar = !Policy.escape.equals("run") && !shotAt && canPillar(mc.level, player, pillarHeightFor(engaging));
			Entity flier = pillar ? pillarFlier(mc.level, player) : null;
			if (mode != Mode.FLEE && flier != null) {
				fleeFromFlier(flier);
			} else if (mode != Mode.FLEE && !Policy.escape.equals("run") && (!shotAt || Policy.escape.equals("pillar")) && digTries < DIG_TRIES
				&& pillarWontHold(engaging) && canDigIn(mc.level, player)) {
				startDig(mc, player);
			} else if (mode != Mode.FLEE && (pillar || Policy.escape.equals("pillar") && canPillar(mc.level, player, pillarHeightFor(engaging)))) {
				pillarWithRoom(mc, player, engaging);
			} else if (mode != Mode.FLEE) {
				startFlee();
			}
			return;
		}
		if (mode == Mode.FLEE && (health <= Policy.unarmedFleeAtHealth || !armed)) {
			// once running without a weapon, keep running until clear rather than turning to punch the nearest chaser
			return;
		}
		if (mode == Mode.FLEE && holdAt != null) {
			// holding a spot they can only come at from one side: the rest are fought from there, not out in their midst
			return;
		}
		if (eat != null && (mode == Mode.FLEE || mode == Mode.COVER)) {
			// a meal begun while getting away is finished before it turns to fight
			return;
		}
		if (first.creeper() && Inventories.bestWeapon(player) < 0) {
			if (mode != Mode.FLEE) {
				startFlee();
			}
			return;
		}
		if (mode == Mode.COVER && first.outOfReach() && first.ranged() && rangedWeapon(player) < 0) {
			// still nothing it can hit or shoot back at: stay in cover
			return;
		}
		if (fightsFromAbove(mc.level, player, engaging, shotAt)) {
			PiAgentClient.LOG.info("pi-agent guardian: up on a pillar to fight {} from there", engaging.stream().filter(Guardian::strikingEnderman).count() > 1 ? "endermen" : "an enderman");
			pillarWithRoom(mc, player, engaging);
			return;
		}
		Mode next = first.creeper() ? Mode.CREEPER : Mode.FIGHT;
		if (mode == Mode.FLEE || mode == Mode.COVER) {
			stopNav();
		}
		mode = next;
	}

	/**
	 * Two endermen or more at once are fought from up on a pillar, out of reach of their blows and within a sword's reach of
	 * their heads. On the ground there is no moment to lower the shield for a hit: an enderman that has got to its target
	 * begins its attack anew, and strikes again with no pause (a few ticks after its last blow, not the second between
	 * blows on the way), and one shield does not face two (2026-12-24, endermen-pack-survives: 57 of 70, about four blows a
	 * fight). Knocked off it, it goes up again, also with one left at it (the other may have teleported off for the moment).
	 * Not where no pillar can go up, with other mobs at it that a pillar does not keep off, or when the agent's way of
	 * getting away is to run.
	 */
	private boolean fightsFromAbove(ClientLevel level, LocalPlayer player, List<Threat> engaging, boolean shotAt) {
		return (mode == Mode.FIGHT || mode == Mode.FLEE) && !shotAt && !Policy.escape.equals("run") && engaging.stream().filter(Guardian::strikingEnderman).count() >= (pillarTries > 0 ? 1 : 2)
			&& engaging.stream().noneMatch(Threat::creeper) && canPillar(level, player, pillarHeightFor(engaging)) && pillarFlier(level, player) == null;
	}

	/** An angry enderman that can get at it here. */
	private static boolean strikingEnderman(Threat threat) {
		return threat.mob() instanceof Enderman && !threat.unreachable();
	}

	/** A creeper close by first, then whatever hurt the player, then the nearest; one it can hit before one it cannot. */
	private static Threat pick(List<Threat> engaging) {
		for (Threat threat : engaging) {
			if (threat.creeper() && threat.distance() <= 5) {
				return threat;
			}
		}
		List<Threat> reachable = engaging.stream().filter(threat -> !threat.outOfReach()).toList();
		if (!reachable.isEmpty()) {
			engaging = reachable;
		}
		for (Threat threat : engaging) {
			if (threat.hurtUs() && threat.distance() <= 6) {
				return threat;
			}
		}
		return engaging.get(0);
	}

	private void afterFight(Minecraft mc, LocalPlayer player) {
		if (pillarDone && !descended && onOwnPillar(mc, player) && !Litter.hostileNear(mc.level, player) && !provokedNear(mc.level, player)) {
			// the coast is clear: come down and take the pillar away, as a player would
			stopNav();
			release(mc);
			mode = Mode.DESCEND;
			descendTicks = 0;
			return;
		}
		if (!looted && !fled && !pillarDone && newDrop(mc, player) != null) {
			stopNav();
			release(mc);
			mode = Mode.LOOT;
			lootTicks = 0;
			lootFound = true;
			return;
		}
		int food = player.getFoodData().getFoodLevel();
		boolean hurt = player.getHealth() < player.getMaxHealth();
		if (ate == null && food < 20 && ((hurt && food < 18) || food <= 14) && Inventories.bestFood(player) >= 0) {
			mode = Mode.EAT;
			startEating(mc);
			return;
		}
		finish(mc, player, null);
	}

	/** A mob that is no monster within 16 blocks that hurt the player lately and is still at it ({@link Litter#hostileNear} sees only monsters). */
	private boolean provokedNear(ClientLevel level, LocalPlayer player) {
		for (int id : provokedAt.keySet()) {
			if (level.getEntity(id) instanceof Mob mob && mob.isAlive() && hostileNow(mob) && mob.distanceTo(player) <= 16) {
				return true;
			}
		}
		return false;
	}

	// ---- fighting ---------------------------------------------------------------------------------------------------

	private void tickFight(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		Threat threat = pick(engaging);
		Mob mob = threat.mob();
		if (target != mob) {
			target = mob;
			bestApproach = Double.MAX_VALUE;
			approachTicks = 0;
			awaitingInwardLeg = false;
		}
		double reach = player.entityInteractionRange() - 0.25;
		double distance = Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition()));
		// an arrow never hits an enderman (it teleports away from it): a bow is no use against one; nor while a melee mob that can
		// get at it is close (it is there before the bow is drawn, the shield down)
		boolean shooting = threat.outOfReach() && !threat.creeper() && !(mob instanceof Enderman) && rangedWeapon(player) >= 0 && !meleeNear(mc.level, engaging);
		if (!shooting) {
			stopDrawing(mc, player);
			if (player.getMainHandItem().is(Items.BOW) || player.getMainHandItem().is(Items.CROSSBOW)) {
				// back from shooting: the best weapon for a hit goes back in hand
				weaponChosen = false;
			}
		}
		if (!weaponChosen && !shooting) {
			weaponChosen = true;
			int weapon = Inventories.bestWeapon(player);
			if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
				Inventories.holdInMainHand(mc, player, weapon);
			}
			int shield = Inventories.find(player, stack -> stack.is(Items.SHIELD));
			if (shield >= 0 && !player.getOffhandItem().is(Items.SHIELD)) {
				Inventories.equipInto(mc, player, shield, EquipmentSlot.OFFHAND);
			}
		}
		swapWornShield(mc, player, engaging);
		release(mc);
		Vec3 ledge = player.onGround() ? ledgeNear(mc.level, player) : null;
		// near a drop: sneak, so no step (back, sideways) takes the player over the edge
		mc.options.keyShift.setDown(ledge != null);
		boolean ready = player.getAttackStrengthScale(0.5f) >= 0.95f;
		Vec3 toMob = mob.position().subtract(player.position()).multiply(1, 0, 1);
		double flat = toMob.length();
		if (guardBlast(mc, player, engaging)) {
			return;
		}
		if (threat.creeper()) {
			if (runTicks == 0 && !lit((Creeper)mob) && !(distance <= reach && ready) && shieldFromShots(mc, player, engaging, true)) {
				// an archer's shot lands before the creeper is near enough to hit or to light its fuse
				return;
			}
			lowerShield(mc, player);
			tickCreeper(mc, player, (Creeper)mob, distance, reach, ready, toMob);
			return;
		}
		if (mob instanceof Enderman && !threat.outOfReach() && player.getOffhandItem().is(Items.SHIELD)) {
			awaitingInwardLeg = false;
			tickEnderman(mc, player, threat, engaging, distance <= reach && player.hasLineOfSight(mob), ready, toMob, flat, ledge);
			return;
		}
		// an archer's shot due within half a second, or a shot in the air heading for it: with a shield, the shield is up until
		// a moment after (the arrow loosed is still in the air when the bow comes down), not lowered for a swing or a sprint
		boolean shield = player.getOffhandItem().is(Items.SHIELD);
		if (shield && (threat.ranged() && shotIn(mob) <= SHIELD_LEAD_TICKS || incoming(mc.level, player) != null)) {
			shotDueAt = ticks;
		}
		boolean shotComing = shield && ticks - shotDueAt <= SHIELD_AFTER_TICKS;
		boolean inReach = distance <= reach && player.hasLineOfSight(mob);
		if (inReach) {
			// Measure a new approach from where the foe turns back, not from the first step away.
			bestApproach = Double.MAX_VALUE;
			approachTicks = 0;
			awaitingInwardLeg = !threat.ranged();
		}
		if (shield && guardLunge(mc, player, engaging)) {
			// a lunge coming (a spear lowered, coming on fast): it is stood against behind the shield, faced; walking into it adds
			// to its force, and a swing now would lower the shield as it lands. Hit once it has passed or drawn back
			return;
		}
		// a burning mob's blow can set the body alight too: it is never walked up to, only hit as it comes in, and kept off
		// beyond its arm's reach (out of the sun it soon goes out; in it, it burns to death on its own)
		boolean burningFoe = !threat.ranged() && !threat.unreachable() && mob.isOnFire() && !player.hasEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE);
		if (inReach) {
			player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
			// with a shield, it comes down for a hit only when no melee mob's blow can land before it is back up (each strikes at
			// most once a second: just after its blow, or while none is near enough)
			if (ready && !shotComing && (!shield || strikeWindow(player, engaging, threat))) {
				lowerShield(mc, player);
				attack(mc, player, mob);
				struckAt = clock;
				return;
			}
			// while the swing recharges (or a blow could land meanwhile): shield up, turned to cover the others close by too, and
			// out of its reach (a zombie's arm is shorter than a sword); one below the feet cannot strike, and a step back could be
			// off the top of a pillar
			if (shield) {
				faceShield(player, mob, engaging);
			}
			raiseShield(mc, player);
			if (ledge != null) {
				moveAwayFrom(mc, player, ledge);
			} else if (!threat.unreachable() && flat < (burningFoe ? BURNING_FOE_KEEP_OFF : 2.6) && safeToward(mc.level, player, toMob.scale(-1))) {
				mc.options.keyDown.setDown(true);
			}
			return;
		}
		if (threat.outOfReach()) {
			// flying, or up where no step gets within arm's length: chasing it only leads into the open (or the lava)
			if (shooting) {
				if (holdFire(mc, player, engaging)) {
					return;
				}
				if (stuckUp && !archery.drawing() && wallOff(mc, player, engaging)) {
					return;
				}
				if (!archery.drawing() && pacedShotSoon(player, engaging)) {
					// not enough time to draw before the next one comes: waits for the shot to pass
					release(mc);
					return;
				}
				tickShoot(mc, player, mob);
				return;
			}
			if (threat.ranged()) {
				startCover(threat);
				return;
			}
			// a flier that dives in to attack: face it, shield up, and hit it when it comes within reach
			player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
			raiseShield(mc, player);
			trackApproach(threat, flat);
			return;
		}
		player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
		// close in on archers at once; let melee mobs walk into a charged swing
		// an archer drawing (or a crossbow loaded): walk in behind the shield, sprint once it has shot. Near it the sprint goes
		// on through the draw (it may get there first), but not through its last half second: an archer backs off as it
		// draws, and the shot comes before the sprint gets there
		if (threat.ranged() && shield && (shotComing || mob.isUsingItem() && flat > 6)) {
			raiseShield(mc, player);
			trackRefused(threat, approach(mc, player, toMob, false));
			trackApproach(threat, flat);
			return;
		}
		Threat coming = shield ? blowComing(player, engaging) : null;
		if (coming != null) {
			// one that could land a blow before a shield lowered now is back up (come round a corner, or past the sword's reach
			// below a step): the shield stays up toward it, and it is waited for (it comes to the sword)
			faceShield(player, coming.mob(), engaging);
			raiseShield(mc, player);
			trackApproach(threat, flat);
			return;
		}
		lowerShield(mc, player);
		if (burningFoe && flat <= BURNING_FOE_WAIT) {
			// it comes to the sword; one that has got too close without being in reach (below a step) is backed away from
			if (flat < BURNING_FOE_KEEP_OFF - 1 && ledge == null && safeToward(mc.level, player, toMob.scale(-1))) {
				mc.options.keyDown.setDown(true);
			}
			return;
		}
		if (threat.ranged() || ready) {
			// archers: sprint in (they back off); melee mobs: walk into a charged swing
			trackRefused(threat, approach(mc, player, toMob, threat.ranged() || flat > 6));
			trackApproach(threat, flat);
		}
	}

	/**
	 * A mob lunging at it now ({@link #lunger}), or one that was a moment ago (its thrust may still land): that mob, or
	 * null.
	 */
	private Mob recentLunger(List<Threat> engaging, LocalPlayer player) {
		Mob lunger = lunger(engaging, player);
		if (lunger != null) {
			lungeAt = ticks;
			lungeFrom = lunger;
		}
		return lungeFrom != null && lungeFrom.isAlive() && ticks - lungeAt <= SHIELD_AFTER_TICKS ? lungeFrom : null;
	}

	/** A lunge coming ({@link #recentLunger}): turned toward it, the shield up. Returns whether it did. */
	private boolean guardLunge(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		Mob lunger = recentLunger(engaging, player);
		if (lunger == null || !player.getOffhandItem().is(Items.SHIELD)) {
			return false;
		}
		faceShield(player, lunger, engaging);
		raiseShield(mc, player, true);
		return shieldUp;
	}

	/**
	 * Turns the body (keeping the pitch) so a raised shield covers {@code toward}, and with it the other melee mobs close
	 * enough to strike soon when one way covers them all (a shield covers a half circle: faced between them); else
	 * {@code toward} alone.
	 */
	private static void faceShield(LocalPlayer player, Entity toward, List<Threat> engaging) {
		Vec3 main = toward.position().subtract(player.position()).multiply(1, 0, 1);
		if (main.lengthSqr() < 1e-6) {
			return;
		}
		List<Vec3> ways = new ArrayList<>();
		ways.add(main.normalize());
		Vec3 sum = main.normalize();
		for (Threat threat : engaging) {
			if (threat.mob() != toward && !threat.ranged() && !threat.creeper() && !threat.unreachable() && threat.distance() <= SHIELD_COVER_DISTANCE) {
				Vec3 way = threat.mob().position().subtract(player.position()).multiply(1, 0, 1);
				if (way.lengthSqr() > 1e-6) {
					ways.add(way.normalize());
					sum = sum.add(way.normalize());
				}
			}
		}
		Vec3 face = main;
		if (ways.size() > 1 && sum.lengthSqr() > 1e-6) {
			Vec3 between = sum.normalize();
			double cos = Math.cos(Math.toRadians(SHIELD_COVER_DEGREES));
			if (ways.stream().allMatch(way -> way.dot(between) >= cos)) {
				face = between;
			}
		}
		float yaw = (float)(Mth.atan2(face.z, face.x) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
	}

	/** Melee mobs this near are covered by the shield as well as a lunge, when one way covers them all. */
	private static final double SHIELD_COVER_DISTANCE = 4;

	/**
	 * With a shield, standing still (on its pillar, or while the blocks go in under it): while a shot can come from the
	 * shooters that see it (one due within half a second, or one in the air heading for it, and a moment after), it is
	 * faced across them ({@link #shieldAcross}) with the shield up. True while it does that.
	 */
	private boolean shieldFromShots(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		return shieldFromShots(mc, player, engaging, false);
	}

	/**
	 * {@link #shieldFromShots(Minecraft, LocalPlayer, List)}; {@code between}: down as soon as no shot is due within half a
	 * second (not kept up for one due within the second), so the gaps between a pack's shots are long enough to put a block
	 * in (a raised shield blocks a quarter of a second after it goes up again).
	 */
	private boolean shieldFromShots(Minecraft mc, LocalPlayer player, List<Threat> engaging, boolean between) {
		if (!player.getOffhandItem().is(Items.SHIELD)) {
			return false;
		}
		List<Mob> shooters = new ArrayList<>();
		Vec3 toward = Vec3.ZERO;
		for (Threat threat : engaging) {
			if (threat.ranged() && !threat.creeper() && inSight(threat.mob(), player)) {
				shooters.add(threat.mob());
				toward = toward.add(threat.mob().position().subtract(player.position()).multiply(1, 0, 1));
			}
		}
		Mob next = nextShooter(shooters, player);
		int soonest = !incomingAll(mc.level, player).isEmpty() ? 0 : next == null ? Integer.MAX_VALUE : shotIn(next);
		if (soonest <= (shieldUp && !between ? SHIELD_HOLD_TICKS : SHIELD_LEAD_TICKS)) {
			shotDueAt = ticks;
		}
		if (ticks - shotDueAt > SHIELD_AFTER_TICKS) {
			return false;
		}
		player.lookAt(EntityAnchorArgument.Anchor.EYES, player.getEyePosition().add(shieldAcross(mc.level, player, shooters, toward)));
		raiseShield(mc, player, true);
		return true;
	}

	/** A raised shield covers what comes from up to 90 degrees either side of where the body faces; a margin off that. */
	private static final double SHIELD_COVER_DEGREES = 80;

	/**
	 * Whether a shooter has it in sight. Up where no step takes it off, it is any line from the shooter's eyes to its eyes,
	 * the top of its head or the middle of its body ({@link #exposedTo}): what it sees of the shooter here lags the
	 * server's a little, and an arrow is aimed at the body.
	 */
	private boolean inSight(Mob mob, LocalPlayer player) {
		return mob.hasLineOfSight(player) || stuckUp && exposedTo(mob, player);
	}

	private static boolean exposedTo(Mob mob, LocalPlayer player) {
		Vec3 from = mob.getEyePosition();
		for (Vec3 to : new Vec3[] {player.getBoundingBox().getCenter(), player.getEyePosition().add(0, 0.2, 0)}) {
			if (player.level().clip(new net.minecraft.world.level.ClipContext(from, to, net.minecraft.world.level.ClipContext.Block.COLLIDER,
				net.minecraft.world.level.ClipContext.Fluid.NONE, mob)).getType() == HitResult.Type.MISS) {
				return true;
			}
		}
		return false;
	}

	/**
	 * How soon a shot can come at it, in ticks: 0 with one in the air heading for it, else the soonest of the shooters
	 * that see it, within their range ({@link #shotIn}); {@link Integer#MAX_VALUE} for none.
	 */
	private int soonestShot(ClientLevel level, LocalPlayer player, List<Threat> engaging) {
		if (!incomingAll(level, player).isEmpty()) {
			return 0;
		}
		List<Mob> shooters = new ArrayList<>();
		for (Threat threat : engaging) {
			if (threat.ranged() && !threat.creeper() && inSight(threat.mob(), player)) {
				shooters.add(threat.mob());
			}
		}
		Mob next = nextShooter(shooters, player);
		return next == null ? Integer.MAX_VALUE : shotIn(next);
	}

	/**
	 * Shooting back with a shield in the off-hand: the shield comes first. A draw is let go (the arrow flies short) when a
	 * shot is due, and the shield is up across the shooters until it has passed ({@link #shieldFromShots}). True while it
	 * is.
	 */
	private boolean holdFire(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		if (!player.getOffhandItem().is(Items.SHIELD)) {
			return false;
		}
		if (archery.drawing()) {
			if (soonestShot(mc.level, player, engaging) > SHIELD_LEAD_TICKS) {
				return false;
			}
			stopDrawing(mc, player);
		}
		if (shieldFromShots(mc, player, engaging)) {
			release(mc);
			return true;
		}
		lowerShield(mc, player);
		return false;
	}

	/**
	 * With a shield: a shooter that sees it, whose pace is known ({@link #paced}), shoots again before a bow begun now
	 * would be drawn and the shield back up.
	 */
	private boolean pacedShotSoon(LocalPlayer player, List<Threat> engaging) {
		if (!player.getOffhandItem().is(Items.SHIELD)) {
			return false;
		}
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (threat.ranged() && paced(mob) && inSight(mob, player) && mob.distanceTo(player) <= shotRange(mob)
				&& shotIn(mob) < Archery.FULL_DRAW_TICKS + SHIELD_LEAD_TICKS) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Up where no step takes it off, or standing its ground ({@link #standAt}), between shots: walls itself in on the side
	 * of a shooter that sees it (the soonest to shoot first), a block at a time as a player builds out from a pillar's top:
	 * one beside the block it stands on (where that is not solid already), one on that at its feet, one on that at its head;
	 * then the side across, while the shooter still sees it past the first. Out of their sight they cannot shoot it. True
	 * while it is at that (a block put, or the next due within a held right click's repeat).
	 */
	private boolean wallOff(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		ClientLevel level = mc.level;
		BlockPos feet = standingIn(player);
		List<Mob> seeing = new ArrayList<>();
		for (Threat threat : engaging) {
			if (threat.ranged() && !threat.creeper() && inSight(threat.mob(), player)) {
				seeing.add(threat.mob());
			}
		}
		seeing.sort((a, b) -> shotIn(a) != shotIn(b) ? Integer.compare(shotIn(a), shotIn(b)) : Double.compare(a.distanceTo(player), b.distanceTo(player)));
		for (Mob shooter : seeing) {
			Vec3 to = shooter.position().subtract(player.position());
			boolean alongX = Math.abs(to.x) >= Math.abs(to.z);
			Direction xSide = to.x > 0 ? Direction.EAST : Direction.WEST;
			Direction zSide = to.z > 0 ? Direction.SOUTH : Direction.NORTH;
			for (Direction side : alongX ? new Direction[] {xSide, zSide} : new Direction[] {zSide, xSide}) {
				BlockPos beside = feet.relative(side);
				BlockPos[] cells = {beside.below(), beside, beside.above()};
				BlockPos[] against = {feet.below(), beside.below(), beside};
				Direction[] faces = {side, Direction.UP, Direction.UP};
				for (int i = 0; i < cells.length; i++) {
					if (solid(level, cells[i])) {
						continue;
					}
					if (!level.getBlockState(cells[i]).canBeReplaced() || !solid(level, against[i])
						|| !level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new AABB(cells[i])).isEmpty()) {
						break;
					}
					int slot = shelterBlock(player, 1);
					if (slot < 0) {
						return false;
					}
					if (clock - wallPlacedAt < WALL_PLACE_TICKS) {
						// the next as soon as a held right click puts it
						return true;
					}
					wallPlacedAt = clock;
					holdForPlacing(mc, player, slot);
					Vec3 hit = Vec3.atCenterOf(against[i]).add(faces[i].getStepX() * 0.5, faces[i].getStepY() * 0.5, faces[i].getStepZ() * 0.5);
					player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
					mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, faces[i], against[i], false));
					player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
					// the weapon goes back in hand when it fights again
					weaponChosen = false;
					if (solid(level, cells[i])) {
						walled++;
						Litter litter = PiAgentClient.litter();
						if (litter != null) {
							litter.add(level, cells[i], level.getBlockState(cells[i]).getBlock(), "escape shelter");
						}
						PiAgentClient.LOG.info("pi-agent guardian: walling itself in against the {} at {}", name(shooter), cells[i].toShortString());
					}
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Whether it can stand its ground here rather than run from shooters that keep up with it: on dry ground with a shield
	 * in the off-hand and blocks to wall itself in with, nothing that strikes close by, and every shooter in its sight
	 * on its feet on dry ground (a wall at its own level keeps that one's sight off; one flying or swimming comes over or
	 * round it), a few times an engagement.
	 */
	private boolean canStand(LocalPlayer player, List<Threat> engaging) {
		if (stuckUp || stands >= STAND_TRIES || !player.onGround() || player.isInWater() || !player.getOffhandItem().is(Items.SHIELD)
			|| shelterBlock(player, 2) < 0 || meleeClose(engaging) || shootersAllRound(player, engaging) || !backToWall(player)) {
			return false;
		}
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (threat.ranged() && mob.hasLineOfSight(player) && (!mob.onGround() || mob.isInWater())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Something solid at head height beside the block it stands in (a wall, the step of a slope, a cliff): its back to that,
	 * fewer sides are left to wall. Out in the open a pack walks round its walls faster than they go up and shoots it from
	 * the side up close (four pillagers on open grass: hit through the shield from 1 block off), so there it runs as before.
	 */
	private static boolean backToWall(LocalPlayer player) {
		BlockPos head = standingIn(player).above();
		for (Direction side : Direction.Plane.HORIZONTAL) {
			if (solid((ClientLevel)player.level(), head.relative(side))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Shooters with a line to it spread wider round it than a shield covers (a pack come round its walls and up close):
	 * standing there, some always shoot it from behind, so it runs as before.
	 */
	private static boolean shootersAllRound(LocalPlayer player, List<Threat> engaging) {
		List<Double> ways = new ArrayList<>();
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (threat.ranged() && !threat.creeper() && (mob.hasLineOfSight(player) || exposedTo(mob, player))) {
				Vec3 to = mob.position().subtract(player.position());
				if (to.horizontalDistanceSqr() > 1e-4) {
					ways.add(Math.atan2(to.z, to.x));
				}
			}
		}
		return ways.size() > 1 && arc(ways)[1] > Math.toRadians(2 * SHIELD_COVER_DEGREES);
	}

	/** A shield in the off-hand worn through half of its durability. */
	private static boolean shieldWorn(LocalPlayer player) {
		ItemStack shield = player.getOffhandItem();
		return shield.is(Items.SHIELD) && shield.isDamageableItem() && shield.getDamageValue() * 2 >= shield.getMaxDamage();
	}

	/** Standing its ground where it stands ({@link #standAt}), with why. */
	private void standHere(LocalPlayer player, String why) {
		standAt = standingIn(player);
		standOpenTicks = 0;
		stands++;
		gainAt = -1;
		shieldWalkAt = -1;
		PiAgentClient.LOG.info("pi-agent guardian: {}: standing its ground, walling itself in on their side between shots", why);
	}

	/** Standing its ground: steps back to the middle of its block when off it (a block put beside goes in only clear of the body). */
	private static void keepToCell(Minecraft mc, LocalPlayer player, BlockPos cell) {
		Vec3 to = new Vec3(cell.getX() + 0.5 - player.getX(), 0, cell.getZ() + 0.5 - player.getZ());
		if (to.horizontalDistance() > 0.15) {
			walkToward(mc, player, to);
			mc.options.keyJump.setDown(false);
		}
	}

	/**
	 * Getting away, a shooter within arm's length: struck when the swing is charged and no shot can land before a shield is back
	 * up (the caller sees to that), as one that strikes at its heels is ({@link #guardHeels}). It knocks it back, and boxed in
	 * with one it is the only way out (2026-12-24, cave-skeletons: 60 s in one corner, two skeletons 1-2 blocks off for half of
	 * it, shot down to 4 without a blow struck). Whether it struck.
	 */
	private boolean strikeNearShooter(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (!threat.ranged() || threat.creeper() || !player.hasLineOfSight(mob)
				|| Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition())) > player.entityInteractionRange() - 0.25) {
				continue;
			}
			int weapon = Inventories.bestWeapon(player);
			if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
				// (it charges anew in the hand)
				Inventories.holdInMainHand(mc, player, weapon);
				return false;
			}
			if (player.getAttackStrengthScale(0.5f) < 0.95f) {
				return false;
			}
			stopNav();
			stopEating(mc);
			release(mc);
			lowerShield(mc, player);
			player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
			attack(mc, player, mob);
			PiAgentClient.LOG.info("pi-agent guardian: struck the {} within arm's length as it got away", name(mob));
			return true;
		}
		return false;
	}

	/**
	 * Standing its ground: a shooter within arm's length (come up to its walls) is struck between shots, the best weapon in
	 * hand, once the swing has recharged. True while it is at that.
	 */
	private boolean strikeShooter(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (!threat.ranged() || threat.creeper() || !player.hasLineOfSight(mob)
				|| Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition())) > player.entityInteractionRange() - 0.25) {
				continue;
			}
			int weapon = Inventories.bestWeapon(player);
			if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
				Inventories.holdInMainHand(mc, player, weapon);
				return true;
			}
			player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
			if (player.getAttackStrengthScale(0.5f) >= 0.95f) {
				attack(mc, player, mob);
				PiAgentClient.LOG.info("pi-agent guardian: struck the {} at its walls", name(mob));
			}
			return true;
		}
		return false;
	}

	/** Ticks in a row the way to the mob was not safe to step (lava, fire, a drop): a second of that and it is out of reach. */
	private void trackRefused(Threat threat, boolean stepped) {
		refusedTicks = stepped ? 0 : refusedTicks + 1;
		if (refusedTicks >= 20) {
			refusedTicks = 0;
			outOfReachUntil.put(threat.mob().getId(), clock + IGNORE_TICKS);
			PiAgentClient.LOG.info("pi-agent guardian: cannot get at the {}: the way there is not safe", name(threat.mob()));
		}
	}

	/**
	 * An enderman, a shield in the off-hand. Its blow takes about a fifth of the health through iron and comes every
	 * second, faster than a player can step out of reach: the shield stays up toward it (a blocked blow does no harm and
	 * pushes it back), and comes down for a full-strength hit only just after one of its blows, so the shield is up again
	 * before the next can land (a raised shield blocks after a quarter of a second). It comes to the player, so the player
	 * stands its ground; one that keeps away is walked up to behind the shield.
	 */
	private void tickEnderman(Minecraft mc, LocalPlayer player, Threat threat, List<Threat> engaging, boolean inReach, boolean ready, Vec3 toMob, double flat, Vec3 ledge) {
		Mob mob = threat.mob();
		player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
		if (threat.unreachable()) {
			// below the feet (it on the ground, the player up on its pillar): its blow cannot reach, a sword's does
			lowerShield(mc, player);
			if (inReach && ready) {
				attack(mc, player, mob);
				struckAt = clock;
			}
			return;
		}
		if (inReach && ready && strikeWindow(player, engaging, threat)) {
			lowerShield(mc, player);
			attack(mc, player, mob);
			struckAt = clock;
			return;
		}
		raiseShield(mc, player);
		// another one close by as well: looked in the eyes, it teleports away (as an enderman does from the player it is after,
		// stared at within 4 blocks), so it is one at a time
		stareAway(player, engaging, mob);
		if (ledge != null) {
			moveAwayFrom(mc, player, ledge);
			return;
		}
		if (!inReach) {
			trackApproach(threat, flat);
			if (flat > ENDERMAN_WAIT_DISTANCE) {
				trackRefused(threat, approach(mc, player, toMob, false));
			}
		} else {
			// at it (and pushed back by the shield now and then): not one that keeps away
			bestApproach = flat;
			approachTicks = 0;
		}
	}

	/** An enderman this near (or nearer) is waited for behind the shield; further off it is walked up to. */
	private static final double ENDERMAN_WAIT_DISTANCE = 4;
	/** Endermen this near can land a blow while the shield is down (one 6 blocks off closes in within the quarter second the shield takes to go up again). */
	private static final double ENDERMAN_DANGER_DISTANCE = 6;
	/**
	 * After a melee mob's blow its next comes 20 ticks later at the soonest; the shield, back up the tick after a hit,
	 * blocks 5 ticks after that: a hit up to this many ticks after its blow is safe.
	 */
	private static final int STRIKE_AFTER_BLOW_TICKS = 12;
	/** A melee mob strikes at most once a second. */
	private static final int BLOW_TICKS = 20;
	/** This long without a hit (mobs taking turns, so one is always due) and it strikes in its target's own window. */
	private static final int STRIKE_STARVED_TICKS = 60;
	/** A melee mob's blow reaches this far past its body and the player's, across the level (its body grown by a little under a block). */
	private static final double MOB_ARM = 0.83;
	/** A shield lowered for a hit is back up and blocking this many ticks later (raised the tick after, it blocks after 5). */
	private static final int SHIELD_BACK_TICKS = 6;
	/** What the client sees of a mob lags the server a little: this much is added to its reach. */
	private static final double BLOW_MARGIN = 0.5;

	/**
	 * Whether a melee mob could land a blow before a shield lowered now is back up: within its reach of the body (its reach
	 * is a box round its own, so it is measured along the level's axes), with what it closes in that time at the pace it
	 * comes on now. One below the feet (up on a pillar) cannot.
	 */
	private static boolean blowSoon(LocalPlayer player, Threat threat) {
		if (threat.ranged() || threat.creeper() || threat.unreachable()) {
			return false;
		}
		Mob mob = threat.mob();
		AABB body = player.getBoundingBox();
		AABB its = mob.getBoundingBox();
		if (its.minY >= body.maxY) {
			// up over its head: a blow reaches across, not down
			return false;
		}
		double apart = Math.max(Math.abs(mob.getX() - player.getX()), Math.abs(mob.getZ() - player.getZ()));
		double reach = mob.getBbWidth() / 2 + player.getBbWidth() / 2 + MOB_ARM;
		// (the body going toward it closes the gap as well: turning back past it in a corner, 2026-12-24)
		double together = closing(mob, player) + movingToward(player, mob);
		return apart <= reach + Math.max(0, Math.max(closing(mob, player), together)) * SHIELD_BACK_TICKS / 20.0 + BLOW_MARGIN;
	}

	/** Whether a melee mob could land a blow while the shield is down: an enderman within 6 blocks, another within {@link #blowSoon}. */
	private static boolean canStrike(LocalPlayer player, Threat threat) {
		if (threat.mob() instanceof Enderman) {
			return !threat.unreachable() && threat.distance() <= ENDERMAN_DANGER_DISTANCE;
		}
		return blowSoon(player, threat);
	}

	/** A melee mob that could land a blow before a shield lowered now is back up ({@link #canStrike}), the nearest, or null. */
	private static Threat blowComing(LocalPlayer player, List<Threat> engaging) {
		for (Threat threat : engaging) {
			if (canStrike(player, threat)) {
				return threat;
			}
		}
		return null;
	}

	/**
	 * Whether a hit now is safe from melee blows: every melee mob that could land one while the shield is down ({@link
	 * #canStrike}: the target among them) struck lately, so none can strike again before the shield is back up. A target
	 * seen to strike lately is enough once it has gone {@link #STRIKE_STARVED_TICKS} without a hit; one in reach that has
	 * never struck at all is no danger either then. A target that cannot land a blow in that time needs no window of its own.
	 */
	private boolean strikeWindow(LocalPlayer player, List<Threat> engaging, Threat target) {
		Integer own = swungAt.get(target.mob().getId());
		boolean ownOpen = own != null && clock - own <= STRIKE_AFTER_BLOW_TICKS || !(target.mob() instanceof Enderman) && !canStrike(player, target);
		if (clock - struckAt > STRIKE_STARVED_TICKS) {
			// not one blow from it for three seconds (frozen while looked at, or never yet at the player): not striking now either
			return ownOpen || own == null || clock - own > 2 * BLOW_TICKS;
		}
		if (!ownOpen) {
			return false;
		}
		for (Threat threat : engaging) {
			if (threat.mob() != target.mob() && canStrike(player, threat)) {
				Integer at = swungAt.get(threat.mob().getId());
				if (at == null || clock - at > STRIKE_AFTER_BLOW_TICKS) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * An angry enderman within 4 blocks (other than {@code except}) that it can see: looked straight in the eyes, it
	 * teleports away at once (the game's own rule for the player an enderman is after). Returns whether it looked at one.
	 */
	private static boolean stareAway(LocalPlayer player, List<Threat> engaging, Mob except) {
		Enderman nearest = null;
		for (Threat threat : engaging) {
			if (threat.mob() instanceof Enderman enderman && enderman != except && enderman.isCreepy() && !threat.unreachable()
				&& enderman.distanceToSqr(player) < STARE_AWAY_DISTANCE * STARE_AWAY_DISTANCE
				&& player.hasLineOfSight(enderman, net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, enderman.getEyeY())
				&& (nearest == null || enderman.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = enderman;
			}
		}
		if (nearest == null) {
			return false;
		}
		// where the server has it now: the client draws a fast mob a few ticks behind, and the stare is judged on the server
		Vec3 at = nearest.getInterpolation().hasActiveInterpolation() ? nearest.getInterpolation().target().position() : nearest.position();
		player.lookAt(EntityAnchorArgument.Anchor.EYES, new Vec3(at.x, at.y + nearest.getEyeHeight(), at.z));
		return true;
	}

	/** An enderman stared at by the player it is after teleports away when nearer than 4 blocks (feet to feet); a little less, as it moves. */
	private static final double STARE_AWAY_DISTANCE = 3.8;

	/** Notes when a melee mob about starts a swing of its arm (a blow at someone), as a player sees it. */
	private void watchSwings(List<Threat> threats) {
		Set<Integer> now = new java.util.HashSet<>();
		for (Threat threat : threats) {
			if (!threat.ranged() && !threat.creeper() && threat.mob().isSwinging()) {
				now.add(threat.mob().getId());
				if (!swinging.contains(threat.mob().getId())) {
					swungAt.put(threat.mob().getId(), clock);
				}
			}
		}
		swinging.clear();
		swinging.addAll(now);
		swungAt.values().removeIf(at -> clock - at > 200);
	}

	/** Runs for cover from a shooter it can neither hit nor shoot back at. */
	private void startCover(Threat threat) {
		if (mode != Mode.COVER) {
			stopNav();
			mode = Mode.COVER;
			fleeNav = false;
			fleeFrom = null;
			fleeAway = null;
			coverDir = null;
			coverAt = ticks;
			coverLogged = null;
			coverTicks = 0;
			PiAgentClient.LOG.info("pi-agent guardian: taking cover from the {} it cannot reach", name(threat.mob()));
		}
		tookCoverFrom.add(name(threat.mob()));
		leftAloneUntil.put(threat.mob().getId(), clock + LEFT_ALONE_TICKS);
	}

	private void tickCreeper(Minecraft mc, LocalPlayer player, Creeper creeper, double distance, double reach, boolean ready, Vec3 toMob) {
		if (runTicks > 0) {
			runTicks--;
			runAway(mc, player, toMob);
			return;
		}
		boolean lit = lit(creeper);
		if (distance <= reach && ready && player.hasLineOfSight(creeper)) {
			player.lookAt(EntityAnchorArgument.Anchor.EYES, creeper.getBoundingBox().getCenter());
			attack(mc, player, creeper);
			runTicks = CREEPER_RUN_TICKS;
			bestApproach = Double.MAX_VALUE;
			approachTicks = 0;
			return;
		}
		if (lit && toMob.length() < 6) {
			runAway(mc, player, toMob);
			bestApproach = Double.MAX_VALUE;
			approachTicks = 0;
			return;
		}
		player.lookAt(EntityAnchorArgument.Anchor.EYES, creeper.getBoundingBox().getCenter());
		if (distance < bestApproach - 0.3) {
			bestApproach = distance;
			approachTicks = 0;
		} else if (++approachTicks > CREEPER_STUCK_TICKS && !lit) {
			// neither of them gets any nearer (down a hole, up a ledge, across lava or a drop): nothing a hit can do
			release(mc);
			leaveAlone(player, creeper, "could not get at");
			return;
		}
		// it comes to us; stepping in only when the swing is charged keeps the first hit ours (and when it stays put, we go)
		if (ready && distance > reach && (toMob.length() > 3.5 || approachTicks > CREEPER_WAIT_TICKS)) {
			approach(mc, player, toMob, false);
		}
	}

	/** A creeper's blast hurts out to twice its power (3, a charged one 6): this far off (blocks), and it hardly does any more. */
	private static final double BLAST_REACH = 6;
	/** A creeper's fuse in ticks, and the part of it {@link Creeper#getSwelling} counts to 1. */
	private static final int FUSE_TICKS = 30;
	private static final int FUSE_SHOWN_TICKS = 28;

	/**
	 * With a shield: a creeper near with its fuse about to run out, no further from it than a shield raised now would be up
	 * in time for, with a line to it. Whatever else is about, the shield goes up toward that one (a blast in the back takes
	 * it from full health to nothing on hard, one on the shield takes nothing), backing away. Until then the run or the hit
	 * that keeps it from going off goes on. True while it does that.
	 */
	private boolean guardBlast(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		if (!player.getOffhandItem().is(Items.SHIELD)) {
			return false;
		}
		Creeper blast = null;
		float soonest = Float.MAX_VALUE;
		for (Threat threat : engaging) {
			if (threat.mob() instanceof Creeper creeper && creeper.getSwellDir() > 0 && threat.distance() <= (creeper.isPowered() ? 2 : 1) * BLAST_REACH && exposedTo(creeper, player)) {
				float left = FUSE_TICKS - creeper.getSwelling(1.0f) * FUSE_SHOWN_TICKS;
				if (left <= shieldLead(player) + 2 && left < soonest) {
					blast = creeper;
					soonest = left;
				}
			}
		}
		if (blast == null) {
			return false;
		}
		stopNav();
		stopEating(mc);
		stopDrawing(mc, player);
		Vec3 to = blast.position().subtract(player.position()).multiply(1, 0, 1);
		if (to.lengthSqr() > 1e-6) {
			float yaw = (float)(Mth.atan2(to.z, to.x) * Mth.RAD_TO_DEG) - 90.0F;
			player.setYRot(yaw);
			player.setYHeadRot(yaw);
			player.setXRot(pitchOffUsable(mc.level, player, yaw));
		}
		raiseShield(mc, player, true);
		release(mc);
		if (!stuckUp) {
			walkToward(mc, player, to.scale(-1));
		}
		fleeFrom = player.position();
		fleeCheck = ticks;
		return true;
	}

	/** A creeper with its fuse burning. */
	private static boolean lit(Creeper creeper) {
		return creeper.getSwelling(1.0f) > 0.15f || creeper.getSwellDir() > 0;
	}

	/**
	 * Gives up on a mob: it is left alone, this engagement and after, until it hurts the player, comes nearer or (a
	 * creeper) lights its fuse, or for {@link #GIVEN_UP_TICKS}; the report says what it left where.
	 */
	private void leaveAlone(LocalPlayer player, Mob mob, String why) {
		givenUp.put(mob.getId(), new GivenUp(clock + GIVEN_UP_TICKS, mob.distanceTo(player)));
		JsonObject json = new JsonObject();
		json.addProperty("name", name(mob));
		json.addProperty("why", why);
		json.add("position", block(mob.blockPosition()));
		json.addProperty("distance", Math.round(mob.distanceTo(player) * 10) / 10.0);
		json.addProperty("below", player.getBlockY() - mob.getBlockY());
		leftAlone.add(json);
		approachTicks = 0;
		bestApproach = Double.MAX_VALUE;
		awaitingInwardLeg = false;
		if (target == mob) {
			target = null;
		}
		PiAgentClient.LOG.info("pi-agent guardian: left the {} at {} alone ({})", name(mob), mob.blockPosition().toShortString(), why);
	}

	private void attack(Minecraft mc, LocalPlayer player, Mob mob) {
		mc.gameMode.attack(player, mob);
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		hit.put(mob.getId(), mob);
	}

	/** Walks (or sprints) toward a mob if the ground that way is safe; false if it refused to step. */
	private static boolean approach(Minecraft mc, LocalPlayer player, Vec3 toMob, boolean sprint) {
		if (!safeToward(mc.level, player, toMob)) {
			return false;
		}
		mc.options.keyUp.setDown(true);
		mc.options.keySprint.setDown(sprint);
		mc.options.keyJump.setDown(player.horizontalCollision && player.onGround() && Footing.safeToJump(mc.level, player, toMob));
		return true;
	}

	/** Faces away from a mob and sprints, turning aside when straight away is unsafe; false if no way is safe. */
	private static boolean runAway(Minecraft mc, LocalPlayer player, Vec3 toMob) {
		Vec3 away = toMob.lengthSqr() < 1.0e-4 ? new Vec3(1, 0, 0) : toMob.scale(-1).normalize();
		for (double turn : new double[] {0, 45, -45, 90, -90}) {
			Vec3 dir = away.yRot((float)Math.toRadians(turn));
			if (safeToward(mc.level, player, dir)) {
				float yaw = (float)(Mth.atan2(dir.z, dir.x) * Mth.RAD_TO_DEG) - 90.0F;
				player.setYRot(yaw);
				player.setYHeadRot(yaw);
				player.setXRot(0);
				mc.options.keyUp.setDown(true);
				// the keys of a walk behind the shield (backwards, sideways) are let go: pressed with these they stop the run
				mc.options.keyDown.setDown(false);
				mc.options.keyLeft.setDown(false);
				mc.options.keyRight.setDown(false);
				mc.options.keySprint.setDown(true);
				mc.options.keyJump.setDown(player.horizontalCollision && player.onGround() && Footing.safeToJump(mc.level, player, dir));
				return true;
			}
		}
		return false;
	}

	private void trackApproach(Threat threat, double flat) {
		if (threat.ranged() && threat.mob().isAggressive()) {
			// an archer backing off while it shoots is not out of reach: keep after it
			return;
		}
		if (flat < bestApproach - 0.3) {
			if (bestApproach != Double.MAX_VALUE) awaitingInwardLeg = false;
			bestApproach = flat;
			approachTicks = 0;
		} else {
			// Retreating is not progress. Allow one inward leg to find its start, without resetting the stall timer.
			if (awaitingInwardLeg) bestApproach = Math.max(bestApproach, flat);
			if (++approachTicks > STUCK_TICKS) ignore(threat);
		}
	}

	/** Leaves a mob it cannot get to alone for a while (one on a ledge, across water), unless it keeps hurting us. */
	private void ignore(Threat threat) {
		ignoredUntil.put(threat.mob().getId(), clock + IGNORE_TICKS);
		approachTicks = 0;
		bestApproach = Double.MAX_VALUE;
		awaitingInwardLeg = false;
		target = null;
	}

	private void trackKills() {
		hit.values().removeIf(mob -> {
			if (mob.isDeadOrDying() || (mob.isRemoved() && mob.getRemovalReason() == Entity.RemovalReason.KILLED)) {
				killed.merge(name(mob), 1, Integer::sum);
				return true;
			}
			return mob.isRemoved();
		});
	}

	// ---- shooting ---------------------------------------------------------------------------------------------------

	/** Inventory index of a bow or crossbow it has arrows for (a loaded crossbow counts), -1 if none. */
	private static int rangedWeapon(LocalPlayer player) {
		return Archery.weapon(player);
	}

	/**
	 * Shoots at a mob it cannot reach with a hit: stands still, holds the bow (or crossbow), draws to full power and lets
	 * go when the arrow's arc meets the mob where it will be ({@link Archery}).
	 */
	private void tickShoot(Minecraft mc, LocalPlayer player, Mob mob) {
		lowerShield(mc, player);
		release(mc);
		if (archery.tick(mc, player, mob)) {
			shot(mob);
		}
	}

	private void shot(Mob mob) {
		hit.put(mob.getId(), mob);
		shots.merge(name(mob), 1, Integer::sum);
		PiAgentClient.LOG.info("pi-agent guardian: shot at the {} ({} m)", name(mob), Math.round(mob.distanceTo(Minecraft.getInstance().player)));
	}

	/** Lets go of a half-drawn bow (the arrow flies short) when the guardian turns to something else. */
	private void stopDrawing(Minecraft mc, LocalPlayer player) {
		if (archery.stop(mc, player) && target != null && target.isAlive()) {
			shot(target);
		}
	}

	// ---- escaping ---------------------------------------------------------------------------------------------------

	/**
	 * How high a pillar keeps these melee mobs off: {@link #PILLAR_HEIGHT}, higher for one so tall that its jump reaches over
	 * that, or holding a weapon whose thrust reaches up from its eyes over that ({@link #thrustReach}).
	 */
	private static int pillarHeightFor(List<Threat> engaging) {
		double tallest = 0;
		for (Threat threat : engaging) {
			if (!threat.creeper() && !threat.ranged()) {
				tallest = Math.max(tallest, Math.max(threat.mob().getBbHeight(), threat.mob().getEyeHeight() + thrustReach(threat.mob())));
			}
		}
		return Math.max(PILLAR_HEIGHT, (int)Math.ceil(tallest + MOB_JUMP));
	}

	/** Room to pillar {@code height} blocks: on solid ground, enough blocks to place, and nothing overhead. */
	private static boolean canPillar(ClientLevel level, LocalPlayer player, int height) {
		if (!player.onGround() || player.isInWater() || pillarBlock(player, height) < 0) {
			return false;
		}
		BlockPos feet = player.blockPosition();
		for (int dy = 2; dy <= height + 2; dy++) {
			BlockPos pos = feet.above(dy);
			if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
				return false;
			}
		}
		// up through a harmful cloud (one left on the ground, or up where a pillar's top would be) is into it
		for (int dy = 0; dy <= height + 1; dy++) {
			if (Clouds.inCell(level, feet.above(dy))) {
				return false;
			}
		}
		return true;
	}

	/** Inventory index of a stack good for pillaring with at least {@code height} blocks; -1 if none. */
	private static int pillarBlock(LocalPlayer player, int height) {
		return Inventories.scaffoldBlock(player, height, false);
	}

	/**
	 * Pillars up here; or, with no shield to take their blows on while it builds and a melee mob within
	 * {@link #PILLAR_ROOM}, runs first and pillars once they are that far behind (a blow while it builds knocks it off the
	 * column), or once it has run {@link #PILLAR_ROOM_TICKS} without getting that far ahead.
	 */
	private void pillarWithRoom(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		boolean shield = player.getOffhandItem().is(Items.SHIELD) || Inventories.find(player, stack -> stack.is(Items.SHIELD)) >= 0;
		if (!shield && nearestMelee(engaging) < PILLAR_ROOM) {
			startFlee();
			PiAgentClient.LOG.info("pi-agent guardian: running for room to pillar (nearest {} blocks off)", Math.round(nearestMelee(engaging)));
			pillarWanted = true;
			pillarRoomFrom = ticks;
			return;
		}
		startPillar(mc, player, engaging);
	}

	/** How far off the nearest melee mob (not a creeper, nor one below its feet) is; infinity for none. */
	private static double nearestMelee(List<Threat> engaging) {
		return engaging.stream().filter(threat -> !threat.creeper() && !threat.ranged() && !threat.unreachable())
			.mapToDouble(Threat::distance).min().orElse(Double.POSITIVE_INFINITY);
	}

	private void startPillar(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		stopNav();
		mode = Mode.PILLAR;
		// a pillar begun again (knocked off the last) goes as high as the last: what made that one higher is still about,
		// out of sight for the moment (an enderman teleported off)
		pillarHeight = pillarTries > 0 ? Math.max(pillarHeightFor(engaging), pillarHeight) : pillarHeightFor(engaging);
		pillarWanted = false;
		pillarTries++;
		// a shield carried goes in the off-hand: up toward a melee mob at it while the blocks go in
		readyShield(mc, player);
		pillarBase = player.blockPosition();
		pillarTop = pillarBase.getY() - 1;
		pillarStall = 0;
		pillarDone = false;
		offPillarNoted = false;
		offPillarBy = null;
		Inventories.holdInMainHand(mc, player, pillarBlock(player, pillarHeight));
	}

	/** Jump and place a block under the feet at the top of each jump, three times: melee mobs then cannot reach. */
	private void tickPillar(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		ClientLevel level = mc.level;
		// a block that did not stay (the server refused it: a mob's body was in the way after all) is not part of the column:
		// the next one goes in there again, rather than above a gap where nothing holds it
		while (pillarTop >= pillarBase.getY()) {
			BlockPos top = new BlockPos(pillarBase.getX(), pillarTop, pillarBase.getZ());
			if (!level.getBlockState(top).getCollisionShape(level, top).isEmpty()) {
				break;
			}
			pillarTop--;
		}
		BlockPos column = new BlockPos(pillarBase.getX(), pillarTop + 1, pillarBase.getZ());
		while (!level.getBlockState(column).getCollisionShape(level, column).isEmpty() && column.getY() < pillarBase.getY() + pillarHeight) {
			pillarTop = column.getY();
			Litter litter = PiAgentClient.litter();
			if (litter != null) {
				// taken away again once the fight is over (or later, by the clean-up)
				litter.add(level, column, level.getBlockState(column).getBlock(), "escape pillar");
			}
			column = column.above();
			pillarStall = 0;
		}
		boolean high = pillarTop >= pillarBase.getY() + pillarHeight - 1;
		if (!high && pillarTop < pillarBase.getY() && player.onGround() && player.getDeltaMovement().horizontalDistanceSqr() > 0.01 && pillarStall++ < PILLAR_STALL_TICKS) {
			// still moving from a run: it stops first (a jump now would carry it off the column), and the column goes where it stops
			release(mc);
			pillarBase = player.blockPosition();
			return;
		}
		if (!high && pillarTop < pillarBase.getY() && player.onGround() && !player.blockPosition().equals(pillarBase) && canPillar(level, player, pillarHeight)) {
			// jostled onto the next spot before the first block went in (mobs crowding it push it about, and one may now stand
			// where it was, so no block goes in there): the column goes under its feet where it landed
			pillarBase = player.blockPosition();
			pillarTop = pillarBase.getY() - 1;
			column = pillarBase;
		}
		if (high) {
			mc.options.keyJump.setDown(false);
			if (pillarDone && offPillar(player)) {
				noteOffPillar(player);
			} else if (pillarDone) {
				offPillarNoted = false;
				offPillarBy = null;
			}
			if (pillarDone && player.onGround() && offPillar(player)) {
				// knocked off it: on the ground among them again, it decides afresh (a new pillar where it landed, by the limits)
				knockedOff(player, "its pillar");
				pillarDone = false;
				lowerShield(mc, player);
				mode = Mode.FIGHT;
				if (!engaging.isEmpty()) {
					replan(mc, player, engaging);
				}
				return;
			}
			if (!pillarDone && player.onGround()) {
				pillarDone = true;
				PiAgentClient.LOG.info("pi-agent guardian: pillared up at {}", player.blockPosition().toShortString());
			}
			// stand still up there; hit anything that climbs up or flies within reach
			release(mc);
			Mob lunging = recentLunger(engaging, player);
			if (lunging != null && player.getOffhandItem().is(Items.SHIELD)) {
				// a thrust that reaches up here (from higher ground beside it, or a pillar not yet high enough): taken on the shield
				stopEating(mc);
				faceShield(player, lunging, engaging);
				raiseShield(mc, player, true);
				return;
			}
			// hurt, and nothing after it can strike it up here: it eats (health comes back with the food bar full), as a player
			// up out of reach does, before striking down at them
			boolean struck = engaging.stream().anyMatch(threat -> !threat.unreachable() && !threat.creeper());
			if (pillarDone && !struck && (eat != null || player.getHealth() < player.getMaxHealth() && player.canEat(false) && Inventories.bestFood(player) >= 0)) {
				lowerShield(mc, player);
				eatInFlight(mc, player, null);
				return;
			}
			stopEating(mc);
			for (Threat threat : engaging) {
				double distance = Math.sqrt(threat.mob().getBoundingBox().distanceToSqr(player.getEyePosition()));
				if (distance <= player.entityInteractionRange() - 0.25 && !threat.creeper()) {
					if (threat.unreachable() && shieldFromShots(mc, player, engaging)) {
						// one below that cannot strike it waits: a shot due from a shooter comes first
						return;
					}
					player.lookAt(EntityAnchorArgument.Anchor.EYES, threat.mob().getBoundingBox().getCenter());
					if (player.getAttackStrengthScale(0.5f) >= 0.95f) {
						lowerShield(mc, player);
						attack(mc, player, threat.mob());
					} else if (!threat.unreachable()) {
						// one that can strike it up here (climbed up, on higher ground beside it): the shield up while the swing recharges
						raiseShield(mc, player, true);
					} else {
						lowerShield(mc, player);
					}
					return;
				}
			}
			// shooters at it up here (a pillar keeps off blows, not shots): behind the shield while one can come; a shield wears
			// out (a pack of three crossbows wore one through in a minute on a pillar 3 high), so once it is half worn it walls
			// itself in on their side between their shots too, as up where no step takes it off
			boolean worn = shieldWorn(player);
			if (!shieldFromShots(mc, player, engaging, worn)) {
				lowerShield(mc, player);
				if (worn) {
					wallOff(mc, player, engaging);
				}
			}
			return;
		}
		boolean displaced = Math.abs(player.getX() - (pillarBase.getX() + 0.5)) > 1.2 || Math.abs(player.getZ() - (pillarBase.getZ() + 0.5)) > 1.2;
		if (++pillarStall > PILLAR_STALL_TICKS || displaced) {
			mc.options.keyJump.setDown(false);
			// pushed off the column onto the ground beside it, its top above the feet: knocked off too
			boolean beside = !displaced && player.onGround() && pillarTop >= pillarBase.getY() && player.getY() < pillarTop + 0.5;
			displaced |= beside;
			if (displaced) {
				noteOffPillar(player);
			}
			if (displaced && !player.onGround() && !player.isInWater() && !player.isInLava()) {
				// still flying from the blow: land first (where it lands decides what it can do there)
				return;
			}
			if (displaced) {
				knockedOff(player, "while pillaring up");
				Entity flier = pillarFlier(level, player);
				if (flier != null) {
					lowerShield(mc, player);
					fleeFromFlier(flier);
					return;
				}
				// running gets no further from what teleports after it than a new pillar does: it tries again as long as it takes
				if ((pillarTries < PILLAR_TRIES || teleportersOnly(level, engaging)) && canPillar(level, player, pillarHeightFor(engaging))) {
					// start again where it landed (or a few steps on, out of their reach): running gets nowhere against what
					// knocked it there
					pillarWithRoom(mc, player, engaging);
					return;
				}
			}
			// knocked off once too often, or blocked: run instead (from what teleports after it running gets nowhere: a new pillar)
			if (teleportersOnly(level, engaging) && canPillar(level, player, pillarHeightFor(engaging))) {
				pillarWithRoom(mc, player, engaging);
				return;
			}
			PiAgentClient.LOG.info("pi-agent guardian: pillar {} at {} of {} blocks; running ({} engaging, teleporters only {})", displaced ? "knocked off" : "stalled",
				Math.max(0, pillarTop - pillarBase.getY() + 1), pillarHeight, engaging.size(), teleportersOnly(level, engaging));
			lowerShield(mc, player);
			startFlee();
			return;
		}
		int slot = pillarBlock(player, pillarHeight);
		if (slot < 0) {
			lowerShield(mc, player);
			startFlee();
			return;
		}
		if (!Inventories.isScaffold(player.getMainHandItem())) {
			Inventories.holdInMainHand(mc, player, slot);
		}
		release(mc);
		// a mob's body in the spot the next block goes (one up on the column's edge beside it, or crowding into the spot under
		// it): no block goes in there while it stays, so it shoves it out with a blow, as a player does, and builds on
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (!threat.creeper() && mob.getBoundingBox().intersects(new AABB(column)) && player.getAttackStrengthScale(0.5f) >= 0.95f
				&& Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition())) <= player.entityInteractionRange() - 0.25) {
				lowerShield(mc, player);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
				attack(mc, player, mob);
				PiAgentClient.LOG.info("pi-agent guardian: shoved the {} out of the way of its pillar", name(mob));
				mc.options.keyJump.setDown(true);
				return;
			}
		}
		// a melee mob at it while it builds: the shield up toward the nearest (a blocked blow neither hurts nor knocks it off the
		// column); the feet are where the blocks go, whichever way it faces. A lunge coming comes first, from further off
		Mob blowFrom = recentLunger(engaging, player);
		Mob nearestBlow = null;
		for (Threat threat : engaging) {
			if (!threat.creeper() && !threat.ranged() && !threat.unreachable() && threat.distance() <= MELEE_CLOSE
				&& (nearestBlow == null || threat.distance() < nearestBlow.distanceTo(player))) {
				nearestBlow = threat.mob();
			}
		}
		if (blowFrom == null) {
			blowFrom = nearestBlow;
		}
		if (blowFrom != null && player.getOffhandItem().is(Items.SHIELD)) {
			faceShield(player, blowFrom, engaging);
			raiseShield(mc, player, true);
		} else if (!shieldFromShots(mc, player, engaging)) {
			// no blow and no shot coming
			lowerShield(mc, player);
		}
		// an angry enderman within 4 blocks is looked in the eyes (it teleports away) before the blocks go in; the blocks go
		// in under the feet whichever way it looks
		if (!stareAway(player, engaging, null)) {
			player.setXRot(90.0F);
		}
		mc.options.keyJump.setDown(true);
		if (player.getY() >= column.getY() + 1.05 && level.getBlockState(column).canBeReplaced()) {
			BlockPos below = column.below();
			Vec3 hitAt = new Vec3(below.getX() + 0.5, below.getY() + 1.0, below.getZ() + 0.5);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hitAt, Direction.UP, below, false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		}
	}

	/**
	 * Every melee mob after it teleports to it (endermen): running gains no ground on them. With none of them engaging this
	 * moment (teleported off, or below it), the mobs it is getting away from decide: a pillar stalled then, it ran from
	 * them, was caught at once and died (2026-11-20, endermen-pack-survives 1 in 20).
	 */
	private boolean teleportersOnly(ClientLevel level, List<Threat> engaging) {
		boolean any = false;
		for (Threat threat : engaging) {
			if (!threat.creeper() && !threat.ranged()) {
				if (!(threat.mob() instanceof Enderman)) {
					return false;
				}
				any = true;
			}
		}
		if (any) {
			return true;
		}
		for (int id : fledFrom) {
			if (level.getEntity(id) instanceof Mob mob && mob.isAlive() && !(mob instanceof Creeper) && !isRanged(mob)) {
				if (!(mob instanceof Enderman)) {
					return false;
				}
				any = true;
			}
		}
		return any;
	}

	/** No longer on top of this engagement's pillar: beside it, or lower than its top. */
	private boolean offPillar(LocalPlayer player) {
		return Math.abs(player.getX() - (pillarBase.getX() + 0.5)) > 0.9 || Math.abs(player.getZ() - (pillarBase.getZ() + 0.5)) > 0.9
			|| player.getY() < pillarTop + 0.5;
	}

	/** The first tick off its pillar or column: what hurt it last then is what knocked it off. */
	private void noteOffPillar(LocalPlayer player) {
		if (!offPillarNoted) {
			offPillarNoted = true;
			offPillarBy = attacker(player);
		}
	}

	/**
	 * Notes for the report that it came off its pillar, where, and what hurt it last (within two seconds) as it left it, if
	 * anything did.
	 */
	private void knockedOff(LocalPlayer player, String when) {
		Entity by = offPillarNoted ? offPillarBy : attacker(player);
		offPillarNoted = false;
		offPillarBy = null;
		String note = (by != null ? "knocked off " : "came off ") + when + " at " + pillarBase.getX() + " " + (pillarTop + 1) + " " + pillarBase.getZ()
			+ (by != null ? " by " + aMob(name(by)) : "");
		knockedOff.add(note);
		if (by != null && hovering((ClientLevel)player.level(), by)) {
			knockedOffByFlier = by.getId();
			knockedOffByFlierAt = clock;
		}
		PiAgentClient.LOG.info("pi-agent guardian: {}", note);
	}

	/**
	 * The flier that knocked it off a pillar within {@link #FLIER_MEMORY_TICKS}, while alive and about, when the agent's
	 * escape setting leaves the choice to the reflex ("either"): another pillar would be as open to it. Null otherwise.
	 */
	private Entity pillarFlier(ClientLevel level, LocalPlayer player) {
		if (knockedOffByFlier < 0 || clock - knockedOffByFlierAt > FLIER_MEMORY_TICKS || !Policy.escape.equals("either")) {
			return null;
		}
		Entity flier = level.getEntity(knockedOffByFlier);
		return flier != null && flier.isAlive() && flier.distanceTo(player) <= ATTACKER_RADIUS ? flier : null;
	}

	/** Runs for cover instead of pillaring again, because of a flier that knocked it off one; says so once in the report. */
	private void fleeFromFlier(Entity flier) {
		String note = "did not pillar up: " + aMob(name(flier)) + " that flies knocked it off a pillar " + Math.max(1, Math.round((clock - knockedOffByFlierAt) / 20.0))
			+ " s before; ran for cover instead";
		if (knockedOff.stream().noneMatch(line -> line.startsWith("did not pillar up"))) {
			knockedOff.add(note);
			PiAgentClient.LOG.info("pi-agent guardian: {}", note);
		}
		startFlee();
	}

	/** Standing on top of an escape pillar the bot built (the block under the feet is one of its own). */
	private static boolean onOwnPillar(Minecraft mc, LocalPlayer player) {
		Litter litter = PiAgentClient.litter();
		BlockPos below = player.blockPosition().below();
		return litter != null && player.onGround() && !mc.level.getBlockState(below).isAir() && litter.isEntry(mc.level, below);
	}

	private static final int DESCEND_STALL_TICKS = 400;

	/** Dig away the pillar block underfoot, top down, dropping onto the next; on the ground again, carry on as after any fight. */
	private void tickDescend(Minecraft mc, LocalPlayer player) {
		if (!player.onGround()) {
			return;
		}
		if (!onOwnPillar(mc, player)) {
			stopDescendDig(mc);
			descended = true;
			pillarDone = false;
			afterFight(mc, player);
			return;
		}
		if (++descendTicks > DESCEND_STALL_TICKS) {
			// cannot get it down (no tool good enough, say): leave it for the clean-up and stay put
			stopDescendDig(mc);
			descended = true;
			afterFight(mc, player);
			return;
		}
		release(mc);
		BlockPos below = player.blockPosition().below();
		player.setXRot(90.0F);
		if (!descendDigging) {
			int tool = Inventories.bestTool(player, mc.level.getBlockState(below));
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			}
			mc.gameMode.startDestroyBlock(below, Direction.UP);
			descendDigging = true;
		} else {
			mc.gameMode.continueDestroyBlock(below, Direction.UP);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		if (mc.level.getBlockState(below).isAir()) {
			descendDigging = false;
		}
	}

	private void stopDescendDig(Minecraft mc) {
		if (descendDigging && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		descendDigging = false;
	}

	// ---- digging in -------------------------------------------------------------------------------------------------

	/** Holes begun in one engagement (knocked out of one, or one that took too long) before the pillar or a run. */
	private static final int DIG_TRIES = 2;
	/** Each block of the hole breaks this fast or faster with what it carries (dirt or sand by hand, stone with a pickaxe). */
	private static final double DIG_BLOCK_TICKS = 24;
	/** The hole dug and closed over within this many ticks, or it gives up on it (blows that push it about, a block that will not go). */
	private static final int DIG_TICKS = 120;
	/** Coming out: each step (the block overhead, filling the hole in, the block beside it) given up after this many ticks. */
	private static final int DIG_OUT_TICKS = 400;
	/** Pushed this far (blocks, flat) from the middle of the hole while digging it, it gives up on it. */
	private static final double DIG_AWAY = 2.5;

	/** A melee mob after it that a pillar does not keep off: one that climbs walls, up the pillar's sides too. */
	private static boolean pillarWontHold(List<Threat> engaging) {
		for (Threat threat : engaging) {
			if (!threat.creeper() && !threat.ranged() && !threat.unreachable() && threat.mob() instanceof Spider) {
				return true;
			}
		}
		return false;
	}

	/** Blocks for the hole's top: ones it breaks quickly again first, else any it builds with (cobblestone without a pickaxe). */
	private static int shelterBlock(LocalPlayer player, int count) {
		int slot = Inventories.scaffoldBlock(player, count, true);
		return slot >= 0 ? slot : Inventories.scaffoldBlock(player, count, false);
	}

	private static boolean solid(ClientLevel level, BlockPos pos) {
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	/** Shut in by blocks: on all four sides at its feet and at its head, and right over its head. Nothing's blow gets at it there. */
	static boolean sealedIn(ClientLevel level, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		if (player.getBoundingBox().maxY > feet.getY() + 2 || !solid(level, feet.above(2))) {
			return false;
		}
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			if (!solid(level, feet.relative(direction)) || !solid(level, feet.above().relative(direction))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Room to dig in where it stands: two blocks under its feet that break quickly with what it carries, solid all round
	 * them (no water, lava or cave beside), a floor under them, and blocks for the one overhead (and for one beside the
	 * hole's top to set that against, when nothing there is solid).
	 */
	private static boolean canDigIn(ClientLevel level, LocalPlayer player) {
		if (!player.onGround() || player.isInWater() || player.isInLava() || player.getY() - Math.floor(player.getY()) > 0.01) {
			return false;
		}
		BlockPos feet = player.blockPosition();
		for (int dy = 1; dy <= 2; dy++) {
			BlockPos pos = feet.below(dy);
			BlockState state = level.getBlockState(pos);
			if (!solid(level, pos) || !state.getFluidState().isEmpty() || state.hasBlockEntity() || state.getDestroySpeed(level, pos) < 0 || hazard(level, pos)
				|| Inventories.breakTicks(player, state) > DIG_BLOCK_TICKS) {
				return false;
			}
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos side = pos.relative(direction);
				if (!solid(level, side) || !level.getBlockState(side).getFluidState().isEmpty() || hazard(level, side)) {
					return false;
				}
			}
		}
		BlockPos floor = feet.below(3);
		if (!solid(level, floor) || hazard(level, floor)) {
			return false;
		}
		boolean against = capAgainst(level, feet) != null;
		return shelterBlock(player, against ? 1 : 2) >= 0 && (against || sideSpot(level, feet) != null);
	}

	/** A block beside {@code cap} (or over it) with a face to set a block in {@code cap} against; null if none. */
	private static BlockPos capAgainst(ClientLevel level, BlockPos cap) {
		for (Direction direction : new Direction[] {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
			BlockPos pos = cap.relative(direction);
			if (level.getBlockState(pos).isFaceSturdy(level, pos, direction.getOpposite())) {
				return pos;
			}
		}
		return null;
	}

	/** Where a block can go on the ground beside {@code feet} (nothing standing in it), to set the one overhead against later. */
	private static BlockPos sideSpot(ClientLevel level, BlockPos feet) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos pos = feet.relative(direction);
			BlockState state = level.getBlockState(pos);
			if (state.canBeReplaced() && state.getFluidState().isEmpty() && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
				&& level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new AABB(pos)).isEmpty()) {
				return pos;
			}
		}
		return null;
	}

	/**
	 * Digs in, as a player does from what it cannot outrun or out-climb: two blocks straight down where it stands, and a
	 * block over its head once it is down (with one put beside the hole's top first when there is nothing to set it
	 * against). Shut in there no blow gets at it: it eats, waits for them to go, then breaks the block overhead, fills the
	 * hole in under its feet (with what it dug out, where it can) and takes the block beside it away.
	 */
	private void startDig(Minecraft mc, LocalPlayer player) {
		stopNav();
		release(mc);
		stopEating(mc);
		mode = Mode.DIG;
		digTries++;
		digBase = player.blockPosition();
		digStage = capAgainst(mc.level, digBase) != null ? DigStage.DIG : DigStage.SIDE;
		digStageTicks = 0;
		digging = null;
		digSide = null;
		digCalm = 0;
		dugOut.clear();
		readyShield(mc, player);
		PiAgentClient.LOG.info("pi-agent guardian: digging in at {}", digBase.toShortString());
	}

	private void tickDig(Minecraft mc, LocalPlayer player, List<Threat> threats, List<Threat> engaging) {
		ClientLevel level = mc.level;
		digStageTicks++;
		BlockPos bottom = digBase.below(2);
		BlockPos feet = player.blockPosition();
		boolean inColumn = feet.getX() == digBase.getX() && feet.getZ() == digBase.getZ();
		boolean atBottom = inColumn && player.onGround() && player.getY() < bottom.getY() + 0.5;
		boolean hostile = threats.stream().anyMatch(threat -> threat.distance() <= CHASE_RADIUS);
		Litter litter = PiAgentClient.litter();
		if (digStage.ordinal() < DigStage.IN.ordinal()) {
			// a blow pushes it off the spot: it digs on from where it is and steps back over the hole; pushed further, or
			// getting nowhere, it gives up on this hole
			double away = new Vec3(digBase.getX() + 0.5 - player.getX(), 0, digBase.getZ() + 0.5 - player.getZ()).horizontalDistance();
			if (away > DIG_AWAY && player.onGround() || digStageTicks > DIG_TICKS && !atBottom) {
				digGiveUp(mc, player, engaging, away > DIG_AWAY ? "knocked away from the hole" : "it took too long");
				return;
			}
			lowerShield(mc, player);
		}
		switch (digStage) {
			case SIDE -> {
				if (capAgainst(level, digBase) != null) {
					digStage = DigStage.DIG;
					return;
				}
				BlockPos side = sideSpot(level, digBase);
				int slot = shelterBlock(player, 2);
				if (side == null || slot < 0) {
					digGiveUp(mc, player, engaging, side == null ? "no room beside it for a block" : "no blocks left");
					return;
				}
				release(mc);
				holdForPlacing(mc, player, slot);
				Vec3 hit = new Vec3(side.getX() + 0.5, side.getY(), side.getZ() + 0.5);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
				mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, side.below(), false));
				player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
				if (solid(level, side)) {
					digSide = side;
					if (litter != null) {
						litter.add(level, side, level.getBlockState(side).getBlock(), "escape shelter");
					}
					digStage = DigStage.DIG;
				}
			}
			case DIG -> {
				BlockPos target = solid(level, digBase.below()) ? digBase.below() : solid(level, bottom) ? bottom : null;
				if (target == null) {
					stopDig(mc);
					release(mc);
					if (atBottom) {
						digStage = DigStage.CAP;
						digStageTicks = 0;
					}
					return;
				}
				// over the middle of the hole, so the body drops into it (a player 0.6 wide straddling its edge stays up)
				Vec3 off = new Vec3(digBase.getX() + 0.5 - player.getX(), 0, digBase.getZ() + 0.5 - player.getZ());
				release(mc);
				if (off.horizontalDistance() > 0.15) {
					float yaw = (float)(Mth.atan2(off.z, off.x) * Mth.RAD_TO_DEG) - 90.0F;
					player.setYRot(yaw);
					player.setYHeadRot(yaw);
					mc.options.keyUp.setDown(true);
				}
				player.setXRot(90.0F);
				if (!player.onGround() || !inColumn && !target.equals(digBase.below())) {
					// dropping into it (digging in the air is five times slower), or back over the hole first
					return;
				}
				if (!target.equals(digging)) {
					dugOut.add(level.getBlockState(target));
				}
				digAt(mc, player, target, Direction.UP);
			}
			case CAP -> {
				stopDig(mc);
				release(mc);
				if (solid(level, digBase)) {
					sealed(mc, player);
					return;
				}
				if (!atBottom) {
					return;
				}
				BlockPos against = capAgainst(level, digBase);
				int slot = shelterBlock(player, 1);
				if (against == null || slot < 0) {
					digGiveUp(mc, player, engaging, against == null ? "nothing to set a block against overhead" : "no blocks left");
					return;
				}
				holdForPlacing(mc, player, slot);
				Direction face = Direction.UP;
				for (Direction direction : Direction.values()) {
					if (against.relative(direction).equals(digBase)) {
						face = direction;
					}
				}
				Vec3 hit = Vec3.atCenterOf(against).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
				mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, against, false));
				player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
				if (solid(level, digBase)) {
					sealed(mc, player);
				}
			}
			case IN -> {
				release(mc);
				lowerShield(mc, player);
				if (!sealedIn(level, player)) {
					if (atBottom && !solid(level, digBase)) {
						// the block overhead is gone: put another
						digStage = DigStage.CAP;
						digStageTicks = 0;
						return;
					}
					stopEating(mc);
					digGiveUp(mc, player, engaging, "no longer shut in");
					return;
				}
				// nothing can strike it here: hurt, it eats (health comes back with the food bar full)
				if (eat != null || player.getHealth() < player.getMaxHealth() && player.canEat(false) && Inventories.bestFood(player) >= 0) {
					eatInFlight(mc, player, null);
				}
				if (hostile || Litter.hostileNear(level, player) || provokedNear(level, player)) {
					// monsters about (out of its sight they lose interest, and are back at it as soon as it comes out): it stays in
					digCalm = 0;
				} else if (eat == null && ++digCalm >= CALM_TICKS) {
					PiAgentClient.LOG.info("pi-agent guardian: coming out of its hole at {}", digBase.toShortString());
					digStage = DigStage.OUT_CAP;
					digStageTicks = 0;
				}
			}
			case OUT_CAP -> {
				release(mc);
				if (hostile && solid(level, digBase)) {
					stopDig(mc);
					digStage = DigStage.IN;
					digCalm = 0;
					return;
				}
				if (!solid(level, digBase)) {
					stopDig(mc);
					digStage = DigStage.OUT_FILL;
					digStageTicks = 0;
					return;
				}
				if (digStageTicks > DIG_OUT_TICKS) {
					stopDig(mc);
					dugOutDone(mc, player, false);
					return;
				}
				player.setXRot(-90.0F);
				digAt(mc, player, digBase, Direction.DOWN);
			}
			case OUT_FILL -> {
				BlockPos fill = !solid(level, bottom) ? bottom : !solid(level, digBase.below()) ? digBase.below() : null;
				if (fill == null) {
					release(mc);
					digStage = DigStage.OUT_SIDE;
					digStageTicks = 0;
					return;
				}
				if (hostile && atBottom) {
					// back before it got out: shut itself in again
					release(mc);
					digStage = DigStage.CAP;
					digStageTicks = 0;
					return;
				}
				int slot = refillBlock(player);
				if (slot < 0 || digStageTicks > DIG_OUT_TICKS) {
					release(mc);
					dugOutDone(mc, player, false);
					return;
				}
				holdForPlacing(mc, player, slot);
				player.setXRot(90.0F);
				mc.options.keyJump.setDown(true);
				if (player.getY() >= fill.getY() + 1.05 && level.getBlockState(fill).canBeReplaced()) {
					BlockPos below = fill.below();
					Vec3 hitAt = new Vec3(below.getX() + 0.5, below.getY() + 1.0, below.getZ() + 0.5);
					mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hitAt, Direction.UP, below, false));
					player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
				}
			}
			case OUT_SIDE -> {
				release(mc);
				if (digSide != null && solid(level, digSide) && litter != null && litter.isEntry(level, digSide) && digStageTicks <= DIG_OUT_TICKS && player.onGround()) {
					player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(digSide));
					digAt(mc, player, digSide, Direction.UP);
					return;
				}
				stopDig(mc);
				dugOutDone(mc, player, true);
			}
		}
	}

	/** The block overhead is in: it is shut in. */
	private void sealed(Minecraft mc, LocalPlayer player) {
		Litter litter = PiAgentClient.litter();
		if (litter != null) {
			litter.add(mc.level, digBase, mc.level.getBlockState(digBase).getBlock(), "escape shelter");
		}
		dugIn = true;
		digStage = DigStage.IN;
		digStageTicks = 0;
		digCalm = 0;
		PiAgentClient.LOG.info("pi-agent guardian: dug in at {}", digBase.below(2).toShortString());
	}

	/** Out of the hole (or as far as it could get): the fight is over, as after any other. */
	private void dugOutDone(Minecraft mc, LocalPlayer player, boolean filled) {
		release(mc);
		climbedOut = filled;
		mode = Mode.FIGHT;
		PiAgentClient.LOG.info("pi-agent guardian: {} at {}", filled ? "came out and filled its hole in" : "could not get out and fill its hole in", digBase.toShortString());
		afterFight(mc, player);
	}

	private void digGiveUp(Minecraft mc, LocalPlayer player, List<Threat> engaging, String why) {
		stopDig(mc);
		release(mc);
		lowerShield(mc, player);
		String note = "gave up digging in at " + at(digBase) + ": " + why;
		knockedOff.add(note);
		PiAgentClient.LOG.info("pi-agent guardian: {}", note);
		mode = Mode.FIGHT;
		if (!engaging.isEmpty()) {
			replan(mc, player, engaging);
		}
	}

	/** One tick of breaking {@code pos} with the best tool carried for it. */
	private void digAt(Minecraft mc, LocalPlayer player, BlockPos pos, Direction face) {
		if (!pos.equals(digging)) {
			stopDig(mc);
			int tool = Inventories.bestTool(player, mc.level.getBlockState(pos));
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			}
			mc.gameMode.startDestroyBlock(pos, face);
			digging = pos.immutable();
		} else {
			mc.gameMode.continueDestroyBlock(pos, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		if (mc.level.getBlockState(pos).isAir()) {
			digging = null;
		}
	}

	private void stopDig(Minecraft mc) {
		if (digging != null && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		digging = null;
	}

	private static void holdForPlacing(Minecraft mc, LocalPlayer player, int slot) {
		if (player.getMainHandItem() != player.getInventory().getItem(slot)) {
			Inventories.holdInMainHand(mc, player, slot);
		}
	}

	/** A block to fill the hole in with: what was dug out of it (or ground of the same kind) first, else any it builds with. */
	private int refillBlock(LocalPlayer player) {
		for (BlockState was : dugOut) {
			String path = BuiltInRegistries.BLOCK.getKey(was.getBlock()).getPath();
			Set<String> same = Changes.sameGroundGroups().stream().filter(group -> group.contains(path)).findFirst().orElse(Set.of(path));
			int slot = Inventories.find(player, stack -> stack.getItem() instanceof net.minecraft.world.item.BlockItem block
				&& same.contains(BuiltInRegistries.BLOCK.getKey(block.getBlock()).getPath()));
			if (slot >= 0) {
				return slot;
			}
		}
		return Inventories.scaffoldBlock(player, 1, false);
	}

	private void startFlee() {
		if (mode != Mode.FLEE) {
			PiAgentClient.LOG.info("pi-agent guardian: running (from {})", mode.name().toLowerCase(Locale.ROOT));
		}
		mode = Mode.FLEE;
		fled = true;
		pillarWanted = false;
		fleeNav = false;
		fleeFrom = null;
		fleeAway = null;
		// the way to cover is worked out afresh for this escape (the tick count starts over with each engagement)
		coverDir = null;
		coverAt = 0;
		coverLogged = null;
		shieldWalkAt = -1;
		gainAt = -1;
		runUntil = 0;
		breakOutAt = -1;
		corneredUntil = 0;
		dodgeHeading = null;
		ashore = null;
		ashoreAt = NOT_LOOKED;
		// the tick count starts over with each engagement: a side chosen in an earlier one would hold until it caught up
		dodgeFrom = ticks;
		holdAt = null;
		holdPath = List.of();
		holdCheckAt = ticks;
	}

	/**
	 * Run from the chasers: sprint straight away, jumping as it sprints on open ground (turning aside from drops and
	 * hazards), which outpaces a zombie and a pillager; when that gets stuck, Baritone's run-away goal finds a walkable way
	 * out for a few seconds. With a shield,
	 * a shooter about to loose at it is faced with the shield up while it walks away backwards; low on health (or too
	 * hungry to sprint) it eats on the way, unless a melee mob is close behind. From shooters it runs for cover, or with
	 * none near across their line of fire, side to side, and not into water; walking behind the shield that gets it no
	 * further from them (a pack's shots come one after another) gives way to a run.
	 */
	private void tickFlee(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		if (guardBlast(mc, player, engaging)) {
			return;
		}
		if (mode == Mode.FLEE && pillarWanted && player.onGround() && canPillar(mc.level, player, pillarHeightFor(engaging))
			&& (nearestMelee(engaging) >= PILLAR_ROOM || ticks - pillarRoomFrom >= PILLAR_ROOM_TICKS)) {
			// far enough ahead to put a pillar in before they get here
			release(mc);
			startPillar(mc, player, engaging);
			return;
		}
		if (mode == Mode.COVER) {
			for (Threat threat : engaging) {
				if (!threat.outOfReach() || !threat.ranged()) {
					// something it can fight came along: that comes first
					stopNav();
					release(mc);
					lowerShield(mc, player);
					stopEating(mc);
					mode = threat.creeper() ? Mode.CREEPER : Mode.FIGHT;
					return;
				}
			}
			if (!stuckUp && engaging.stream().noneMatch(threat -> threat.mob().hasLineOfSight(player))) {
				// behind cover: stay there until they lose interest, eating if it needs to
				stopNav();
				release(mc);
				lowerShield(mc, player);
				if (eat != null || hungryInFlight(player, engaging)) {
					eatInFlight(mc, player, null);
				}
				return;
			}
		}
		if (standAt != null && (meleeClose(engaging) || player.isInWater() || !player.getOffhandItem().is(Items.SHIELD) || shootersAllRound(player, engaging))) {
			// something that strikes came close (walls do not keep it off), no shield to stand behind, or shooters all round it
			// (come round its walls): on as before
			if (shootersAllRound(player, engaging)) {
				PiAgentClient.LOG.info("pi-agent guardian: shooters all round it where it stood: running");
			}
			standAt = null;
		}
		boolean standing = standAt != null && !stuckUp;
		if ((stuckUp || standing) && engaging.stream().anyMatch(Threat::ranged)) {
			// up where no step takes it off (a pillar higher than a harmless drop): a run gets nowhere there and only lowers the
			// shield (2026-11-21: on its pillar by a lake, it ran on the spot from trident drowned, the shield down between, and
			// died). It stands behind the shield across the shooters while a shot can come, and walls itself in on their side
			// between shots: a shield wears out (a trident blocked on hard takes 13 of its 336), and one held up for the shot due
			// next as well leaves no gap to put a block in (2026-12-24, scaffold-skeletons: behind it for 15 s on end, no wall
			// finished, shot off its column from the side it did not cover). The same where it stands its
			// ground on the ground (standAt): shooters that keep up with a run shoot it in the back
			stopNav();
			release(mc);
			if (standing) {
				// nothing to run after once they lose sight of it
				fleeAway = null;
				keepToCell(mc, player, standAt);
			}
			if (eat != null && soonestShot(mc.level, player, engaging) <= SHIELD_LEAD_TICKS) {
				// a meal is not finished before the shot lands: the shield comes first
				stopEating(mc);
			}
			if (eat == null && shieldFromShots(mc, player, engaging, true)) {
				return;
			}
			if (eat == null) {
				lowerShield(mc, player);
				if (standing && strikeShooter(mc, player, engaging)) {
					return;
				}
				if (wallOff(mc, player, engaging)) {
					standOpenTicks = 0;
					return;
				}
				if (standing && engaging.stream().anyMatch(threat -> threat.ranged() && inSight(threat.mob(), player)) && ++standOpenTicks > STAND_OPEN_TICKS) {
					// still in their sight with nothing more to wall (from higher ground, say): it runs again
					PiAgentClient.LOG.info("pi-agent guardian: still in their sight with its walls up: running");
					standAt = null;
					runUntil = ticks + BREAK_OUT_TICKS;
					return;
				}
			}
			// between their shots, with time for a meal before the next (or none sees it), it eats if it needs to
			if (eat != null || hungryInFlight(player, engaging) && soonestShot(mc.level, player, engaging) >= MEAL_CLEAR_TICKS) {
				eatInFlight(mc, player, null);
			}
			return;
		}
		if (mode == Mode.COVER) {
			if (++coverTicks > COVER_TICKS) {
				coverFailed = true;
				handBackUntil = clock + COVER_TICKS;
				finish(mc, player, null);
				return;
			}
		}
		readyShield(mc, player);
		if (swimAshore(mc, player, engaging)) {
			return;
		}
		List<Threat> pressing = pressing(engaging);
		Vec3 center = Vec3.ZERO;
		for (Threat threat : pressing) {
			center = center.add(threat.mob().position());
		}
		center = center.scale(1.0 / pressing.size());
		Vec3 toThreats = center.subtract(player.position()).multiply(1, 0, 1);
		swapWornShield(mc, player, engaging);
		if (holdAgainst(mc, player, engaging, toThreats)) {
			return;
		}
		// shooters that can see it: run where something solid comes between them soonest, not straight across the open
		List<Mob> shooters = new ArrayList<>();
		List<Mob> hideFrom = new ArrayList<>();
		for (Threat threat : pressing) {
			if (threat.ranged() && threat.mob().hasLineOfSight(player)) {
				shooters.add(threat.mob());
				hideFrom.add(threat.mob());
			} else if (threat.mob().getId() == knockedOffByFlier && threat.mob().hasLineOfSight(player)) {
				// and a flier that knocked it off its pillar: cover is somewhere it cannot see it (under something solid)
				hideFrom.add(threat.mob());
			}
		}
		if ((!hideFrom.isEmpty() || pressing.stream().anyMatch(Threat::ranged)) && toThreats.lengthSqr() > 1e-6) {
			// chosen afresh twice a second, and at once when the way chosen meets water or a wall within 3 blocks (knocked aside, or the
			// pack moved round)
			// (hemmed in, no way is clear that far: it keeps to the step it took while that is open, instead of turning back and
			// forth on the spot at every look, 2026-12-24)
			if (coverDir == null || ticks - coverAt >= 10 || !(hemmedIn ? clearWay(mc.level, player, coverDir, 1, false) : clearWay(mc.level, player, coverDir, 3))) {
				hemmedIn = false;
				Vec3 away = toThreats.scale(-1);
				Vec3 cover = hideFrom.isEmpty() ? null : coverDirection(mc.level, player, hideFrom, away);
				String decision;
				if (cover != null) {
					coverDir = cover;
					double turned = turned(away, cover);
					decision = Math.abs(turned) < 1 ? "straight away to cover" : "turned " + Math.round(turned) + " degrees for cover";
				} else {
					// no cover near: across the line of fire of those in sight (not with a melee mob close behind: it would catch
					// up), and not into water (a swimmer is slow, and sinks) or a wall
					boolean across = !shooters.isEmpty() && !meleeClose(engaging);
					if (across && (ticks - dodgeFrom >= DODGE_TICKS || ticks < dodgeFrom)) {
						dodgeSide = -dodgeSide;
						dodgeFrom = ticks;
					}
					// side to side about a heading kept while straight away stays within a right angle of it: taken afresh
					// each time, the pack following behind one side and then the other turned the run round in a wide circle
					if (dodgeHeading == null || dodgeHeading.dot(away.normalize()) < Math.cos(Math.toRadians(DODGE_HEADING_DEGREES))) {
						dodgeHeading = new Vec3(away.x, 0, away.z).normalize();
					}
					Vec3 from = across ? dodgeHeading : away;
					double turn = openWay(mc.level, player, from, away, across ? dodgeSide : 0);
					if (Double.isNaN(turn) && across) {
						// no way across open: any way off from them that is
						from = away;
						turn = openWay(mc.level, player, from, away, 0);
					}
					if (Double.isNaN(turn)) {
						// hemmed in (water, walls) within a few blocks every way off from them: out onto dry ground, whichever way
						// that is nearest, before anything else
						Vec3 dry = dryStep(mc.level, player, away);
						coverDir = dry != null ? dry : away.normalize();
						hemmedIn = dry != null;
						decision = dry != null ? "turned " + Math.round(turned(away, dry)) + " degrees to stay on dry ground" : "straight away (no cover near, no open way)";
					} else {
						if (across && turn != 0) {
							dodgeSide = turn > 0 ? 1 : -1;
						}
						coverDir = new Vec3(from.x, 0, from.z).normalize().yRot((float)Math.toRadians(turn));
						decision = turn == 0 ? "straight away (no cover near)"
							: across && Math.abs(turn) == DODGE_DEGREES ? "turned " + Math.round(turned(away, coverDir)) + " degrees across their line of fire (no cover near)"
							: "turned " + Math.round(turned(away, coverDir)) + " degrees, open ground (no cover near)";
					}
				}
				coverAt = ticks;
				if (!decision.equals(coverLogged)) {
					coverLogged = decision;
					PiAgentClient.LOG.info("pi-agent guardian: running from {} shooter(s), {}", hideFrom.size(), decision);
				}
			}
			toThreats = coverDir.scale(-toThreats.length());
		} else {
			coverDir = null;
		}
		fleeAway = toThreats;
		boolean meleeClose = meleeClose(engaging);
		boolean shield = player.getOffhandItem().is(Items.SHIELD);
		List<Mob> exposed = shooters;
		if (shield) {
			// past an edge or in the air, a shooter's line to the body can be open before its line to the eyes
			for (Threat threat : engaging) {
				Mob mob = threat.mob();
				if (threat.ranged() && !shooters.contains(mob) && threat.distance() <= shotRange(mob) && exposedTo(mob, player)) {
					if (exposed == shooters) {
						exposed = new ArrayList<>(shooters);
					}
					exposed.add(mob);
				}
			}
		}
		Mob next = nextShooter(exposed, player);
		Projectile flying = incoming(mc.level, player, shield);
		int soonest = flying != null ? 0 : next == null ? Integer.MAX_VALUE : shotIn(next);
		boolean breakOut = ticks < runUntil;
		// how far each break-out run got it from them: one that got it no further (a wall behind, the way off past them) leaves
		// it cornered for a while, where a run only turns its back on shots due
		if (breakOut && breakOutAt < 0) {
			breakOutAt = ticks;
			breakOutGap = Gap.of(pressing);
		} else if (!breakOut && breakOutAt >= 0) {
			double gained = breakOutGap.gained(player);
			if (gained < SHIELD_WALK_GAIN) {
				if (ticks >= corneredUntil) {
					PiAgentClient.LOG.info("pi-agent guardian: a {} s run got it {} blocks further off: cornered, behind the shield while a shot is due",
						(ticks - breakOutAt) / 20, String.format(Locale.ROOT, "%.1f", gained));
				}
				corneredUntil = ticks + CORNERED_TICKS;
			} else {
				corneredUntil = 0;
			}
			breakOutAt = -1;
		}
		// The shield is up in time for every shot due: raised once the arrow is seen, from a few blocks off, it is still within
		// its block delay when the arrow lands (2026-11-25, bolt after bolt through a shield it logged as up; 2026-12-24,
		// cave-skeletons: most arrows that hit it running). But a break-out run in the open goes on between their shots, turning
		// only for one in the air: it gets it away, where stopping for each shot due keeps a pack with it (2026-12-24,
		// crossbow-pack-retreat: they walked with it for 45 s and it never got to eat). Cornered, hemmed in or with one that
		// strikes close by, a run gets it nowhere, and the shot comes first
		boolean running = breakOut && ticks >= corneredUntil && !hemmedIn && !meleeClose;
		boolean shotDue = shield && (flying != null || !running && soonest <= Math.max(SHIELD_LEAD_TICKS, shieldLead(player)));
		if (shotDue || shieldUp && !breakOut && !meleeClose && soonest <= SHIELD_HOLD_TICKS) {
			shotDueAt = ticks;
		}
		Vec3 shotFace = !shield || flying == null ? null : strikeFacing(player, flying, incomingAll(mc.level, player));
		Threat heels = shield ? blowComing(player, engaging) : null;
		// (a shield need only face a shot as it lands: until then it covers the blow)
		if (heels != null && guardHeels(mc, player, engaging, heels, toThreats, shotDue, flying != null && landsIn(flying, player) <= SHOT_LANDS_TICKS + lagTicks(player) ? shotFace : null)) {
			// a melee mob at its heels (one as fast as a run, a baby zombie, or the way out hemmed in): with its back to it, every
			// blow lands (2026-11-24: hit in the back running from zombies, the shield down, until it was alight and burned)
			return;
		}
		// a shot is due (or one is in the air): the shield stays up a moment after, for the shot just loosed; and a lunge coming
		// (a spear lowered, coming on faster than a run gets away): faced behind the shield, close as it is
		Mob lunging = shield ? recentLunger(engaging, player) : null;
		// getting away from shooters (running, or behind the shield) that get it no further from them in a while: they keep up
		// with it, or it is hemmed in where it runs (2026-11-22: three pillagers kept within 2-8 blocks of it in a hollow for
		// 45 s, and shot it dead in the back as it ran). It stands its ground instead, where it can
		if (pressing.stream().anyMatch(Threat::ranged) && !meleeClose) {
			if (gainAt < 0) {
				gainAt = ticks;
				gainGap = Gap.of(pressing);
			} else if (ticks - gainAt >= SHIELD_WALK_TICKS) {
				double gained = gainGap.gained(player);
				if (gained < SHIELD_WALK_GAIN && canStand(player, engaging)) {
					standHere(player, String.format(Locale.ROOT, "%d s getting away got it %.1f blocks further off", (ticks - gainAt) / 20, gained));
					return;
				}
				// no gain, but not where it can stand this moment (in the air at a jump, say): the next moments are checked too
				if (gained >= SHIELD_WALK_GAIN || ticks - gainAt >= 2 * SHIELD_WALK_TICKS) {
					gainAt = ticks;
					gainGap = Gap.of(pressing);
				}
			}
		} else {
			gainAt = -1;
		}
		boolean block = shield && (lunging != null || (!running || flying != null) && ticks - shotDueAt <= SHIELD_AFTER_TICKS);
		if (eat != null && block) {
			// a meal is not finished before the shot lands: the shield comes first
			stopEating(mc);
		}
		// a meal only while no shot can come before it is eaten (out of their range, or between their shots)
		if (eat != null || !block && hungryInFlight(player, engaging) && flying == null && soonest >= MEAL_CLEAR_TICKS) {
			stopNav();
			lowerShield(mc, player);
			eatInFlight(mc, player, toThreats);
			fleeFrom = player.position();
			fleeCheck = ticks;
			return;
		}
		if (heels == null && lunging == null && flying == null && soonest > shieldLead(player) && strikeNearShooter(mc, player, engaging)) {
			return;
		}
		if (block) {
			// a shot is coming: shield up toward it, backing away; the run goes on between shots
			stopNav();
			if (lunging != null) {
				faceShield(player, lunging, engaging);
				raiseShield(mc, player, true);
			} else {
				Vec3 face = shotFace != null ? shotFace : shieldFacing(player, exposed, next, toThreats);
				for (Threat threat : engaging) {
					if (!threat.ranged() && !threat.creeper() && !threat.unreachable() && threat.distance() <= SHIELD_COVER_DISTANCE) {
						// and, turned a little, the nearest that strikes (engaging is nearest first)
						face = coveringToo(face, threat.mob().position().subtract(player.position()));
						break;
					}
				}
				faceRetreatShield(mc, player, face);
			}
			if (shieldUp) {
				mc.options.keySprint.setDown(false);
				// from shooters, down off a ledge as high as its pillar too (a 3-block drop does not hurt), behind the shield
				walkToward(mc, player, toThreats.scale(-1), lunging == null ? 4 : 3);
				fleeFrom = player.position();
				fleeCheck = ticks;
				if (lunging == null) {
					if (shieldWalkAt < 0 || ticks - shieldUpAt > SHIELD_WALK_GAP) {
						shieldWalkAt = ticks;
						shieldWalkGap = Gap.of(pressing);
					} else if (ticks - shieldWalkAt >= SHIELD_WALK_TICKS) {
						double gained = shieldWalkGap.gained(player);
						if (gained < SHIELD_WALK_GAIN) {
							if (canStand(player, engaging)) {
								// they keep up with it: a run gets no further either, only with its back to them and the shield down
								// between (2026-11-22: three pillagers kept within 2-8 blocks of it for 45 s, and shot it dead in the
								// back). It stands its ground here and walls itself in on their side between their shots
								standHere(player, String.format(Locale.ROOT, "%d s behind the shield got it %.1f blocks further off", SHIELD_WALK_TICKS / 20,
									gained));
								return;
							}
							runUntil = ticks + BREAK_OUT_TICKS;
							PiAgentClient.LOG.info("pi-agent guardian: {} s behind the shield got it {} blocks further off: running", SHIELD_WALK_TICKS / 20,
								String.format(Locale.ROOT, "%.1f", gained));
						}
						shieldWalkAt = ticks;
						shieldWalkGap = Gap.of(pressing);
					}
					shieldUpAt = ticks;
				}
				return;
			}
		}
		lowerShield(mc, player);
		Navigator nav = runner.navigator();
		if (fleeNav) {
			if (nav.poll().phase() == Navigator.Phase.RUNNING && ticks - fleeCheck < 100) {
				mc.options.keySprint.setDown(true);
				return;
			}
			nav.cancel();
			fleeNav = false;
			fleeFrom = player.position();
			fleeCheck = ticks;
		}
		if (fleeFrom == null) {
			fleeFrom = player.position();
			fleeCheck = ticks;
		}
		boolean stepped = runAway(mc, player, toThreats);
		if (stepped && player.onGround() && !player.isInWater() && player.isSprinting() && !player.horizontalCollision
			&& Footing.safeToJump(mc.level, player, Vec3.directionFromRotation(0, player.getYRot())) && !cloudOverJump(mc.level, player)
			&& (coverDir == null || clearWay(mc.level, player, Vec3.directionFromRotation(0, player.getYRot()), 4))) {
			// jumping at a sprint is faster than a sprint: a pack that keeps up with one falls behind (not from shooters with
			// water or a wall within the jump's reach: it would carry it on in)
			mc.options.keyJump.setDown(true);
		}
		if (ticks - fleeCheck >= 20) {
			// a second of sprinting covers over 5 blocks; much less means a wall or a hole is in the way
			boolean stuck = player.position().distanceTo(fleeFrom) < 2.5;
			fleeFrom = player.position();
			fleeCheck = ticks;
			if ((stuck || !stepped) && nav != null) {
				release(mc);
				nav.runAway(BlockPos.containing(center), 24);
				fleeNav = true;
				if (breakOut) {
					// a way down or round found for it: taken before the shield goes up again
					runUntil = ticks + BREAK_OUT_NAV_TICKS;
				}
			}
		}
	}

	/**
	 * The threats it runs from: while some can get at it soon (a shooter within its range, one that strikes near), only those. An archer far out of its range is no reason to run from it into the zombie at its heels, nor far enough
	 * off a sign that it got away (2026-12-24, cave-skeletons: round and round in a pocket of the cave for 15 s, a zombie at it,
	 * away from two skeletons 34 and 43 blocks off).
	 */
	private static List<Threat> pressing(List<Threat> engaging) {
		List<Threat> near = engaging.stream().filter(threat -> threat.distance() <= (threat.ranged() ? shotRange(threat.mob()) : PRESSING_NEAR)).toList();
		return near.isEmpty() ? engaging : near;
	}

	/** A melee mob this near (blocks) is at it in a couple of seconds. */
	private static final double PRESSING_NEAR = 10;

	/** A bank this near a shooter (blocks) is climbed out on only when there is no other. */
	private static final double BANK_CLEAR = 6;

	/**
	 * In water with shooters about: out of it first, onto the nearest bank it can climb (one away from them, if there is
	 * one), swimming with the shield down. Every way starts in water there, so none counts as open; and a swimmer behind a
	 * raised shield sinks and gets nowhere (2026-12-22: 17 s along under the bank of a pond, shot at by six pillagers).
	 * False when it is on dry ground, or there is no bank near it can get to.
	 */
	private boolean swimAshore(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		// out of the water but still in the air (the hop onto the bank): on until it stands there
		if (player.isInLava() || !player.isInWater() && (ashore == null || player.onGround()) || engaging.stream().noneMatch(Threat::ranged)) {
			ashore = null;
			ashoreAt = NOT_LOOKED;
			return false;
		}
		// looked for afresh twice a second (the shooters move round), also when there was none
		if (player.isInWater() && (ticks - ashoreAt >= 10 || ticks < ashoreAt)) {
			ClientLevel level = mc.level;
			List<BlockPos> way = escapeRoute(level, player, SAFE_SPOT_RADIUS, pos -> standDry(level, pos) && engaging.stream()
				.noneMatch(threat -> threat.mob().distanceToSqr(Vec3.atBottomCenterOf(pos)) < BANK_CLEAR * BANK_CLEAR), true, false);
			if (way == null) {
				way = escapeRoute(level, player, SAFE_SPOT_RADIUS, pos -> standDry(level, pos), true, false);
			}
			if (way != null && ashore == null) {
				PiAgentClient.LOG.info("pi-agent guardian: in the water with shooters about: out onto the bank at {} first", at(way.get(way.size() - 1)));
			}
			ashore = way;
			ashoreAt = ticks;
		}
		if (ashore == null) {
			return false;
		}
		stopNav();
		stopEating(mc);
		lowerShield(mc, player);
		release(mc);
		// the way on from the bank is chosen there
		coverDir = null;
		fleeFrom = null;
		gainAt = -1;
		shieldWalkAt = -1;
		Vec3 to = Vec3.atBottomCenterOf(waypoint(player, ashore));
		float yaw = (float)(Mth.atan2(to.z - player.getZ(), to.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(-20);
		mc.options.keyJump.setDown(true);
		mc.options.keyUp.setDown(true);
		mc.options.keySprint.setDown(true);
		return true;
	}

	/**
	 * Getting away with a melee mob that could land a blow before a shield lowered now is back up ({@link #blowComing}):
	 * faced behind the shield (turned to cover the others close by too), backing away from them (a blocked blow pushes it
	 * back), and struck with the best weapon when it is charged, in reach, and no blow can land before the shield is back up
	 * ({@link #strikeWindow}: the hit pushes it back too); the run goes on once none is that close. False when the shield
	 * cannot go up here (the crosshair on a block that does something when used): it runs on.
	 */
	private boolean guardHeels(Minecraft mc, LocalPlayer player, List<Threat> engaging, Threat heels, Vec3 toThreats) {
		return guardHeels(mc, player, engaging, heels, toThreats, false, null);
	}

	/** {@code shotDue}: a shot can land before a shield lowered now is back up (no counter then); {@code shotFace}: the way to face one in the air, or null. */
	private boolean guardHeels(Minecraft mc, LocalPlayer player, List<Threat> engaging, Threat heels, Vec3 toThreats, boolean shotDue, Vec3 shotFace) {
		stopNav();
		stopEating(mc);
		Mob mob = heels.mob();
		player.lookAt(EntityAnchorArgument.Anchor.EYES, mob.getBoundingBox().getCenter());
		double reach = player.entityInteractionRange() - 0.25;
		boolean inReach = Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition())) <= reach && player.hasLineOfSight(mob);
		int weapon = Inventories.bestWeapon(player);
		if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
			Inventories.holdInMainHand(mc, player, weapon);
		}
		boolean betweenBlocks = retreatBlockWindow(mc, player, engaging, heels);
		if (!shotDue && inReach && betweenBlocks && player.getAttackStrengthScale(0.5f) >= 0.95f && strikeWindow(player, engaging, heels)) {
			release(mc);
			lowerShield(mc, player);
			attack(mc, player, mob);
			struckAt = clock;
			return true;
		}
		if (shotFace != null) {
			// one in the air first, turned as far toward the mob at its heels as still covers it
			faceRetreatShield(mc, player, coveringToo(shotFace, mob.position().subtract(player.position())));
		} else {
			faceShield(player, mob, engaging);
			raiseShield(mc, player);
		}
		if (!shieldUp) {
			return false;
		}
		mc.options.keySprint.setDown(false);
		walkToward(mc, player, toThreats.scale(-1));
		fleeFrom = player.position();
		fleeCheck = ticks;
		return true;
	}

	/** With a mob at its heels, a shot this few ticks (and the lag) from landing is what the shield faces. */
	private static final int SHOT_LANDS_TICKS = 3;

	/** In how many ticks a shot in the air gets to the player, at the speed it flies now. */
	private static double landsIn(Projectile projectile, LocalPlayer player) {
		return projectile.position().distanceTo(player.getBoundingBox().getCenter()) / Math.max(0.1, projectile.getDeltaMovement().length());
	}

	/**
	 * {@code face}, turned toward {@code other} no further than it takes for a shield to cover both (a half circle, with the
	 * margin of {@link #SHIELD_COVER_DEGREES}); {@code face} itself when one way cannot cover both.
	 */
	private static Vec3 coveringToo(Vec3 face, Vec3 other) {
		double off = offFacing(face, other);
		double turn = Math.abs(off) - SHIELD_COVER_DEGREES;
		if (turn <= 0 || turn > SHIELD_COVER_DEGREES) {
			return face;
		}
		// offFacing counts to the right (clockwise from above); yRot turns to the left
		return face.yRot((float)Math.toRadians(off > 0 ? -turn : turn));
	}

	/**
	 * Behind the shield while walking away, faced at a shot. The shield blocks across the level, whichever way it looks up or
	 * down: looked at with the crosshair off blocks, so it goes up (on a block the use key would work that block instead; down
	 * in a hollow the way to a shooter below crossed the ground in reach, and it ran on with the shield down, shot again and
	 * again: 2026-11-22).
	 */
	private void faceRetreatShield(Minecraft mc, LocalPlayer player, Vec3 face) {
		float yaw = (float)(Mth.atan2(face.z, face.x) * Mth.RAD_TO_DEG) - 90.0F;
		float pitch = pitchOffBlocks(mc.level, player, yaw, (float)(-Mth.atan2(face.y, Math.max(1e-3, face.horizontalDistance())) * Mth.RAD_TO_DEG));
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(pitch);
		raiseShield(mc, player, !blockAlong(mc.level, player, pitch, yaw));
	}

	/**
	 * In retreat against one known melee foe with no swing cue, a blind counter can land in the middle of its blows.
	 * If an already blocking shield keeps taking wear, wait for the next block before taking the starvation counter.
	 * A gap in guarding or a spell with no further wear returns to the ordinary fallback, as does ambiguous wear.
	 */
	private boolean retreatBlockWindow(Minecraft mc, LocalPlayer player, List<Threat> engaging, Threat heels) {
		Mob mob = heels.mob();
		ItemStack shield = player.getOffhandItem();
		if (mode != Mode.FLEE || !shieldUp || !player.isBlocking() || player.getUsedItemHand() != InteractionHand.OFF_HAND
			|| engaging.size() != 1 || heels.defending() != null || chargeArmed(mob) || swungAt.containsKey(mob.getId())
			// Unknown or late wear updates cannot time a counter.
			|| player.connection.getPlayerInfo(player.getUUID()) == null || lagTicks(player) + SHIELD_BACK_TICKS > STRIKE_AFTER_BLOW_TICKS
			// A shooter kept only for the report doesn't make current shield wear ambiguous.
			|| (!shooters.isEmpty() && !recentShooters(engaging, player, SHOOTER_MEMORY_TICKS).isEmpty()) || incoming(mc.level, player) != null) {
			heelGuard = null;
			return true;
		}
		int raisedAt = clock - player.getTicksUsingItem();
		HeelGuard before = heelGuard;
		boolean sameUse = before != null && before.foe() == mob.getId() && before.sampledAt() == clock - 1
			&& before.raisedAt() == raisedAt && shield.getDamageValue() >= before.shield().getDamageValue()
			&& ItemStack.matchesIgnoringComponents(shield, before.shield(), type -> type == DataComponents.DAMAGE);
		boolean justBlocked = sameUse && shield.getDamageValue() > before.shield().getDamageValue();
		int blockedAt = justBlocked ? clock : sameUse ? before.blockedAt() : -1;
		heelGuard = new HeelGuard(mob.getId(), shield.copy(), raisedAt, clock, blockedAt);
		// The packet already took time to reach us; don't spend any more of the opening if the counter is not ready now.
		return blockedAt < 0 || clock - blockedAt > STRIKE_STARVED_TICKS || justBlocked;
	}

	// ---- holding a narrow way -------------------------------------------------------------------------------------------

	/**
	 * A spot to hold ({@link #holdSpot}): the cell, the way the shield faces there, the way to it (from the cell it stands
	 * in), the sides they can come at it from, the blocks beside it they can stand in to strike it, and the steps to it for
	 * it and for them.
	 */
	private record Hold(BlockPos cell, Vec3 facing, List<BlockPos> path, int ways, List<BlockPos> gates, int steps, int theirs) {
	}

	/** How often the spot to hold is looked for again (ticks), and how far round it is looked for (steps of a walk). */
	private static final int HOLD_CHECK_TICKS = 10;
	private static final int HOLD_STEPS = 6;
	/** A spot this few steps off is taken even when they are as near to it as it is (none it gets to first). */
	private static final int HOLD_CLOSE_STEPS = 2;
	/** How far round it the ground is read for where they can walk (blocks across, blocks up and down). */
	private static final int HOLD_RADIUS = 14;
	private static final int HOLD_HEIGHT = 4;
	/** Holding with none of them within this many blocks for {@link #HOLD_QUIET_TICKS}: they are not coming, and it runs on as before (for {@link #HOLD_OFF_TICKS}). */
	private static final double HOLD_NEAR = 4;
	private static final int HOLD_QUIET_TICKS = 160;
	private static final int HOLD_OFF_TICKS = 200;
	/** The eight blocks round a block, in order round it (north, then clockwise seen from above). */
	private static final int[][] RING = {{0, -1}, {1, -1}, {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}};

	/**
	 * Why it cannot hold against this pack, or null when it can: melee mobs on their feet only (none that shoots, blows up,
	 * climbs walls, teleports, flies, swims or thrusts from further than an arm: a spot they can only reach from one side
	 * is no such spot for those), at least one able to get at it, a shield in the off-hand, and not given up on holding for
	 * the moment.
	 */
	private String unholdable(ClientLevel level, LocalPlayer player, List<Threat> engaging) {
		if (!player.getOffhandItem().is(Items.SHIELD) || player.isInWater() || player.isInLava() || ticks < holdOffUntil) {
			return "no shield, in water or given up holding";
		}
		if (!recentShooters(engaging, player, SHOOTER_MEMORY_TICKS).isEmpty()) {
			return "shooters about";
		}
		boolean reaching = false;
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (threat.ranged() || threat.creeper() || mob instanceof Spider || mob instanceof Enderman || chargeArmed(mob) || mob.isInWater() || mob.isNoGravity()
				|| mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.FlyingPathNavigation || aloft(level, mob)) {
				return "a " + name(mob) + (threat.ranged() || threat.creeper() ? "" : chargeArmed(mob) ? " with a long thrust" : mob.isInWater() ? " in water"
					: aloft(level, mob) ? " in the air" : "");
			}
			reaching |= !threat.unreachable();
		}
		return reaching ? null : "none can reach it";
	}

	/** Mobs seen in the air with nothing under them, and the clock tick they were first seen so this time. */
	private final Map<Integer, Integer> aloftSince = new HashMap<>();
	/** In the air this long it flies (one knocked up by a blow lands sooner). */
	private static final int ALOFT_TICKS = 20;

	/** Whether the mob has hung in the air with nothing under it ({@link #hovering}) for {@link #ALOFT_TICKS}: a flier, not one knocked up by a blow. */
	private boolean aloft(ClientLevel level, Mob mob) {
		if (!hovering(level, mob)) {
			aloftSince.remove(mob.getId());
			return false;
		}
		aloftSince.putIfAbsent(mob.getId(), clock);
		return clock - aloftSince.get(mob.getId()) >= ALOFT_TICKS;
	}

	/**
	 * Holds against a melee pack (see {@link #unholdable}) at a spot near it they can only come at from one side ({@link
	 * #holdSpot}), rather than running on (2026-11-25: up from its bed with five zombies after it and no room for a pillar
	 * under the roof, it ran into the room beyond, a dead end, backed into a hole there with all of them round it, never
	 * struck back, the shield wore through in 12 s and it died). On the way there it runs, or backs along behind the shield
	 * with one at its heels ({@link #guardHeels}); there it keeps to the middle of the block, the shield up toward the side
	 * they come from (which covers every one that can reach it), and strikes the one in reach just after its own blow
	 * ({@link #strikeWindow}). None of them coming close for a while, it runs on as before. True while it does that.
	 */
	private boolean holdAgainst(Minecraft mc, LocalPlayer player, List<Threat> engaging, Vec3 toThreats) {
		String unholdable = unholdable(mc.level, player, engaging);
		if (unholdable != null) {
			if (holdAt != null) {
				PiAgentClient.LOG.info("pi-agent guardian: no longer a pack it can hold off from one side ({}): running", unholdable);
			}
			holdAt = null;
			holdPath = List.of();
			return false;
		}
		BlockPos at = standingIn(player);
		if (ticks >= holdCheckAt) {
			holdCheckAt = ticks + HOLD_CHECK_TICKS;
			long started = System.nanoTime();
			Hold hold = holdSpot(mc.level, player, engaging, holdAt);
			BlockPos before = holdAt;
			if (hold == null) {
				if (before != null) {
					PiAgentClient.LOG.info("pi-agent guardian: no spot near to hold any more: running");
				}
				holdAt = null;
				holdPath = List.of();
			} else {
				if (before == null) {
					holdQuietFrom = ticks;
				}
				if (!hold.cell().equals(before)) {
					PiAgentClient.LOG.info("pi-agent guardian: holding at {}: they can come at it from {} side(s), {} steps off for it, {} for them ({} ms)",
						hold.cell().toShortString(), hold.ways(), hold.steps(), hold.theirs() == Integer.MAX_VALUE ? "none" : hold.theirs(),
						(System.nanoTime() - started) / 1_000_000);
				}
				holdAt = hold.cell();
				holdFacing = hold.facing();
				holdPath = hold.path();
				holdWays = hold.ways();
				holdGates = hold.gates();
			}
		}
		if (holdAt == null) {
			return false;
		}
		boolean near = false;
		for (Threat threat : engaging) {
			near |= !threat.ranged() && !threat.unreachable() && threat.distance() <= HOLD_NEAR;
		}
		if (near) {
			holdQuietFrom = ticks;
		} else if (ticks - holdQuietFrom > HOLD_QUIET_TICKS) {
			PiAgentClient.LOG.info("pi-agent guardian: none came at it where it held for {} s: running on", HOLD_QUIET_TICKS / 20);
			holdOffUntil = ticks + HOLD_OFF_TICKS;
			holdAt = null;
			holdPath = List.of();
			return false;
		}
		stopNav();
		fleeNav = false;
		fleeAway = toThreats;
		if (!at.equals(holdAt)) {
			// the way there: the next block on it after the one it stands in (straight for the spot when off it)
			BlockPos next = holdAt;
			for (int i = 0; i + 1 < holdPath.size(); i++) {
				if (holdPath.get(i).equals(at)) {
					next = holdPath.get(i + 1);
					break;
				}
			}
			Vec3 to = Vec3.atBottomCenterOf(next).subtract(player.position()).multiply(1, 0, 1);
			Threat heels = blowComing(player, engaging);
			if (heels != null && guardHeels(mc, player, engaging, heels, to.scale(-1))) {
				mc.options.keyJump.setDown(player.onGround() && next.getY() > at.getY());
				return true;
			}
			stopEating(mc);
			lowerShield(mc, player);
			float yaw = (float)(Mth.atan2(to.z, to.x) * Mth.RAD_TO_DEG) - 90.0F;
			player.setYRot(yaw);
			player.setYHeadRot(yaw);
			player.setXRot(0);
			release(mc);
			mc.options.keyUp.setDown(true);
			mc.options.keySprint.setDown(to.length() > 1.5);
			mc.options.keyJump.setDown(player.onGround() && (next.getY() > at.getY() || player.horizontalCollision && next.getY() >= at.getY()));
			fleeFrom = player.position();
			fleeCheck = ticks;
			return true;
		}
		// there: no running, no jumping (a jump lifts the shield's cover off the ground and lands it in their midst)
		release(mc);
		if (near) {
			heldAt = holdAt;
		}
		if (closeGate(mc, player, engaging)) {
			return true;
		}
		if (eat != null || hungryInFlight(player, engaging) && !near) {
			lowerShield(mc, player);
			eatInFlight(mc, player, null);
			keepToCell(mc, player, holdAt);
			return true;
		}
		double reach = player.entityInteractionRange() - 0.25;
		Threat target = null;
		int swung = Integer.MIN_VALUE;
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			if (threat.ranged() || threat.creeper() || threat.unreachable() || Math.sqrt(mob.getBoundingBox().distanceToSqr(player.getEyePosition())) > reach
				|| !player.hasLineOfSight(mob)) {
				continue;
			}
			// the one that struck last has the longest till its next blow
			int last = swungAt.getOrDefault(mob.getId(), Integer.MIN_VALUE + 1);
			if (target == null || last > swung) {
				target = threat;
				swung = last;
			}
		}
		// with the way in closed none of them can reach it: every charged swing is safe
		if (target != null && player.getAttackStrengthScale(0.5f) >= 0.95f && (holdWays == 0 || strikeWindow(player, engaging, target))) {
			int weapon = Inventories.bestWeapon(player);
			if (weapon >= 0 && Inventories.weaponScore(player.getInventory().getItem(weapon)) > Inventories.weaponScore(player.getMainHandItem())) {
				Inventories.holdInMainHand(mc, player, weapon);
			}
			player.lookAt(EntityAnchorArgument.Anchor.EYES, target.mob().getBoundingBox().getCenter());
			lowerShield(mc, player);
			attack(mc, player, target.mob());
			struckAt = clock;
			return true;
		}
		// the shield toward the side they come from; one come round (pushed aside, say) faced instead
		Vec3 face = holdFacing;
		Threat coming = blowComing(player, engaging);
		if (coming != null) {
			Vec3 to = coming.mob().position().subtract(player.position()).multiply(1, 0, 1);
			if (face == null || to.lengthSqr() > 1e-6 && to.normalize().dot(face) < Math.cos(Math.toRadians(SHIELD_COVER_DEGREES))) {
				face = to;
			}
		}
		if (face == null || face.lengthSqr() < 1e-6) {
			face = toThreats;
		}
		float yaw = (float)(Mth.atan2(face.z, face.x) * Mth.RAD_TO_DEG) - 90.0F;
		float pitch = pitchOffUsable(mc.level, player, yaw);
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(pitch);
		keepToCell(mc, player, holdAt);
		raiseShield(mc, player, true);
		return true;
	}

	/** Blocks put in the way in to one spot at most (more means they come at it over the blocks: a shield's work). */
	private static final int GATE_BLOCKS = 2;

	/**
	 * Holding a spot they come at from one side only: closes that way in with a block put where one of them would stand to
	 * strike (on the floor there, so a sword still reaches over it at one pressing against it: a blow does not, a mob's arm
	 * is shorter), while none stands in it, as a player blocks a tunnel. One put in is litter, for the clean-up. True while
	 * it does that.
	 */
	private boolean closeGate(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		if (holdWays != 1 || holdGates.isEmpty() || gatesClosed >= GATE_BLOCKS) {
			return false;
		}
		ClientLevel level = mc.level;
		for (BlockPos gate : holdGates) {
			BlockState state = level.getBlockState(gate);
			if (solid(level, gate) || !state.canBeReplaced() || !state.getFluidState().isEmpty() || !level.getBlockState(gate.below()).isFaceSturdy(level, gate.below(), Direction.UP)
				|| !level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new AABB(gate)).isEmpty()
				|| player.getBoundingBox().intersects(new AABB(gate))) {
				continue;
			}
			int slot = shelterBlock(player, 1);
			if (slot < 0) {
				return false;
			}
			if (clock - gateClosedAt < WALL_PLACE_TICKS) {
				return true;
			}
			gateClosedAt = clock;
			lowerShield(mc, player);
			holdForPlacing(mc, player, slot);
			Vec3 hit = Vec3.atCenterOf(gate.below()).add(0, 0.5, 0);
			player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, gate.below(), false));
			player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
			// the weapon goes back in hand for the next swing
			weaponChosen = false;
			if (solid(level, gate)) {
				gatesClosed++;
				Litter litter = PiAgentClient.litter();
				if (litter != null) {
					litter.add(level, gate, level.getBlockState(gate).getBlock(), "escape shelter");
				}
				PiAgentClient.LOG.info("pi-agent guardian: closed the way in to where it holds at {}", gate.toShortString());
				// looked at again at once: with the way in closed none reaches it
				holdCheckAt = ticks;
			}
			return true;
		}
		return false;
	}

	/** A pitch looking {@code yaw} whose crosshair is on no block that does something when used (a door in front: the shield's use key would work it). */
	private static float pitchOffUsable(ClientLevel level, LocalPlayer player, float yaw) {
		for (float pitch : new float[] {0, -20, 20, -45, 45, -70, 70}) {
			Vec3 eye = player.getEyePosition();
			Vec3 end = eye.add(Vec3.directionFromRotation(pitch, yaw).scale(player.blockInteractionRange() + 1));
			BlockHitResult hit = level.clip(new net.minecraft.world.level.ClipContext(eye, end, net.minecraft.world.level.ClipContext.Block.OUTLINE,
				net.minecraft.world.level.ClipContext.Fluid.NONE, player));
			if (hit.getType() == HitResult.Type.MISS || !usable(level, hit.getBlockPos())) {
				return pitch;
			}
		}
		return 0;
	}

	/**
	 * Of the blocks it can get to within {@link #HOLD_STEPS} steps before any of them, the one they can come at it in from
	 * the fewest sides (the blocks round it, a step up or down too, that they can walk to without passing through it), all
	 * within a quarter turn so one raised shield covers them all: at most three, side by side (a block inside a doorway or
	 * a 1-wide way they come along: one; a corner: three). Nearest first among the equally good. Null when there is none
	 * (out in the open they can walk round anywhere), or where any of them stands is not ground it walks on. The spot it
	 * holds (or heads for) already, {@code keep}, stays while one shield still covers every side they can come at it from
	 * there, whoever gets there first now, unless another is better.
	 */
	private static Hold holdSpot(ClientLevel level, LocalPlayer player, List<Threat> engaging, BlockPos keep) {
		BlockPos from = standingIn(player);
		Ground ground = new Ground(level, from, HOLD_RADIUS, HOLD_HEIGHT);
		int start = ground.index(from);
		if (start < 0 || !ground.stand[start]) {
			return null;
		}
		List<Integer> theirs = new ArrayList<>();
		List<AABB> bodies = new ArrayList<>();
		for (Threat threat : engaging) {
			Mob mob = threat.mob();
			AABB body = mob.getBoundingBox();
			bodies.add(body);
			if (threat.unreachable()) {
				continue;
			}
			// every block its feet are in (one pressing in from a block beside is in both)
			int feetY = Mth.floor(body.minY + 0.01);
			boolean placed = false;
			for (double x : new double[] {body.minX + 0.01, body.maxX - 0.01}) {
				for (double z : new double[] {body.minZ + 0.01, body.maxZ - 0.01}) {
					int cell = ground.under(new BlockPos(Mth.floor(x), feetY, Mth.floor(z)));
					if (cell >= 0) {
						theirs.add(cell);
						placed = true;
					}
				}
			}
			if (!placed) {
				// standing on the edge of a block over a gap (its body over a block one does not stand in): the nearest it stands in
				int cell = ground.near(BlockPos.containing(mob.getX(), body.minY + 0.01, mob.getZ()));
				if (cell >= 0) {
					theirs.add(cell);
					placed = true;
				}
			}
			if (!placed && mob.distanceTo(player) < HOLD_RADIUS - 1) {
				// one close by somewhere it does not walk on (climbing, in the air off an edge): no telling where it can go
				return null;
			}
		}
		if (theirs.isEmpty()) {
			return null;
		}
		// its own way: not through a block one of them stands in
		int[] mine = ground.walk(List.of(start), -1, HOLD_STEPS, cell -> {
			AABB box = ground.box(cell);
			return bodies.stream().anyMatch(box::intersects);
		});
		Hold best = null;
		Hold kept = null;
		Hold late = null;
		for (int cell = 0; cell < ground.size; cell++) {
			if (mine[cell] < 0) {
				continue;
			}
			int[] reach = ground.walk(theirs, cell, Integer.MAX_VALUE, c -> false);
			BlockPos pos = ground.pos(cell);
			int sides = 0;
			int soonest = Integer.MAX_VALUE;
			List<BlockPos> gates = new ArrayList<>();
			for (int k = 0; k < RING.length; k++) {
				for (int dy = -1; dy <= 1; dy++) {
					int beside = ground.index(pos.offset(RING[k][0], dy, RING[k][1]));
					if (beside >= 0 && reach[beside] >= 0) {
						sides |= 1 << k;
						soonest = Math.min(soonest, reach[beside]);
						gates.add(ground.pos(beside));
					}
				}
			}
			int ways = Integer.bitCount(sides);
			if (!oneSide(sides)) {
				continue;
			}
			boolean first = mine[cell] == 0 || mine[cell] < soonest;
			boolean keeping = pos.equals(keep);
			if (!first && !keeping && mine[cell] > HOLD_CLOSE_STEPS) {
				continue;
			}
			Vec3 facing = Vec3.ZERO;
			for (int k = 0; k < RING.length; k++) {
				if ((sides & 1 << k) != 0) {
					facing = facing.add(new Vec3(RING[k][0], 0, RING[k][1]).normalize());
				}
			}
			Hold hold = new Hold(pos, facing.lengthSqr() < 1e-6 ? null : facing.normalize(), null, ways, gates, mine[cell], soonest);
			if (keeping) {
				kept = hold;
			}
			if (first && (best == null || ways < best.ways() || ways == best.ways() && mine[cell] < best.steps())) {
				best = hold;
			}
			if (!first && mine[cell] <= HOLD_CLOSE_STEPS && (late == null || ways < late.ways() || ways == late.ways() && mine[cell] < late.steps())) {
				late = hold;
			}
		}
		// none it gets to first: one a step or two off they are as near to (it backs into it behind the shield) beats a run
		// among them
		Hold chosen = kept != null && (best == null || best.ways() >= kept.ways()) ? kept : best != null ? best : late;
		if (chosen == null) {
			return null;
		}
		int cell = ground.index(chosen.cell());
		return new Hold(chosen.cell(), chosen.facing(), ground.path(mine, start, cell), chosen.ways(), chosen.gates(), chosen.steps(), chosen.theirs());
	}

	/** Whether the sides in {@code sides} (bits of {@link #RING}) lie within three side by side round the block (a quarter turn): none at all too. */
	private static boolean oneSide(int sides) {
		if (sides == 0) {
			return true;
		}
		for (int k = 0; k < RING.length; k++) {
			int three = (7 << k | 7 >>> (RING.length - k)) & 0xFF;
			if ((sides & ~three) == 0) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The ground round a block as a walker sees it: the blocks one can stand in (room for a body two high, open or an open
	 * door or gate, and something to stand on; no fluid, nothing that burns), and the steps between them (to a side: up
	 * one with room to jump, level, or down as far as 3).
	 */
	private static final class Ground {
		final int x0;
		final int y0;
		final int z0;
		final int width;
		final int height;
		final int size;
		final boolean[] stand;
		final int[][] steps;

		Ground(ClientLevel level, BlockPos center, int radius, int up) {
			width = 2 * radius + 1;
			height = 2 * up + 1;
			x0 = center.getX() - radius;
			y0 = center.getY() - up;
			z0 = center.getZ() - radius;
			size = width * width * height;
			// open blocks from 4 below to 2 above the cells, for drops and room overhead
			int openHeight = height + 6;
			boolean[] open = new boolean[width * width * openHeight];
			boolean[] bad = new boolean[width * width * openHeight];
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			for (int y = 0; y < openHeight; y++) {
				for (int z = 0; z < width; z++) {
					for (int x = 0; x < width; x++) {
						pos.set(x0 + x, y0 - 4 + y, z0 + z);
						BlockState state = level.getBlockState(pos);
						int i = (y * width + z) * width + x;
						open[i] = walkThrough(level, pos, state);
						bad[i] = !state.getFluidState().isEmpty() || hazard(level, pos);
					}
				}
			}
			stand = new boolean[size];
			for (int y = 0; y < height; y++) {
				for (int z = 0; z < width; z++) {
					for (int x = 0; x < width; x++) {
						int feet = ((y + 4) * width + z) * width + x;
						int head = feet + width * width;
						int below = feet - width * width;
						stand[(y * width + z) * width + x] = open[feet] && open[head] && !open[below] && !bad[feet] && !bad[head] && !bad[below];
					}
				}
			}
			steps = new int[size][];
			int[] found = new int[4];
			for (int i = 0; i < size; i++) {
				if (!stand[i]) {
					continue;
				}
				int x = i % width;
				int z = i / width % width;
				int y = i / (width * width);
				int n = 0;
				boolean roomToJump = y + 1 + 4 + 1 < openHeight && open[((y + 4 + 2) * width + z) * width + x];
				for (int[] side : new int[][] {{0, -1}, {1, 0}, {0, 1}, {-1, 0}}) {
					int nx = x + side[0];
					int nz = z + side[1];
					if (nx < 0 || nz < 0 || nx >= width || nz >= width) {
						continue;
					}
					if (roomToJump && y + 1 < height && stand[((y + 1) * width + nz) * width + nx]) {
						found[n++] = ((y + 1) * width + nz) * width + nx;
						continue;
					}
					if (stand[(y * width + nz) * width + nx]) {
						found[n++] = (y * width + nz) * width + nx;
						continue;
					}
					if (!open[((y + 4) * width + nz) * width + nx] || !open[((y + 5) * width + nz) * width + nx]) {
						continue;
					}
					for (int down = 1; down <= 3 && y - down >= 0; down++) {
						if (stand[((y - down) * width + nz) * width + nx]) {
							found[n++] = ((y - down) * width + nz) * width + nx;
							break;
						}
						if (!open[((y - down + 4) * width + nz) * width + nx]) {
							break;
						}
					}
				}
				steps[i] = java.util.Arrays.copyOf(found, n);
			}
		}

		/** Whether a body walks through the block: nothing to bump into, or an open door or gate. */
		private static boolean walkThrough(ClientLevel level, BlockPos pos, BlockState state) {
			if (state.getCollisionShape(level, pos).isEmpty()) {
				return true;
			}
			return (state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock || state.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock)
				&& state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN);
		}

		int index(BlockPos pos) {
			int x = pos.getX() - x0;
			int y = pos.getY() - y0;
			int z = pos.getZ() - z0;
			if (x < 0 || y < 0 || z < 0 || x >= width || z >= width || y >= height) {
				return -1;
			}
			return (y * width + z) * width + x;
		}

		BlockPos pos(int i) {
			return new BlockPos(x0 + i % width, y0 + i / (width * width), z0 + i / width % width);
		}

		AABB box(int i) {
			BlockPos pos = pos(i);
			return new AABB(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 2, pos.getZ() + 1);
		}

		/** The block a body at {@code pos} stands in: that one, or one or two below (in the air at a jump, or off an edge). -1 if none. */
		int under(BlockPos pos) {
			for (int dy = 0; dy <= 2; dy++) {
				int i = index(pos.below(dy));
				if (i >= 0 && stand[i]) {
					return i;
				}
			}
			return -1;
		}

		/** The nearest block one stands in to {@code pos}, among those beside it and a step up or down. -1 if none. */
		int near(BlockPos pos) {
			int found = -1;
			double best = Double.MAX_VALUE;
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					for (int dy = -2; dy <= 1; dy++) {
						BlockPos at = pos.offset(dx, dy, dz);
						int i = index(at);
						if (i >= 0 && stand[i] && at.distSqr(pos) < best) {
							best = at.distSqr(pos);
							found = i;
						}
					}
				}
			}
			return found;
		}

		/** Steps from the nearest of {@code from} to each block (-1: not reached within {@code most}), not into {@code shut} nor any block {@code blocked} says. */
		int[] walk(List<Integer> from, int shut, int most, java.util.function.IntPredicate blocked) {
			int[] dist = new int[size];
			java.util.Arrays.fill(dist, -1);
			int[] queue = new int[size];
			int head = 0;
			int tail = 0;
			for (int i : from) {
				if (i != shut && dist[i] < 0) {
					dist[i] = 0;
					queue[tail++] = i;
				}
			}
			while (head < tail) {
				int i = queue[head++];
				if (dist[i] >= most) {
					continue;
				}
				for (int next : steps[i]) {
					if (dist[next] < 0 && next != shut && !blocked.test(next)) {
						dist[next] = dist[i] + 1;
						queue[tail++] = next;
					}
				}
			}
			return dist;
		}

		/** The blocks from {@code start} to {@code end} along {@code dist} (a walk from start), both included. */
		List<BlockPos> path(int[] dist, int start, int end) {
			List<BlockPos> way = new ArrayList<>();
			int i = end;
			way.add(pos(i));
			while (i != start) {
				int back = -1;
				for (int j = 0; j < size && back < 0; j++) {
					if (dist[j] == dist[i] - 1 && steps[j] != null) {
						for (int next : steps[j]) {
							if (next == i) {
								back = j;
								break;
							}
						}
					}
				}
				if (back < 0) {
					break;
				}
				i = back;
				way.add(0, pos(i));
			}
			return way;
		}
	}

	/** A shield worn this far through (of its durability) is swapped for a fresher one carried. */
	private static final double SHIELD_SWAP_WORN = 0.8;
	/**
	 * Swapped only for one with at least this much more of its durability left (of the most a shield has), or, with less than
	 * {@link #SHIELD_SWAP_LAST} left (a bolt or two), for any with at least that much: two worn ones taking turns would be
	 * swapped back and forth with each bolt, the shield down and raised again each time.
	 */
	private static final double SHIELD_SWAP_GAIN = 0.25;
	private static final double SHIELD_SWAP_LAST = 0.05;

	/**
	 * A shield in the off-hand nearly worn through is swapped for a meaningfully fresher one carried, if there is one (at most
	 * once a second), and not while a shot is due before a shield raised again after the swap would block it.
	 */
	private void swapWornShield(Minecraft mc, LocalPlayer player, List<Threat> engaging) {
		ItemStack held = player.getOffhandItem();
		if (held.isEmpty()) {
			// the last one broke: one carried goes in its place at once (there is nothing up to lower)
			int spare = Inventories.find(player, stack -> stack.is(Items.SHIELD));
			if (spare >= 0 && clock - shieldSwapAt >= 2) {
				shieldSwapAt = clock;
				lowerShield(mc, player);
				Inventories.equipInto(mc, player, spare, EquipmentSlot.OFFHAND);
				PiAgentClient.LOG.info("pi-agent guardian: shield broke, a spare one put in its place");
			}
			return;
		}
		if (!held.is(Items.SHIELD) || !held.isDamageableItem() || held.getDamageValue() < SHIELD_SWAP_WORN * held.getMaxDamage() || clock - shieldSwapAt < 20) {
			return;
		}
		int left = held.getMaxDamage() - held.getDamageValue();
		int need = left < SHIELD_SWAP_LAST * held.getMaxDamage() ? (int)Math.ceil(SHIELD_SWAP_LAST * held.getMaxDamage())
			: left + (int)Math.ceil(SHIELD_SWAP_GAIN * held.getMaxDamage());
		int fresher = -1;
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (stack != held && stack.is(Items.SHIELD) && stack.getMaxDamage() - stack.getDamageValue() >= need) {
				fresher = i;
				need = stack.getMaxDamage() - stack.getDamageValue() + 1;
			}
		}
		if (fresher >= 0 && soonestShot(mc.level, player, engaging) > shieldLead(player)) {
			shieldSwapAt = clock;
			lowerShield(mc, player);
			Inventories.equipInto(mc, player, fresher, EquipmentSlot.OFFHAND);
			PiAgentClient.LOG.info("pi-agent guardian: shield worn through, swapped for a fresher one");
		}
	}

	/**
	 * How many ticks before a shot the shield in the off-hand has to go up for the server to count it blocking when the shot
	 * lands: its block delay, the connection's round trip (the server hears of it that much later) and two ticks for when in
	 * a tick each side acts.
	 */
	private static int shieldLead(LocalPlayer player) {
		return blockDelay(player.getOffhandItem()) + lagTicks(player) + 2;
	}

	/**
	 * Whether a jump at a sprint from here would put the head into a harmful cloud hanging over the way (one left on top
	 * of the pillar it got down from): it runs on under it instead, its body below the cloud. Out of such a cloud a moment
	 * before, the sprint's jumps took it back in, hurt again (and again: three times, dying, in the test of it).
	 */
	private static boolean cloudOverJump(ClientLevel level, LocalPlayer player) {
		Vec3 ahead = Vec3.directionFromRotation(0, player.getYRot());
		AABB jump = player.getBoundingBox().expandTowards(0, 1.3, 0);
		for (double d = 0; d <= 4; d += 0.5) {
			if (Clouds.touching(level, jump.move(ahead.scale(d)), Clouds.NEAR) != null) {
				return true;
			}
		}
		return false;
	}

	/** A melee mob (or a creeper) close enough to catch up with a body that stops sprinting. */
	private static boolean meleeClose(List<Threat> engaging) {
		return engaging.stream().anyMatch(threat -> !threat.ranged() && threat.distance() < MELEE_CLOSE);
	}

	/** A melee mob on its feet within {@link #MELEE_CLOSE} that can get at it: a bow drawn now would still be drawing when it got there. */
	private static boolean meleeNear(ClientLevel level, List<Threat> engaging) {
		return engaging.stream().anyMatch(threat -> !threat.ranged() && !threat.creeper() && !threat.unreachable() && threat.distance() < MELEE_CLOSE
			&& !hovering(level, threat.mob()));
	}

	/**
	 * An arrow, bolt, fireball or the like in the air, not its own, heading for the player: passing within a block and a
	 * half of it in the next second, flying straight on, with the body going on as it moves now (running across the line
	 * of fire, it runs into a shot that would have passed by where it was). The nearest such, or null.
	 */
	private static Projectile incoming(ClientLevel level, LocalPlayer player) {
		return incoming(level, player, false);
	}

	/** {@code curved}: one that will drop onto it too ({@link #headingFor}), seen as soon as it is loosed. */
	private static Projectile incoming(ClientLevel level, LocalPlayer player, boolean curved) {
		Vec3 body = player.getBoundingBox().getCenter();
		Vec3 moving = player.getDeltaMovement().multiply(1, 0, 1);
		Projectile nearest = null;
		for (Projectile projectile : level.getEntitiesOfClass(Projectile.class, player.getBoundingBox().inflate(SHIELD_RANGE), Entity::isAlive)) {
			if (projectile.getOwner() != player && (straightAt(projectile, body, Vec3.ZERO) || straightAt(projectile, body, moving) || curved && headingFor(projectile, body))
				&& (nearest == null || projectile.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = projectile;
			}
		}
		return nearest;
	}

	/** Every shot in the air heading for the player ({@link #headingFor}: as it flies, dropping), nearest first. */
	private static List<Projectile> incomingAll(ClientLevel level, LocalPlayer player) {
		Vec3 body = player.getBoundingBox().getCenter();
		List<Projectile> result = new ArrayList<>();
		for (Projectile projectile : level.getEntitiesOfClass(Projectile.class, player.getBoundingBox().inflate(SHIELD_RANGE), Entity::isAlive)) {
			if (projectile.getOwner() != player && headingFor(projectile, body)) {
				result.add(projectile);
			}
		}
		result.sort((a, b) -> Double.compare(a.distanceToSqr(player), b.distanceToSqr(player)));
		return result;
	}

	/** Whether a shot in the air, flying straight on, passes within a block and a half of {@code body} in the next second. */
	private static boolean straightAt(Projectile projectile, Vec3 body) {
		return straightAt(projectile, body, Vec3.ZERO);
	}

	/** {@link #straightAt(Projectile, Vec3)}, the body going on at {@code moving} blocks a tick. */
	private static boolean straightAt(Projectile projectile, Vec3 body, Vec3 moving) {
		Vec3 velocity = projectile.getDeltaMovement();
		if (velocity.lengthSqr() < 0.01) {
			return false;
		}
		Vec3 relative = velocity.subtract(moving);
		if (relative.lengthSqr() < 0.01) {
			return false;
		}
		Vec3 to = body.subtract(projectile.position());
		double along = to.dot(relative) / relative.lengthSqr();
		return along >= 0 && along <= 20 && to.subtract(relative.scale(along)).length() <= 1.5;
	}

	/**
	 * Whether a shot in the air passes within a block and a half of {@code body} soon: flying straight on (a fireball),
	 * or along the curve an arrow, bolt or trident flies, dropping by its gravity and slowing a hundredth each tick. A
	 * crossbow or bow aims high to make up for the drop, so its shot is seen coming as soon as it is loosed, not only once
	 * it comes down at the body.
	 */
	private static boolean headingFor(Projectile projectile, Vec3 body) {
		Vec3 velocity = projectile.getDeltaMovement();
		if (body.subtract(projectile.position()).dot(velocity) <= 0) {
			// flying away from it: one the shield turned back (it bounces off toward where it came from, slowly), or one gone by
			return false;
		}
		if (straightAt(projectile, body)) {
			return true;
		}
		double gravity = projectile.getGravity();
		if (velocity.lengthSqr() < 0.01 || gravity <= 0) {
			return false;
		}
		Vec3 at = projectile.position();
		for (int tick = 0; tick < 30; tick++) {
			Vec3 next = at.add(velocity);
			Vec3 step = next.subtract(at);
			double t = Mth.clamp(body.subtract(at).dot(step) / step.lengthSqr(), 0, 1);
			if (body.distanceTo(at.add(step.scale(t))) <= 1.5) {
				return true;
			}
			if (next.y < body.y - 4 || t < 1 && body.subtract(next).dot(step) < 0) {
				// fallen past it, or flown past it
				return false;
			}
			at = next;
			velocity = velocity.scale(0.99).subtract(0, gravity, 0);
		}
		return false;
	}

	/**
	 * Which way to face shots in the air with the shield. The game counts a shot as blocked when the point it strikes lies
	 * within a right angle of the way the head faces. One that passes close by the body's side strikes it there, level
	 * with the middle or a little behind: outside the half circle the shield covers when faced at where the shot came
	 * from (2026-11-20, a pack of fliers: struck 0.07 to 0.35 behind the middle, 0.63 to 0.73 to the side, flown in 0 to 12
	 * degrees off the face; every shot that got through a raised shield was such a graze, about 1 in 15). So it faces
	 * across the middle of where the shots coming in will strike and of where they come from (the next from there strikes
	 * the front): a graze then strikes within the half circle, and so does a shot straight at it. Straight back along the
	 * shot when that is where they all strike, or they strike too far round the body for one half circle.
	 */
	private static Vec3 strikeFacing(LocalPlayer player, Projectile flying, List<Projectile> others) {
		Vec3 back = flying.getDeltaMovement().normalize().scale(-1);
		Vec3 flatBack = new Vec3(back.x, 0, back.z);
		if (flatBack.lengthSqr() < 1e-4) {
			return back;
		}
		List<Double> ways = new ArrayList<>();
		ways.add(Math.atan2(flatBack.z, flatBack.x));
		List<Projectile> coming = new ArrayList<>(others);
		if (!coming.contains(flying)) {
			coming.add(flying);
		}
		for (Projectile shot : coming) {
			Vec3 at = strikeWay(player, shot);
			if (at != null) {
				ways.add(Math.atan2(at.z, at.x));
			}
		}
		double[] arc = arc(ways);
		if (arc[1] < Math.toRadians(STRIKE_TURN_DEGREES) || arc[1] > Math.toRadians(2 * STRIKE_COVER_DEGREES)) {
			return back;
		}
		double middle = arc[0] + arc[1] / 2;
		return new Vec3(Math.cos(middle), back.y, Math.sin(middle)).normalize();
	}

	/**
	 * Which way (level, from the body's middle) a shot flying straight on will strike the body, or null if it passes by:
	 * where it comes from when it comes at the front; to the side, a little behind the middle, when it passes close by the
	 * side (the hit test reaches {@link #STRIKE_REACH} out from the middle).
	 */
	private static Vec3 strikeWay(LocalPlayer player, Projectile flying) {
		Vec3 relative = flying.getDeltaMovement().subtract(player.getDeltaMovement()).multiply(1, 0, 1);
		if (relative.lengthSqr() < 1e-4) {
			return null;
		}
		Vec3 dir = relative.normalize();
		Vec3 to = flying.position().subtract(player.getBoundingBox().getCenter()).multiply(1, 0, 1);
		double along = -to.dot(dir);
		if (along < 0) {
			return null;
		}
		// from the body's middle to where the shot passes nearest it
		Vec3 nearest = to.add(dir.scale(along));
		double off = nearest.length();
		if (off > STRIKE_REACH) {
			return null;
		}
		if (off < STRIKE_SIDE) {
			return dir.scale(-1);
		}
		return nearest.normalize().add(dir.scale(0.15)).normalize();
	}

	/** How far from the body's middle a passing shot still strikes it (0.6 the body's half width and the hit test's margin, and fireballs struck up to 0.73 out). */
	private static final double STRIKE_REACH = 0.8;
	/** A shot passing this close or closer to the body's middle strikes its front. */
	private static final double STRIKE_SIDE = 0.45;
	/** Shots coming in that strike within this of where they come from need no turn. */
	private static final double STRIKE_TURN_DEGREES = 40;
	/** Turned to meet where shots strike, each must strike within this of the way it faces. */
	private static final double STRIKE_COVER_DEGREES = 80;

	/**
	 * Which way to hold the shield while getting away: against a shot in the air; else at the shooter that can shoot
	 * soonest, or, when another that can shoot within the second stands too far off to its side for a shield (it covers
	 * a half circle), in between them; else toward the threats.
	 */
	private Vec3 shieldFacing(LocalPlayer player, List<Mob> shooters, Mob next, Vec3 toThreats) {
		if (next == null) {
			return new Vec3(toThreats.x, 0, toThreats.z);
		}
		Vec3 toNext = next.getEyePosition().subtract(player.getEyePosition());
		Vec3 flatNext = new Vec3(toNext.x, 0, toNext.z).normalize();
		Vec3 sum = flatNext;
		boolean wide = false;
		for (Mob shooter : shooters) {
			if (shooter != next && shooter.distanceTo(player) <= shotRange(shooter) && shotIn(shooter) <= SHIELD_HOLD_TICKS) {
				Vec3 to = shooter.getEyePosition().subtract(player.getEyePosition());
				Vec3 flat = new Vec3(to.x, 0, to.z).normalize();
				sum = sum.add(flat);
				wide |= flat.dot(flatNext) < Math.cos(Math.toRadians(SHIELD_SPREAD_DEGREES));
			}
		}
		if (!wide || sum.lengthSqr() < 0.04) {
			return toNext;
		}
		// at the height of the next one: looking along the ground ahead, the crosshair could rest on a block
		Vec3 flat = sum.normalize().scale(Math.max(1, new Vec3(toNext.x, 0, toNext.z).length()));
		return new Vec3(flat.x, toNext.y, flat.z);
	}

	/**
	 * Which way to hold the shield standing still (on its pillar, or while the blocks go in under it): across the middle
	 * of the shots that can come soonest, taken in turn while they all fit within {@link #SHIELD_SPAN_DEGREES}: first the
	 * shots in the air heading for it ({@link #headingFor}: one loosed by another shooter is still coming when the next
	 * is due), then the shooters by how soon each can shoot (within the second). Toward the threats when none can. The
	 * crosshair is kept off blocks ({@link #pitchOffBlocks}).
	 */
	private Vec3 shieldAcross(ClientLevel level, LocalPlayer player, List<Mob> shooters, Vec3 toThreats) {
		List<double[]> ways = new ArrayList<>();
		for (Projectile flying : incomingAll(level, player)) {
			Vec3 from = flying.getDeltaMovement().scale(-1);
			if (from.horizontalDistanceSqr() < 1e-4) {
				from = flying.position().subtract(player.position());
			}
			ways.add(new double[] {Math.atan2(from.z, from.x), -1, flying.distanceTo(player)});
		}
		List<Mob> due = new ArrayList<>();
		for (Mob shooter : shooters) {
			if (shooter.distanceTo(player) <= shotRange(shooter) && shotIn(shooter) <= SHIELD_HOLD_TICKS) {
				due.add(shooter);
			}
		}
		due.sort((a, b) -> shotIn(a) != shotIn(b) ? Integer.compare(shotIn(a), shotIn(b)) : Double.compare(a.distanceTo(player), b.distanceTo(player)));
		for (Mob shooter : due) {
			Vec3 to = shooter.position().subtract(player.position());
			ways.add(new double[] {Math.atan2(to.z, to.x), shotIn(shooter), shooter.distanceTo(player)});
		}
		ways.sort((a, b) -> a[1] != b[1] ? Double.compare(a[1], b[1]) : Double.compare(a[2], b[2]));
		double yaw;
		if (ways.isEmpty()) {
			if (toThreats.horizontalDistanceSqr() < 1e-6) {
				return Vec3.directionFromRotation(player.getXRot(), player.getYRot());
			}
			yaw = Math.atan2(toThreats.z, toThreats.x);
		} else {
			// the widest set of the soonest that one way covers, faced across its middle
			List<Double> covered = new ArrayList<>();
			double middle = ways.get(0)[0];
			for (double[] way : ways) {
				covered.add(way[0]);
				double[] arc = arc(covered);
				if (arc[1] > Math.toRadians(SHIELD_SPAN_DEGREES)) {
					covered.remove(covered.size() - 1);
					continue;
				}
				middle = arc[0] + arc[1] / 2;
			}
			yaw = middle;
		}
		Mob first = due.isEmpty() ? null : due.get(0);
		double pitch = 0;
		if (first != null) {
			Vec3 to = first.getEyePosition().subtract(player.getEyePosition());
			pitch = -Math.atan2(to.y, Math.max(1, to.horizontalDistance()));
		}
		float yawDegrees = (float)(yaw * Mth.RAD_TO_DEG) - 90.0F;
		return Vec3.directionFromRotation(pitchOffBlocks(level, player, yawDegrees, (float)Math.toDegrees(pitch)), yawDegrees);
	}

	/**
	 * The smallest arc of the circle that holds every one of {@code angles} (radians): where it starts, going the way the
	 * angles grow, and how wide it is.
	 */
	private static double[] arc(List<Double> angles) {
		double bestStart = angles.get(0);
		double bestWidth = Double.MAX_VALUE;
		for (double start : angles) {
			double width = 0;
			for (double other : angles) {
				double d = other - start;
				d -= Math.floor(d / (2 * Math.PI)) * 2 * Math.PI;
				width = Math.max(width, d);
			}
			if (width < bestWidth) {
				bestWidth = width;
				bestStart = start;
			}
		}
		return new double[] {bestStart, bestWidth};
	}

	/**
	 * A pitch near {@code preferred} (degrees, as the game counts it: up is negative) at which the crosshair, faced that
	 * way, rests on no block within reach: a shield only blocks across the level, so which way it looks up or down does
	 * not matter to it, but with the crosshair on a block the use key is not held (it would open a door or a chest when
	 * the shield came down). Looking at a shooter down a slope, or past a wall's edge, it looks higher instead.
	 */
	private static float pitchOffBlocks(ClientLevel level, LocalPlayer player, float yaw, float preferred) {
		for (float pitch : new float[] {preferred, Math.min(preferred, 0) - 20, -45, -70}) {
			if (!blockAlong(level, player, pitch, yaw)) {
				return pitch;
			}
		}
		return preferred;
	}

	private static boolean blockAlong(ClientLevel level, LocalPlayer player, float pitch, float yaw) {
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(Vec3.directionFromRotation(pitch, yaw).scale(player.blockInteractionRange() + 1));
		BlockHitResult hit = level.clip(new net.minecraft.world.level.ClipContext(eye, end, net.minecraft.world.level.ClipContext.Block.OUTLINE,
			net.minecraft.world.level.ClipContext.Fluid.NONE, player));
		return hit.getType() != HitResult.Type.MISS;
	}

	/**
	 * A hit taken mid-fight, logged with what the shield was doing and where the shooters stood off the way it faced
	 * (degrees, positive to its right). A bolt also gets through a raised shield when it strikes the side of the body (it
	 * counts as from where it strikes), which the server alone can tell.
	 */
	private void logHit(LocalPlayer player, float amount) {
		DamageSource source = player.getLastDamageSource();
		Vec3 facing = Vec3.directionFromRotation(0, player.getYHeadRot());
		List<String> around = new ArrayList<>();
		for (Shooter shooter : shooters.values()) {
			Mob mob = shooter.mob();
			if (!mob.isAlive() || mob.distanceTo(player) > ATTACKER_RADIUS) {
				continue;
			}
			around.add(String.format(Locale.ROOT, "%.0f deg %.1f m shot in %d%s", offFacing(facing, mob.position().subtract(player.position())), mob.distanceTo(player),
				shotIn(mob), mob.hasLineOfSight(player) ? "" : " unseen"));
		}
		PiAgentClient.LOG.info("pi-agent guardian: hit -{} in {} ({}); shield {}, {}{}; shooters {}", String.format(Locale.ROOT, "%.1f", amount), mode.name().toLowerCase(Locale.ROOT),
			source == null ? "?" : source.getMsgId(), shieldAtHit(player), player.onGround() ? "on the ground" : "in the air",
			player.isSprinting() ? " at a sprint" : "", around);
	}

	/**
	 * The shield as it was when the hit just seen landed: down, raised but not yet blocking (a shield blocks only once it has
	 * been up its block delay, a quarter of a second), or up and blocking (a hit through it then came from the side or behind).
	 * The server counts its time up from when it heard of it (a tick after the client, and the round trip), and the hit is
	 * seen here a tick after it landed: the server's count then was the count here less two ticks and the round trip.
	 */
	private String shieldAtHit(LocalPlayer player) {
		if (!player.isUsingItem() || !player.getUseItem().has(DataComponents.BLOCKS_ATTACKS)) {
			return "down";
		}
		int delay = blockDelay(player.getUseItem());
		int up = Math.max(0, player.getTicksUsingItem() - 2 - lagTicks(player));
		return up >= delay ? "up " + up + " ticks (blocking)" : "raised " + up + " ticks, not yet blocking (blocks after " + delay + ")";
	}

	/** Ticks a raised shield takes before it blocks: its block delay (5 for a shield), 0 for an item that does not block. */
	private static int blockDelay(ItemStack shield) {
		net.minecraft.world.item.component.BlocksAttacks blocks = shield.get(DataComponents.BLOCKS_ATTACKS);
		return blocks == null ? 0 : blocks.blockDelayTicks();
	}

	/** The connection's round trip in whole ticks (to the nearest), as the server last measured it; 0 when it is not known. */
	private static int lagTicks(LocalPlayer player) {
		net.minecraft.client.multiplayer.PlayerInfo info = player.connection.getPlayerInfo(player.getUUID());
		return info == null ? 0 : (info.getLatency() + 25) / 50;
	}

	/** Degrees from {@code facing} to {@code to} on the level, positive to the right. */
	private static double offFacing(Vec3 facing, Vec3 to) {
		double a = Math.toDegrees(Math.atan2(to.z, to.x) - Math.atan2(facing.z, facing.x));
		return Mth.wrapDegrees(a);
	}

	/** How far a shooter can hit from: a fireball flies on until it hits something, arrows and tridents drop. */
	private static double shotRange(Mob mob) {
		ItemStack held = mob.getMainHandItem();
		return held.is(Items.BOW) || held.is(Items.CROSSBOW) || held.is(Items.TRIDENT) ? SHIELD_RANGE : ATTACKER_RADIUS;
	}

	/** Of the shooters in sight within their range ({@link #shotRange}), the one that can shoot soonest (the nearer of two), or null. */
	private Mob nextShooter(List<Mob> shooters, LocalPlayer player) {
		Mob next = null;
		for (Mob shooter : shooters) {
			if (shooter.distanceTo(player) > shotRange(shooter)) {
				continue;
			}
			int diff = next == null ? -1 : Integer.compare(shotIn(shooter), shotIn(next));
			if (diff < 0 || diff == 0 && shooter.distanceTo(player) < next.distanceTo(player)) {
				next = shooter;
			}
		}
		return next;
	}

	/** Once an engagement: a shield carried goes into the off-hand for getting away (fighting puts it there too). */
	private void readyShield(Minecraft mc, LocalPlayer player) {
		if (shieldReady) {
			return;
		}
		shieldReady = true;
		int shield = Inventories.find(player, stack -> stack.is(Items.SHIELD));
		if (shield >= 0 && !player.getOffhandItem().is(Items.SHIELD)) {
			Inventories.equipInto(mc, player, shield, EquipmentSlot.OFFHAND);
		}
	}

	/** Low on health, or too hungry to sprint, with food it can eat and no melee mob close behind. */
	private static boolean hungryInFlight(LocalPlayer player, List<Threat> engaging) {
		boolean low = player.getHealth() <= FLIGHT_EAT_HEALTH || player.getFoodData().getFoodLevel() <= SPRINT_FOOD;
		return low && player.canEat(false) && Inventories.bestFood(player) >= 0 && !meleeClose(engaging);
	}

	/**
	 * One tick of eating while getting away: walking on away from {@code toThreats} (eating slows a player to a walk), or
	 * standing still behind cover (null).
	 */
	private void eatInFlight(Minecraft mc, LocalPlayer player, Vec3 toThreats) {
		if (eat == null) {
			eat = new EatTask(new AgentAction.Eat(null, 10_000));
		}
		mc.options.keySprint.setDown(false);
		ActionResult done = eat.tick(mc, player);
		if (done != null) {
			eat.stop(mc);
			eat = null;
			// the weapon goes back in hand when it fights again
			weaponChosen = false;
			if (done.ok() && done.data() != null && done.data().has("item")) {
				ateMidFight.merge(done.data().get("item").getAsString(), 1, Integer::sum);
			}
			release(mc);
			return;
		}
		if (toThreats == null || toThreats.lengthSqr() < 1e-6) {
			release(mc);
			return;
		}
		Vec3 away = toThreats.scale(-1);
		float yaw = (float)(Mth.atan2(away.z, away.x) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		boolean safe = safeToward(mc.level, player, away);
		mc.options.keyDown.setDown(false);
		mc.options.keyLeft.setDown(false);
		mc.options.keyRight.setDown(false);
		mc.options.keyUp.setDown(safe);
		mc.options.keyJump.setDown(safe && player.horizontalCollision && player.onGround() && Footing.safeToJump(mc.level, player, away));
	}

	private void stopEating(Minecraft mc) {
		if (eat != null) {
			eat.stop(mc);
			eat = null;
		}
	}

	/** Presses the movement keys (relative to where the player faces) that take it along {@code direction}, if that way is safe. */
	private static void walkToward(Minecraft mc, LocalPlayer player, Vec3 direction) {
		walkToward(mc, player, direction, 3);
	}

	/** {@link #walkToward(Minecraft, LocalPlayer, Vec3)}, stepping down as far as {@code depth} allows ({@link #safeToward(ClientLevel, LocalPlayer, Vec3, int)}). */
	private static void walkToward(Minecraft mc, LocalPlayer player, Vec3 direction, int depth) {
		mc.options.keyUp.setDown(false);
		mc.options.keyDown.setDown(false);
		mc.options.keyLeft.setDown(false);
		mc.options.keyRight.setDown(false);
		mc.options.keyJump.setDown(false);
		Vec3 flat = direction.multiply(1, 0, 1);
		if (flat.lengthSqr() < 1.0e-6 || !safeToward(mc.level, player, flat, depth)) {
			return;
		}
		flat = flat.normalize();
		Vec3 forward = Vec3.directionFromRotation(0, player.getYRot());
		Vec3 right = new Vec3(-forward.z, 0, forward.x);
		double ahead = flat.dot(forward);
		double side = flat.dot(right);
		if (Math.abs(ahead) > 0.38) {
			(ahead > 0 ? mc.options.keyUp : mc.options.keyDown).setDown(true);
		}
		if (Math.abs(side) > 0.38) {
			(side > 0 ? mc.options.keyRight : mc.options.keyLeft).setDown(true);
		}
		mc.options.keyJump.setDown(player.horizontalCollision && player.onGround() && Footing.safeToJump(mc.level, player, flat));
	}

	/**
	 * Of the ways within a right angle of straight away from the shooters, the one nearest straight away whose spot 4, 7 or
	 * 10 blocks out (walkable: within 3 blocks of the height it stands at) none of them can see: a wall, a tree, a rise
	 * between them. Null when nothing nearby gives cover.
	 */
	static Vec3 coverDirection(net.minecraft.client.multiplayer.ClientLevel level, LocalPlayer player, List<Mob> shooters, Vec3 away) {
		Vec3 flat = new Vec3(away.x, 0, away.z).normalize();
		for (int degrees : new int[] {0, 30, -30, 60, -60, 90, -90}) {
			double r = Math.toRadians(degrees);
			Vec3 dir = new Vec3(flat.x * Math.cos(r) - flat.z * Math.sin(r), 0, flat.x * Math.sin(r) + flat.z * Math.cos(r));
			for (double distance : new double[] {4, 7, 10}) {
				if (!clearWay(level, player, dir, distance)) {
					// a wall (the cover itself, often) or lava across the straight way: not that way
					break;
				}
				Vec3 spot = player.position().add(dir.scale(distance));
				double ground = floorNear(level, Mth.floor(spot.x), Mth.floor(spot.z), Mth.floor(player.getY() + 0.01), 3);
				if (Double.isNaN(ground)) {
					continue;
				}
				Vec3 eye = new Vec3(spot.x, ground + player.getEyeHeight(), spot.z);
				boolean hidden = true;
				for (Mob shooter : shooters) {
					net.minecraft.world.phys.BlockHitResult hit = level.clip(new net.minecraft.world.level.ClipContext(shooter.getEyePosition(), eye,
						net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, shooter));
					if (hit.getType() == HitResult.Type.MISS) {
						hidden = false;
						break;
					}
				}
				if (hidden) {
					return dir;
				}
			}
		}
		return null;
	}

	/**
	 * Running from shooters with no cover near: how many degrees off {@code from} to run, the first way {@link #clearWay
	 * clear} for {@link #OPEN_WAY} blocks (else half that) and no nearer them than a right angle off straight
	 * {@code away} of: across their line of fire to {@code side} (1 or -1), then to the other side, straight on, then
	 * wider; with {@code side} 0, straight on first, then wider and wider to either side. NaN when none is open.
	 */
	private static double openWay(ClientLevel level, LocalPlayer player, Vec3 from, Vec3 away, int side) {
		double[] turns = side == 0 ? new double[] {0, 30, -30, 60, -60, 90, -90}
			: new double[] {side * DODGE_DEGREES, -side * DODGE_DEGREES, 0, side * 2 * DODGE_DEGREES, -side * 2 * DODGE_DEGREES};
		Vec3 flat = new Vec3(from.x, 0, from.z).normalize();
		Vec3 flatAway = new Vec3(away.x, 0, away.z).normalize();
		// a way it can step along first; up where it cannot step anywhere (its pillar), a way open below it; then half as far
		for (double distance : new double[] {OPEN_WAY, OPEN_WAY / 2}) {
			for (boolean step : new boolean[] {true, false}) {
				for (double turn : turns) {
					Vec3 dir = flat.yRot((float)Math.toRadians(turn));
					if (dir.dot(flatAway) > -0.01 && (!step || safeToward(level, player, dir, 4)) && clearWay(level, player, dir, distance)) {
						return turn;
					}
				}
			}
		}
		return Double.NaN;
	}

	/** Degrees from {@code from} to {@code to}, seen from above. */
	private static double turned(Vec3 from, Vec3 to) {
		return Math.toDegrees(Math.atan2(from.x * to.z - from.z * to.x, from.x * to.x + from.z * to.z));
	}

	/** The way nearest straight {@code away}, all round, whose next block and a half is {@link #clearWay clear}; null if none. */
	private static Vec3 dryStep(ClientLevel level, LocalPlayer player, Vec3 away) {
		Vec3 flat = new Vec3(away.x, 0, away.z).normalize();
		for (int turn = 0; turn <= 180; turn += 30) {
			for (int sign : new int[] {1, -1}) {
				Vec3 dir = flat.yRot((float)Math.toRadians(sign * turn));
				if (clearWay(level, player, dir, 1.5, false)) {
					return dir;
				}
			}
		}
		return null;
	}

	/**
	 * The height of the feet standing on the floor of a column, within {@code within} blocks of {@code feetY} (the
	 * nearest), with room for the body above it and no lava or fire there; NaN if none. Not the top of the column: under
	 * a roof (the Nether's, a cave's) that is far above.
	 */
	private static double floorNear(ClientLevel level, int x, int z, int feetY, int within) {
		for (int i = 0; i <= 2 * within; i++) {
			int y = feetY + (i % 2 == 0 ? i / 2 : -(i + 1) / 2);
			BlockPos feet = new BlockPos(x, y, z);
			BlockPos floor = feet.below();
			net.minecraft.world.phys.shapes.VoxelShape under = level.getBlockState(floor).getCollisionShape(level, floor);
			if (under.isEmpty() || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
				|| !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()) {
				continue;
			}
			if (hazard(level, feet) || hazard(level, floor)) {
				return Double.NaN;
			}
			return floor.getY() + under.max(net.minecraft.core.Direction.Axis.Y);
		}
		return Double.NaN;
	}

	/**
	 * Whether a straight run that far that way meets nothing at head height, no lava or fire underfoot, and no water (with
	 * shooters about a swim is slow going in the open, and it sinks).
	 */
	private static boolean clearWay(ClientLevel level, LocalPlayer player, Vec3 dir, double distance) {
		return clearWay(level, player, dir, distance, true);
	}

	/** {@link #clearWay(ClientLevel, LocalPlayer, Vec3, double)}; with {@code shore} false, water beside the way does not count. */
	private static boolean clearWay(ClientLevel level, LocalPlayer player, Vec3 dir, double distance, boolean shore) {
		// water a block to either side counts too: running along a shore under fire, a hit's knockback put it in (2026-11-19 test)
		Vec3 side = new Vec3(-dir.z, 0, dir.x).normalize();
		for (double along = 0.5; along <= distance; along += 0.5) {
			Vec3 at = player.position().add(dir.scale(along));
			BlockPos head = BlockPos.containing(at.x, player.getY() + 1.2, at.z);
			BlockPos feet = BlockPos.containing(at.x, player.getY() + 0.01, at.z);
			if (!level.getBlockState(head).getCollisionShape(level, head).isEmpty() || hazard(level, feet) || hazard(level, feet.below()) || waterUnder(level, feet)
				|| shore && waterUnder(level, BlockPos.containing(at.add(side).x, player.getY() + 0.01, at.add(side).z))
				|| shore && waterUnder(level, BlockPos.containing(at.subtract(side).x, player.getY() + 0.01, at.subtract(side).z))) {
				return false;
			}
		}
		return true;
	}

	/** Whether the first thing at or under {@code feet}, within 5 blocks down, is water (not something solid to stand on). */
	private static boolean waterUnder(ClientLevel level, BlockPos feet) {
		for (int dy = 0; dy <= 5; dy++) {
			BlockPos pos = feet.below(dy);
			BlockState state = level.getBlockState(pos);
			if (state.getFluidState().is(FluidTags.WATER)) {
				return true;
			}
			if (!state.getCollisionShape(level, pos).isEmpty()) {
				return false;
			}
		}
		return false;
	}

	// ---- eating -----------------------------------------------------------------------------------------------------

	private void startEating(Minecraft mc) {
		release(mc);
		stopNav();
		eat = new EatTask(new AgentAction.Eat(null, 10_000));
	}

	private void tickEat(Minecraft mc, LocalPlayer player, List<Threat> threats) {
		List<Threat> engaging = engaging(threats, player);
		if (!engaging.isEmpty()) {
			eat.stop(mc);
			eat = null;
			ate = "interrupted";
			kind = "fight";
			mode = Mode.FIGHT;
			replan(mc, player, engaging);
			return;
		}
		ActionResult done = eat.tick(mc, player);
		if (done == null) {
			return;
		}
		eat.stop(mc);
		eat = null;
		ate = done.ok() && done.data() != null && done.data().has("item") ? done.data().get("item").getAsString() : "nothing";
		if (done.ok()) {
			meals++;
		}
		int food = player.getFoodData().getFoodLevel();
		if (done.ok() && player.getHealth() < player.getMaxHealth() && food < REGEN_FOOD && meals < MAX_MEALS && Inventories.bestFood(player) >= 0) {
			// health only comes back with the food bar at 18 or more: one bite is not always enough
			startEating(mc);
			return;
		}
		finish(mc, player, null);
	}

	// ---- shield and loot --------------------------------------------------------------------------------------------

	/**
	 * Blocks with a shield in the off-hand, like holding the use key. Not while the crosshair is on a block that does
	 * something when used (a door, a chest, a bed: the use key would work it if blocking stopped); on any other block (a wall,
	 * the floor, the ceiling of a low room) the use key does nothing but raise the shield.
	 */
	private void raiseShield(Minecraft mc, LocalPlayer player) {
		raiseShield(mc, player, false);
	}

	/** {@code overBlock}: even with the crosshair on a block that does something when used (building a pillar: the block underfoot, where a use would put a block anyway). */
	private void raiseShield(Minecraft mc, LocalPlayer player, boolean overBlock) {
		if (!player.getOffhandItem().is(Items.SHIELD) || !overBlock && mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
			&& usable(mc.level, hit.getBlockPos())) {
			lowerShield(mc, player);
			return;
		}
		if (!player.isUsingItem()) {
			mc.gameMode.useItem(player, InteractionHand.OFF_HAND);
		}
		mc.options.keyUse.setDown(player.isUsingItem());
		shieldUp = player.isUsingItem();
	}

	private void lowerShield(Minecraft mc, LocalPlayer player) {
		if (!shieldUp) {
			return;
		}
		shieldUp = false;
		mc.options.keyUse.setDown(false);
		if (player.isUsingItem() && mc.gameMode != null) {
			mc.gameMode.releaseUsingItem(player);
		}
	}

	/** Block kinds and whether they do something when used, by the block's own code ({@link #usable}). */
	private static final Map<Class<?>, Boolean> USABLE = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * Whether the block does something when used with the use key: it opens a menu (a chest, a furnace, a crafting table),
	 * or its kind has use of its own (a door, a bed, a lever); a plain block (stone, planks, stairs) does nothing.
	 */
	static boolean usable(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getMenuProvider(level, pos) != null || USABLE.computeIfAbsent(state.getBlock().getClass(), Guardian::hasOwnUse);
	}

	private static boolean hasOwnUse(Class<?> kind) {
		for (Class<?> type = kind; type != null && type != net.minecraft.world.level.block.state.BlockBehaviour.class; type = type.getSuperclass()) {
			for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
				if (method.getName().equals("useWithoutItem") || method.getName().equals("useItemOn")) {
					return true;
				}
			}
		}
		return false;
	}

	/** An item that turned up near the player since the fight began (a mob's drop), or null. */
	private ItemEntity newDrop(Minecraft mc, LocalPlayer player) {
		ItemEntity nearest = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(LOOT_RADIUS, 4, LOOT_RADIUS), ItemEntity::isAlive)) {
			if (!itemsBefore.contains(item.getId()) && (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		return nearest;
	}

	/** After a won fight: pick up what the mobs dropped, then carry on as after any fight. */
	private void tickLoot(Minecraft mc, LocalPlayer player, List<Threat> threats) {
		List<Threat> engaging = engaging(threats, player);
		if (!engaging.isEmpty()) {
			stopLootNav();
			mode = Mode.FIGHT;
			replan(mc, player, engaging);
			return;
		}
		ItemEntity drop = newDrop(mc, player);
		if (drop == null || ++lootTicks > LOOT_TICKS) {
			stopLootNav();
			release(mc);
			looted = true;
			afterFight(mc, player);
			return;
		}
		Vec3 to = drop.position();
		if (Math.abs(to.y - player.getY()) < 1.2 && safeToward(mc.level, player, to.subtract(player.position()))) {
			stopLootNav();
			ActionRunner.walkToward(mc, player, to, 0.2);
			return;
		}
		Navigator nav = runner.navigator();
		if (nav == null) {
			looted = true;
			return;
		}
		if (!lootNav || nav.poll().phase() != Navigator.Phase.RUNNING) {
			lootNav = true;
			nav.goTo(drop.blockPosition(), 1);
		}
	}

	private void stopLootNav() {
		if (lootNav && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		lootNav = false;
	}

	// ---- hazards and armor ------------------------------------------------------------------------------------------

	/**
	 * Standing pressed against a cactus, or on one or on a magma block, hurts every half second for as long as it stands
	 * there (benches: green-dye, left against a cactus after digging the one above it, was pricked to death in 15 s while
	 * it crafted). With nothing running and just hurt by one, it steps away from it as a player would: only where the step
	 * is safe, and for at most {@link #PRICK_STEP_TICKS}.
	 */
	private boolean stepOffPricks(Minecraft mc, LocalPlayer player) {
		BlockPos spike = runner.currentType() == null && pricked() ? pricking(mc.level, player) : null;
		if (spike == null) {
			stopStepping(mc);
			prickSteps = 0;
			return false;
		}
		if (prickSteps >= PRICK_STEP_TICKS) {
			stopStepping(mc);
			return false;
		}
		Vec3 away = player.position().subtract(Vec3.atBottomCenterOf(spike)).multiply(1, 0, 1);
		Vec3 base = away.lengthSqr() < 1.0e-4 ? new Vec3(1, 0, 0) : away.normalize();
		Vec3 way = null;
		for (int i = 0; i < 8 && way == null; i++) {
			// straight away from it first, then turning further and further either side
			Vec3 dir = base.yRot((float)(Math.PI / 4 * ((i + 1) / 2) * (i % 2 == 0 ? 1 : -1)));
			if (safeToward(mc.level, player, dir)) {
				way = dir;
			}
		}
		if (way == null) {
			PiAgentClient.LOG.info("pi-agent guardian: hurt by {} at {} and no safe step away from it", BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(spike).getBlock()), spike.toShortString());
			prickSteps = PRICK_STEP_TICKS;
			stopStepping(mc);
			return false;
		}
		if (prickSteps++ == 0) {
			PiAgentClient.LOG.info("pi-agent guardian: hurt by {} at {}, stepping away from it", BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(spike).getBlock()), spike.toShortString());
		}
		float yaw = (float)(Mth.atan2(way.z, way.x) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		mc.options.keySprint.setDown(false);
		mc.options.keyUp.setDown(true);
		stepping = true;
		return true;
	}

	private void stopStepping(Minecraft mc) {
		if (stepping) {
			mc.options.keyUp.setDown(false);
			stepping = false;
		}
	}

	/** Hurt by a cactus or a magma block within the last {@link #PRICKED_MS}. */
	private static boolean pricked() {
		for (Hurts.Hurt hurt : Hurts.since(System.currentTimeMillis() - PRICKED_MS)) {
			if (hurt.cause().equals("cactus") || hurt.cause().equals("hot_floor")) {
				return true;
			}
		}
		return false;
	}

	/** A cactus its body touches (pressed against its side, or standing on it), or a magma block it stands on; null if none. */
	private static BlockPos pricking(ClientLevel level, LocalPlayer player) {
		AABB box = player.getBoundingBox().inflate(0.01, 0, 0.01).expandTowards(0, -0.01, 0);
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			BlockState state = level.getBlockState(pos);
			if (state.is(Blocks.CACTUS) || state.is(Blocks.MAGMA_BLOCK) && pos.getY() < player.getY() && !player.isSteppingCarefully()) {
				return pos.immutable();
			}
		}
		return null;
	}
	/**
	 * "in lava", "standing in fire", "knocked over lava" or "running out of air", or null. Knocked over lava: in the air
	 * with lava under it and no ground nearer, after a hit or in a fight; steering back starts before it lands in it.
	 */
	private static String hazard(LocalPlayer player, boolean fighting, double airHazard) {
		if (player.isInLava()) {
			return "in lava";
		}
		if (!player.onGround() && !player.isInWater() && (fighting || player.hurtTime > 0) && Footing.overLava((ClientLevel)player.level(), player.getBoundingBox())) {
			return "knocked over lava";
		}
		// fire burns as long as it is stood in (a player steps out): a fire on the ground, a fireball's flames
		if (inFire(player)) {
			return "standing in fire";
		}
		// a lingering cloud that harms hurts again every second it is stood in: out of it, like out of fire
		Clouds.Cloud cloud = Clouds.touching((ClientLevel)player.level(), player.getBoundingBox(), Clouds.NEAR);
		if (cloud != null) {
			return "in " + cloud.describe();
		}
		if (player.isUnderWater() && player.getAirSupply() < player.getMaxAirSupply() * airHazard) {
			return "running out of air";
		}
		return null;
	}

	/** Fire touching its body: the player's box is wider than a block, so fire in a neighbouring block burns it too. */
	private static boolean inFire(LocalPlayer player) {
		AABB box = player.getBoundingBox().deflate(0.001);
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			if (player.level().getBlockState(pos).is(BlockTags.FIRE)) {
				return true;
			}
		}
		return false;
	}

	/** Get out of lava, fire or water: head for the nearest dry spot to stand on, swimming (jump held) all the way. */
	private void tickEscape(Minecraft mc, LocalPlayer player) {
		if (escapeHot && !kind.equals("escape") && target != null && target.isAlive() && !(target instanceof Creeper)
			&& player.getAttackStrengthScale(0.5f) >= 0.95f && player.hasLineOfSight(target)
			&& Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition())) <= player.entityInteractionRange() - 0.25) {
			// knocked into it mid-fight with the mob at the edge where it climbs out: a charged hit knocks it back from the
			// edge (its blow there would knock the player straight back in); a hit needs no turn from the way out
			attack(mc, player, target);
		}
		boolean lava = player.isInLava() || inFire(player);
		boolean wet = player.isInWater();
		boolean overLava = !player.onGround() && Footing.overLava(mc.level, player.getBoundingBox());
		// out of a harmful cloud counts only where a spot to stand on would: clear of its edge by the room its growth needs
		boolean clouded = Clouds.touching(mc.level, player.getBoundingBox(), Clouds.NEAR) != null || Clouds.inCell(mc.level, player.blockPosition())
			|| Clouds.inCell(mc.level, player.blockPosition().above());
		boolean safe = !lava && !overLava && !clouded && (!wet || (!player.isUnderWater() && player.getAirSupply() >= player.getMaxAirSupply()));
		// out of lava or fire only counts standing on the ground: in the air (a jump out, a hop) it can come down in it again,
		// but not on the way into a cauldron from beside it
		if (safe && (player.onGround() || !wet && (!escapeHot || cauldronJump))) {
			// out of it but still alight: a player runs for water, or at least away from the heat, until the fire is out
			if (escapeHot && !wet && burning(player)) {
				if (putOutFire(mc, player)) {
					return;
				}
				if (escapeReason.equals("on fire")) {
					// the way to put it out is gone (blocked, or the water too far after all): not looked for again straight away
					douseHoldUntil = clock + DOUSE_HOLD_TICKS;
				}
			}
			// the fire is out: the water from a bucket goes back in it, as a player takes it back up
			if (bucketWater != null && !burning(player) && takeBackWater(mc, player)) {
				return;
			}
			if (escapeReason.equals("on fire") && wet && burning(player)) {
				// in the water: the fire is out within a tick
				release(mc);
				return;
			}
			// out of it, but lava or fire still in or right beside a cell it stands in: a knock, a slip or the lava spreading
			// a block puts it back in; on to where there is none (mid-fight the fight goes on at once, the ledge guard keeping it
			// off the edge: walking on would be into the mob as often as not)
			if (escapeHot && kind.equals("escape") && moveClear(mc, player)) {
				return;
			}
			if (escapeHot) {
				// stand still on the dry ground: walking on (jump held) can carry it over the far edge, back into it
				release(mc);
			}
			// only alight (no lava or fire about): once it is out, straight back to what it was doing
			if (++escapeSafeTicks >= (escapeReason.equals("on fire") ? 2 : 10)) {
				release(mc);
				if (kind.equals("escape")) {
					finish(mc, player, null);
				} else {
					mode = Mode.FIGHT;
				}
			}
			return;
		}
		escapeSafeTicks = 0;
		if (escapeTarget == null || ticks % 10 == 0) {
			escapeRoute = escapeRoute(mc.level, player, SAFE_SPOT_RADIUS);
			if (escapeRoute == null) {
				escapeRoute = escapeRoute(mc.level, player, 2 * SAFE_SPOT_RADIUS);
			}
			// no way out it can swim or walk: at least head for the nearest dry ground
			escapeTarget = escapeRoute != null ? escapeRoute.get(escapeRoute.size() - 1) : drySpot(mc.level, player, SAFE_SPOT_RADIUS);
			if (escapeTarget == null) {
				escapeTarget = drySpot(mc.level, player, 2 * SAFE_SPOT_RADIUS);
			}
		}
		escapeTicks++;
		// head out of the water and no dry ground it can get to (out at sea, or in a gap of air under the roof of a flooded
		// tunnel): once its breath is back it is out of danger, and where to go from there is the agent's call. The dry
		// ground a search finds behind rock does not count: swimming at it only takes the head back under.
		boolean breathing = wet && !lava && !player.isUnderWater();
		afloatTicks = breathing && escapeRoute == null && player.getAirSupply() >= player.getMaxAirSupply() ? afloatTicks + 1 : 0;
		if (afloatTicks >= BREATH_BACK_TICKS) {
			handBackAir(mc, player, breathBackNote(mc.level, player), false);
			return;
		}
		// still at it with no drowning to show for it: it is getting nowhere, so it says so and hands back
		if (!escapeHot && escapeTicks >= AIR_ESCAPE_TICKS && ticks - lastHurtTick >= HURT_RECENT_TICKS) {
			handBackAir(mc, player, noWayNote(mc.level, player, "still in the water after " + AIR_ESCAPE_TICKS / 20 + " s of trying"), player.isUnderWater());
			return;
		}
		// head under water: swim the way the water actually goes to the nearest air, as a player would (straight at a
		// dry spot can mean into a wall when the way out is the shaft it fell down)
		if (!lava && player.isUnderWater()) {
			if (airRoute == null || ticks % 5 == 0) {
				airRoute = airRoute(mc.level, player);
			}
			if (airRoute == null) {
				// no water way to air (under ice, or a flooded room with a lid): break the block capping the water overhead; one
				// that takes long to dig (stone by hand) only once drowning hurts, till then the agent may know a better way
				BlockPos lid = lidAbove(mc.level, player, ticks - lastHurtTick >= HURT_RECENT_TICKS);
				if (lid != null) {
					noWayTicks = 0;
					Vec3 center = Vec3.atCenterOf(lid);
					player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
					// standing on the bottom it digs five times faster than afloat: it stays down when the lid is in reach from there
					mc.options.keyJump.setDown(!(player.onGround() && Reach.inReach(player, lid)));
					mc.options.keyUp.setDown(false);
					if (Reach.inReach(player, lid)) {
						if (!lid.equals(lidDigging)) {
							int tool = Inventories.bestTool(player, mc.level.getBlockState(lid));
							if (tool >= 0) {
								Inventories.holdInMainHand(mc, player, tool);
							}
							mc.gameMode.startDestroyBlock(lid, Direction.DOWN);
							lidDigging = lid;
						} else {
							mc.gameMode.continueDestroyBlock(lid, Direction.DOWN);
						}
						player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
					}
					return;
				}
				// nothing to swim to and nothing overhead to dig: until drowning hurts it, where to dig or build is the agent's call
				if (++noWayTicks >= NO_WAY_TICKS && ticks - lastHurtTick >= HURT_RECENT_TICKS) {
					handBackAir(mc, player, noWayNote(mc.level, player, "no air it can swim to within " + AIR_ROUTE_RADIUS + " blocks and nothing over its head it can dig"), true);
					return;
				}
			} else {
				noWayTicks = 0;
			}
			if (airRoute != null) {
				Vec3 eye = player.getEyePosition();
				BlockPos next = airRoute.get(Math.min(1, airRoute.size() - 1));
				if (airRoute.size() > 2 && eye.distanceToSqr(Vec3.atCenterOf(next)) < 0.25) {
					next = airRoute.get(2);
				}
				Vec3 to = Vec3.atCenterOf(next);
				double dx = to.x - player.getX();
				double dz = to.z - player.getZ();
				double horizontal = Math.sqrt(dx * dx + dz * dz);
				float yaw = (float)(Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
				player.setYRot(yaw);
				player.setYHeadRot(yaw);
				player.setXRot((float)(-Mth.atan2(to.y - eye.y, Math.max(horizontal, 0.01)) * Mth.RAD_TO_DEG));
				mc.options.keyJump.setDown(to.y > player.getY() + 0.2);
				mc.options.keyUp.setDown(horizontal > 0.15 || to.y < player.getY());
				mc.options.keySprint.setDown(horizontal > 0.15);
				return;
			}
		} else {
			airRoute = null;
		}
		mc.options.keyJump.setDown(true);
		if (breathing && escapeRoute == null) {
			// head out, no dry ground it can get to: keep the head up and get its breath back where it is
			mc.options.keyUp.setDown(false);
			mc.options.keySprint.setDown(false);
			return;
		}
		if (escapeTarget != null) {
			Vec3 to = Vec3.atBottomCenterOf(waypoint(player));
			float yaw = (float)(Mth.atan2(to.z - player.getZ(), to.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
			player.setYRot(yaw);
			player.setYHeadRot(yaw);
			player.setXRot(lava ? 0 : -20);
			boolean there = to.subtract(player.position()).horizontalDistance() < 0.3 && waypoint(player).equals(escapeTarget);
			mc.options.keyUp.setDown(!there);
			mc.options.keySprint.setDown(!lava && !there);
		}
	}

	/** How far (blocks, any way it can walk) it goes for water to put out a fire on it. */
	private static final int WATER_RADIUS = 5;
	private static final int WATER_STEPS = 8;
	/** With no water near, it stands at least this far (blocks across) from lava or fire while the fire on it burns out. */
	private static final int FIRE_CLEARANCE = 2;

	/** Alight and hurt by it (fire resistance makes burning harmless, so then it does not count). */
	private static boolean burning(LocalPlayer player) {
		return player.isOnFire() && !player.hasEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE);
	}

	/**
	 * Alight, on dry ground: into whatever puts it out within a few blocks if there is any (water, rain, a cauldron of
	 * water, powder snow: each puts it out at once), else water from a bucket carried emptied at the feet (and taken back
	 * up once it is out), else (an escape from lava or fire, not a fight) a few blocks clear of the lava or fire and still
	 * there until the fire goes out. True while it is doing that; false with none of that to hand (mid-fight the fight
	 * goes on while it burns out).
	 */
	private boolean putOutFire(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		boolean onlyAlight = escapeReason.equals("on fire");
		cauldronJump = false;
		if (bucketWater != null) {
			// emptied a moment ago: the server has it in a tick or two
			mc.options.keyUp.setDown(false);
			if (++bucketTicks <= BUCKET_TICKS) {
				return true;
			}
			if (!level.getFluidState(bucketWater).is(FluidTags.WATER)) {
				// the water never came (the server refused it)
				bucketWater = null;
				fireWater = null;
				fireDoused = null;
			}
			return false;
		}
		BlockPos cauldron = fireWater == null ? null : cauldronBeside(level, fireWater);
		boolean intoCauldron = cauldron != null && (overColumn(player, fireWater) || overColumn(player, cauldron));
		if (ticks >= fireNextCheck && !intoCauldron && (player.onGround() || fireRoute == null)) {
			// looked for again from the ground only (mid-jump it is not where it stands), and not on the way into a cauldron
			fireNextCheck = ticks + 10;
			fireRoute = douseRoute(level, player);
			fireWater = fireRoute != null ? fireRoute.get(fireRoute.size() - 1) : null;
			fireDoused = fireWater == null ? null : douseName(level, fireWater) + " at " + at(fireWater);
			if (fireRoute == null && kind.equals("escape") && !onlyAlight && hotWithin(level, player.blockPosition(), FIRE_CLEARANCE)) {
				fireRoute = escapeRoute(level, player, SAFE_SPOT_RADIUS, pos -> standDry(level, pos) && !hotWithin(level, pos, FIRE_CLEARANCE), false);
			}
			cauldron = fireWater == null ? null : cauldronBeside(level, fireWater);
			intoCauldron = cauldron != null && (overColumn(player, fireWater) || overColumn(player, cauldron));
		}
		// water a step or two away is as quick as the bucket and leaves nothing to take back
		if ((fireWater == null || fireRoute.size() > 3) && pourAtFeet(mc, player)) {
			return true;
		}
		cauldronJump = intoCauldron;
		if (intoCauldron) {
			// beside the cauldron: a jump up onto its rim; from the rim, in: the opening is a quarter block wider than the body,
			// so it steps at the middle a little at a time (a walk's stride would carry it over the hole onto the far rim)
			escapeSafeTicks = 0;
			Vec3 to = Vec3.atBottomCenterOf(cauldron);
			float yaw = (float)(Mth.atan2(to.z - player.getZ(), to.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
			player.setYRot(yaw);
			player.setYHeadRot(yaw);
			player.setXRot(0);
			boolean onRim = player.onGround() && player.blockPosition().getY() > cauldron.getY();
			mc.options.keyUp.setDown(!onRim || player.getDeltaMovement().horizontalDistance() < CAULDRON_STEP);
			mc.options.keySprint.setDown(false);
			mc.options.keyJump.setDown(player.onGround() && !onRim);
			return true;
		}
		if (fireRoute == null || fireRoute.size() < 2) {
			if (!kind.equals("escape") || onlyAlight) {
				return false;
			}
			// nothing to put it out with and clear of the heat: stand still until it burns out
			release(mc);
			escapeSafeTicks = 0;
			if (burnWaitFrom < 0) {
				burnWaitFrom = ticks;
			}
			return true;
		}
		escapeSafeTicks = 0;
		escapeRoute = fireRoute;
		escapeTarget = fireRoute.get(fireRoute.size() - 1);
		BlockPos next = waypoint(player);
		Vec3 to = Vec3.atBottomCenterOf(next);
		float yaw = (float)(Mth.atan2(to.z - player.getZ(), to.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(0);
		mc.options.keyUp.setDown(true);
		// with no lava or fire about it runs: every second alight costs a heart
		mc.options.keySprint.setDown(onlyAlight);
		mc.options.keyJump.setDown(next.getY() > player.blockPosition().getY() && player.onGround());
		return true;
	}

	/** A bucket emptied at the feet is waited on (and taken back up) this many ticks at most. */
	private static final int BUCKET_TICKS = 10;
	/** On a cauldron's rim it steps in only below this speed (blocks a tick): a stride then is under the 0.15 the opening leaves. */
	private static final double CAULDRON_STEP = 0.04;
	/** An escape for the fire on it that found no way to put it out after all: not tried again for this long. */
	private static final int DOUSE_HOLD_TICKS = 40;

	/** The way (by the escape's steps) to the nearest spot within {@link #WATER_STEPS} where the fire on it goes out; null if none. */
	private static List<BlockPos> douseRoute(ClientLevel level, LocalPlayer player) {
		List<BlockPos> route = escapeRoute(level, player, WATER_RADIUS, pos -> douseName(level, pos) != null, false);
		return route != null && route.size() > WATER_STEPS ? null : route;
	}

	/**
	 * What puts out the fire on a body with its feet here, or null: water (not with lava or fire over it), rain falling
	 * on it, powder snow, or a cauldron of water beside it to jump into.
	 */
	private static String douseName(ClientLevel level, BlockPos pos) {
		if (level.getFluidState(pos).is(FluidTags.WATER) && !hazard(level, pos.above())) {
			return "in the water";
		}
		if (level.getBlockState(pos).is(Blocks.POWDER_SNOW)) {
			return "in the powder snow";
		}
		if (open(level, pos) && open(level, pos.above()) && (level.isRainingAt(pos) || level.isRainingAt(pos.above()))) {
			return "in the rain";
		}
		if (solidUnder(level, pos) && cauldronBeside(level, pos) != null) {
			return "in a cauldron of water";
		}
		return null;
	}

	/** Feet in a block's column, from its level to a jump above it. */
	private static boolean overColumn(LocalPlayer player, BlockPos pos) {
		BlockPos feet = player.blockPosition();
		return feet.getX() == pos.getX() && feet.getZ() == pos.getZ() && feet.getY() >= pos.getY() && feet.getY() <= pos.getY() + 1;
	}

	/** A cauldron with water in it right beside a spot, at its feet; null if none. */
	private static BlockPos cauldronBeside(ClientLevel level, BlockPos pos) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos side = pos.relative(direction);
			if (level.getBlockState(side).is(Blocks.WATER_CAULDRON) && open(level, side.above())) {
				return side;
			}
		}
		return null;
	}

	/** Water emptied here would stay (it boils away in some places, the Nether). */
	private static boolean waterStays(ClientLevel level, BlockPos pos) {
		return !level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES, pos);
	}

	/**
	 * Alight, a water bucket carried, on the ground with nothing in the feet's cell: the bucket emptied straight down, so
	 * the water is where it stands (it fills the cell the feet are in). False if not.
	 */
	private boolean pourAtFeet(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		BlockPos feet = player.blockPosition();
		int slot = Inventories.find(player, stack -> stack.is(Items.WATER_BUCKET));
		if (slot < 0 || !player.onGround() || player.isInWater() || !level.getBlockState(feet).isAir() || !solidUnder(level, feet) || !waterStays(level, feet)) {
			return false;
		}
		release(mc);
		escapeSafeTicks = 0;
		player.setXRot(90.0F);
		if (!player.getMainHandItem().is(Items.WATER_BUCKET)) {
			// in hand this tick, emptied the next (the server sees the change of hand first)
			Inventories.holdInMainHand(mc, player, slot);
			weaponChosen = false;
			return true;
		}
		mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
		bucketWater = feet;
		bucketTicks = 0;
		fireWater = feet;
		fireDoused = "with water from its bucket at " + at(feet);
		PiAgentClient.LOG.info("pi-agent guardian: emptied its water bucket at its feet ({}) to put out the fire on it", at(feet));
		return true;
	}

	/**
	 * The fire out, the water it emptied still at its feet: taken back up into the bucket, looking straight down at it.
	 * True while it is doing that; false once done (or given up after {@link #BUCKET_TICKS}: then the report says where
	 * the water is).
	 */
	private boolean takeBackWater(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		if (!level.getFluidState(bucketWater).isSourceOfType(net.minecraft.world.level.material.Fluids.WATER)) {
			bucketWater = null;
			fireDoused += " (and took it back up)";
			return false;
		}
		int slot = Inventories.find(player, stack -> stack.is(Items.BUCKET));
		if (slot < 0 || ++bucketTicks > 2 * BUCKET_TICKS || Math.sqrt(player.getEyePosition().distanceToSqr(Vec3.atCenterOf(bucketWater))) > player.blockInteractionRange()) {
			bucketLeft = bucketWater;
			bucketWater = null;
			return false;
		}
		release(mc);
		escapeSafeTicks = 0;
		player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(bucketWater));
		if (!player.getMainHandItem().is(Items.BUCKET)) {
			Inventories.holdInMainHand(mc, player, slot);
			weaponChosen = false;
			return true;
		}
		mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
		return true;
	}

	/** Alight: whether {@link #putOutFire} has a way to do it from here (looked at every few ticks). */
	private boolean douseNear(Minecraft mc, LocalPlayer player) {
		if (clock >= douseCheckAt) {
			douseCheckAt = clock + 5;
			BlockPos feet = player.blockPosition();
			boolean bucket = Inventories.find(player, stack -> stack.is(Items.WATER_BUCKET)) >= 0 && waterStays(mc.level, feet);
			douseNear = bucket || douseRoute(mc.level, player) != null;
		}
		return douseNear;
	}

	/** Lava or fire within {@code radius} blocks across of a spot, from a level below to a level above it. */
	private static boolean hotWithin(ClientLevel level, BlockPos pos, int radius) {
		for (BlockPos at : BlockPos.betweenClosed(pos.offset(-radius, -1, -radius), pos.offset(radius, 1, radius))) {
			BlockState state = level.getBlockState(at);
			if (state.getFluidState().is(FluidTags.LAVA) || state.is(BlockTags.FIRE)) {
				return true;
			}
		}
		return false;
	}

	/** Out of the lava or fire, a spot with none in or beside it is walked to for at most this long. */
	private static final int CLEAR_TICKS = 200;

	/**
	 * Out of the lava or fire on the ground (an escape, not a fight), with lava or fire still in or right beside a cell the
	 * body stands in: on, one careful step at a time and never through lava or fire, to the nearest spot with none in or
	 * beside it. True while it is doing that; false once clear, or when there is no such spot it can get to (then
	 * {@link #heatLeft} says where the heat is, for the report).
	 */
	private boolean moveClear(Minecraft mc, LocalPlayer player) {
		ClientLevel level = mc.level;
		BlockPos heat = heatBeside(level, player);
		heatLeft = null;
		if (heat == null) {
			return false;
		}
		if (!clearFailed && (clearRoute == null || clearTicks % 10 == 0)) {
			clearRoute = escapeRoute(level, player, SAFE_SPOT_RADIUS, pos -> standDry(level, pos) && heatAround(level, pos) == null, false, false);
		}
		if (clearFailed || clearRoute == null || ++clearTicks > CLEAR_TICKS) {
			if (!clearFailed) {
				clearWhy = clearRoute == null ? "no spot clear of lava and fire within " + SAFE_SPOT_RADIUS + " blocks it could walk to without stepping in it"
					: "it did not get to a spot clear of lava and fire within " + CLEAR_TICKS / 20 + " s";
				PiAgentClient.LOG.info("pi-agent guardian: {} beside it; {}", heat.toShortString(), clearWhy);
			}
			clearFailed = true;
			heatLeft = heat;
			return false;
		}
		escapeSafeTicks = 0;
		escapeRoute = clearRoute;
		escapeTarget = clearRoute.get(clearRoute.size() - 1);
		BlockPos next = waypoint(player);
		Vec3 to = Vec3.atBottomCenterOf(next);
		float yaw = (float)(Mth.atan2(to.z - player.getZ(), to.x - player.getX()) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(0);
		int feet = player.blockPosition().getY();
		// sneaking: no step goes off the edge into lava that lies flush with the ground (a step down on the way is let through)
		mc.options.keyShift.setDown(next.getY() >= feet);
		mc.options.keyUp.setDown(to.subtract(player.position()).horizontalDistance() > 0.1);
		mc.options.keySprint.setDown(false);
		mc.options.keyJump.setDown(next.getY() > feet && player.onGround());
		return true;
	}

	/** Lava or fire in a cell the body stands in, or right beside one ({@link #heatAround}); null if none. */
	private static BlockPos heatBeside(ClientLevel level, LocalPlayer player) {
		AABB box = player.getBoundingBox().deflate(0.001);
		int y = Mth.floor(box.minY + 0.01);
		for (BlockPos cell : BlockPos.betweenClosed(BlockPos.containing(box.minX, y, box.minZ), BlockPos.containing(box.maxX, y, box.maxZ))) {
			BlockPos hot = heatAround(level, cell.immutable());
			if (hot != null) {
				return hot;
			}
		}
		return null;
	}

	/** Lava or fire at a spot's feet, head or floor, or in a cell beside it at any of those levels; null if none. */
	private static BlockPos heatAround(ClientLevel level, BlockPos pos) {
		for (int dy = -1; dy <= 1; dy++) {
			BlockPos at = pos.above(dy);
			if (hot(level, at)) {
				return at;
			}
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos side = at.relative(direction);
				if (hot(level, side)) {
					return side;
				}
			}
		}
		return null;
	}

	private static boolean hot(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getFluidState().is(FluidTags.LAVA) || state.is(BlockTags.FIRE);
	}

	/** How the fire on it ended, for the summary of an escape out of lava or fire; null when it was not burning. */
	private String fireNote(LocalPlayer player) {
		if (player == null || !escapeHot) {
			return null;
		}
		String left = bucketLeft == null ? "" : "; the water from its bucket is still at " + at(bucketLeft) + " (it could not take it back up)";
		if (fireWater != null && fireDoused != null && !burning(player)) {
			return "put out the fire on it " + fireDoused + left;
		}
		if (burnWaitFrom >= 0) {
			String waited = "no water within " + WATER_RADIUS + " blocks: stood clear of the heat at " + at(player.blockPosition()) + " for "
				+ Math.max(1, Math.round((ticks - burnWaitFrom) / 20.0)) + " s";
			return (burning(player) ? waited + ", still burning" : waited + " until the fire on it went out") + left;
		}
		return burning(player) ? "still burning" + left : left.isEmpty() ? null : left.substring(2);
	}

	/** Ends an air escape that cannot do better where it is: hands the body back (mid-fight: back to the fight), holding off the next one. */
	private void handBackAir(Minecraft mc, LocalPlayer player, String note, boolean noWay) {
		release(mc);
		if (lidDigging != null) {
			mc.gameMode.stopDestroyBlock();
			lidDigging = null;
		}
		escapeNote = note;
		holdAir(player, noWay);
		PiAgentClient.LOG.info("pi-agent guardian: {}", note);
		if (kind.equals("escape")) {
			finish(mc, player, noWay ? "no way out" : null);
		} else {
			mode = Mode.FIGHT;
		}
	}

	/** The next air escape waits until the air runs lower (with no way out: runs out) or something hurts, for a while. */
	private void holdAir(LocalPlayer player, boolean noWay) {
		airHoldUntil = clock + AIR_HOLD_TICKS;
		airHoldHealth = player.getHealth();
		airHoldNoWay = noWay;
	}

	private String breathBackNote(ClientLevel level, LocalPlayer player) {
		BlockPos head = BlockPos.containing(player.getEyePosition());
		String note = (open(level, head.above()) ? "afloat with its breath back" : "got its breath back with its head in a gap of air under the rock at " + at(head))
			+ ", no dry ground it can swim or walk to within " + 2 * SAFE_SPOT_RADIUS + " blocks";
		return note + nearestDry(player);
	}

	private String noWayNote(ClientLevel level, LocalPlayer player, String why) {
		BlockPos head = BlockPos.containing(player.getEyePosition());
		BlockPos air = nearestAir(level, head, 8);
		escapeWhere = new JsonObject();
		String note = "no way out of the water: " + why;
		if (air != null) {
			escapeWhere.add("nearestAir", block(air));
			note += "; nearest air " + at(air) + " (" + Math.round(Math.sqrt(air.distSqr(head))) + " blocks from its head)";
		} else {
			note += "; no air within 8 blocks";
		}
		return note + nearestDry(player);
	}

	/** "; nearest dry ground ..." for an air escape's note (the escape's target when it has no way there), recorded in {@link #escapeWhere}. */
	private String nearestDry(LocalPlayer player) {
		if (escapeWhere == null) {
			escapeWhere = new JsonObject();
		}
		if (escapeTarget == null) {
			return "";
		}
		escapeWhere.add("nearestDry", block(escapeTarget));
		return "; nearest dry ground to stand on " + at(escapeTarget) + ", " + Math.round(Math.sqrt(escapeTarget.distSqr(player.blockPosition()))) + " blocks away";
	}

	/** The nearest cell of open dry air (nothing solid, no fluid, nothing that burns) within {@code radius} of a cell, or null. */
	private static BlockPos nearestAir(ClientLevel level, BlockPos from, int radius) {
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(from.offset(-radius, -radius, -radius), from.offset(radius, radius, radius))) {
			double distance = pos.distSqr(from);
			if (distance < bestDistance && dry(level, pos)) {
				best = pos.immutable();
				bestDistance = distance;
			}
		}
		return best;
	}

	private static String at(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static JsonObject block(BlockPos pos) {
		JsonObject json = new JsonObject();
		json.addProperty("x", pos.getX());
		json.addProperty("y", pos.getY());
		json.addProperty("z", pos.getZ());
		return json;
	}

	/** The next step of the way out: the route's cell after the one nearest the feet (straight at the spot without a route). */
	private BlockPos waypoint(LocalPlayer player) {
		if (escapeRoute == null || !escapeRoute.get(escapeRoute.size() - 1).equals(escapeTarget)) {
			return escapeTarget;
		}
		return waypoint(player, escapeRoute);
	}

	/** The cell of a route to steer by: the next after the one nearest the feet that is somewhere else across. */
	private static BlockPos waypoint(LocalPlayer player, List<BlockPos> route) {
		BlockPos feet = player.blockPosition();
		int nearest = 0;
		for (int i = 1; i < route.size(); i++) {
			if (route.get(i).distSqr(feet) <= route.get(nearest).distSqr(feet)) {
				nearest = i;
			}
		}
		// steer by the next cell that is somewhere else across: going up or down is the jump key's and gravity's job
		for (int i = nearest + 1; i < route.size(); i++) {
			if (Vec3.atBottomCenterOf(route.get(i)).subtract(player.position()).horizontalDistance() > 0.5) {
				return route.get(i);
			}
		}
		return route.get(route.size() - 1);
	}

	private static final int AIR_ROUTE_NODES = 6_000;
	private static final int AIR_ROUTE_RADIUS = 24;

	/**
	 * The way through the water from the player's head to the nearest air (a cell with no water and nothing solid), cell
	 * by cell, starting where the head is; null if no air is within reach that way.
	 */
	static List<BlockPos> airRoute(ClientLevel level, LocalPlayer player) {
		BlockPos start = BlockPos.containing(player.getEyePosition());
		Map<BlockPos, BlockPos> from = new HashMap<>();
		java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
		from.put(start, start);
		queue.add(start);
		while (!queue.isEmpty() && from.size() < AIR_ROUTE_NODES) {
			BlockPos at = queue.poll();
			// up first: of equally near air, the way up is the one a swimmer takes
			for (Direction direction : new Direction[] {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN}) {
				BlockPos next = at.relative(direction);
				if (from.containsKey(next) || Math.abs(next.getX() - start.getX()) > AIR_ROUTE_RADIUS || Math.abs(next.getY() - start.getY()) > AIR_ROUTE_RADIUS
					|| Math.abs(next.getZ() - start.getZ()) > AIR_ROUTE_RADIUS) {
					continue;
				}
				BlockState state = level.getBlockState(next);
				if (!state.getCollisionShape(level, next).isEmpty() || hazard(level, next)) {
					continue;
				}
				from.put(next, at);
				if (state.getFluidState().isEmpty()) {
					List<BlockPos> route = new ArrayList<>();
					for (BlockPos step = next; !step.equals(start); step = from.get(step)) {
						route.add(0, step);
					}
					route.add(0, start);
					return route;
				}
				if (state.getFluidState().is(FluidTags.WATER)) {
					queue.add(next);
				}
			}
		}
		return null;
	}

	/** Ticks a lid takes to dig standing under water, with the best tool carried, past which it is not a quick way up. */
	private static final int LID_QUICK_TICKS = 200;

	/**
	 * The first solid block above the water over the player's head, if it can be broken (not protected, not bedrock) and,
	 * with {@code quickOnly}, dug within {@link #LID_QUICK_TICKS} standing under water with the best tool carried.
	 */
	private static BlockPos lidAbove(ClientLevel level, LocalPlayer player, boolean quickOnly) {
		BlockPos at = BlockPos.containing(player.getEyePosition());
		for (int up = 0; up <= 6; up++, at = at.above()) {
			BlockState state = level.getBlockState(at);
			if (!state.getFluidState().isEmpty() && state.getCollisionShape(level, at).isEmpty()) {
				continue;
			}
			if (state.getCollisionShape(level, at).isEmpty() || state.getDestroySpeed(level, at) < 0 || Areas.protecting(at) != null || hazard(level, at)) {
				return null;
			}
			if (quickOnly && state.getDestroySpeed(level, at) > 0) {
				int slot = Inventories.bestTool(player, state);
				ItemStack tool = slot >= 0 ? player.getInventory().getItem(slot) : player.getMainHandItem();
				boolean drops = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
				double perTick = (tool.isEmpty() ? 1.0 : tool.getDestroySpeed(state)) / state.getDestroySpeed(level, at) / (drops ? 30 : 100)
					* player.getAttributeValue(Attributes.SUBMERGED_MINING_SPEED);
				if (perTick * LID_QUICK_TICKS < 1) {
					return null;
				}
			}
			return at.immutable();
		}
		return null;
	}

	/** How much worse than an ordinary step a step through lava or fire counts when looking for the way out. */
	private static final int HAZARD_STEP_COST = 12;
	private static final int ESCAPE_ROUTE_NODES = 12_000;

	/**
	 * The way out of lava, fire or water to the nearest spot it can stand on dry (solid ground under it, nothing hurting
	 * at feet or head) that a swimmer or walker can actually get to: step by step through open cells, a block up only out
	 * of the top of a pool or by a jump from the ground (a shore higher than that cannot be climbed out onto), any way
	 * down. Steps through lava or fire cost more, so the way round them wins when there is one. Feet positions, from where
	 * it is to the spot (just where it is, when that is such a spot); null if no such spot is within {@code radius}.
	 */
	static List<BlockPos> escapeRoute(ClientLevel level, LocalPlayer player, int radius) {
		return escapeRoute(level, player, radius, pos -> standDry(level, pos), true);
	}

	/**
	 * The way, by the same steps, to the nearest cell that is a {@code goal}; with {@code awayFromEdge}, one right beside
	 * lava or fire only when there is none a little further.
	 */
	static List<BlockPos> escapeRoute(ClientLevel level, LocalPlayer player, int radius, java.util.function.Predicate<BlockPos> goal, boolean awayFromEdge) {
		return escapeRoute(level, player, radius, goal, awayFromEdge, true);
	}

	/** The same, with {@code throughHazards} false never stepping into lava or fire (or any other hazard). */
	static List<BlockPos> escapeRoute(ClientLevel level, LocalPlayer player, int radius, java.util.function.Predicate<BlockPos> goal, boolean awayFromEdge,
		boolean throughHazards) {
		BlockPos start = player.blockPosition();
		Map<BlockPos, BlockPos> from = new HashMap<>();
		Map<BlockPos, Integer> cost = new HashMap<>();
		java.util.PriorityQueue<Object[]> queue = new java.util.PriorityQueue<>((a, b) -> Integer.compare((Integer)a[1], (Integer)b[1]));
		from.put(start, start);
		cost.put(start, 0);
		queue.add(new Object[] {start, 0});
		List<BlockPos> edge = null;
		int edgeCost = 0;
		while (!queue.isEmpty() && cost.size() < ESCAPE_ROUTE_NODES) {
			Object[] entry = queue.poll();
			BlockPos at = (BlockPos)entry[0];
			int spent = (Integer)entry[1];
			if (spent > cost.get(at)) {
				continue;
			}
			if (edge != null && spent > edgeCost + 3) {
				break;
			}
			if (goal.test(at)) {
				List<BlockPos> route = new ArrayList<>();
				for (BlockPos step = at; !step.equals(start); step = from.get(step)) {
					route.add(0, step);
				}
				route.add(0, start);
				if (!awayFromEdge || !nextToHazard(level, at)) {
					return route;
				}
				// right at the edge of the lava a knock puts it back in: a spot a step or two further is better, if there is one
				if (edge == null) {
					edge = route;
					edgeCost = spent;
				}
			}
			boolean fluid = !level.getBlockState(at).getFluidState().isEmpty();
			boolean topOfFluid = fluid && level.getBlockState(at.above()).getFluidState().isEmpty();
			boolean grounded = !fluid && solidUnder(level, at);
			List<BlockPos> next = new ArrayList<>();
			// nobody walks on air: sideways only swimming, on the ground, or (knocked out over the lava) steering where it is
			boolean sideways = fluid || grounded || at.equals(start);
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos side = at.relative(direction);
				if (!sideways) {
					break;
				}
				if (open(level, side) && open(level, side.above())) {
					next.add(side);
				} else if ((topOfFluid || grounded) && open(level, at.above(2)) && open(level, side.above()) && open(level, side.above(2))) {
					// out of the top of the pool, or a jump: onto a block one up
					next.add(side.above());
				}
			}
			if (fluid && open(level, at.above()) && open(level, at.above(2))) {
				next.add(at.above());
			}
			if (open(level, at.below())) {
				next.add(at.below());
			}
			for (BlockPos step : next) {
				if (Math.abs(step.getX() - start.getX()) > radius || Math.abs(step.getZ() - start.getZ()) > radius || Math.abs(step.getY() - start.getY()) > 6) {
					continue;
				}
				boolean hazardous = hazard(level, step) || hazard(level, step.above());
				if (hazardous && !throughHazards) {
					continue;
				}
				// a drop on dry land costs more than a level step: the way that keeps its height wins
				int price = spent + 1 + (hazardous ? HAZARD_STEP_COST : 0) + (step.getY() < at.getY() && !fluid ? 2 : 0);
				Integer known = cost.get(step);
				if (known == null || price < known) {
					cost.put(step.immutable(), price);
					from.put(step.immutable(), at);
					queue.add(new Object[] {step.immutable(), price});
				}
			}
		}
		return edge;
	}

	/** Lava or fire right beside the spot, at its feet or the level below. */
	private static boolean nextToHazard(ClientLevel level, BlockPos pos) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos side = pos.relative(direction);
			if (hazard(level, side) || hazard(level, side.below())) {
				return true;
			}
		}
		return false;
	}

	/** Nothing solid in the way (fluids, fire and the like are open). */
	private static boolean open(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	private static boolean solidUnder(ClientLevel level, BlockPos pos) {
		BlockState below = level.getBlockState(pos.below());
		return !below.getCollisionShape(level, pos.below()).isEmpty() && below.getFluidState().isEmpty() && !below.is(Blocks.MAGMA_BLOCK);
	}

	/** Dry air for feet and head, on solid ground that does not burn. */
	private static boolean standDry(ClientLevel level, BlockPos pos) {
		return dry(level, pos) && dry(level, pos.above()) && solidUnder(level, pos);
	}

	/** The nearest spot within reach of a swim with solid ground under it and dry air for feet and head; null if none. */
	private static BlockPos drySpot(ClientLevel level, LocalPlayer player, int radius) {
		BlockPos feet = player.blockPosition();
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				for (int dy = -2; dy <= 4; dy++) {
					BlockPos pos = feet.offset(dx, dy, dz);
					double distance = pos.distSqr(feet);
					if (distance >= bestDistance || !dry(level, pos) || !dry(level, pos.above())) {
						continue;
					}
					BlockState below = level.getBlockState(pos.below());
					if (below.getCollisionShape(level, pos.below()).isEmpty() || !below.getFluidState().isEmpty() || below.is(Blocks.MAGMA_BLOCK)) {
						continue;
					}
					best = pos;
					bestDistance = distance;
				}
			}
		}
		return best;
	}

	private static boolean dry(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getCollisionShape(level, pos).isEmpty() && state.getFluidState().isEmpty() && !hazard(level, pos);
	}

	/** Wears the best armor carried in each slot (by armor points), as a player would between jobs. */
	private void wearBestArmor(Minecraft mc, LocalPlayer player) {
		if (runner.currentType() != null || player.containerMenu != player.inventoryMenu) {
			return;
		}
		for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
			double worn = armorValue(player.getItemBySlot(slot), slot);
			int best = -1;
			double bestValue = worn;
			for (int i = 0; i < Inventories.MAIN_SIZE; i++) {
				ItemStack stack = player.getInventory().getItem(i);
				if (!stack.isEmpty() && Inventories.fits(stack, slot)) {
					double value = armorValue(stack, slot);
					if (value > bestValue) {
						best = i;
						bestValue = value;
					}
				}
			}
			if (best >= 0) {
				PiAgentClient.LOG.info("pi-agent guardian: wearing {} ({})", Inventories.id(player.getInventory().getItem(best).getItem()), slot.getName());
				Inventories.equipInto(mc, player, best, slot);
				// one piece per check: the server confirms each click before the next
				return;
			}
		}
	}

	/** Armor points (plus half the toughness) an item gives in a slot. */
	static double armorValue(ItemStack stack, EquipmentSlot slot) {
		if (stack.isEmpty()) {
			return 0;
		}
		double value = 0;
		for (ItemAttributeModifiers.Entry entry : stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY).modifiers()) {
			if (!entry.slot().test(slot)) {
				continue;
			}
			if (entry.attribute().value() == Attributes.ARMOR.value()) {
				value += entry.modifier().amount();
			} else if (entry.attribute().value() == Attributes.ARMOR_TOUGHNESS.value()) {
				value += entry.modifier().amount() / 2;
			}
		}
		return value;
	}

	/** Direction (flat) to a drop of {@link #LEDGE_DROP}+ blocks, or lava or fire, within a block of the player, or null. */
	private static Vec3 ledgeNear(ClientLevel level, LocalPlayer player) {
		for (int i = 0; i < 8; i++) {
			double angle = i * Math.PI / 4;
			Vec3 direction = new Vec3(Math.cos(angle), 0, Math.sin(angle));
			Vec3 at = player.position().add(direction.scale(1.0));
			BlockPos feet = BlockPos.containing(at.x, player.getY() - 0.5, at.z);
			boolean drop = true;
			for (int dy = 0; dy < LEDGE_DROP && drop; dy++) {
				BlockPos pos = feet.below(dy);
				drop = level.getBlockState(pos).getCollisionShape(level, pos).isEmpty() && level.getBlockState(pos).getFluidState().isEmpty();
			}
			// lava (or fire) a step away is as bad an edge: a hit's knock puts it in
			if (drop || hazard(level, feet) || hazard(level, feet.above())) {
				return direction;
			}
		}
		return null;
	}

	/** Steps (keys relative to where the player faces) away from a ledge direction. */
	private static void moveAwayFrom(Minecraft mc, LocalPlayer player, Vec3 ledge) {
		Vec3 away = ledge.scale(-1);
		Vec3 forward = Vec3.directionFromRotation(0, player.getYRot());
		Vec3 right = new Vec3(-forward.z, 0, forward.x);
		double ahead = away.dot(forward);
		double side = away.dot(right);
		if (Math.abs(ahead) >= Math.abs(side)) {
			(ahead > 0 ? mc.options.keyUp : mc.options.keyDown).setDown(true);
		} else {
			(side > 0 ? mc.options.keyRight : mc.options.keyLeft).setDown(true);
		}
	}

	// ---- ending -----------------------------------------------------------------------------------------------------

	private void finish(Minecraft mc, LocalPlayer player, String forced) {
		release(mc);
		if (lidDigging != null && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		lidDigging = null;
		stopDescendDig(mc);
		stopDig(mc);
		if (player != null) {
			lowerShield(mc, player);
			stopDrawing(mc, player);
		}
		escapeRoute = null;
		stopNav();
		if (eat != null) {
			eat.stop(mc);
			eat = null;
		}
		trackKills();
		JsonObject json = new JsonObject();
		json.addProperty("kind", kind);
		// The target may only become apparent after engagement. Keep the original reason too.
		List<String> others = defended.values().stream().map(Guardian::describeThreat).distinct()
			.filter(text -> !text.equals(reason)).limit(3).toList();
		json.addProperty("reason", others.isEmpty() ? reason : reason + "; also saw " + String.join(", ", others));
		defended.clear();
		List<Threat> remaining = player == null || mc.level == null ? List.of() : scan(mc.level, player);
		List<Threat> chasing = new ArrayList<>();
		for (Threat threat : remaining) {
			if (!threat.unreachable() && (threat.mob().isAggressive() || threat.creeper())) {
				chasing.add(threat);
			}
		}
		boolean elevated = pillarDone && player != null && player.getY() >= pillarBase.getY() + 1.5;
		// still shut in its hole (the time ran out with them still about): sheltered there, not given up
		boolean inHole = dugIn && !climbedOut && player != null && mc.level != null && sealedIn(mc.level, player);
		String outcome;
		if (forced != null && !(inHole && forced.equals("gave up"))) {
			outcome = forced.equals("died") ? "died" : forced.equals("gave up") ? "gave_up" : forced.equals("no way out") ? "no_way_out" : "stopped";
		} else if (kind.equals("eat")) {
			outcome = "ate";
		} else if (kind.equals("escape") && killed.isEmpty()) {
			outcome = heatLeft != null ? "not_clear" : "safe";
		} else if (elevated || inHole) {
			outcome = "sheltered";
		} else if (fled) {
			outcome = "escaped";
		} else if (!killed.isEmpty()) {
			outcome = "won";
		} else if (!tookCoverFrom.isEmpty()) {
			outcome = "took_cover";
		} else if (!leftAlone.isEmpty()) {
			outcome = "left_alone";
		} else {
			outcome = "clear";
		}
		// shooters that were at it and are still about, out of its sight: the fight is not over, whatever went before
		List<Threat> hiddenShooters = new ArrayList<>();
		if (player != null) {
			for (Threat threat : remaining) {
				Shooter seen = shooters.get(threat.mob().getId());
				boolean wasShooting = attackers.contains(threat.mob().getId()) || seen != null && clock - seen.seenAt() <= SHOOTER_REPORT_TICKS;
				if (threat.ranged() && wasShooting && !player.hasLineOfSight(threat.mob())) {
					hiddenShooters.add(threat);
				}
			}
		}
		if (outcome.equals("clear") && !hiddenShooters.isEmpty()) {
			outcome = "lost_sight";
		}
		json.addProperty("outcome", outcome);
		JsonObject kills = new JsonObject();
		killed.forEach(kills::addProperty);
		json.add("killed", kills);
		if (!shots.isEmpty()) {
			JsonObject shot = new JsonObject();
			shots.forEach(shot::addProperty);
			json.add("shots", shot);
		}
		if (!tookCoverFrom.isEmpty()) {
			JsonArray cover = new JsonArray();
			tookCoverFrom.forEach(cover::add);
			json.add("tookCoverFrom", cover);
		}
		if (!hazardsMidFight.isEmpty()) {
			JsonObject hazards = new JsonObject();
			hazardsMidFight.forEach(hazards::addProperty);
			json.add("hazardsMidFight", hazards);
		}
		if (kind.equals("escape")) {
			json.addProperty("hazard", !escapeHot ? "water" : reason.contains("harmful cloud") ? "cloud" : reason.contains("fire") ? "fire" : "lava");
		}
		if (!leftAlone.isEmpty()) {
			JsonArray left = new JsonArray();
			leftAlone.forEach(left::add);
			json.add("leftAlone", left);
		}
		if (heatLeft != null) {
			json.add("heatBeside", block(heatLeft));
		}
		json.add("nearby", threatsJson(remaining));
		if (!hiddenShooters.isEmpty()) {
			json.add("shootersOutOfSight", threatsJson(hiddenShooters));
		}
		if (escapeWhere != null) {
			escapeWhere.entrySet().forEach(entry -> json.add(entry.getKey(), entry.getValue()));
		}
		if (ate != null) {
			json.addProperty("ate", ate);
		}
		if (!ateMidFight.isEmpty()) {
			JsonObject eaten = new JsonObject();
			ateMidFight.forEach(eaten::addProperty);
			json.add("ateWhileGettingAway", eaten);
		}
		if (player != null) {
			json.addProperty("health", player.getHealth());
			json.addProperty("healthBefore", startHealth);
			json.addProperty("food", player.getFoodData().getFoodLevel());
			json.add("position", ActionRunner.vec(player.position()));
			json.addProperty("onFire", burning(player));
		}
		json.addProperty("seconds", Math.round((System.nanoTime() - startedNanos) / 1e8) / 10.0);
		if (gotAwayBecause != null) {
			json.addProperty("gotAwayBecause", gotAwayBecause);
		}
		json.addProperty("summary", summary(outcome, player, remaining, hiddenShooters, elevated) + (gotAwayBecause == null ? "" : " (got away: " + gotAwayBecause + ")"));
		lastEnded = json;
		events.add("guardian_ended", json);
		PiAgentClient.LOG.info("pi-agent guardian: {}", json.get("summary").getAsString());
		mode = Mode.IDLE;
		target = null;
		hit.clear();
		// only a meal, nothing else came up while it ate: the action it paused carries on
		boolean plainMeal = outcome.equals("ate") && hazardsMidFight.isEmpty();
		String why = "stopped to eat: " + reason + (kind.equals("fight") ? ", then had to defend itself" : kind.equals("eat") && !hazardsMidFight.isEmpty() ? ", then had to get to safety" : "");
		runner.guardianFinished(mc, outcome.equals("won") || outcome.equals("clear") || outcome.equals("ate") || outcome.equals("safe"), plainMeal ? json : null, why);
	}

	private String summary(String outcome, LocalPlayer player, List<Threat> remaining, List<Threat> hiddenShooters, boolean elevated) {
		List<String> parts = new ArrayList<>();
		String hidden = hiddenShooters.isEmpty() || outcome.equals("died") ? null
			: counted(hiddenShooters) + " shooting at it, " + distances(hiddenShooters) + " blocks away (shooters can hit it again wherever they see it)";
		switch (outcome) {
			case "died" -> parts.add("died fighting");
			case "lost_sight" -> parts.add("not over: lost sight of " + hidden);
			case "gave_up" -> parts.add("stopped defending after 90 s without an end to the fight");
			case "ate" -> parts.add("ate because it was hungry");
			case "safe", "not_clear" -> parts.add(escapeNote != null ? escapeNote
				: reason.contains("harmful cloud") ? "had to get out of " + reason.substring("in ".length()) + (player != null ? ", stood clear at " + at(player.blockPosition()) : "")
				: reason.contains("knocked") ? "kept out of the lava it was knocked over" : reason.contains("lava") ? "got out of the lava"
				: reason.equals("on fire") ? "caught fire" : reason.contains("fire") ? "got out of the fire" : "got out of the water for air");
			case "no_way_out" -> parts.add(escapeNote);
			case "sheltered" -> parts.add(shelterNote(player, remaining));
			case "escaped" -> parts.add("ran away");
			case "stopped" -> parts.add("stopped");
			default -> {
			}
		}
		String fire = outcome.equals("died") ? null : fireNote(player);
		if (fire != null) {
			parts.add(fire);
		}
		if (heatLeft != null && !outcome.equals("died")) {
			BlockState hot = player == null ? null : player.level().getBlockState(heatLeft);
			String what = hot != null && hot.is(BlockTags.FIRE) ? "fire" : "lava";
			parts.add(what + " still in or beside where it stands, at " + at(heatLeft) + ": " + clearWhy);
		}
		for (JsonObject left : leftAlone) {
			JsonObject pos = left.getAsJsonObject("position");
			int below = left.get("below").getAsInt();
			parts.add("left alone " + aMob(left.get("name").getAsString()) + (left.get("why").getAsString().equals("could not get at") ? " it could not get at"
				: " " + left.get("why").getAsString()) + ", at " + pos.get("x").getAsInt() + " " + pos.get("y").getAsInt() + " " + pos.get("z").getAsInt()
				+ ", " + Math.round(left.get("distance").getAsDouble()) + " blocks away" + (below >= 2 ? ", " + below + " below it" : below <= -2 ? ", " + -below + " above it" : "")
				+ " (taken up again if it comes " + GIVEN_UP_NEARER + " blocks nearer or hurts it)");
		}
		if (!hazardsMidFight.isEmpty()) {
			List<String> got = new ArrayList<>();
			hazardsMidFight.forEach((what, count) -> {
				if (!what.equals(ON_FIRE)) {
					got.add(what + (count > 1 ? " " + count + " times" : ""));
				}
			});
			if (!got.isEmpty()) {
				parts.add("had to get out of " + String.join(" and ", got) + " mid-fight");
			}
			int alight = hazardsMidFight.getOrDefault(ON_FIRE, 0);
			if (alight > 0) {
				parts.add("caught fire mid-fight" + (alight > 1 ? " " + alight + " times" : "") + " and went to put it out");
			}
		}
		parts.addAll(knockedOff);
		if (escapeNote != null && !outcome.equals("safe") && !outcome.equals("no_way_out")) {
			parts.add(escapeNote);
		}
		if (!tookCoverFrom.isEmpty()) {
			String from = String.join(" and ", tookCoverFrom.stream().map(Guardian::aMob).toList());
			parts.add(coverFailed ? "ran for cover from " + from + " it could not reach, found none within " + COVER_TICKS / 20 + " s and handed back"
				: "took cover from " + from + " it could not reach");
		}
		if (walled > 0) {
			parts.add("walled itself in from the shots, " + walled + " block" + (walled > 1 ? "s" : "") + " (litter, for the clean-up)");
		}
		if (heldAt != null) {
			parts.add("held a spot at " + at(heldAt) + " they could only come at it from one side of"
				+ (gatesClosed > 0 ? ", and closed the way in with " + gatesClosed + " block" + (gatesClosed > 1 ? "s" : "") + " (litter, for the clean-up)" : ""));
		}
		if (!shots.isEmpty()) {
			List<String> shot = new ArrayList<>();
			shots.forEach((name, count) -> shot.add(count + " arrow" + (count > 1 ? "s" : "") + " at " + aMob(name)));
			parts.add("shot " + String.join(", ", shot));
		}
		if (!killed.isEmpty()) {
			List<String> kills = new ArrayList<>();
			killed.forEach((name, count) -> kills.add(count + " " + name.replace("minecraft:", "") + (count > 1 ? "s" : "")));
			parts.add("killed " + String.join(", ", kills));
		} else if (outcome.equals("clear")) {
			parts.add("the threat went away");
		}
		if (hidden != null && !outcome.equals("lost_sight")) {
			parts.add("still about, out of its sight: " + hidden);
		}
		if (lootFound) {
			parts.add("picked up the drops");
		}
		if (descended && !pillarDone) {
			parts.add("came back down and took the pillar away");
		}
		if (dugIn && climbedOut) {
			parts.add("dug in at " + at(digBase.below(2)) + " (two blocks down, a block overhead), came back up and filled the hole in");
		}
		if (ate != null && !ate.equals("nothing") && !ate.equals("interrupted")) {
			parts.add("ate " + ate.replace("minecraft:", "") + (meals > 1 ? " (" + meals + " items in all)" : ""));
		}
		if (!ateMidFight.isEmpty()) {
			List<String> eaten = new ArrayList<>();
			ateMidFight.forEach((item, count) -> eaten.add(count + " " + item.replace("minecraft:", "")));
			parts.add("ate " + String.join(", ", eaten) + " while getting away");
		}
		if (player != null) {
			parts.add(String.format(Locale.ROOT, "health %.0f/20, food %d/20", player.getHealth(), player.getFoodData().getFoodLevel()));
		}
		if (!remaining.isEmpty() && !outcome.equals("ate")) {
			Map<String, Integer> counts = new LinkedHashMap<>();
			double furthest = 0;
			for (Threat threat : remaining) {
				counts.merge(name(threat.mob()).replace("minecraft:", ""), 1, Integer::sum);
				furthest = Math.max(furthest, threat.distance());
			}
			List<String> near = new ArrayList<>();
			counts.forEach((name, count) -> near.add(count + " " + name + (count > 1 ? "s" : "")));
			// mobs that hurt it are tracked further out than the usual scan
			parts.add(String.join(", ", near) + (elevated ? " below" : " still within " + (int)(furthest > SCAN_RADIUS ? ATTACKER_RADIUS : SCAN_RADIUS) + " blocks"));
		}
		return String.join("; ", parts);
	}

	/**
	 * The pillar, and as facts whether anything can still strike it there: mobs near whose blows reach its feet, or the
	 * ground right beside the pillar standing a block or more above where the pillar stands (a mob as tall as an enderman,
	 * 2.9 blocks, standing there reaches a player 3 blocks up).
	 */
	private String shelterNote(LocalPlayer player, List<Threat> remaining) {
		if (!pillarDone && dugIn && digBase != null) {
			return "dug in at " + at(digBase.below(2)) + ", two blocks down with a block overhead (" + at(digBase) + "): no blow gets at it there"
				+ "; to come out, break that block and fill the hole in under its feet";
		}
		String at = "pillared " + pillarHeight + " blocks up" + " at " + pillarBase.getX() + " " + (pillarBase.getY() + pillarHeight) + " " + pillarBase.getZ();
		long reaching = remaining.stream().filter(threat -> !threat.ranged() && !threat.creeper() && !threat.unreachable()).count();
		if (reaching > 0) {
			return at + "; " + reaching + " of the mobs near can still strike it there";
		}
		if (player != null && higherBeside(player.level(), pillarBase, pillarHeight)) {
			return at + "; the ground right beside it is a block or more higher in places, and a mob standing there can strike it";
		}
		return at + ", out of reach of blows from the ground around it";
	}

	/** Whether a column right beside the pillar has ground to stand on a block or more above the pillar's base. */
	private static boolean higherBeside(net.minecraft.world.level.Level level, BlockPos base, int height) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			for (BlockPos side : new BlockPos[] {base.relative(direction), base.relative(direction).relative(direction.getClockWise())}) {
				for (int dy = height + 1; dy >= 1; dy--) {
					BlockPos under = side.above(dy - 1);
					BlockPos feet = side.above(dy);
					if (!level.getBlockState(under).getCollisionShape(level, under).isEmpty() && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** "3 skeletons", "1 skeleton and 2 strays" for a list of threats. */
	private static String counted(List<Threat> threats) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (Threat threat : threats) {
			counts.merge(name(threat.mob()).replace("minecraft:", "").replace('_', ' '), 1, Integer::sum);
		}
		List<String> each = new ArrayList<>();
		counts.forEach((name, count) -> each.add(count + " " + name + (count > 1 ? "s" : "")));
		return String.join(" and ", each);
	}

	/** "12" or "12-20": how far away the nearest and furthest of them are, in whole blocks. */
	private static String distances(List<Threat> threats) {
		long min = Long.MAX_VALUE;
		long max = 0;
		for (Threat threat : threats) {
			min = Math.min(min, Math.round(threat.distance()));
			max = Math.max(max, Math.round(threat.distance()));
		}
		return min == max ? String.valueOf(min) : min + "-" + max;
	}

	private JsonArray threatsJson(List<Threat> threats) {
		JsonArray array = new JsonArray();
		for (Threat threat : threats) {
			JsonObject json = new JsonObject();
			json.addProperty("name", name(threat.mob()));
			json.addProperty("distance", Math.round(threat.distance() * 10) / 10.0);
			array.add(json);
		}
		return array;
	}

	private static String describeThreat(Threat threat) {
		String name = name(threat.mob()).replace("minecraft:", "");
		if (threat.hurtUs()) {
			return "hurt by a " + name;
		}
		if (threat.defending() != null) {
			return String.format(Locale.ROOT, "%s going for %s", name, threat.defending());
		}
		if (threat.creeper()) {
			return String.format(Locale.ROOT, "creeper %.0f blocks away", threat.distance());
		}
		if (threat.ranged() && !threat.mob().isAggressive()) {
			return String.format(Locale.ROOT, "%s shooting at it %.0f blocks away", name, threat.distance());
		}
		return String.format(Locale.ROOT, "%s %s %.0f blocks away", name, threat.mob().isAggressive() ? "coming at it" : "right next to it", threat.distance());
	}

	/** "a skeleton", "an enderman" for a mob id. */
	private static String aMob(String id) {
		String name = id.replace("minecraft:", "").replace('_', ' ');
		return ("aeiou".indexOf(name.charAt(0)) >= 0 ? "an " : "a ") + name;
	}

	private static String name(Entity entity) {
		return EntityType.getKey(entity.getType()).toString();
	}

	// ---- body -------------------------------------------------------------------------------------------------------

	private void stopNav() {
		if (fleeNav && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		fleeNav = false;
	}

	/** Releases every key the guardian may press. */
	private static void release(Minecraft mc) {
		mc.options.keyShift.setDown(false);
		mc.options.keyUp.setDown(false);
		mc.options.keyDown.setDown(false);
		mc.options.keyLeft.setDown(false);
		mc.options.keyRight.setDown(false);
		mc.options.keyJump.setDown(false);
		mc.options.keySprint.setDown(false);
	}

	/**
	 * Whether stepping a block or two in {@code direction} is safe: no lava, fire or the like, and ground no more than
	 * three blocks down (a wall is fine: the step just does not happen).
	 */
	static boolean safeToward(ClientLevel level, LocalPlayer player, Vec3 direction) {
		return safeToward(level, player, direction, 3);
	}

	/** {@link #safeToward(ClientLevel, LocalPlayer, Vec3)}, finding ground up to {@code depth} blocks under the feet (4: a 3-block drop, which does not hurt). */
	static boolean safeToward(ClientLevel level, LocalPlayer player, Vec3 direction, int depth) {
		Vec3 flat = direction.multiply(1, 0, 1);
		if (flat.lengthSqr() < 1.0e-6) {
			return true;
		}
		flat = flat.normalize();
		for (double step : new double[] {0.7, 1.5}) {
			Vec3 at = player.position().add(flat.scale(step));
			BlockPos feet = BlockPos.containing(at.x, player.getY() + 0.01, at.z);
			if (hazard(level, feet) || hazard(level, feet.above())) {
				return false;
			}
			boolean ground = false;
			for (int dy = 0; dy <= depth && !ground; dy++) {
				BlockPos pos = feet.below(dy);
				if (hazard(level, pos)) {
					return false;
				}
				BlockState state = level.getBlockState(pos);
				ground = !state.getCollisionShape(level, pos).isEmpty() || !state.getFluidState().isEmpty();
			}
			if (!ground) {
				return false;
			}
		}
		return true;
	}

	private static boolean hazard(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getFluidState().is(FluidTags.LAVA) || HAZARDS.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()) || Clouds.inCell(level, pos);
	}

	/**
	 * Standing where no step takes it off: every way round that is open is a drop deeper than a harmless one (3 blocks) or a
	 * hazard (the top of a pillar higher than that, a spire); a side walled off is no way, but shut in on every side it is
	 * not up anywhere. Running gets nowhere from there, and nothing out of arm's length can be closed in on.
	 */
	static boolean noWayOff(ClientLevel level, LocalPlayer player) {
		if (!player.onGround() || player.isInWater() || player.isInLava()) {
			return false;
		}
		BlockPos at = standingIn(player);
		boolean open = false;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				BlockPos feet = at.offset(dx, 0, dz);
				if (dx == 0 && dz == 0 || !passable(level, feet) || !passable(level, feet.above()) || hazard(level, feet) || hazard(level, feet.above())) {
					// a wall (or a hazard) is no step off
					continue;
				}
				open = true;
				for (int dy = 1; dy <= 4; dy++) {
					BlockPos pos = feet.below(dy);
					if (hazard(level, pos)) {
						break;
					}
					BlockState state = level.getBlockState(pos);
					if (!state.getCollisionShape(level, pos).isEmpty() || !state.getFluidState().isEmpty()) {
						return false;
					}
				}
			}
		}
		// shut in on every side (a shaft, a hole it dug in): nothing to step off, but not up anywhere either
		return open;
	}

	/** The cell its feet are in, as the block it stands on has it (at the edge of a pillar's top, the top's). */
	static BlockPos standingIn(LocalPlayer player) {
		return player.onGround() ? player.getOnPos().above() : player.blockPosition();
	}

	private static boolean passable(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}
}
