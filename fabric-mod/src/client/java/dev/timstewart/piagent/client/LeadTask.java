package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * move_to with animals on the bot's lead, walked as a player leads them: at a walk (no sprinting), stopping when one
 * falls behind and going on once they are close again, turning back for one that does not come (caught on a fence
 * corner, say), and staying by a door or gate it opened until they are through, so that {@link Doors} can shut it
 * behind them. A lead that comes off near the bot is tied again with a lead carried (or the one it dropped). The
 * result says where each animal ended up and what holds its lead. Leashes snap at 12 blocks; the animal follows by
 * itself within 6. Client thread.
 */
final class LeadTask implements Task {
	/** Stop when an animal is further behind than this; go on once all are within {@link #GO_AT} (they settle about 3.5 off). */
	private static final double WAIT_AT = 5.5;
	private static final double GO_AT = 4;
	/** Turn back at once for an animal this far off (the lead snaps at 12). */
	private static final double TURN_BACK_AT = 8.5;
	/** Waiting this long without an animal coming any closer: turn back for it. */
	private static final int STUCK_TICKS = 60;
	private static final int MAX_TURN_BACKS = 6;
	private static final int BACK_LIMIT_TICKS = 300;
	/** Blocks beyond a door or gate held open to stand while the animals come through: they stop about 3.5 short of the bot. */
	private static final int PULL = 5;
	/** A door or gate held open this far off when they are all through is gone back to and shut (within this long). */
	private static final double SHUT_RADIUS = 10;
	private static final int SHUT_LIMIT_TICKS = 200;
	/** Holding a gate this long without them all through: turn back for the one behind. */
	private static final int GATE_LIMIT_TICKS = 400;
	/** After arriving, how long it waits for the animals to come up and a gate to be shut. */
	private static final int SETTLE_LIMIT_TICKS = 200;
	/** A loose animal within this is tied again (a lead carried, or the dropped one lying by it). */
	private static final double RETIE_RANGE = 10;
	private static final int RETIE_LIMIT_TICKS = 400;
	private static final int RETIE_TRIES = 3;
	/** Ticks a lead is seen off before deciding what to do. */
	private static final int LOOSE_SETTLE_TICKS = 10;
	/** Leashed mobs further than this are not the bot's to lead (the lead would have snapped). */
	private static final double HERD_RADIUS = 16;

	private enum Phase { WALK, WAIT, GATE, SHUT, BACK, RETIE }

	private record Member(int id, String type) {
	}

	private final ActionRunner runner;
	private final AgentAction.MoveTo action;
	private final BlockPos goal;
	private final Vec3 start;
	private final Map<Integer, Member> herd = new LinkedHashMap<>();
	private final List<BlockPos> gates = new ArrayList<>();
	private Phase phase = Phase.WALK;
	private int phaseTicks;
	private boolean navStarted;
	private boolean arrived;
	private double nearest;
	private int stuckTicks;
	private int turnBacks;
	private int retied;
	private Member loose;
	private BlockPos backTo;
	private int retieTries;
	private boolean retieClicked;
	/** Holding a gate: standing right by it for a while (else {@link #PULL} on). */
	private boolean gateNear;
	private int looseTicks;

	LeadTask(ActionRunner runner, AgentAction.MoveTo action, LocalPlayer player, List<Entity> animals) {
		this.runner = runner;
		this.action = action;
		this.goal = ActionRunner.toBlockPos(action.position());
		this.start = player.position();
		for (Entity animal : animals) {
			herd.put(animal.getId(), new Member(animal.getId(), EntityType.getKey(animal.getType()).getPath()));
		}
	}

	/** Mobs (and anything else leashable) on the player's own lead, nearest first. */
	static List<Entity> herd(ClientLevel level, LocalPlayer player) {
		List<Entity> found = level.getEntities((Entity)null, player.getBoundingBox().inflate(HERD_RADIUS),
			entity -> entity.isAlive() && entity instanceof Leashable leashable && leashable.getLeashHolder() == player);
		found.sort(java.util.Comparator.comparingDouble(entity -> entity.distanceToSqr(player)));
		return found;
	}

	@Override
	public ActionResult tick(Minecraft mc, LocalPlayer player) {
		phaseTicks++;
		Navigator nav = runner.navigator();
		ClientLevel level = mc.level;
		List<Entity> held = new ArrayList<>();
		boolean anyLoose = false;
		for (Member member : herd.values()) {
			Entity animal = level.getEntity(member.id());
			if (animal == null || !animal.isAlive()) {
				return stopped(mc, player, "the " + member.type() + " (" + member.id() + ") " + (animal == null ? "is out of sight" : "died"));
			}
			if (((Leashable)animal).getLeashHolder() == player) {
				held.add(animal);
			} else if (phase != Phase.RETIE) {
				// the lead's going reaches the client before where the animal went (a snap far off): a moment to see
				anyLoose = true;
				if (looseTicks < LOOSE_SETTLE_TICKS) {
					continue;
				}
				if (!retiable(level, player, animal)) {
					boolean carried = Inventories.count(player, Items.LEAD) > 0;
					return stopped(mc, player, "the lead came off the " + member.type() + " (" + member.id() + "): it is loose " + Math.round(animal.distanceTo(player))
						+ " blocks away" + (animal.distanceTo(player) > RETIE_RANGE ? "" : carried ? "" : " and no lead is carried to tie it again"));
				}
				loose = member;
				retieTries = 0;
				next(nav, Phase.RETIE);
			}
		}
		looseTicks = anyLoose ? looseTicks + 1 : 0;
		Entity farthest = null;
		double far = 0;
		for (Entity animal : held) {
			double distance = ((Leashable)animal).leashDistanceTo(player);
			if (farthest == null || distance > far) {
				farthest = animal;
				far = distance;
			}
		}
		BlockPos gate = Doors.heldOpen(level, player);
		if (gate != null && !gates.contains(gate)) {
			gates.add(gate);
		}
		switch (phase) {
			case WALK -> {
				if (gate != null) {
					next(nav, Phase.GATE);
					return null;
				}
				if (far > WAIT_AT) {
					next(nav, Phase.WAIT);
					return null;
				}
				if (!navStarted) {
					navStarted = true;
					nav.leading(true);
					nav.goTo(goal, action.range());
					return null;
				}
				Navigator.State state = nav.poll();
				if (state.phase() == Navigator.Phase.FAILED) {
					return stopped(mc, player, state.message());
				}
				if (state.phase() == Navigator.Phase.DONE) {
					arrived = true;
					next(nav, Phase.WAIT);
				}
			}
			case WAIT -> {
				if (gate != null) {
					next(nav, Phase.GATE);
					return null;
				}
				if (far < nearest - 0.3) {
					nearest = far;
					stuckTicks = 0;
				} else {
					stuckTicks++;
				}
				boolean together = far <= GO_AT;
				if (arrived && together && Doors.openBehind(level, player).isEmpty() || arrived && phaseTicks > SETTLE_LIMIT_TICKS && far <= GO_AT) {
					return arrived(mc, player);
				}
				boolean stuck = stuckTicks > STUCK_TICKS;
				if (!arrived && (together || stuck && far <= WAIT_AT)) {
					// close enough, or one that stopped short: walking on shows whether it follows
					next(nav, Phase.WALK);
				} else if (farthest != null && (far > TURN_BACK_AT || stuck && far > (arrived ? GO_AT : WAIT_AT))) {
					return turnBack(mc, player, nav, farthest, far);
				}
			}
			case GATE -> {
				if (gate == null) {
					// all through: shut it behind them (from within reach), then on to the goal
					arrived = false;
					next(nav, Doors.toShut(level, player, SHUT_RADIUS) != null ? Phase.SHUT : Phase.WAIT);
					return null;
				}
				if (far < nearest - 0.3) {
					nearest = far;
					stuckTicks = 0;
				} else if (++stuckTicks > STUCK_TICKS) {
					// none coming (two side by side in the opening hold each other against the fence): step up to the
					// gate, so they back off it, then out again for them to come one after the other
					gateNear = !gateNear;
					PiAgentClient.LOG.info("pi-agent: animals on the lead not coming through {}; standing {} it", gate.toShortString(), gateNear ? "by" : "on from");
					navStarted = false;
					nearest = Double.MAX_VALUE;
					stuckTicks = 0;
				}
				if (!navStarted) {
					navStarted = true;
					BlockPos spot = pullSpot(level, player, gate, gateNear ? 1 : PULL);
					if (spot != null && !spot.equals(player.blockPosition())) {
						nav.leading(true);
						nav.goTo(spot, 0.5);
					}
				} else if (nav.poll().phase() != Navigator.Phase.RUNNING) {
					nav.cancel();
				}
				if (far > TURN_BACK_AT || phaseTicks > GATE_LIMIT_TICKS) {
					return turnBack(mc, player, nav, farthest, far);
				}
			}
			case SHUT -> {
				BlockPos open = Doors.toShut(level, player, SHUT_RADIUS);
				if (open == null || phaseTicks > SHUT_LIMIT_TICKS) {
					// within reach: Doors shuts it
					next(nav, Phase.WAIT);
				} else if (!navStarted) {
					navStarted = true;
					nav.leading(true);
					nav.goTo(open, 2);
				} else if (nav.poll().phase() != Navigator.Phase.RUNNING) {
					next(nav, Phase.WAIT);
				}
			}
			case BACK -> {
				Navigator.State state = nav.poll();
				if (far <= GO_AT || state.phase() != Navigator.Phase.RUNNING || phaseTicks > BACK_LIMIT_TICKS) {
					next(nav, Phase.WAIT);
				} else if (farthest != null && farthest.blockPosition().distSqr(backTo) > 9) {
					backTo = farthest.blockPosition();
					nav.goTo(backTo, 1);
				}
			}
			case RETIE -> {
				return retie(mc, player, nav);
			}
		}
		return null;
	}

	/** Walking back to an animal that does not come, to lead it on from beside it; at most {@link #MAX_TURN_BACKS} times. */
	private ActionResult turnBack(Minecraft mc, LocalPlayer player, Navigator nav, Entity farthest, double far) {
		if (farthest == null) {
			next(nav, Phase.WAIT);
			return null;
		}
		if (turnBacks >= MAX_TURN_BACKS) {
			return stopped(mc, player, String.format(Locale.ROOT, "the %s does not follow: it stays %.0f blocks behind at %s after turning back for it %d times",
				EntityType.getKey(farthest.getType()).getPath(), far, farthest.blockPosition().toShortString(), turnBacks));
		}
		turnBacks++;
		PiAgentClient.LOG.info("pi-agent: turning back for the {} at {}, {} blocks behind", EntityType.getKey(farthest.getType()).getPath(), farthest.blockPosition().toShortString(), Math.round(far));
		arrived = false;
		backTo = farthest.blockPosition();
		next(nav, Phase.BACK);
		nav.leading(true);
		nav.goTo(backTo, 1);
		return null;
	}

	/**
	 * Where to stand to draw animals through a door or gate it is through: in line with it, {@code blocks} on (or
	 * nearer), so the way to the bot goes through the opening and not into the fence beside it; null if there is no
	 * room to stand there.
	 */
	private static BlockPos pullSpot(ClientLevel level, LocalPlayer player, BlockPos gate, int blocks) {
		BlockState state = level.getBlockState(gate);
		if (!state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
			return null;
		}
		Direction.Axis axis = state.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis();
		double middle = axis.choose(gate.getX(), gate.getY(), gate.getZ()) + 0.5;
		Direction away = Direction.fromAxisAndDirection(axis, axis.choose(player.getX(), player.getY(), player.getZ()) > middle
			? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE);
		for (int k = blocks; k >= 1; k--) {
			BlockPos spot = gate.relative(away, k);
			if (standable(level, spot)) {
				return spot;
			}
		}
		return null;
	}

	/** Room for feet and head at {@code pos}, and ground under it. */
	private static boolean standable(ClientLevel level, BlockPos pos) {
		return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty() && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
			&& !level.getBlockState(pos.below()).getCollisionShape(level, pos.below()).isEmpty();
	}

	/** Whether a loose animal can be tied again: near, with a lead carried or lying by it. */
	private static boolean retiable(ClientLevel level, LocalPlayer player, Entity animal) {
		if (animal.distanceTo(player) > RETIE_RANGE || !(animal instanceof Leashable leashable) || leashable.isLeashed() || !leashable.canBeLeashed()) {
			return false;
		}
		return Inventories.count(player, Items.LEAD) > 0 || droppedLead(level, animal) != null;
	}

	private static ItemEntity droppedLead(ClientLevel level, Entity animal) {
		List<ItemEntity> leads = level.getEntitiesOfClass(ItemEntity.class, animal.getBoundingBox().inflate(3), item -> item.isAlive() && item.getItem().is(Items.LEAD));
		return leads.isEmpty() ? null : leads.get(0);
	}

	/** Tying a loose animal again: picking up the dropped lead if none is carried, walking up to it and using the lead on it. */
	private ActionResult retie(Minecraft mc, LocalPlayer player, Navigator nav) {
		Entity animal = mc.level.getEntity(loose.id());
		if (animal instanceof Leashable leashable && leashable.getLeashHolder() == player) {
			retied++;
			loose = null;
			next(nav, Phase.WAIT);
			return null;
		}
		String what = "the " + loose.type() + " (" + loose.id() + ")";
		if (animal == null || !animal.isAlive()) {
			return stopped(mc, player, "the lead came off " + what + " and it " + (animal == null ? "went out of sight" : "died"));
		}
		if (((Leashable)animal).isLeashed()) {
			return stopped(mc, player, "the lead came off " + what + " and something else holds it now");
		}
		if (phaseTicks > RETIE_LIMIT_TICKS || retieTries >= RETIE_TRIES) {
			return stopped(mc, player, "the lead came off " + what + " and tying it again did not work");
		}
		if (retieClicked) {
			// the server's answer takes a moment: wait before trying again
			if (phaseTicks % 10 == 0) {
				retieClicked = false;
			}
			return null;
		}
		if (Inventories.count(player, Items.LEAD) == 0) {
			ItemEntity dropped = droppedLead(mc.level, animal);
			if (dropped == null) {
				return stopped(mc, player, "the lead came off " + what + " and no lead is carried to tie it again");
			}
			if (!navStarted || phaseTicks % 20 == 0) {
				navStarted = true;
				nav.goTo(dropped.blockPosition(), 0.5);
			}
			return null;
		}
		double reach = player.entityInteractionRange() - 0.3;
		if (animal.getBoundingBox().distanceToSqr(player.getEyePosition()) > reach * reach) {
			if (!navStarted || phaseTicks % 20 == 0) {
				navStarted = true;
				nav.goTo(animal.blockPosition(), 1);
			}
			return null;
		}
		nav.cancel();
		navStarted = false;
		ActionRunner.releaseMovement(mc);
		Inventories.holdInMainHand(mc, player, Items.LEAD);
		Vec3 center = animal.getBoundingBox().getCenter();
		player.lookAt(EntityAnchorArgument.Anchor.EYES, center);
		mc.gameMode.interact(player, animal, new EntityHitResult(animal, center), InteractionHand.MAIN_HAND);
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
		retieTries++;
		retieClicked = true;
		return null;
	}

	private void next(Navigator nav, Phase phase) {
		if (navStarted || phase == Phase.BACK) {
			nav.cancel();
			ActionRunner.releaseMovement(Minecraft.getInstance());
		}
		navStarted = false;
		this.phase = phase;
		phaseTicks = 0;
		nearest = Double.MAX_VALUE;
		stuckTicks = 0;
		gateNear = false;
	}

	private ActionResult arrived(Minecraft mc, LocalPlayer player) {
		JsonObject data = report(mc, player);
		data.add("position", ActionRunner.vec(player.position()));
		data.addProperty("distanceMoved", player.position().distanceTo(start));
		return ActionResult.ok(action.type(), "arrived" + summary(data), data);
	}

	/** The walk stopped short (or timed out): where it stopped, why, and where the animals are. */
	ActionResult stopped(Minecraft mc, LocalPlayer player, String why) {
		JsonObject data = WayAhead.progress(mc.level, player, start, Vec3.atBottomCenterOf(goal));
		report(mc, player).entrySet().forEach(entry -> data.add(entry.getKey(), entry.getValue()));
		return ActionResult.fail(action.type(), WayAhead.describe(data) + "; " + why + summary(data), data);
	}

	/** {@code lead}: each animal's place, distance and what holds its lead; {@code retied}; {@code gates} it went through. */
	private JsonObject report(Minecraft mc, LocalPlayer player) {
		JsonObject data = new JsonObject();
		JsonArray animals = new JsonArray();
		for (Member member : herd.values()) {
			Entity animal = mc.level.getEntity(member.id());
			JsonObject json = new JsonObject();
			json.addProperty("entityId", member.id());
			json.addProperty("type", "minecraft:" + member.type());
			if (animal == null || !animal.isAlive()) {
				json.addProperty("heldBy", animal == null ? "out of sight" : "died");
			} else {
				json.add("position", ActionRunner.vec(animal.position()));
				json.addProperty("distance", Math.round(animal.distanceTo(player) * 10) / 10.0);
				Entity holder = ((Leashable)animal).getLeashHolder();
				json.addProperty("heldBy", holder == player ? "you" : holder instanceof LeashFenceKnotEntity knot ? "fence at " + knot.getPos().toShortString()
					: holder == null ? "nothing" : EntityType.getKey(holder.getType()).getPath());
			}
			animals.add(json);
		}
		data.add("lead", animals);
		data.addProperty("retied", retied);
		JsonArray through = new JsonArray();
		for (BlockPos pos : gates) {
			JsonObject json = new JsonObject();
			json.add("position", ActionRunner.vec(Vec3.atLowerCornerOf(pos)));
			json.addProperty("block", net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(pos).getBlock()).getPath());
			json.addProperty("open", Doors.isOpen(mc.level.getBlockState(pos)));
			through.add(json);
		}
		data.add("gates", through);
		return data;
	}

	/** "; on the lead: sheep (412) 1.8 blocks away at 10 64 3; ..." */
	private static String summary(JsonObject data) {
		StringBuilder text = new StringBuilder();
		for (var element : data.getAsJsonArray("lead")) {
			JsonObject animal = element.getAsJsonObject();
			String heldBy = animal.get("heldBy").getAsString();
			text.append("; ").append(animal.get("type").getAsString().replace("minecraft:", "")).append(" (").append(animal.get("entityId").getAsInt()).append(") ");
			if (!animal.has("position")) {
				text.append(heldBy);
				continue;
			}
			JsonObject at = animal.getAsJsonObject("position");
			text.append(switch (heldBy) {
				case "you" -> "on your lead";
				case "nothing" -> "loose, off the lead";
				default -> "its lead held by " + heldBy;
			}).append(String.format(Locale.ROOT, ", %.1f blocks away at %d %d %d", animal.get("distance").getAsDouble(),
				(int)Math.floor(at.get("x").getAsDouble()), (int)Math.floor(at.get("y").getAsDouble()), (int)Math.floor(at.get("z").getAsDouble())));
		}
		if (data.get("retied").getAsInt() > 0) {
			text.append("; tied a lead on again ").append(data.get("retied").getAsInt()).append(data.get("retied").getAsInt() == 1 ? " time" : " times");
		}
		for (var element : data.getAsJsonArray("gates")) {
			JsonObject gate = element.getAsJsonObject();
			JsonObject at = gate.getAsJsonObject("position");
			text.append(String.format(Locale.ROOT, "; the %s at %d %d %d it held open for them is %s", gate.get("block").getAsString(),
				at.get("x").getAsInt(), at.get("y").getAsInt(), at.get("z").getAsInt(), gate.get("open").getAsBoolean() ? "still open" : "shut again"));
		}
		return text.toString();
	}

	@Override
	public void stop(Minecraft mc) {
		Navigator nav = runner.navigator();
		if (nav != null) {
			nav.cancel();
			nav.leading(false);
		}
		ActionRunner.releaseMovement(mc);
	}
}
