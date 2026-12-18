package dev.timstewart.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * An action request in the same JSON shape as the TypeScript {@code MinecraftAction} union ({@code src/protocol/types.ts}),
 * plus three the survival watchdog uses ({@code eat}, {@code attack_entity}, {@code retreat}), the operator's
 * {@code connect} and the benchmark harness's {@code forget}. Unknown types are rejected with
 * {@link UnsupportedActionException}.
 */
public sealed interface AgentAction {
	long DEFAULT_TIMEOUT_MS = 30_000;
	long MAX_TIMEOUT_MS = 300_000;

	String type();

	long timeoutMs();

	/** No automatic travel. Distinct wire types make an older mod refuse rather than silently ignore the limit. */
	default boolean direct() { return false; }

	record IntPos(int x, int y, int z) {
		static IntPos parse(JsonObject json, String field) {
			JsonElement element = json.get(field);
			if (element == null || !element.isJsonObject()) {
				throw new IllegalArgumentException(field + " must be an object {x, y, z}");
			}
			JsonObject pos = element.getAsJsonObject();
			return new IntPos(coordinate(pos, "x", field), coordinate(pos, "y", field), coordinate(pos, "z", field));
		}

		private static int coordinate(JsonObject pos, String axis, String field) {
			JsonElement value = pos.get(axis);
			if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
				throw new IllegalArgumentException(field + "." + axis + " must be a number");
			}
			double d = value.getAsDouble();
			if (!Double.isFinite(d) || Math.abs(d) > 30_000_000) {
				throw new IllegalArgumentException(field + "." + axis + " is out of range");
			}
			return (int)Math.floor(d);
		}

		public JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("x", x);
			json.addProperty("y", y);
			json.addProperty("z", z);
			return json;
		}
	}

	/**
	 * Walk to within {@code range} blocks of the block. Uses Baritone's pathfinding when it is installed (walking only,
	 * pushing through leaves; with {@code dig}, digging through what is in the way when there is no walkable path), else a
	 * straight line. With {@code stepIn}, it walks beside the block and takes the last step into it even where that is no
	 * ground to stand on (StepInTask).
	 */
	record MoveTo(IntPos position, double range, long timeoutMs, boolean dig, boolean stepIn, boolean direct) implements AgentAction {
		public MoveTo {
			if (direct && (dig || stepIn)) {
				throw new IllegalArgumentException("direct steps cannot dig or stepIn");
			}
		}

		@Override
		public String type() {
			return "move_to";
		}
	}

	/** Walk into reach of the block (pathfinding when Baritone is installed), then break it with what is in hand. */
	/** {@code pickup} (default true): afterwards, walk over and pick up what the block dropped. */
	record DigBlock(IntPos position, long timeoutMs, boolean pickup, boolean direct) implements AgentAction {
		public DigBlock {
			pickup = pickup && !direct;
		}

		@Override
		public String type() {
			return "dig_block";
		}
	}

	/** Send a public chat message. Slash commands are refused: the agent never runs commands. */
	record Chat(String message) implements AgentAction {
		@Override
		public String type() {
			return "chat";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** Walk (pathfinding) to within {@code range} blocks of a player that is currently visible. */
	record GoToPlayer(String username, double range, long timeoutMs, boolean dig) implements AgentAction {
		@Override
		public String type() {
			return "go_to_player";
		}
	}

	/** Keep following a visible player at about {@code range} blocks until cancelled or superseded. Answers at once. */
	record FollowPlayer(String username, double range) implements AgentAction {
		@Override
		public String type() {
			return "follow_player";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/**
	 * Nearest loaded blocks of one type within {@code radius} blocks, nearest first. {@code exposed}: only blocks with a
	 * side open to the air (in a cliff, a cave, on the surface), not buried ones. {@code source}: fluids only where they
	 * are a source (what a bucket picks up).
	 */
	record FindBlock(String block, int radius, int count, boolean exposed, boolean source) implements AgentAction {
		@Override
		public String type() {
			return "find_block";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/**
	 * Mine {@code count} blocks of one type (pathfinding to them and picking up the drops), never inside the agent's
	 * protected areas; with {@code area}, only inside that mine area. With {@code until} (an item id or {@code #tag}),
	 * {@code count} is how many of that item to gain, for a drop only some of the blocks give.
	 */
	record CollectBlock(String block, int count, int radius, long timeoutMs, String area, java.util.List<IntPos> positions, String until) implements AgentAction {
		CollectBlock(String block, int count, int radius, long timeoutMs, String area) {
			this(block, count, radius, timeoutMs, area, java.util.List.of(), null);
		}

		public CollectBlock(String block, int count, int radius, long timeoutMs, String area, java.util.List<IntPos> positions) {
			this(block, count, radius, timeoutMs, area, positions, null);
		}

		@Override
		public String type() {
			return "collect_block";
		}
	}

	/** Exact coordinates (not floored), for look targets and retreat origins. */
	record Pos(double x, double y, double z) {
		static Pos parse(JsonObject json, String field) {
			JsonElement element = json.get(field);
			if (element == null || !element.isJsonObject()) {
				throw new IllegalArgumentException(field + " must be an object {x, y, z}");
			}
			JsonObject pos = element.getAsJsonObject();
			return new Pos(number(pos, "x", field), number(pos, "y", field), number(pos, "z", field));
		}

		private static double number(JsonObject pos, String axis, String field) {
			JsonElement value = pos.get(axis);
			if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
				throw new IllegalArgumentException(field + "." + axis + " must be a number");
			}
			double d = value.getAsDouble();
			if (!Double.isFinite(d) || Math.abs(d) > 30_000_000) {
				throw new IllegalArgumentException(field + "." + axis + " is out of range");
			}
			return d;
		}
	}

	/** Turn to face exact coordinates, a block's center, a visible player or a visible entity (exactly one target). */
	record LookAt(Pos position, IntPos block, String username, Integer entityId) implements AgentAction {
		@Override
		public String type() {
			return "look_at";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** Move an item to the hand, off-hand or an armor slot, through the same inventory clicks a player makes. */
	record EquipItem(String item, String destination) implements AgentAction {
		@Override
		public String type() {
			return "equip_item";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** Place a block (the named item, or what is in hand) so it appears at {@code position}, walking into reach first. */
	record PlaceBlock(IntPos position, String item, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "place_block";
		}
	}

	/**
	 * Right-click a block (door, lever, button, bed...), walking into reach first. With {@code item}, that item is held
	 * first, so this is also using an item on a block: a hoe tills, seeds plant, bone meal grows, a bucket fills or
	 * empties, flint and steel lights. {@code face} (up, down, north, south, east, west) picks the face clicked.
	 */
	record ActivateBlock(IntPos position, String item, String face, long timeoutMs, boolean direct) implements AgentAction {
		@Override
		public String type() {
			return "activate_block";
		}
	}

	/**
	 * Use the item in hand (or the named item) like the use key in the air: throw, drink, cast, blow a horn, fill a
	 * bucket from water in front. Looks first at exact coordinates, a block (walking into reach) or a visible entity.
	 * {@code holdTicks} keeps the key down that long (drawing a bow), else a single click.
	 */
	record UseItem(String item, Pos lookAt, IntPos block, Integer entityId, int holdTicks, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "use_item";
		}
	}

	/**
	 * Right-click a visible entity (walking up to it), holding the named item first if given: shears on a sheep, wheat
	 * on a cow to breed it, a bucket on a cow for milk, a name tag, a lead, or a villager to see its trades.
	 */
	record InteractEntity(int entityId, String item, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "interact_entity";
		}
	}

	/**
	 * Trade with a villager or wandering trader: without {@code offer} or {@code want}, lists its offers; otherwise makes
	 * the trade (by offer index, or the offer that sells {@code want}) up to {@code times} times.
	 */
	record Trade(int entityId, Integer offer, String want, int times, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "trade";
		}
	}

	/** Fish with a fishing rod at the nearest water in view: cast, wait for a bite, reel in; {@code count} catches. */
	record Fish(int count, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "fish";
		}
	}

	/**
	 * Smelt or cook {@code count} of an item in a furnace, smoker or blast furnace (at {@code position}, or the nearest
	 * within {@code radius}): fuel it (the named fuel or the best carried), and with {@code wait} stay until done and
	 * take the results; without, just load it.
	 */
	record Smelt(IntPos position, String item, int count, String fuel, int radius, boolean waitForResult, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "smelt";
		}
	}

	/** One block of a build: {@code block} {@code minecraft:air} means clear the spot. */
	record BuildEntry(IntPos position, String block) {
	}

	/** Place (and clear) many blocks in one go, ordered so each has support; see BuildTask. */
	/**
	 * What to carry and what may be thrown away: {@code rules} (each {match, carry, discard}) are checked before the
	 * built-in ones and replace the agent's earlier rules; {@code tidyAt} is how few free slots start the tidying reflex.
	 * Fields left out keep their value; {@code reset} goes back to the built-in rules. Answers with the effective policy.
	 */
	record InventoryPolicy(com.google.gson.JsonArray rules, Integer tidyAt, Boolean autoTidy, boolean reset) implements AgentAction {
		@Override
		public String type() {
			return "inventory_policy";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/**
	 * Tidy the inventory: merge stacks and throw away surplus the rules let go; with {@code chest}, walk there and put
	 * away everything beyond what the rules keep carried. {@code keep} names more things (names, #tags, @classes) to
	 * keep this time.
	 */
	record TidyInventory(IntPos chest, java.util.List<String> keep, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "tidy_inventory";
		}
	}

	/**
	 * Place (and clear) many blocks in one go, ordered so each has support; see BuildTask. {@code onlyEmpty}: place only
	 * where nothing is (air, water, plants), never breaking what is there (filling). {@code followGround}: heights are
	 * relative to the ground: each column's lowest block goes on top of the ground there (a fence along a slope).
	 * {@code preview}: report what it would place, remove and need, doing nothing.
	 */
	record Build(java.util.List<BuildEntry> blocks, long timeoutMs, boolean onlyEmpty, boolean followGround, boolean preview) implements AgentAction {
		Build(java.util.List<BuildEntry> blocks, long timeoutMs) {
			this(blocks, timeoutMs, false, false, false);
		}

		@Override
		public String type() {
			return "build";
		}
	}

	/**
	 * One part of a plan: a box ({@code from} to {@code to}; {@code fill} solid, hollow or walls) or a single spot
	 * ({@code from} equal to {@code to}, solid), and what it should end as ({@code block}: a block state; air = removed).
	 * {@code only} (a block matcher: names, #tags, comma list) limits the part to the spots holding a matching block when
	 * the plan is made; {@code keep} takes the part's spots out of the plan (left as they are). Later parts win per spot.
	 */
	record PlanPart(IntPos from, IntPos to, String block, String fill, String only, boolean keep, SchematicRef schematic) {
		PlanPart(IntPos from, IntPos to, String block, String fill, String only, boolean keep) {
			this(from, to, block, fill, only, keep, null);
		}
	}

	/**
	 * A schematic file as a plan part: its blocks, turned clockwise (seen from above) by {@code rotate} degrees after
	 * {@code mirror} ({@code x} or {@code z}, or null), with the low corner (west, bottom, north) at the part's
	 * {@code from}. {@code clearAir}: its air spots are planned as air (what stands there is removed); else left as they are.
	 */
	record SchematicRef(String path, int rotate, String mirror, boolean clearAir) {
	}

	/** What a schematic file holds and takes to build ({@code layer}: also a map of that layer, 0 the bottom). */
	record SchematicInfo(SchematicRef schematic, IntPos at, Integer layer) implements AgentAction {
		@Override
		public String type() {
			return "schematic";
		}

		@Override
		public long timeoutMs() {
			return 20_000;
		}
	}

	/** Most parts one plan takes. */
	int MAX_PLAN_PARTS = 256;

	/**
	 * Work toward a plan, the way {@code build} works, stopping after {@code limit} spots were changed: {@code parts}
	 * (made into a plan now), or with {@code job} the open job's plan. Removals first (top layer down, nearest first),
	 * through the same digging as collect_block, then placements through BuildTask. {@code preview}: report only.
	 */
	record PlanBuild(java.util.List<PlanPart> parts, boolean job, int limit, long timeoutMs, boolean preview) implements AgentAction {
		@Override
		public String type() {
			return "build";
		}
	}

	/**
	 * Jobs: {@code begin} names the work and, optionally, the box it is meant to change and its {@code plan} (parts, made
	 * into a plan at begin: what the job should end as, which its progress is measured against); {@code finish} (or
	 * {@code review}, which keeps it running) reports what changed outside the box and what was left behind.
	 */
	record Job(String mode, String name, IntPos from, IntPos to, java.util.List<PlanPart> plan) implements AgentAction {
		Job(String mode, String name, IntPos from, IntPos to) {
			this(mode, name, from, to, java.util.List.of());
		}

		@Override
		public String type() {
			return "job";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/**
	 * The spots the bot has changed (what was there, what is there now), within a box or radius, or of one job; with
	 * {@code minutes}, only changes made that recently.
	 */
	record ListChanges(IntPos from, IntPos to, int radius, String job, int minutes) implements AgentAction {
		@Override
		public String type() {
			return "changes";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/**
	 * Put back what the bot changed within a box or radius (or in one job): blocks it placed are taken away, holes it dug
	 * are filled with what was there (or the same kind of ground: dirt for grass, cobblestone for stone). {@code what}:
	 * all, dug or placed.
	 */
	record Undo(IntPos from, IntPos to, int radius, String job, String what, boolean preview, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "undo";
		}
	}

	/**
	 * A picture of part of the world from the blocks the client has, no verdicts drawn in: {@code look}, what the player
	 * would see from its eyes ({@code yaw}/{@code pitch} in degrees, or towards {@code at}; {@code fov}, {@code distance});
	 * {@code slice}, a vertical cut through the ground along the line {@code from} to {@code to} (their y, or
	 * {@code bottom}/{@code top}, bound the height), showing what is above and below the surface. {@code marks} false
	 * leaves the numbered reference points out of a look (a picture for a person rather than for the agent); {@code width}
	 * and {@code height} size a look in pixels (384 x 216 by default; fewer rays, quicker); {@code steady} faces it the way
	 * the body faces, a little down, instead of the way the head turns (a picture that does not jitter while it works).
	 */
	record View(String mode, Double yaw, Double pitch, IntPos at, IntPos from, IntPos to, int fov, int distance, Integer bottom, Integer top, boolean marks,
		int width, int height, boolean steady)
		implements AgentAction {
		@Override
		public String type() {
			return "view";
		}

		@Override
		public long timeoutMs() {
			return 20_000;
		}
	}

	/**
	 * The body's reflexes and habits, the agent's settings: when the combat reflex gets away instead of fighting on
	 * (health thresholds, pack size, unarmed limits, how it escapes), and what the body does by itself (torches while
	 * mining in the dark, replanting, taking away its own leftovers when idle). Null leaves a setting as it is.
	 */
	record ReflexPolicy(Integer fleeAtHealth, Integer fleeWhenShotAtHealth, Integer fleeFromPackOf, String escape, Boolean fleeWhenTwoHitsFromDeath,
			Integer unarmedFleeFrom, Integer unarmedFleeAtHealth, Boolean torches, Boolean replant, Boolean cleanUpWhenIdle, Integer eatAtFood, Boolean defendPlayers, Boolean closeDoors, Integer stopWhenHurtAtHealth, boolean reset) implements AgentAction {
		@Override
		public String type() {
			return "reflex_policy";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** A top-down picture of the surroundings (PNG): the ground coloured and shaded by height, with a coordinate grid and marks. */
	record MapImage(int radius, String mode) implements AgentAction {
		@Override
		public String type() {
			return "map";
		}

		@Override
		public long timeoutMs() {
			return 15_000;
		}
	}

	/** Throw {@code count} (all if null) of an item forward, as the drop key does. */
	record DropItem(String item, Integer count, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "drop_item";
		}
	}

	/** Throw every main-inventory stack (armor and off-hand stay), or every stack of one item. */
	record DropInventory(String item, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "drop_inventory";
		}
	}

	/** Nearest loaded storage containers (chests, barrels, shulker boxes, hoppers, dispensers, droppers). */
	record FindContainer(String container, int radius, int count) implements AgentAction {
		@Override
		public String type() {
			return "find_container";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/** Open a container, then list it ({@code mode} contents), or move an item in (deposit) or out (withdraw). */
	/**
	 * container_contents, deposit_item, withdraw_item. {@code item} is one item, or several (a comma list, #tags,
	 * @tools/@armor/@food/@blocks/@all) moved at once; {@code keep} names what of those stays where it is.
	 */
	record ContainerAction(String mode, IntPos position, String item, Integer count, java.util.List<String> keep, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return mode;
		}
	}

	/** Craft through the recipe book: in the inventory's 2x2 grid, or at a nearby crafting table when the recipe needs it. */
	record CraftItem(String item, int count, Boolean useCraftingTable, int radius, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "craft_item";
		}
	}

	/**
	 * Look around: what is built (clusters of placed blocks, with their extent, materials and signs of use such as
	 * doors, beds, chests, crops and torches), who lives here (villagers, named or tamed animals) and what is natural,
	 * within {@code radius} blocks and {@code height} above and below. Information for the agent's judgement.
	 */
	record SurveyArea(int radius, int height) implements AgentAction {
		@Override
		public String type() {
			return "survey_area";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/**
	 * What the game's own data says about an item, block, mob, potion or #tag ({@code name}): the recipes making and
	 * using it, what drops it, and which tool mines it. Facts read from the game jar, answered at once.
	 */
	record Lookup(String name) implements AgentAction {
		@Override
		public String type() {
			return "lookup";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/**
	 * The agent's areas, replacing the previous list when {@code areas} is given: each {name, kind protect|mine, from,
	 * to, note}; {@code onlyMineInMineAreas} keeps collect_block to mine areas. Answers with the current areas.
	 */
	record AreaPolicy(com.google.gson.JsonArray areas, Boolean onlyMineInMineAreas) implements AgentAction {
		@Override
		public String type() {
			return "area_policy";
		}

		@Override
		public long timeoutMs() {
			return 5_000;
		}
	}

	/** Eat the named food, or the best food carried. */
	record Eat(String item, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "eat";
		}
	}

	/**
	 * Pick up items lying on the ground within {@code radius} blocks of {@code position} (walking there first), or of
	 * the player: all of them, or those {@code items} names (ids, #tags, @classes). Things to get back after a death.
	 */
	record PickUpItems(IntPos position, int radius, java.util.List<String> items, long timeoutMs, boolean dig) implements AgentAction {
		@Override
		public String type() {
			return "pick_up_items";
		}
	}

	/**
	 * Take away the blocks the bot put down only for itself and left standing (an escape pillar, a tree-felling
	 * pillar) within {@code radius} blocks, and pick up what they drop.
	 */
	record CleanUp(int radius, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "clean_up";
		}
	}

	/** Hit a visible non-player mob until it dies, or {@code maxHits} times (0 = until it dies); chase it unless {@code chase} is false. */
	record AttackEntity(int entityId, int maxHits, boolean chase, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "attack_entity";
		}
	}

	/** Run (sprinting, pathfinding when available) until {@code distance} blocks from {@code from}, or time is up. */
	record Retreat(Pos from, int distance, long timeoutMs) implements AgentAction {
		@Override
		public String type() {
			return "retreat";
		}
	}

	/** Join a server (operator use: after a disconnect, or to move the client to another server). */
	record Connect(String server) implements AgentAction {
		@Override
		public String type() {
			return "connect";
		}

		@Override
		public long timeoutMs() {
			return 60_000;
		}
	}

	/** Leave the server cleanly (the client keeps running at the title screen). */
	record Disconnect() implements AgentAction {
		@Override
		public String type() {
			return "disconnect";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/**
	 * The benchmark harness's reset between runs (no Pi tool sends it): the client forgets what it remembers of the world
	 * and its past (the last fight, sightings, the respawn bed, the change ledger, its litter...), as a client never run
	 * before; settings and the world stay as they are. The running action stops.
	 */
	record Forget() implements AgentAction {
		@Override
		public String type() {
			return "forget";
		}

		@Override
		public long timeoutMs() {
			return 10_000;
		}
	}

	/** Stop the running action and release every key it holds. */
	record Cancel() implements AgentAction {
		@Override
		public String type() {
			return "cancel";
		}

		@Override
		public long timeoutMs() {
			return 0;
		}
	}

	final class UnsupportedActionException extends RuntimeException {
		private final String type;

		public UnsupportedActionException(String type) {
			super("action '" + type + "' is not supported by this build of the pi-agent mod");
			this.type = type;
		}

		public String type() {
			return type;
		}
	}

	static AgentAction parse(JsonObject json) {
		JsonElement typeElement = json.get("type");
		if (typeElement == null || !typeElement.isJsonPrimitive() || !typeElement.getAsJsonPrimitive().isString()) {
			throw new IllegalArgumentException("type must be a string");
		}
		String type = typeElement.getAsString();
		return switch (type) {
			case "move_to", "move_to_direct" -> new MoveTo(IntPos.parse(json, "position"), range(json, 1.0), timeout(json), Boolean.TRUE.equals(optionalBoolean(json, "dig")),
				Boolean.TRUE.equals(optionalBoolean(json, "stepIn")), type.equals("move_to_direct"));
			case "dig_block", "dig_block_direct" -> new DigBlock(IntPos.parse(json, "position"), timeout(json), !Boolean.FALSE.equals(optionalBoolean(json, "pickup")), type.equals("dig_block_direct"));
			case "chat" -> new Chat(chatMessage(json));
			case "go_to_player" -> new GoToPlayer(username(json), range(json, 2.0), timeout(json), Boolean.TRUE.equals(optionalBoolean(json, "dig")));
			case "follow_player" -> new FollowPlayer(username(json), range(json, 2.0));
			case "find_block" -> new FindBlock(blockName(json), intField(json, "radius", 32, 1, 512), intField(json, "count", 1, 1, 64),
				Boolean.TRUE.equals(optionalBoolean(json, "exposed")), Boolean.TRUE.equals(optionalBoolean(json, "source")));
			case "collect_block" -> {
				java.util.List<IntPos> positions = new java.util.ArrayList<>();
				if (has(json, "positions")) {
					if (!json.get("positions").isJsonArray()) {
						throw new IllegalArgumentException("positions must be an array of {x, y, z}");
					}
					JsonArray list = json.getAsJsonArray("positions");
					if (list.size() > 64) {
						throw new IllegalArgumentException("at most 64 positions");
					}
					for (int i = 0; i < list.size(); i++) {
						JsonObject wrapper = new JsonObject();
						wrapper.add("p", list.get(i));
						positions.add(IntPos.parse(wrapper, "p"));
					}
				}
				int count = intField(json, "count", positions.isEmpty() ? 1 : positions.size(), 1, 64);
				yield new CollectBlock(blockName(json), count, intField(json, "radius", 32, 1, 128), timeout(json, 120_000),
					has(json, "area") ? stringField(json, "area").strip() : null, java.util.List.copyOf(positions), has(json, "until") ? itemOrTag(json, "until") : null);
			}
			case "survey_area" -> new SurveyArea(intField(json, "radius", 24, 4, 48), intField(json, "height", 12, 4, 32));
			case "lookup" -> new Lookup(lookupName(json));
			case "schematic" -> new SchematicInfo(schematicRef(json), has(json, "at") ? IntPos.parse(json, "at") : null,
				has(json, "layer") ? intField(json, "layer", 0, 0, 4095) : null);
			case "area_policy" -> new AreaPolicy(has(json, "areas") && json.get("areas").isJsonArray() ? json.getAsJsonArray("areas") : null, optionalBoolean(json, "onlyMineInMineAreas"));
			case "look_at" -> lookAt(json);
			case "equip_item" -> new EquipItem(itemName(json, "item"), destination(json));
			case "place_block" -> new PlaceBlock(IntPos.parse(json, "position"), optionalItem(json, "item"), timeout(json, 45_000));
			case "activate_block", "activate_block_direct" -> new ActivateBlock(IntPos.parse(json, "position"), optionalItem(json, "item"), face(json), timeout(json), type.equals("activate_block_direct"));
			case "use_item" -> {
				Pos lookAt = has(json, "lookAt") ? Pos.parse(json, "lookAt") : null;
				IntPos block = has(json, "block") ? IntPos.parse(json, "block") : null;
				Integer entityId = has(json, "entityId") ? intField(json, "entityId", 0, 0, Integer.MAX_VALUE) : null;
				if ((lookAt == null ? 0 : 1) + (block == null ? 0 : 1) + (entityId == null ? 0 : 1) > 1) {
					throw new IllegalArgumentException("use_item looks at one of lookAt, block or entityId (or straight ahead)");
				}
				yield new UseItem(optionalItem(json, "item"), lookAt, block, entityId, intField(json, "holdTicks", 0, 0, 200), timeout(json, 20_000));
			}
			case "interact_entity" -> {
				if (!has(json, "entityId")) {
					throw new IllegalArgumentException("entityId must be a number");
				}
				yield new InteractEntity(intField(json, "entityId", 0, 0, Integer.MAX_VALUE), optionalItem(json, "item"), timeout(json));
			}
			case "trade" -> {
				if (!has(json, "entityId")) {
					throw new IllegalArgumentException("entityId must be a number");
				}
				yield new Trade(intField(json, "entityId", 0, 0, Integer.MAX_VALUE), optionalInt(json, "offer", 0, 63), optionalItem(json, "want"),
					intField(json, "times", 1, 1, 64), timeout(json, 60_000));
			}
			case "fish" -> new Fish(intField(json, "count", 1, 1, 64), timeout(json, 120_000));
			case "smelt" -> new Smelt(has(json, "position") ? IntPos.parse(json, "position") : null, itemName(json, "item"), intField(json, "count", 1, 1, 64),
				optionalItem(json, "fuel"), intField(json, "radius", 32, 1, 64), !Boolean.FALSE.equals(optionalBoolean(json, "wait")), timeout(json, 120_000));
			case "build" -> {
				boolean job = Boolean.TRUE.equals(optionalBoolean(json, "job"));
				if (!job && !has(json, "parts")) {
					yield new Build(buildEntries(json), timeout(json, 120_000), Boolean.TRUE.equals(optionalBoolean(json, "onlyEmpty")),
						Boolean.TRUE.equals(optionalBoolean(json, "followGround")), Boolean.TRUE.equals(optionalBoolean(json, "preview")));
				}
				if (has(json, "blocks") || (job && has(json, "parts"))) {
					throw new IllegalArgumentException(job ? "job works toward the open job's plan: give no parts or blocks" : "give blocks or parts, not both");
				}
				if (Boolean.TRUE.equals(optionalBoolean(json, "onlyEmpty")) || Boolean.TRUE.equals(optionalBoolean(json, "followGround"))) {
					throw new IllegalArgumentException("onlyEmpty and followGround are for a build of blocks; a plan part uses only instead");
				}
				yield new PlanBuild(job ? java.util.List.of() : planParts(json, "parts"), job, intField(json, "limit", 64, 1, 512), timeout(json, 120_000),
					Boolean.TRUE.equals(optionalBoolean(json, "preview")));
			}
			case "job" -> {
				String mode = has(json, "mode") ? stringField(json, "mode").strip().toLowerCase(java.util.Locale.ROOT) : "review";
				if (!java.util.Set.of("begin", "finish", "review").contains(mode)) {
					throw new IllegalArgumentException("mode must be begin, review or finish");
				}
				if (has(json, "plan") && !mode.equals("begin")) {
					throw new IllegalArgumentException("a plan is given when the job begins");
				}
				yield new Job(mode, has(json, "name") ? stringField(json, "name").strip() : "", has(json, "from") ? IntPos.parse(json, "from") : null,
					has(json, "to") ? IntPos.parse(json, "to") : null, has(json, "plan") ? planParts(json, "plan") : java.util.List.of());
			}
			case "changes" -> new ListChanges(has(json, "from") ? IntPos.parse(json, "from") : null, has(json, "to") ? IntPos.parse(json, "to") : null,
				intField(json, "radius", 0, 0, 512), has(json, "job") ? stringField(json, "job").strip() : null, intField(json, "minutes", 0, 0, 100_000));
			case "undo" -> {
				String what = has(json, "what") ? stringField(json, "what").strip().toLowerCase(java.util.Locale.ROOT) : "all";
				if (!java.util.Set.of("all", "dug", "placed").contains(what)) {
					throw new IllegalArgumentException("what must be all, dug or placed");
				}
				yield new Undo(has(json, "from") ? IntPos.parse(json, "from") : null, has(json, "to") ? IntPos.parse(json, "to") : null,
					intField(json, "radius", 0, 0, 128), has(json, "job") ? stringField(json, "job").strip() : null, what,
					Boolean.TRUE.equals(optionalBoolean(json, "preview")), timeout(json, 180_000));
			}
			case "reflex_policy" -> {
				String escape = has(json, "escape") ? stringField(json, "escape").strip().toLowerCase(java.util.Locale.ROOT) : null;
				if (escape != null && !java.util.Set.of("either", "pillar", "run").contains(escape)) {
					throw new IllegalArgumentException("escape must be either, pillar or run");
				}
				yield new ReflexPolicy(optionalInt(json, "fleeAtHealth", 0, 20), optionalInt(json, "fleeWhenShotAtHealth", 0, 20),
					optionalInt(json, "fleeFromPackOf", 2, 99), escape, optionalBoolean(json, "fleeWhenTwoHitsFromDeath"), optionalInt(json, "unarmedFleeFrom", 1, 99),
					optionalInt(json, "unarmedFleeAtHealth", 0, 20), optionalBoolean(json, "torches"), optionalBoolean(json, "replant"),
					optionalBoolean(json, "cleanUpWhenIdle"), optionalInt(json, "eatAtFood", 0, 19), optionalBoolean(json, "defendPlayers"), optionalBoolean(json, "closeDoors"), optionalInt(json, "stopWhenHurtAtHealth", 0, 20),
					Boolean.TRUE.equals(optionalBoolean(json, "reset")));
			}
			case "view" -> {
				String mode = has(json, "mode") ? stringField(json, "mode").strip().toLowerCase(java.util.Locale.ROOT) : "look";
				if (!java.util.Set.of("look", "slice", "heights", "blocks").contains(mode)) {
					throw new IllegalArgumentException("mode must be look, slice, heights or blocks");
				}
				if (!mode.equals("look") && (!has(json, "from") || !has(json, "to"))) {
					throw new IllegalArgumentException("a " + mode + " view needs from and to");
				}
				yield new View(mode, optionalDouble(json, "yaw"), optionalDouble(json, "pitch"), has(json, "at") ? IntPos.parse(json, "at") : null,
					has(json, "from") ? IntPos.parse(json, "from") : null, has(json, "to") ? IntPos.parse(json, "to") : null,
					intField(json, "fov", 70, 30, 110), intField(json, "distance", 48, 8, 96), optionalInt(json, "bottom", -64, 320), optionalInt(json, "top", -64, 320),
					!Boolean.FALSE.equals(optionalBoolean(json, "marks")), intField(json, "width", 384, 16, 384), intField(json, "height", 216, 9, 216),
					Boolean.TRUE.equals(optionalBoolean(json, "steady")));
			}
			case "map" -> {
				String mode = has(json, "mode") ? stringField(json, "mode").strip().toLowerCase(java.util.Locale.ROOT) : "surface";
				if (!java.util.Set.of("surface", "ground", "height").contains(mode)) {
					throw new IllegalArgumentException("mode must be surface, ground or height");
				}
				yield new MapImage(intField(json, "radius", 24, 8, 64), mode);
			}
			case "inventory_policy" -> {
				JsonElement rules = json.get("rules");
				if (rules != null && !rules.isJsonNull() && !rules.isJsonArray()) {
					throw new IllegalArgumentException("rules must be an array of {match, carry, discard}");
				}
				yield new InventoryPolicy(rules == null || rules.isJsonNull() ? null : rules.getAsJsonArray(), optionalInt(json, "tidyAt", 0, 30),
					optionalBoolean(json, "autoTidy"), Boolean.TRUE.equals(optionalBoolean(json, "reset")));
			}
			case "tidy_inventory" -> new TidyInventory(has(json, "chest") ? IntPos.parse(json, "chest") : null, matchList(json, "keep"), timeout(json, 60_000));
			case "drop_item" -> new DropItem(itemName(json, "item"), optionalInt(json, "count", 1, 4096), timeout(json));
			case "drop_inventory" -> new DropInventory(optionalItem(json, "item"), timeout(json));
			case "find_container" -> new FindContainer(optionalItem(json, "container"), intField(json, "radius", 32, 1, 128), intField(json, "count", 8, 1, 64));
			case "container_contents" -> new ContainerAction(type, IntPos.parse(json, "position"), null, null, java.util.List.of(), timeout(json));
			case "deposit_item", "withdraw_item" ->
				new ContainerAction(type, IntPos.parse(json, "position"),
					// several items (a comma list, #tags, @classes) are matched later; one is checked as an item id now
					stringField(json, "item").matches(".*[,#@].*") ? stringField(json, "item").strip() : itemName(json, "item"),
					optionalInt(json, "count", 1, 4096), matchList(json, "keep"), timeout(json));
			case "craft_item" -> new CraftItem(itemName(json, "item"), intField(json, "count", 1, 1, 576), optionalBoolean(json, "useCraftingTable"),
				intField(json, "radius", 32, 1, 64), timeout(json, 60_000));
			case "eat" -> new Eat(optionalItem(json, "item"), timeout(json, 10_000));
			case "pick_up_items" -> new PickUpItems(has(json, "position") ? IntPos.parse(json, "position") : null, intField(json, "radius", 8, 1, 32),
				matchList(json, "items"), timeout(json, 60_000), Boolean.TRUE.equals(optionalBoolean(json, "dig")));
			case "clean_up" -> new CleanUp(intField(json, "radius", 32, 1, 64), timeout(json, 60_000));
			case "attack_entity" -> {
				if (!has(json, "entityId")) {
					throw new IllegalArgumentException("entityId must be a number");
				}
				Boolean chase = optionalBoolean(json, "chase");
				yield new AttackEntity(intField(json, "entityId", 0, 0, Integer.MAX_VALUE), intField(json, "maxHits", 0, 0, 100), chase == null || chase, timeout(json));
			}
			case "retreat" -> new Retreat(Pos.parse(json, "from"), intField(json, "distance", 12, 2, 48), timeout(json, 6_000));
			case "connect" -> new Connect(serverAddress(json));
			case "disconnect" -> new Disconnect();
			case "forget" -> new Forget();
			case "cancel" -> new Cancel();
			default -> throw new UnsupportedActionException(type);
		};
	}

	/** Most blocks one build action takes. */
	int MAX_BUILD_BLOCKS = 512;

	private static java.util.List<BuildEntry> buildEntries(JsonObject json) {
		JsonElement element = json.get("blocks");
		if (element == null || !element.isJsonArray() || element.getAsJsonArray().isEmpty()) {
			throw new IllegalArgumentException("blocks must be a non-empty array of {x, y, z, block}");
		}
		if (element.getAsJsonArray().size() > MAX_BUILD_BLOCKS) {
			throw new IllegalArgumentException("at most " + MAX_BUILD_BLOCKS + " blocks per build");
		}
		java.util.Map<IntPos, BuildEntry> entries = new java.util.LinkedHashMap<>();
		for (JsonElement item : element.getAsJsonArray()) {
			if (!item.isJsonObject()) {
				throw new IllegalArgumentException("each block must be an object {x, y, z, block}");
			}
			JsonObject entry = item.getAsJsonObject();
			JsonObject wrapper = new JsonObject();
			wrapper.add("position", entry);
			IntPos pos = IntPos.parse(wrapper, "position");
			String block = blockStateName(stringField(entry, "block"));
			// a later entry for the same spot wins
			entries.remove(pos);
			entries.put(pos, new BuildEntry(pos, block));
		}
		return java.util.List.copyOf(entries.values());
	}

	/**
	 * Plan parts, in order: boxes {@code {from, to, block, fill?, only?, keep?}} and single spots
	 * {@code {x, y, z, block, only?, keep?}}.
	 */
	static java.util.List<PlanPart> planParts(JsonObject json, String field) {
		JsonElement element = json.get(field);
		if (element == null || !element.isJsonArray() || element.getAsJsonArray().isEmpty()) {
			throw new IllegalArgumentException(field + " must be a non-empty array of boxes {from, to, block} and spots {x, y, z, block}");
		}
		if (element.getAsJsonArray().size() > MAX_PLAN_PARTS) {
			throw new IllegalArgumentException("at most " + MAX_PLAN_PARTS + " parts in a plan");
		}
		java.util.List<PlanPart> parts = new java.util.ArrayList<>();
		for (JsonElement item : element.getAsJsonArray()) {
			if (!item.isJsonObject()) {
				throw new IllegalArgumentException("each part must be an object: a box {from, to, block} or a spot {x, y, z, block}");
			}
			JsonObject part = item.getAsJsonObject();
			if (has(part, "schematic")) {
				if (has(part, "from") || has(part, "to") || has(part, "block") || Boolean.TRUE.equals(optionalBoolean(part, "keep"))) {
					throw new IllegalArgumentException("a schematic part is {schematic, x, y, z (its low west-north corner), rotate?, mirror?, air?, only?}");
				}
				JsonObject wrapper = new JsonObject();
				wrapper.add("position", part);
				IntPos at = IntPos.parse(wrapper, "position");
				parts.add(new PlanPart(at, at, null, "solid", has(part, "only") ? onlyNames(part) : null, false, schematicRef(part)));
				continue;
			}
			IntPos from;
			IntPos to;
			if (has(part, "from") || has(part, "to")) {
				from = IntPos.parse(part, "from");
				to = IntPos.parse(part, "to");
			} else {
				JsonObject wrapper = new JsonObject();
				wrapper.add("position", part);
				from = IntPos.parse(wrapper, "position");
				to = from;
			}
			boolean keep = Boolean.TRUE.equals(optionalBoolean(part, "keep"));
			String block = has(part, "block") ? blockStateName(stringField(part, "block")) : null;
			if (block == null && !keep) {
				throw new IllegalArgumentException("a part needs a block (air to remove what is there), or keep: true");
			}
			String fill = has(part, "fill") ? stringField(part, "fill").strip().toLowerCase(java.util.Locale.ROOT) : "solid";
			if (!java.util.Set.of("solid", "hollow", "walls").contains(fill)) {
				throw new IllegalArgumentException("fill must be solid, hollow or walls");
			}
			String only = has(part, "only") ? onlyNames(part) : null;
			parts.add(new PlanPart(from, to, block, fill, only, keep));
		}
		return java.util.List.copyOf(parts);
	}

	/** {@code only}: block names or #tags, comma-separated, normalized. */
	private static String onlyNames(JsonObject part) {
		java.util.List<String> names = new java.util.ArrayList<>();
		for (String name : stringField(part, "only").split(",")) {
			String clean = name.strip().toLowerCase(java.util.Locale.ROOT).replace(' ', '_');
			if (clean.isEmpty()) {
				continue;
			}
			if (!clean.matches("#?([a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
				throw new IllegalArgumentException("only must be block names or #tags, comma-separated: " + name);
			}
			names.add(clean);
		}
		if (names.isEmpty()) {
			throw new IllegalArgumentException("only names no block");
		}
		return String.join(",", names);
	}

	/**
	 * A schematic file and how it is set down: {@code schematic} (an absolute path to a .schem, .nbt or .litematic file),
	 * {@code rotate} (0, 90, 180 or 270 degrees clockwise seen from above), {@code mirror} (x or z) and {@code air} (clear,
	 * the default, or leave).
	 */
	static SchematicRef schematicRef(JsonObject json) {
		String path = stringField(json, "schematic").strip();
		if (path.isEmpty()) {
			throw new IllegalArgumentException("schematic must name a file");
		}
		String lower = path.toLowerCase(java.util.Locale.ROOT);
		if (!(lower.endsWith(".schem") || lower.endsWith(".schematic") || lower.endsWith(".nbt") || lower.endsWith(".litematic"))) {
			throw new IllegalArgumentException("schematic must be a .schem, .nbt or .litematic file");
		}
		int rotate = intField(json, "rotate", 0, -270, 270);
		if (rotate % 90 != 0) {
			throw new IllegalArgumentException("rotate must be 0, 90, 180 or 270");
		}
		String mirror = has(json, "mirror") ? stringField(json, "mirror").strip().toLowerCase(java.util.Locale.ROOT) : "";
		if (mirror.equals("none")) {
			mirror = "";
		}
		if (!java.util.Set.of("", "x", "z").contains(mirror)) {
			throw new IllegalArgumentException("mirror must be x (east and west swap) or z (north and south swap)");
		}
		String air = has(json, "air") ? stringField(json, "air").strip().toLowerCase(java.util.Locale.ROOT) : "clear";
		if (!java.util.Set.of("clear", "leave").contains(air)) {
			throw new IllegalArgumentException("air must be clear or leave");
		}
		return new SchematicRef(path, rotate, mirror.isEmpty() ? null : mirror, air.equals("clear"));
	}

	/**
	 * A block id with optional state properties in Minecraft's own syntax, normalized: {@code oak_stairs[facing=north, half=top]}
	 * becomes {@code minecraft:oak_stairs[facing=north,half=top]}.
	 */
	static String blockStateName(String raw) {
		String spec = raw.strip();
		int open = spec.indexOf('[');
		if (open < 0) {
			return normalizeItemName(spec);
		}
		String properties = spec.substring(open).replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
		if (!properties.matches("\\[([a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*)?]")) {
			throw new IllegalArgumentException("block state must look like oak_stairs[facing=north,half=bottom]");
		}
		return normalizeItemName(spec.substring(0, open)) + properties;
	}

	java.util.Set<String> FACES = java.util.Set.of("up", "down", "north", "south", "east", "west");

	/** Item names, #tags or @classes (tools, food, armor, blocks), as a list. */
	static java.util.List<String> matchList(JsonObject json, String field) {
		JsonElement element = json.get(field);
		if (element == null || element.isJsonNull()) {
			return java.util.List.of();
		}
		java.util.List<String> names = new java.util.ArrayList<>();
		if (element.isJsonArray()) {
			for (JsonElement item : element.getAsJsonArray()) {
				if (!item.isJsonPrimitive()) {
					throw new IllegalArgumentException(field + " must be a list of item names");
				}
				names.add(item.getAsString());
			}
		} else if (element.isJsonPrimitive()) {
			names.addAll(java.util.List.of(element.getAsString().split(",")));
		} else {
			throw new IllegalArgumentException(field + " must be a list of item names");
		}
		java.util.List<String> result = new java.util.ArrayList<>();
		for (String name : names) {
			String clean = name.strip().toLowerCase(java.util.Locale.ROOT).replace(' ', '_');
			if (clean.isEmpty()) {
				continue;
			}
			if (!clean.matches("[#@]?([a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
				throw new IllegalArgumentException("not an item name, #tag or @class: " + name);
			}
			result.add(clean);
		}
		return java.util.List.copyOf(result);
	}

	private static String face(JsonObject json) {
		if (!has(json, "face")) {
			return null;
		}
		String face = stringField(json, "face").strip().toLowerCase(java.util.Locale.ROOT);
		if (!FACES.contains(face)) {
			throw new IllegalArgumentException("face must be one of up, down, north, south, east, west");
		}
		return face;
	}

	/** Where {@code equip_item} can put an item. */
	java.util.Set<String> DESTINATIONS = java.util.Set.of("hand", "off-hand", "head", "torso", "legs", "feet");

	private static String destination(JsonObject json) {
		JsonElement element = json.get("destination");
		if (element == null || element.isJsonNull()) {
			return "hand";
		}
		String destination = stringField(json, "destination").strip().toLowerCase(java.util.Locale.ROOT);
		if (destination.equals("offhand")) {
			destination = "off-hand";
		}
		if (!DESTINATIONS.contains(destination)) {
			throw new IllegalArgumentException("destination must be one of hand, off-hand, head, torso, legs, feet");
		}
		return destination;
	}

	private static LookAt lookAt(JsonObject json) {
		Pos position = has(json, "position") ? Pos.parse(json, "position") : null;
		IntPos block = has(json, "block") ? IntPos.parse(json, "block") : null;
		String username = has(json, "username") ? username(json) : null;
		Integer entityId = has(json, "entityId") ? intField(json, "entityId", 0, 0, Integer.MAX_VALUE) : null;
		int targets = (position == null ? 0 : 1) + (block == null ? 0 : 1) + (username == null ? 0 : 1) + (entityId == null ? 0 : 1);
		if (targets != 1) {
			throw new IllegalArgumentException("look_at needs exactly one target: position, block, username or entityId");
		}
		return new LookAt(position, block, username, entityId);
	}

	private static String serverAddress(JsonObject json) {
		String server = stringField(json, "server").strip();
		if (!server.matches("[A-Za-z0-9.\\-]+(:[0-9]{1,5})?|\\[[0-9A-Fa-f:]+](:[0-9]{1,5})?")) {
			throw new IllegalArgumentException("server must be host or host:port");
		}
		return server;
	}

	private static boolean has(JsonObject json, String field) {
		JsonElement element = json.get(field);
		return element != null && !element.isJsonNull();
	}

	/**
	 * An item name as a registry id ({@code minecraft:oak_planks}). Accepts {@code oak_planks}, {@code Oak Planks} or
	 * {@code minecraft:oak_planks}; the client resolves the id (and falls back to display names) against its registries.
	 */
	static String normalizeItemName(String raw) {
		String name = raw.strip().toLowerCase(java.util.Locale.ROOT).replace(' ', '_');
		if (!name.matches("([a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
			throw new IllegalArgumentException("item must be an item id such as oak_planks or minecraft:oak_planks");
		}
		return name.contains(":") ? name : "minecraft:" + name;
	}

	private static String itemName(JsonObject json, String field) {
		return normalizeItemName(stringField(json, field));
	}

	/** An id to look up ({@code iron_ingot}, {@code Iron Ingot}, {@code minecraft:torch}) or a tag ({@code #planks}). */
	private static String lookupName(JsonObject json) {
		return itemOrTag(json, "name");
	}

	private static String itemOrTag(JsonObject json, String field) {
		String raw = stringField(json, field).strip();
		boolean tag = raw.startsWith("#");
		String id = normalizeItemName(tag ? raw.substring(1) : raw);
		return tag ? "#" + id : id;
	}

	private static String optionalItem(JsonObject json, String field) {
		return has(json, field) ? itemName(json, field) : null;
	}

	private static Integer optionalInt(JsonObject json, String field, int min, int max) {
		return has(json, field) ? intField(json, field, min, min, max) : null;
	}

	private static Double optionalDouble(JsonObject json, String field) {
		if (!has(json, field)) {
			return null;
		}
		JsonElement element = json.get(field);
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber() || !Double.isFinite(element.getAsDouble())) {
			throw new IllegalArgumentException(field + " must be a number");
		}
		return element.getAsDouble();
	}

	private static Boolean optionalBoolean(JsonObject json, String field) {
		if (!has(json, field)) {
			return null;
		}
		JsonElement element = json.get(field);
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
			throw new IllegalArgumentException(field + " must be true or false");
		}
		return element.getAsBoolean();
	}

	/** Longest chat message a vanilla client may send. */
	int MAX_CHAT_LENGTH = 256;

	private static String chatMessage(JsonObject json) {
		String message = stringField(json, "message").strip();
		if (message.isEmpty()) {
			throw new IllegalArgumentException("message must not be empty");
		}
		if (message.startsWith("/")) {
			throw new IllegalArgumentException("slash commands are not allowed; the agent only sends normal chat");
		}
		if (message.length() > MAX_CHAT_LENGTH) {
			throw new IllegalArgumentException("message is longer than " + MAX_CHAT_LENGTH + " characters");
		}
		for (int i = 0; i < message.length(); i++) {
			char c = message.charAt(i);
			// the same characters vanilla's StringUtil.isAllowedChatCharacter rejects; the server kicks for them
			if (c == '\u00a7' || c < ' ' || c == 127) {
				throw new IllegalArgumentException("message contains a character chat does not allow");
			}
		}
		return message;
	}

	private static String username(JsonObject json) {
		String name = stringField(json, "username").strip();
		if (!name.matches("[A-Za-z0-9_]{1,16}")) {
			throw new IllegalArgumentException("username must be a Minecraft player name");
		}
		return name;
	}

	/**
	 * A block id ({@code oak_log}), a block tag ({@code #logs}, {@code #minecraft:logs}; {@code #ores} for every ore), or
	 * several of these separated by commas. Ids get the {@code minecraft:} namespace when they have none.
	 */
	private static String blockName(JsonObject json) {
		String raw = stringField(json, "block").strip().toLowerCase(java.util.Locale.ROOT);
		java.util.List<String> parts = new java.util.ArrayList<>();
		for (String part : raw.split(",")) {
			String name = part.strip().replace(' ', '_');
			boolean tag = name.startsWith("#");
			String id = tag ? name.substring(1) : name;
			if (!id.matches("([a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
				throw new IllegalArgumentException("block must be a block id such as oak_log, a tag such as #logs, or a comma-separated list of them");
			}
			parts.add((tag ? "#" : "") + (id.contains(":") ? id : "minecraft:" + id));
		}
		if (parts.size() > 16) {
			throw new IllegalArgumentException("at most 16 blocks or tags at once");
		}
		return String.join(",", parts);
	}

	private static String stringField(JsonObject json, String field) {
		JsonElement element = json.get(field);
		if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
			throw new IllegalArgumentException(field + " must be a string");
		}
		return element.getAsString();
	}

	private static int intField(JsonObject json, String field, int fallback, int min, int max) {
		JsonElement element = json.get(field);
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			throw new IllegalArgumentException(field + " must be a number");
		}
		double value = element.getAsDouble();
		if (!Double.isFinite(value) || value < min || value > max) {
			throw new IllegalArgumentException(field + " must be between " + min + " and " + max);
		}
		return (int)Math.round(value);
	}

	private static double range(JsonObject json, double fallback) {
		JsonElement element = json.get("range");
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		double range = element.getAsDouble();
		if (!Double.isFinite(range) || range < 0.5 || range > 64) {
			throw new IllegalArgumentException("range must be between 0.5 and 64");
		}
		return range;
	}

	private static long timeout(JsonObject json) {
		return timeout(json, DEFAULT_TIMEOUT_MS);
	}

	private static long timeout(JsonObject json, long fallback) {
		JsonElement element = json.get("timeoutMs");
		if (element == null || element.isJsonNull()) {
			return fallback;
		}
		long timeout = element.getAsLong();
		if (timeout < 1 || timeout > MAX_TIMEOUT_MS) {
			throw new IllegalArgumentException("timeoutMs must be between 1 and " + MAX_TIMEOUT_MS);
		}
		return timeout;
	}
}
