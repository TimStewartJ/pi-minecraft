import type { ToolDefinition } from "@earendil-works/pi-coding-agent";
import { defineTool } from "@earendil-works/pi-coding-agent";
import { Type } from "typebox";
import type { MinecraftActionType, MinecraftBackend } from "../backend/types.js";
import type { ActionResult, MinecraftAction } from "../protocol/types.js";
import { materials, planBuild } from "./build-plan.js";
import { AreaStore, describeAreas } from "./areas.js";
import { describePolicy, InventoryPolicyStore } from "./inventory-policy.js";
import { describeReflexes, ReflexStore } from "./reflexes.js";
import type { NpcMemory } from "./memory.js";

function textResult(text: string, details: unknown = {}) {
  return {
    content: [{ type: "text" as const, text }],
    details,
  };
}

/**
 * A tool's answer for an action: its message and data. A failed action is thrown, so Pi sees a failed tool call with
 * the reason (and any partial result) rather than an empty answer.
 */
function actionResult(result: ActionResult, fallback: string) {
  const text = [result.message ?? (result.ok ? fallback : `${result.action} failed`)];
  if (result.data !== undefined && result.data !== null) text.push(JSON.stringify(result.data));
  if (!result.ok) throw new Error(text.join("\n"));
  return textResult(text.join("\n"), result);
}

/** The action a tool performs, or null for tools that do not act in the game (status, observe, remember). */
export function toolActionType(toolName: string): MinecraftActionType | null {
  const name = toolName.replace(/^minecraft_/, "");
  if (name === "status" || name === "observe" || name === "remember") return null;
  if (name === "say") return "chat";
  if (name === "inventory_rules") return "inventory_policy";
  if (name === "survey") return "survey_area";
  if (name === "areas") return "area_policy";
  if (name === "reflexes") return "reflex_policy";
  return name as MinecraftActionType;
}

/** An optional name left empty or naming nothing ("", "air", "none", "hand"): models fill every field, so this means not given. */
function given<T extends string>(value: T | undefined): T | undefined {
  if (value === undefined) return undefined;
  return /^\s*(|air|minecraft:air|none|nothing|null|hand|empty|empty_hand|bare_hand)\s*$/i.test(value) ? undefined : value;
}

/**
 * A position the model gave, or undefined: models fill every optional field, and a position left at 0, 0, 0 means
 * "not given" (a real spot at exactly 0, 0, 0 is not where a player sends anyone).
 */
function spot(p: { x?: number | undefined; y?: number | undefined; z?: number | undefined } | undefined): { x: number; y: number; z: number } | undefined {
  if (!p || p.x === undefined || p.y === undefined || p.z === undefined) return undefined;
  if (p.x === 0 && p.y === 0 && p.z === 0) return undefined;
  return { x: p.x, y: p.y, z: p.z };
}

/** A count of 0 or less (models write -1 for "all") means all of them. */
function allIfNotPositive(count: number | undefined): number | undefined {
  return count === undefined || count <= 0 ? undefined : count;
}

/** Most blocks one area activation covers. */
export const MAX_AREA_BLOCKS = 64;

type Point = { x: number; y: number; z: number };

/** Every block of a box, row by row with alternating direction, so the walk from one to the next is short. */
export function serpentine(from: Point, to: Point): Point[] {
  const [x0, x1] = [Math.floor(Math.min(from.x, to.x)), Math.floor(Math.max(from.x, to.x))];
  const [y0, y1] = [Math.floor(Math.min(from.y, to.y)), Math.floor(Math.max(from.y, to.y))];
  const [z0, z1] = [Math.floor(Math.min(from.z, to.z)), Math.floor(Math.max(from.z, to.z))];
  const points: Point[] = [];
  for (let y = y0; y <= y1; y++) {
    for (let x = x0; x <= x1; x++) {
      const row = (x - x0) % 2 === 0;
      for (let i = 0; i <= z1 - z0; i++) points.push({ x, y, z: row ? z0 + i : z1 - i });
    }
  }
  return points;
}

/** activate_block on every block of a box: one tool call for a whole field, counted rather than failed per block. */
async function activateArea(
  backend: MinecraftBackend,
  params: { x: number; y: number; z: number; item?: string | undefined; face?: "up" | "down" | "north" | "south" | "east" | "west" | undefined; timeoutMs?: number | undefined },
  to: Point,
  signal: AbortSignal | undefined,
) {
  const points = serpentine(params, to);
  if (points.length > MAX_AREA_BLOCKS) throw new Error(`The box has ${points.length} blocks; at most ${MAX_AREA_BLOCKS} at a time.`);
  let done = 0;
  const skipped: string[] = [];
  let stopped: string | undefined;
  for (const position of points) {
    if (signal?.aborted) {
      stopped = "cancelled";
      break;
    }
    const result = await backend.act({ type: "activate_block", position, item: given(params.item), face: given(params.face), timeoutMs: params.timeoutMs }, signal);
    if (result.ok) {
      done++;
      continue;
    }
    const why = result.message ?? "failed";
    // out of the item, or the NPC was stopped: no point trying the rest
    if (/^no .* in the inventory|interrupt|cancel|busy/i.test(why)) {
      stopped = why;
      break;
    }
    if (skipped.length < 8) skipped.push(`${position.x} ${position.y} ${position.z}: ${why.split("\n")[0]}`);
  }
  const summary = `used ${params.item ?? "the held item"} on ${done} of ${points.length} blocks`;
  const details = { done, blocks: points.length, skipped: skipped.length, firstSkipped: skipped, stopped: stopped ?? null };
  if (done === 0) throw new Error(`Nothing happened on any of the ${points.length} blocks${stopped ? ` (${stopped})` : ""}. ${skipped.slice(0, 3).join("; ")}`);
  return textResult(`${summary}${stopped ? `; stopped: ${stopped}` : ""}\n${JSON.stringify(details)}`, details);
}

export interface MinecraftToolOptions {
  /** The NPC's notebook; adds minecraft_remember. */
  memory?: NpcMemory | undefined;
  /** Where the NPC's own inventory rules are kept (default: in memory only). */
  inventory?: InventoryPolicyStore | undefined;
  /** Where the NPC's areas are kept (default: in memory only). */
  areas?: AreaStore | undefined;
  /** Where the NPC's reflex settings are kept (default: in memory only). */
  reflexes?: ReflexStore | undefined;
  /** What the agent has used so far (tool calls, tokens, cost), for what a job cost. */
  usage?: (() => Usage | undefined) | undefined;
  /** Tool names (with or without the minecraft_ prefix) to leave out, for comparisons such as map on and off. */
  disabled?: string[] | undefined;
}

export type Usage = { toolCalls: number; tokens: number; cost: number };

const point = (description: string) => Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description });

/** The difference in usage since a job began, rounded for reading. */
function usageSince(start: Usage | undefined, now: Usage | undefined): Record<string, number> | undefined {
  if (!start || !now) return undefined;
  return { toolCalls: now.toolCalls - start.toolCalls, tokens: now.tokens - start.tokens, cost: Math.round((now.cost - start.cost) * 1000) / 1000 };
}

export function createMinecraftTools(backend: MinecraftBackend, options: MinecraftToolOptions = {}): ToolDefinition[] {
  const inventoryRules = options.inventory ?? new InventoryPolicyStore();
  const areaStore = options.areas ?? new AreaStore();
  const reflexStore = options.reflexes ?? new ReflexStore();
  let job: { name: string; usage: Usage | undefined } | undefined;
  const tools: ToolDefinition[] = [
    defineTool({
      name: "minecraft_status",
      label: "Minecraft Status",
      description: "Get the current Minecraft NPC connection and player status.",
      promptSnippet: "minecraft_status: inspect whether the Minecraft NPC is connected and spawned.",
      parameters: Type.Object({}),
      async execute() {
        const status = backend.status();
        return textResult(JSON.stringify(status), status);
      },
    }),
    defineTool({
      name: "minecraft_observe",
      label: "Minecraft Observe",
      description: "Observe the NPC's current Minecraft state: position, health, inventory, players, entities, and nearby blocks.",
      promptSnippet: "minecraft_observe: inspect position, health, inventory, nearby players/entities/blocks.",
      parameters: Type.Object({
        radius: Type.Optional(Type.Number({ description: "Block search radius for nearby blocks. Default 16." })),
        maxBlocks: Type.Optional(Type.Number({ description: "Maximum nearby blocks to return. Default 24." })),
        maxEntities: Type.Optional(Type.Number({ description: "Maximum nearby entities to return. Default 16." })),
        maxPlayers: Type.Optional(Type.Number({ description: "Maximum players to return. Default 16." })),
      }),
      async execute(_toolCallId, params) {
        const observation = await backend.observe(params);
        return textResult(JSON.stringify(observation), observation);
      },
    }),
    defineTool({
      name: "minecraft_say",
      label: "Minecraft Say",
      description: "Send a public chat message from the Minecraft NPC.",
      promptSnippet: "minecraft_say: speak to players in Minecraft chat.",
      parameters: Type.Object({
        message: Type.String({ description: "Message to send in Minecraft chat." }),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "chat", message: params.message });
        return actionResult(result, "Message sent");
      },
    }),
    defineTool({
      name: "minecraft_wait",
      label: "Minecraft Wait",
      description: "Wait for a number of milliseconds or Minecraft ticks.",
      parameters: Type.Object({
        ms: Type.Optional(Type.Number({ description: "Milliseconds to wait." })),
        ticks: Type.Optional(Type.Number({ description: "Minecraft ticks to wait. 20 ticks is about one second." })),
      }),
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "wait", ms: params.ms, ticks: params.ticks }, signal);
        return actionResult(result, "Wait completed");
      },
    }),
    defineTool({
      name: "minecraft_inventory",
      label: "Minecraft Inventory",
      description: "List the NPC's inventory: item names, display names, counts and slots.",
      promptSnippet: "minecraft_inventory: inspect exactly what items the NPC has before dropping, giving, equipping, or crafting.",
      parameters: Type.Object({}),
      async execute() {
        const result = await backend.act({ type: "inventory" });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_count_item",
      label: "Minecraft Count Item",
      description: "Count how many of an item the NPC has by registry name, such as oak_log or minecraft:oak_log.",
      promptSnippet: "minecraft_count_item: count a specific inventory item by name.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name, display name, or spaced name, for example oak_log or oak log." }),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "count_item", item: params.item });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_drop_item",
      label: "Minecraft Drop Item",
      description: "Drop/toss an inventory item by name and count using normal player item dropping.",
      promptSnippet: "minecraft_drop_item: drop an item by name/count, thrown the way the NPC faces.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to drop. Defaults to all matching items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "drop_item", item: params.item, count: allIfNotPositive(params.count), timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_drop_inventory",
      label: "Minecraft Drop Inventory",
      description: "Drop all inventory items, or all stacks matching one item name.",
      promptSnippet: "minecraft_drop_inventory: drop all carried items, optionally filtered by item name.",
      parameters: Type.Object({
        item: Type.Optional(Type.String({ description: "Optional item filter. If omitted, drops all normal inventory items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds per dropped item group. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "drop_inventory", item: given(params.item), timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_give_player_item",
      label: "Minecraft Give Player Item",
      description: "Move near a visible player, look at them, and toss an item to them using normal player behavior.",
      promptSnippet: "minecraft_give_player_item: hand an item to a visible player by moving nearby and throwing it to them; if it falls short it tries once more from right next to them, and fails (saying where the items are) if they still did not pick it up.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username." }),
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to give. Defaults to all matching items." })),
        range: Type.Optional(Type.Number({ description: "How close to move before tossing. Default 2." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "give_player_item",
            username: params.username,
            item: params.item,
            count: allIfNotPositive(params.count),
            range: params.range,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_look_at",
      label: "Minecraft Look At",
      description: "Look at coordinates, a block center, a visible player, or a visible entity.",
      promptSnippet: "minecraft_look_at: aim the NPC at a player/entity/block/position before interacting or speaking.",
      parameters: Type.Object({
        x: Type.Optional(Type.Number({ description: "Target x coordinate." })),
        y: Type.Optional(Type.Number({ description: "Target y coordinate." })),
        z: Type.Optional(Type.Number({ description: "Target z coordinate." })),
        targetType: Type.Optional(Type.String({ description: "Use 'block' to look at the center of the block at x/y/z; otherwise coordinates are exact." })),
        username: Type.Optional(Type.String({ description: "Visible player username to look at." })),
        entityId: Type.Optional(Type.Number({ description: "Visible entity id to look at." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const coordinates =
          spot(params);
        const action: MinecraftAction = {
          type: "look_at",
          username: params.username,
          entityId: params.entityId,
        };
        if (coordinates && params.targetType === "block") action.block = coordinates;
        else if (coordinates) action.position = coordinates;
        const result = await backend.act(action, signal);
        return actionResult(result, "Looked at target");
      },
    }),
    defineTool({
      name: "minecraft_move_to",
      label: "Minecraft Move To",
      description:
        "Walk the NPC to a block position with Baritone pathfinding: it walks around obstacles and avoids hazards, pushing through leaves but breaking and placing nothing else. Fails if there is no walkable path; then, if what is in the way may be dug through (your judgement: natural ground, not someone's wall), move again with dig: true to dig a way (and climb on carried blocks, taken away again later). Protected areas are never dug through.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        range: Type.Optional(Type.Number({ description: "Stop within this many blocks of the target. Default 1." })),
        dig: Type.Optional(Type.Boolean({ description: "Dig through what is in the way if there is no walkable path. Default false." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "move_to", position: { x: params.x, y: params.y, z: params.z }, range: params.range, timeoutMs: params.timeoutMs, dig: params.dig },
          signal,
        );
        return actionResult(result, "Arrived");
      },
    }),
    defineTool({
      name: "minecraft_go_to_player",
      label: "Minecraft Go To Player",
      description: "Move near a visible player once using pathfinding (walking only unless dig: true, as for minecraft_move_to).",
      promptSnippet: "minecraft_go_to_player: walk near a visible player without continuing to follow them.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username." }),
        range: Type.Optional(Type.Number({ description: "Acceptable range from player. Default 2." })),
        dig: Type.Optional(Type.Boolean({ description: "Dig through what is in the way if there is no walkable path. Default false." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "go_to_player", username: params.username, range: params.range, timeoutMs: params.timeoutMs, dig: params.dig }, signal);
        return actionResult(result, "Arrived near player");
      },
    }),
    defineTool({
      name: "minecraft_follow_player",
      label: "Minecraft Follow Player",
      description: "Follow a visible player using pathfinding until cancelled or given another action.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username to follow." }),
        range: Type.Optional(Type.Number({ description: "Follow distance in blocks. Default 2." })),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({
          type: "follow_player",
          username: params.username,
          range: params.range,
        });
        return actionResult(result, "Following player");
      },
    }),
    defineTool({
      name: "minecraft_find_block",
      label: "Minecraft Find Block",
      description:
        "Find nearby loaded blocks by Minecraft registry name (oak_log, crafting_table), block tag (#logs, #ores, #beds, #flowers, #saplings) or a comma list (iron_ore, deepslate_iron_ore). Each block says how it lies: exposed sky (a side open to daylight: a cliff, a slope, the surface), cave (open to a dark cave) or buried (getting it means digging down to it); a fluid says whether it is a source (what a bucket fills from) and open to the sky.",
      parameters: Type.Object({
        block: Type.String({ description: "Block name, #tag or comma list, for example oak_log, #logs or coal_ore, deepslate_coal_ore." }),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        count: Type.Optional(Type.Number({ description: "Maximum blocks to return. Default 1." })),
        exposed: Type.Optional(Type.Boolean({ description: "Only blocks with a side open to the air (not buried)." })),
        source: Type.Optional(Type.Boolean({ description: "Fluids: only source blocks." })),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "find_block", block: params.block, radius: params.radius, count: params.count, exposed: params.exposed, source: params.source });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_dig_block",
      label: "Minecraft Dig Block",
      description: "Dig a loaded block at the given coordinates, walking into reach first if needed, then pick up what it dropped. Walking does not dig, so a block buried in the ground (ore in rock) needs minecraft_collect_block instead. A crop that is still growing is refused (harvest ripe ones with minecraft_collect_block).",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 45000." })),
        pickup: Type.Optional(Type.Boolean({ description: "Pick up the dropped item afterwards. Default true." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "dig_block", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs, pickup: params.pickup },
          signal,
        );
        return actionResult(result, "Block dug");
      },
    }),
    defineTool({
      name: "minecraft_collect_block",
      label: "Minecraft Collect Block",
      description:
        "Find and dig nearby blocks by registry name, picking up the drops; it digs its way to blocks inside the ground, so it is the way to mine ore. Left to itself it takes the handiest blocks first: near, and lying open (in a cliff, on a slope, in a cave) before buried ones it would have to dig down to; give positions (from minecraft_find_block or a view) to mine exactly the blocks you chose, in your order. The result says what else it dug through on the way (minecraft_changes shows where). It never digs in your protected areas (minecraft_areas), and with area it mines only inside that mine area. It digs through whatever else is on the way, so near anything people built, look first (minecraft_survey) and protect what should stay. A tag (#logs: any tree; #ores; #iron_ores) or comma list takes every matching kind. Crops (wheat, carrots, potatoes, beetroots, nether_wart) are harvested like a farmer: only ripe plants, drops picked up, each spot replanted from them. Logs are taken a whole tree at a time (climbing tall ones on dirt, cobblestone, planks or the logs themselves, and replanting a sapling), so the result can be more than count. When the tool wears out, a new one is crafted from what you carry and the job carries on; so does a job a fight interrupted.",
      parameters: Type.Object({
        block: Type.String({ description: "Block name, #tag or comma list, for example oak_log, #logs or #iron_ores." }),
        count: Type.Optional(Type.Number({ description: "Number of blocks to dig. Default 1." })),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        area: Type.Optional(Type.String({ description: "Name of one of your mine areas to mine in (and nowhere else)." })),
        positions: Type.Optional(
          Type.Array(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }), {
            description: "Exactly these blocks, in this order (up to 64); count defaults to how many.",
          }),
        ),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout for the whole collection in milliseconds. Default 120000, and at least 6000 per block requested (up to 300000)." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "collect_block",
            block: params.block,
            count: allIfNotPositive(params.count),
            radius: params.radius,
            timeoutMs: params.timeoutMs,
            area: given(params.area),
            positions: params.positions?.length ? params.positions : undefined,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_survey",
      label: "Minecraft Survey",
      description:
        "What is around you, as facts: blocks other than terrain and wild plants (whether people put them there or the world generated them with a ruin, village or mineshaft) grouped into structures, each with its corners, distance, main materials, the kinds of block it contains (doors, beds, storage, workstations, crops, lights, fences...), whether sky light reaches above it, and which of your areas covers it; scattered single such blocks; villagers, golems and animals with a name, owner or lead; players; and natural resources (ores, stone, logs) with how they lie (open to the sky, to a cave, or buried).",
      promptSnippet: "minecraft_survey: see what is built, farmed or looked after around you before you dig or gather.",
      parameters: Type.Object({
        radius: Type.Optional(Type.Number({ description: "How far around to look. Default 24, at most 48." })),
        height: Type.Optional(Type.Number({ description: "How far above and below. Default 12, at most 32." })),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "survey_area", radius: params.radius, height: params.height });
        return actionResult(result, "Surveyed");
      },
    }),
    defineTool({
      name: "minecraft_areas",
      label: "Minecraft Areas",
      description:
        "See or change the places you have decided about; they are remembered. protect: leave it as it is (someone's house, farm, pen or garden, a village, what a player told you to keep off); your body then never breaks anything there while walking, digging a way, mining or felling (what you do on purpose with dig_block, place_block or build is still up to you). mine: a place where digging is welcome (a quarry, the hills a player pointed you to); collect_block with area mines only there, and onlyMineInMineAreas keeps all mining to mine areas. Give an area as two corners (from, to; a survey gives a structure's corners: add a block or two around them) or as a center and radius. Turn players' guidance into areas: \"mine in the hills east of camp\" -> a mine area there; \"don't dig near the village\" -> protect it. With no parameters it lists them.",
      promptSnippet: "minecraft_areas: protect places (builds, farms, what players said to leave alone) or mark where mining is welcome (remembered).",
      parameters: Type.Object({
        set: Type.Optional(
          Type.Array(
            Type.Object({
              name: Type.String({ description: "Short name, for example steve_house, village, east_quarry." }),
              kind: Type.Union([Type.Literal("protect"), Type.Literal("mine")]),
              from: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "One corner." })),
              to: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "The opposite corner." })),
              center: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "Center, with radius." })),
              radius: Type.Optional(Type.Number({ description: "Blocks around the center." })),
              height: Type.Optional(Type.Number({ description: "Blocks above and below the center (default: radius)." })),
              note: Type.Optional(Type.String({ description: "Why, or who asked." })),
            }),
            { description: "Areas to add (or replace, same name)." },
          ),
        ),
        remove: Type.Optional(Type.Array(Type.String(), { description: "Names of areas to remove." })),
        onlyMineInMineAreas: Type.Optional(Type.Boolean({ description: "Keep all mining to mine areas." })),
      }),
      async execute(_toolCallId, params, signal) {
        const changing = params.set !== undefined || params.remove !== undefined || params.onlyMineInMineAreas !== undefined;
        if (!changing) return textResult(describeAreas(areaStore.get()), areaStore.get());
        const result = await areaStore.change(backend, { set: params.set, remove: params.remove, onlyMineInMineAreas: params.onlyMineInMineAreas }, signal);
        if (!result.ok) throw new Error(result.message ?? "the areas were not accepted");
        return textResult(`Areas updated (remembered).\n${describeAreas(areaStore.get())}`, areaStore.get());
      },
    }),
    defineTool({
      name: "minecraft_find_container",
      label: "Minecraft Find Container",
      description: "Find nearby loaded storage containers such as chests, barrels, shulker boxes, dispensers, droppers, and hoppers.",
      promptSnippet: "minecraft_find_container: find nearby storage containers before listing/depositing/withdrawing items.",
      parameters: Type.Object({
        container: Type.Optional(Type.String({ description: "Optional container block name, such as chest or barrel." })),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        count: Type.Optional(Type.Number({ description: "Maximum containers to return. Default 8." })),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "find_container", container: params.container, radius: params.radius, count: params.count });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_container_contents",
      label: "Minecraft Container Contents",
      description: "Open a storage container at coordinates, list its contents, and close it.",
      promptSnippet: "minecraft_container_contents: inspect a chest/barrel/shulker/dispenser/dropper/hopper by coordinates.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "container_contents", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_deposit_item",
      label: "Minecraft Deposit Item",
      description: "Deposit an inventory item into a storage container at coordinates.",
      promptSnippet: "minecraft_deposit_item: put a named item/count into a nearby chest or storage container.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to deposit. Defaults to all matching items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "deposit_item",
            position: { x: params.x, y: params.y, z: params.z },
            item: params.item,
            count: allIfNotPositive(params.count),
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_withdraw_item",
      label: "Minecraft Withdraw Item",
      description: "Withdraw an item from a storage container at coordinates into the NPC inventory.",
      promptSnippet: "minecraft_withdraw_item: take a named item/count from a chest or storage container.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to withdraw. Defaults to all matching items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "withdraw_item",
            position: { x: params.x, y: params.y, z: params.z },
            item: params.item,
            count: allIfNotPositive(params.count),
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_equip_item",
      label: "Minecraft Equip Item",
      description: "Equip an inventory item by name to hand, off-hand, head, torso, legs, or feet.",
      promptSnippet: "minecraft_equip_item: equip a named item before placing, using, combat, or wearing armor.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        destination: Type.Optional(Type.String({ description: "Equipment destination: hand, off-hand, head, torso, legs, or feet. Default hand." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 10000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "equip_item", item: params.item, destination: params.destination, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_place_block",
      label: "Minecraft Place Block",
      description: "Place the held block, or a named inventory block, at target coordinates using normal player placement.",
      promptSnippet: "minecraft_place_block: place a held/named block at an empty target coordinate next to a solid reference block.",
      parameters: Type.Object({
        x: Type.Number({ description: "Target block x coordinate where the new block should appear." }),
        y: Type.Number({ description: "Target block y coordinate where the new block should appear." }),
        z: Type.Number({ description: "Target block z coordinate where the new block should appear." }),
        item: Type.Optional(Type.String({ description: "Optional item/block name to equip before placing." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 45000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "place_block", position: { x: params.x, y: params.y, z: params.z }, item: given(params.item), timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_activate_block",
      label: "Minecraft Activate Block",
      description:
        "Right-click/use a loaded block at coordinates, such as a button, lever, door, bed, or crafting table; with item, hold that item while doing it: a bucket on water or lava (fill) or on a block (empty it there), flint_and_steel on a block (fire, nether portal), bone_meal on a crop or sapling, a hoe on dirt or grass (farmland), seeds/wheat_seeds/carrot/potato on farmland (plant). With to, it does the same to every block of the box from x/y/z to to (up to 64; a field: till it, then plant it), skipping blocks where nothing happens.",
      promptSnippet: "minecraft_activate_block: right-click a block, optionally holding an item (bucket, hoe, seeds, bone meal, flint and steel).",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.Optional(Type.String({ description: "Item to hold while right-clicking, for example bucket, water_bucket, wooden_hoe, wheat_seeds, bone_meal." })),
        face: Type.Optional(
          Type.Union([Type.Literal("up"), Type.Literal("down"), Type.Literal("north"), Type.Literal("south"), Type.Literal("east"), Type.Literal("west")], {
            description: "Side of the block to click. Default: the side facing the NPC (up for farmland and crops).",
          }),
        ),
        to: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "Other corner of a box of blocks to do the same to." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        if (params.to && serpentine(params, params.to).length > 1) return activateArea(backend, params, params.to, signal);
        const result = await backend.act(
          { type: "activate_block", position: { x: params.x, y: params.y, z: params.z }, item: given(params.item), face: given(params.face), timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_use_item",
      label: "Minecraft Use Item",
      description:
        "Use (right-click) the held item or a named one, as a player would in the air: throw an egg, snowball or ender pearl, drink a potion or milk, eat, blow a horn, place a boat. Aim at coordinates (lookAt), a block, an entity, or straight ahead; holdTicks keeps it held (draw a bow, raise a shield). For an item used on a block use minecraft_activate_block; on a mob, minecraft_interact_entity.",
      promptSnippet: "minecraft_use_item: right-click with an item in the air (throw, drink, bow).",
      parameters: Type.Object({
        item: Type.Optional(Type.String({ description: "Item to use. Default: the held item." })),
        lookAt: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "Point to aim at." })),
        entityId: Type.Optional(Type.Number({ description: "Entity to aim at (id from minecraft_observe)." })),
        holdTicks: Type.Optional(Type.Number({ description: "Keep the use key held this many ticks (20 = 1 s; a full bow draw is 20). Default: one click." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 20000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "use_item", item: given(params.item), lookAt: spot(params.lookAt), entityId: params.entityId, holdTicks: params.holdTicks, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_interact_entity",
      label: "Minecraft Interact Entity",
      description:
        "Walk to a mob (entity id from minecraft_observe) and right-click it, optionally holding an item: shears on a sheep (wool), wheat on two cows or sheep, seeds on chickens, carrots on pigs (breeding: feed both), a bucket on a cow (milk), a name tag, a lead. Without item it uses the held item or empty hand (mount a horse or boat, open a villager). Reports what was gained and used.",
      promptSnippet: "minecraft_interact_entity: right-click a mob with an item (shear, breed, milk, name, leash).",
      parameters: Type.Object({
        entityId: Type.Number({ description: "Entity id from minecraft_observe." }),
        item: Type.Optional(Type.String({ description: "Item to hold, for example shears, wheat, bucket." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "interact_entity", entityId: params.entityId, item: given(params.item), timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_trade",
      label: "Minecraft Trade",
      description:
        "Trade with a villager or wandering trader (entity id from minecraft_observe): walks over, opens its trades and makes one by offer index or by the item wanted, times times while the payment lasts. With neither offer nor want it only lists the offers (what each costs and gives).",
      promptSnippet: "minecraft_trade: list a villager's offers or trade with it.",
      parameters: Type.Object({
        entityId: Type.Number({ description: "Villager or wandering trader entity id." }),
        offer: Type.Optional(Type.Number({ description: "Offer index from the list (0 = first)." })),
        want: Type.Optional(Type.String({ description: "Item wanted, for example bread or emerald; picks the first offer that gives it." })),
        times: Type.Optional(Type.Number({ description: "How many times to make the trade. Default 1." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "trade", entityId: params.entityId, offer: params.offer, want: given(params.want), times: params.times, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_fish",
      label: "Minecraft Fish",
      description:
        "Fish with a fishing rod (carried) in water in front of the NPC: casts, waits for a bite and reels in, count times. Stand at the water's edge facing the water first (minecraft_move_to, then minecraft_look_at the water).",
      promptSnippet: "minecraft_fish: fish at the water in front of the NPC.",
      parameters: Type.Object({
        count: Type.Optional(Type.Number({ description: "Catches to make. Default 1." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 120000 (and at least 45000 per catch)." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "fish", count: params.count, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_smelt",
      label: "Minecraft Smelt",
      description:
        "Smelt or cook items in a furnace (raw_iron, raw_gold, cobblestone, sand, beef, logs to charcoal): uses the nearest furnace, smoker (food, twice as fast) or blast furnace (ores, twice as fast), or the one at x/y/z (with none near, one carried is put down next to the NPC and taken back afterwards; craft one from 8 cobblestone at a crafting table), adds fuel (coal, charcoal, planks, logs; or the named fuel), waits about 10 s an item and takes the output. wait false loads it and returns at once (collect later with minecraft_withdraw_item from the furnace).",
      promptSnippet: "minecraft_smelt: smelt or cook items in a furnace, fuelling it and taking the output.",
      parameters: Type.Object({
        item: Type.String({ description: "Item to smelt, for example raw_iron, beef, sand." }),
        count: Type.Optional(Type.Number({ description: "How many to smelt. Default 1." })),
        fuel: Type.Optional(Type.String({ description: "Fuel to use. Default: the best carried (coal, charcoal, planks, logs...)." })),
        x: Type.Optional(Type.Number({ description: "Furnace x (with y and z). Default: the nearest furnace." })),
        y: Type.Optional(Type.Number()),
        z: Type.Optional(Type.Number()),
        wait: Type.Optional(Type.Boolean({ description: "Wait for the output and take it. Default true." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default: 10.5 s an item plus 30 s (up to 300000)." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const position = spot(params);
        const result = await backend.act(
          { type: "smelt", item: params.item, count: params.count, fuel: given(params.fuel), position, wait: params.wait, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_build",
      label: "Minecraft Build",
      description:
        "Build a structure in one action: up to 512 blocks given as boxes (two corners; fill solid, hollow or walls) and single blocks, later entries winning (a single air block cuts a door or window). Checks the materials first, clears what is in the way, places bottom-up from the inventory, scaffolds and pillars for high or floating blocks and takes the scaffolding down again; it works from outside the structure and never leaves itself shut in. A block can carry its state in Minecraft syntax, placed the right way round: oak_stairs[facing=north,half=bottom], oak_log[axis=x], oak_slab[type=top], oak_door[facing=south] (one entry for a door, at its lower half), red_bed[facing=east] (at its foot), furnace[facing=west], glass_pane, torch. Example hut: floor box, walls box (fill walls), roof box, air for the doorway, then a door. onlyEmpty places only where nothing is (air, water, plants) and never breaks anything (filling, adding to what stands). followGround makes heights relative to the ground: the lowest y of the plan goes right on top of the ground in each column (a fence or wall along a slope: give it at one y). preview reports what it would place, what it would break, what it needs and lacks, doing nothing.",
      promptSnippet: "minecraft_build: build walls, floors, roofs or a whole hut from boxes and blocks.",
      parameters: Type.Object({
        boxes: Type.Optional(
          Type.Array(
            Type.Object({
              from: Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }),
              to: Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }),
              block: Type.String({ description: "Block to place, or air to clear the box." }),
              fill: Type.Optional(
                Type.Union([Type.Literal("solid"), Type.Literal("hollow"), Type.Literal("walls")], {
                  description: "solid (default), hollow (outer shell with floor and roof) or walls (sides only).",
                }),
              ),
            }),
          ),
        ),
        blocks: Type.Optional(
          Type.Array(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number(), block: Type.String({ description: "Block, or air to clear the spot." }) })),
        ),
        onlyEmpty: Type.Optional(Type.Boolean({ description: "Place only where nothing is; never break anything." })),
        followGround: Type.Optional(Type.Boolean({ description: "Heights relative to the ground under each column (fences and walls on slopes)." })),
        preview: Type.Optional(Type.Boolean({ description: "Only report what it would place, break and need." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default: 2 s a block plus 30 s (up to 300000)." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const plan = planBuild(params.boxes ?? [], params.blocks ?? []);
        if (plan.length === 0) throw new Error("Nothing to build: give boxes or blocks.");
        const result = await backend.act(
          { type: "build", blocks: plan, timeoutMs: params.timeoutMs, onlyEmpty: params.onlyEmpty, followGround: params.followGround, preview: params.preview },
          signal,
        );
        if (!result.ok && result.message) result.message = `${result.message} (plan: ${plan.length} blocks, needs ${JSON.stringify(materials(plan))})`;
        return actionResult(result, "Built");
      },
    }),    defineTool({
      name: "minecraft_craft_item",
      label: "Minecraft Craft Item",
      description: "Craft an item by registry/display name using available inventory and, if useful, a nearby crafting table.",
      promptSnippet: "minecraft_craft_item: craft a named item/count from inventory, optionally using a nearby crafting table.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Desired output item count. Default 1." })),
        useCraftingTable: Type.Optional(Type.Boolean({ description: "If false, only use 2x2 inventory recipes. Default auto-use nearby table if needed." })),
        radius: Type.Optional(Type.Number({ description: "Crafting table search radius. Default 32." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "craft_item",
            item: params.item,
            count: allIfNotPositive(params.count),
            useCraftingTable: params.useCraftingTable,
            radius: params.radius,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_eat",
      label: "Minecraft Eat",
      description: "Eat the named food, or the best food carried (harmful foods such as rotten flesh are skipped). Fails when not hungry.",
      promptSnippet: "minecraft_eat: eat food from the inventory to restore hunger.",
      parameters: Type.Object({
        item: Type.Optional(Type.String({ description: "Food item name. Defaults to the best food carried." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "eat", item: given(params.item) }, signal);
        return actionResult(result, "Ate");
      },
    }),
    defineTool({
      name: "minecraft_attack_entity",
      label: "Minecraft Attack Entity",
      description:
        "Attack a visible mob by entity id (from minecraft_observe) with full-strength hits, holding the best weapon carried, until it dies. Walks to it first. Players cannot be attacked.",
      promptSnippet: "minecraft_attack_entity: fight or hunt a mob by its entity id from minecraft_observe.",
      parameters: Type.Object({
        entityId: Type.Number({ description: "Entity id from minecraft_observe." }),
        maxHits: Type.Optional(Type.Number({ description: "Stop after this many hits. Default: until it dies." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "attack_entity", entityId: params.entityId, maxHits: params.maxHits, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Attacked");
      },
    }),
    defineTool({
      name: "minecraft_tidy_inventory",
      label: "Minecraft Tidy Inventory",
      description:
        "Sort out the inventory like a player. Without chest: merge part stacks and throw away everything the inventory rules let go (worthless things such as leaf litter and rotten flesh, and spare dirt, stone and seeds beyond the working stock) to make room now. With chest: walk to that chest and put away everything beyond what the rules keep carried (tools, armor, food, torches, a stock of dirt, cobblestone, saplings and seeds stay; materials, ores, loot go in), throwing worthless things away instead. keep names more things to keep carried this time (item names, #tags, @tools/@armor/@food/@blocks). The body also tidies on its own when nearly full.",
      promptSnippet: "minecraft_tidy_inventory: make room (throw away junk) or put things away in a chest, keeping tools and food.",
      parameters: Type.Object({
        chest: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "Chest (or barrel) to put things away in." })),
        keep: Type.Optional(Type.Array(Type.String(), { description: "More to keep carried this time, for example oak_planks, #logs, @blocks." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "tidy_inventory", chest: spot(params.chest), keep: params.keep, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Tidied");
      },
    }),
    defineTool({
      name: "minecraft_pick_up_items",
      label: "Minecraft Pick Up Items",
      description:
        "Walk to a spot (or stay where you are) and pick up the items lying on the ground within radius blocks of it: everything, or only the named items (names, #tags, @tools/@armor/@food/@blocks). For example your things where you died (minecraft_status lastDeath has the spot), or something a player dropped for you. Items you just threw away are left lying. Walking only unless dig: true (as for minecraft_move_to), for things lying where no walkable path goes, such as a ledge or hole you dug.",
      promptSnippet: "minecraft_pick_up_items: go to a spot and pick up the items lying there (e.g. where you died).",
      parameters: Type.Object({
        x: Type.Optional(Type.Number({ description: "Where to go; leave out x, y and z to pick up around where you stand." })),
        y: Type.Optional(Type.Number()),
        z: Type.Optional(Type.Number()),
        radius: Type.Optional(Type.Number({ description: "How far around the spot to pick things up. Default 8, at most 32." })),
        items: Type.Optional(Type.Array(Type.String(), { description: "Only these items (names, #tags, @classes). Default: everything." })),
        dig: Type.Optional(Type.Boolean({ description: "Dig through what is in the way if there is no walkable path. Default false." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const position = spot(params);
        const items = params.items?.map((item) => given(item)).filter((item): item is string => item !== undefined);
        const result = await backend.act({ type: "pick_up_items", position, radius: params.radius, items: items?.length ? items : undefined, dig: params.dig, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Picked up");
      },
    }),
    defineTool({
      name: "minecraft_clean_up",
      label: "Minecraft Clean Up",
      description:
        "Take away the blocks you put down only for yourself and left standing (an escape pillar from a fight, scaffolding or a tree-felling pillar left when a job stopped) within radius blocks, and pick up what they drop. minecraft_status litter lists what is left. Your body does this by itself when idle and they are close; use this for ones further away.",
      promptSnippet: "minecraft_clean_up: take away blocks you left standing for yourself (pillars, scaffolding).",
      parameters: Type.Object({
        radius: Type.Optional(Type.Number({ description: "How far to look. Default 32, at most 64." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "clean_up", radius: params.radius, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Cleaned up");
      },
    }),
    defineTool({
      name: "minecraft_job",
      label: "Minecraft Job",
      description:
        "Mark a piece of work as a job: begin it with a name and, if it has one, the box it is meant to change (a farm, a house plot, a quarry). Everything you change meanwhile is noted with the job. review (or finish, which ends it) tells you what changed outside the box, holes and blocks left behind, blocks you put down only for yourself and left, farmland trampled, logs left hanging, items lying around, an unfinished build, and what the job cost so far. Beginning a new job finishes the last one.",
      promptSnippet: "minecraft_job: begin a named job (with its area), then review or finish it to see what it changed and left behind.",
      parameters: Type.Object({
        mode: Type.Union([Type.Literal("begin"), Type.Literal("review"), Type.Literal("finish")]),
        name: Type.Optional(Type.String({ description: "Short name, for begin: farm_expansion, east_fence." })),
        from: Type.Optional(point("One corner of where the job is meant to change things.")),
        to: Type.Optional(point("The opposite corner.")),
      }),
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "job", mode: params.mode, name: params.name, from: spot(params.from), to: spot(params.to) }, signal);
        const now = options.usage?.();
        if (result.ok && isObject(result.data)) {
          const data = result.data as Record<string, unknown>;
          if (params.mode === "begin") {
            const previous = job;
            job = { name: params.name ?? "", usage: now };
            const spent = usageSince(previous?.usage, now);
            if (spent && isObject(data.previousJobReview)) (data.previousJobReview as Record<string, unknown>).spent = spent;
          } else if (job) {
            const spent = usageSince(job.usage, now);
            if (spent) {
              data.spent = spent;
              result.message = `${result.message ?? ""} (so far: ${spent.toolCalls} tool calls, ${spent.tokens} tokens, $${spent.cost})`;
            }
            if (params.mode === "finish") job = undefined;
          }
        }
        return actionResult(result, "Job");
      },
    }),
    defineTool({
      name: "minecraft_changes",
      label: "Minecraft Changes",
      description:
        "What you have changed in the world that is still different: every spot you dug, placed or replaced (by your own actions, pathfinding, felling, fights), what was there and what is there now, grouped into places. In a box, within a radius, or of one job; with nothing given, everywhere. Fill your holes and take away what you left with minecraft_undo.",
      promptSnippet: "minecraft_changes: list the holes you dug and blocks you placed that are still there.",
      parameters: Type.Object({
        from: Type.Optional(point("One corner.")),
        to: Type.Optional(point("The opposite corner.")),
        radius: Type.Optional(Type.Number({ description: "Blocks around you." })),
        job: Type.Optional(Type.String({ description: "Only this job's changes." })),
        minutes: Type.Optional(Type.Number({ description: "Only changes made in the last this many minutes." })),
      }),
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "changes", from: spot(params.from), to: spot(params.to), radius: params.radius, job: given(params.job), minutes: params.minutes },
          signal,
        );
        return actionResult(result, "Changes");
      },
    }),
    defineTool({
      name: "minecraft_undo",
      label: "Minecraft Undo",
      description:
        "Put back what you changed in a box, within a radius (default 16) or in one job: blocks you placed are taken away, holes you dug are filled with what was there, or with the same kind of ground you carry (dirt where grass was, cobblestone where stone was). Trees you felled stay felled (plant a sapling), and trampled farmland needs a hoe. what: dug (fill only), placed (take away only) or all. preview reports what it would do and need.",
      promptSnippet: "minecraft_undo: fill the holes you dug and take away blocks you placed, in a box, radius or job.",
      parameters: Type.Object({
        from: Type.Optional(point("One corner.")),
        to: Type.Optional(point("The opposite corner.")),
        radius: Type.Optional(Type.Number({ description: "Blocks around you. Default 16." })),
        job: Type.Optional(Type.String({ description: "Only this job's changes (anywhere, unless a box or radius is given)." })),
        what: Type.Optional(Type.Union([Type.Literal("all"), Type.Literal("dug"), Type.Literal("placed")])),
        preview: Type.Optional(Type.Boolean({ description: "Only report what it would do." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 180000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "undo",
            from: spot(params.from),
            to: spot(params.to),
            radius: params.radius,
            job: given(params.job),
            what: params.what,
            preview: params.preview,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Undone");
      },
    }),
    defineTool({
      name: "minecraft_map",
      label: "Minecraft Map",
      description:
        "A picture of the land around you from above, like a map item: north up, each block its map colour, shaded by slope, with a coordinate grid (lines every 8 blocks, labelled every 16), your areas outlined (protect blue, mine yellow), spots you changed (dug orange, placed cyan), basins (low ground water would pool in: a crater, a pit, a hollow; faint where it may drain beyond the view) tinted magenta, blocks you left for yourself as red crosses, players white, you red. mode ground leaves out trees, plants and snow layers to show the ground under them; mode height colours the land by height instead (blue low, red high). The exact numbers (bounds, basins with where each would spill over, players) come with it: use the picture for shape and layout, the numbers for coordinates.",
      promptSnippet: "minecraft_map: see a top-down picture of the land around you (layout, low ground, your changes).",
      parameters: Type.Object({
        radius: Type.Optional(Type.Number({ description: "Blocks around you. Default 24, at most 64." })),
        mode: Type.Optional(Type.Union([Type.Literal("surface"), Type.Literal("ground"), Type.Literal("height")])),
      }),
      async execute(_toolCallId, params, signal) {
        return imageResult(await backend.act({ type: "map", radius: params.radius, mode: params.mode }, signal), "Map");
      },
    }),
    defineTool({
      name: "minecraft_view",
      label: "Minecraft View",
      description:
        "A picture of part of the world, drawn from the blocks around you (your body has no screen), with nothing interpreted for you. look: what you would see from your eyes, towards a block (at) or a direction (yaw: 0 south, 90 west, 180 north, 270 east; pitch: positive looks down), without turning your head; blocks in their map colours, shaded by face and light, water seen through, players and mobs as boxes, and points 1-15 marked with the block under each. slice: the ground cut open along a line from one spot to another and seen from the side, up to 96 blocks long and 64 high (y range from bottom/top, else around the ground there): what is above and below the surface, a hole's real shape, a cave under a field, the ground under trees, how high each column is. heights: the height of every column over an area (from/to corners, up to 32x32) as a grid of numbers, with a mark where open air lies just under the top (an overhang or hollow): the way to check a patch of ground all at once, say after mending it. The exact facts come with the picture.",
      promptSnippet: "minecraft_view: see from your eyes (look), the ground cut open along a line (slice), or the heights of an area as numbers (heights).",
      parameters: Type.Object({
        mode: Type.Optional(Type.Union([Type.Literal("look"), Type.Literal("slice"), Type.Literal("heights")], { description: "look (default), slice or heights." })),
        at: Type.Optional(point("look: the block to look towards.")),
        yaw: Type.Optional(Type.Number({ description: "look: direction in degrees (0 south, 90 west, 180 north, 270 east). Default: where you face." })),
        pitch: Type.Optional(Type.Number({ description: "look: degrees down (negative up). Default: as you look now." })),
        fov: Type.Optional(Type.Number({ description: "look: field of view in degrees, 30 to 110. Default 70." })),
        distance: Type.Optional(Type.Number({ description: "look: how far, 8 to 96 blocks. Default 48." })),
        from: Type.Optional(point("slice: one end of the cut; heights: one corner (y is not used).")),
        to: Type.Optional(point("slice: the other end; heights: the opposite corner.")),
        bottom: Type.Optional(Type.Number({ description: "slice: lowest y shown." })),
        top: Type.Optional(Type.Number({ description: "slice: highest y shown; heights: look for the top from this y down." })),
      }),
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "view",
            mode: params.mode,
            at: spot(params.at),
            yaw: params.yaw,
            pitch: params.pitch,
            fov: params.fov,
            distance: params.distance,
            from: spot(params.from),
            to: spot(params.to),
            bottom: params.bottom,
            top: params.top,
          },
          signal,
        );
        return imageResult(result, "View");
      },
    }),
    defineTool({
      name: "minecraft_reflexes",
      label: "Minecraft Reflexes",
      description:
        "See or change what your body does without being told. The combat reflex fights monsters that come for you and gets away past the limits set here: health, health while shot at, how many at once, two more hits like the hardest so far, and the limits when you hold no weapon; and how it gets away (pillar up when it can, else run; always pillar; always run). The habits: putting down carried torches while mining in the dark, planting a sapling or seed back where it felled a tree or harvested a crop, and taking away its own leftover pillars and footholds when idle. Every one is your setting; minecraft_status (guardian limits and habits) shows them, and a fight's result says which limit made it get away. Remembered across restarts. With no parameters it shows the settings.",
      promptSnippet: "minecraft_reflexes: see or set your combat reflex's limits and your body's habits (torches, replanting, idle clean-up); remembered.",
      parameters: Type.Object({
        fleeAtHealth: Type.Optional(Type.Number({ description: "Get away at this health or less (20 is full). Default 6." })),
        fleeWhenShotAtHealth: Type.Optional(Type.Number({ description: "Get away at this health or less while shot at. Default 10." })),
        fleeFromPackOf: Type.Optional(Type.Number({ description: "Get away from this many hostile mobs at once. Default 4." })),
        escape: Type.Optional(Type.Union([Type.Literal("either"), Type.Literal("pillar"), Type.Literal("run")])),
        fleeWhenTwoHitsFromDeath: Type.Optional(Type.Boolean({ description: "Get away when two more hits as hard as the hardest so far would kill. Default true." })),
        unarmedFleeFrom: Type.Optional(Type.Number({ description: "Holding no weapon: get away from this many melee mobs at once. Default 2." })),
        unarmedFleeAtHealth: Type.Optional(Type.Number({ description: "Holding no weapon: get away at this health or less. Default 11." })),
        torches: Type.Optional(Type.Boolean({ description: "Put down carried torches while mining in the dark. Default true." })),
        replant: Type.Optional(Type.Boolean({ description: "Plant a sapling or seed back after felling a tree or harvesting a crop. Default true." })),
        cleanUpWhenIdle: Type.Optional(Type.Boolean({ description: "Take away your own leftover pillars and footholds nearby when idle. Default true." })),
        reset: Type.Optional(Type.Boolean({ description: "Back to the defaults (then apply any values given)." })),
      }),
      async execute(_toolCallId, params, signal) {
        const current = reflexStore.get() as Record<string, unknown>;
        const changing = params.reset || Object.entries(params).some(([key, value]) => key !== "reset" && value !== undefined && value !== current[key]);
        if (!changing) return textResult(describeReflexes(reflexStore.get()), reflexStore.get());
        const result = await reflexStore.change(backend, params, signal);
        if (!result.ok) throw new Error(result.message ?? "the reflex settings were not accepted");
        return textResult(`Updated (remembered). ${describeReflexes(reflexStore.get())}`, reflexStore.get());
      },
    }),
    defineTool({
      name: "minecraft_inventory_rules",
      label: "Minecraft Inventory Rules",
      description:
        "See or change what you carry and what your body may throw away. A rule matches items (names, #tags, @tools/@armor/@food/@blocks, comma-separated) and says how many to carry (a number or all) and what may happen to the rest: never thrown away (put in a chest), if_full (thrown when room is needed), always (worthless). Your rules come first, then the built-in ones; they are remembered across restarts. Use it when a player says what to keep (\"don't throw away my cobblestone\" -> {match: cobblestone, carry: all}) or what is junk (\"granite is rubbish\" -> {match: granite, carry: 0, discard: always}). With no parameters it shows the rules and free slots.",
      promptSnippet: "minecraft_inventory_rules: show or change what to carry and what may be thrown away (remembered).",
      parameters: Type.Object({
        set: Type.Optional(
          Type.Array(
            Type.Object({
              match: Type.String({ description: "Items: names, #tags or @tools/@armor/@food/@blocks, comma-separated." }),
              carry: Type.Optional(Type.Union([Type.Number(), Type.Literal("all")], { description: "How many to keep carried. Default all." })),
              discard: Type.Optional(
                Type.Union([Type.Literal("never"), Type.Literal("if_full"), Type.Literal("always")], {
                  description: "What may happen to the rest: never thrown away (default), if_full, or always.",
                }),
              ),
            }),
            { description: "Rules to add (or replace, same match)." },
          ),
        ),
        remove: Type.Optional(Type.Array(Type.String(), { description: "Matches of your rules to remove." })),
        tidyAt: Type.Optional(Type.Number({ description: "Tidy on its own when this many slots or fewer are free. Default 2." })),
        autoTidy: Type.Optional(Type.Boolean({ description: "Whether the body tidies on its own. Default true." })),
        reset: Type.Optional(Type.Boolean({ description: "Drop all your rules (back to the built-in ones)." })),
      }),
      async execute(_toolCallId, params, signal) {
        const changing = params.set !== undefined || params.remove !== undefined || params.tidyAt !== undefined || params.autoTidy !== undefined || params.reset;
        const result = changing
          ? await inventoryRules.change(backend, { set: params.set, remove: params.remove, tidyAt: params.tidyAt, autoTidy: params.autoTidy, reset: params.reset }, signal)
          : await backend.act({ type: "inventory_policy" }, signal);
        if (!result.ok) throw new Error(result.message ?? "the rules were not accepted");
        return textResult(`${changing ? "Rules updated (remembered).\n" : ""}${describePolicy(result.data)}`, result);
      },
    }),
    defineTool({
      name: "minecraft_cancel",      label: "Minecraft Cancel",
      description: "Cancel whatever the NPC is doing: pathfinding, following, digging, collecting, crafting, and held movement keys.",
      parameters: Type.Object({}),
      async execute() {
        const result = await backend.act({ type: "cancel" });
        return actionResult(result, "Cancelled");
      },
    }),
  ];
  const memory = options.memory;
  if (memory) {
    tools.push(
      defineTool({
        name: "minecraft_remember",
        label: "Minecraft Remember",
        description:
          "Write a note in your notebook, which survives restarts (you see it at the start of every session): home and bed coordinates, what each chest holds, jobs in progress or promised, players' wishes, landmarks. Same key replaces the note; an empty note deletes it. Returns the whole notebook.",
        promptSnippet: "minecraft_remember: keep a short note (home, chests, jobs, promises) that survives restarts.",
        parameters: Type.Object({
          key: Type.String({ description: "Short name, for example home, chest_kitchen, job_wall, steve_likes." }),
          note: Type.String({ description: "The fact to keep, with coordinates where useful. Empty to delete the note." }),
        }),
        async execute(_toolCallId, params) {
          const outcome = memory.set(params.key, params.note);
          return textResult(`Note ${params.key} ${outcome}. Notebook:\n${memory.render()}`, { outcome, notes: memory.list() });
        },
      }),
    );
  }
  const disabled = new Set((options.disabled ?? []).map((name) => (name.startsWith("minecraft_") ? name : `minecraft_${name}`)));
  return disabled.size === 0 ? tools : tools.filter((tool) => !disabled.has(tool.name));
}

/** An action's picture as an image beside its facts (the picture is left out of the text). */
function imageResult(result: ActionResult, fallback: string) {
  if (!result.ok) return actionResult(result, fallback);
  const data = isObject(result.data) ? { ...(result.data as Record<string, unknown>) } : {};
  const image = typeof data.image === "string" ? data.image : undefined;
  const mimeType = typeof data.mimeType === "string" ? data.mimeType : "image/png";
  delete data.image;
  delete data.mimeType;
  const text = `${result.message ?? fallback}\n${JSON.stringify(data)}`;
  const content: ({ type: "text"; text: string } | { type: "image"; data: string; mimeType: string })[] = [{ type: "text", text }];
  if (image) content.push({ type: "image", data: image, mimeType });
  return { content, details: { ...result, data } };
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
