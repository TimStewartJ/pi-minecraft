package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * collect_block for blocks that are mined (not trees or crops): one block at a time, the handiest one first (near, and
 * open to the sky or a cave rather than buried: stone in a cliff before stone under the grass), outside protected areas
 * (and inside the mine area, if one is given), digging a way to it (down to one two or more below by a stair round its
 * column, which it can walk back up, never a shaft straight down), breaking it and picking up what it dropped. A block
 * it cannot get to without breaking into a protected area is passed over, and so is one it could only break by taking
 * the ground from under its own feet over a drop (it first tries a spot beside it, digging a way there when there is none
 * on foot: a step down beside a ledge whose every way down is a longer drop). When the way to a block fails, it
 * first walks to any other spot within reach of it to break it from (the floor below, a rim across); on its feet only,
 * so a jump or fall passing through reach does not start a break it would be carried out of reach of, and moved out of
 * reach while breaking it gets within reach again. It does not climb or bridge. Whatever a broken block drops (flint as
 * well as gravel) is picked up, breaking a way to it when it fell where no walkable path goes (working to a plan, the
 * plan's worker picks the drops up afterwards instead: {@link #workingToPlan}). The result says what else it broke on
 * the way.
 */
final class AreaMineTask implements Task {
	private enum Phase { PICK, GO, DIG, SWEEP }

	private static final int GO_LIMIT_TICKS = 600;
	private static final int DIG_LIMIT_TICKS = 300;
	/** The most spent picking up one block's drops (walking, or digging a way to them). */
	private static final int SWEEP_TICKS = 200;
	private static final int DROP_APPEAR_TICKS = 8;
	/** Refused breaks while heading for one block before it counts as walled off by a protected area. */
	private static final int REFUSALS_BEFORE_SKIP = 20;
	private static final int CANDIDATES = 256;
	private static final double WALK_RANGE = 3;
	/** Extra blocks of distance a block counts for by how buried it is: open to the sky, to a cave, buried. */
	private static final int[] BURIED_COST = {24, 8, 0};

	private final ActionRunner runner;
	private final AgentAction.CollectBlock action;
	private final List<Block> blocks;
	private final List<Areas.Area> scope;
	private final Set<Identifier> drops;
	private final IntSupplier collected;
	private final Identifier item;
	private final Set<BlockPos> skipped = new HashSet<>();
	private Phase phase = Phase.PICK;
	private BlockPos target;
	private int phaseTicks;
	private int refusalsAtStart;
	private boolean digStarted;
	private boolean navStarted;
	/** Walking up to an open block (no digging); when there is no way on foot, it digs its way instead. */
	private boolean walking;
	/** Standing on the block over a drop, it walks (once per block) to a spot beside it to break it from, digging a way when there is none on foot. */
	private boolean footingTried;
	private boolean footingDug;
	private List<BlockPos> footingSpots = List.of();
	private boolean footingNav;
	private int walledOff;
	private final int firstEdit = WorldEdits.mark();

	AreaMineTask(ActionRunner runner, AgentAction.CollectBlock action, List<Block> blocks, List<Areas.Area> scope, Identifier item, Set<Identifier> drops,
		IntSupplier collected) {
		this.item = item;
		this.runner = runner;
		this.pocket = new Pocket(runner);
		this.action = action;
		this.blocks = blocks;
		this.scope = scope;
		this.drops = drops;
		this.collected = collected;
	}

	/** Ticks spent in each phase, and breaking, for the log when it ends (where the time of a plan's digging goes). */
	private final int[] ticksIn = new int[Phase.values().length];
	private int breakingTicks;
	private boolean timesLogged;

	private void logTimes(String how) {
		if (timesLogged) {
			return;
		}
		timesLogged = true;
		PiAgentClient.LOG.info("pi-agent collect {} after ticks: pick {}, go {}, dig {} (breaking {}), sweep {}; broke {}, skipped {}", how, ticksIn[0], ticksIn[1], ticksIn[2],
			breakingTicks, ticksIn[3], broken, skipped.size());
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		ticksIn[phase.ordinal()]++;
		int have = collected.getAsInt();
		if (have >= action.count() && phase != Phase.DIG && phase != Phase.SWEEP) {
			return finish(have, null);
		}
		switch (phase) {
			case PICK -> {
				target = next(mc, player);
				sightTried = false;
				footingTried = false;
				footingDug = false;
				footingSpots = List.of();
				footingNav = false;
				spotsTried = 0;
				sightWalk = null;
				reapproaches = 0;
				obstacle = null;
				if (target == null) {
					int done = planned != null ? broken : have;
					return finish(done, done > 0 ? "no more within reach and allowed" : "none");
				}
				go(Phase.GO);
				refusalsAtStart = Areas.refusals();
				approach(mc);
			}
			case GO -> {
				if (!matches(mc, target)) {
					broke();
					return null;
				}
				Navigator.State state = runner.navigator().poll();
				// in reach on its feet: a jump or a fall passing through reach would carry it out again before the block breaks
				if (Reach.inReach(player, target) && settled(player)) {
					BlockPos blocking = Reach.blockingSight(mc.level, player, target);
					if (blocking == null) {
						stopNav();
						go(Phase.DIG);
						return null;
					}
					if (planned != null && !planned.test(blocking) && Terrain.exposure(mc.level, target) > 0) {
						// working to a plan, an open block is not tunnelled to through what the plan leaves: from a spot that
						// sees it, else it is left for climbing to
						if (!sightTried) {
							sightTried = true;
							if (!walkToSight(mc, player)) {
								skipOutOfReach("out of sight behind " + name(mc, blocking) + " from anywhere it can walk to");
							}
							return null;
						}
						if (state.phase() != Navigator.Phase.RUNNING) {
							walkFailed(player);
							skipOutOfReach("out of sight behind " + name(mc, blocking) + " from anywhere it can walk to");
							return null;
						}
					} else {
						// in reach but behind something: walk round to a side it can be seen from, else dig through what is in the way;
						// but a stair down to it goes on to beside it (what is in the way can be the step underfoot)
						if (!sightTried && !runner.navigator().diggingStair()) {
							sightTried = true;
							runner.navigator().goToReach(target);
							return null;
						}
						if (state.phase() != Navigator.Phase.RUNNING && !runner.navigator().diggingStair()) {
							if (Areas.protecting(blocking) != null || !Terrain.empty(mc.level.getBlockState(blocking)) && mc.level.getBlockState(blocking).getDestroySpeed(mc.level, blocking) < 0) {
								skip("out of sight behind " + name(mc, blocking) + (Areas.protecting(blocking) != null ? " in a protected area" : " that cannot be broken"));
								return null;
							}
							if (runner.navigator().keptWhole().contains(mc.level.getBlockState(blocking).getBlock())) {
								// working to a plan: a tree or an ore that is not the plan's is not broken to see past it
								skip("out of sight behind " + name(mc, blocking) + ", which is not the plan's (leaves, logs and ores are not broken on the way)");
								return null;
							}
							stopNav();
							obstacle = blocking;
							go(Phase.DIG);
							return null;
						}
					}
				}
				boolean walled = Areas.refusals() - refusalsAtStart > REFUSALS_BEFORE_SKIP;
				if (walking && (state.phase() == Navigator.Phase.FAILED || phaseTicks > GO_LIMIT_TICKS / 2)) {
					walking = false;
					phaseTicks = 0;
					runner.navigator().digToReach(target);
					return null;
				}
				// a stair down takes as long as it is deep; the pathfinding says when it is stuck
				if (state.phase() == Navigator.Phase.FAILED || (phaseTicks > (sightWalk != null ? GO_LIMIT_TICKS / 2 : GO_LIMIT_TICKS) && !runner.navigator().diggingStair()) || walled) {
					walledOff += walled ? 1 : 0;
					walkFailed(player);
					if (walled) {
						skip("only through a protected area");
					} else if (!standWithinReach(mc, player)) {
						skipOutOfReach(state.phase() == Navigator.Phase.FAILED ? "no way there, walking or breaking through" + nearSpots()
							+ " (on foot and breaking through only)" : "took too long getting there" + nearSpots());
					}
				} else if (state.phase() == Navigator.Phase.DONE) {
					// next to it but not quite in reach: step closer, but not off a ledge (digging a way may find another)
					Vec3 center = Vec3.atCenterOf(target);
					double range = Reach.reach(player) - 1;
					int drop = Math.hypot(center.x - player.getX(), center.z - player.getZ()) > range ? Footing.dropAhead(mc.level, player, center) : 0;
					if (drop > Footing.SAFE_DROP && walking) {
						walking = false;
						phaseTicks = 0;
						runner.navigator().digToReach(target);
					} else if (drop > Footing.SAFE_DROP) {
						if (!standWithinReach(mc, player)) {
							skipOutOfReach("not in reach without stepping off a drop of " + drop + " blocks" + nearSpots());
						}
					} else {
						ActionRunner.walkToward(mc, player, center, range);
					}
				}
			}
			case DIG -> {
				if (footingNav) {
					// walking to a spot beside the block it stood on
					Navigator.State way = runner.navigator().poll();
					if (way.phase() == Navigator.Phase.RUNNING) {
						return null;
					}
					footingNav = false;
					navStarted = false;
					phaseTicks = 0;
					if (way.phase() == Navigator.Phase.FAILED && !footingDug && !footingSpots.isEmpty()) {
						// no way there on foot (on a ledge whose every way down is a drop of more than three): dig a step
						// down beside it, as a player does, rather than give the block up
						footingDug = true;
						footingNav = true;
						navStarted = true;
						runner.navigator().digToAny(footingSpots);
						return null;
					}
				}
				if (obstacle != null) {
					// digging through what was in the way of seeing the target
					if (mc.level.getBlockState(obstacle).isAir() || !Reach.inReach(player, obstacle) || phaseTicks > DIG_LIMIT_TICKS) {
						stopDigging(mc);
						obstacle = null;
						go(Phase.GO);
						return null;
					}
					if (!digStarted && !footing(mc, player, obstacle)) {
						return null;
					}
					dig(mc, player, obstacle);
					return null;
				}
				if (!matches(mc, target)) {
					stopDigging(mc);
					broke();
					return null;
				}
				if (phaseTicks > DIG_LIMIT_TICKS) {
					stopDigging(mc);
					skip("took too long to break");
					return null;
				}
				// once breaking, the whole interaction range counts (the margin is for starting): a little drift does not stop it
				if (digStarted ? !Reach.withinRange(player, target) : !Reach.inReach(player, target)) {
					// moved out of reach (stepping aside to a footing, pushed, a slip): get within reach again, as a player would
					stopDigging(mc);
					if (reapproaches++ < REAPPROACHES) {
						go(Phase.GO);
						approach(mc);
						return null;
					}
					skipOutOfReach("out of reach while breaking it, " + REAPPROACHES + " times after getting within reach again");
					return null;
				}
				if (!digStarted && !footing(mc, player, target)) {
					return null;
				}
				dig(mc, player, target);
			}
			case SWEEP -> {
				ItemEntity drop = nearestDrop(mc, player);
				// a drop shows up a few ticks after the block breaks: wait for it before moving on
				if ((drop == null && phaseTicks > DROP_APPEAR_TICKS) || phaseTicks > SWEEP_TICKS) {
					if (drop != null) {
						abandoned.put(drop.getId(), drop.blockPosition());
					} else if (!sawDrop && collected.getAsInt() <= beforeSweep && action.until() == null) {
						nothingDropped++;
					}
					stopNav();
					ActionRunner.releaseMovement(mc);
					go(Phase.PICK);
					return null;
				}
				if (drop == null) {
					return null;
				}
				sawDrop = true;
				if (!drop.onGround() && !drop.isInWater() && drop.getDeltaMovement().y < -0.01 && drop.getY() < player.getY() - 1) {
					// falling past its feet: where it lands decides how to get to it (or that it fell too far to follow)
					stopNav();
					ActionRunner.releaseMovement(mc);
					return null;
				}
				if (chasing != drop.getId()) {
					chasing = drop.getId();
					chaseDig = false;
					straightFailed = false;
					straightTicks = 0;
					stepTicks = 0;
					stopNav();
				}
				if ((pocket.busy() || Pocket.openingFor(mc.level, drop) != null) && pocket.tick(mc, player, drop)) {
					phaseTicks = Math.max(0, phaseTicks - 1);
					return null;
				}
				Vec3 to = drop.position();
				// lying in a hole it stands at the edge of: step to the middle of the hole's cell, or the edge holds it up
				BlockPos cell = drop.blockPosition();
				boolean below = to.y < player.getY() - 0.5 && Pocket.canStand(mc.level, cell);
				Vec3 aim = below ? Vec3.atBottomCenterOf(cell) : to;
				if (!straightFailed && Math.abs(to.y - player.getY()) < 1.2 && !Pocket.dropInto(mc.level, player, drop) && Guardian.safeToward(mc.level, player, aim.subtract(player.position()))) {
					stopNav();
					// a straight walk that gets nowhere (a block in the way) hands over to pathfinding
					straightFailed = ++straightTicks > STRAIGHT_TICKS;
					ActionRunner.walkToward(mc, player, aim, below ? 0.1 : 0.2);
					return null;
				}
				if (navStarted) {
					Navigator.State state = runner.navigator().poll();
					if (state.phase() == Navigator.Phase.RUNNING) {
						return null;
					}
					navStarted = false;
					if (state.phase() == Navigator.Phase.FAILED) {
						if (!drop.onGround() && !drop.isInWater()) {
							// still moving: try again once it has come to rest
							return null;
						}
						// no walkable way to its own drop (down a hole, up on a ledge): break a way, as it does to get to a
						// buried block; but not down to one that fell further than a safe drop (off a cliff, into a shaft)
						boolean near = Math.abs(to.y - player.getY()) <= Footing.SAFE_DROP;
						if (chaseDig || !near) {
							// no way to it: leave it lying, and say where
							abandoned.put(drop.getId(), drop.blockPosition());
							return null;
						}
						chaseDig = true;
						runner.navigator().digToReach(drop.blockPosition());
						navStarted = true;
						return null;
					}
					// next to it: step onto it
					stepTicks = STEP_TICKS;
				}
				if (stepTicks > 0) {
					stepTicks--;
					ActionRunner.walkToward(mc, player, to, 0.2);
					return null;
				}
				if (chaseDig) {
					runner.navigator().digToReach(drop.blockPosition());
				} else {
					runner.navigator().goTo(drop.blockPosition(), Pocket.range(mc.level, player, drop));
				}
				navStarted = true;
			}
		}
		return null;
	}

	/** Starts the way to the target: walking near a block lying open (a cliff face has no floor beside it to stand on), digging down to a buried one. */
	private void approach(Minecraft mc) {
		walking = Terrain.exposure(mc.level, target) > 0;
		if (walking && planned != null) {
			// working to a plan: to a spot that sees it within reach (none it can walk to: it is left for climbing to)
			walking = false;
			LocalPlayer player = mc.player;
			if (Reach.inReach(player, target) && Reach.blockingSight(mc.level, player, target) == null) {
				return;
			}
			sightTried = true;
			if (!walkToSight(mc, player)) {
				skipOutOfReach("nowhere it can walk to sees it within reach");
			}
			return;
		}
		if (walking) {
			runner.navigator().goTo(target, WALK_RANGE);
		} else {
			runner.navigator().digToReach(target);
		}
		navStarted = true;
	}

	/** Working to a plan, the spots the plan's blocks are, to tell what is in the way of seeing one from what is not. */
	private java.util.function.Predicate<BlockPos> planned;
	/** Working to a plan: blocks broken (their drops are picked up afterwards, all together). */
	private int broken;
	/** Spots a walk to (to see a block within reach) failed: not tried again. */
	private final Set<BlockPos> unreachableStands = new HashSet<>();
	/** Feet height a walk up to higher spots failed from: from there, higher spots count as out of reach on foot. */
	private Integer noWayUpFrom;
	/** The spots being walked to, to see the target. */
	private List<BlockPos> sightWalk;

	/**
	 * Working through a plan's spots ({@code planned} tells which spots the plan has): what can be broken from where it
	 * stands goes first, the drops are left for the plan's worker to pick up together afterwards rather than after each
	 * block, and an open block is not tunnelled to through blocks the plan does not name: it is broken from a spot it can
	 * walk to that sees it, or else left for climbing to.
	 */
	AreaMineTask workingToPlan(java.util.function.Predicate<BlockPos> planned) {
		this.planned = planned;
		return this;
	}

	/** The target is gone: on to its drops, or (working to a plan) straight on to the next spot. */
	private void broke() {
		if (planned == null) {
			go(Phase.SWEEP);
			return;
		}
		broken++;
		stopNav();
		go(Phase.PICK);
	}

	/** Walks to the spots within reach that see the target, apart from where it stands; false when there are none. */
	private boolean walkToSight(Minecraft mc, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		int feetY = player.getBlockY();
		double eyeHeight = player.getEyeHeight();
		List<BlockPos> spots = Footing.standingSpots(mc.level, player, target, Reach.reach(player)).stream()
			.filter(spot -> !spot.equals(feet) && !unreachableStands.contains(spot) && !(noWayUpFrom != null && noWayUpFrom == feetY && spot.getY() > feetY + 1))
			.filter(spot -> Reach.blockingSight(mc.level, player, Vec3.atBottomCenterOf(spot).add(0, eyeHeight, 0), target) == null)
			.toList();
		spotsTried = spots.isEmpty() ? -1 : spots.size();
		if (spots.isEmpty()) {
			return false;
		}
		stopNav();
		ActionRunner.releaseMovement(mc);
		sightWalk = spots;
		phaseTicks = 0;
		runner.navigator().goToAny(spots);
		navStarted = true;
		return true;
	}

	/** A walk to spots that see the target got nowhere: they are not tried again, and higher ones not from this height. */
	private void walkFailed(LocalPlayer player) {
		if (sightWalk == null) {
			return;
		}
		unreachableStands.addAll(sightWalk);
		if (sightWalk.stream().allMatch(spot -> spot.getY() > player.getBlockY() + 1)) {
			noWayUpFrom = player.getBlockY();
		}
		sightWalk = null;
	}

	private static String name(Minecraft mc, BlockPos pos) {
		return Inventories.id(mc.level.getBlockState(pos).getBlock().asItem()).replace("minecraft:", "");
	}

	/** On its feet (or swimming, or on a ladder): where it stands is where it will break from. */
	private static boolean settled(LocalPlayer player) {
		return player.onGround() || player.isInWater() || player.onClimbable();
	}

	/**
	 * The way to the block failed: walk (once per block) to any spot from which it is within reach and breaking it
	 * leaves firm ground underfoot (on the floor below it, inside the dug area, on a rim across), as a player looks for
	 * somewhere else to stand. False when there is none to try.
	 */
	private boolean standWithinReach(Minecraft mc, LocalPlayer player) {
		if (spotsTried != 0) {
			return false;
		}
		BlockPos feet = player.blockPosition();
		List<BlockPos> spots = Footing.standingSpots(mc.level, player, target, Reach.reach(player)).stream().filter(spot -> !spot.equals(feet)).toList();
		spotsTried = spots.isEmpty() ? -1 : spots.size();
		if (spots.isEmpty()) {
			return false;
		}
		stopNav();
		ActionRunner.releaseMovement(mc);
		walking = false;
		phaseTicks = 0;
		runner.navigator().goToAny(spots);
		navStarted = true;
		return true;
	}

	/** What a reason adds about the spots within reach it tried. */
	private String nearSpots() {
		return spotsTried > 0 ? ", nor to any of " + spotsTried + " spots within reach of it" : ", with nowhere to stand within reach of it";
	}

	private void skipOutOfReach(String why) {
		outOfReach.add(target);
		skip(why);
	}

	private void go(Phase next) {
		if (next == Phase.SWEEP) {
			beforeSweep = collected.getAsInt();
			sawDrop = false;
			chasing = -1;
		}
		if (next == Phase.GO && target != null && !target.equals(snapshotFor)) {
			snapshotFor = target;
			// what already lies around is not a drop of this block (or of the way it breaks to it)
			Minecraft mc = Minecraft.getInstance();
			if (mc.level != null) {
				mc.level.getEntitiesOfClass(ItemEntity.class, sweepBox(target), ItemEntity::isAlive).forEach(item -> known.add(item.getId()));
			}
		}
		phase = next;
		phaseTicks = 0;
	}

	/** Collected count when the latest block broke. */
	private int beforeSweep;
	/** Broken blocks that dropped nothing at all. */
	private int nothingDropped;
	private boolean sawDrop;
	/** Items lying near a block before it broke: not picked up. */
	private final Set<Integer> known = new HashSet<>();
	/** Drops it gave up on (entity ids, in order), and where each lay then: not picked up. */
	private final java.util.Map<Integer, BlockPos> abandoned = new java.util.LinkedHashMap<>();
	private BlockPos snapshotFor;
	/** The drop being fetched, whether pathfinding may break a way to it, and how long a straight walk to it has taken. */
	private int chasing = -1;
	private boolean chaseDig;
	private boolean straightFailed;
	private int straightTicks;
	private int stepTicks;
	private static final int STRAIGHT_TICKS = 40;
	private static final int STEP_TICKS = 20;
	/** Within this many blocks the client is sent items lying around, however small the server's view distance (2 chunks at least). */
	private static final double SEEN_WITHIN = 32;

	private BlockPos obstacle;
	private Pocket pocket;
	private boolean sightTried;

	private final java.util.Map<BlockPos, String> skipReasons = new java.util.LinkedHashMap<>();
	/** Blocks given up on because it could not get within reach of them (rather than walled off or unbreakable). */
	private final Set<BlockPos> outOfReach = new HashSet<>();
	/** Spots within reach walked toward after the way to the block failed: 0 not looked for yet, -1 none found. */
	private int spotsTried;
	/** Times it got within reach again after moving out of reach while breaking the block. */
	private int reapproaches;
	private static final int REAPPROACHES = 2;

	private void skip(String why) {
		skipReasons.put(target, why);
		skipped.add(target);
		stopNav();
		target = null;
		go(Phase.PICK);
	}

	private boolean matches(Minecraft mc, BlockPos pos) {
		return blocks.contains(mc.level.getBlockState(pos).getBlock());
	}

	private boolean allowed(BlockPos pos) {
		if (skipped.contains(pos) || Areas.protecting(pos) != null) {
			return false;
		}
		return scope == null || scope.stream().anyMatch(area -> area.contains(pos));
	}

	private BlockPos next(Minecraft mc, LocalPlayer player) {
		if (!action.positions().isEmpty()) {
			if (planned != null) {
				// a plan's spots: whatever it can break from where it stands first (nearest to the eyes), then the nearest
				List<BlockPos> left = action.positions().stream().map(at -> new BlockPos(at.x(), at.y(), at.z())).filter(pos -> allowed(pos) && matches(mc, pos)).toList();
				Vec3 eye = player.getEyePosition();
				if (settled(player)) {
					BlockPos here = left.stream().filter(pos -> Reach.inReach(player, pos) && Reach.blockingSight(mc.level, player, pos) == null
							&& Footing.dropIfBroken(mc.level, player, pos) <= Footing.SAFE_DROP)
						.min(java.util.Comparator.comparingDouble(pos -> Vec3.atCenterOf(pos).distanceToSqr(eye))).orElse(null);
					if (here != null) {
						return here;
					}
				}
				BlockPos feet = player.blockPosition();
				return left.stream().min(java.util.Comparator.comparingDouble(pos -> pos.distSqr(feet))).orElse(null);
			}
			// the agent's own choice, in its order; but a block on solid ground beside one over a drop goes before it: broken
			// after it, its cell is open on that side, and a drop pops up and out over the edge as often as one in five
			List<BlockPos> chosen = action.positions().stream().map(at -> new BlockPos(at.x(), at.y(), at.z())).filter(pos -> allowed(pos) && matches(mc, pos)).toList();
			if (chosen.isEmpty()) {
				return null;
			}
			BlockPos first = chosen.get(0);
			if (overDrop(mc, first)) {
				for (BlockPos later : chosen.subList(1, chosen.size())) {
					if (later.getY() == first.getY() && later.distManhattan(first) == 1 && !overDrop(mc, later)) {
						return later;
					}
				}
			}
			return first;
		}
		List<BlockPos> candidates = Observer.nearest(mc.level, player, state -> blocks.contains(state.getBlock()), action.radius(), CANDIDATES);
		Vec3 eye = player.getEyePosition();
		return candidates.stream().filter(this::allowed)
			.min(java.util.Comparator.comparingDouble(pos -> Math.sqrt(Vec3.atCenterOf(pos).distanceToSqr(eye)) + BURIED_COST[Terrain.exposure(mc.level, pos)]))
			.orElse(null);
	}

	/** Whether nothing solid is under {@code pos} within a safe drop: what falls off its side falls out of reach. */
	private static boolean overDrop(Minecraft mc, BlockPos pos) {
		for (int down = 1; down <= Footing.SAFE_DROP + 1; down++) {
			BlockPos below = pos.below(down);
			if (!mc.level.getBlockState(below).getCollisionShape(mc.level, below).isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Whether {@code block} can be broken from where it stands without dropping it more than three blocks. When not, it
	 * walks (once per block) to a spot beside the block to break it from, digging a way there when there is none on foot
	 * (a step down beside a ledge); with none it can get to, the target is given up, saying why.
	 */
	private boolean footing(Minecraft mc, LocalPlayer player, BlockPos block) {
		int drop = Footing.dropIfBroken(mc.level, player, block);
		if (drop <= Footing.SAFE_DROP) {
			return true;
		}
		stopNav();
		List<BlockPos> spots = footingTried ? List.of() : Footing.standingSpots(mc.level, player, block, Reach.reach(player));
		if (!spots.isEmpty()) {
			footingTried = true;
			footingSpots = spots;
			footingNav = true;
			navStarted = true;
			ActionRunner.releaseMovement(mc);
			runner.navigator().goToAny(spots);
			return false;
		}
		skip(footingSpots.isEmpty() ? Footing.standingOn(mc.level, block, drop)
			: Footing.standingOn(mc.level, block, drop, "it found no way" + (footingDug ? ", walking or digging," : "") + " to any of " + footingSpots.size()
				+ " spots within reach of it"));
		return false;
	}

	private void dig(Minecraft mc, LocalPlayer player, BlockPos block) {
		breakingTicks++;
		// on a ladder it holds on (sneaking) while it breaks, rather than sliding down out of reach (on scaffolding, sneaking goes down)
		holdingOn = player.onClimbable() && !player.onGround() && !mc.level.getBlockState(player.blockPosition()).is(net.minecraft.world.level.block.Blocks.SCAFFOLDING);
		mc.options.keyShift.setDown(holdingOn);
		Vec3 center = Vec3.atCenterOf(block);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
		if (!digStarted) {
			int tool = Inventories.bestTool(player, mc.level.getBlockState(block));
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			}
			mc.gameMode.startDestroyBlock(block, face);
			digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(block, face);
		}
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	private void stopDigging(Minecraft mc) {
		if (digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		digStarted = false;
		if (holdingOn) {
			holdingOn = false;
			mc.options.keyShift.setDown(false);
		}
	}

	/** Sneaking to stay where it is on a ladder while it breaks a block. */
	private boolean holdingOn;

	/** The nearest item that appeared near the block after it broke: whatever it dropped (flint as well as gravel). */
	private ItemEntity nearestDrop(Minecraft mc, LocalPlayer player) {
		if (target == null) {
			return null;
		}
		Housekeeping housekeeping = runner.housekeeping();
		ItemEntity best = null;
		for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, sweepBox(target), ItemEntity::isAlive)) {
			if (known.contains(item.getId()) || abandoned.containsKey(item.getId()) || (housekeeping != null && housekeeping.recentlyThrown(item))) {
				continue;
			}
			if (best == null || item.distanceToSqr(player) < best.distanceToSqr(player)) {
				best = item;
			}
		}
		return best;
	}

	/** Where a block's drops end up: they fall (from a log high in a tree, down a cliff). */
	private static AABB sweepBox(BlockPos block) {
		return new AABB(block).inflate(5).expandTowards(0, -24, 0);
	}

	private void stopNav() {
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
	}

	private ActionResult finish(int have, String why) {
		logTimes("finished");
		JsonObject data = new JsonObject();
		data.addProperty("item", item.toString());
		data.addProperty("collected", have);
		if (drops.size() > 1) {
			com.google.gson.JsonArray counting = new com.google.gson.JsonArray();
			drops.stream().map(Identifier::toString).sorted().forEach(counting::add);
			data.add("counting", counting);
		}
		data.addProperty("skipped", skipped.size());
		if (!skipReasons.isEmpty()) {
			JsonObject reasons = new JsonObject();
			skipReasons.entrySet().stream().limit(6).forEach(entry -> reasons.addProperty(entry.getKey().toShortString(), entry.getValue()));
			data.add("skippedBecause", reasons);
		}
		if (scope != null) {
			data.addProperty("area", scope.size() == 1 ? scope.get(0).name() : "your mine areas");
		}
		String where = scope != null ? " in " + (scope.size() == 1 ? "the mine area " + scope.get(0).name() : "your mine areas")
			: Areas.all().stream().anyMatch(area -> area.kind() == Areas.Kind.PROTECT) ? " outside protected areas" : "";
		String what = " " + String.join("/", drops.stream().map(id -> id.getPath()).sorted().toList());
		String walled = walledOff > 0 ? "; " + walledOff + " could only be reached through a protected area (" + Areas.lastRefusal() + ")" : "";
		List<BlockPos> lying = leftLying(Minecraft.getInstance());
		if (!lying.isEmpty()) {
			data.addProperty("brokeWithoutPickingUp", lying.size());
			walled += "; " + lying.size() + " dropped something it could not get to (the last at " + lying.get(lying.size() - 1).toShortString() + ")";
		}
		if (nothingDropped > 0) {
			data.addProperty("droppedNothing", nothingDropped);
			walled += "; " + nothingDropped + " broke without dropping anything (the wrong tool, or a block that drops nothing)";
		}
		if (!skipReasons.isEmpty() && walledOff < skipReasons.size()) {
			walled += "; gave up on " + skipReasons.entrySet().stream().limit(3).map(entry -> entry.getKey().toShortString() + " (" + entry.getValue() + ")")
				.collect(java.util.stream.Collectors.joining(", ")) + (skipReasons.size() > 3 ? " and " + (skipReasons.size() - 3) + " more" : "");
		}
		JsonObject alsoBroke = alsoBroke();
		if (alsoBroke.size() > 0) {
			data.add("alsoBrokeOnTheWay", alsoBroke);
			walled += "; dug through " + alsoBroke.entrySet().stream().mapToInt(entry -> entry.getValue().getAsInt()).sum()
				+ " other blocks getting there (minecraft_changes shows where)";
		}
		if (why == null) {
			return ActionResult.ok(action.type(), "collected " + have + what + where + walled, data);
		}
		if (have > 0) {
			return ActionResult.ok(action.type(), "collected " + have + " of " + action.count() + what + where + " (" + why + ")" + walled, data);
		}
		return ActionResult.fail(action.type(), "could not collect any " + action.block() + where + " within " + action.radius() + " blocks" + walled, data);
	}

	/** Where the collection stands, for a report when it runs out of time. */
	JsonObject progress(Minecraft mc) {
		JsonObject json = new JsonObject();
		json.addProperty("phase", phase.name().toLowerCase(java.util.Locale.ROOT));
		if (target != null) {
			json.add("workingOn", Terrain.json(target));
			if (mc.player != null) {
				json.addProperty("distanceToIt", Math.round(Math.sqrt(mc.player.blockPosition().distSqr(target))));
			}
		}
		json.addProperty("skippedUnreachable", skipped.size());
		int lying = leftLying(mc).size();
		if (lying > 0) {
			json.addProperty("brokeWithoutPickingUp", lying);
		}
		return json;
	}

	/**
	 * Where the drops it gave up on lie now, the latest last: only those still lying. One it picked up afterwards (on its
	 * way to the next block, or digging down to it) is gone from the world; one too far away for the client to see
	 * counts as lying where it was left.
	 */
	private List<BlockPos> leftLying(Minecraft mc) {
		List<BlockPos> lying = new java.util.ArrayList<>();
		if (mc.level == null || mc.player == null) {
			return lying;
		}
		abandoned.forEach((id, at) -> {
			Entity entity = mc.level.getEntity(id);
			if (entity instanceof ItemEntity item && item.isAlive()) {
				lying.add(item.blockPosition());
			} else if (entity == null && mc.player.position().distanceTo(Vec3.atCenterOf(at)) > SEEN_WITHIN) {
				lying.add(at);
			}
		});
		return lying;
	}

	/** Blocks other than the ones collected that this collection broke (the way in), by kind. */
	private JsonObject alsoBroke() {
		JsonObject json = new JsonObject();
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return json;
		}
		java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
		for (Changes.Entry entry : runner.edits(mc.level, this, firstEdit)) {
			if (entry.kind() == Changes.Kind.DUG && !blocks.contains(Changes.block(entry.original))) {
				counts.merge(entry.originalBlock().replace("minecraft:", ""), 1, Integer::sum);
			}
		}
		counts.forEach(json::addProperty);
		return json;
	}

	@Override
	public void stop(Minecraft mc) {
		logTimes("stopped");
		pocket.stop(mc);
		stopDigging(mc);
		stopNav();
		ActionRunner.releaseMovement(mc);
	}

	/** The blocks it gave up on, and why (a plan's worker keeps them with the plan). */
	java.util.Map<BlockPos, String> skipReasons() {
		return skipReasons;
	}

	/** Of those, the ones it could not get within reach of. */
	Set<BlockPos> outOfReach() {
		return outOfReach;
	}
}
