import type { ToolDefinition } from "@earendil-works/pi-coding-agent";
import { defineTool } from "@earendil-works/pi-coding-agent";
import { Type, type Static, type TSchema } from "typebox";
import { Value } from "typebox/value";
import type { MinecraftActionType, MinecraftBackend } from "../backend/types.js";
import type { ActionResult, BuildBlock, MinecraftAction, PlanPart } from "../protocol/types.js";
import { materials, needsPlan, onlyWhereNothingIs, planBuild, planParts, planSpots } from "./build-plan.js";
import { AreaStore, describeAreas } from "./areas.js";
import { type CrossingStore, dimensionFacts } from "./dimensions.js";
import { describePolicy, InventoryPolicyStore } from "./inventory-policy.js";
import { describeReflexes, ReflexStore } from "./reflexes.js";
import type { NpcMemory } from "./memory.js";
import { type GoalCheck, type GoalFacts, type GoalSchematic, GoalStore, type SchematicProgress } from "./goals.js";
import type { MinecraftWiki } from "./wiki.js";
import path from "node:path";
import { SchematicLibrary, schematicLibraryFromEnv } from "./schematics.js";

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
  if (name === "status" || name === "observe" || name === "remember" || name === "goal" || name === "wiki") return null;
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
  /** The agent's goals (kept across restarts); adds minecraft_goal. */
  goals?: GoalStore | undefined;
  /** The crossings it has made between dimensions, told with its status. */
  crossings?: CrossingStore | undefined;
  /** What the agent has used so far (tool calls, tokens, cost), for what a job cost. */
  usage?: (() => Usage | undefined) | undefined;
  /** Tool names (with or without the minecraft_ prefix) to leave out, for comparisons such as map on and off. */
  disabled?: string[] | undefined;
  /**
   * Subscribes to "a message for the agent is waiting" (the inbox has steered one into the running turn); returns the
   * unsubscribe. Long plan work stops at a safe point for it, so a question waits seconds rather than a whole worker call.
   */
  onMessageWaiting?: ((listener: () => void) => () => void) | undefined;
  /** The Minecraft wiki (optional, off by default: PI_MINECRAFT_WIKI=1); adds minecraft_wiki. Scores with it are open-book. */
  wiki?: MinecraftWiki | undefined;
  /** Where schematic files are found (default: PI_MINECRAFT_SCHEMATICS_DIR, else .pi/agent/schematics under the working folder). */
  schematics?: SchematicLibrary | undefined;
}

/** Long plan work keeps going at least this long before it stops for a waiting message (it never stops for nothing). */
export const YIELD_AFTER_MS = 10_000;

export type Usage = { toolCalls: number; tokens: number; cost: number };

const point = (description: string) => Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description });

const ONLY_DESCRIPTION = "Only spots where the block there now is one of these (names, #tags, comma-separated), for example andesite or air,water; read when the plan is made.";
const KEEP_DESCRIPTION = "Leave these spots as they are: takes them out of what earlier boxes planned. Needs no block.";

/** A box of a build or plan, as minecraft_build and minecraft_job take it. */
const planBox = Type.Object({
  from: Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }),
  to: Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }),
  block: Type.Optional(Type.String({ description: "Block the spots should end as; air removes what is there." })),
  fill: Type.Optional(
    Type.Union([Type.Literal("solid"), Type.Literal("hollow"), Type.Literal("walls")], {
      description: "solid (default), hollow (outer shell with floor and roof) or walls (sides only).",
    }),
  ),
  only: Type.Optional(Type.String({ description: ONLY_DESCRIPTION })),
  keep: Type.Optional(Type.Boolean({ description: KEEP_DESCRIPTION })),
});

/** A single spot of a build or plan. */
const planSpot = Type.Object({
  x: Type.Number(),
  y: Type.Number(),
  z: Type.Number(),
  block: Type.Optional(Type.String({ description: "Block, or air to clear the spot." })),
  only: Type.Optional(Type.String({ description: ONLY_DESCRIPTION })),
  keep: Type.Optional(Type.Boolean({ description: KEEP_DESCRIPTION })),
});

const ROTATE_DESCRIPTION = "Turn it clockwise, seen from above, by 0, 90, 180 or 270 degrees.";
const MIRROR_DESCRIPTION = "none (default), or mirror it before turning: x swaps east and west, z swaps north and south.";
const AIR_DESCRIPTION = "clear (default): its air spots end as air, removing what stands there; leave: only its blocks are placed, what stands at its air spots stays.";

/** A schematic file set down in the world, as a part of a build or plan. */
const schematicPart = Type.Object(
  {
    file: Type.String({ description: "The schematic: a name minecraft_schematic lists, or a path." }),
    x: Type.Number({ description: "Its lowest west-north corner (the smallest x, y and z it covers)." }),
    y: Type.Number(),
    z: Type.Number(),
    rotate: Type.Optional(Type.Number({ description: ROTATE_DESCRIPTION })),
    mirror: Type.Optional(Type.Union([Type.Literal("none"), Type.Literal("x"), Type.Literal("z")], { description: MIRROR_DESCRIPTION })),
    air: Type.Optional(Type.Union([Type.Literal("clear"), Type.Literal("leave")], { description: AIR_DESCRIPTION })),
    only: Type.Optional(Type.String({ description: ONLY_DESCRIPTION })),
  },
  { description: "A schematic file as the plan, before any boxes and blocks (which then win per spot)." },
);

/** The difference in usage since a job began, rounded for reading. */
function usageSince(start: Usage | undefined, now: Usage | undefined): Record<string, number> | undefined {
  if (!start || !now) return undefined;
  return { toolCalls: now.toolCalls - start.toolCalls, tokens: now.tokens - start.tokens, cost: Math.round((now.cost - start.cost) * 1000) / 1000 };
}

/**
 * What the NPC's own notebook says about the spot an action was at, put beside what the action found there: its belief
 * next to the world, for it to judge (a note can be out of date).
 */
function withNotesAbout(backend: MinecraftBackend, memory: NpcMemory | undefined): MinecraftBackend {
  if (!memory) return backend;
  return new Proxy(backend, {
    get(target, property, receiver) {
      if (property === "act") {
        return async (action: MinecraftAction, signal?: AbortSignal) => {
          const result = await target.act(action, signal);
          const at = (action as { position?: { x: number; y: number; z: number } }).position;
          if (!at || !Number.isFinite(at.x)) return result;
          const notes = memory.near({ x: Math.floor(at.x), y: Math.floor(at.y), z: Math.floor(at.z) });
          if (notes.length === 0) return result;
          const about = notes.map((note) => `${note.key} (${note.updated.slice(0, 16).replace("T", " ")}): ${note.text}`).join("; ");
          return { ...result, message: `${result.message ?? (result.ok ? "done" : "failed")}\n[your notebook about this spot: ${about}]` };
        };
      }
      const value = Reflect.get(target, property, receiver);
      return typeof value === "function" ? value.bind(target) : value;
    },
  });
}

export function createMinecraftTools(rawBackend: MinecraftBackend, options: MinecraftToolOptions = {}): ToolDefinition[] {
  const backend = withNotesAbout(rawBackend, options.memory);
  const schematics = options.schematics ?? schematicLibraryFromEnv(process.env, path.join(process.cwd(), ".pi", "agent"));
  /** A schematic part as the mod takes it: the file resolved to its absolute path. */
  const schematicPlanPart = (part: { file: string; x: number; y: number; z: number; rotate?: number | undefined; mirror?: "none" | "x" | "z" | undefined; air?: "clear" | "leave" | undefined; only?: string | undefined }): PlanPart => {
    if (![part.x, part.y, part.z].every(Number.isFinite)) throw new Error("A schematic needs its corner: numbers x, y and z.");
    const rotate = part.rotate === undefined ? 0 : ((Math.round(part.rotate) % 360) + 360) % 360;
    if (rotate % 90 !== 0) throw new Error("rotate is 0, 90, 180 or 270.");
    const only = part.only?.split(",").map((name) => name.trim()).filter(Boolean).join(",");
    return {
      schematic: schematics.resolve(part.file),
      x: Math.floor(part.x),
      y: Math.floor(part.y),
      z: Math.floor(part.z),
      ...(rotate ? { rotate } : {}),
      ...(part.mirror && part.mirror !== "none" ? { mirror: part.mirror } : {}),
      ...(part.air ? { air: part.air } : {}),
      ...(only ? { only } : {}),
    };
  };
  const inventoryRules = options.inventory ?? new InventoryPolicyStore();
  const areaStore = options.areas ?? new AreaStore();
  const reflexStore = options.reflexes ?? new ReflexStore();
  let job: { name: string; usage: Usage | undefined } | undefined;
  /**
   * Runs long plan work so that it stops at a safe point (the body's current block, then a cancel) once a message for
   * the agent is waiting and the work has run YIELD_AFTER_MS: the plan is measured from the world, so the next call
   * carries on where this one stopped.
   */
  async function yieldingAct(action: MinecraftAction, signal: AbortSignal | undefined, mayYield: boolean): Promise<{ result: ActionResult; yielded: boolean }> {
    if (!mayYield || !options.onMessageWaiting) return { result: await backend.act(action, signal), yielded: false };
    const controller = new AbortController();
    const started = Date.now();
    let yielded = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const onOuter = () => controller.abort();
    if (signal?.aborted) controller.abort();
    signal?.addEventListener("abort", onOuter, { once: true });
    const unsubscribe = options.onMessageWaiting(() => {
      if (controller.signal.aborted || timer) return;
      timer = setTimeout(() => {
        yielded = true;
        controller.abort();
      }, Math.max(0, YIELD_AFTER_MS - (Date.now() - started)));
    });
    try {
      const result = await backend.act(action, controller.signal);
      return { result, yielded: yielded && !signal?.aborted };
    } finally {
      unsubscribe();
      if (timer) clearTimeout(timer);
      signal?.removeEventListener("abort", onOuter);
    }
  }

  /** What a call that stopped for a waiting message says: why, the plan's progress where the body reports it, and how to go on. */
  function yieldResult(carryOn: string) {
    const changes = backend.status().changes as { job?: string; progress?: { done?: number; total?: number; left?: number } } | undefined;
    const progress = changes?.progress && typeof changes.progress.done === "number" && typeof changes.progress.total === "number"
      ? ` Job ${changes.job ?? ""}: ${changes.progress.done} of ${changes.progress.total} spots as planned${typeof changes.progress.left === "number" ? `, ${changes.progress.left} left` : ""}.`
      : "";
    return textResult(`Stopped at a safe point because a message for you is waiting (you read it next).${progress} ${carryOn}.`, { stopped: "message waiting", progress: changes?.progress ?? null });
  }

  /**
   * Waits until it is light outside, polling the body's status: ends early (and says why) on a waiting message, the
   * combat reflex taking over, getting hurt, or the limit. One action instead of many short waits through a night
   * (nether-from-scratch: 20-25 thirty-second waits per run, a model step each).
   */
  async function waitUntilLight(maxMs: number, signal: AbortSignal | undefined) {
    const started = Date.now();
    const limit = Math.max(1_000, Math.min(maxMs, 1_800_000));
    let message = false;
    const unsubscribe = options.onMessageWaiting?.(() => (message = true)) ?? (() => {});
    const healthAtStart = backend.status().health;
    const ended = (why: string) => {
      const status = backend.status();
      const time = status.time ? ` (time ${status.time.day} of 24000, ${status.time.dark ? "dark" : "light"})` : "";
      return textResult(`Waited ${Math.round((Date.now() - started) / 1000)} s: ${why}${time}.`, { waitedMs: Date.now() - started, ended: why, time: status.time ?? null });
    };
    try {
      for (;;) {
        const status = backend.status();
        if (status.time && !status.time.dark) return ended("it is light");
        if (!status.time) return ended(status.dimension ? `there is no day or night here (${status.dimension}), so it does not get light` : "the time of day is not known (not in a world)");
        if (message) return ended("a message for you is waiting");
        if (status.guardian && status.guardian.state !== "idle") return ended("your combat reflex took over");
        if (healthAtStart !== undefined && status.health !== undefined && status.health < healthAtStart) return ended(`you were hurt (health ${Math.round(status.health)}/20)`);
        if (Date.now() - started >= limit) return ended("the longest wait asked for passed");
        if (signal?.aborted) return ended("cancelled");
        await new Promise<void>((resolve) => {
          const timer = setTimeout(resolve, 1_000);
          signal?.addEventListener("abort", () => (clearTimeout(timer), resolve()), { once: true });
        });
      }
    } finally {
      unsubscribe();
    }
  }

  const tools: ToolDefinition[] = [
    defineTool({
      name: "minecraft_status",
      label: "Minecraft Status",
      description: "Get the current Minecraft NPC connection and player status.",
      promptSnippet: "minecraft_status: inspect whether the Minecraft NPC is connected and spawned.",
      parameters: Type.Object({}),
      async execute() {
        const status = backend.status();
        const facts = [dimensionFacts(status.dimension), options.crossings?.describe()].filter((line): line is string => Boolean(line));
        return textResult([JSON.stringify(status), ...facts].join("\n"), status);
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
        const sent = actionResult(result, "Message sent");
        // Dobby asked an empty server for a snow block and stood waiting for it (2026-12-22): "said" alone reads as heard
        const seen = await backend.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 16 }).catch(() => undefined);
        const alone = seen?.status.connected && seen.players.every((player) => player.username === seen.status.username);
        if (alone) sent.content.push({ type: "text", text: "No other players are online: nobody in the game sees this message." });
        return sent;
      },
    }),
    defineTool({
      name: "minecraft_wait",
      label: "Minecraft Wait",
      description:
        "Wait for a number of milliseconds or Minecraft ticks (20 ticks a second of real time), or with until: \"light\" until it is light outside (at most maxMs, default 15 minutes). A cancel, such as a player interrupting, ends it early; a wait until light also ends when a message for you is waiting, when your combat reflex takes over or when you are hurt, and says which.",
      parameters: Type.Object({
        ms: Type.Optional(Type.Number({ description: "Milliseconds to wait." })),
        ticks: Type.Optional(Type.Number({ description: "Minecraft ticks to wait. 20 ticks is about one second." })),
        until: Type.Optional(
          Type.Union([Type.Literal("time"), Type.Literal("light")], {
            description:
              "time (default): wait the ms or ticks given. light: wait until it is light outside (the overworld's day, or a storm passing); where there is no day or night, or it is light already, ms or ticks given are waited instead (without them it ends at once).",
          }),
        ),
        maxMs: Type.Optional(Type.Number({ description: "With until: the longest to wait. Default 900000 (15 minutes)." })),
      }),
      async execute(_toolCallId, params, signal) {
        const length = (params.ms ?? 0) > 0 || (params.ticks ?? 0) > 0;
        const status = backend.status();
        const noDay = !status.time && Boolean(status.dimension);
        if (params.until === "light" && length && (noDay || (status.time && !status.time.dark))) {
          // a wait for light would end at once (no day or night here, the Nether or the End; or it is light already), so
          // the length given is waited (dig-room 2026-11-15: 4 waits of 0 s by day while waiting for an answer)
          const result = await backend.act({ type: "wait", ms: params.ms, ticks: params.ticks }, signal);
          const given = (params.ms ?? 0) > 0 ? `${params.ms} ms` : `${params.ticks} ticks`;
          const note = noDay
            ? `there is no day or night here (${status.dimension}), so it waited the ${given} given instead of until light`
            : `it was light already, so it waited the ${given} given`;
          return actionResult({ ...result, message: result.message ? `${result.message}; ${note}` : note }, note);
        }
        if (params.until === "light") return await waitUntilLight(params.maxMs ?? 900_000, signal);
        const result = await backend.act({ type: "wait", ms: params.ms, ticks: params.ticks }, signal);
        return actionResult(result, "Wait completed");
      },
    }),
    defineTool({
      name: "minecraft_inventory",
      label: "Minecraft Inventory",
      description: "List the NPC's inventory: item names, display names, counts and slots, and for tools, weapons and armor the uses left before they break (usesLeft) and when new (usesNew).",
      promptSnippet: "minecraft_inventory: list exactly what items you carry.",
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
      promptSnippet: "minecraft_look_at: turn to face a player, entity, block or position.",
      parameters: Type.Object({
        x: Type.Optional(Type.Number({ description: "Target x coordinate." })),
        y: Type.Optional(Type.Number({ description: "Target y coordinate." })),
        z: Type.Optional(Type.Number({ description: "Target z coordinate." })),
        targetType: Type.Optional(Type.String({ description: "position (x/y/z exactly), block (the center of the block at x/y/z), player (username) or entity (entityId). Default: whichever is given." })),
        username: Type.Optional(Type.String({ description: "Visible player username to look at." })),
        entityId: Type.Optional(Type.Number({ description: "Visible entity id to look at." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        // one target: the kind named, else the first given (blank names, id 0 and 0,0,0 count as not given)
        const coordinates = spot(params);
        const username = given(params.username);
        const entityId = params.entityId !== undefined && params.entityId > 0 ? params.entityId : undefined;
        const kind = (params.targetType ?? "").toLowerCase();
        const pick =
          kind === "player" || kind === "username" ? "player"
          : kind === "entity" ? "entity"
          : (kind === "block" || kind === "position") && coordinates ? kind
          : coordinates ? "position"
          : username ? "player"
          : entityId !== undefined ? "entity"
          : "none";
        const action: MinecraftAction = { type: "look_at" };
        if (pick === "player") action.username = username;
        else if (pick === "entity") action.entityId = entityId;
        else if (pick === "block") action.block = coordinates;
        else if (pick === "position") action.position = coordinates;
        const result = await backend.act(action, signal);
        return actionResult(result, "Looked at target");
      },
    }),
    defineTool({
      name: "minecraft_move_to",
      label: "Minecraft Move To",
      description:
        "By default, walk to a block position with pathfinding: around obstacles and hazards, pushing through leaves but breaking and placing nothing else; with no walkable path it goes as near as walking gets and fails, saying what is in the way and what keeps a body from standing in an exact goal spot. With dig: true it may also break what is in the way and climb up or step down on carried blocks (listed as your leftovers); never inside your protected areas. With stepIn: true it walks beside the block and takes the last step into the block itself even where that is no ground to stand on (off an edge into a hole or water, into a block the body passes through), refused for open air over lava or over a fall of more than 3 blocks; the result says where the body ended up and in which dimension. A goal under water is swum to: in at the nearest open water, or with dig: true through a block of ice (or other lid) over it; the result says how deep it is and the air left (15 s, then drowning hurts). Started under water, it swims up first. Animals on your lead come along at their pace: it waits for them, turns back for one that does not follow, holds a door or gate it opens until they are through and shuts it behind them, and ties again a lead that comes off near you (a lead carried or the dropped one); the result says where each animal is and what holds its lead (you, a fence or nothing).",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        range: Type.Optional(Type.Number({ description: "Stop within this many blocks of the target. Default 1." })),
        dig: Type.Optional(Type.Boolean({ description: "Dig through what is in the way if there is no walkable path. Default false." })),
        stepIn: Type.Optional(Type.Boolean({ description: "Step into the target block itself at the end, even if it is no ground to stand on. Default false." })),
        direct: Type.Optional(Type.Boolean({ description: "Walk to the center of the current cell or one cardinal neighbor, up or down at most one block, with full, flat footing. No pathfinding or swimming. Ignores range; incompatible with dig: true or stepIn: true. Default false." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "move_to", position: { x: params.x, y: params.y, z: params.z }, range: params.range, timeoutMs: params.timeoutMs, dig: params.dig, stepIn: params.stepIn, direct: params.direct },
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
        "Find nearby loaded blocks by Minecraft registry name (oak_log, crafting_table), block tag (#logs, #ores, #beds, #flowers, #saplings) or a comma list (iron_ore, deepslate_iron_ore). Each block says how it lies: exposed sky (a side open to daylight: a cliff, a slope, the surface), cave (open to a dark cave) or buried (getting it means digging down to it); a fluid says whether it is a source (what a bucket fills from) and open to the sky. When none is in range, it says where you last saw one (logs, ores, snow, sand and the like), when, and in which biome.",
      parameters: Type.Object({
        block: Type.String({ description: "Block name, #tag or comma list, for example oak_log, #logs or coal_ore, deepslate_coal_ore." }),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32; above 128 (up to 512) it searches all the loaded land, as far as you can see." })),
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
      description: "Break one block at the given coordinates. By default, walk (not dig) to where it can be seen and reached, then pick up what it dropped (pickup: false leaves it). A block that cannot be seen from anywhere walkable fails, naming what is in the way. It breaks the block whatever you hold: the result says when nothing dropped (no tool that gets the drops), a crop was not yet ripe, or the block was back right after it broke (and what stood there).",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 45000." })),
        pickup: Type.Optional(Type.Boolean({ description: "Pick up the dropped item afterwards. Default true." })),
        direct: Type.Optional(Type.Boolean({ description: "Break a visible block in reach without walking to it or its drops. Ignores pickup; nearby drops can still be picked up automatically. Default false." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "dig_block", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs, pickup: params.pickup, direct: params.direct },
          signal,
        );
        return actionResult(result, "Block dug");
      },
    }),
    defineTool({
      name: "minecraft_collect_block",
      label: "Minecraft Collect Block",
      description:
        "Gather blocks by registry name, tag (#logs, #ores, #iron_ores) or comma list until count of their drops are carried: walking to each, breaking its way through other blocks to buried ones (never climbing or bridging, never inside your protected areas, only inside the mine area given with area), breaking it and picking up everything it dropped (digging a way to a drop that fell where no walkable path goes). positions gives exactly which blocks, in your order (one on solid ground beside one over a drop is broken before that one, so its drops cannot fall out over the edge); without them it takes the nearest, those open to the air before buried ones. With until (an item or #tag) it counts that item instead and breaks the blocks until count of it are gained: for a drop only some blocks give, such as seeds from grass, saplings from leaves or string from cobwebs; it puts no blocks back. The result lists what else it broke on the way and what it gave up on and why. Crops (wheat, carrots, potatoes, beetroots, nether_wart) are taken only when ripe; logs a whole tree at a time (climbing tall ones on carried blocks or the logs), so the result can be more than count. What happens after (replanting, a new tool when one wears out, carrying on after a fight) follows your habits (minecraft_reflexes).",
      parameters: Type.Object({
        block: Type.String({ description: "Block name, #tag or comma list, for example oak_log, #logs or #iron_ores." }),
        count: Type.Optional(Type.Number({ description: "Number of blocks to dig (with until: how many of that item to gain). Default 1." })),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        area: Type.Optional(Type.String({ description: "Name of one of your mine areas to mine in (and nowhere else)." })),
        positions: Type.Optional(
          Type.Array(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }), {
            description: "Exactly these blocks, in this order (one on solid ground beside one over a drop goes first; up to 64); count defaults to how many.",
          }),
        ),
        until: Type.Optional(Type.String({ description: "Item name or #tag to count instead of the blocks' usual drops." })),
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
            until: given(params.until),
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
        "What is around you, as facts: blocks other than terrain and wild plants (whether people put them there or the world generated them with a ruin, village or mineshaft) grouped into structures, each with its corners, distance, main materials, the kinds of block it contains (doors, beds, storage, workstations, crops, lights, fences...), whether sky light reaches above it, and which of your areas covers it; scattered single such blocks; villagers, golems and animals with a name, owner or lead; players; natural resources (ores, stone, logs) with how they lie (open to the sky, to a cave, or buried); the biomes as far as you see (the nearest part of each, and those seen further off before); and dark floor (block light 0 with room to stand, where monsters spawn): on each structure, under cover and open above, with where those spots are, and the open floor lit to only 1 to 8, where a pillager patrol can still appear; and where daylight hardly reaches too (caves, tunnels, closed rooms: monsters spawn there by day) in groups, with how much of it is where you dug.",
      promptSnippet: "minecraft_survey: list the non-terrain blocks (as structures), people, owned animals, natural resources and biomes around you.",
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
        "See or change named areas, remembered across restarts. protect: your body never breaks anything there while walking, digging a way, mining or felling (dig_block, place_block and build still do what you ask). mine: collect_block with area mines only inside it, and onlyMineInMineAreas keeps all collect_block mining inside mine areas. place: a name for a spot or an area (the potato farm, the dig site), with nothing different there for your body. An area is two corners (from, to), a center and radius, or (a place) just a center, with a note. Each lies in one dimension (the one you are in, unless you name another); only those of the dimension you are in apply and are outlined on minecraft_map. With no parameters it lists them.",
      promptSnippet: "minecraft_areas: see or set protect and mine areas that your body's digging respects, and named places (remembered).",
      parameters: Type.Object({
        set: Type.Optional(
          Type.Array(
            Type.Object({
              name: Type.String({ description: "Short name, for example steve_house, village, east_quarry, potato_farm." }),
              kind: Type.Union([Type.Literal("protect"), Type.Literal("mine"), Type.Literal("place")]),
              from: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "One corner." })),
              to: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "The opposite corner." })),
              center: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "Center, with radius." })),
              radius: Type.Optional(Type.Number({ description: "Blocks around the center." })),
              height: Type.Optional(Type.Number({ description: "Blocks above and below the center (default: radius)." })),
              note: Type.Optional(Type.String({ description: "Why, or who asked." })),
              dimension: Type.Optional(Type.String({ description: "Dimension it lies in, for example overworld or the_nether (default: the one you are in)." })),
            }),
            { description: "Areas to add (or replace, same name in the same dimension)." },
          ),
        ),
        remove: Type.Optional(Type.Array(Type.String(), { description: "Names of areas to remove (in the dimension you are in, if one there has the name)." })),
        onlyMineInMineAreas: Type.Optional(Type.Boolean({ description: "Keep all mining to mine areas." })),
      }),
      async execute(_toolCallId, params, signal) {
        const changing = params.set !== undefined || params.remove !== undefined || params.onlyMineInMineAreas !== undefined;
        const here = () => backend.status().dimension;
        if (!changing) return textResult(describeAreas(areaStore.get(), here()), areaStore.get());
        const result = await areaStore.change(backend, { set: params.set, remove: params.remove, onlyMineInMineAreas: params.onlyMineInMineAreas }, signal);
        if (!result.ok) throw new Error(result.message ?? "the areas were not accepted");
        return textResult(`Areas updated (remembered).\n${describeAreas(areaStore.get(), here())}`, areaStore.get());
      },
    }),
    defineTool({
      name: "minecraft_find_container",
      label: "Minecraft Find Container",
      description: "Find nearby loaded storage containers such as chests, barrels, shulker boxes, dispensers, droppers, and hoppers.",
      promptSnippet: "minecraft_find_container: find nearby storage containers.",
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
      description: "Open a storage container at coordinates, list its contents, and close it. A furnace, smoker or blast furnace lists its input, fuel and output.",
      promptSnippet: "minecraft_container_contents: inspect a chest/barrel/shulker/dispenser/dropper/hopper or a furnace by coordinates.",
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
      description: "Deposit items into a storage container at coordinates: one item, or many in one opening (item: \"dirt, andesite, cobblestone\" or \"@all\" with keep: [\"@tools\", \"@food\"]). Says what went in and what had no room.",
      promptSnippet: "minecraft_deposit_item: put a named item/count into a nearby chest or storage container.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.String({
          description: "An item name, or several at once in one trip: a comma list (dirt, andesite, cobblestone), #tags (#logs) or @tools/@armor/@food/@blocks/@all.",
        }),
        count: Type.Optional(Type.Number({ description: "Number of items to deposit (one item only). Defaults to all matching items." })),
        keep: Type.Optional(Type.Array(Type.String(), { description: "What of those stays where it is, for example @tools, @food, torch." })),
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
            keep: params.keep,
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
      description: "Withdraw items from a storage container at coordinates into the inventory: one item, or several in one opening (a comma list, #tags or @classes, with keep for what stays).",
      promptSnippet: "minecraft_withdraw_item: take a named item/count from a chest or storage container.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.String({
          description: "An item name, or several at once in one trip: a comma list (dirt, andesite, cobblestone), #tags (#logs) or @tools/@armor/@food/@blocks/@all.",
        }),
        count: Type.Optional(Type.Number({ description: "Number of items to withdraw (one item only). Defaults to all matching items." })),
        keep: Type.Optional(Type.Array(Type.String(), { description: "What of those stays where it is, for example @tools, @food, torch." })),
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
            keep: params.keep,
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
      description:
        "Equip an inventory item by name to hand, off-hand, head, torso, legs, or feet. Whenever the body breaks a block it already holds the best carried tool for it.",
      promptSnippet: "minecraft_equip_item: hold or wear a named item.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        destination: Type.Optional(
          Type.Union([Type.Literal("hand"), Type.Literal("off-hand"), Type.Literal("head"), Type.Literal("torso"), Type.Literal("legs"), Type.Literal("feet")], {
            description: "Where it goes: hand, off-hand, head, torso, legs or feet. Default hand.",
          }),
        ),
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
      description:
        "Place the held block, or a named inventory block, at target coordinates using normal player placement (standing in the target spot, the NPC first steps to a safe spot beside it).",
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
        "Right-click/use a loaded block at coordinates, such as a button, lever, door, bed, or crafting table; with item, hold that item while doing it: a bucket on water or lava (fill: it stands where a point of the source's surface is in reach and sight from the eyes, the shore of a pool for a source in its middle; with no such spot it says how far the surface is from the nearest spot to stand on) or on a block (empty it there, into the cell beside the clicked side: it stands where its aim meets that side, outside the liquid's spread when there is such a spot in reach, never with lava in or beside its own cells, and says where the liquid went; with no such spot it does not pour and says where the liquid would have gone), flint_and_steel on a block (lights a fire on it), bone_meal on a crop or sapling, a hoe on dirt or grass (farmland), seeds/wheat_seeds/carrot/potato on farmland (plant). With to, it does the same to every block of the box from x/y/z to to (up to 64; a field: till it, then plant it), skipping blocks where nothing happens. When the block changes, the result gives its full state afterwards (open, powered, lit, holding an item...); without direct, when the click does nothing with the block, the item is used as in the air, and what that sent flying is reported as minecraft_use_item does.",
      promptSnippet: "minecraft_activate_block: right-click a block, optionally holding an item (bucket, hoe, seeds, bone meal, flint and steel).",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.Optional(Type.String({ description: "Item to hold while right-clicking, for example bucket, water_bucket, wooden_hoe, wheat_seeds, bone_meal." })),
        face: Type.Optional(
          Type.Union([Type.Literal("up"), Type.Literal("down"), Type.Literal("north"), Type.Literal("south"), Type.Literal("east"), Type.Literal("west")], {
            description: "Side of the block to click. Default: the side facing the NPC (up for farmland and crops, and for emptying a bucket on a block with nothing above it).",
          }),
        ),
        to: Type.Optional(Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { description: "Other corner of a box of blocks to do the same to. With direct, must be the same cell." })),
        direct: Type.Optional(Type.Boolean({ description: "Click one visible block face in reach without walking or using the item in the air. No filling or pouring buckets, even if already held. Default false." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const to = params.to;
        if (to && (["x", "y", "z"] as const).some((axis) => Math.floor(params[axis]) !== Math.floor(to[axis]))) {
          if (params.direct === true) throw new Error("Direct activation can only target one block; to must be in the same cell.");
          return activateArea(backend, params, to, signal);
        }
        const result = await backend.act(
          { type: "activate_block", position: { x: params.x, y: params.y, z: params.z }, item: given(params.item), face: given(params.face), timeoutMs: params.timeoutMs, direct: params.direct },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_use_item",
      label: "Minecraft Use Item",
      description:
        "Use (right-click) the held item or a named one, as a player would in the air: throw an egg, snowball or ender pearl, drink a potion or milk, eat, blow a horn, place a boat. Aim at coordinates (lookAt), a block, an entity, or straight ahead; holdTicks keeps it held (draw a bow, raise a shield). For an item used on a block use minecraft_activate_block (an axe, hoe or shovel aimed at a block it changes is used on it, as the use key does); on a mob, minecraft_interact_entity. Reports what the inventory gained and used, and follows whatever the use sent flying until it lands or leaves sight: which way it went (bearing in degrees clockwise from north, and compass), how far and how high, where it came down, stopped or was last seen, what it hit, and any item lying where it ended.",
      promptSnippet: "minecraft_use_item: right-click with an item in the air (throw, drink, bow); says where a thrown thing went and came down.",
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
        "Trade with a villager or wandering trader (entity id from minecraft_observe): walks over, opens its trades and makes one by offer index or by the item wanted (want, when given, picks the offer), times times while the payment lasts. With neither offer nor want it only lists the offers (what each costs and gives).",
      promptSnippet: "minecraft_trade: list a villager's offers or trade with it.",
      parameters: Type.Object({
        entityId: Type.Number({ description: "Villager or wandering trader entity id." }),
        offer: Type.Optional(Type.Number({ description: "Offer index from the list (0 = first); a negative one is none." })),
        want: Type.Optional(Type.String({ description: "Item wanted, for example bread or emerald; picks the first offer that gives it." })),
        times: Type.Optional(Type.Number({ description: "How many times to make the trade. Default 1." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        // models fill every field: an offer beside a wanted item, or below 0, is filler (village-bread 2026-11-16: offer 0
        // with want bread traded offer 0, wheat for an emerald; offer -1 was refused as a bad request)
        const want = given(params.want);
        const offer = want === undefined && params.offer !== undefined && params.offer >= 0 ? params.offer : undefined;
        const result = await backend.act({ type: "trade", entityId: params.entityId, offer, want, times: params.times, timeoutMs: params.timeoutMs }, signal);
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
        "Build, or dig out, to a plan in one action. A plan is boxes (two corners; fill solid, hollow or walls) and single blocks, applied in order, a later one winning per spot: block is what a spot should end as (air: removed; a single air block cuts a door or window). only limits a box or block to the spots holding one of the named blocks right now (names, #tags, comma list); keep leaves its spots as they are. Examples: a trench is an air box; a keep box inside it leaves that part standing; a stone box with only air,water fills just the gaps; every gravel in a box is an air box with only gravel. " +
        "Up to 512 blocks without only or keep: checks the materials first, clears what is in the way, places bottom-up from the inventory, scaffolds and pillars for high or floating blocks and takes the scaffolding down again; it works from outside the structure and never leaves itself shut in. On its walks it never breaks leaves, logs or ores the plan does not name. Its answer says what it placed, what it skipped (where and why) and what it broke outside the plan. " +
        "With only or keep, more blocks, a limit, or job: true (works toward the open minecraft_job's plan; no boxes needed), it changes at most limit spots a call (default 64): removals first (also a block where the plan wants another), the top layer down and the nearest first, digging its way to buried spots, reaching one out of walking reach from any other spot it can stand on or from a pillar beside it that it takes down again (from up there it goes on to the others it can see within reach, stepping onto what is walkable at that height), and picking up what they drop all together afterwards (on the way it never breaks into protected areas or kept spots; it stops when the inventory is full), then placements bottom up. Its answer says how far the plan is: spots as planned of all, what is left per layer, spots it gave up on and why, planned spots holding water or lava, planned spots inside your protected areas that hold a block it would have to break (per area; left as they are; empty spots there it fills, as place_block does), and what it broke outside the plan. " +
        "A block can carry its state in Minecraft syntax, placed the right way round: oak_stairs[facing=north,half=bottom], oak_log[axis=x], oak_slab[type=top], oak_door[facing=south] (one entry for a door, at its lower half), red_bed[facing=east] (at its foot), furnace[facing=west], glass_pane, torch. onlyEmpty places only where nothing is (air, water, plants) and never breaks anything (filling, adding to what stands). followGround makes heights relative to the ground: the lowest y of the plan goes right on top of the ground in each column. preview reports what it would place, what it would break, what it needs and lacks, doing nothing. " +
        "schematic sets down a schematic file (minecraft_schematic lists them and says what one needs) as the plan, worked as a plan with a limit; boxes and blocks given with it apply after it (the answer then also says how far the whole schematic is).",
      promptSnippet: "minecraft_build: build or dig out to a plan of boxes and single blocks in one action, or work toward the open job's plan.",
      parameters: Type.Object({
        boxes: Type.Optional(Type.Array(planBox)),
        blocks: Type.Optional(Type.Array(planSpot)),
        schematic: Type.Optional(schematicPart),
        job: Type.Optional(Type.Boolean({ description: "Work toward the open job's plan (minecraft_job begin with plan); give no boxes or blocks." })),
        limit: Type.Optional(Type.Number({ description: "Working to a plan: stop after this many spots were changed. Default 64, at most 512." })),
        onlyEmpty: Type.Optional(Type.Boolean({ description: "Place only where nothing is; never break anything." })),
        followGround: Type.Optional(Type.Boolean({ description: "Heights relative to the ground under each column (fences and walls on slopes)." })),
        preview: Type.Optional(Type.Boolean({ description: "Only report what it would place, break and need." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default: 2 s a block plus 30 s (6 s a spot of the limit working to a plan; up to 300000)." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const boxes = params.boxes ?? [];
        const blocks = params.blocks ?? [];
        // models fill every field: a schematic without a file is none
        const schematic = params.schematic?.file ? params.schematic : undefined;
        if (schematic) {
          if (params.job) throw new Error("job: true works toward the open job's plan: leave out schematic, or leave out job.");
          if (params.onlyEmpty || params.followGround) {
            throw new Error("onlyEmpty and followGround work on a plain build; with a schematic, only: \"air,water\" places only where nothing is.");
          }
          const parts = [schematicPlanPart(schematic), ...(boxes.length + blocks.length ? planParts(boxes, blocks) : [])];
          const { result, yielded } = await yieldingAct({ type: "build", parts, limit: params.limit, timeoutMs: params.timeoutMs, preview: params.preview }, signal, !params.preview);
          if (yielded) return yieldResult("the same plan carries on from here (spots already as planned are skipped)");
          // with only, boxes or blocks the call's plan is not the whole schematic: say how far that is too (history,
          // Dobby 11-15..17: small scoped builds ran blind on the castle's overall progress)
          if (schematic.only || boxes.length + blocks.length) {
            const whole = await backend.act({ type: "build", parts: [schematicPlanPart({ ...schematic, only: undefined })], preview: true }, signal).catch(() => undefined);
            const progress = whole && isObject(whole.data) && isObject(whole.data.progress) ? whole.data.progress : undefined;
            if (progress && typeof progress.done === "number" && typeof progress.total === "number") {
              const left = typeof progress.left === "number" ? progress.left : progress.total - progress.done;
              const lowest = typeof progress.leftLowestY === "number" ? `, lowest layer left y${progress.leftLowestY}` : "";
              result.message = `${result.message ?? (result.ok ? "Built" : "failed")}\nwhole schematic: ${progress.done} of ${progress.total} as planned${left > 0 ? ` (${left} left${lowest})` : ""}`;
            }
          }
          return actionResult(result, "Built");
        }
        if (params.job) {
          if (boxes.length || blocks.length) throw new Error("job: true works toward the open job's plan: leave out boxes and blocks, or leave out job.");
          const { result, yielded } = await yieldingAct({ type: "build", job: true, limit: params.limit, timeoutMs: params.timeoutMs, preview: params.preview }, signal, !params.preview);
          return yielded ? yieldResult("minecraft_build with job: true carries on from here") : actionResult(result, "Built");
        }
        const parts = planParts(boxes, blocks);
        const worker = needsPlan(boxes, blocks);
        // models fill every field: a limit of 0, or one the whole plan fits in, limits nothing
        const limited = params.limit !== undefined && params.limit > 0 && params.limit < planSpots(boxes, blocks);
        const plainOnly = (params.onlyEmpty || params.followGround) && !worker && !limited;
        if (!plainOnly && (params.limit !== undefined || worker)) {
          // only: air or water on every part already places only where nothing is, breaking nothing
          const onlyEmpty = params.onlyEmpty && !onlyWhereNothingIs(boxes, blocks);
          if (onlyEmpty || params.followGround) {
            throw new Error("onlyEmpty and followGround work on a plain build (up to 512 blocks, no only or keep, no limit below the plan's size); only: \"air,water\" places only where nothing is.");
          }
          const { result, yielded } = await yieldingAct({ type: "build", parts, limit: params.limit, timeoutMs: params.timeoutMs, preview: params.preview }, signal, !params.preview);
          return yielded ? yieldResult("the same plan carries on from here (spots already as planned are skipped)") : actionResult(result, "Built");
        }
        const plan = planBuild(boxes, blocks as BuildBlock[]);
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
      description:
        "Craft an item by registry/display name using available inventory and, if useful, a nearby crafting table (with none near, one carried is put down next to the NPC and taken back afterwards).",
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
        "Attack a visible mob by entity id (from minecraft_observe) with full-strength hits, holding the best weapon carried, until it dies. Walks to it first; one a hit cannot get at (flying, or no way to within reach) is shot with a bow or crossbow and arrows if carried, else the attack fails saying so. Players cannot be attacked.",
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
      promptSnippet: "minecraft_tidy_inventory: throw away what your inventory rules let go, or put things away in a chest, by those rules.",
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
        "Walk to a spot (or stay where you are) and pick up the items lying on the ground within radius blocks of it: everything, or only the named items (names, #tags, @tools/@armor/@food/@blocks). For example your things where you died (minecraft_status lastDeath has the spot), or something a player dropped for you. Items you just threw away are left lying. Walking only unless dig: true (as for minecraft_move_to): walking steps down into holes and jumps up single steps; dig: true also breaks a way where no walkable path goes (a ledge, a deep hole, leaves an item is caught on). The result counts what was picked up and, for what is left, how many, where and why (on leaves, in lava, too far down, not got to yet when a fight or the time limit stopped it).",
      promptSnippet: "minecraft_pick_up_items: go to a spot and pick up the items lying there.",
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
        "Name a piece of work and, optionally, the box it is meant to change and its plan. Everything you change meanwhile is noted with the job. review (or finish, which ends it) reports what changed inside and outside the box, blocks you put down only for yourself and left, farmland trampled, logs left hanging, items lying around, an unfinished build, and what the job used. Beginning a new job finishes the last one. " +
        "plan (boxes and blocks as minecraft_build takes them, with only and keep, and a schematic file) is what the job should end as: fixed when the job begins (only is read then), kept with the job across restarts, its box by default. Its progress is measured from the world: begin, review, finish and minecraft_status (changes.progress) say how many spots are as planned, how many are left and the lowest layer left. minecraft_build with job: true works toward it.",
      promptSnippet: "minecraft_job: begin a named job (with its area and plan), then review or finish it to see what it changed, left behind and has left to do.",
      parameters: Type.Object({
        mode: Type.Union([Type.Literal("begin"), Type.Literal("review"), Type.Literal("finish")]),
        name: Type.Optional(Type.String({ description: "Short name, for begin: farm_expansion, east_fence." })),
        from: Type.Optional(point("One corner of where the job is meant to change things.")),
        to: Type.Optional(point("The opposite corner.")),
        plan: Type.Optional(
          Type.Object(
            { boxes: Type.Optional(Type.Array(planBox)), blocks: Type.Optional(Type.Array(planSpot)), schematic: Type.Optional(schematicPart) },
            { description: "For begin: what the job should end as, as a schematic, boxes and blocks (later ones win per spot)." },
          ),
        ),
      }),
      async execute(_toolCallId, params, signal) {
        // an empty plan (boxes and blocks both empty, an optional field filled in) is no plan
        const planSchematic = params.plan?.schematic?.file ? params.plan.schematic : undefined;
        const given = params.plan && ((params.plan.boxes?.length ?? 0) + (params.plan.blocks?.length ?? 0) > 0 || planSchematic) ? params.plan : undefined;
        if (given && params.mode !== "begin") throw new Error("A plan is given when the job begins.");
        const shapes = given && (given.boxes?.length ?? 0) + (given.blocks?.length ?? 0) > 0 ? planParts(given.boxes ?? [], given.blocks ?? []) : [];
        const plan = given ? [...(planSchematic ? [schematicPlanPart(planSchematic)] : []), ...shapes] : undefined;
        const result = await backend.act({ type: "job", mode: params.mode, name: params.name, from: spot(params.from), to: spot(params.to), plan }, signal);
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
        "What you have changed in the world that is still different: every spot you dug, placed or replaced (by your own actions, pathfinding, felling, fights), what was there and what is there now, grouped into places. In a box, within a radius, or of one job; with nothing given, everywhere.",
      promptSnippet: "minecraft_changes: list the blocks you changed that are still different (dug, placed, replaced).",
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
      promptSnippet: "minecraft_undo: put back what you changed, in a box, radius or job.",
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
        "A picture of the land around you from above, like a map item: north up, each block its map colour, shaded by slope, with a coordinate grid (lines every 8 blocks, labelled every 16), your areas outlined (protect blue, mine yellow, places green), spots you changed (dug orange, placed cyan), basins (low ground water would pool in: a crater, a pit, a hollow; faint where it may drain beyond the view) tinted magenta, blocks you left for yourself as red crosses, players white, you red. mode ground leaves out trees, plants and snow layers to show the ground under them; mode height colours the land by height instead (blue low, red high). The exact numbers (bounds, basins with where each would spill over, players) come with it: use the picture for shape and layout, the numbers for coordinates.",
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
        "A picture of part of the world, drawn from the blocks around you (your body has no screen), with nothing interpreted for you. look: what you would see from your eyes, towards a block (at) or a direction (yaw: 0 south, 90 west, 180 north, 270 east; pitch: positive looks down), without turning your head; blocks in their map colours, shaded by face and light, water seen through, players and mobs as boxes, and points 1-15 marked with the block under each. slice: the ground cut open along a line from one spot to another and seen from the side, up to 96 blocks long and 64 high (y range from bottom/top, else around the ground there): what is above and below the surface, a hole's real shape, a cave under a field, the ground under trees, how high each column is. heights: the height of every column over an area (from/to corners, up to 32x32) as a grid of numbers, with a mark where open air lies just under the top (an overhang or hollow). blocks: every block in a box (from/to corners, up to 16x16x16) with its exact state (which way stairs, doors, logs and beds face, slab halves, what panes connect to), layer by layer like a schematic, as text. The exact facts come with the picture.",
      promptSnippet: "minecraft_view: see from your eyes (look), the ground cut open along a line (slice), the heights of an area as numbers (heights), or every block of a box with its exact state (blocks).",
      parameters: Type.Object({
        mode: Type.Optional(Type.Union([Type.Literal("look"), Type.Literal("slice"), Type.Literal("heights"), Type.Literal("blocks")], { description: "look (default), slice, heights or blocks." })),
        at: Type.Optional(point("look: the block to look towards.")),
        yaw: Type.Optional(Type.Number({ description: "look: direction in degrees (0 south, 90 west, 180 north, 270 east). Default: where you face." })),
        pitch: Type.Optional(Type.Number({ description: "look: degrees down (negative up). Default: as you look now." })),
        fov: Type.Optional(Type.Number({ description: "look: field of view in degrees, 30 to 110. Default 70." })),
        distance: Type.Optional(Type.Number({ description: "look: how far, 8 to 96 blocks. Default 48." })),
        from: Type.Optional(point("slice: one end of the cut; heights: one corner (y is not used); blocks: one corner.")),
        to: Type.Optional(point("slice: the other end; heights and blocks: the opposite corner.")),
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
        if (params.mode === "blocks" && result.ok && isObject(result.data)) {
          const data = result.data as Record<string, unknown>;
          const legend = isObject(data.legend) ? Object.entries(data.legend).map(([symbol, state]) => `${symbol} = ${String(state)}`).join("\n") : "";
          return textResult(`${result.message ?? "blocks"}\n${String(data.reading ?? "")}\nlegend:\n${legend}\n${String(data.grid ?? "")}`, data);
        }
        return imageResult(result, "View");
      },
    }),
    defineTool({
      name: "minecraft_reflexes",
      label: "Minecraft Reflexes",
      description:
        "See or change what your body does without being told. The combat reflex fights monsters that come for you (and, if you want, for other players nearby) and gets away past the limits set here: health, health while shot at, how many at once, two more hits like the hardest so far, and the limits when you hold no weapon; and how it gets away (pillar up when it can, digging in instead from mobs that climb walls, else run; always pillar or dig in; always run). The habits: eating by itself when food runs low, putting down carried torches in the dark while mining or where it dug its own way, planting a sapling or seed back where it felled a tree or harvested a crop, taking away its own leftover pillars and footholds when idle, crafting a new tool when one wears out mid-job, carrying on with an action after a fight that went well, and shutting doors and gates behind it. Every one is your setting; minecraft_status (guardian limits and habits) shows them, and a fight's result says which limit made it get away. Remembered across restarts. With no parameters it shows the settings.",
      promptSnippet: "minecraft_reflexes: see or set your combat reflex's limits and your body's habits (eating, torches, replanting, idle clean-up, tool replacing, carrying on after fights); remembered.",
      parameters: Type.Object({
        fleeAtHealth: Type.Optional(Type.Number({ description: "Get away at this health or less (20 is full). Default 6." })),
        fleeWhenShotAtHealth: Type.Optional(Type.Number({ description: "Get away at this health or less while shot at. Default 10." })),
        fleeFromPackOf: Type.Optional(Type.Number({ description: "Get away from this many hostile mobs at once. Default 4." })),
        escape: Type.Optional(Type.Union([Type.Literal("either"), Type.Literal("pillar"), Type.Literal("run")])),
        fleeWhenTwoHitsFromDeath: Type.Optional(Type.Boolean({ description: "Get away when two more hits as hard as the hardest so far would kill. Default true." })),
        unarmedFleeFrom: Type.Optional(Type.Number({ description: "Holding no weapon: get away from this many melee mobs at once. Default 2." })),
        unarmedFleeAtHealth: Type.Optional(Type.Number({ description: "Holding no weapon: get away at this health or less. Default 11." })),
        torches: Type.Optional(Type.Boolean({ description: "Put down carried torches in the dark while mining or where it dug its own way. Default true." })),
        replant: Type.Optional(Type.Boolean({ description: "Plant a sapling or seed back after felling a tree or harvesting a crop. Default true." })),
        cleanUpWhenIdle: Type.Optional(Type.Boolean({ description: "Take away your own leftover pillars and footholds nearby when idle. Default true." })),
        closeDoors: Type.Optional(Type.Boolean({ description: "Shut the doors and gates you walk through. Default true." })),
        defendPlayers: Type.Optional(Type.Boolean({ description: "The combat reflex also fights monsters going for other players nearby. Default true." })),
        eatAtFood: Type.Optional(Type.Number({ description: "Eat by yourself at this food level or less (20 is full; 0 never); above 6 with health above 10, a walk, an area collection or a build on the ground carries on after the meal in the same call, and anything else finishes before it. Default 6." })),
        stopWhenHurtAtHealth: Type.Optional(
          Type.Number({ description: "Stop the action running when something other than a fight (a fall, fire, drowning, a cactus) hurts you during it down to this health or less; the result says what hurt you (0 never). Default 8." }),
        ),
        replaceWornTools: Type.Optional(Type.Boolean({ description: "When a gathering tool wears out mid-job, craft a new one from what you carry and carry on. Default true." })),
        carryOnAfterFights: Type.Optional(Type.Boolean({ description: "When a fight interrupts an action and goes well, carry on with it. Default true." })),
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
        "See or change what you carry and what your body may throw away. A rule matches items (names, #tags, @tools/@armor/@food/@blocks, comma-separated) and says how many to carry (a number or all) and what may happen to the rest: never thrown away (put in a chest), if_full (thrown when room is needed), always (worthless). Your rules come first, then the built-in ones; they are remembered across restarts. For example {match: cobblestone, carry: all} or {match: granite, carry: 0, discard: always}. With no parameters it shows the rules and free slots.",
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
      name: "minecraft_lookup",
      label: "Minecraft Lookup",
      description:
        "Facts from the game's own data about an item, block, mob, potion or #tag: every recipe that makes it (crafting grid or ingredients with the output count, smelting, blasting, smoking, campfire, stonecutting, smithing, brewing, with cooking times), the recipes that use it, which blocks drop it when mined (and whether silk touch, shears or fortune matter), which mobs drop it (and conditions such as being killed by a player), and the fishing, chest and other loot it is in; for a block, which tool mines it fastest and which tool tiers make it drop nothing. Tags in recipes (#planks) come with example members. Changes nothing in the world.",
      promptSnippet: "minecraft_lookup: how an item is made, what it is used in, what drops it, and which tool a block needs, from the game's data.",
      parameters: Type.Object({
        name: Type.String({ description: "An item, block or mob id, or a #tag, for example iron_ingot, oak_log, zombie or #planks." }),
      }),
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "lookup", name: params.name }, signal);
        return actionResult(result, "Looked up");
      },
    }),
    defineTool({
      name: "minecraft_schematic",
      label: "Minecraft Schematic",
      description:
        "Schematic files (.schem, .nbt structure, .litematic) saved by building tools, as a player reads them in a schematic viewer. With no file: the files in the schematics folder. With file (a name it lists, a path, or an http(s) link, which is downloaded into the folder first): its size as set down (rotate, mirror), how many blocks it places and air spots it clears, the items its blocks need against what you carry and what is missing, what no item places (fluids, fire) and what is not built (chest contents, sign text, entities), and blocks per layer; at gives the box it would cover with that low west-north corner and how many of its planned spots lie in your protected areas; layer adds a map of that layer from above (0 the bottom; a row per z north first, a character per x west first, . air). Changes nothing in the world. minecraft_build or a job's plan builds one.",
      promptSnippet: "minecraft_schematic: list schematic files, or read one: size, blocks per layer, items needed and missing.",
      parameters: Type.Object({
        file: Type.Optional(Type.String({ description: "A schematic name from the list, a path, or an http(s) link to download. Leave out to list the files." })),
        rotate: Type.Optional(Type.Number({ description: ROTATE_DESCRIPTION })),
        mirror: Type.Optional(Type.Union([Type.Literal("none"), Type.Literal("x"), Type.Literal("z")], { description: MIRROR_DESCRIPTION })),
        air: Type.Optional(Type.Union([Type.Literal("clear"), Type.Literal("leave")], { description: AIR_DESCRIPTION })),
        at: Type.Optional(point("Where its lowest west-north corner would go: reports the box it would cover.")),
        layer: Type.Optional(Type.Number({ description: "Also map this layer (0 the bottom)." })),
      }),
      async execute(_toolCallId, params, signal) {
        if (!params.file) {
          const files = schematics.list();
          const text = files.length
            ? `${files.length} schematic files in ${schematics.dir}:\n${files.map((file) => `${file.name} (${Math.max(1, Math.round(file.bytes / 1024))} KB, ${file.modified})`).join("\n")}`
            : `No schematic files in ${schematics.dir}.`;
          return textResult(text, { dir: schematics.dir, files });
        }
        let name = params.file.trim();
        let downloaded: string | undefined;
        if (/^https?:\/\//i.test(name)) {
          downloaded = await schematics.download(name, signal);
          name = downloaded;
        }
        const rotate = params.rotate === undefined ? undefined : ((Math.round(params.rotate) % 360) + 360) % 360;
        if (rotate !== undefined && rotate % 90 !== 0) throw new Error("rotate is 0, 90, 180 or 270.");
        const result = await backend.act(
          {
            type: "schematic",
            schematic: schematics.resolve(name),
            rotate,
            mirror: params.mirror === "none" ? undefined : params.mirror,
            air: params.air,
            at: spot(params.at),
            layer: params.layer === undefined ? undefined : Math.max(0, Math.floor(params.layer)),
          },
          signal,
        );
        if (downloaded && result.message) result.message = `Downloaded as ${downloaded}. ${result.message}`;
        return actionResult(result, "Read");
      },
    }),
    defineTool({
      name: "minecraft_cancel",
      label: "Minecraft Cancel",
      description: "Cancel whatever the NPC is doing: pathfinding, following, digging, collecting, crafting, waiting, and held movement keys.",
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
          "Write a note in your notebook, which survives restarts (you see it at the start of every session; it is all you know of the past then). Same key replaces the note; an empty note deletes it. A note holds up to 500 characters (the notebook shows each note's length): keep one note per subject and rewrite it short rather than growing it. Returns the notebook: every note's key and length, with the text of the notes changed since this session began (the others read as in your instructions).",
        promptSnippet: "minecraft_remember: keep a note that survives restarts.",
        parameters: Type.Object({
          key: Type.String({ description: "Short name, for example home, chest_kitchen, job_wall, steve_likes." }),
          note: Type.String({ description: "The fact to keep, with coordinates where useful. Empty to delete the note." }),
        }),
        async execute(_toolCallId, params) {
          const outcome = memory.set(params.key, params.note);
          return textResult(`Note ${params.key} ${outcome}. Notebook:\n${memory.renderChanges()}`, { outcome, notes: memory.list() });
        },
      }),
    );
  }
  const goals = options.goals;
  if (goals) {
    // Omission still works for old calls; null also works when the provider fills every field.
    const nullable = <T extends TSchema>(schema: T, description: string) => Type.Optional(Type.Union([Type.Null(), schema], { description }));
    const check = nullable(
      Type.Object(
        {
          have: nullable(Type.String(), "Items carried: a name, or a comma list counted together."),
          count: nullable(Type.Number(), "How many of them (default 1)."),
          dimension: nullable(Type.String(), "Being in this dimension (overworld, the_nether, the_end)."),
          near: nullable(
            Type.Object({ x: Type.Number(), y: Type.Number(), z: Type.Number() }, { additionalProperties: false }),
            "A point to be near. Use null when position does not matter. Coordinates 0, 0, 0 are a real point.",
          ),
          radius: nullable(Type.Number(), "Blocks from near. Use null when near is null or to use the default of 8; 0 means exactly at the point."),
          job: nullable(Type.String(), "A job (minecraft_job) whose plan is all done."),
          schematic: nullable(
            Type.Object(
              {
                file: Type.String({ description: "The schematic: a name minecraft_schematic lists, or a path." }),
                x: Type.Number({ description: "Its lowest west-north corner, as minecraft_build takes it." }),
                y: Type.Number(),
                z: Type.Number(),
                rotate: nullable(Type.Number(), ROTATE_DESCRIPTION),
                mirror: nullable(Type.Union([Type.Literal("none"), Type.Literal("x"), Type.Literal("z")]), MIRROR_DESCRIPTION),
                air: nullable(Type.Union([Type.Literal("clear"), Type.Literal("leave")]), AIR_DESCRIPTION),
                threshold: nullable(Type.Number(), "The share of its spots as planned that meets the check, above 0 and up to 1 (default 1: all)."),
              },
              { additionalProperties: false },
            ),
            "A schematic set down as minecraft_build would, measured as its spots as planned of all (in the overworld unless dimension is given). Use null when unused.",
          ),
        },
        { additionalProperties: false },
      ),
      "Use null for a manual step. For a measured step, set unused fields to null. All given conditions must be met.",
    );
    const parameters = Type.Object({
      mode: Type.Optional(Type.Union([Type.Literal("list"), Type.Literal("set"), Type.Literal("step"), Type.Literal("focus"), Type.Literal("end")])),
      name: Type.Optional(Type.String({ description: "The goal's short name, for example winter_store." })),
      text: Type.Optional(Type.String({ description: "For set: what the goal is, in the words it was given." })),
      from: Type.Optional(Type.String({ description: "For set: who asked for it." })),
      steps: Type.Optional(
        Type.Array(
          Type.Object({ text: Type.String(), check }),
          { description: "For set: the steps in order (replaces the list)." },
        ),
      ),
      step: Type.Optional(Type.Number({ description: "For step: which step, from 1." })),
      status: Type.Optional(Type.Union([Type.Literal("done"), Type.Literal("open"), Type.Literal("dropped")], { description: "For step (done, open, dropped) and end (done, dropped)." })),
      outcome: Type.Optional(Type.String({ description: "For end: how it went." })),
    });
    const storedCheck = (input: Static<typeof check> | undefined, step: number): GoalCheck | undefined => {
      if (input == null) return undefined;
      const { schematic, near, radius } = input;
      if (schematic && !schematic.file?.trim()) {
        throw new Error(`Step ${step}: check.schematic needs a file. For a manual step use check: null. Otherwise use schematic: null if unused, and near: null and radius: null if there is no position check.`);
      }
      if (near == null && radius != null) {
        throw new Error(`Step ${step}: a radius requires a near point. If position does not matter, use near: null and radius: null.`);
      }
      return {
        have: input.have ?? undefined,
        count: input.count ?? undefined,
        dimension: input.dimension ?? undefined,
        near: near ?? undefined,
        radius: radius ?? undefined,
        job: input.job ?? undefined,
        schematic: schematic ? {
          ...schematic,
          rotate: schematic.rotate ?? undefined,
          mirror: schematic.mirror ?? undefined,
          air: schematic.air ?? undefined,
          threshold: schematic.threshold ?? undefined,
        } : undefined,
      };
    };
    tools.push(
      defineTool({
        name: "minecraft_goal",
        label: "Minecraft Goal",
        description:
          "Goals that take more than one job, kept across restarts: you name the goal and write its steps, in your own order; you can rewrite them as you learn more. A step with a check (items carried, a dimension, a place, a job's plan done, a schematic's spots as planned) is measured from the world: marking it done is refused while the check is not met, and the goal's progress is shown with the measurement. The spend while a goal is the one you work on is counted against it; a player may set it a limit. set creates or updates a goal (steps already done stay done when their text is kept) and makes it the one you work on; step marks step n (from 1) done, open or dropped; focus switches to another goal; end closes it as done or dropped with how it went; list (default) shows every goal measured now.",
        promptSnippet: "minecraft_goal: keep a goal and its steps across restarts, with steps measured from the world.",
        parameters,
        prepareArguments(args) {
          // Pi coerces tool arguments before its validation; do not let that turn a bad point into absence or the origin.
          if (isObject(args) && args.mode === "set" && Array.isArray(args.steps)) {
            for (const [i, step] of args.steps.entries()) {
              if (isObject(step) && step.check !== undefined && !Value.Check(check, step.check)) {
                throw new Error(`Step ${i + 1}: use check: null for a manual step, or a valid check object. Use near: null when position does not matter; otherwise near must give numeric x, y and z.`);
              }
            }
          }
          return args as Static<typeof parameters>;
        },
        async execute(_toolCallId, params) {
          const mode = params.mode ?? "list";
          const steps = mode === "set" ? params.steps?.map((step, i) => ({ ...step, check: storedCheck(step.check, i + 1) })) : undefined;
          const facts = await goalFacts(rawBackend, goals, schematics);
          // a refusal (a check not met, no such goal) is thrown: Pi sees a failed call with the reason
          {
            if (mode === "set") {
              if (!params.name) throw new Error("set needs a name");
              const goal = goals.set({ name: params.name, text: params.text, from: params.from, steps });
              // a schematic newly checked is measured now, not at the next look
              const measured = goal.steps.some((step) => step.check?.schematic) ? await goalFacts(rawBackend, goals, schematics) : facts;
              const met = params.steps ? goals.metBeforehand(goal, measured) : [];
              const note = met.length
                ? `\nNote: the check of open step${met.length > 1 ? "s" : ""} ${met.join(", ")} is met already, before ${met.length > 1 ? "their" : "its"} work: as written it measures nothing that the step changes.`
                : "";
              return textResult(`Goal ${goal.name} set.\n${goals.describe(goal, measured)}${note}`, goal);
            }
            if (mode === "step") {
              if (!params.name || params.step === undefined) throw new Error("step needs a name and a step number");
              const marked = goals.mark(params.name, params.step, params.status ?? "done", facts);
              return textResult(`Step ${params.step} ${marked.step.status}.\n${goals.describe(marked.goal, facts)}`, marked.goal);
            }
            if (mode === "focus") {
              if (!params.name) throw new Error("focus needs a name");
              const goal = goals.setFocus(params.name);
              return textResult(`Working on ${goal.name} now.\n${goals.describe(goal, facts)}`, goal);
            }
            if (mode === "end") {
              if (!params.name) throw new Error("end needs a name");
              const status = params.status === "dropped" ? "dropped" : "done";
              const goal = goals.end(params.name, status, params.outcome);
              return textResult(`Goal ${goal.name} ${goal.status}.\n${goals.describe(goal, facts)}`, goal);
            }
            return textResult(goals.render(facts), goals.list());
          }
        },
      }),
    );
  }
  const wiki = options.wiki;
  if (wiki) {
    tools.push(
      defineTool({
        name: "minecraft_wiki",
        label: "Minecraft Wiki",
        description:
          "Look things up on the Minecraft wiki (minecraft.wiki), as a player would: search for pages, or read a page or one section of it. It describes the current Java Edition; some pages mention other editions or versions. A page read gives its start and a list of its sections. Changes nothing in the world.",
        promptSnippet: "minecraft_wiki: look things up on the Minecraft wiki.",
        parameters: Type.Object({
          search: Type.Optional(Type.String({ description: "Words to search the wiki for; answers with the best-matching page titles." })),
          page: Type.Optional(Type.String({ description: "A page title to read, as search gives it." })),
          section: Type.Optional(Type.String({ description: "With page: one section's heading, to read only that section." })),
        }),
        async execute(_toolCallId, params, signal) {
          if (params.page) return textResult(await wiki.read(params.page, params.section, signal), { page: params.page, section: params.section ?? null });
          if (params.search) return textResult(await wiki.search(params.search, signal), { search: params.search });
          throw new Error("Give search (words to look for) or page (a title to read).");
        },
      }),
    );
  }
  const disabled = new Set((options.disabled ?? []).map((name) => (name.startsWith("minecraft_") ? name : `minecraft_${name}`)));
  const kept = disabled.size === 0 ? tools : tools.filter((tool) => !disabled.has(tool.name));
  // models fill optional fields with "" rather than leave them out (item: "", job: "", only: ""): read as not given
  return kept.map((tool) => ({ ...tool, execute: (id: string, params: unknown, ...rest: unknown[]) => (tool.execute as (...args: unknown[]) => unknown)(id, dropEmptyOptional(params, tool.parameters), ...rest) }) as typeof tool);
}

/** A copy of the arguments without empty strings in fields the schema does not require, at any depth. */
export function dropEmptyOptional(value: unknown, schema: unknown): unknown {
  if (Array.isArray(value)) {
    const items = isObject(schema) ? schema.items : undefined;
    return value.map((item) => dropEmptyOptional(item, items));
  }
  if (!isObject(value)) return value;
  const properties = isObject(schema) && isObject(schema.properties) ? (schema.properties as Record<string, unknown>) : {};
  const required = new Set(isObject(schema) && Array.isArray(schema.required) ? (schema.required as string[]) : []);
  const out: Record<string, unknown> = {};
  for (const [key, item] of Object.entries(value)) {
    if (item === "" && !required.has(key)) continue;
    out[key] = dropEmptyOptional(item, properties[key]);
  }
  return out;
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

/**
 * What the goal checks measure: the inventory, the dimension, the position, jobs' plan progress where the mod reports
 * it, and the goals' schematics (a build preview of each: it changes nothing and does not stop a running action).
 */
export async function goalFacts(
  backend: MinecraftBackend,
  goals?: GoalStore,
  schematics?: SchematicLibrary,
  observe = () => backend.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 0 }),
): Promise<GoalFacts> {
  const status = backend.status();
  const observation = await observe().catch(() => undefined);
  const changes = status.changes as { job?: string; progress?: { done?: number; total?: number } } | undefined;
  const jobs = changes?.job && changes.progress && typeof changes.progress.done === "number" && typeof changes.progress.total === "number"
    ? [{ name: changes.job, done: changes.progress.done, total: changes.progress.total }]
    : undefined;
  const checks = goals?.schematicChecks() ?? [];
  let measured: Record<string, SchematicProgress> | undefined;
  if (checks.length && schematics) {
    measured = {};
    for (const { key, schematic, dimension } of checks) {
      measured[key] = await measureSchematic(backend, schematics, schematic, dimension, status.dimension).catch((error: unknown) => ({
        error: error instanceof Error ? error.message : String(error),
      }));
    }
  }
  return { inventory: observation?.inventory, dimension: status.dimension, position: status.position, jobs, ...(measured ? { schematics: measured } : {}) };
}

/** One schematic as a build preview measures it where it is set down: in its dimension only (a plan is read in the world the bot is in). */
async function measureSchematic(backend: MinecraftBackend, schematics: SchematicLibrary, schematic: GoalSchematic, dimension: string, here: string | undefined): Promise<SchematicProgress> {
  const bareHere = (here ?? "").replace(/^minecraft:/, "");
  if (bareHere !== dimension) return { error: `measured only in ${dimension}; you are in ${bareHere || "an unknown dimension"}` };
  const part: PlanPart = {
    schematic: schematics.resolve(schematic.file),
    x: schematic.x,
    y: schematic.y,
    z: schematic.z,
    ...(schematic.rotate ? { rotate: schematic.rotate } : {}),
    ...(schematic.mirror && schematic.mirror !== "none" ? { mirror: schematic.mirror } : {}),
    ...(schematic.air ? { air: schematic.air } : {}),
  };
  const result = await backend.act({ type: "build", parts: [part], preview: true });
  const progress = isObject(result.data) && isObject(result.data.progress) ? (result.data.progress as Record<string, unknown>) : undefined;
  if (!result.ok || !progress || typeof progress.done !== "number" || typeof progress.total !== "number") return { error: result.message ?? "the preview gave no progress" };
  return {
    done: progress.done,
    total: progress.total,
    left: typeof progress.left === "number" ? progress.left : progress.total - progress.done,
    unloaded: typeof progress.unloaded === "number" ? progress.unloaded : 0,
    ...(typeof progress.leftLowestY === "number" ? { leftLowestY: progress.leftLowestY } : {}),
  };
}
