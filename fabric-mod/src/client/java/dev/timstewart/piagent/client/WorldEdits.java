package dev.timstewart.piagent.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;

/**
 * The public face of the mod's block-edit hooks for its mixin (which lives in another package): the areas guard for
 * breaking, and placements made by pathfinding while it digs a way out (footholds), which go on the litter list once the
 * server has them. Client thread.
 */
public final class WorldEdits {
	private record Pending(BlockPos at, Block block, int tick) {
	}

	private static final int CONFIRM_TICKS = 5;
	private static final List<Pending> pending = new ArrayList<>();
	private static int clock;
	/** Whether the spot in front of the clicked face was free just before the click (a placement can only go there). */
	private static boolean besideWasFree;

	private WorldEdits() {
	}

	public static boolean mayBreak(BlockPos pos) {
		return Areas.mayBreak(pos);
	}

	public static void beforeUse(BlockHitResult hit) {
		Minecraft mc = Minecraft.getInstance();
		besideWasFree = mc.level != null && mc.level.getBlockState(hit.getBlockPos().relative(hit.getDirection())).canBeReplaced();
	}

	/** A use of an item on a block went through: a block placed by pathfinding is checked for a few ticks, then listed. */
	public static void used(BlockHitResult hit) {
		Minecraft mc = Minecraft.getInstance();
		Navigator nav = PiAgentClient.runner().navigatorIfReady();
		if (!besideWasFree || mc.player == null || !(nav instanceof BaritoneNavigator baritone) || !baritone.diggingOut()
			|| !(mc.player.getMainHandItem().getItem() instanceof BlockItem item)) {
			return;
		}
		pending.add(new Pending(hit.getBlockPos().relative(hit.getDirection()).immutable(), item.getBlock(), clock));
	}

	static void tick(Minecraft mc) {
		clock++;
		if (pending.isEmpty() || mc.level == null) {
			return;
		}
		Litter litter = PiAgentClient.litter();
		pending.removeIf(entry -> {
			if (clock - entry.tick < CONFIRM_TICKS) {
				return false;
			}
			if (litter != null && mc.level.getBlockState(entry.at).is(entry.block)) {
				litter.add(mc.level, entry.at, entry.block, "pathfinding foothold");
			}
			return true;
		});
	}
}
