package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * move_to with stepIn: walk to within two blocks of the block (level with it, or one up) and take the last step into the
 * block itself, as a player steps off an edge on purpose: down into a hole or a drop, into water, into a block the body
 * passes through, hopping onto a rim in the way. The edge holding that keeps the body from walking off
 * ({@link Footing#holdAtEdge}) lets go only for that last step.
 * Refused for a block the body cannot enter (solid), lava or fire, and for open air (or plants) over lava or over a fall
 * that hurts (more than three blocks onto ground): the body would fall through it to that. The result says where the
 * body ended up: where it landed and how far it dropped, or the dimension it is in now.
 */
final class StepInTask implements Task {
	private enum Phase { CHECK, WALK, STEP, LAND }

	/** How long the step itself may take, and how long to wait for the body to come down (or arrive elsewhere) after. */
	private static final int STEP_TICKS = 60;
	private static final int LAND_TICKS = 100;
	/** How far from the block's middle the body walks to before stepping in: up to two blocks out, so a rim to hop onto may lie between. */
	private static final double BESIDE = 2.5;
	/** Within this far of the block's side the next step is into it. */
	private static final double LAST_STEP = 0.8;

	private final ActionRunner runner;
	private final AgentAction.MoveTo action;
	private final BlockPos target;
	private Phase phase = Phase.CHECK;
	private int phaseTicks;
	private String cell;
	private String startDimension;
	private double steppedFromY;

	StepInTask(ActionRunner runner, AgentAction.MoveTo action) {
		this.runner = runner;
		this.action = action;
		this.target = new BlockPos(action.position().x(), action.position().y(), action.position().z());
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		switch (phase) {
			case CHECK -> {
				ClientLevel level = mc.level;
				BlockState state = level.getBlockState(target);
				cell = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
				String at = target.getX() + " " + target.getY() + " " + target.getZ();
				if (!state.getCollisionShape(level, target).isEmpty()) {
					return ActionResult.fail(action.type(), at + " holds " + cell + ", which the body cannot go into");
				}
				if (state.getFluidState().is(FluidTags.LAVA) || state.getBlock() instanceof BaseFireBlock) {
					return ActionResult.fail(action.type(), at + " holds " + cell + "; stepping in would put the body in it");
				}
				AABB box = player.getDimensions(Pose.STANDING).makeBoundingBox(Vec3.atBottomCenterOf(target));
				boolean open = (state.isAir() || state.canBeReplaced()) && !state.getFluidState().is(FluidTags.WATER);
				if (open) {
					if (Footing.overLava(level, box)) {
						return ActionResult.fail(action.type(), "under " + at + " (" + cell + ") a fall ends in lava; stepping in would drop the body into it");
					}
					double fall = Footing.fallDepth(level, box);
					if (fall > Footing.SAFE_DROP) {
						return ActionResult.fail(action.type(), String.format(Locale.ROOT, "stepping into %s (%s) is a fall of %.0f blocks onto ground (more than %d hurts)",
							at, cell, fall, Footing.SAFE_DROP));
					}
				}
				startDimension = dimension(mc);
				if (inCell(player)) {
					next(Phase.LAND);
					return null;
				}
				List<BlockPos> spots = spots(level);
				if (spots.isEmpty()) {
					return ActionResult.fail(action.type(), "nowhere to stand beside " + at + " (level with it or one above) to step in from");
				}
				if (beside(player) && player.onGround()) {
					next(Phase.STEP);
					return null;
				}
				Navigator nav = runner.navigator();
				if (nav == null) {
					return ActionResult.fail(action.type(), "getting beside " + at + " needs pathfinding (Baritone), which is not installed");
				}
				nav.goTo(target, BESIDE);
				next(Phase.WALK);
			}
			case WALK -> {
				Navigator.State state = runner.navigator().poll();
				if (state.phase() == Navigator.Phase.FAILED) {
					return ActionResult.fail(action.type(), "could not get beside " + target.toShortString() + " to step in: " + state.message());
				}
				if (state.phase() == Navigator.Phase.DONE) {
					if (!beside(player)) {
						return ActionResult.fail(action.type(), "the walk ended at " + player.blockPosition().toShortString() + ", not beside " + target.toShortString());
					}
					next(Phase.STEP);
				}
			}
			case STEP -> {
				if (phaseTicks == 1) {
					steppedFromY = player.getY();
				}
				Vec3 middle = Vec3.atBottomCenterOf(target);
				double toMiddle = Math.hypot(player.getX() - middle.x, player.getZ() - middle.z);
				boolean in = inCell(player);
				if (!dimension(mc).equals(startDimension) || (in && (!player.onGround() || toMiddle < 0.2))) {
					ActionRunner.releaseMovement(mc);
					next(Phase.LAND);
					return null;
				}
				if (phaseTicks > STEP_TICKS) {
					ActionRunner.releaseMovement(mc);
					Footing.letGo(false);
					return ActionResult.fail(action.type(), "did not get into " + target.toShortString() + " (stopped at " + player.blockPosition().toShortString() + ")");
				}
				// the edge holding lets go only for the last step, into the block: on the way there it still holds at a drop
				Footing.letGo(in || edgeDistance(player) <= LAST_STEP);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, new Vec3(middle.x, player.getEyeY(), middle.z));
				mc.options.keyShift.setDown(false);
				mc.options.keyUp.setDown(true);
				// up onto a block in the way (a ledge, a slab-high rim) as a player hops
				mc.options.keyJump.setDown(player.onGround() && player.horizontalCollision);
			}
			case LAND -> {
				boolean elsewhere = startDimension != null && !dimension(mc).equals(startDimension);
				boolean settled = phaseTicks >= 3 && (player.onGround() || player.isInWater() || player.isInLava());
				if (!elsewhere && !settled && phaseTicks < LAND_TICKS) {
					return null;
				}
				Footing.letGo(false);
				return report(mc, player, elsewhere);
			}
		}
		return null;
	}

	private ActionResult report(Minecraft mc, LocalPlayer player, boolean elsewhere) {
		JsonObject data = new JsonObject();
		data.addProperty("cell", cell);
		data.add("position", ActionRunner.vec(player.position()));
		data.addProperty("dimension", dimension(mc));
		String where = String.format(Locale.ROOT, "%.1f %.1f %.1f", player.getX(), player.getY(), player.getZ());
		StringBuilder message = new StringBuilder("stepped into ").append(target.toShortString()).append(" (").append(cell).append(")");
		if (elsewhere) {
			data.addProperty("changedDimension", true);
			message.append("; now in ").append(dimension(mc)).append(" at ").append(where);
			return ActionResult.ok(action.type(), message.toString(), data);
		}
		double dropped = steppedFromY - player.getY();
		data.addProperty("dropped", Math.round(dropped * 10) / 10.0);
		message.append("; now at ").append(where);
		if (player.isInLava()) {
			message.append(", in lava");
		} else if (player.isInWater()) {
			message.append(", in water");
		} else if (player.onGround()) {
			message.append(", standing on ").append(BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(player.getOnPos()).getBlock()));
		} else {
			message.append(", still in the air");
		}
		if (dropped >= 1) {
			message.append(String.format(Locale.ROOT, ", %.1f blocks below where it stepped off", dropped));
		}
		return ActionResult.ok(action.type(), message.toString(), data);
	}

	/** Where the body can stand to step in: beside the block, level with it or one up, on something solid with room for the body. */
	private List<BlockPos> spots(ClientLevel level) {
		List<BlockPos> spots = new ArrayList<>();
		for (Direction side : Direction.Plane.HORIZONTAL) {
			for (int up = 0; up <= 1; up++) {
				BlockPos feet = target.relative(side).above(up);
				if (level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
					&& level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
					&& !level.getBlockState(feet.below()).getCollisionShape(level, feet.below()).isEmpty()
					&& level.getBlockState(feet).getFluidState().isEmpty()) {
					spots.add(feet);
				}
			}
		}
		return spots;
	}

	/** Close enough to step in: within {@link #BESIDE} of the middle of the block, the feet level with it or up to one block above. */
	private boolean beside(LocalPlayer player) {
		Vec3 middle = Vec3.atBottomCenterOf(target);
		double up = player.getY() - target.getY();
		return Math.hypot(player.getX() - middle.x, player.getZ() - middle.z) <= BESIDE + 0.1 && up >= -0.2 && up <= 1.3;
	}

	/** Horizontal distance from the body's middle to the nearest side of the block. */
	private double edgeDistance(LocalPlayer player) {
		double dx = Math.max(Math.max(target.getX() - player.getX(), player.getX() - (target.getX() + 1)), 0);
		double dz = Math.max(Math.max(target.getZ() - player.getZ(), player.getZ() - (target.getZ() + 1)), 0);
		return Math.hypot(dx, dz);
	}

	/** The body's middle is over the block (at the edge with only its side over the block, it still stands where it was). */
	private boolean inCell(LocalPlayer player) {
		return Mth.floor(player.getX()) == target.getX() && Mth.floor(player.getZ()) == target.getZ()
			&& player.getY() < target.getY() + 1.5 && player.getY() > target.getY() - 1;
	}

	private static String dimension(Minecraft mc) {
		return mc.level == null ? "" : mc.level.dimension().identifier().toString();
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		Footing.letGo(false);
		ActionRunner.releaseMovement(mc);
		if (phase == Phase.WALK && runner.navigatorIfReady() != null) {
			runner.navigatorIfReady().cancel();
		}
	}
}
