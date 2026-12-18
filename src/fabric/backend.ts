import { readFile } from "node:fs/promises";
import { AsyncQueue } from "../bridge/async-queue.js";
import type { ChatEvent, MinecraftActionType, MinecraftBackend } from "../backend/types.js";
import type {
  ActionResult,
  DimensionEvent,
  GuardianReport,
  GuardianStatus,
  InventoryStatus,
  JsonValue,
  MinecraftAction,
  MinecraftEvent,
  NpcStatus,
  Observation,
  ObservationRequest,
  SerializedEntity,
  SpeakerInfo,
  Vec3Like,
} from "../protocol/types.js";

export const DEFAULT_FABRIC_URL = "http://127.0.0.1:3335";

/** Actions that cannot change the bot's position, health or inventory, so status() stays valid after them. */
const READ_ONLY_ACTIONS: ReadonlySet<MinecraftActionType> = new Set<MinecraftActionType>([
  "chat",
  "find_block",
  "find_container",
  "look_at",
  "inventory",
  "count_item",
  "inventory_policy",
  "survey_area",
  "lookup",
  "schematic",
  "area_policy",
  "job",
  "changes",
  "map",
  "view",
  "reflex_policy",
]);

const DEFAULT_ACTION_TIMEOUT_MS = 30_000;
/** Defaults for actions that usually take longer than {@link DEFAULT_ACTION_TIMEOUT_MS}. */
const DEFAULT_TIMEOUTS: Partial<Record<MinecraftActionType, number>> = {
  move_to: 60_000,
  go_to_player: 60_000,
  dig_block: 45_000,
  collect_block: 120_000,
  craft_item: 60_000,
  place_block: 45_000,
  give_player_item: 60_000,
  eat: 10_000,
  equip_item: 10_000,
  use_item: 20_000,
  interact_entity: 30_000,
  trade: 60_000,
  fish: 120_000,
  smelt: 120_000,
  build: 120_000,
  tidy_inventory: 60_000,
  pick_up_items: 60_000,
  clean_up: 60_000,
  undo: 180_000,
};
const MAX_ACTION_TIMEOUT_MS = 300_000;
const ACTION_GRACE_MS = 10_000;
const MIN_RANGE = 0.5;
const EVENT_WAIT_MS = 10_000;
/** A dimension change this soon after a death in the old dimension is the respawn, not a crossing. */
const RESPAWN_DEATH_SECONDS = 15;
/**
 * While the mod's combat reflex (the guardian) has the body, actions wait for it: up to this long (real time) for a
 * fight, an escape or a meal to end, polling the status this often.
 */
const GUARDIAN_WAIT_MS = 120_000;
const GUARDIAN_POLL_MS = 250;
/** How many times an action refused as busy is sent again once the guardian is done (another fight may start). */
const GUARDIAN_RETRIES = 3;
/** How long give_player_item watches its thrown items for someone to pick them up (2 s of game time, then some). */
const GIVE_CONFIRM_MS = 6_000;
const GIVE_SPAWN_GRACE_MS = 1_000;
const GIVE_POLL_MS = 200;
/** Jobs that pick up where they left off when sent again (collect_block with the rest of its count, build skips what is done). */
const RESUMABLE: ReadonlySet<MinecraftActionType> = new Set<MinecraftActionType>([
  "collect_block",
  "dig_block",
  "move_to",
  "go_to_player",
  "build",
  "fish",
  "pick_up_items",
  "clean_up",
  "tidy_inventory",
  "undo",
]);
/** How a fight ended for the interrupted job to carry on by itself: the threat is gone and the NPC is back on the ground. */
const RESUME_AFTER: ReadonlySet<string> = new Set(["won", "clear", "ate", "safe"]);
/** A busy night can bring fight after fight: carry on after this many at most, within this much real time. */
const MAX_RESUMES = 6;
const CARRY_ON_LIMIT_MS = 15 * 60_000;
const MAX_TOOL_REPLACEMENTS = 2;
const TOOL_TIERS = ["wooden", "stone", "iron", "diamond"] as const;
type ToolTier = (typeof TOOL_TIERS)[number];

export interface FabricBackendOptions {
  /** Base URL of the pi-agent API. Defaults to the port in `configFile`, else http://127.0.0.1:3335. */
  url?: string | undefined;
  /** Bearer token. Defaults to the token in `configFile`. */
  token?: string | undefined;
  /** The mod's config/pi-agent.json, read for the token and port when they are not given. */
  configFile?: string | undefined;
  pollIntervalMs?: number | undefined;
  /** How long {@link FabricBackend.connect} waits for the player to spawn. */
  connectTimeoutMs?: number | undefined;
  requestTimeoutMs?: number | undefined;
  /** "intelligent" (default) forwards all chat to Pi; "mentions" only whispers and messages naming the NPC. */
  chatMode?: "intelligent" | "mentions" | undefined;
  /** Extra words that count as addressing the NPC, besides its username. */
  wakeWords?: string[] | undefined;
  /** How long one GET /events waits for news; tests use a short wait. */
  eventWaitMs?: number | undefined;
  fetch?: typeof fetch | undefined;
}

/** What the mod's GET /status returns. */
interface ModStatus {
  connected?: boolean;
  spawned?: boolean;
  username?: string;
  version?: string;
  health?: number;
  food?: number;
  position?: Vec3Like;
  dimension?: string;
  heldItem?: string;
  gameMode?: string;
  server?: string;
  currentAction?: string;
  following?: string;
  pathfinding?: string;
  navigation?: string;
  guardian?: GuardianStatus;
  inventory?: InventoryStatus;
  areas?: NpcStatus["areas"];
  light?: NpcStatus["light"];
  time?: NpcStatus["time"];
  sleeping?: boolean;
  protection?: NpcStatus["protection"];
  lastDeath?: NpcStatus["lastDeath"];
  spawnBed?: NpcStatus["spawnBed"];
  litter?: NpcStatus["litter"];
  changes?: NpcStatus["changes"];
}

interface ModEvent {
  seq: number;
  type: string;
  timestamp: number;
  kind?: string;
  username?: string;
  message?: string;
  reason?: string;
  outcome?: string;
  summary?: string;
  interrupted?: string;
  health?: number;
  food?: number;
  seconds?: number;
  killed?: Record<string, number>;
  speaker?: unknown;
  enough?: boolean;
  cause?: string;
  by?: string;
  amount?: number;
  fell?: number;
  inFight?: boolean;
  text?: string;
  never?: boolean;
  asleep?: number;
  needed?: number;
  active?: number;
  position?: Vec3Like;
  dimension?: string;
  byYou?: boolean;
  slept?: boolean;
  worldSpawn?: Vec3Like;
  worldSpawnDistance?: number;
}

class HttpError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/**
 * The NPC's {@link MinecraftBackend}: the pi-agent Fabric mod's localhost API: the NPC is a real Minecraft client (usually
 * headless, launched separately), so any Minecraft version the mod is built for works. Status is polled (health, food,
 * connection, death); chat and players joining or leaving arrive through a long-polled event stream.
 */
export class FabricBackend implements MinecraftBackend {
  private readonly eventQueue = new AsyncQueue<MinecraftEvent>();
  private readonly fetchImpl: typeof fetch;
  private baseUrl: URL;
  private token: string | undefined;
  private poller: NodeJS.Timeout | undefined;
  private pollInFlight: Promise<void> | undefined;
  private resolved = false;
  private running = false;
  private eventLoop: Promise<void> | undefined;
  private eventAbort: AbortController | undefined;
  private last: ModStatus | undefined;
  private reachable = false;
  private lastError: string | undefined;
  /** The dimension of the latest snapshot that had one, and the NPC's last position there while alive. */
  private place: { dimension: string; position: Vec3Like | undefined; dead: boolean } | undefined;
  private readonly localWaits = new Set<{ what: string; started: number; cancel: () => void }>();

  constructor(private readonly options: FabricBackendOptions = {}) {
    this.fetchImpl = options.fetch ?? fetch;
    this.baseUrl = new URL(options.url ?? DEFAULT_FABRIC_URL);
    this.token = options.token;
  }

  async connect(): Promise<void> {
    await this.resolveConfig();
    this.running = true;
    if (!this.poller) {
      this.poller = setInterval(() => void this.poll(), this.options.pollIntervalMs ?? 1_000);
      this.poller.unref?.();
    }
    const deadline = Date.now() + (this.options.connectTimeoutMs ?? 180_000);
    while (Date.now() < deadline) {
      await this.poll();
      if (this.last?.spawned) {
        this.startEventLoop();
        return;
      }
      await sleep(Math.min(1_000, this.options.pollIntervalMs ?? 1_000));
    }
    throw new Error(
      `pi-agent client at ${this.baseUrl.origin} did not report a spawned player within ${this.options.connectTimeoutMs ?? 180_000} ms` +
        (this.lastError ? ` (last error: ${this.lastError})` : ""),
    );
  }

  async shutdown(): Promise<void> {
    this.running = false;
    if (this.poller) clearInterval(this.poller);
    this.poller = undefined;
    this.eventAbort?.abort();
    await this.eventLoop?.catch(() => {});
    this.eventQueue.close();
  }

  /** Leaves the server cleanly; the client keeps running. */
  async disconnect(): Promise<ActionResult> {
    return await this.act({ type: "disconnect" });
  }

  status(): NpcStatus {
    const status: NpcStatus = {
      connected: this.reachable && this.last?.connected === true,
      spawned: this.reachable && this.last?.spawned === true,
      host: this.serverHost(),
      port: this.serverPort(),
    };
    if (this.last?.username !== undefined) status.username = this.last.username;
    if (this.last?.version !== undefined) status.version = this.last.version;
    if (this.last?.health !== undefined) status.health = this.last.health;
    if (this.last?.food !== undefined) status.food = this.last.food;
    if (this.last?.position !== undefined) status.position = this.last.position;
    if (this.last?.dimension !== undefined) status.dimension = this.last.dimension;
    if (this.last?.heldItem !== undefined) status.heldItem = this.last.heldItem;
    if (this.last?.guardian !== undefined) status.guardian = this.last.guardian;
    if (this.last?.inventory !== undefined) status.inventory = this.last.inventory;
    if (this.last?.areas !== undefined) status.areas = this.last.areas;
    if (this.last?.light !== undefined) status.light = this.last.light;
    if (this.last?.time !== undefined) status.time = this.last.time;
    if (this.last?.sleeping !== undefined) status.sleeping = this.last.sleeping;
    if (this.last?.protection !== undefined) status.protection = this.last.protection;
    if (this.last?.lastDeath !== undefined) status.lastDeath = this.last.lastDeath;
    if (this.last?.spawnBed !== undefined) status.spawnBed = this.last.spawnBed;
    if (this.last?.litter !== undefined) status.litter = this.last.litter;
    if (this.last?.changes !== undefined) status.changes = this.last.changes;
    if (this.lastError !== undefined) status.lastError = this.lastError;
    return status;
  }

  /** The game mode from the latest status, which {@link NpcStatus} has no field for. */
  gameMode(): string | undefined {
    return this.last?.gameMode;
  }

  async observe(request: ObservationRequest = {}): Promise<Observation> {
    await this.resolveConfig();
    const body: Record<string, number> = {};
    for (const key of ["radius", "maxBlocks", "maxEntities", "maxPlayers"] as const) {
      if (typeof request[key] === "number") body[key] = request[key];
    }
    const raw = (await this.request("/observe", { method: "POST", body: JSON.stringify(body) }, this.options.requestTimeoutMs ?? 10_000)) as Record<
      string,
      unknown
    >;
    if (raw.status && typeof raw.status === "object") {
      // the same path as a poll: a change seen here (getting into bed, nightfall) is an event too
      this.statusArrived(raw.status as ModStatus);
    }
    const observation: Observation = {
      status: this.status(),
      inventory: (raw.inventory as Observation["inventory"]) ?? [],
      players: (raw.players as Observation["players"]) ?? [],
      entities: (raw.entities as Observation["entities"]) ?? [],
      nearbyBlocks: (raw.nearbyBlocks as Observation["nearbyBlocks"]) ?? [],
    };
    if (raw.game && typeof raw.game === "object") observation.game = raw.game as NonNullable<Observation["game"]>;
    if (raw.blockAtCursor && typeof raw.blockAtCursor === "object") observation.blockAtCursor = raw.blockAtCursor as Observation["blockAtCursor"];
    // what the mod could not look at (chunks the client does not hold): not seen, rather than empty
    if (Array.isArray(raw.notes)) {
      const notes = raw.notes.filter((note): note is string => typeof note === "string");
      if (notes.length > 0) observation.notes = notes;
    }
    return observation;
  }

  /** The NPC's habits that live here rather than in the mod (set with reflex_policy like the rest). */
  private habits = { replaceWornTools: true, carryOnAfterFights: true };

  async act(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult> {
    if (action.type === "wait") return await this.waitLocally(action, signal);
    if (action.type === "cancel") {
      const result = await this.cancelAll();
      if (this.running) await this.refreshStatus();
      return result;
    }
    if (action.type === "reflex_policy") {
      const result = await this.runJob(action, signal);
      if (result.ok) {
        if (action.reset) this.habits = { replaceWornTools: true, carryOnAfterFights: true };
        if (typeof action.replaceWornTools === "boolean") this.habits.replaceWornTools = action.replaceWornTools;
        if (typeof action.carryOnAfterFights === "boolean") this.habits.carryOnAfterFights = action.carryOnAfterFights;
        if (isRecord(result.data)) Object.assign(result.data, this.habits);
      }
      return result;
    }
    if (action.type === "inventory" || action.type === "count_item") return await this.inventoryAction(action);
    if (action.type === "give_player_item") return await this.givePlayerItem(action, signal);
    const result = await this.runJob(action, signal);
    // status() is a polled snapshot; refresh it so the caller sees where the action left the bot
    if (this.running && !READ_ONLY_ACTIONS.has(action.type)) await this.refreshStatus();
    // nearly full pockets are worth knowing whatever the action was
    const free = this.last?.inventory?.freeSlots;
    if (free !== undefined && free <= 1 && !READ_ONLY_ACTIONS.has(action.type) && action.type !== "tidy_inventory") {
      result.message = `${result.message ?? (result.ok ? "done" : "failed")} [inventory: ${free === 0 ? "full" : "1 free slot"}; the body throws away only what the inventory rules let go]`;
    }
    // the mod answers find_block and find_container with {blocks: [...]}; Pi's tools get the list itself
    if ((action.type === "find_block" || action.type === "find_container") && result.ok && isRecord(result.data) && Array.isArray(result.data.blocks)) {
      result.data = result.data.blocks as JsonValue;
    }
    return result;
  }

  /**
   * One job, seen through to the end the way a player would, as far as the NPC's habits say: when a fight interrupts it
   * and goes well (the threat is gone, the NPC back on its feet), it carries on with the rest (carryOnAfterFights); when
   * the tool for a gathering job wears out, a new one is crafted from what is carried and the job carries on
   * (replaceWornTools). Everything that happened along the way is in the result.
   */
  private async runJob(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult> {
    // A direct action is based on where the body is now. Don't retry a refusal, resume it after a fight, or replace a tool.
    if ((action.type === "move_to" || action.type === "dig_block" || action.type === "activate_block") && action.direct === true) {
      return await this.sendAction(toModAction(action), action.type, actionTimeout(action), signal, 0);
    }
    const started = Date.now();
    const notes: string[] = [];
    let current = action;
    let resumes = 0;
    let replaced = 0;
    let gathered = 0;
    const pickedUp = new Map<string, number>();
    for (;;) {
      const result = await this.sendAction(toModAction(current), current.type, actionTimeout(current), signal);
      const data = isRecord(result.data) ? result.data : undefined;
      const collected = current.type === "collect_block" && typeof data?.collected === "number" ? data.collected : 0;
      gathered += collected;
      if (current.type === "pick_up_items" && isRecord(data?.pickedUp)) {
        for (const [item, count] of Object.entries(data.pickedUp)) if (typeof count === "number") pickedUp.set(item, (pickedUp.get(item) ?? 0) + count);
      }
      const finish = (final: ActionResult): ActionResult => (notes.length === 0 ? final : withNotes(final, notes, action, gathered, pickedUp));
      if (result.ok || signal?.aborted || Date.now() - started > CARRY_ON_LIMIT_MS) return finish(result);
      const report = data && isRecord(data.guardian) ? data.guardian : undefined;
      const fightWentWell = data?.interruptedBy === "guardian" && typeof report?.outcome === "string" && RESUME_AFTER.has(report.outcome);
      // out of lava or fire: the job was going on where the lava or fire was, so it is not taken up there again by itself
      const hazard = report?.kind === "escape" ? report.hazard : undefined;
      const outOfHeat = hazard === "lava" || hazard === "fire" ? hazard : undefined;
      if (fightWentWell && !outOfHeat && this.habits.carryOnAfterFights && RESUMABLE.has(current.type) && resumes < MAX_RESUMES) {
        resumes++;
        notes.push(`a fight interrupted it (${typeof report?.summary === "string" ? report.summary : "won"}), then it carried on`);
      } else if (
        typeof data?.needTool === "string" &&
        this.habits.replaceWornTools &&
        (current.type === "collect_block" || current.type === "dig_block") &&
        replaced < MAX_TOOL_REPLACEMENTS
      ) {
        const tool = await this.replaceTool(data, signal);
        if (!tool.ok) return finish({ ...result, message: `${result.message ?? "no tool"}; making a new one failed: ${tool.message}` });
        replaced++;
        notes.push(tool.message);
      } else if (fightWentWell && outOfHeat && this.habits.carryOnAfterFights && RESUMABLE.has(current.type)) {
        return finish({ ...result, message: `${result.message ?? "interrupted"} [not carried on: it had to get out of ${outOfHeat} while doing it]` });
      } else {
        return finish(result);
      }
      const next = remainder(current, collected);
      if (!next) return finish({ ok: true, action: action.type, message: `collected all ${gathered}`, data: { collected: gathered } });
      current = next;
    }
  }

  /**
   * Crafts a replacement for a worn-out (or missing) tool from what is carried: stone if there is cobblestone, else wood,
   * iron or diamond only when the block needs it. Makes planks and sticks first if needed; with no crafting table near,
   * puts one down (crafting it from planks if none is carried), uses it and takes it back.
   */
  private async replaceTool(need: Record<string, unknown>, signal?: AbortSignal): Promise<{ ok: boolean; message: string }> {
    const kind = typeof need.needTool === "string" ? need.needTool : "pickaxe";
    const minTier = (TOOL_TIERS as readonly string[]).includes(String(need.minTier)) ? (need.minTier as ToolTier) : "wooden";
    const worn = typeof need.worn === "string" ? need.worn.replace("minecraft:", "") : undefined;
    const heads = kind === "shovel" ? 1 : kind === "hoe" ? 2 : 3;
    const have = await this.carried();
    const total = (test: (id: string) => boolean) => [...have].filter(([id]) => test(id)).reduce((sum, [, count]) => sum + count, 0);
    const stone = total((id) => ["minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:blackstone"].includes(id));
    const planks = total((id) => id.endsWith("_planks"));
    const logs = total((id) => /_(log|stem)$|_wood$|_hyphae$/.test(id));
    const sticks = have.get("minecraft:stick") ?? 0;
    const sticksPlanks = sticks >= 2 ? 0 : 2;
    const affordable: Record<ToolTier, boolean> = {
      stone: stone >= heads && planks + logs * 4 >= sticksPlanks,
      wooden: planks + logs * 4 >= heads + sticksPlanks,
      iron: (have.get("minecraft:iron_ingot") ?? 0) >= heads && planks + logs * 4 >= sticksPlanks,
      diamond: (have.get("minecraft:diamond") ?? 0) >= heads && planks + logs * 4 >= sticksPlanks,
    };
    const rank = (tier: ToolTier) => TOOL_TIERS.indexOf(tier);
    // cheap tiers first; iron or diamonds only go into a tool the block actually needs
    const tier = (["stone", "wooden", "iron", "diamond"] as const).find(
      (candidate) => rank(candidate) >= rank(minTier) && affordable[candidate] && (rank(candidate) <= rank("stone") || rank(candidate) === rank(minTier)),
    );
    if (!tier) {
      return { ok: false, message: `not enough materials for a ${minTier} ${kind} or better (${heads} of the head material and 2 sticks)` };
    }
    const tool = `${tier}_${kind}`;
    const steps: string[] = [];
    const neededPlanks = (tier === "wooden" ? heads : 0) + sticksPlanks;
    if (planks < neededPlanks) {
      const log = [...have.keys()].find((id) => /_(log|stem)$/.test(id));
      if (!log) return { ok: false, message: `no planks or logs for ${tool}` };
      const plankId = log.replace(/^minecraft:(stripped_)?/, "minecraft:").replace(/_(log|stem)$/, "_planks");
      const made = await this.craftNearTable(plankId, Math.ceil((neededPlanks - planks) / 4) * 4, signal);
      if (!made.ok) return { ok: false, message: `crafting planks: ${made.message}` };
      steps.push("planks");
    }
    if (sticks < 2) {
      const made = await this.craftNearTable("minecraft:stick", 4, signal);
      if (!made.ok) return { ok: false, message: `crafting sticks: ${made.message}` };
      steps.push("sticks");
    }
    const made = await this.craftNearTable(`minecraft:${tool}`, 1, signal);
    if (!made.ok) return { ok: false, message: `crafting ${tool}: ${made.message}` };
    if (made.message) steps.push(made.message);
    // into the hand: pathfinding only mines with what is on the hotbar
    await this.sendAction({ type: "equip_item", item: `minecraft:${tool}` }, "equip_item", 10_000, signal);
    const how = steps.length > 0 ? ` (${steps.join(", ")})` : "";
    return { ok: true, message: `the ${worn ?? kind} wore out, so it crafted a ${tool.replace("_", " ")}${how}` };
  }

  /**
   * Crafts with a crafting table if the recipe needs one; with none within reach, puts one down beside the NPC (making
   * it from 4 planks if none is carried), crafts, and takes the table back up.
   */
  private async craftNearTable(item: string, count: number, signal?: AbortSignal): Promise<{ ok: boolean; message?: string }> {
    const craft = () => this.sendAction({ type: "craft_item", item, count, timeoutMs: 60_000 }, "craft_item", 60_000, signal);
    const first = await craft();
    if (first.ok) return { ok: true };
    if (!/needs a crafting table and there is none/.test(first.message ?? "")) return { ok: false, message: first.message ?? "failed" };
    if (((await this.carried()).get("minecraft:crafting_table") ?? 0) === 0) {
      const table = await this.sendAction({ type: "craft_item", item: "minecraft:crafting_table", count: 1, timeoutMs: 30_000 }, "craft_item", 30_000, signal);
      if (!table.ok) return { ok: false, message: `no crafting table near, and making one failed: ${table.message ?? "unknown"}` };
    }
    await this.refreshStatus();
    const me = this.status().position;
    if (!me) return { ok: false, message: "no position to put a crafting table down at" };
    const feet = blockOf(me);
    let spot: { x: number; y: number; z: number } | undefined;
    for (const [dx, dz] of [[1, 0], [-1, 0], [0, 1], [0, -1], [1, 1], [-1, -1], [1, -1], [-1, 1]] as const) {
      const at = { x: feet.x + dx, y: feet.y, z: feet.z + dz };
      const placed = await this.sendAction({ type: "place_block", position: at, item: "minecraft:crafting_table", timeoutMs: 15_000 }, "place_block", 15_000, signal);
      if (placed.ok) {
        spot = at;
        break;
      }
    }
    if (!spot) return { ok: false, message: "no crafting table near, and no room to put one down" };
    const second = await craft();
    // take it back either way: it was put down only for this
    await this.sendAction({ type: "dig_block", position: spot, timeoutMs: 20_000 }, "dig_block", 20_000, signal);
    return second.ok ? { ok: true, message: "put a crafting table down and took it back" } : { ok: false, message: second.message ?? "failed" };
  }

  /** What the NPC carries, by item id. */
  private async carried(): Promise<Map<string, number>> {
    const { inventory } = await this.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 0 });
    const counts = new Map<string, number>();
    for (const item of inventory) counts.set(item.name, (counts.get(item.name) ?? 0) + item.count);
    return counts;
  }

  private async inventoryAction(action: Extract<MinecraftAction, { type: "inventory" | "count_item" }>): Promise<ActionResult> {
    try {
      const { inventory } = await this.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 0 });
      if (action.type === "inventory") {
        const pockets = this.last?.inventory;
        const message = pockets ? `carrying ${inventory.length} stacks; ${pockets.freeSlots} of ${pockets.slots} slots free` : undefined;
        return { ok: true, action: action.type, ...(message ? { message } : {}), data: inventory as unknown as JsonValue };
      }
      const wanted = action.item.trim().toLowerCase();
      const id = itemIdOf(wanted);
      const matching = inventory.filter((item) => item.name === id || item.displayName?.toLowerCase() === wanted);
      const count = matching.reduce((total, item) => total + item.count, 0);
      return { ok: true, action: action.type, data: { item: matching[0]?.name ?? id, count } };
    } catch (error) {
      return { ok: false, action: action.type, message: `pi-agent API unreachable: ${errorMessage(error)}` };
    }
  }

  /**
   * Walk to the player, face them, throw the items toward them and watch the thrown items until someone picks them up.
   * A throw that falls short (down a slope, or back to the bot) is tried once more: pick the items up again, get right
   * next to the player, throw again. If that fails too, Pi is told where the items are.
   */
  private async givePlayerItem(action: Extract<MinecraftAction, { type: "give_player_item" }>, signal?: AbortSignal): Promise<ActionResult> {
    const first = await this.throwToPlayer(action, action.range ?? 2, signal);
    if (first.result.ok || first.missed === undefined || signal?.aborted) return first.result;
    if (first.missed.spot) {
      // walk over the items (they can be picked up 2 s after the throw, long gone by now)
      await this.sendAction({ type: "move_to", position: blockOf(first.missed.spot), range: 0, timeoutMs: 15_000 }, "move_to", 15_000, signal);
      await sleep(1_000, signal).catch(() => {});
    }
    const second = await this.throwToPlayer(action, 1, signal);
    if (second.result.ok || !second.result.message) return second.result;
    return { ...second.result, message: `${second.result.message} (tried twice)` };
  }

  /** One throw; missed says it fell short (and where the items lie, if on the ground) so it is worth another go. */
  private async throwToPlayer(
    action: Extract<MinecraftAction, { type: "give_player_item" }>,
    range: number,
    signal?: AbortSignal,
  ): Promise<{ result: ActionResult; missed?: { spot?: Vec3Like | undefined } }> {
    const fail = (message: string, data?: JsonValue): ActionResult => ({ ok: false, action: action.type, message, ...(data === undefined ? {} : { data }) });
    const done = (result: ActionResult) => ({ result });
    const timeoutMs = actionTimeout(action);
    const went = await this.act({ type: "go_to_player", username: action.username, range, timeoutMs }, signal);
    if (!went.ok) return done(fail(`could not get to ${action.username}: ${went.message ?? "unknown error"}`));
    // aim at their feet: a level throw carries about 3 blocks and sails past a player standing 1-2 blocks away
    const feet = await this.playerFeet(action.username).catch(() => undefined);
    const aim: Record<string, JsonValue> = feet ? { type: "look_at", position: feet } : { type: "look_at", username: action.username };
    const looked = await this.sendAction(aim, "look_at", 5_000, signal);
    if (!looked.ok) return done(fail(`could not face ${action.username}: ${looked.message ?? "unknown error"}`));
    const itemId = itemIdOf(action.item);
    const before = await this.groundItems(itemId).catch(() => undefined);
    const dropped = await this.sendAction(withOptional({ type: "drop_item", item: action.item, timeoutMs }, "count", action.count), "drop_item", timeoutMs, signal);
    if (this.running) await this.refreshStatus();
    if (!dropped.ok) return done(fail(dropped.message ?? "could not drop the items"));
    const total = isRecord(dropped.data) && typeof dropped.data.dropped === "number" ? dropped.data.dropped : undefined;
    const thrownId = isRecord(dropped.data) && typeof dropped.data.item === "string" ? dropped.data.item : itemId;
    const data = { username: action.username, dropped: dropped.data ?? null };
    const what = `${total ?? "the"} ${action.item}`;
    if (!before || total === undefined) return done({ ok: true, action: action.type, message: `threw ${what} to ${action.username}`, data });

    // thrown items wait 2 s before anyone can pick them up; by then step back, so they go to the player, not back to the bot
    const me = this.status().position;
    if (feet && me) {
      // straight back from the player first; on a slope or a ledge that spot may not be walkable, so then aside
      const away = Math.atan2(me.z - feet.z, me.x - feet.x);
      for (const turn of [0, Math.PI / 3, -Math.PI / 3, (2 * Math.PI) / 3, (-2 * Math.PI) / 3]) {
        const back = { x: Math.floor(me.x + Math.cos(away + turn) * 2.5), y: Math.floor(me.y), z: Math.floor(me.z + Math.sin(away + turn) * 2.5) };
        const stepped = await this.sendAction({ type: "move_to", position: back, range: 0.5, timeoutMs: 3_000 }, "move_to", 3_000, signal);
        if (stepped.ok) break;
      }
    }

    const landed = await this.watchThrow(thrownId, before, signal).catch(() => undefined);
    if (!landed) return done({ ok: true, action: action.type, message: `threw ${what} to ${action.username}`, data });
    if (landed.onGround.length > 0) {
      const spot = landed.onGround[0]?.position;
      const where = spot ? ` at ${Math.round(spot.x)} ${Math.round(spot.y)} ${Math.round(spot.z)}` : "";
      return { result: fail(`threw ${what} toward ${action.username}, but nobody picked them up: they are on the ground${where}`, data), missed: { spot } };
    }
    const kept = landed.held - (before.held - total);
    if (kept > 0) {
      return { result: fail(`threw ${what} toward ${action.username}, but they fell short and I picked ${kept} back up; get closer and try again`, data), missed: {} };
    }
    return done({ ok: true, action: action.type, message: `gave ${what} to ${action.username} (picked up)`, data });
  }

  /** Where a visible player stands (the bottom of their hitbox), or undefined. */
  private async playerFeet(username: string): Promise<{ x: number; y: number; z: number } | undefined> {
    const { players } = await this.observe({ radius: 16, maxBlocks: 0, maxEntities: 0, maxPlayers: 32 });
    const position = players.find((player) => player.username.toLowerCase() === username.toLowerCase())?.position;
    return position ? { x: position.x, y: position.y, z: position.z } : undefined;
  }

  /** Dropped item entities of one item near the bot, and how many of that item the bot holds. */
  private async groundItems(itemId: string): Promise<{ entities: SerializedEntity[]; held: number }> {
    const { entities, inventory } = await this.observe({ radius: 16, maxBlocks: 0, maxEntities: 64, maxPlayers: 0 });
    return {
      entities: entities.filter((entity) => entity.type === "item" && entity.item?.name === itemId),
      held: inventory.filter((item) => item.name === itemId).reduce((sum, item) => sum + item.count, 0),
    };
  }

  /**
   * Waits until the items thrown since `before` are gone (someone picked them up) or {@link GIVE_CONFIRM_MS} passes.
   * Thrown items can't be picked up for 2 s of game time, so a short throw lies there for at least that long.
   */
  private async watchThrow(itemId: string, before: { entities: SerializedEntity[] }, signal?: AbortSignal): Promise<{ onGround: SerializedEntity[]; held: number }> {
    const old = new Set(before.entities.map((entity) => entity.id));
    const started = Date.now();
    let seen = false;
    for (;;) {
      const now = await this.groundItems(itemId);
      const thrown = now.entities.filter((entity) => !old.has(entity.id));
      seen ||= thrown.length > 0;
      // the item entities may reach the client a moment after the drop: an empty first look is not a pickup yet
      const settled = seen || Date.now() - started >= GIVE_SPAWN_GRACE_MS;
      if ((thrown.length === 0 && settled) || Date.now() - started >= GIVE_CONFIRM_MS || signal?.aborted) return { onGround: thrown, held: now.held };
      await sleep(GIVE_POLL_MS, signal).catch(() => undefined);
    }
  }

  events(): AsyncIterable<MinecraftEvent> {
    return this.eventQueue;
  }

  shouldForwardChat(event: ChatEvent): boolean {
    if (event.username !== undefined && event.username === this.last?.username) return false;
    if (event.kind === "whisper") return true;
    if (this.options.chatMode === "mentions") return event.addressedToBot;
    return true;
  }

  async sendCancel(): Promise<void> {
    try {
      await this.request("/act", { method: "POST", body: JSON.stringify({ type: "cancel" }) }, 5_000);
    } catch {
      // best effort: the next action will try again
    }
  }

  /**
   * Sends an action, minding the mod's combat reflex. An action refused because the guardian has the body waits for it
   * to finish and is sent again; an action the guardian interrupted fails, after the fight, with how the fight went.
   * Either way Pi's tool call simply takes longer: Pi never acts in the middle of a fight.
   */
  private async sendAction(
    body: Record<string, JsonValue>,
    type: MinecraftActionType,
    timeoutMs: number,
    signal?: AbortSignal,
    busyRetries = GUARDIAN_RETRIES,
  ): Promise<ActionResult> {
    for (let attempt = 0; ; attempt++) {
      const result = await this.sendOnce(body, type, timeoutMs, signal);
      const data = isRecord(result.data) ? result.data : undefined;
      const busy = data?.busy === "guardian";
      const interrupted = data?.interruptedBy === "guardian";
      if ((!busy && !interrupted) || type === "cancel" || signal?.aborted) return result;
      const local = this.waitHere("waiting for the body's fight to end", signal);
      const report = await this.waitForGuardian(local.signal).finally(() => local.end());
      if (local.cancelled()) return { ok: false, action: type, message: `${type} cancelled while the body was ${this.last?.guardian?.doing ?? "fighting"}` };
      if (signal?.aborted) return { ok: false, action: type, message: `${type} aborted` };
      if (busy && attempt < busyRetries) continue;
      const afterwards = report ? ` Afterwards: ${report.summary}.` : "";
      return {
        ok: false,
        action: type,
        message: `${result.message ?? `${type} was interrupted`}.${afterwards}`,
        data: { ...(data as Record<string, JsonValue>), guardian: (report as unknown as JsonValue) ?? null },
      };
    }
  }

  /** Waits (real time) until the guardian is idle; returns how its latest engagement ended. */
  private async waitForGuardian(signal?: AbortSignal): Promise<GuardianReport | undefined> {
    const deadline = Date.now() + GUARDIAN_WAIT_MS;
    for (;;) {
      await this.refreshStatus();
      const guardian = this.last?.guardian;
      if (!this.reachable || !guardian || guardian.state === "idle" || Date.now() >= deadline) return guardian?.last;
      try {
        await sleep(GUARDIAN_POLL_MS, signal);
      } catch {
        return undefined;
      }
    }
  }

  private async sendOnce(
    body: Record<string, JsonValue>,
    type: MinecraftActionType,
    timeoutMs: number,
    signal?: AbortSignal,
  ): Promise<ActionResult> {
    await this.resolveConfig();
    if (signal?.aborted) return { ok: false, action: type, message: `${type} aborted` };
    const controller = new AbortController();
    const onAbort = () => {
      controller.abort();
      if (type !== "cancel") void this.sendCancel();
    };
    signal?.addEventListener("abort", onAbort, { once: true });
    try {
      const response = await this.request("/act", { method: "POST", body: JSON.stringify(body) }, timeoutMs + ACTION_GRACE_MS, controller.signal);
      return toActionResult(type, response);
    } catch (error) {
      if (signal?.aborted) return { ok: false, action: type, message: `${type} aborted` };
      const message = error instanceof HttpError ? error.message : `pi-agent API unreachable: ${errorMessage(error)}`;
      return { ok: false, action: type, message };
    } finally {
      signal?.removeEventListener("abort", onAbort);
    }
  }

  private serverHost(): string {
    const server = this.last?.server;
    if (!server) return this.baseUrl.hostname;
    const colon = server.lastIndexOf(":");
    return colon > 0 && /^\d+$/.test(server.slice(colon + 1)) ? server.slice(0, colon) : server;
  }

  private serverPort(): number {
    const server = this.last?.server;
    if (!server) return Number(this.baseUrl.port || 80);
    const colon = server.lastIndexOf(":");
    return colon > 0 && /^\d+$/.test(server.slice(colon + 1)) ? Number(server.slice(colon + 1)) : 25565;
  }

  private async resolveConfig(): Promise<void> {
    if (this.resolved) return;
    if (this.options.configFile && (this.token === undefined || this.options.url === undefined)) {
      const raw = JSON.parse(await readFile(this.options.configFile, "utf8")) as { port?: unknown; token?: unknown };
      if (this.token === undefined && typeof raw.token === "string") this.token = raw.token;
      if (this.options.url === undefined && typeof raw.port === "number") this.baseUrl = new URL(`http://127.0.0.1:${raw.port}`);
    }
    if (!this.token) {
      throw new Error("No pi-agent token: set PI_AGENT_TOKEN or point PI_AGENT_CONFIG at the mod's config/pi-agent.json");
    }
    this.resolved = true;
  }

  private poll(): Promise<void> {
    this.pollInFlight ??= this.pollOnce().finally(() => {
      this.pollInFlight = undefined;
    });
    return this.pollInFlight;
  }

  /** Waits for any poll already running (it may predate the caller's action), then polls again. */
  private async refreshStatus(): Promise<void> {
    await this.pollInFlight;
    await this.poll();
  }

  private async pollOnce(): Promise<void> {
    try {
      await this.resolveConfig();
      const next = (await this.request("/status", { method: "GET" }, this.options.requestTimeoutMs ?? 10_000)) as ModStatus;
      this.statusArrived(next);
    } catch (error) {
      this.lastError = errorMessage(error);
      if (this.reachable) {
        this.reachable = false;
        this.push({ type: "error", timestamp: Date.now(), message: `pi-agent API unreachable: ${this.lastError}` });
        if (this.last?.connected) this.push({ type: "disconnected", timestamp: Date.now(), reason: "pi-agent API unreachable" });
      }
    }
  }

  private startEventLoop(): void {
    if (this.eventLoop) return;
    this.eventAbort = new AbortController();
    this.eventLoop = this.runEventLoop(this.eventAbort.signal);
  }

  /** Long-polls GET /events and turns the mod's chat and player events into {@link MinecraftEvent}s. */
  private async runEventLoop(signal: AbortSignal): Promise<void> {
    let after: number | undefined;
    const waitMs = this.options.eventWaitMs ?? EVENT_WAIT_MS;
    while (this.running && !signal.aborted) {
      try {
        // the first request only learns the newest sequence number: history from before connecting is skipped
        const page = (await this.request(`/events?after=${after ?? 0}&waitMs=${after === undefined ? 0 : waitMs}`, { method: "GET" }, waitMs + 10_000, signal)) as {
          events?: ModEvent[];
          last?: number;
        };
        if (after !== undefined) {
          for (const event of page.events ?? []) {
            const mapped = this.toMinecraftEvent(event);
            if (mapped) this.push(mapped);
          }
        }
        after = typeof page.last === "number" ? page.last : after ?? 0;
      } catch {
        if (signal.aborted) return;
        await sleep(1_000, signal).catch(() => {});
      }
    }
  }

  private toMinecraftEvent(event: ModEvent): MinecraftEvent | undefined {
    const timestamp = event.timestamp ?? Date.now();
    if (event.type === "chat" && typeof event.message === "string") {
      const kind = event.kind === "whisper" || event.kind === "system" ? event.kind : "public";
      const chat: ChatEvent = {
        type: "chat",
        timestamp,
        kind,
        username: event.username,
        message: event.message,
        addressedToBot: kind === "whisper" || this.isAddressedToBot(event.message),
      };
      if (isRecord(event.speaker) && isRecord(event.speaker.position)) chat.speaker = event.speaker as unknown as SpeakerInfo;
      return chat;
    }
    if ((event.type === "player_joined" || event.type === "player_left") && typeof event.username === "string") {
      return { type: event.type, timestamp, username: event.username };
    }
    if (event.type === "hurt" && typeof event.cause === "string" && typeof event.amount === "number" && typeof event.health === "number") {
      const hurt: MinecraftEvent = { type: "hurt", timestamp, cause: event.cause, amount: event.amount, health: event.health, inFight: event.inFight === true, text: event.text ?? event.cause };
      if (typeof event.by === "string") hurt.by = event.by;
      if (typeof event.fell === "number") hurt.fell = event.fell;
      return hurt;
    }
    if (event.type === "sleep_status" && typeof event.enough === "boolean") {
      const sleep: MinecraftEvent = { type: "sleep_status", timestamp, enough: event.enough };
      if (event.never === true) sleep.never = true;
      if (typeof event.asleep === "number") sleep.asleep = event.asleep;
      if (typeof event.needed === "number") sleep.needed = event.needed;
      if (typeof event.active === "number") sleep.active = event.active;
      return sleep;
    }
    if (event.type === "spawn_bed_gone" && isVec3(event.position)) {
      const gone: MinecraftEvent = { type: "spawn_bed_gone", timestamp, position: event.position };
      if (typeof event.dimension === "string") gone.dimension = event.dimension;
      if (event.byYou === true) gone.byYou = true;
      if (event.slept === false) gone.slept = false;
      if (isVec3(event.worldSpawn)) gone.worldSpawn = event.worldSpawn;
      if (typeof event.worldSpawnDistance === "number") gone.worldSpawnDistance = event.worldSpawnDistance;
      return gone;
    }
    const kind = event.kind === "eat" || event.kind === "escape" ? event.kind : "fight";
    if (event.type === "guardian_started") {
      return { type: event.type, timestamp, kind, reason: event.reason ?? "", health: event.health, interrupted: event.interrupted };
    }
    if (event.type === "guardian_ended") {
      return {
        type: event.type,
        timestamp,
        kind,
        reason: event.reason,
        outcome: event.outcome ?? "stopped",
        summary: event.summary ?? "",
        killed: event.killed,
        health: event.health,
        food: event.food,
        seconds: event.seconds,
      };
    }
    return undefined;
  }

  private isAddressedToBot(message: string): boolean {
    const words = [this.last?.username, ...(this.options.wakeWords ?? [])].filter((word): word is string => Boolean(word));
    const normalized = message.toLowerCase();
    return words.some((word) => normalized.includes(word.toLowerCase()));
  }

  /**
   * Every status the mod sends (a poll, an observation) comes through here, so no change between two snapshots goes
   * unnoticed: whatever took the newer snapshot, the events of what changed are raised.
   */
  private statusArrived(next: ModStatus): void {
    const wasReachable = this.reachable;
    this.reachable = true;
    this.lastError = undefined;
    this.emitChanges(wasReachable ? this.last : undefined, next);
    this.last = next;
  }

  private emitChanges(previous: ModStatus | undefined, next: ModStatus): void {
    const now = Date.now();
    if (next.connected && !previous?.connected) this.push({ type: "connected", timestamp: now });
    if (!next.connected && previous?.connected) this.push({ type: "disconnected", timestamp: now, reason: "client left the server" });
    if (next.spawned && !previous?.spawned) this.push({ type: "spawned", timestamp: now });
    if (!next.spawned || next.health === undefined || next.food === undefined) return;
    if (previous?.health !== next.health || previous?.food !== next.food) {
      this.push({ type: "health", timestamp: now, health: next.health, food: next.food });
    }
    if (previous?.health !== undefined && previous.health > 0 && next.health <= 0) this.push({ type: "death", timestamp: now });
    if (previous?.health !== undefined && previous.health <= 0 && next.health > 0) this.push({ type: "respawned", timestamp: now });
    const changedDimension = this.trackDimension(next, now);
    // nightfall and morning as the game decides them (dark outside is when beds work), and getting into and out of bed;
    // the time in another dimension says nothing about nightfall where the NPC was
    if (!changedDimension && previous?.time && next.time && previous.time.dark !== next.time.dark) {
      this.push({ type: next.time.dark ? "dusk" : "dawn", timestamp: now, day: next.time.day });
    }
    if (previous?.sleeping !== undefined && next.sleeping !== undefined && previous.sleeping !== next.sleeping) {
      this.push({ type: next.sleeping ? "slept" : "woke", timestamp: now, day: next.time?.day, dark: next.time?.dark });
    }
  }

  /**
   * Raises a dimension event when the NPC is in another dimension than in the last snapshot that had one (also across a
   * lost connection), from its last position while alive in the old one. True when it changed.
   */
  private trackDimension(next: ModStatus, now: number): boolean {
    if (!next.dimension) return false;
    const alive = (next.health ?? 0) > 0;
    const place = this.place;
    if (place && place.dimension === next.dimension) {
      if (alive) this.place = { dimension: next.dimension, position: next.position, dead: false };
      else place.dead = true;
      return false;
    }
    this.place = { dimension: next.dimension, position: next.position, dead: !alive };
    if (!place) return false;
    const event: DimensionEvent = { type: "dimension", timestamp: now, from: place.dimension, to: next.dimension };
    if (place.position) event.fromPosition = place.position;
    if (next.position) event.toPosition = next.position;
    // died over there (seen dead, or a death there moments ago when it respawned between two snapshots)
    const death = next.lastDeath;
    const diedThere = death?.dimension === place.dimension && death.secondsAgo !== undefined && death.secondsAgo <= RESPAWN_DEATH_SECONDS;
    if (place.dead || diedThere) event.respawn = true;
    this.push(event);
    return true;
  }

  private push(event: MinecraftEvent): void {
    this.eventQueue.push(event);
  }

  private async waitLocally(action: Extract<MinecraftAction, { type: "wait" }>, signal?: AbortSignal): Promise<ActionResult> {
    const ms = Math.max(0, Math.min(MAX_ACTION_TIMEOUT_MS, action.ms ?? (action.ticks !== undefined ? action.ticks * 50 : 1_000)));
    const local = this.waitHere(`wait of ${seconds(ms)} s`, signal);
    try {
      await sleep(ms, local.signal);
      return { ok: true, action: "wait", message: `Waited ${ms} ms` };
    } catch {
      return { ok: false, action: "wait", message: local.cancelled() ? `wait cancelled after ${seconds(local.elapsed())} of ${seconds(ms)} s` : "wait aborted" };
    } finally {
      local.end();
    }
  }

  /**
   * Waiting the backend does itself while no mod action runs (a wait, a fight the body is busy with): a cancel stops it
   * just as it stops the mod's action, so whatever is waiting returns at once.
   */
  private waitHere(what: string, signal?: AbortSignal): LocalWait {
    const controller = new AbortController();
    const started = Date.now();
    let cancelled = false;
    const entry = {
      what,
      started,
      cancel: () => {
        cancelled = true;
        controller.abort();
      },
    };
    this.localWaits.add(entry);
    return {
      signal: signal ? AbortSignal.any([signal, controller.signal]) : controller.signal,
      cancelled: () => cancelled,
      elapsed: () => Date.now() - started,
      end: () => this.localWaits.delete(entry),
    };
  }

  /** Cancels the mod's action and any waiting here; says what was stopped. */
  private async cancelAll(): Promise<ActionResult> {
    const stopped = [...this.localWaits].map((wait) => {
      wait.cancel();
      return `${wait.what} after ${seconds(Date.now() - wait.started)} s`;
    });
    this.localWaits.clear();
    const result = await this.sendAction({ type: "cancel" }, "cancel", DEFAULT_ACTION_TIMEOUT_MS);
    if (stopped.length === 0) return result;
    const modStopped = result.ok && result.message !== undefined && !/^nothing was running/.test(result.message);
    return { ok: true, action: "cancel", message: `cancelled ${stopped.join(", ")}${modStopped ? `; ${result.message}` : ""}` };
  }

  private async request(path: string, init: RequestInit, timeoutMs: number, signal?: AbortSignal): Promise<unknown> {
    const timeout = AbortSignal.timeout(timeoutMs);
    const response = await this.fetchImpl(new URL(path, this.baseUrl), {
      ...init,
      headers: { authorization: `Bearer ${this.token ?? ""}`, "content-type": "application/json" },
      signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
    });
    const text = await response.text();
    let json: unknown;
    try {
      json = text ? JSON.parse(text) : {};
    } catch {
      throw new HttpError(response.status, `pi-agent answered ${response.status} with non-JSON: ${text.slice(0, 200)}`);
    }
    if (response.status === 401) throw new HttpError(401, "pi-agent rejected the token (401); check PI_AGENT_TOKEN / PI_AGENT_CONFIG");
    if (response.status >= 500) throw new HttpError(response.status, `pi-agent error ${response.status}: ${messageOf(json) ?? text.slice(0, 200)}`);
    if (response.status >= 400 && path !== "/act") throw new HttpError(response.status, `pi-agent ${response.status}: ${messageOf(json) ?? text.slice(0, 200)}`);
    return json;
  }
}

function withOptional(body: Record<string, JsonValue>, key: string, value: number | string | boolean | undefined): Record<string, JsonValue> {
  if (value !== undefined) body[key] = value;
  return body;
}

/** Direct variants use distinct wire types so an older mod refuses them instead of taking the normal action. */
function toModAction(action: MinecraftAction): Record<string, JsonValue> {
  switch (action.type) {
    case "chat":
      return { type: "chat", message: action.message };
    case "move_to":
      return withOptional(
        withOptional(
          withOptional({ type: action.direct === true ? "move_to_direct" : "move_to", position: { ...action.position }, timeoutMs: actionTimeout(action) }, "dig", action.dig ? true : undefined),
          "range",
          action.range === undefined ? undefined : Math.max(MIN_RANGE, action.range),
        ),
        "stepIn",
        action.stepIn ? true : undefined,
      );
    case "go_to_player":
      return withOptional(
        withOptional({ type: "go_to_player", username: action.username, timeoutMs: actionTimeout(action) }, "dig", action.dig ? true : undefined),
        "range",
        action.range === undefined ? undefined : Math.max(MIN_RANGE, action.range),
      );
    case "follow_player":
      return withOptional({ type: "follow_player", username: action.username }, "range", action.range === undefined ? undefined : Math.max(MIN_RANGE, action.range));
    case "find_block":
      return withOptional(
        withOptional(
          withOptional(withOptional({ type: "find_block", block: action.block }, "radius", clamp(action.radius, 1, 512)), "count", clamp(action.count, 1, 64)),
          "exposed",
          action.exposed ? true : undefined,
        ),
        "source",
        action.source ? true : undefined,
      );
    case "dig_block":
      return withOptional(
        { type: action.direct === true ? "dig_block_direct" : "dig_block", position: { ...action.position }, timeoutMs: actionTimeout(action) },
        "pickup",
        action.pickup === false ? false : undefined,
      );
    case "collect_block": {
      const body = withOptional(
        withOptional(withOptional({ type: "collect_block", block: action.block, timeoutMs: actionTimeout(action) }, "count", action.count), "radius", clamp(action.radius, 1, 128)),
        "area",
        action.area,
      );
      if (action.positions?.length) body.positions = action.positions.slice(0, 64).map((position) => blockOf(position));
      if (action.until?.trim()) body.until = action.until.trim();
      return body;
    }
    case "reflex_policy": {
      const body = withOptional(
        withOptional(withOptional(withOptional({ type: "reflex_policy" }, "fleeAtHealth", action.fleeAtHealth), "fleeWhenShotAtHealth", action.fleeWhenShotAtHealth), "fleeFromPackOf", action.fleeFromPackOf),
        "escape",
        action.escape,
      );
      for (const key of ["fleeWhenTwoHitsFromDeath", "torches", "replant", "cleanUpWhenIdle", "defendPlayers", "closeDoors"] as const) {
        if (typeof action[key] === "boolean") body[key] = action[key];
      }
      for (const key of ["unarmedFleeFrom", "unarmedFleeAtHealth", "eatAtFood", "stopWhenHurtAtHealth"] as const) {
        if (typeof action[key] === "number") body[key] = action[key];
      }
      if (action.reset) body.reset = true;
      return body;
    }
    case "survey_area":
      return withOptional(withOptional({ type: "survey_area" }, "radius", clamp(action.radius, 4, 48)), "height", clamp(action.height, 4, 32));
    case "lookup":
      return { type: "lookup", name: action.name };
    case "schematic": {
      const body: Record<string, JsonValue> = { type: "schematic", schematic: action.schematic };
      if (action.rotate) body.rotate = action.rotate;
      if (action.mirror) body.mirror = action.mirror;
      if (action.air) body.air = action.air;
      if (action.at) body.at = blockOf(action.at);
      if (action.layer !== undefined) body.layer = action.layer;
      return body;
    }
    case "area_policy": {
      const body: Record<string, JsonValue> = { type: "area_policy" };
      if (action.areas) body.areas = action.areas.map((area) => ({ ...area, from: blockOf(area.from), to: blockOf(area.to) }) as unknown as Record<string, JsonValue>);
      if (action.onlyMineInMineAreas !== undefined) body.onlyMineInMineAreas = action.onlyMineInMineAreas;
      return body;
    }
    case "look_at": {
      const body: Record<string, JsonValue> = { type: "look_at" };
      if (action.position) body.position = { ...action.position };
      if (action.block) body.block = { ...action.block };
      if (action.username !== undefined) body.username = action.username;
      if (action.entityId !== undefined) body.entityId = action.entityId;
      return body;
    }
    case "equip_item":
      return withOptional({ type: "equip_item", item: action.item }, "destination", action.destination);
    case "place_block":
      return withOptional({ type: "place_block", position: { ...action.position }, timeoutMs: actionTimeout(action) }, "item", action.item);
    case "activate_block":
      return withOptional(
        withOptional({ type: action.direct === true ? "activate_block_direct" : "activate_block", position: { ...action.position }, timeoutMs: actionTimeout(action) }, "item", action.item),
        "face",
        action.face,
      );
    case "use_item": {
      const body = withOptional(withOptional({ type: "use_item", timeoutMs: actionTimeout(action) }, "item", action.item), "holdTicks", clamp(action.holdTicks, 0, 200));
      if (action.lookAt) body.lookAt = { ...action.lookAt };
      else if (action.block) body.block = blockOf(action.block);
      else if (action.entityId !== undefined) body.entityId = action.entityId;
      return body;
    }
    case "interact_entity":
      return withOptional({ type: "interact_entity", entityId: action.entityId, timeoutMs: actionTimeout(action) }, "item", action.item);
    case "trade":
      return withOptional(
        withOptional(withOptional({ type: "trade", entityId: action.entityId, timeoutMs: actionTimeout(action) }, "offer", action.offer), "want", action.want),
        "times",
        clamp(action.times, 1, 64),
      );
    case "fish":
      return withOptional({ type: "fish", timeoutMs: actionTimeout(action) }, "count", clamp(action.count, 1, 64));
    case "smelt": {
      const body = withOptional(
        withOptional({ type: "smelt", item: action.item, timeoutMs: actionTimeout(action) }, "count", clamp(action.count, 1, 64)),
        "fuel",
        action.fuel,
      );
      if (action.position) body.position = blockOf(action.position);
      if (action.radius !== undefined) body.radius = clamp(action.radius, 1, 64) ?? 32;
      if (action.wait !== undefined) body.wait = action.wait;
      return body;
    }
    case "build": {
      const body: Record<string, JsonValue> = { type: "build", timeoutMs: actionTimeout(action) };
      if (action.job || action.parts) {
        if (action.job) body.job = true;
        if (action.parts) body.parts = action.parts as unknown as JsonValue;
        if (action.limit !== undefined) body.limit = clamp(action.limit, 1, 512) ?? 64;
      } else {
        body.blocks = (action.blocks ?? []).map((entry) => ({ ...blockOf(entry), block: entry.block }));
      }
      if (action.onlyEmpty) body.onlyEmpty = true;
      if (action.followGround) body.followGround = true;
      if (action.preview) body.preview = true;
      return body;
    }
    case "job": {
      const body = withOptional({ type: "job", mode: action.mode }, "name", action.name);
      if (action.from && action.to) {
        body.from = blockOf(action.from);
        body.to = blockOf(action.to);
      }
      if (action.plan?.length) body.plan = action.plan as unknown as JsonValue;
      return body;
    }
    case "changes": {
      const body = withOptional(withOptional(withOptional({ type: "changes" }, "radius", clamp(action.radius, 1, 512)), "job", action.job), "minutes", clamp(action.minutes, 1, 100_000));
      if (action.from && action.to) {
        body.from = blockOf(action.from);
        body.to = blockOf(action.to);
      }
      return body;
    }
    case "undo": {
      const body = withOptional(
        withOptional(withOptional({ type: "undo", timeoutMs: actionTimeout(action) }, "radius", clamp(action.radius, 1, 128)), "job", action.job),
        "what",
        action.what,
      );
      if (action.from && action.to) {
        body.from = blockOf(action.from);
        body.to = blockOf(action.to);
      }
      if (action.preview) body.preview = true;
      return body;
    }
    case "view": {
      const body: Record<string, JsonValue> = { type: "view" };
      if (action.mode) body.mode = action.mode;
      if (action.yaw !== undefined) body.yaw = action.yaw;
      if (action.pitch !== undefined) body.pitch = Math.max(-90, Math.min(90, action.pitch));
      if (action.at) body.at = blockOf(action.at);
      if (action.from) body.from = blockOf(action.from);
      if (action.to) body.to = blockOf(action.to);
      if (action.fov !== undefined) body.fov = clamp(action.fov, 30, 110) ?? 70;
      if (action.distance !== undefined) body.distance = clamp(action.distance, 8, 96) ?? 48;
      if (action.bottom !== undefined) body.bottom = Math.floor(action.bottom);
      if (action.top !== undefined) body.top = Math.floor(action.top);
      if (action.marks === false) body.marks = false;
      if (action.width !== undefined) body.width = clamp(action.width, 16, 384) ?? 384;
      if (action.height !== undefined) body.height = clamp(action.height, 9, 216) ?? 216;
      if (action.steady) body.steady = true;
      return body;
    }
    case "map":
      return withOptional(withOptional({ type: "map" }, "radius", clamp(action.radius, 8, 64)), "mode", action.mode);
    case "inventory_policy": {
      const body: Record<string, JsonValue> = { type: "inventory_policy" };
      if (action.rules) body.rules = action.rules.map((rule) => ({ ...rule }) as Record<string, JsonValue>);
      if (action.tidyAt !== undefined) body.tidyAt = clamp(action.tidyAt, 0, 30) ?? 2;
      if (action.autoTidy !== undefined) body.autoTidy = action.autoTidy;
      if (action.reset) body.reset = true;
      return body;
    }
    case "tidy_inventory": {
      const body: Record<string, JsonValue> = { type: "tidy_inventory", timeoutMs: actionTimeout(action) };
      if (action.chest) body.chest = blockOf(action.chest);
      if (action.keep?.length) body.keep = [...action.keep];
      return body;
    }
    case "pick_up_items": {
      const body = withOptional({ type: "pick_up_items", timeoutMs: actionTimeout(action) }, "radius", clamp(action.radius, 1, 32));
      if (action.position) body.position = blockOf(action.position);
      if (action.items?.length) body.items = [...action.items];
      if (action.dig) body.dig = true;
      return body;
    }
    case "clean_up":
      return withOptional({ type: "clean_up", timeoutMs: actionTimeout(action) }, "radius", clamp(action.radius, 1, 64));
    case "container_contents":
      return { type: action.type, position: { ...action.position }, timeoutMs: actionTimeout(action) };
    case "drop_item":
      return withOptional({ type: "drop_item", item: action.item, timeoutMs: actionTimeout(action) }, "count", action.count);
    case "drop_inventory":
      return withOptional({ type: "drop_inventory", timeoutMs: actionTimeout(action) }, "item", action.item);
    case "find_container":
      return withOptional(withOptional(withOptional({ type: "find_container" }, "container", action.container), "radius", clamp(action.radius, 1, 128)), "count", clamp(action.count, 1, 64));
    case "deposit_item":
    case "withdraw_item": {
      const body = withOptional({ type: action.type, position: { ...action.position }, item: action.item, timeoutMs: actionTimeout(action) }, "count", action.count);
      if (action.keep?.length) body.keep = [...action.keep];
      return body;
    }
    case "craft_item": {
      const body = withOptional(withOptional({ type: "craft_item", item: action.item, timeoutMs: actionTimeout(action) }, "count", action.count), "radius", clamp(action.radius, 1, 64));
      if (action.useCraftingTable !== undefined) body.useCraftingTable = action.useCraftingTable;
      return body;
    }
    case "eat":
      return withOptional({ type: "eat", timeoutMs: actionTimeout(action) }, "item", action.item);
    case "attack_entity": {
      const body = withOptional({ type: "attack_entity", entityId: action.entityId, timeoutMs: actionTimeout(action) }, "maxHits", action.maxHits);
      if (action.chase !== undefined) body.chase = action.chase;
      return body;
    }
    case "connect":
      return { type: "connect", server: action.server };
    default:
      return { type: action.type };
  }
}

/** The same job with what is left of it: collect_block for the rest of its count (none left: undefined). */
function remainder(action: MinecraftAction, collected: number): MinecraftAction | undefined {
  if (action.type !== "collect_block") return action;
  const left = (action.count ?? 1) - collected;
  return left > 0 ? { ...action, count: left } : undefined;
}

/** A job's final result with what happened along the way (fights it carried on after, tools it replaced). */
function withNotes(result: ActionResult, notes: string[], original: MinecraftAction, gathered: number, pickedUp: ReadonlyMap<string, number>): ActionResult {
  let message = result.message ?? (result.ok ? "done" : "failed");
  const data: Record<string, JsonValue> = isRecord(result.data) ? { ...(result.data as Record<string, JsonValue>) } : {};
  if (original.type === "collect_block") {
    message += `; ${gathered} of ${original.count ?? 1} in all`;
    data.collected = gathered;
  }
  if (original.type === "pick_up_items" && pickedUp.size > 0) {
    // each try reports only its own pickups: the whole job's are what the agent counts on
    message += `; picked up ${[...pickedUp].map(([item, count]) => `${count} ${item.replace("minecraft:", "")}`).join(", ")} in all`;
    data.pickedUpInAll = Object.fromEntries(pickedUp);
  }
  data.carriedOn = [...notes];
  return { ...result, action: original.type, message: `${message} [${notes.join("; ")}]`, data };
}

/** Search limits (radius, how many results) are capped to what the mod allows; a larger ask still gets an answer. */
/** oak log, oak_log and minecraft:oak_log all mean minecraft:oak_log. */
function blockOf(position: Vec3Like): { x: number; y: number; z: number } {
  return { x: Math.floor(position.x), y: Math.floor(position.y), z: Math.floor(position.z) };
}

function itemIdOf(name: string): string {
  const id = name.trim().toLowerCase().replace(/ /g, "_");
  return id.includes(":") ? id : `minecraft:${id}`;
}

function clamp(value: number | undefined, min: number, max: number): number | undefined {
  return value === undefined || !Number.isFinite(value) ? undefined : Math.min(max, Math.max(min, Math.round(value)));
}

/** Collecting takes time per block: a timeout shorter than this per block (or no timeout) is raised to it. */
const COLLECT_MS_PER_BLOCK = 6_000;
const LOG_COLLECT_MIN_MS = 120_000;
const SMELT_MS_PER_ITEM = 10_500;
const BUILD_MS_PER_BLOCK = 2_000;

function actionTimeout(action: MinecraftAction): number {
  const fallback = DEFAULT_TIMEOUTS[action.type] ?? DEFAULT_ACTION_TIMEOUT_MS;
  let requested = "timeoutMs" in action && typeof action.timeoutMs === "number" ? action.timeoutMs : fallback;
  if (action.type === "collect_block") {
    requested = Math.max(requested, (action.count ?? 1) * COLLECT_MS_PER_BLOCK);
    // logs come a whole tree at a time, maybe climbing up a tall one and taking the pillar down again
    if (/_(log|stem)$|#(minecraft:)?(\w+_)?(logs|stems)/.test(action.block)) requested = Math.max(requested, LOG_COLLECT_MIN_MS);
  } else if (action.type === "smelt") {
    // a furnace takes 10 s an item, plus the walk there and back
    requested = Math.max(requested, (action.count ?? 1) * SMELT_MS_PER_ITEM + 30_000);
  } else if (action.type === "build") {
    // a plan's worker digs its way to each spot, as collecting does; a plain build places
    requested = Math.max(requested, action.job || action.parts ? (action.limit ?? 64) * COLLECT_MS_PER_BLOCK : (action.blocks?.length ?? 0) * BUILD_MS_PER_BLOCK + 30_000);
  } else if (action.type === "fish") {
    requested = Math.max(requested, (action.count ?? 1) * 45_000);
  }
  return Math.max(1, Math.min(MAX_ACTION_TIMEOUT_MS, Math.round(requested)));
}

function toActionResult(type: MinecraftActionType, response: unknown): ActionResult {
  if (!isRecord(response) || typeof response.ok !== "boolean") {
    return { ok: false, action: type, message: `unexpected answer from pi-agent: ${JSON.stringify(response).slice(0, 200)}` };
  }
  const result: ActionResult = { ok: response.ok, action: type };
  if (typeof response.message === "string") result.message = response.message;
  if (response.data !== undefined) result.data = response.data as JsonValue;
  return result;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isVec3(value: unknown): value is Vec3Like {
  return isRecord(value) && typeof value.x === "number" && typeof value.y === "number" && typeof value.z === "number";
}

function messageOf(json: unknown): string | undefined {
  return isRecord(json) && typeof json.message === "string" ? json.message : undefined;
}

function errorMessage(error: unknown): string {
  if (error instanceof Error) {
    const cause = (error as { cause?: unknown }).cause;
    return cause instanceof Error ? `${error.message} (${cause.message})` : error.message;
  }
  return String(error);
}

/** Seconds for messages: whole ("13"), or tenths under a second ("0.4"). */
function seconds(ms: number): string {
  return ms < 1_000 ? (Math.round(ms / 100) / 10).toString() : Math.round(ms / 1_000).toString();
}

interface LocalWait {
  signal: AbortSignal;
  cancelled(): boolean;
  elapsed(): number;
  end(): void;
}

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(new Error("aborted"));
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(new Error("aborted"));
    };
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}
