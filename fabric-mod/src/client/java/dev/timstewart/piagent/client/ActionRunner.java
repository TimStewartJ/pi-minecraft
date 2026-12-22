package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import dev.timstewart.piagent.client.mixin.BlockStatePredictionAccessor;
import dev.timstewart.piagent.client.mixin.ClientLevelAccessor;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Runs one agent action at a time on the client thread, a little every tick, through what a player's keys and mouse
 * do (movement keys, look direction, the game mode's block breaking, chat) or through Baritone, which drives the same
 * inputs. A new action supersedes the running one; every key the runner pressed is released when an action ends.
 */
public final class ActionRunner {
	/** Ticks a broken block must stay air before the break counts as accepted by the server. */
	static final int CONFIRM_TICKS = 5;
	/** Stay this far inside the player's reach when walking up to a block. */
	static final double REACH_MARGIN = 0.5;

	private Running current;
	private Navigator navigator;
	private boolean navigatorResolved;
	private String following;
	private double followingRange;
	private ConnectionKeeper keeper;
	private Guardian guardian;
	private Housekeeping housekeeping;
	/** A follow the guardian stopped, resumed when it gives the body back. */
	private String resumeFollowing;
	private double resumeFollowingRange;
	/** The agent's action stopped for a meal that could wait: taken up again once the meal is over. */
	private Paused paused;
	/** The longest a meal moves an action's deadline on (the caller waits the timeout and 10 s more). */
	private static final long MEAL_DEADLINE_SLACK_NANOS = 8_000_000_000L;

	/** An action stopped for a meal, with what it had collected by then (collect_block). */
	private record Paused(Running run, int collected, long atNanos) {
	}

	/** Whether the guardian may eat now when the hunger can wait. */
	enum MealFit {
		/** Nothing of the agent's is running. */
		FREE,
		/** The running action is taken up again where it was after the meal. */
		PAUSE,
		/** The running action cannot be taken up again: the meal waits until it ends. */
		WAIT
	}

	private static final class Running {
		final AgentAction action;
		final CompletableFuture<ActionResult> result;
		/** System.nanoTime() after which the action times out: timeouts are real time, whatever the tick rate. */
		long deadlineNanos;
		/** Wall clock when it started: the hurts since then are this action's. */
		long startedMs = System.currentTimeMillis();
		WorldEdits.Batch edits = new WorldEdits.Batch();
		Vec3 start;
		Task task;
		int tick;
		boolean digStarted;
		boolean toolChosen;
		/** dig_block broke its block with a tool that is faster than a hand, even if that was the tool's last use. */
		boolean dugWithTool;
		boolean navStarted;
		int airTicks;
		String brokenBlock;
		/** dig_block: the state being broken, and the block above it when digging started (a falling one may take its place). */
		BlockState brokenState;
		BlockState aboveAtStart;
		/** dig_block: the block shows air since it was last there, and whether the server has said this break happened. */
		boolean breaking;
		boolean breakConfirmed;
		/** dig_block: breaks the server confirmed; the tick the block last showed again with no break confirmed (-1: none). */
		int breaks;
		int putBackTick = -1;
		/** dig_block: item entities seen appearing at the block (its drops: a break the server made). */
		java.util.Set<Integer> spotDrops;
		Identifier collectItem;
		/** Every drop that counts (a tag or list can yield several), and the kinds of block to mine. */
		java.util.Set<Identifier> collectItems = java.util.Set.of();
		List<Block> collectBlocks = List.of();
		int collectBaseline;
		boolean sightTried;
		boolean triedNear;
		Pocket pocket;
		/** Something the agent should know about a dig that went ahead (an unripe crop, no tool that gets the drops). */
		String note;
		BlockPos goalTarget;
		/** Breaks the areas guard had refused when this action started (a walk walled off by a protected area gives up). */
		int refusalsAtStart = Areas.refusals();
		/** The block collect_block mines (the nearest kind, when asked for a tag). */
		Block collectBlock;
		/** Where go_to_player is heading while the player is out of sight. */
		BlockPos lastSeenGoal;
		/** Item entities already lying near the dug block when digging started (not its drops). */
		java.util.Set<Integer> knownDrops;
		/** Set once the block is broken and its drops are being picked up. */
		JsonObject pickupData;
		int pickupFrom;
		boolean pickupNav;
		/** dig_block: it was standing on the block over a drop and went to a spot beside it (once); walking there now. */
		boolean footingTried;
		boolean footingNav;
		/** move_to with dig: getting down a drop deeper than is safe on carried blocks, before digging a way. */
		/** move_to: swimming down to a goal under water, or up to the air first (null: walking); checked once at the start. */
		Dive dive;
		boolean diveChecked;
		StepDown stepDown;
		boolean steppingDown;
		boolean stepFirst;
		int stepDowns;
		/** move_to: no walkable path to the goal, so walking to the spot nearest it that walking reaches; why the goal was not. */
		BlockPos nearer;
		String noPathWhy;
		/** Started by the bot itself (tidying up), not asked for by the agent: nobody reads its result. */
		boolean reflex;

		Running(AgentAction action, CompletableFuture<ActionResult> result, Vec3 start) {
			this.action = action;
			this.result = result;
			this.deadlineNanos = System.nanoTime() + Math.max(1, action.timeoutMs()) * 1_000_000L;
			this.start = start;
		}
	}

	/** Queues an action; the future completes on the client thread when it finishes. */
	public CompletableFuture<ActionResult> submit(AgentAction action) {
		CompletableFuture<ActionResult> result = new CompletableFuture<>();
		Minecraft.getInstance().execute(() -> start(Minecraft.getInstance(), action, result));
		return result;
	}

	/**
	 * A reflex of the bot's own (tidying up after itself), run as an ordinary action while nothing else is: whatever
	 * the agent asks for next supersedes it. Client thread.
	 */
	void startReflex(AgentAction action) {
		Minecraft mc = Minecraft.getInstance();
		if (current != null || following != null || mc.player == null) {
			return;
		}
		CompletableFuture<ActionResult> result = new CompletableFuture<>();
		result.thenAccept(done -> PiAgentClient.LOG.info("pi-agent reflex {}: {}", action.type(), done.message()));
		start(mc, action, result);
		if (current != null && current.result == result) {
			current.reflex = true;
		}
	}

	/** Whether an action the agent asked for (not a reflex of the bot's own) is running. Client thread only. */
	boolean agentActionRunning() {
		return current != null && !current.reflex;
	}

	/** The type of the running action, or null. Client thread only. */
	String currentType() {
		return current == null ? null : current.action.type();
	}

	WorldEdits.Batch edits() {
		return current == null ? null : current.edits;
	}

	/** A resumed action includes work before the meal; a nested worker only its own part. */
	List<Changes.Entry> edits(ClientLevel level, Task worker, int firstEdit) {
		return current == null ? List.of() : current.edits.net(level, current.task == worker ? Integer.MIN_VALUE : firstEdit, current.action.type());
	}

	void connectionKeeper(ConnectionKeeper keeper) {
		this.keeper = keeper;
	}

	void guardian(Guardian guardian) {
		this.guardian = guardian;
	}

	void housekeeping(Housekeeping housekeeping) {
		this.housekeeping = housekeeping;
	}

	Housekeeping housekeeping() {
		return housekeeping;
	}

	/** What the running action is gathering (never thrown away to make room). Client thread. */
	Set<Item> protectedItems() {
		Set<Item> items = new java.util.HashSet<>();
		Running run = current;
		if (run == null) {
			return items;
		}
		if (run.collectItem != null) {
			items.add(BuiltInRegistries.ITEM.getValue(run.collectItem));
		}
		run.collectItems.forEach(id -> items.add(BuiltInRegistries.ITEM.getValue(id)));
		if (run.task instanceof CropTask crop) {
			items.add(crop.seed());
		}
		return items;
	}

	/**
	 * The guardian takes the body: the running action ends as failed with {@code data.interruptedBy = "guardian"}, and
	 * following stops (to resume afterwards). Returns the interrupted action's type, or null. Client thread.
	 */
	String interruptForGuardian(Minecraft mc, String why) {
		String type = current != null ? current.action.type() : null;
		if (current != null) {
			end(mc, guardianStopped(mc, current, why));
		}
		if (following != null) {
			holdFollowing();
			if (type == null) {
				type = "follow_player";
			}
		}
		stopNavigation();
		return type;
	}

	/** What an action the guardian stopped says: how far it got (a collection, a pick-up, a walk). */
	private ActionResult guardianStopped(Minecraft mc, Running run, String why) {
		String type = run.action.type();
		JsonObject data = new JsonObject();
		data.addProperty("interruptedBy", "guardian");
		if (run.action instanceof AgentAction.CollectBlock && run.collectItem != null && mc.player != null) {
			// how far the job got, so it can carry on with the rest after the fight
			data.addProperty("item", run.collectItem.toString());
			data.addProperty("collected", collectCount(mc.player, run) - run.collectBaseline);
		}
		Vec3 goal = run.task == null && mc.player != null && mc.level != null ? walkGoal(mc, run) : null;
		if (run.task instanceof PickUpTask pick && mc.player != null) {
			// what it got so far and what still lies where, so the agent can decide whether to go back for the rest
			return pick.stopped(mc.player, "interrupted: the bot " + why, data);
		}
		if (goal != null) {
			// a walk: where it stopped, how far it came and has left, as a walk that fails says
			JsonObject progress = WayAhead.progress(mc.level, mc.player, run.start, goal);
			progress.entrySet().forEach(entry -> data.add(entry.getKey(), entry.getValue()));
			return ActionResult.fail(type, "interrupted: the bot " + why + "; " + WayAhead.describe(progress), data);
		}
		return ActionResult.fail(type, "interrupted: the bot " + why, data);
	}

	private void holdFollowing() {
		if (following != null) {
			resumeFollowing = following;
			resumeFollowingRange = followingRange;
		}
	}

	/**
	 * Whether a meal that can wait (not starving, not badly hurt) may start now. A walk, an area collection or a build,
	 * on the ground, is taken up again after it where it was (the plan and the goal are measured from the world again);
	 * up on its own pillar or footholds, or anything else the agent runs (a trade, a container, a single block, a felling)
	 * the meal waits for (the ground, or the end of it). A reflex of the bot's own gives way as before. Client thread.
	 */
	MealFit mealFit() {
		if (current == null || current.reflex) {
			return MealFit.FREE;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		// up on its own pillar or footholds (a build climbing, a walk digging its way): the meal waits until it is down
		Litter litter = PiAgentClient.litter();
		boolean grounded = player != null && mc.level != null && player.onGround()
			&& (litter == null || !litter.isEntry(mc.level, player.getBlockPosBelowThatAffectsMyMovement()));
		return switch (current.action) {
			case AgentAction.MoveTo move when !move.direct() && !(current.task instanceof LeadTask) && current.dive == null && grounded -> MealFit.PAUSE;
			case AgentAction.GoToPlayer go when grounded -> MealFit.PAUSE;
			case AgentAction.CollectBlock collect when collect.positions().isEmpty() && current.task instanceof AreaMineTask && grounded -> MealFit.PAUSE;
			case AgentAction.Build build when !build.preview() && grounded -> MealFit.PAUSE;
			case AgentAction.PlanBuild plan when !plan.preview() && grounded -> MealFit.PAUSE;
			default -> MealFit.WAIT;
		};
	}

	/**
	 * The guardian eats a meal that could wait: the running action ({@link MealFit#PAUSE}) stops without ending and is
	 * started again once the meal is over ({@link #guardianFinished}), its result the one the agent gets. Returns its type.
	 */
	String pauseForMeal(Minecraft mc, String why) {
		Running run = current;
		if (run == null || mealFit() != MealFit.PAUSE) {
			return interruptForGuardian(mc, why);
		}
		int collected = run.action instanceof AgentAction.CollectBlock && mc.player != null && run.collectItem != null
			? collectCount(mc.player, run) - run.collectBaseline : 0;
		current = null;
		releaseMovement(mc);
		stopDigging(mc, run);
		if (run.stepDown != null) {
			run.stepDown.stop(mc);
		}
		if (run.dive != null) {
			run.dive.stop(mc);
		}
		if (run.task != null) {
			try {
				run.task.stop(mc);
			} catch (RuntimeException e) {
				PiAgentClient.LOG.warn("pi-agent: pausing {} failed", run.action.type(), e);
			}
		}
		stopNavigation();
		paused = new Paused(run, collected, System.nanoTime());
		PiAgentClient.LOG.info("pi-agent: {} paused for a meal", run.action.type());
		return run.action.type();
	}

	/**
	 * The guardian gave the body back; a follow it stopped resumes if the fight went well. An action paused for a meal
	 * starts again where it was when {@code meal} (the guardian's report) says it only ate; otherwise (a fight or a hazard
	 * came up while it ate) it ends as an interrupted one does, saying {@code why}. Client thread.
	 */
	void guardianFinished(Minecraft mc, boolean resume, JsonObject meal, String why) {
		if (paused != null) {
			Paused was = paused;
			paused = null;
			if (meal != null && mc.player != null && mc.level != null) {
				resumeAfterMeal(mc, was, meal);
			} else {
				finishPaused(mc, was, guardianStopped(mc, was.run, why));
			}
		}
		String name = resumeFollowing;
		resumeFollowing = null;
		if (!resume || name == null || mc.level == null || Observer.findPlayer(mc.level, name) == null || navigator() == null) {
			return;
		}
		navigator().follow(name, resumeFollowingRange);
		following = name;
		followingRange = resumeFollowingRange;
	}

	private void finishPaused(Minecraft mc, Paused was, ActionResult result) {
		SpawnBed.check(mc, true);
		was.run.result.complete(finalResult(mc, was.run, result));
	}

	/** Starts a paused action again with the rest of it, from where the body is; its result says what the meal was. */
	private void resumeAfterMeal(Minecraft mc, Paused was, JsonObject meal) {
		Running old = was.run;
		long deadline = old.deadlineNanos + Math.min(System.nanoTime() - was.atNanos(), MEAL_DEADLINE_SLACK_NANOS);
		// the rest of its time: a build or a felling winds down by its own clock
		long msLeft = Math.max(1, (deadline - System.nanoTime()) / 1_000_000L);
		AgentAction action = switch (old.action) {
			case AgentAction.MoveTo move -> new AgentAction.MoveTo(move.position(), move.range(), msLeft, move.dig(), move.stepIn(), move.direct());
			case AgentAction.GoToPlayer go -> new AgentAction.GoToPlayer(go.username(), go.range(), msLeft, go.dig());
			case AgentAction.Build build -> new AgentAction.Build(build.blocks(), msLeft, build.onlyEmpty(), build.followGround(), build.preview());
			case AgentAction.PlanBuild plan -> new AgentAction.PlanBuild(plan.parts(), plan.job(), plan.limit(), msLeft, plan.preview());
			default -> old.action;
		};
		String item = old.collectItem == null ? null : old.collectItem.getPath();
		if (action instanceof AgentAction.CollectBlock collect) {
			if (was.collected >= collect.count()) {
				JsonObject data = collected(old, was.collected);
				finishPaused(mc, was, withMeal(ActionResult.ok(collect.type(), "collected " + was.collected + " " + item, data), meal, 0, item));
				return;
			}
			action = new AgentAction.CollectBlock(collect.block(), collect.count() - was.collected, collect.radius(), msLeft, collect.area(),
				collect.positions(), collect.until());
		}
		CompletableFuture<ActionResult> inner = new CompletableFuture<>();
		int before = was.collected;
		inner.thenAccept(done -> old.result.complete(withMeal(done, meal, before, item)));
		start(mc, action, inner);
		Running run = current;
		if (run != null && run.result == inner) {
			// the same call as before: its start, its hurts and its time (moved on by the meal)
			run.start = old.start;
			run.startedMs = old.startedMs;
			run.edits = old.edits;
			run.refusalsAtStart = old.refusalsAtStart;
			run.deadlineNanos = deadline;
		}
	}

	/** The meal an action stopped for, and what it had collected before, added to its result. */
	private static ActionResult withMeal(ActionResult result, JsonObject meal, int collectedBefore, String item) {
		JsonObject data = result.data() == null ? new JsonObject() : result.data();
		String ate = meal.has("ate") ? meal.get("ate").getAsString().replace("minecraft:", "") : "something";
		int food = meal.has("food") ? meal.get("food").getAsInt() : -1;
		String note = (meal.has("reason") ? meal.get("reason").getAsString() + ": " : "") + "stopped to eat on the way (ate " + ate
			+ (food >= 0 ? ", food " + food + "/20 after" : "") + ") and carried on";
		if (collectedBefore > 0) {
			int after = data.has("collected") && data.get("collected").isJsonPrimitive() ? data.get("collected").getAsInt() : 0;
			note += "; " + collectedBefore + " " + item + " collected before the meal, " + (collectedBefore + after) + " in all";
			data.addProperty("collected", collectedBefore + after);
		}
		JsonObject ateJson = new JsonObject();
		ateJson.addProperty("ate", ate);
		if (food >= 0) {
			ateJson.addProperty("food", food);
		}
		data.add("meal", ateJson);
		return new ActionResult(result.ok(), result.action(), (result.message() == null ? "" : result.message()) + " [" + note + "]", data);
	}


	/** Actions that do not move the body or use the hands, allowed while the guardian fights. */
	private static boolean allowedDuringFight(AgentAction action) {
		return action instanceof AgentAction.Chat || action instanceof AgentAction.FindBlock || action instanceof AgentAction.FindContainer
			|| action instanceof AgentAction.InventoryPolicy || action instanceof AgentAction.Disconnect || action instanceof AgentAction.Connect
			|| action instanceof AgentAction.SurveyArea || action instanceof AgentAction.AreaPolicy || action instanceof AgentAction.ReflexPolicy || action instanceof AgentAction.Job
			|| action instanceof AgentAction.ListChanges || action instanceof AgentAction.MapImage || action instanceof AgentAction.View || action instanceof AgentAction.Lookup || action instanceof AgentAction.SchematicInfo || preview(action);
	}

	/** The player being followed, or null. Client thread only. */
	String following() {
		return following;
	}

	/** Baritone if installed, else null. Created on first use, once the game is running. Client thread only. */
	Navigator navigator() {
		if (!navigatorResolved) {
			navigatorResolved = true;
			navigator = Navigator.create();
			PiAgentClient.LOG.info("pi-agent pathfinding: {}", navigator == null ? "none (straight-line walking only)" : navigator.name());
		}
		return navigator;
	}

	/** The navigator if it has been created, without creating it. */
	Navigator navigatorIfReady() {
		return navigator;
	}

	private void start(Minecraft mc, AgentAction action, CompletableFuture<ActionResult> result) {
		if (guardian != null && guardian.active() && !allowedDuringFight(action)) {
			if (action instanceof AgentAction.Cancel) {
				if (paused != null) {
					// paused for a meal: cancelled, it is not taken up again
					Paused was = paused;
					paused = null;
					finishPaused(mc, was, ActionResult.fail(was.run.action.type(), "cancelled"));
					result.complete(ActionResult.ok("cancel", "cancelled " + was.run.action.type(), null));
					return;
				}
				// the guardian's own movement is not the agent's to cancel
				result.complete(ActionResult.ok("cancel", "nothing was running (the bot is " + guardian.describe() + ")", null));
				return;
			}
			JsonObject data = new JsonObject();
			data.addProperty("busy", "guardian");
			result.complete(ActionResult.fail(action.type(), "busy: the bot is " + guardian.describe(), data));
			return;
		}
		if (action instanceof AgentAction.Cancel) {
			String cancelled = current != null ? current.action.type() : following != null ? "follow_player" : null;
			end(mc, ActionResult.fail(cancelled == null ? "cancel" : cancelled, "cancelled"));
			stopNavigation();
			result.complete(ActionResult.ok("cancel", cancelled == null ? "nothing was running" : "cancelled " + cancelled, null));
			return;
		}
		if (instant(action)) {
			// talking or looking something up does not stop what the bot is doing (answering mid-task, say)
			startInstant(mc, action, result);
			return;
		}
		if (current != null) {
			end(mc, ActionResult.fail(current.action.type(), "superseded by " + action.type()));
		}
		stopNavigation();
		if (action instanceof AgentAction.Forget forget) {
			result.complete(forget(forget));
			return;
		}
		if (action instanceof AgentAction.Connect connect) {
			if (mc.level != null) {
				result.complete(ActionResult.fail(connect.type(), "already in a world; disconnect first"));
				return;
			}
			if (keeper == null) {
				result.complete(ActionResult.fail(connect.type(), "connecting is not available"));
				return;
			}
			keeper.connect(mc, connect.server());
			result.complete(ActionResult.ok(connect.type(), "connecting to " + connect.server(), null));
			return;
		}
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (player == null || level == null || mc.gameMode == null || mc.getConnection() == null) {
			result.complete(ActionResult.fail(action.type(), "not in a world"));
			return;
		}
		if (action.direct() && (player.isSleeping() || navigator() != null && navigator().hasPath())) {
			result.complete(ActionResult.fail(action.type(), "direct action not started: " + (player.isSleeping() ? "in bed" : "previous walk still stopping")));
			return;
		}
		// in bed and asked to do something else: get up first, as the Leave Bed button does
		if (player.isSleeping() && !(action instanceof AgentAction.ActivateBlock)) {
			mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket(player,
				net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket.Action.STOP_SLEEPING));
			if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.InBedChatScreen) {
				mc.gui.setScreen(null);
			}
		}
		if (navigator() != null) {
			// digging a way through is the agent's decision, per walk
			// (collect_block breaks its way to buried blocks, but climbing or bridging to one out of walking reach is the agent's call too)
			navigator().allowDigOut(switch (action) {
				case AgentAction.MoveTo move -> move.dig();
				case AgentAction.GoToPlayer go -> go.dig();
				case AgentAction.PickUpItems pick -> pick.dig();
				default -> false;
			});
			navigator().digOption(action instanceof AgentAction.MoveTo || action instanceof AgentAction.GoToPlayer || action instanceof AgentAction.PickUpItems);
		}
		switch (action) {
			case AgentAction.FollowPlayer follow -> {
				if (Observer.findPlayer(level, follow.username()) == null) {
					result.complete(ActionResult.fail(follow.type(), follow.username() + " is not visible"));
					return;
				}
				Navigator nav = navigator();
				if (nav == null) {
					result.complete(ActionResult.fail(follow.type(), "following needs Baritone, which is not installed"));
					return;
				}
				nav.follow(follow.username(), follow.range());
				following = follow.username();
				followingRange = follow.range();
				result.complete(ActionResult.ok(follow.type(), "following " + follow.username() + " until cancelled", null));
			}
			case AgentAction.Disconnect disconnect -> {
				if (keeper != null) {
					keeper.disconnected();
				}
				mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
				result.complete(ActionResult.ok(disconnect.type(), "left the server", null));
			}
			case AgentAction.LookAt look -> result.complete(lookAt(level, player, look));
			case AgentAction.EquipItem equip -> startTask(action, result, player, new EquipTask(equip));
			case AgentAction.PlaceBlock place -> startTask(action, result, player, new PlaceTask(this, place));
			case AgentAction.ActivateBlock activate -> startTask(action, result, player, new ActivateTask(this, activate));
			case AgentAction.ContainerAction container -> startTask(action, result, player, new ContainerTask(this, container));
			case AgentAction.CraftItem craft -> startTask(action, result, player, new CraftTask(this, craft));
			case AgentAction.Eat eat -> startTask(action, result, player, new EatTask(eat));
			case AgentAction.AttackEntity attack -> startTask(action, result, player, new AttackTask(this, attack));
			case AgentAction.Retreat retreat -> startTask(action, result, player, new RetreatTask(this, retreat));
			case AgentAction.UseItem use -> startTask(action, result, player, new UseItemTask(this, use));
			case AgentAction.MoveTo move when move.direct() -> startTask(action, result, player, new DirectStep(player, toBlockPos(move.position())));
			case AgentAction.MoveTo move when move.stepIn() -> startTask(action, result, player, new StepInTask(this, move));
			case AgentAction.MoveTo move when navigator() != null && !player.isUnderWater() && !Dive.underWater(level, toBlockPos(move.position()), move.range())
				&& !LeadTask.herd(level, player).isEmpty() ->
				// animals on the lead come along at their pace
				startTask(action, result, player, new LeadTask(this, move, player, LeadTask.herd(level, player)));
			case AgentAction.InteractEntity interact -> startTask(action, result, player, new InteractTask(this, interact));
			case AgentAction.Trade trade -> startTask(action, result, player, new InteractTask(this, trade));
			case AgentAction.Fish fish -> startTask(action, result, player, new FishTask(fish));
			case AgentAction.Smelt smelt -> startTask(action, result, player, new SmeltTask(this, smelt));
			case AgentAction.Build build -> startTask(action, result, player, new BuildTask(this, build));
			case AgentAction.PlanBuild plan -> startTask(action, result, player, new PlanTask(this, plan));
			case AgentAction.Undo undo -> {
				ActionResult refused = Restore.start(this, undo.type(), Restore.undo(level, player, undo), undo.timeoutMs(), false, false,
					task -> startTask(action, result, player, task));
				if (refused != null) {
					result.complete(refused);
				}
			}
			case AgentAction.TidyInventory tidy -> startTask(action, result, player, new TidyTask(this, housekeeping, tidy));
			case AgentAction.PickUpItems pick -> startTask(action, result, player, new PickUpTask(this, pick));
			case AgentAction.CleanUp clean -> startTask(action, result, player, new CleanUpTask(this, PiAgentClient.litter(), clean));
			case AgentAction.DropItem drop -> {
				Optional<Item> item = Inventories.resolveItem(drop.item());
				if (item.isEmpty()) {
					result.complete(ActionResult.fail(drop.type(), "unknown item " + drop.item()));
					return;
				}
				startTask(action, result, player, new DropTask(drop.type(), item.get(), drop.count()));
			}
			case AgentAction.DropInventory drop -> {
				Optional<Item> item = drop.item() == null ? Optional.empty() : Inventories.resolveItem(drop.item());
				if (drop.item() != null && item.isEmpty()) {
					result.complete(ActionResult.fail(drop.type(), "unknown item " + drop.item()));
					return;
				}
				startTask(action, result, player, new DropTask(drop.type(), item.orElse(null), null));
			}
			case AgentAction.CollectBlock collect -> {
				Optional<BlockMatcher> matcher = BlockMatcher.parse(collect.block());
				if (matcher.isEmpty()) {
					result.complete(ActionResult.fail(collect.type(), "unknown block or tag " + collect.block()));
					return;
				}
				// a tag or list: collect the kind of block nearest to the player
				Optional<Block> block = Optional.ofNullable(matcher.get().single()).or(() -> Observer.nearest(level, player, matcher.get().predicate(), collect.radius(), 1)
					.stream().findFirst().map(pos -> level.getBlockState(pos).getBlock()));
				if (block.isEmpty()) {
					result.complete(ActionResult.fail(collect.type(), "no " + collect.block() + " within " + collect.radius() + " blocks"
						+ Loaded.unsearched(level, player.blockPosition(), collect.radius())));
					return;
				}
				boolean chosen = !collect.positions().isEmpty();
				// until: the item wanted, counted instead of the blocks' usual drops (flint from gravel, string from cobweb)
				Set<Identifier> untilItems = Set.of();
				if (collect.until() != null) {
					List<String> unknownItems = new java.util.ArrayList<>();
					java.util.function.Predicate<net.minecraft.world.item.ItemStack> wanted = Housekeeping.matcher(collect.until(), unknownItems);
					untilItems = BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR && wanted.test(new net.minecraft.world.item.ItemStack(item)))
						.map(BuiltInRegistries.ITEM::getKey).collect(java.util.stream.Collectors.toSet());
					if (!unknownItems.isEmpty() || untilItems.isEmpty()) {
						result.complete(ActionResult.fail(collect.type(), "unknown item or item tag " + collect.until() + " for until"));
						return;
					}
				}
				if (chosen) {
					// the agent chose the blocks: they must be what it named
					for (AgentAction.IntPos at : collect.positions()) {
						BlockPos pos = toBlockPos(at);
						if (!Loaded.at(level, pos)) {
							result.complete(ActionResult.fail(collect.type(), pos.toShortString() + " is not loaded: the client holds nothing there (not seen from here)"));
							return;
						}
						if (!matcher.get().test(level.getBlockState(pos))) {
							result.complete(ActionResult.fail(collect.type(), "there is no " + collect.block() + " at " + pos.toShortString() + " (it is "
								+ BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath() + ")"));
							return;
						}
					}
					block = Optional.of(level.getBlockState(toBlockPos(collect.positions().get(0))).getBlock());
				}
				if (!chosen && untilItems.isEmpty() && CropTask.isCrop(block.get())) {
					// ripe plants only, replanted: the field stays a field
					Running run = new Running(action, result, player.position());
					CropTask crops = new CropTask(this, collect, block.get());
					run.task = crops;
					run.collectItem = BuiltInRegistries.ITEM.getKey(CropTask.produce(block.get()));
					run.collectBaseline = Observer.countItem(player, run.collectItem);
					current = run;
					return;
				}
				if (!chosen && untilItems.isEmpty() && TreeTask.isLog(block.get()) && TreeTask.treeNearby(level, player, block.get(), collect.radius())) {
					// whole trees, the way a player fells them
					Running run = new Running(action, result, player.position());
					run.task = new TreeTask(this, collect, block.get(), player);
					run.collectItem = BuiltInRegistries.ITEM.getKey(block.get().asItem());
					run.collectBaseline = Observer.countItem(player, run.collectItem);
					current = run;
					return;
				}
				if (navigator() == null) {
					result.complete(ActionResult.fail(collect.type(), "collecting needs Baritone, which is not installed"));
					return;
				}
				if (untilItems.isEmpty() && block.get().asItem() == Items.AIR) {
					result.complete(ActionResult.fail(collect.type(), collect.block() + " has no item form to collect"));
					return;
				}
				if (!chosen && Observer.findBlocks(level, player, block.get(), collect.radius(), 1).isEmpty()) {
					result.complete(ActionResult.fail(collect.type(), "no " + BuiltInRegistries.BLOCK.getKey(block.get()) + " within " + collect.radius() + " blocks"
						+ Loaded.unsearched(level, player.blockPosition(), collect.radius())));
					return;
				}
				// where the agent's areas let it mine: a named mine area, or all of them when it keeps to mine areas
				List<Areas.Area> scope = null;
				if (collect.area() != null && !collect.area().isBlank()) {
					Areas.Area area = Areas.mineArea(collect.area());
					if (area == null) {
						result.complete(ActionResult.fail(collect.type(), "no mine area named " + collect.area() + " (yours: "
							+ Areas.mineAreas().stream().map(Areas.Area::name).toList() + "; minecraft_areas sets them)"));
						return;
					}
					scope = List.of(area);
				} else if (Areas.onlyMineInMineAreas()) {
					scope = Areas.mineAreas();
					if (scope.isEmpty()) {
						result.complete(ActionResult.fail(collect.type(), "you keep mining to mine areas, and none is set (minecraft_areas)"));
						return;
					}
				}
				Running run = new Running(action, result, player.position());
				run.collectBlock = block.get();
				// a tag or list mines every kind it names; a single block just that one
				boolean anyDrop = !untilItems.isEmpty();
				run.collectBlocks = matcher.get().single() != null ? List.of(block.get()) : BuiltInRegistries.BLOCK.stream()
					.filter(candidate -> matcher.get().test(candidate.defaultBlockState()) && (anyDrop || Drops.of(candidate) != Items.AIR)).toList();
				JsonObject missing = Inventories.missingTool(player, block.get().defaultBlockState(), Inventories.WORN_USES);
				if (missing != null) {
					result.complete(ActionResult.fail(collect.type(), Inventories.describeMissingTool(missing) + ": nothing would drop", missing));
					return;
				}
				// what mining it yields: coal for coal ore, cobblestone for stone; or the item asked for with until
				if (anyDrop) {
					run.collectItems = untilItems;
					run.collectItem = untilItems.size() == 1 ? untilItems.iterator().next() : untilItems.stream().sorted(java.util.Comparator.comparing(Identifier::toString)).findFirst().orElseThrow();
				} else {
					run.collectItem = BuiltInRegistries.ITEM.getKey(Drops.of(block.get()));
					run.collectItems = run.collectBlocks.stream().map(candidate -> BuiltInRegistries.ITEM.getKey(Drops.of(candidate))).collect(java.util.stream.Collectors.toSet());
				}
				run.collectBaseline = collectCount(player, run);
				// Baritone picks a better hotbar tool itself; this only stops it starting with a sword in hand
				Inventories.sparePoorTool(player, block.get().defaultBlockState());
				// one block at a time, the handiest first, where the agent's areas allow
				Running mining = run;
				run.task = new AreaMineTask(this, collect, run.collectBlocks, scope, run.collectItem, run.collectItems.isEmpty() ? Set.of(run.collectItem) : run.collectItems,
					() -> collectCount(Minecraft.getInstance().player, mining) - mining.collectBaseline);
				current = run;
			}
			default -> current = new Running(action, result, player.position());
		}
	}

	private static boolean instant(AgentAction action) {
		return action instanceof AgentAction.Chat || action instanceof AgentAction.InventoryPolicy || action instanceof AgentAction.FindBlock || action instanceof AgentAction.FindContainer
			|| action instanceof AgentAction.SurveyArea || action instanceof AgentAction.AreaPolicy || action instanceof AgentAction.ReflexPolicy || action instanceof AgentAction.Job
			|| action instanceof AgentAction.ListChanges || action instanceof AgentAction.MapImage || action instanceof AgentAction.View || action instanceof AgentAction.Lookup || action instanceof AgentAction.SchematicInfo || preview(action);
	}

	/** A build, undo or fill that only reports what it would do: answered at once, without stopping the running action. */
	private static boolean preview(AgentAction action) {
		return (action instanceof AgentAction.Build build && build.preview()) || (action instanceof AgentAction.Undo undo && undo.preview())
			|| (action instanceof AgentAction.PlanBuild plan && plan.preview());
	}

	/** How long a find_block may search (on the client thread): the nearest chunks come first, so this only cuts a far search short. */
	private static final long FIND_NANOS = 250_000_000L;

	/** Chat and lookups: answered at once, alongside whatever action is running. */
	private void startInstant(Minecraft mc, AgentAction action, CompletableFuture<ActionResult> result) {
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (player == null || level == null || mc.getConnection() == null) {
			result.complete(ActionResult.fail(action.type(), "not in a world"));
			return;
		}
		switch (action) {
			case AgentAction.Chat chat -> {
				mc.getConnection().sendChat(chat.message());
				result.complete(ActionResult.ok(chat.type(), "said: " + chat.message(), null));
			}
			case AgentAction.FindBlock find -> {
				Optional<BlockMatcher> matcher = BlockMatcher.parse(find.block());
				if (matcher.isEmpty()) {
					result.complete(ActionResult.fail(find.type(), "unknown block or tag " + find.block()));
					return;
				}
				java.util.function.Predicate<BlockState> test = matcher.get().predicate();
				if (find.source()) {
					test = test.and(state -> state.getFluidState().isEmpty() || state.getFluidState().isSource());
				}
				// beyond 128 blocks: as far as the land is loaded (the view distance), no further
				int loaded = Math.max(128, (mc.options.getEffectiveRenderDistance() + 1) * 16);
				int radius = Math.min(find.radius(), loaded);
				Observer.Search search = Observer.nearest(level, player, test, find.exposed() ? (pos, state) -> Terrain.exposure(level, pos) > 0 : (pos, state) -> true,
					radius, find.count(), System.nanoTime() + FIND_NANOS);
				List<BlockPos> found = search.found();
				JsonArray blocks = Observer.toJson(level, player, found);
				blocks.forEach(element -> Observer.describeSurroundings(level, element.getAsJsonObject()));
				JsonObject data = new JsonObject();
				data.add("blocks", blocks);
				String filters = (find.exposed() ? " exposed" : "") + (find.source() ? " source" : "");
				String within = search.searched() < radius ? search.searched() + " blocks (time ran out before " + radius + ")"
					: radius + " blocks" + (radius < find.radius() ? " (all the loaded land)" : "");
				String message = "found " + blocks.size() + filters + " " + find.block() + " within " + within
					+ (blocks.size() < find.count() ? Loaded.unsearched(level, player.blockPosition(), search.searched()) : "");
				// none in range: where it was seen before, as a player would remember
				String seen = found.isEmpty() ? Seen.note(level, player, test, search.searched()) : null;
				result.complete(ActionResult.ok(find.type(), seen == null ? message : message + "; " + seen, data));
			}
			case AgentAction.FindContainer find -> {
				String filter = find.container();
				List<BlockPos> found = Observer.nearest(level, player, state -> Observer.isStorageContainer(state)
					&& (filter == null || BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(filter)), find.radius(), find.count());
				JsonObject data = new JsonObject();
				data.add("blocks", Observer.toJson(level, player, found));
				result.complete(ActionResult.ok(find.type(), "found " + found.size() + " containers within " + find.radius() + " blocks"
					+ (found.size() < find.count() ? Loaded.unsearched(level, player.blockPosition(), find.radius()) : ""), data));
			}
			case AgentAction.InventoryPolicy policy -> {
				String problem = housekeeping.apply(policy.rules(), policy.tidyAt(), policy.autoTidy(), policy.reset());
				JsonObject data = housekeeping.policyJson();
				data.add("inventory", housekeeping.status(player));
				result.complete(problem == null ? ActionResult.ok(policy.type(), "inventory rules", data) : ActionResult.fail(policy.type(), problem, data));
			}
			case AgentAction.SurveyArea survey -> result.complete(Survey.run(level, player, survey));
			case AgentAction.Lookup lookup -> result.complete(GameFacts.lookup(lookup));
			case AgentAction.SchematicInfo schematic -> result.complete(SchematicFacts.info(player, schematic));
			case AgentAction.Build build -> result.complete(previewNow(mc, player, new BuildTask(this, build)));
			case AgentAction.PlanBuild plan -> result.complete(previewNow(mc, player, new PlanTask(this, plan)));
			case AgentAction.Undo undo -> {
				ActionResult[] preview = new ActionResult[1];
				ActionResult refused = Restore.start(this, undo.type(), Restore.undo(level, player, undo), undo.timeoutMs(), false, true,
					task -> preview[0] = previewNow(mc, player, task));
				result.complete(refused != null ? refused : preview[0]);
			}
			case AgentAction.Job job -> result.complete(Jobs.act(level, job));
			case AgentAction.ListChanges list -> result.complete(changes(level, player, list));
			case AgentAction.MapImage map -> result.complete(MapImage.render(level, player, map));
			case AgentAction.View view -> result.complete(Views.render(level, player, view));
			case AgentAction.ReflexPolicy policy -> {
				if (policy.reset()) {
					Guardian.Policy.reset();
					Habits.reset();
				}
				if (policy.fleeWhenTwoHitsFromDeath() != null) {
					Guardian.Policy.fleeWhenTwoHitsFromDeath = policy.fleeWhenTwoHitsFromDeath();
				}
				if (policy.unarmedFleeFrom() != null) {
					Guardian.Policy.unarmedFleeFrom = policy.unarmedFleeFrom();
				}
				if (policy.unarmedFleeAtHealth() != null) {
					Guardian.Policy.unarmedFleeAtHealth = policy.unarmedFleeAtHealth();
				}
				if (policy.torches() != null) {
					Habits.torches = policy.torches();
				}
				if (policy.replant() != null) {
					Habits.replant = policy.replant();
				}
				if (policy.cleanUpWhenIdle() != null) {
					Habits.cleanUpWhenIdle = policy.cleanUpWhenIdle();
				}
				if (policy.eatAtFood() != null) {
					Habits.eatAtFood = policy.eatAtFood();
				}
				if (policy.defendPlayers() != null) {
					Habits.defendPlayers = policy.defendPlayers();
				}
				if (policy.closeDoors() != null) {
					Habits.closeDoors = policy.closeDoors();
				}
				if (policy.stopWhenHurtAtHealth() != null) {
					Habits.stopWhenHurtAtHealth = policy.stopWhenHurtAtHealth();
				}
				if (policy.fleeAtHealth() != null) {
					Guardian.Policy.fleeAtHealth = policy.fleeAtHealth();
				}
				if (policy.fleeWhenShotAtHealth() != null) {
					Guardian.Policy.fleeWhenShotAtHealth = policy.fleeWhenShotAtHealth();
				}
				if (policy.fleeFromPackOf() != null) {
					Guardian.Policy.fleeFromPackOf = policy.fleeFromPackOf();
				}
				if (policy.escape() != null) {
					Guardian.Policy.escape = policy.escape();
				}
				JsonObject settings = Guardian.Policy.toJson();
				Habits.toJson().entrySet().forEach(entry -> settings.add(entry.getKey(), entry.getValue()));
				result.complete(ActionResult.ok(policy.type(), "reflexes and habits: " + settings, settings));
			}
			case AgentAction.AreaPolicy policy -> {
				String problem = Areas.apply(policy.areas(), policy.onlyMineInMineAreas());
				JsonObject data = new JsonObject();
				data.add("areas", Areas.toJson());
				data.addProperty("onlyMineInMineAreas", Areas.onlyMineInMineAreas());
				result.complete(problem == null ? ActionResult.ok(policy.type(), Areas.all().size() + " areas", data) : ActionResult.fail(policy.type(), problem, data));
			}
			default -> result.complete(ActionResult.fail(action.type(), "not an instant action"));
		}
	}

	/**
	 * The harness's reset between benchmark runs: everything this client remembers of the world and its past goes, as
	 * for a client never run before (the saved change ledger, job, litter list and the land it has seen too). Settings (reflexes, habits,
	 * inventory rules, areas, the connection) and the world stay. Client thread; the guardian is idle (it refuses
	 * otherwise), and the running action has been stopped.
	 */
	private ActionResult forget(AgentAction.Forget action) {
		resumeFollowing = null;
		int changes = Changes.forget();
		Litter litter = PiAgentClient.litter();
		int litterLeft = litter == null ? 0 : litter.forgetAll();
		boolean fight = guardian != null && guardian.forget();
		if (housekeeping != null) {
			housekeeping.forget();
		}
		int sightings = Sightings.forget();
		int seen = Seen.forget(Minecraft.getInstance());
		boolean bed = SpawnBed.forget();
		int hurts = Hurts.forget();
		WornOut.take();
		Deaths.forget();
		Doors.forget();
		Footing.forget();
		WorldEdits.forget();
		Areas.forget();
		BuildTask.forget();
		GameEvents.forget();
		JsonObject data = new JsonObject();
		data.addProperty("changes", changes);
		data.addProperty("litter", litterLeft);
		data.addProperty("lastFight", fight);
		data.addProperty("spawnBed", bed);
		data.addProperty("sightings", sightings);
		data.addProperty("seen", seen);
		data.addProperty("hurts", hurts);
		String message = "forgot what this client remembered: " + changes + " changed spots, " + litterLeft + " leftovers, "
			+ (fight ? "the last fight, " : "") + (bed ? "the respawn bed, " : "") + sightings + " sightings, " + seen + " places seen, " + hurts + " hurts (settings kept)";
		PiAgentClient.LOG.info("pi-agent: {}", message);
		return ActionResult.ok(action.type(), message, data);
	}

	/** A preview task answers on its first tick, doing nothing. */
	private static ActionResult previewNow(Minecraft mc, LocalPlayer player, Task task) {
		ActionResult done = task.tick(mc, player);
		return done != null ? done : ActionResult.fail("build", "the preview did not finish");
	}

	private static ActionResult changes(ClientLevel level, LocalPlayer player, AgentAction.ListChanges list) {
		AABB box = Restore.box(list.from(), list.to(), list.radius(), player, true);
		long since = list.minutes() > 0 ? System.currentTimeMillis() - list.minutes() * 60_000L : 0;
		List<Changes.Entry> found = Changes.within(level, box, list.job()).stream().filter(entry -> entry.at >= since).toList();
		JsonObject data = new JsonObject();
		data.addProperty("spots", found.size());
		data.add("byKind", Changes.counts(found));
		data.add("places", Changes.clusters(found));
		if (found.size() <= 30) {
			com.google.gson.JsonArray spots = new com.google.gson.JsonArray();
			found.forEach(entry -> spots.add(entry.toJson()));
			data.add("list", spots);
		}
		String where = box == null ? "" : list.from() != null && list.to() != null ? " in that box" : " within " + (list.radius() > 0 ? list.radius() : 16) + " blocks";
		return ActionResult.ok(list.type(), found.size() + " spots the bot changed are still different" + where
			+ (list.job() == null || list.job().isBlank() ? "" : " (job " + list.job() + ")") + (list.minutes() > 0 ? " (changed in the last " + list.minutes() + " minutes)" : "")
			+ (found.isEmpty() ? "" : ": " + Changes.counts(found)), data);
	}

	private void startTask(AgentAction action, CompletableFuture<ActionResult> result, LocalPlayer player, Task task) {
		Running run = new Running(action, result, player.position());
		run.task = task;
		current = run;
	}

	private static ActionResult lookAt(ClientLevel level, LocalPlayer player, AgentAction.LookAt look) {
		Vec3 target;
		if (look.position() != null) {
			target = new Vec3(look.position().x(), look.position().y(), look.position().z());
		} else if (look.block() != null) {
			target = Vec3.atCenterOf(toBlockPos(look.block()));
		} else if (look.username() != null) {
			AbstractClientPlayer other = Observer.findPlayer(level, look.username());
			if (other == null) {
				return ActionResult.fail(look.type(), look.username() + " is not visible");
			}
			target = other.getEyePosition();
		} else {
			Entity entity = level.getEntity(look.entityId());
			if (entity == null) {
				return ActionResult.fail(look.type(), "no entity with id " + look.entityId() + " is visible");
			}
			target = entity.getBoundingBox().getCenter();
		}
		player.lookAt(EntityAnchorArgument.Anchor.EYES, target);
		net.minecraft.world.entity.monster.Enderman avoided = Gaze.avert(level, player, true);
		JsonObject data = new JsonObject();
		data.addProperty("yaw", player.getYRot());
		data.addProperty("pitch", player.getXRot());
		return ActionResult.ok(look.type(), "looking at " + String.format("%.1f %.1f %.1f", target.x, target.y, target.z)
			+ (avoided == null ? "" : String.format(java.util.Locale.ROOT, " (head tipped to pitch %.0f: that look met the eyes of an enderman %.0f blocks away)",
				player.getXRot(), avoided.distanceTo(player))), data);
	}

	void tick(Minecraft mc) {
		Running run = current;
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.gameMode == null) {
			if (run != null) {
				end(mc, ActionResult.fail(run.action.type(), "left the world"));
			}
			if (paused != null) {
				Paused was = paused;
				paused = null;
				was.run.result.complete(ActionResult.fail(was.run.action.type(), "left the world"));
			}
			stopNavigation();
			return;
		}
		if (run == null) {
			return;
		}
		run.tick++;
		if (System.nanoTime() - run.deadlineNanos > 0) {
			if (run.action instanceof AgentAction.CollectBlock collect) {
				int collected = collectCount(player, run) - run.collectBaseline;
				JsonObject data = collected(run, collected);
				String where = "";
				if (run.task instanceof AreaMineTask mining) {
					JsonObject progress = mining.progress(mc);
					data.add("progress", progress);
					where = progress.has("workingOn") ? "; it was " + (progress.get("phase").getAsString().equals("go") ? "still getting to" : "at")
						+ " the block at " + progress.get("workingOn").toString() + " (" + progress.get("distanceToIt") + " blocks away)" : "";
					if (progress.get("skippedUnreachable").getAsInt() > 0) {
						where += ", after giving up on " + progress.get("skippedUnreachable") + " it could not get to";
					}
				}
				end(mc, ActionResult.fail(collect.type(), "timed out after " + collect.timeoutMs() + " ms with " + collected + " of "
					+ collect.count() + " " + run.collectItem + " collected" + where, data));
				return;
			}
			if (run.task instanceof PickUpTask pick) {
				end(mc, pick.stopped(player, "timed out after " + run.action.timeoutMs() + " ms", null));
				return;
			}
			if (run.task instanceof AttackTask attack) {
				end(mc, attack.stopped(player, "timed out after " + run.action.timeoutMs() + " ms"));
				return;
			}
			if (run.task instanceof LeadTask lead) {
				end(mc, lead.stopped(mc, player, "timed out after " + run.action.timeoutMs() + " ms"));
				return;
			}
			if (run.action instanceof AgentAction.DigBlock dig) {
				end(mc, ActionResult.fail(dig.type(), "timed out after " + dig.timeoutMs() + " ms" + digSoFar(mc, player, run, dig)));
				return;
			}
			Vec3 goal = run.task == null ? walkGoal(mc, run) : null;
			if (goal != null) {
				end(mc, walkFailed(mc, player, run, run.action.type(), goal, "timed out after " + run.action.timeoutMs() + " ms"));
				return;
			}
			end(mc, ActionResult.fail(run.action.type(), "timed out after " + run.action.timeoutMs() + " ms"));
			return;
		}
		// hurt by something other than a fight (a fall, fire, drowning...) down to the agent's limit: stop and say what
		if (Habits.stopWhenHurtAtHealth > 0 && player.getHealth() <= Habits.stopWhenHurtAtHealth) {
			List<Hurts.Hurt> hurts = Hurts.since(run.startedMs);
			if (!hurts.isEmpty()) {
				end(mc, ActionResult.fail(run.action.type(), "stopped: hurt while doing this (" + Hurts.describe(hurts) + "); health " + Math.round(player.getHealth())
					+ "/20, at or below your limit " + Habits.stopWhenHurtAtHealth + " (stopWhenHurtAtHealth)"));
				return;
			}
		}
		if (run.action instanceof AgentAction.CollectBlock && run.tick % 20 == 0 && housekeeping != null) {
			ActionResult full = inventoryFull(player, run);
			if (full != null) {
				end(mc, full);
				return;
			}
		}
		if (run.action instanceof AgentAction.CollectBlock collecting && (run.task == null || run.task instanceof AreaMineTask) && run.collectBlock != null && run.tick % 20 == 10) {
			JsonObject missing = Inventories.missingTool(player, run.collectBlock.defaultBlockState(), Inventories.WORN_USES);
			if (missing != null) {
				// the tool wore out mid-job: say how far it got, so a new one can carry on with the rest
				int collected = collectCount(player, run) - run.collectBaseline;
				JsonObject data = collected(run, collected);
				missing.entrySet().forEach(entry -> data.add(entry.getKey(), entry.getValue()));
				end(mc, ActionResult.fail(collecting.type(), Inventories.describeMissingTool(missing) + ": stopped with " + collected + " of "
					+ collecting.count() + " " + run.collectItem, data));
				return;
			}
		}
		if (Habits.torches && run.tick % 10 == 5 && (run.task == null || run.task.leavesFree(player.blockPosition()))) {
			// mining, or standing where it dug the way itself (whichever action dug it: a dig, a build's clearing, a path dug through)
			boolean mining = run.action instanceof AgentAction.CollectBlock && (run.task == null || run.task instanceof AreaMineTask);
			if (mining || Changes.dugOut(mc.level, player.blockPosition())) {
				Torches.lightUnderground(mc, player);
			}
		}
		if (run.task != null) {
			ActionResult done = run.task.tick(mc, player);
			if (done != null && current == run) {
				end(mc, done);
			}
			return;
		}
		switch (run.action) {
			case AgentAction.MoveTo move -> tickMove(mc, player, run, move);
			case AgentAction.DigBlock dig -> tickDig(mc, player, run, dig);
			case AgentAction.GoToPlayer go -> tickGoToPlayer(mc, player, run, go);
			default -> end(mc, ActionResult.fail(run.action.type(), "no tick handler for " + run.action.type()));
		}
	}

	private void tickMove(Minecraft mc, LocalPlayer player, Running run, AgentAction.MoveTo move) {
		BlockPos target = toBlockPos(move.position());
		Navigator nav = navigator();
		if (nav == null) {
			if (walkToward(mc, player, Vec3.atBottomCenterOf(target), move.range())) {
				end(mc, ActionResult.ok(move.type(), "arrived (straight line)", arrival(player, run)));
			}
			return;
		}
		if (run.steppingDown) {
			tickStepDown(mc, player, run, target);
			return;
		}
		if (!run.diveChecked) {
			// pathfinding only swims along the top of water: under it, swimming is a motor skill of its own
			run.diveChecked = true;
			if (Dive.underWater(mc.level, target, move.range())) {
				run.dive = Dive.down(this, mc.level, target, move.range(), move.dig());
			} else if (player.isUnderWater()) {
				run.dive = Dive.up(this, mc.level, target);
			}
		}
		if (run.dive != null) {
			// the walk to the water is the dive's: navigation is cancelled when the action ends
			run.navStarted = true;
			switch (run.dive.tick(mc, player)) {
				case ARRIVED -> {
					JsonObject data = arrival(player, run);
					run.dive.arrival().entrySet().forEach(entry -> data.add(entry.getKey(), entry.getValue()));
					String note = data.remove("note").getAsString();
					end(mc, ActionResult.ok(move.type(), "arrived; " + note, data));
				}
				case FAILED -> end(mc, walkFailed(mc, player, run, move.type(), Vec3.atBottomCenterOf(target), run.dive.failure()
					+ (player.isUnderWater() ? String.format(java.util.Locale.ROOT, "; under water, air %.0f of %.0f s", Math.max(0, player.getAirSupply()) / 20.0,
						player.getMaxAirSupply() / 20.0) : "")));
				case SURFACED -> {
					run.dive = null;
					run.navStarted = false;
				}
				case RUNNING -> {
				}
			}
			return;
		}
		if (!run.navStarted) {
			run.navStarted = true;
			if (move.dig() && run.stepDowns == 0 && StepDown.wanted(player, target, stepItem(player))) {
				// far below, blocks to step on carried: walking, then stepping down, and only then digging a way (through
				// the roof or the walls it stands on)
				run.stepFirst = true;
				nav.allowDigOut(false);
			}
			nav.goTo(target, move.range());
			return;
		}
		Navigator.State state = nav.poll();
		if (run.nearer != null) {
			// the second leg: as near the goal as walking gets, then the walk fails saying why it could go no further
			if (state.phase() != Navigator.Phase.RUNNING) {
				boolean there = player.blockPosition().equals(run.nearer);
				end(mc, walkFailed(mc, player, run, move.type(), Vec3.atBottomCenterOf(target), run.noPathWhy
					+ (there ? "; went as near the goal as walking gets" : "; could not get nearer either: " + state.message())));
			}
			return;
		}
		if (state.phase() == Navigator.Phase.DONE) {
			end(mc, ActionResult.ok(move.type(), "arrived", arrival(player, run)));
		} else if (state.phase() == Navigator.Phase.FAILED && run.stepFirst && stepDownWanted(player, run, target)) {
			if (run.stepDown == null) {
				run.stepDown = new StepDown(this);
			}
			run.stepDowns++;
			run.steppingDown = true;
			run.stepDown.begin(target);
		} else if (state.phase() == Navigator.Phase.FAILED && run.stepFirst) {
			// down as far as stepping gets it: the rest digging a way
			run.stepFirst = false;
			nav.allowDigOut(true);
			run.navStarted = false;
		} else if (state.phase() == Navigator.Phase.FAILED) {
			String why = state.message() + (move.range() < 1 ? WayAhead.goalSpot(mc.level, target) : "");
			if (state.message().startsWith("no walkable path")) {
				// no way there on foot: a player still walks as near as the ground lets them, where the next step (a
				// block to place, one to break) is in reach
				BlockPos nearer = WayAhead.nearestWalkable(mc.level, player, target);
				if (nearer != null) {
					run.nearer = nearer;
					run.noPathWhy = why;
					PiAgentClient.LOG.info("pi-agent: no walkable path to {}; going as near as walking gets, to {}", target.toShortString(), nearer.toShortString());
					nav.goTo(nearer, 0);
					return;
				}
				why += "; no spot walking reaches is nearer the goal";
			}
			end(mc, walkFailed(mc, player, run, move.type(), Vec3.atBottomCenterOf(target), why));
		} else if (walledOff(run)) {
			end(mc, walkFailed(mc, player, run, move.type(), Vec3.atBottomCenterOf(target), "the only way it found goes through a protected area (" + Areas.lastRefusal() + ")"));
		}
	}

	private static final int MAX_STEP_DOWNS = 8;

	/** A block good to step down on (as for pillars and footholds: quick to break and get back), or null. */
	private static Item stepItem(LocalPlayer player) {
		int index = Inventories.scaffoldBlock(player, 1, true);
		return index < 0 ? null : player.getInventory().getItem(index).getItem();
	}

	/** Another step down toward the goal is worth trying: far below and blocks carried, or on its own step and still above. */
	private static boolean stepDownWanted(LocalPlayer player, Running run, BlockPos target) {
		if (run.stepDowns >= MAX_STEP_DOWNS) {
			return false;
		}
		boolean onOwnStep = run.stepDown != null && run.stepDown.placed().contains(player.blockPosition().below());
		return onOwnStep ? target.getY() < player.getBlockY() : StepDown.wanted(player, target, stepItem(player));
	}

	/** One tick of a step down for move_to: the blocks it leaves standing are its leftovers; after each step, walking again. */
	private void tickStepDown(Minecraft mc, LocalPlayer player, Running run, BlockPos target) {
		StepDown.Result result = run.stepDown.tick(mc, player, stepItem(player));
		if (result == StepDown.Result.RUNNING) {
			return;
		}
		run.steppingDown = false;
		run.navStarted = false;
		Litter litter = PiAgentClient.litter();
		if (litter != null) {
			for (BlockPos pos : run.stepDown.placed()) {
				if (!mc.level.getBlockState(pos).canBeReplaced()) {
					litter.add(mc.level, pos, mc.level.getBlockState(pos).getBlock(), "step down");
				}
			}
		}
		if (result == StepDown.Result.FAILED) {
			PiAgentClient.LOG.info("pi-agent: no step down toward {}: {}", target.toShortString(), run.stepDown.failure());
			run.stepDown.stop(mc);
			run.stepDowns = MAX_STEP_DOWNS;
		}
	}

	/** A walk that did not get there: where it stopped, how far it came and has left, what is in the way, then why. */
	private static ActionResult walkFailed(Minecraft mc, LocalPlayer player, Running run, String type, Vec3 goal, String why) {
		JsonObject progress = WayAhead.progress(mc.level, player, run.start, goal);
		return ActionResult.fail(type, WayAhead.describe(progress) + "; " + why, progress);
	}

	/** Where a walk was headed, for a result that says how far is left: the goal, or the player gone to. */
	private static Vec3 walkGoal(Minecraft mc, Running run) {
		if (run.action instanceof AgentAction.MoveTo move) {
			return Vec3.atBottomCenterOf(toBlockPos(move.position()));
		}
		if (run.action instanceof AgentAction.GoToPlayer go) {
			AbstractClientPlayer other = mc.level == null ? null : Observer.findPlayer(mc.level, go.username());
			if (other != null) {
				return other.position();
			}
			Sightings.Sighting seen = Sightings.last(mc, go.username());
			return seen == null ? null : seen.position();
		}
		return null;
	}

	/** Pathfinding keeps trying to dig through a protected area: no way there the agent allowed. */
	private static boolean walledOff(Running run) {
		return Areas.refusals() - run.refusalsAtStart > WALLED_OFF_REFUSALS;
	}

	private static final int WALLED_OFF_REFUSALS = 40;

	private void tickGoToPlayer(Minecraft mc, LocalPlayer player, Running run, AgentAction.GoToPlayer go) {
		AbstractClientPlayer target = Observer.findPlayer(mc.level, go.username());
		if (target == null) {
			// out of sight (further than the client loads): head for where they were last seen, then look again
			Sightings.Sighting seen = Sightings.last(mc, go.username());
			if (seen == null) {
				end(mc, ActionResult.fail(go.type(), go.username() + " is not visible and has not been seen recently"));
				return;
			}
			BlockPos spot = BlockPos.containing(seen.position());
			Navigator nav = navigator();
			if (run.lastSeenGoal == null || !run.lastSeenGoal.equals(spot)) {
				run.lastSeenGoal = spot;
				run.navStarted = false;
				if (nav != null) {
					nav.goTo(spot, 2);
					run.navStarted = true;
				}
			}
			boolean there = player.position().distanceTo(seen.position()) <= 3;
			if (nav == null) {
				there |= walkToward(mc, player, seen.position(), 2);
			} else if (!there && nav.poll().phase() == Navigator.Phase.FAILED) {
				end(mc, walkFailed(mc, player, run, go.type(), seen.position(), go.username() + " is not visible; could not get to where they were last seen (" + seen.describe() + ")"));
				return;
			}
			if (there) {
				end(mc, ActionResult.fail(go.type(), go.username() + " is not here any more: went to where they were last seen (" + seen.describe() + ")"));
			}
			return;
		}
		if (run.lastSeenGoal != null) {
			// in sight again: plan to the player themselves
			run.lastSeenGoal = null;
			run.navStarted = false;
		}
		if (player.position().distanceTo(target.position()) <= go.range() + 0.5) {
			JsonObject data = arrival(player, run);
			data.addProperty("distanceToPlayer", player.position().distanceTo(target.position()));
			end(mc, ActionResult.ok(go.type(), "arrived near " + go.username(), data));
			return;
		}
		Navigator nav = navigator();
		if (nav == null) {
			walkToward(mc, player, target.position(), go.range());
			return;
		}
		// re-aim when the player has moved more than two blocks from where the path was planned to
		if (!run.navStarted || run.goalTarget.distSqr(target.blockPosition()) > 4) {
			run.navStarted = true;
			run.goalTarget = target.blockPosition();
			nav.goTo(target.blockPosition(), go.range());
			return;
		}
		Navigator.State state = nav.poll();
		if (state.phase() == Navigator.Phase.FAILED) {
			end(mc, walkFailed(mc, player, run, go.type(), target.position(), state.message()));
		} else if (walledOff(run)) {
			end(mc, walkFailed(mc, player, run, go.type(), target.position(), "the only way it found goes through a protected area (" + Areas.lastRefusal() + ")"));
		}
	}

	/**
	 * Gathering with nowhere to put it: no room for what is being collected and nothing the rules let go (the reflex
	 * throws that away first). Ends the collection, saying so, instead of mining for nothing.
	 */
	private ActionResult inventoryFull(LocalPlayer player, Running run) {
		Set<Item> wanted = protectedItems();
		if (wanted.isEmpty() || wanted.stream().anyMatch(item -> Housekeeping.roomFor(player, item))
			|| housekeeping.discardableSlots(player, wanted) > 0) {
			return null;
		}
		int collected = collectCount(player, run) - run.collectBaseline;
		JsonObject data = collected(run, collected);
		data.addProperty("inventoryFull", true);
		String message = "the inventory is full (" + Housekeeping.SLOTS + " slots, nothing the rules let go): stopped with " + collected + " "
			+ run.collectItem + "; put things in a chest (minecraft_tidy_inventory with a chest) or let something go (minecraft_inventory_rules)";
		return collected > 0 ? ActionResult.ok(run.action.type(), message, data) : ActionResult.fail(run.action.type(), message, data);
	}

	/** How many of the collected drops the player holds (any of them, for a tag or list). */
	private static int collectCount(LocalPlayer player, Running run) {
		if (run.collectItems.isEmpty()) {
			return Observer.countItem(player, run.collectItem);
		}
		int count = 0;
		for (Identifier item : run.collectItems) {
			count += Observer.countItem(player, item);
		}
		return count;
	}

	private static JsonObject collected(Running run, int collected) {
		JsonObject data = new JsonObject();
		data.addProperty("item", run.collectItem.toString());
		data.addProperty("collected", collected);
		if (run.collectItems.size() > 1) {
			JsonArray items = new JsonArray();
			run.collectItems.stream().map(Identifier::toString).sorted().forEach(items::add);
			data.add("counting", items);
		}
		return data;
	}

	private void tickDig(Minecraft mc, LocalPlayer player, Running run, AgentAction.DigBlock dig) {
		BlockPos pos = toBlockPos(dig.position());
		if (run.pickupData != null) {
			tickPickup(mc, player, run, dig, pos);
			return;
		}
		if (run.knownDrops == null) {
			run.knownDrops = new java.util.HashSet<>();
			for (ItemEntity item : drops(mc.level, pos)) {
				run.knownDrops.add(item.getId());
			}
			run.spotDrops = new java.util.HashSet<>(run.knownDrops);
			run.aboveAtStart = mc.level.getBlockState(pos.above());
		}
		BlockState state = mc.level.getBlockState(pos);
		boolean dropped = newDropAt(mc.level, pos, run);
		if (run.brokenBlock == null && state.getDestroySpeed(mc.level, pos) < 0) {
			end(mc, ActionResult.fail(dig.type(), BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " at " + pos.toShortString() + " cannot be broken"));
			return;
		}
		// water or lava itself is no block to break; one that fills the spot once the block is gone (ice melting, water
		// flowing into the hole) means the block broke
		boolean liquid = state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock;
		if (run.brokenBlock == null && liquid) {
			end(mc, ActionResult.fail(dig.type(), BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath() + " at " + pos.toShortString()
				+ " is a liquid: it does not break (a bucket takes up a source; a block put in its place displaces it)"));
			return;
		}
		if (run.brokenBlock == null && run.note == null && CropTask.isCrop(state.getBlock()) && !CropTask.ripe(state)) {
			run.note = "; it was still growing (" + CropTask.growth(state) + "), so it dropped only what an unripe plant drops";
		}
		if (state.isAir() || liquid) {
			if (run.brokenBlock == null) {
				end(mc, ActionResult.fail(dig.type(), "there is no block at " + pos.toShortString()));
				return;
			}
			if (!run.breaking) {
				run.breaking = true;
				run.breakConfirmed = false;
			}
			// the client shows a block it broke as air at once; air the server has answered for, or the block's drops, is
			// a break the server made
			if (dropped || !predicted(mc.level, pos)) {
				run.breakConfirmed = true;
			}
			if (++run.airTicks >= CONFIRM_TICKS) {
				if (liquid) {
					run.note = (run.note == null ? "" : run.note) + "; " + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath() + " took its place";
				}
				JsonObject data = arrival(player, run);
				data.addProperty("block", run.brokenBlock);
				data.add("position", dig.position().toJson());
				if (dig.pickup()) {
					run.pickupData = data;
					run.pickupFrom = run.tick;
					return;
				}
				end(mc, ActionResult.ok(dig.type(), "broke " + run.brokenBlock + (run.note == null ? "" : run.note), data));
			}
			return;
		}
		// back after it broke. A break the server refuses comes back with nothing dropped, and the server never says air
		// there: dig again (the refusal may pass). After a break the server made, something put it back (live 2026-11-16:
		// a penned snow golem lays snow where it stands; dug again and again for 15 s, 89 snowballs strewn): breaking it
		// again would go on as long as that does, so it stops and says so.
		boolean cameBack = false;
		if (run.breaking) {
			run.breaking = false;
			cameBack = run.breakConfirmed || dropped || state.getBlock() != run.brokenState.getBlock();
			run.putBackTick = cameBack ? -1 : run.tick;
		} else if (dropped && run.putBackTick >= 0 && run.tick - run.putBackTick <= DROP_APPEAR_TICKS) {
			// its drop came after the block was back: that was a break too
			cameBack = true;
		}
		if (cameBack) {
			run.breaks++;
			stopDigging(mc, run);
			JsonObject data = arrival(player, run);
			data.addProperty("block", run.brokenBlock);
			data.add("position", dig.position().toJson());
			data.addProperty("cameBack", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
			run.note = (run.note == null ? "" : run.note) + "; " + backAfterBreak(mc, player, pos, state, run);
			if (dig.pickup()) {
				run.pickupData = data;
				run.pickupFrom = run.tick;
				return;
			}
			end(mc, ActionResult.ok(dig.type(), "broke " + run.brokenBlock + run.note, data));
			return;
		}
		run.airTicks = 0;
		run.brokenBlock = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
		run.brokenState = state;
		net.minecraft.world.phys.BlockHitResult directHit = null;
		if (dig.direct()) {
			if (pos.equals(player.getOnPos()) || Footing.dropIfBroken(mc.level, player, pos) > 0) {
				end(mc, ActionResult.fail(dig.type(), "direct: this block supports your feet at " + player.blockPosition().toShortString()));
				return;
			}
			directHit = Reach.directHit(mc.level, player, pos, null);
			if (directHit == null) {
				end(mc, ActionResult.fail(dig.type(), Reach.directMiss(mc.level, player, pos, null)));
				return;
			}
		} else if (!run.digStarted && !footing(mc, player, run, dig, pos)) {
			return;
		}

		Vec3 center = Vec3.atCenterOf(pos);
		Vec3 eye = player.getEyePosition();
		double reach = player.blockInteractionRange() - REACH_MARGIN;
		if (!dig.direct() && eye.distanceTo(center) > reach) {
			stopDigging(mc, run);
			Navigator nav = navigator();
			if (nav != null) {
				if (!run.navStarted) {
					run.navStarted = true;
					nav.goToReach(pos);
					return;
				}
				Navigator.State navState = nav.poll();
				if (navState.phase() == Navigator.Phase.FAILED && !run.triedNear) {
					// nowhere to stand right next to it (a ceiling block): within arm's length will do
					run.triedNear = true;
					nav.goTo(pos, 4);
				} else if (navState.phase() == Navigator.Phase.FAILED) {
					end(mc, ActionResult.fail(dig.type(), "could not reach the block " + Reach.shortBy(player, pos) + ": " + navState.message()));
				} else if (navState.phase() == Navigator.Phase.DONE) {
					// arrived but still out of reach (the goal allows standing next to it): get closer on foot, but not off a ledge
					double range = Math.sqrt(Math.max(0, reach * reach - Math.pow(center.y - eye.y, 2)));
					int drop = Math.hypot(center.x - player.getX(), center.z - player.getZ()) > range ? Footing.dropAhead(mc.level, player, center) : 0;
					if (drop > Footing.SAFE_DROP) {
						end(mc, ActionResult.fail(dig.type(), "cannot get within reach of " + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath() + " at "
							+ pos.toShortString() + " without stepping off a drop of " + drop + " blocks; get there another way (a way down, or from below)"));
						return;
					}
					walkToward(mc, player, center, range);
				}
				return;
			}
			double dy = center.y - eye.y;
			if (Math.abs(dy) > reach) {
				end(mc, ActionResult.fail(dig.type(), "block is out of vertical reach and pathfinding is not installed"));
				return;
			}
			walkToward(mc, player, center, Math.sqrt(reach * reach - dy * dy));
			return;
		}
		BlockPos blocking = dig.direct() || run.digStarted ? null : Reach.blockingSight(mc.level, player, pos);
		if (blocking != null) {
			// in reach but behind something: a player has to see a block to break it, so go where it can be seen
			Navigator nav = navigator();
			if (nav != null && !run.sightTried) {
				run.sightTried = true;
				run.navStarted = true;
				nav.goToReach(pos);
				return;
			}
			if (nav != null && run.navStarted && nav.poll().phase() == Navigator.Phase.RUNNING) {
				return;
			}
			end(mc, ActionResult.fail(dig.type(), "cannot see " + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath() + " at " + pos.toShortString()
				+ " from anywhere it can stand: " + BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(blocking).getBlock()).getPath() + " at "
				+ blocking.toShortString() + " is in the way"));
			return;
		}
		if (run.navStarted && navigator() != null) {
			navigator().cancel();
			run.navStarted = false;
		}
		releaseMovement(mc);
		player.lookAt(EntityAnchorArgument.Anchor.EYES, directHit == null ? center : directHit.getLocation());
		Direction face = directHit == null ? facing(eye.subtract(center)) : directHit.getDirection();
		if (!run.toolChosen) {
			run.toolChosen = true;
			int tool = Inventories.bestTool(player, state);
			ItemStack used = tool >= 0 ? player.getInventory().getItem(tool) : player.getMainHandItem();
			// judged now: a tool on its last use is gone once the block breaks
			run.dugWithTool = Inventories.toolSpeed(used, state) > 1.01f;
			JsonObject missing = Inventories.missingTool(player, state, 2);
			if (missing != null && !used.isCorrectToolForDrops(state)) {
				// breaking it anyway is a player's choice (clearing the way): slow, and nothing drops
				run.note = "; " + Inventories.describeMissingTool(missing) + ", so it dropped nothing";
			}
			if (tool >= 0) {
				Inventories.holdInMainHand(mc, player, tool);
			} else {
				Inventories.sparePoorTool(player, state);
			}
		}
		if (!run.digStarted) {
			mc.gameMode.startDestroyBlock(pos, face);
			run.digStarted = true;
		} else {
			mc.gameMode.continueDestroyBlock(pos, face);
		}
		// as vanilla's Minecraft.continueAttack does after continueDestroyBlock
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
	}

	/**
	 * Whether {@code pos} can be broken from where the player stands without dropping it more than three blocks (a
	 * player does not dig out the ground from under its own feet over a drop). When not, it walks once to a spot beside
	 * the block to break it from, and fails saying so when there is none it can get to.
	 */
	private boolean footing(Minecraft mc, LocalPlayer player, Running run, AgentAction.DigBlock dig, BlockPos pos) {
		Navigator nav = navigator();
		if (run.footingNav) {
			if (nav != null && nav.poll().phase() == Navigator.Phase.RUNNING) {
				return false;
			}
			run.footingNav = false;
		}
		int drop = Footing.dropIfBroken(mc.level, player, pos);
		if (drop <= Footing.SAFE_DROP) {
			return true;
		}
		List<BlockPos> spots = run.footingTried || nav == null ? List.of() : Footing.standingSpots(mc.level, player, pos, player.blockInteractionRange() - REACH_MARGIN);
		if (!spots.isEmpty()) {
			run.footingTried = true;
			run.footingNav = true;
			run.navStarted = true;
			releaseMovement(mc);
			nav.goToAny(spots);
			return false;
		}
		end(mc, ActionResult.fail(dig.type(), Footing.standingOn(mc.level, pos, drop)));
		return false;
	}

	/** Ticks to wait for a broken block's drop to appear, and the most spent walking to pick drops up. */
	private static final int DROP_APPEAR_TICKS = 10;
	private static final int PICKUP_LIMIT_TICKS = 100;

	/** Item entities lying within a couple of blocks of a block (where its drops land). */
	private static List<ItemEntity> drops(ClientLevel level, BlockPos pos) {
		return level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(pos).inflate(2.5), ItemEntity::isAlive);
	}

	/** After a dig: walk over the block's new drops until they are picked up, they are out of the way, or time is up. */
	private void tickPickup(Minecraft mc, LocalPlayer player, Running run, AgentAction.DigBlock dig, BlockPos pos) {
		int waited = run.tick - run.pickupFrom;
		ItemEntity nearest = null;
		for (ItemEntity item : drops(mc.level, pos)) {
			if (!run.knownDrops.contains(item.getId()) && (nearest == null || item.distanceToSqr(player) < nearest.distanceToSqr(player))) {
				nearest = item;
			}
		}
		if (nearest == null && waited < DROP_APPEAR_TICKS) {
			return;
		}
		if (nearest == null || waited > PICKUP_LIMIT_TICKS) {
			boolean left = nearest != null;
			run.pickupData.addProperty("pickedUp", !left);
			String message = "broke " + run.brokenBlock + (run.note == null ? "" : run.note) + (left ? "; its drop is still at " + nearest.blockPosition().toShortString() : "");
			Block dug = resolveBlock(run.brokenBlock).orElse(null);
			if (dug != null && CropTask.isCrop(dug) && Habits.replant && !run.pickupData.has("cameBack")) {
				boolean replanted = CropTask.replant(mc, player, pos, dug);
				run.pickupData.addProperty("replanted", replanted);
				message += replanted ? "; replanted it" : "; not replanted (no seed, or out of reach)";
			}
			end(mc, ActionResult.ok(dig.type(), message, run.pickupData));
			return;
		}
		// lying in a pocket a player cannot stand in: open it from above first (the time this takes is not held against it)
		if (run.pocket == null) {
			run.pocket = new Pocket(this);
		}
		if ((run.pocket.busy() || Pocket.openingFor(mc.level, nearest) != null) && run.pocket.tick(mc, player, nearest)) {
			run.pickupFrom++;
			return;
		}
		Vec3 to = nearest.position();
		boolean level = Math.abs(to.y - player.getY()) < 1.2 && !Pocket.dropInto(mc.level, player, nearest);
		if (level && Guardian.safeToward(mc.level, player, to.subtract(player.position()))) {
			if (run.pickupNav && navigator() != null) {
				navigator().cancel();
				run.pickupNav = false;
			}
			walkToward(mc, player, to, 0.2);
			return;
		}
		Navigator nav = navigator();
		if (nav == null) {
			// no safe straight way and no pathfinding: leave it
			run.pickupFrom = run.tick - PICKUP_LIMIT_TICKS - 1;
			return;
		}
		if (!run.pickupNav || nav.poll().phase() != Navigator.Phase.RUNNING) {
			run.pickupNav = true;
			nav.goTo(nearest.blockPosition(), Pocket.range(mc.level, player, nearest));
		}
	}

	private static JsonObject arrival(LocalPlayer player, Running run) {
		JsonObject data = new JsonObject();
		data.add("position", vec(player.position()));
		data.addProperty("distanceMoved", player.position().distanceTo(run.start));
		return data;
	}

	/** Crops named by what they grow (a player says "the carrots" or "carrot"; the block is minecraft:carrots). */
	private static final java.util.Map<String, String> CROP_NAMES = java.util.Map.of("minecraft:carrot", "minecraft:carrots", "minecraft:potato", "minecraft:potatoes",
		"minecraft:beetroot", "minecraft:beetroots");

	static Optional<Block> resolveBlock(String id) {
		Identifier key = Identifier.tryParse(CROP_NAMES.getOrDefault(id, id));
		return key == null ? Optional.empty() : BuiltInRegistries.BLOCK.getOptional(key);
	}

	/** Faces and walks toward {@code target}; true (keys released) once within {@code range} blocks horizontally. */
	static boolean walkToward(Minecraft mc, LocalPlayer player, Vec3 target, double range) {
		double dx = target.x - player.getX();
		double dz = target.z - player.getZ();
		if (dx * dx + dz * dz <= range * range) {
			releaseMovement(mc);
			return true;
		}
		float yaw = (float)(Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(0.0F);
		mc.options.keyUp.setDown(true);
		// up what it bumps into, unless the jump would carry it over the edge of a drop
		mc.options.keyJump.setDown(player.horizontalCollision && player.onGround() && Footing.safeToJump(mc.level, player, new Vec3(dx, 0, dz)));
		return false;
	}

	static Direction facing(Vec3 fromBlockToEye) {
		double ax = Math.abs(fromBlockToEye.x);
		double ay = Math.abs(fromBlockToEye.y);
		double az = Math.abs(fromBlockToEye.z);
		if (ay >= ax && ay >= az) {
			return fromBlockToEye.y > 0 ? Direction.UP : Direction.DOWN;
		}
		if (ax >= az) {
			return fromBlockToEye.x > 0 ? Direction.EAST : Direction.WEST;
		}
		return fromBlockToEye.z > 0 ? Direction.SOUTH : Direction.NORTH;
	}

	/**
	 * Where a dig that ran out of time had got to: still getting to the block, or breaking it, with how long breaking it
	 * takes at the speed it is going (the tool held, and a head under water or no ground underfoot, which slow it).
	 */
	private static String digSoFar(Minecraft mc, LocalPlayer player, Running run, AgentAction.DigBlock dig) {
		BlockPos pos = toBlockPos(dig.position());
		BlockState state = mc.level.getBlockState(pos);
		if (run.pickupData != null) {
			return " picking up what it dropped";
		}
		String again = run.breaks > 0 ? " (broke it " + run.breaks + (run.breaks == 1 ? " time" : " times") + "; it kept coming back)" : "";
		if (state.isAir() && run.brokenState != null) {
			// shown broken this instant, waiting on the server's word: the block it is breaking
			state = run.brokenState;
		} else if (state.isAir()) {
			return " picking up what it dropped";
		}
		String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		if (!run.digStarted) {
			return " before it began breaking " + name + " at " + pos.toShortString() + " (" + Math.round(Math.sqrt(player.blockPosition().distSqr(pos))) + " blocks away)";
		}
		float perTick = state.getDestroyProgress(player, mc.level, pos);
		List<String> slowed = new java.util.ArrayList<>();
		if (player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) {
			slowed.add("its head under water");
		}
		if (!player.onGround()) {
			slowed.add("no ground under its feet");
		}
		String held = player.getMainHandItem().isEmpty() ? "a bare hand" : BuiltInRegistries.ITEM.getKey(player.getMainHandItem().getItem()).getPath();
		return " breaking " + name + " at " + pos.toShortString() + ": with " + held + (slowed.isEmpty() ? "" : " and " + String.join(" and ", slowed))
			+ " it takes about " + (perTick <= 0 ? "forever" : Math.round(1 / (perTick * 20)) + " s") + again;
	}

	/** Whether the block at {@code pos} shows the client's own prediction (it broke it) with no word from the server yet. */
	private static boolean predicted(ClientLevel level, BlockPos pos) {
		return ((BlockStatePredictionAccessor)((ClientLevelAccessor)level).piagent$predictions()).piagent$unconfirmed().containsKey(pos.asLong());
	}

	/** Whether an item entity appeared at the dug block since the last tick (each is counted once). */
	private static boolean newDropAt(ClientLevel level, BlockPos pos, Running run) {
		boolean found = false;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(pos).inflate(1), ItemEntity::isAlive)) {
			found |= run.spotDrops.add(item.getId());
		}
		return found;
	}

	/**
	 * What is known of a block back where it was just broken: whether the same block or another took its place, a
	 * falling block from above, and who stands on it or in its space (or, with nobody there, the nearest within two
	 * blocks). Facts only: the agent judges what put it back.
	 */
	private static String backAfterBreak(Minecraft mc, LocalPlayer player, BlockPos pos, BlockState state, Running run) {
		String now = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		boolean same = run.brokenState != null && state.getBlock() == run.brokenState.getBlock();
		StringBuilder text = new StringBuilder(same ? "it came back right after" : now + " took its place right after");
		List<String> facts = new java.util.ArrayList<>();
		BlockState above = mc.level.getBlockState(pos.above());
		if (run.aboveAtStart != null && run.aboveAtStart.getBlock() instanceof net.minecraft.world.level.block.Fallable
			&& run.aboveAtStart.getBlock() == state.getBlock() && above.getBlock() != run.aboveAtStart.getBlock()) {
			facts.add("the " + now + " above it fell into its place");
		}
		net.minecraft.world.phys.AABB space = new net.minecraft.world.phys.AABB(pos.getX() + 0.01, pos.getY(), pos.getZ() + 0.01, pos.getX() + 0.99, pos.getY() + 1.01, pos.getZ() + 0.99);
		List<net.minecraft.world.entity.Entity> there = mc.level.getEntities(player, space, entity -> entity.isAlive() && !(entity instanceof ItemEntity)
			&& !(entity instanceof net.minecraft.world.entity.ExperienceOrb));
		for (net.minecraft.world.entity.Entity entity : there.subList(0, Math.min(2, there.size()))) {
			facts.add(who(entity) + (entity.getY() > pos.getY() ? " stands on it" : " is in its space"));
		}
		if (there.isEmpty() && facts.isEmpty()) {
			Vec3 center = Vec3.atCenterOf(pos);
			mc.level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new net.minecraft.world.phys.AABB(pos).inflate(2), entity -> entity != player && entity.isAlive())
				.stream().min(java.util.Comparator.comparingDouble(entity -> entity.distanceToSqr(center)))
				.ifPresent(entity -> facts.add(who(entity) + " is " + Math.max(1, Math.round(Math.sqrt(entity.distanceToSqr(center)))) + " blocks from it"));
		}
		if (!facts.isEmpty()) {
			text.append(" (").append(String.join("; ", facts)).append(")");
		}
		return text.toString();
	}

	/** A player by name, anything else as "a snow_golem" (its registry id). */
	private static String who(Entity entity) {
		if (entity instanceof net.minecraft.world.entity.player.Player other) {
			return other.getGameProfile().name();
		}
		String id = net.minecraft.world.entity.EntityType.getKey(entity.getType()).getPath();
		return ("aeiou".indexOf(id.charAt(0)) >= 0 ? "an " : "a ") + id;
	}

	private void end(Minecraft mc, ActionResult result) {
		Running run = current;
		// a respawn bed this action broke is news for its result: looked for before it is no longer the running action
		SpawnBed.check(mc, run != null && !run.reflex);
		current = null;
		releaseMovement(mc);
		if (run != null) {
			stopDigging(mc, run);
			if (run.stepDown != null) {
				run.stepDown.stop(mc);
			}
			if (run.dive != null) {
				run.dive.stop(mc);
			}
			if ((run.navStarted || run.pickupNav) && navigator != null) {
				navigator.cancel();
			}
			if (run.task != null) {
				try {
					run.task.stop(mc);
				} catch (RuntimeException e) {
					PiAgentClient.LOG.warn("pi-agent: cleaning up {} failed", run.action.type(), e);
				}
			}
			run.result.complete(finalResult(mc, run, result));
		}
	}

	/** An action's result with what it left standing, the respawn bed it broke, what hurt it, what it broke by hand and what wore out. */
	private static ActionResult finalResult(Minecraft mc, Running run, ActionResult result) {
		return withLeftStanding(mc, run, withSpawnBed(withHurts(mc, run, withWornOut(run, withHandBreaking(mc, run, result)))));
	}

	/** What the player held or wore that broke since the last result (in this action or a fight before it), added to its result. */
	private static ActionResult withWornOut(Running run, ActionResult result) {
		List<String> broken = run.reflex ? List.of() : WornOut.take();
		if (broken.isEmpty()) {
			return result;
		}
		JsonObject data = result.data() == null ? new JsonObject() : result.data();
		JsonArray items = new JsonArray();
		broken.forEach(items::add);
		data.add("wornOut", items);
		String note = "your " + String.join(" and ", broken).replace("minecraft:", "") + " wore out and broke";
		return new ActionResult(result.ok(), result.action(), (result.message() == null ? "" : result.message()) + "; " + note, data);
	}

	/**
	 * What the action put up only for itself and left standing (a pillar a build or a felling ran out of time on, a foothold
	 * a walk left), added to its result: where and how tall, so the agent knows what it owes the world (it is on the litter
	 * list for clean_up). Not for clean_up itself, which says what it took and what it could not.
	 */
	private static ActionResult withLeftStanding(Minecraft mc, Running run, ActionResult result) {
		Litter litter = PiAgentClient.litter();
		if (litter == null || run.reflex || run.action instanceof AgentAction.CleanUp || mc.level == null || mc.player == null) {
			return result;
		}
		List<Litter.Entry> left = litter.here(mc.level, mc.player).stream().filter(entry -> entry.at() >= run.startedMs).toList();
		if (left.isEmpty()) {
			return result;
		}
		JsonArray columns = Litter.columns(left);
		List<String> said = new java.util.ArrayList<>();
		for (int i = 0; i < Math.min(3, columns.size()); i++) {
			said.add(columns.get(i).getAsJsonObject().get("text").getAsString());
		}
		JsonObject data = result.data() == null ? new JsonObject() : result.data();
		data.add("leftStanding", columns);
		String note = "left standing what it put up only for itself: " + String.join("; ", said) + (columns.size() > 3 ? "; and " + (columns.size() - 3) + " more" : "")
			+ " (" + left.size() + " block" + (left.size() == 1 ? "" : "s") + " in all, on the litter list: minecraft_clean_up takes them away)";
		return new ActionResult(result.ok(), result.action(), (result.message() == null ? "" : result.message()) + "; " + note, data);
	}

	/** dig_block and collect_block took this long a call breaking by hand before it is worth a mention (a log is 3 s, dirt under 1). */
	private static final double BY_HAND_MENTION_SECONDS = 2;

	/** The blocks a dig or a collection broke by hand that a tool kind not carried breaks faster, added to its result. */
	private static ActionResult withHandBreaking(Minecraft mc, Running run, ActionResult result) {
		if (!(run.action instanceof AgentAction.DigBlock || run.action instanceof AgentAction.CollectBlock) || run.dugWithTool || mc.level == null || mc.player == null) {
			return result;
		}
		JsonObject byHand = HandBreaking.of(mc.player, HandBreaking.dug(mc.level, run.edits, run.action.type()), BY_HAND_MENTION_SECONDS);
		if (byHand == null) {
			return result;
		}
		JsonObject data = result.data() == null ? new JsonObject() : result.data();
		data.add("brokenByHand", byHand);
		return new ActionResult(result.ok(), result.action(), (result.message() == null ? "" : result.message()) + "; " + HandBreaking.describe(byHand), data);
	}

	/** The respawn bed this action broke, added to its result. */
	private static ActionResult withSpawnBed(ActionResult result) {
		String note = SpawnBed.takeNote();
		if (note == null) {
			return result;
		}
		JsonObject data = result.data() == null ? new JsonObject() : result.data();
		data.addProperty("spawnBedGone", true);
		return new ActionResult(result.ok(), result.action(), (result.message() == null ? "" : result.message()) + "; " + note, data);
	}

	/** What hurt the player during the action (outside fights), added to its result. */
	private static ActionResult withHurts(Minecraft mc, Running run, ActionResult result) {
		List<Hurts.Hurt> hurts = Hurts.since(run.startedMs);
		if (hurts.isEmpty() || (result.message() != null && result.message().startsWith("stopped: hurt"))) {
			return result;
		}
		String health = mc.player == null ? "" : "; health " + Math.round(mc.player.getHealth()) + "/20";
		return new ActionResult(result.ok(), result.action(), (result.message() == null ? "" : result.message()) + " [hurt during this: " + Hurts.describe(hurts) + health + "]", result.data());
	}

	private void stopNavigation() {
		following = null;
		if (navigator != null) {
			navigator.cancel();
		}
	}

	private static void stopDigging(Minecraft mc, Running run) {
		if (run.digStarted && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		run.digStarted = false;
	}

	/**
	 * Whether nothing moves the body now and nothing means it to: no movement key, no path, no follow, the guardian
	 * leaving it alone (or only eating), and no action but one done from where it is. Walks and building move it down a
	 * ladder by letting it slide, so while they run it is theirs. Client thread.
	 */
	boolean keepsStill(Minecraft mc) {
		if (following != null || navigator != null && navigator.hasPath() || guardian != null && guardian.active() && !guardian.eating()) {
			return false;
		}
		if (mc.options.keyUp.isDown() || mc.options.keyDown.isDown() || mc.options.keyLeft.isDown() || mc.options.keyRight.isDown() || mc.options.keyJump.isDown()) {
			return false;
		}
		return current == null || switch (current.action) {
			case AgentAction.PlaceBlock place -> true;
			case AgentAction.DigBlock dig -> true;
			case AgentAction.ActivateBlock activate -> true;
			case AgentAction.UseItem use -> true;
			case AgentAction.EquipItem equip -> true;
			case AgentAction.CraftItem craft -> true;
			default -> false;
		};
	}

	static void releaseMovement(Minecraft mc) {
		mc.options.keyUp.setDown(false);
		mc.options.keyJump.setDown(false);
	}

	static BlockPos toBlockPos(AgentAction.IntPos pos) {
		return new BlockPos(pos.x(), pos.y(), pos.z());
	}

	static JsonObject vec(Vec3 v) {
		JsonObject json = new JsonObject();
		json.addProperty("x", v.x);
		json.addProperty("y", v.y);
		json.addProperty("z", v.z);
		return json;
	}
}
