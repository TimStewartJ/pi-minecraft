package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Getting down where every way down is a drop of more than three blocks (off a roof or a wall top, into a room through a
 * hole in its ceiling) on carried blocks, as a player without a ladder does: crouching at the edge so it does not go
 * over, it looks down past the edge and puts a block two below its feet (or one) against whatever stands beside that
 * spot (the wall under the edge, the side of the hole), steps off onto it, and goes on from there. Standing on such a
 * step with no way on (in a hole too narrow to step aside in), it breaks the step from under its feet when that drops it
 * no more than three blocks. One step a call to {@link #tick}: the caller walks again after each. It never falls more
 * than three blocks. The blocks it leaves standing are the caller's to take away ({@link #placed}).
 */
final class StepDown {
	enum Result { RUNNING, STEPPED, FAILED }

	private enum Phase { CHOOSE, WALK, EDGE, PLACE, OFF, LAND, DIG }

	/** A step: where to stand, which way the edge is, the block to put down and what to put it against. */
	private record Step(BlockPos stand, Direction out, BlockPos block, BlockPos against, Direction face, Vec3 hit) {
		BlockPos landing() {
			return block.above();
		}
	}

	/** Eyes above the feet while crouching. */
	private static final double CROUCH_EYE = 1.27;
	/** How far past the edge the eyes are once crouched at it (the body still holds on to the block it stands on). */
	private static final double OVERHANG = 0.25;
	private static final int RADIUS = 5;
	private static final int SEARCH = 32;
	private static final int WALK_TICKS = 300;
	private static final int EDGE_TICKS = 60;
	private static final int PLACE_TICKS = 20;
	private static final int OFF_TICKS = 20;
	private static final int LAND_TICKS = 80;
	private static final int DIG_TICKS = 200;

	private final ActionRunner runner;
	private BlockPos goal;
	private Phase phase = Phase.CHOOSE;
	private int phaseTicks;
	private Step step;
	private boolean navStarted;
	private Vec3 lastPosition;
	private int stillTicks;
	private int clicks;
	private String failure;
	/** Blocks it put down that still stand (broken ones are gone from here). */
	private final List<BlockPos> placed = new ArrayList<>();
	/** Spots to stand on it could not walk to (from the height it was at then). */
	private final Set<BlockPos> badStands = new HashSet<>();
	private final Set<BlockPos> badSteps = new HashSet<>();

	StepDown(ActionRunner runner) {
		this.runner = runner;
	}

	/** Starts one step down toward {@code goal}. */
	void begin(BlockPos goal) {
		this.goal = goal;
		phase = Phase.CHOOSE;
		phaseTicks = 0;
		step = null;
		failure = null;
		navStarted = false;
	}

	/** Whether there is a step down from where the player stands at all: an edge near it over a drop of more than three, with something under it to put a block against. */
	boolean possible(ClientLevel level, LocalPlayer player) {
		BlockPos was = goal;
		goal = player.blockPosition().below(SEARCH);
		try {
			return choose(level, player) != null;
		} finally {
			goal = was;
		}
	}

	/** Why the last step failed. */
	String failure() {
		return failure;
	}

	List<BlockPos> placed() {
		return placed;
	}

	/**
	 * Whether a step down toward a spot is worth trying: it is more than a safe drop below the feet and a block to step on
	 * is carried.
	 */
	static boolean wanted(LocalPlayer player, BlockPos goal, Item item) {
		return item != null && player.getBlockY() - goal.getY() > Footing.SAFE_DROP;
	}

	/** One tick of the step, with {@code item} the block to put down (null: none carried). */
	Result tick(Minecraft mc, LocalPlayer player, Item item) {
		phaseTicks++;
		ClientLevel level = mc.level;
		switch (phase) {
			case CHOOSE -> {
				BlockPos under = player.blockPosition().below();
				if (placed.contains(under) && player.onGround() && Footing.dropIfBroken(level, player, under) <= Footing.SAFE_DROP
					&& Footing.dropIfBroken(level, player, under) > 0) {
					// on its own step with no way on: down off it the way it would come down a pillar
					go(Phase.DIG);
					return Result.RUNNING;
				}
				if (item == null) {
					return fail("no blocks carried to step down on");
				}
				step = choose(level, player);
				if (step == null) {
					return fail("no edge within " + RADIUS + " blocks with something beside the drop to put a block against");
				}
				PiAgentClient.LOG.info("pi-agent: stepping down toward {}: from {} over the edge {}, a block at {} against {}", goal.toShortString(),
					step.stand().toShortString(), step.out().getName(), step.block().toShortString(), step.against().toShortString());
				go(player.blockPosition().equals(step.stand()) ? Phase.EDGE : Phase.WALK);
				return Result.RUNNING;
			}
			case WALK -> {
				Navigator nav = runner.navigator();
				if (player.blockPosition().equals(step.stand()) && player.onGround()) {
					if (nav != null) {
						nav.cancel();
					}
					go(Phase.EDGE);
					return Result.RUNNING;
				}
				if (nav == null) {
					return badStand(mc);
				}
				if (!navStarted) {
					navStarted = true;
					nav.goTo(step.stand(), 0);
					return Result.RUNNING;
				}
				Navigator.Phase walk = nav.poll().phase();
				if (walk == Navigator.Phase.FAILED || phaseTicks > WALK_TICKS) {
					nav.cancel();
					return badStand(mc);
				}
				if (walk == Navigator.Phase.DONE) {
					ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(step.stand()), 0.2);
				}
				return Result.RUNNING;
			}
			case EDGE -> {
				// crouched, it stops at the edge itself with its eyes past it
				mc.options.keyShift.setDown(true);
				Vec3 edge = Vec3.atBottomCenterOf(step.stand()).add(step.out().getStepX() * 0.5, 0, step.out().getStepZ() * 0.5);
				double past = (player.getX() - edge.x) * step.out().getStepX() + (player.getZ() - edge.z) * step.out().getStepZ();
				boolean still = lastPosition != null && lastPosition.distanceTo(player.position()) < 0.005;
				stillTicks = still ? stillTicks + 1 : 0;
				lastPosition = player.position();
				if (!player.onGround() || player.getY() < step.stand().getY() - 0.2) {
					// went over after all (pushed): see where it lands
					ActionRunner.releaseMovement(mc);
					mc.options.keyShift.setDown(false);
					go(Phase.LAND);
					return Result.RUNNING;
				}
				if (past >= OVERHANG - 0.05 || (stillTicks >= 4 && past > 0) || phaseTicks > EDGE_TICKS) {
					ActionRunner.releaseMovement(mc);
					go(Phase.PLACE);
					return Result.RUNNING;
				}
				ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(step.stand().relative(step.out())), 0.05);
				mc.options.keyJump.setDown(false);
				return Result.RUNNING;
			}
			case PLACE -> {
				mc.options.keyShift.setDown(true);
				if (!level.getBlockState(step.block()).canBeReplaced()) {
					placed.add(step.block());
					go(Phase.OFF);
					return Result.RUNNING;
				}
				if (item == null) {
					return giveUpStep(mc, "no blocks carried to step down on");
				}
				if (clicks == 0 || phaseTicks % 5 == 0) {
					if (clicks >= 3 || phaseTicks > PLACE_TICKS) {
						return giveUpStep(mc, "the block to step on would not go at " + step.block().toShortString());
					}
					Step seen = aim(level, player, step.block(), step.stand(), step.out(), player.getEyePosition());
					if (seen == null) {
						return giveUpStep(mc, "nothing to put the block against is in sight and reach from the edge");
					}
					step = seen;
					Inventories.holdInMainHand(mc, player, item);
					player.lookAt(EntityAnchorArgument.Anchor.EYES, step.hit());
					mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(step.hit(), step.face(), step.against(), false));
					player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
					clicks++;
				}
				return Result.RUNNING;
			}
			case OFF -> {
				mc.options.keyShift.setDown(false);
				if (!player.onGround() || player.getY() < step.stand().getY() - 0.1) {
					ActionRunner.releaseMovement(mc);
					go(Phase.LAND);
					return Result.RUNNING;
				}
				if (phaseTicks > OFF_TICKS) {
					ActionRunner.releaseMovement(mc);
					return fail("could not step off the edge onto the block put down at " + step.block().toShortString());
				}
				ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(step.landing()), 0.05);
				mc.options.keyJump.setDown(false);
				return Result.RUNNING;
			}
			case LAND -> {
				ActionRunner.releaseMovement(mc);
				if (player.onGround() && phaseTicks > 2) {
					return Result.STEPPED;
				}
				return phaseTicks > LAND_TICKS ? fail("did not land") : Result.RUNNING;
			}
			case DIG -> {
				BlockPos under = player.blockPosition().below();
				BlockState state = level.getBlockState(under);
				if (state.canBeReplaced() || !placed.contains(under)) {
					placed.remove(under);
					mc.gameMode.stopDestroyBlock();
					go(Phase.LAND);
					return Result.RUNNING;
				}
				if (phaseTicks > DIG_TICKS) {
					mc.gameMode.stopDestroyBlock();
					return fail("could not break the step it stands on at " + under.toShortString());
				}
				Vec3 top = Vec3.atCenterOf(under).add(0, 0.5, 0);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, top);
				if (phaseTicks == 1) {
					int tool = Inventories.bestTool(player, state);
					if (tool >= 0) {
						Inventories.holdInMainHand(mc, player, tool);
					}
					mc.gameMode.startDestroyBlock(under, Direction.UP);
				} else {
					mc.gameMode.continueDestroyBlock(under, Direction.UP);
				}
				player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
				return Result.RUNNING;
			}
		}
		return Result.RUNNING;
	}

	void stop(Minecraft mc) {
		ActionRunner.releaseMovement(mc);
		mc.options.keyShift.setDown(false);
		if (phase == Phase.DIG && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		if (navStarted && runner.navigator() != null) {
			runner.navigator().cancel();
		}
		navStarted = false;
	}

	private void go(Phase next) {
		phase = next;
		phaseTicks = 0;
		clicks = 0;
		stillTicks = 0;
		lastPosition = null;
	}

	private Result fail(String why) {
		failure = why;
		phase = Phase.CHOOSE;
		return Result.FAILED;
	}

	private Result badStand(Minecraft mc) {
		badStands.add(step.stand());
		navStarted = false;
		ActionRunner.releaseMovement(mc);
		go(Phase.CHOOSE);
		return Result.RUNNING;
	}

	/** The chosen step cannot be put down from where it crouches: back from the edge, and another. */
	private Result giveUpStep(Minecraft mc, String why) {
		PiAgentClient.LOG.info("pi-agent: not stepping down at {}: {}", step.block().toShortString(), why);
		badSteps.add(step.block());
		mc.options.keyShift.setDown(false);
		ActionRunner.releaseMovement(mc);
		go(Phase.CHOOSE);
		return Result.RUNNING;
	}

	/**
	 * The best step within {@link #RADIUS} at the height of the feet: over an edge whose drop is more than three, a block
	 * two (else one) below the feet that can be put against something in sight and reach from the edge; landing nearest
	 * the goal, then nearest to walk to.
	 */
	private Step choose(ClientLevel level, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		Step best = null;
		double bestScore = Double.MAX_VALUE;
		for (int dx = -RADIUS; dx <= RADIUS; dx++) {
			for (int dz = -RADIUS; dz <= RADIUS; dz++) {
				BlockPos stand = feet.offset(dx, 0, dz);
				if (badStands.contains(stand) || !free(level, stand) || !free(level, stand.above()) || free(level, stand.below())) {
					continue;
				}
				for (Direction out : Direction.Plane.HORIZONTAL) {
					BlockPos over = stand.relative(out);
					if (!free(level, over) || !free(level, over.above())) {
						continue;
					}
					int floor = floorBelow(level, over);
					if (floor == Integer.MIN_VALUE || stand.getY() - (floor + 1) <= Footing.SAFE_DROP) {
						continue;
					}
					Vec3 eye = Vec3.atBottomCenterOf(stand).add(out.getStepX() * (0.5 + OVERHANG), CROUCH_EYE, out.getStepZ() * (0.5 + OVERHANG));
					for (int down = 2; down >= 1; down--) {
						BlockPos block = over.below(1 + down);
						if (block.getY() <= floor || badSteps.contains(block)) {
							continue;
						}
						Step seen = aim(level, player, block, stand, out, eye);
						if (seen == null || seen.landing().distSqr(goal) >= feet.distSqr(goal)) {
							continue;
						}
						double score = Math.sqrt(seen.landing().distSqr(goal)) + Math.sqrt(stand.distSqr(feet)) / 2 + (2 - down);
						if (score < bestScore) {
							best = seen;
							bestScore = score;
						}
						break;
					}
				}
			}
		}
		return best;
	}

	/** A face beside {@code block} to put it against, in sight and reach from {@code eye}; null if none. */
	private static Step aim(ClientLevel level, LocalPlayer player, BlockPos block, BlockPos stand, Direction out, Vec3 eye) {
		double reach = Reach.reach(player);
		Step best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Direction toward : Direction.values()) {
			if (toward == Direction.UP) {
				continue;
			}
			BlockPos against = block.relative(toward);
			BlockState state = level.getBlockState(against);
			if (state.canBeReplaced() || free(level, against)) {
				continue;
			}
			Direction face = toward.getOpposite();
			Vec3 hit = BlockUse.faceCenter(against, face);
			double distance = eye.distanceTo(hit);
			if (distance > reach || distance >= bestDistance) {
				continue;
			}
			Vec3 into = hit.subtract(face.getUnitVec3().scale(0.05));
			BlockHitResult ray = level.clip(new ClipContext(eye, into, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
			if (ray.getType() != HitResult.Type.BLOCK || !ray.getBlockPos().equals(against) || ray.getDirection() != face) {
				continue;
			}
			best = new Step(stand, out, block, against, face, hit);
			bestDistance = distance;
		}
		return best;
	}

	/** The height of the first block with something to stand on below {@code pos}; MIN_VALUE when it is a fluid or nothing within reach of a look. */
	private static int floorBelow(ClientLevel level, BlockPos pos) {
		for (int dy = 1; dy <= SEARCH; dy++) {
			BlockPos below = pos.below(dy);
			if (!level.getFluidState(below).isEmpty()) {
				return Integer.MIN_VALUE;
			}
			if (!free(level, below)) {
				return below.getY();
			}
		}
		return Integer.MIN_VALUE;
	}

	private static boolean free(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}
}
