package dev.timstewart.piagent.client;

import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import java.util.Optional;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.Vec3;

/**
 * activate_block: walk into reach and right-click the block (doors, levers, buttons, beds...), holding a named item
 * first if given: a hoe tills, seeds plant, bone meal grows, flint and steel lights. When the click does nothing with
 * the block (a bucket on water), the item is used as the use key would (buckets aim at what the player looks at). If a
 * container screen opens it is closed again: moving items is what the container actions are for. A tool's click that a
 * shield in the off hand holds back is made again sneaking, as a player does ({@link BlockUse.SneakClick}).
 */
final class ActivateTask implements Task {
	private static final int SETTLE_TICKS = 4;

	private final AgentAction.ActivateBlock action;
	private final ActionRunner runner;
	private final BlockPos target;
	private final Reach reach;
	/** Emptying a bucket of water or lava (null otherwise): where to stand so its spread does not reach the body. */
	private Pour pour;
	private Item pourBucket;
	private boolean pourChecked;
	/** Filling an empty bucket or bottle from a source (null otherwise): where to stand so the surface is in reach and sight. */
	private Fill fill;
	private InteractionResult result;
	private String before;
	private Item item;
	private int heldBefore;
	private String usedItem;
	private boolean usedInAir;
	private int settleTicks;
	/** When the click was made: an action bar message after it is the game's answer to it (a bed's refusal). */
	private long clickedAt;
	/** The click was on a bed (it may be gone afterwards: beds explode outside the Overworld). */
	private boolean clickedBed;
	private String bedName = "bed";
	private BlockPos bedHead;
	/** How long to wait for the server to put the player in a bed (or say why not). */
	private static final int BED_TICKS = 40;
	/** Once asleep, how long to wait for the server's word on how many must sleep (it never comes in single player). */
	private static final int SLEEP_NOTICE_TICKS = 10;
	private int asleepTicks;
	/** How long to wait by a bed for the doors it came through to be shut ({@link Doors}) before lying down. */
	private static final int DOORS_TICKS = 30;
	private int doorsTicks;
	/** A tool's click held back by the shield in the off hand, made again sneaking (null otherwise). */
	private BlockUse.SneakClick sneakClick;
	private boolean sneaked;
	private Direction clickedFace;
	/** Used as the use key (the click did nothing with the block): what that sent flying, watched until the deadline. */
	private Flights flights;
	private boolean flightsDone;
	private final long watchDeadlineMs;

	ActivateTask(ActionRunner runner, AgentAction.ActivateBlock action) {
		this.runner = runner;
		this.action = action;
		this.target = new BlockPos(action.position().x(), action.position().y(), action.position().z());
		// the game lets a player into a bed only from within about 3 blocks of it, closer than arm's reach
		Minecraft mc = Minecraft.getInstance();
		boolean bed = mc.level != null && mc.level.getBlockState(target).getBlock() instanceof net.minecraft.world.level.block.BedBlock;
		this.reach = bed ? new Reach(runner, target, BED_FEET_RANGE) : new Reach(runner, target);
		this.watchDeadlineMs = System.currentTimeMillis() + Math.max(0, action.timeoutMs() - 2_000);
	}

	private static final double BED_FEET_RANGE = 2;

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		if (result == null) {
			if (mc.level.getBlockState(target).isAir()) {
				return ActionResult.fail(action.type(), "there is no block at " + target.toShortString());
			}
			if (action.item() != null && item == null) {
				Optional<Item> resolved = Inventories.resolveItem(action.item());
				if (resolved.isEmpty()) {
					return ActionResult.fail(action.type(), "unknown item " + action.item());
				}
				item = resolved.get();
				if (!Inventories.holdInMainHand(mc, player, item)) {
					return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " in the inventory");
				}
			}
			if (!pourChecked) {
				// a bucket of water or lava: where it will spread decides where to stand
				pourChecked = true;
				pour = Pour.of(mc.level, player, target, action.face() == null ? null : Direction.byName(action.face()));
				pourBucket = player.getMainHandItem().getItem();
				// an empty bucket on a source: where its surface is in reach and sight decides where to stand
				fill = Fill.of(mc.level, target, player.getMainHandItem().getItem());
			}
			if (action.direct() && (fill != null || pour != null)) {
				return ActionResult.fail(action.type(), "direct: filling or pouring can require repositioning");
			}
			if (pour != null && !pour.placeBody(mc, player, runner)) {
				return null;
			}
			if (pour != null && pour.failure() != null) {
				return ActionResult.fail(action.type(), pour.failure(), pour.refusalData());
			}
			if (fill != null && !fill.placeBody(mc, player, runner)) {
				return null;
			}
			if (fill != null && fill.failure() != null) {
				return ActionResult.fail(action.type(), fill.failure());
			}
			if (action.direct() && !reach.closeEnough(player)) {
				return ActionResult.fail(action.type(), "direct: too far from the bed to use it " + Reach.shortBy(player, target));
			}
			switch (action.direct() || fill != null ? Reach.Status.IN_REACH : reach.tick(mc, player)) {
				case RUNNING -> {
					return null;
				}
				case FAILED -> {
					return ActionResult.fail(action.type(), reach.failure());
				}
				case IN_REACH -> {
					mc.options.keyShift.setDown(false);
					Inventories.closeContainer(player);
					if (!action.direct() && mc.level.getBlockState(target).getBlock() instanceof net.minecraft.world.level.block.BedBlock
						&& !Doors.openBehind(mc.level, player).isEmpty() && doorsTicks++ < DOORS_TICKS) {
						return null;
					}
					if (item != null && !player.getMainHandItem().is(item) && !Inventories.holdInMainHand(mc, player, item)) {
						return ActionResult.fail(action.type(), "no " + Inventories.id(item) + " in the inventory");
					}
					// a bucket empties where its ray from the eyes goes: the aim from where the body is now, or not at all
					Vec3 pourAim = pour == null ? null : pour.aimAtClick(mc.level, player);
					if (pour != null && pour.failure() != null) {
						return ActionResult.fail(action.type(), pour.failure(), pour.refusalData());
					}
					if (pour != null && pourAim == null) {
						return null;
					}
					before = mc.level.getBlockState(target).toString();
					usedItem = player.getMainHandItem().isEmpty() ? null : Inventories.id(player.getMainHandItem().getItem());
					heldBefore = item == null ? 0 : Inventories.count(player, item);
					Direction face = action.face() == null ? null : Direction.byName(action.face());
					Vec3 aim = pourAim;
					if (action.direct()) {
						var hit = Reach.directHit(mc.level, player, target, face);
						if (hit == null) return ActionResult.fail(action.type(), Reach.directMiss(mc.level, player, target, face));
						face = hit.getDirection();
						aim = hit.getLocation();
					} else {
						face = pour != null ? pour.face : face == null ? BlockUse.visibleFace(mc.level, player, target) : face;
					}
					if (pour != null) {
						pour.beforeClick(mc.level, player);
					}
					clickedAt = System.currentTimeMillis();
					if (mc.level.getBlockState(target).getBlock() instanceof net.minecraft.world.level.block.BedBlock) {
						clickedBed = true;
						net.minecraft.world.level.block.state.BlockState bed = mc.level.getBlockState(target);
						bedName = BuiltInRegistries.BLOCK.getKey(bed.getBlock()).getPath().replace('_', ' ');
						bedHead = bed.getValue(net.minecraft.world.level.block.BedBlock.PART) == net.minecraft.world.level.block.state.properties.BedPart.HEAD ? target
							: target.relative(bed.getValue(net.minecraft.world.level.block.BedBlock.FACING));
					}
					result = aim != null ? BlockUse.use(mc, player, target, face, aim) : BlockUse.use(mc, player, target, face);
					clickedFace = face;
					if (result instanceof InteractionResult.Success) Doors.used(target, mc.level.getBlockState(target));
					if (action.direct()) return null;
					if (result instanceof InteractionResult.Pass && BlockUse.shieldHoldsBack(mc.level, player, target, face)) {
						sneakClick = new BlockUse.SneakClick(mc, target, face, BlockUse.faceCenter(target, face));
						return null;
					}
					if (result instanceof InteractionResult.Pass && usedItem != null) {
						// nothing happened with the block: use the item where the player looks (a bucket on water), on a
						// source at its surface, since the look at the block's face can pass over it
						Vec3 surface = BlockUse.sourceAim(mc.level, player, target);
						if (surface != null) {
							player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, surface);
						}
						flights = Flights.watch(mc.level, player, watchDeadlineMs);
						result = mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
						usedInAir = true;
					}
					return null;
				}
			}
		}
		if (sneakClick != null) {
			InteractionResult again = sneakClick.tick(mc, player);
			if (again == null) {
				return null;
			}
			result = again;
			sneakClick = null;
			sneaked = true;
			return null;
		}
		boolean nothingDone = result instanceof InteractionResult.Fail || result instanceof InteractionResult.Pass;
		if (flights != null && !flightsDone && !nothingDone) {
			flightsDone = flights.tick(mc.level, player);
		}
		if (++settleTicks < SETTLE_TICKS || (flights != null && !flightsDone && !nothingDone)) {
			return null;
		}
		// a bed: the answer is whether the server put the player in it, or what it said instead
		if (clickedBed && !usedInAir) {
			if (player.isSleeping()) {
				// the server says how the night stands as it puts the player in bed; give its word a moment to arrive
				GameEvents.SleepNotice sleep = GameEvents.sleepSince(clickedAt);
				if (sleep == null && ++asleepTicks < SLEEP_NOTICE_TICKS) {
					return null;
				}
				JsonObject data = new JsonObject();
				data.addProperty("sleeping", true);
				data.addProperty("time", Math.floorMod(mc.level.getDefaultClockTime(), 24_000L));
				SpawnBed.set(mc.level, player.getSleepingPos().orElse(bedHead), true);
				String said;
				if (sleep != null) {
					data.add("sleep", sleep.json());
					said = "; " + sleep.describe();
				} else {
					String other = GameEvents.overlaySince(clickedAt);
					said = other == null ? "; the game said nothing about how many players must sleep" : " (the game says: " + other + ")";
				}
				return ActionResult.ok(action.type(), "lying in the " + bedName + " at " + target.toShortString() + ", asleep" + said, data);
			}
			if (!(mc.level.getBlockState(target).getBlock() instanceof net.minecraft.world.level.block.BedBlock)) {
				return ActionResult.fail(action.type(), "the " + bedName + " exploded when used: beds blow up outside the Overworld");
			}
			String refused = GameEvents.bedRefusalSince(clickedAt);
			if (refused == null && settleTicks < BED_TICKS) {
				return null;
			}
			refused = refused == null ? "the game gave no reason" : refused + notDarkYet(mc);
			if (GameEvents.spawnSetSince(clickedAt)) {
				// lying down sets the respawn point even when the game will not let it sleep (by day)
				SpawnBed.set(mc.level, bedHead, false);
				return ActionResult.fail(action.type(), "did not lie down in the " + bedName + ": " + refused + "; the game set your respawn point at this bed");
			}
			return ActionResult.fail(action.type(), "did not lie down in the " + bedName + ": " + refused);
		}
		JsonObject data = new JsonObject();
		data.add("activated", Observer.block(mc.level, target));
		data.addProperty("result", BlockUse.describe(result));
		data.addProperty("stateChanged", !before.equals(mc.level.getBlockState(target).toString()));
		if (usedItem != null) {
			data.addProperty("usedItem", usedItem);
			data.addProperty("usedAsUseKey", usedInAir);
			if (sneaked) {
				data.addProperty("sneaked", true);
			}
			data.addProperty("nowHolding", player.getMainHandItem().isEmpty() ? "nothing" : Inventories.id(player.getMainHandItem().getItem()));
			if (item != null) {
				data.addProperty("itemsUsed", heldBefore - Inventories.count(player, item));
			}
		}
		String message = (usedItem == null ? "used " : "used " + usedItem + " on ") + BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(target).getBlock());
		if (result instanceof InteractionResult.Fail || (result instanceof InteractionResult.Pass && !data.get("stateChanged").getAsBoolean())) {
			net.minecraft.world.level.block.state.BlockState now = mc.level.getBlockState(target);
			String hint = now.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop && crop.isMaxAge(now) ? "; it is fully grown: harvest it with collect_block (which replants it)" : "";
			if (usedItem != null && usedItem.endsWith("bucket") && !now.getFluidState().isEmpty() && !now.getFluidState().isSource()) {
				hint = "; that is flowing " + BuiltInRegistries.FLUID.getKey(now.getFluidState().getType()).getPath().replace("flowing_", "")
					+ ", not a source: a bucket only fills from a source block (find_block with source: true)";
			}
			if (result instanceof InteractionResult.Pass && hint.isEmpty()) {
				hint = BlockUse.toolPassed(mc.level, player, target, clickedFace, sneaked);
			}
			return ActionResult.fail(action.type(), message + ": nothing happened (" + BlockUse.describe(result) + ")" + hint, data);
		}
		if (player.containerMenu != player.inventoryMenu) {
			data.addProperty("openedMenu", String.valueOf(BuiltInRegistries.MENU.getKey(player.containerMenu.getType())));
			player.closeContainer();
			message += " (it opened a container screen, which was closed again; use the container tools to move items)";
		}
		if (pour != null && !player.getMainHandItem().is(pourBucket)) {
			// the bucket was emptied: where the liquid went, and whether its spread can reach the body
			message += "; " + pour.report(mc.level, player, data);
		}
		if (data.get("stateChanged").getAsBoolean()) {
			String state = Changes.stateString(mc.level.getBlockState(target));
			data.addProperty("state", state);
			message += "; it is now " + state;
		}
		if (sneaked) {
			message += " (sneaking for the click: with " + Inventories.id(player.getOffhandItem().getItem()) + " in the off hand a tool changes a block only so)";
		}
		if (flights != null && flights.any()) {
			data.add("flew", flights.json());
			message += "; " + flights.describe();
		}
		return ActionResult.ok(action.type(), message, data);
	}

	/** Clear weather: the time of day from which it is dark enough for a bed (the overworld). */
	private static final long DARK_FROM = 12_542;

	/**
	 * Refused while it is not dark outside where there is a day: the time, and when it gets dark in clear weather, also
	 * in seconds (live, Dobby 11-17: beds tried 6 times before dark with only the clock to go on).
	 */
	private static String notDarkYet(Minecraft mc) {
		if (mc.level == null || mc.level.dimensionType().hasFixedTime() || mc.level.isDarkOutside()) {
			return "";
		}
		long time = Math.floorMod(mc.level.getDefaultClockTime(), 24_000L);
		// the clock moves one a tick, at the server's tick rate (20 a second unless changed)
		long seconds = Math.round(Math.floorMod(DARK_FROM - time, 24_000L) / (double) mc.level.tickRateManager().tickrate());
		return " (it is not dark yet: time " + time + " of 24000; in clear weather it gets dark at " + DARK_FROM + ", about " + seconds + " s from now)";
	}

	@Override
	public void stop(Minecraft mc) {
		reach.stop(mc);
		if (sneakClick != null) {
			sneakClick.stop(mc);
		}
		if (pour != null) {
			pour.stop(mc, runner);
		}
		if (fill != null) {
			fill.stop(mc, runner);
		}
	}
}
