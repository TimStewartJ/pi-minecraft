package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import java.util.Locale;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Where a walk that did not get there stopped, for its result: the position, how far it is from where the walk started
 * and from the goal, and what is in the way on the straight line toward the goal as far as a player would look (a wall,
 * a drop, lava, the goal far up or down). Facts only; what to do about them is the agent's call.
 */
final class WayAhead {
	/** Blocks looked ahead toward the goal. */
	private static final int LOOK = 6;
	/** Deepest drop measured; deeper ones are "more than" this. */
	private static final int DEEPEST = 24;

	private WayAhead() {
	}

	/** {@code position}, {@code distanceMoved}, {@code distanceLeft} and, when it can tell, {@code inTheWay}. */
	static JsonObject progress(ClientLevel level, LocalPlayer player, Vec3 start, Vec3 goal) {
		JsonObject json = new JsonObject();
		json.add("position", ActionRunner.vec(player.position()));
		json.addProperty("distanceMoved", Math.round(player.position().distanceTo(start) * 10) / 10.0);
		json.addProperty("distanceLeft", Math.round(player.position().distanceTo(goal) * 10) / 10.0);
		String blocked = inTheWay(level, player, goal);
		if (blocked != null) {
			json.addProperty("inTheWay", blocked);
		}
		return json;
	}

	/** "stopped at 12 64 -3, 18 blocks from where it started and 12 from the goal; toward the goal: stone in the way at 13 64 -3". */
	static String describe(JsonObject progress) {
		JsonObject at = progress.getAsJsonObject("position");
		String text = String.format(Locale.ROOT, "stopped at %d %d %d, %.0f blocks from where it started and %.0f from the goal",
			Mth.floor(at.get("x").getAsDouble()), Mth.floor(at.get("y").getAsDouble()), Mth.floor(at.get("z").getAsDouble()),
			progress.get("distanceMoved").getAsDouble(), progress.get("distanceLeft").getAsDouble());
		return progress.has("inTheWay") ? text + "; toward the goal: " + progress.get("inTheWay").getAsString() : text;
	}

	/** What stops a walk along the straight line from the player toward {@code goal}; null when that way looks walkable. */
	static String inTheWay(ClientLevel level, LocalPlayer player, Vec3 goal) {
		Vec3 from = player.position();
		Vec3 flat = new Vec3(goal.x - from.x, 0, goal.z - from.z);
		double length = flat.length();
		int y = Mth.floor(from.y + 0.01);
		if (length >= 1) {
			Vec3 dir = flat.scale(1 / length);
			int lastX = player.blockPosition().getX();
			int lastZ = player.blockPosition().getZ();
			for (double step = 0.5; step <= Math.min(LOOK, length + 0.5); step += 0.5) {
				Vec3 at = from.add(dir.scale(step));
				BlockPos feet = BlockPos.containing(at.x, y, at.z);
				if (feet.getX() == lastX && feet.getZ() == lastZ) {
					continue;
				}
				lastX = feet.getX();
				lastZ = feet.getZ();
				for (BlockPos pos : new BlockPos[] {feet, feet.above()}) {
					String hazard = hazard(level, pos);
					if (hazard != null) {
						return hazard + " at " + where(pos);
					}
				}
				if (solid(level, feet)) {
					if (!solid(level, feet.above()) && !solid(level, feet.above(2)) && !solid(level, player.blockPosition().above(2))) {
						// a step up
						y++;
						continue;
					}
					int high = 1;
					while (high < 3 && solid(level, feet.above(high))) {
						high++;
					}
					return name(level, feet) + " in the way at " + where(feet) + (high >= 3 ? " (3 or more blocks high)" : " (no room to step up)");
				}
				if (solid(level, feet.above())) {
					return name(level, feet.above()) + " at head height at " + where(feet.above());
				}
				int drop = 0;
				BlockPos below = feet.below();
				while (drop <= DEEPEST && !solid(level, below) && level.getBlockState(below).getFluidState().isEmpty()) {
					drop++;
					below = below.below();
				}
				String hazard = hazard(level, below);
				if (hazard != null) {
					return hazard + (drop > 0 ? " " + drop + " blocks down" : "") + " at " + where(below);
				}
				if (drop > Footing.SAFE_DROP) {
					return (drop > DEEPEST ? "a drop of more than " + DEEPEST + " blocks" : "a " + drop + "-block drop") + " at " + where(feet);
				}
				y -= drop;
			}
		}
		if (length < LOOK) {
			double rise = goal.y - from.y;
			if (rise > 1.5) {
				return "the goal is " + Math.round(rise) + " blocks up";
			}
			if (rise < -Footing.SAFE_DROP - 0.5) {
				return "the goal is " + Math.round(-rise) + " blocks down";
			}
		}
		return null;
	}

	private static boolean solid(ClientLevel level, BlockPos pos) {
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	private static String hazard(ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (state.getFluidState().is(FluidTags.LAVA)) {
			return "lava";
		}
		String id = name(level, pos);
		return id.equals("fire") || id.equals("soul_fire") || id.equals("magma_block") || id.equals("powder_snow") ? id.replace('_', ' ') : null;
	}

	private static String name(ClientLevel level, BlockPos pos) {
		return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath();
	}

	private static String where(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}
}
