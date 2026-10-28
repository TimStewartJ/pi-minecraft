package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * collect_block on a crop: harvest the way a farmer does. Only fully grown plants are broken (young ones are left to
 * grow), nearest first; the drops are picked up and a seed from them is planted straight back in the same farmland, so
 * the field stays a field. Stops at {@code count} of the produce, or when no ripe plant is left in the radius.
 */
final class CropTask implements Task {
	/** Crop block, what it is grown for, and what replants it. */
	private record Crop(Item produce, Item seed) {
	}

	private static final Map<Block, Crop> CROPS = Map.of(
		Blocks.WHEAT, new Crop(Items.WHEAT, Items.WHEAT_SEEDS),
		Blocks.CARROTS, new Crop(Items.CARROT, Items.CARROT),
		Blocks.POTATOES, new Crop(Items.POTATO, Items.POTATO),
		Blocks.BEETROOTS, new Crop(Items.BEETROOT, Items.BEETROOT_SEEDS),
		Blocks.NETHER_WART, new Crop(Items.NETHER_WART, Items.NETHER_WART));
	private static final int BREAK_LIMIT_TICKS = 60;
	private static final int GATHER_TICKS = 30;
	private static final int PLANT_LIMIT_TICKS = 40;

	private enum Phase { NEXT, APPROACH, BREAK, GATHER, PLANT }

	private final ActionRunner runner;
	private final AgentAction.CollectBlock action;
	private final Block block;
	private final Crop crop;
	private final Set<BlockPos> skipped = new HashSet<>();
	private Phase phase = Phase.NEXT;
	private int phaseTicks;
	private BlockPos current;
	private Reach reach;
	private int start = -1;
	private int harvested;
	private int replanted;
	private int noSeed;
	private boolean breaking;
	private int plantWalk;

	CropTask(ActionRunner runner, AgentAction.CollectBlock action, Block block) {
		this.runner = runner;
		this.action = action;
		this.block = block;
		this.crop = CROPS.get(block);
	}

	/** What a crop is grown for (wheat for the wheat crop, whose own item is the seeds). */
	static Item produce(Block block) {
		return CROPS.get(block).produce();
	}

	/**
	 * Plants a crop's seed back where it was dug (by hand, with dig_block), as a farmer does; false if there is no seed,
	 * no farmland, or it is out of reach.
	 */
	static boolean replant(Minecraft mc, LocalPlayer player, BlockPos pos, Block block) {
		Crop crop = CROPS.get(block);
		BlockPos soil = pos.below();
		if (crop == null || !mc.level.getBlockState(pos).isAir() || Inventories.count(player, crop.seed()) == 0 || !Reach.inReach(player, soil)
			|| !(mc.level.getBlockState(soil).is(Blocks.FARMLAND) || mc.level.getBlockState(soil).is(Blocks.SOUL_SAND))) {
			return false;
		}
		Inventories.holdInMainHand(mc, player, crop.seed());
		Vec3 hit = BlockUse.faceCenter(soil, Direction.UP);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
		mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, soil, false));
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		return true;
	}

	/** What replants this crop. */
	Item seed() {
		return crop.seed();
	}

	static boolean isCrop(Block block) {
		return CROPS.containsKey(block);
	}

	static boolean ripe(BlockState state) {
		if (state.getBlock() instanceof CropBlock crop) {
			return crop.isMaxAge(state);
		}
		if (state.getBlock() instanceof NetherWartBlock) {
			return state.getValue(NetherWartBlock.AGE) >= NetherWartBlock.MAX_AGE;
		}
		return true;
	}

	/** "4 of 7" growth stages, for messages about young crops. */
	static String growth(BlockState state) {
		if (state.getBlock() instanceof CropBlock crop) {
			return crop.getAge(state) + "/" + crop.getMaxAge();
		}
		if (state.getBlock() instanceof NetherWartBlock) {
			return state.getValue(NetherWartBlock.AGE) + "/" + NetherWartBlock.MAX_AGE;
		}
		return "?";
	}

	private int collected(LocalPlayer player) {
		return Inventories.count(player, crop.produce()) - start;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (start < 0) {
			start = Inventories.count(player, crop.produce());
		}
		phaseTicks++;
		switch (phase) {
			case NEXT -> {
				if (collected(player) >= action.count()) {
					return finish(mc, player, null);
				}
				current = nearestRipe(mc.level, player);
				if (current == null) {
					return finish(mc, player, "no more ripe " + Inventories.id(crop.produce()).replace("minecraft:", "") + " within " + action.radius() + " blocks");
				}
				reach = new Reach(runner, current);
				next(Phase.APPROACH);
			}
			case APPROACH -> {
				switch (reach.tick(mc, player)) {
					case RUNNING -> {
						return null;
					}
					case FAILED -> {
						skipped.add(current);
						next(Phase.NEXT);
					}
					case IN_REACH -> next(Phase.BREAK);
				}
			}
			case BREAK -> {
				BlockState state = mc.level.getBlockState(current);
				if (!state.is(block)) {
					stopBreaking(mc);
					harvested++;
					next(Phase.GATHER);
					return null;
				}
				if (phaseTicks > BREAK_LIMIT_TICKS) {
					stopBreaking(mc);
					skipped.add(current);
					next(Phase.NEXT);
					return null;
				}
				Vec3 center = Vec3.atCenterOf(current);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
				Direction face = ActionRunner.facing(player.getEyePosition().subtract(center));
				if (!breaking) {
					// crops break instantly by hand: keep a good tool out of it
					Inventories.sparePoorTool(player, state);
					mc.gameMode.startDestroyBlock(current, face);
					breaking = true;
				} else {
					mc.gameMode.continueDestroyBlock(current, face);
				}
				player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
			}
			case GATHER -> {
				ItemEntity drop = nearestDrop(mc.level, player);
				if (drop != null && phaseTicks <= GATHER_TICKS) {
					ActionRunner.walkToward(mc, player, drop.position(), 0.2);
					return null;
				}
				ActionRunner.releaseMovement(mc);
				next(Phase.PLANT);
			}
			case PLANT -> {
				if (!Habits.replant) {
					next(Phase.NEXT);
					return null;
				}
				BlockPos soil = current.below();
				if (!mc.level.getBlockState(current).isAir()) {
					// replanted (or something else grew there)
					if (mc.level.getBlockState(current).is(block)) {
						replanted++;
					}
					next(Phase.NEXT);
					return null;
				}
				if (phaseTicks > PLANT_LIMIT_TICKS) {
					next(Phase.NEXT);
					return null;
				}
				if (phaseTicks == 1) {
					if (Inventories.count(player, crop.seed()) == 0) {
						noSeed++;
						next(Phase.NEXT);
						return null;
					}
					if (!Reach.inReach(player, soil) && ++plantWalk < 100) {
						ActionRunner.walkToward(mc, player, Vec3.atBottomCenterOf(current), 1.5);
						phaseTicks = 0;
						return null;
					}
					plantWalk = 0;
					ActionRunner.releaseMovement(mc);
					Inventories.holdInMainHand(mc, player, crop.seed());
					Vec3 hit = BlockUse.faceCenter(soil, Direction.UP);
					player.lookAt(EntityAnchorArgument.Anchor.EYES, hit);
					mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, soil, false));
					player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
				}
			}
		}
		return null;
	}

	private BlockPos nearestRipe(ClientLevel level, LocalPlayer player) {
		List<BlockPos> ripe = new ArrayList<>(Observer.nearest(level, player, state -> state.is(block) && ripe(state), action.radius(), 64));
		ripe.removeIf(skipped::contains);
		return ripe.stream().min(Comparator.comparingDouble(pos -> pos.distToCenterSqr(player.position()))).orElse(null);
	}

	private ItemEntity nearestDrop(ClientLevel level, LocalPlayer player) {
		ItemEntity best = null;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(current).inflate(3), ItemEntity::isAlive)) {
			Item kind = item.getItem().getItem();
			if ((kind == crop.produce() || kind == crop.seed()) && (best == null || item.distanceToSqr(player) < best.distanceToSqr(player))) {
				best = item;
			}
		}
		return best;
	}

	private ActionResult finish(Minecraft mc, LocalPlayer player, String why) {
		ActionRunner.releaseMovement(mc);
		int collected = collected(player);
		int young = Observer.nearest(mc.level, player, state -> state.is(block) && !ripe(state), action.radius(), 256).size();
		JsonObject data = new JsonObject();
		data.addProperty("item", Inventories.id(crop.produce()));
		data.addProperty("collected", collected);
		data.addProperty("harvested", harvested);
		data.addProperty("replanted", replanted);
		data.addProperty("stillGrowing", young);
		String message = "harvested " + harvested + " ripe " + Inventories.id(crop.produce()).replace("minecraft:", "") + " plants (+" + collected + " "
			+ Inventories.id(crop.produce()) + "), replanted " + replanted + (noSeed > 0 ? " (" + noSeed + " spots had no seed to replant)" : "")
			+ (young > 0 ? "; " + young + " still growing" : "");
		if (harvested == 0) {
			return ActionResult.fail(action.type(), (why == null ? "nothing harvested" : why) + (young > 0 ? "; " + young + " plants are still growing (bone meal speeds them up)" : ""), data);
		}
		return ActionResult.ok(action.type(), collected < action.count() && why != null ? message + " (" + why + ")" : message, data);
	}

	private void stopBreaking(Minecraft mc) {
		if (breaking) {
			mc.gameMode.stopDestroyBlock();
			breaking = false;
		}
	}

	private void next(Phase next) {
		phase = next;
		phaseTicks = 0;
	}

	@Override
	public void stop(Minecraft mc) {
		stopBreaking(mc);
		if (reach != null) {
			reach.stop(mc);
		}
		ActionRunner.releaseMovement(mc);
	}
}
