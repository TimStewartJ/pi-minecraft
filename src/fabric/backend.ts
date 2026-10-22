import { readFile } from "node:fs/promises";
import { AsyncQueue } from "../bridge/async-queue.js";
import type { ChatEvent, MinecraftActionType, MinecraftBackend, SurvivalBody, SurvivalSnapshot, SurvivalThreat } from "../backend/types.js";
import type {
  ActionResult,
  JsonValue,
  MinecraftAction,
  MinecraftEvent,
  NpcStatus,
  Observation,
  ObservationRequest,
  Vec3Like,
} from "../protocol/types.js";

export const DEFAULT_FABRIC_URL = "http://127.0.0.1:3335";

/** Action types the pi-agent mod (or this backend locally, for `wait`) can perform today. */
export const FABRIC_SUPPORTED_ACTIONS: ReadonlySet<MinecraftActionType> = new Set<MinecraftActionType>(["move_to", "dig_block", "cancel", "wait"]);

const MOD_ACTIONS: ReadonlySet<MinecraftActionType> = new Set<MinecraftActionType>(["move_to", "dig_block", "cancel"]);
const DEFAULT_ACTION_TIMEOUT_MS = 30_000;
const MAX_ACTION_TIMEOUT_MS = 300_000;
const ACTION_GRACE_MS = 10_000;
const MIN_MOVE_RANGE = 0.5;

const OBSERVATION_NOTES = [
  "Fabric backend: only status fields (position, health, food, game mode) are reported so far.",
  "Inventory, players, entities and nearby blocks are not reported yet; empty lists here do not mean there are none.",
];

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
  gameMode?: string;
  currentAction?: string;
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
 * {@link MinecraftBackend} over the pi-agent Fabric mod's localhost API: the NPC is a real Minecraft client (usually
 * headless, launched separately), so any Minecraft version the mod is built for works. Status is polled; status
 * changes become events.
 */
export class FabricBackend implements MinecraftBackend {
  readonly kind = "fabric" as const;
  readonly survivalBody: SurvivalBody;

  private readonly eventQueue = new AsyncQueue<MinecraftEvent>();
  private readonly fetchImpl: typeof fetch;
  private baseUrl: URL;
  private token: string | undefined;
  private poller: NodeJS.Timeout | undefined;
  private polling = false;
  private resolved = false;
  private last: ModStatus | undefined;
  private reachable = false;
  private lastError: string | undefined;

  constructor(private readonly options: FabricBackendOptions = {}) {
    this.fetchImpl = options.fetch ?? fetch;
    this.baseUrl = new URL(options.url ?? DEFAULT_FABRIC_URL);
    this.token = options.token;
    this.survivalBody = new FabricSurvivalBody(this);
  }

  async connect(): Promise<void> {
    await this.resolveConfig();
    if (!this.poller) {
      this.poller = setInterval(() => void this.poll(), this.options.pollIntervalMs ?? 1_000);
      this.poller.unref?.();
    }
    const deadline = Date.now() + (this.options.connectTimeoutMs ?? 180_000);
    while (Date.now() < deadline) {
      await this.poll();
      if (this.last?.spawned) return;
      await sleep(Math.min(1_000, this.options.pollIntervalMs ?? 1_000));
    }
    throw new Error(
      `pi-agent client at ${this.baseUrl.origin} did not report a spawned player within ${this.options.connectTimeoutMs ?? 180_000} ms` +
        (this.lastError ? ` (last error: ${this.lastError})` : ""),
    );
  }

  async shutdown(): Promise<void> {
    if (this.poller) clearInterval(this.poller);
    this.poller = undefined;
    this.eventQueue.close();
  }

  status(): NpcStatus {
    const status: NpcStatus = {
      connected: this.reachable && this.last?.connected === true,
      spawned: this.reachable && this.last?.spawned === true,
      host: this.baseUrl.hostname,
      port: Number(this.baseUrl.port || 80),
    };
    if (this.last?.username !== undefined) status.username = this.last.username;
    if (this.last?.version !== undefined) status.version = this.last.version;
    if (this.last?.health !== undefined) status.health = this.last.health;
    if (this.last?.food !== undefined) status.food = this.last.food;
    if (this.last?.position !== undefined) status.position = this.last.position;
    if (this.lastError !== undefined) status.lastError = this.lastError;
    return status;
  }

  /** The game mode from the latest status, which {@link NpcStatus} has no field for. */
  gameMode(): string | undefined {
    return this.last?.gameMode;
  }

  async observe(_request?: ObservationRequest): Promise<Observation> {
    await this.poll();
    const observation: Observation = {
      status: this.status(),
      inventory: [],
      players: [],
      entities: [],
      nearbyBlocks: [],
      notes: OBSERVATION_NOTES,
    };
    if (this.last?.gameMode !== undefined) observation.game = { gameMode: this.last.gameMode };
    return observation;
  }

  supports(type: MinecraftActionType): boolean {
    return FABRIC_SUPPORTED_ACTIONS.has(type);
  }

  async act(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult> {
    if (!this.supports(action.type)) {
      return { ok: false, action: action.type, message: `${action.type} is not supported by the Fabric backend yet` };
    }
    if (action.type === "wait") return await this.waitLocally(action, signal);
    if (!MOD_ACTIONS.has(action.type)) return { ok: false, action: action.type, message: `${action.type} has no mod mapping` };

    await this.resolveConfig();
    const body = toModAction(action);
    const timeoutMs = actionTimeout(action);
    const controller = new AbortController();
    const onAbort = () => {
      controller.abort();
      if (action.type !== "cancel") void this.sendCancel();
    };
    if (signal?.aborted) return { ok: false, action: action.type, message: `${action.type} aborted` };
    signal?.addEventListener("abort", onAbort, { once: true });
    try {
      const response = await this.request("/act", { method: "POST", body: JSON.stringify(body) }, timeoutMs + ACTION_GRACE_MS, controller.signal);
      return toActionResult(action.type, response);
    } catch (error) {
      if (signal?.aborted) return { ok: false, action: action.type, message: `${action.type} aborted` };
      const message = error instanceof HttpError ? error.message : `pi-agent API unreachable: ${errorMessage(error)}`;
      return { ok: false, action: action.type, message };
    } finally {
      signal?.removeEventListener("abort", onAbort);
    }
  }

  events(): AsyncIterable<MinecraftEvent> {
    return this.eventQueue;
  }

  shouldForwardChat(_event: ChatEvent): boolean {
    // the mod does not report chat yet, so no chat events reach this
    return false;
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

  private async poll(): Promise<void> {
    if (this.polling) return;
    this.polling = true;
    try {
      await this.resolveConfig();
      const next = (await this.request("/status", { method: "GET" }, this.options.requestTimeoutMs ?? 10_000)) as ModStatus;
      const wasReachable = this.reachable;
      this.reachable = true;
      this.lastError = undefined;
      this.emitChanges(wasReachable ? this.last : undefined, next);
      this.last = next;
    } catch (error) {
      this.lastError = errorMessage(error);
      if (this.reachable) {
        this.reachable = false;
        this.push({ type: "error", timestamp: Date.now(), message: `pi-agent API unreachable: ${this.lastError}` });
        if (this.last?.connected) this.push({ type: "disconnected", timestamp: Date.now(), reason: "pi-agent API unreachable" });
      }
    } finally {
      this.polling = false;
    }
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
  }

  private push(event: MinecraftEvent): void {
    this.eventQueue.push(event);
  }

  private async waitLocally(action: Extract<MinecraftAction, { type: "wait" }>, signal?: AbortSignal): Promise<ActionResult> {
    const ms = Math.max(0, Math.min(MAX_ACTION_TIMEOUT_MS, action.ms ?? (action.ticks !== undefined ? action.ticks * 50 : 1_000)));
    try {
      await sleep(ms, signal);
      return { ok: true, action: "wait", message: `Waited ${ms} ms` };
    } catch {
      return { ok: false, action: "wait", message: "wait aborted" };
    }
  }

  async sendCancel(): Promise<void> {
    try {
      await this.request("/act", { method: "POST", body: JSON.stringify({ type: "cancel" }) }, 5_000);
    } catch {
      // best effort: the next action or the watchdog will try again
    }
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

/** Survival senses from the mod's status. Reflexes (eating, fighting, retreating) arrive with the mod's next actions. */
class FabricSurvivalBody implements SurvivalBody {
  constructor(private readonly backend: FabricBackend) {}

  snapshot(_hostileRadius: number): SurvivalSnapshot {
    const status = this.backend.status();
    return {
      gameMode: status.spawned ? this.backend.gameMode() : undefined,
      health: status.health ?? 20,
      food: status.food ?? 20,
      threats: [],
    };
  }

  async eatBestFood(): Promise<string | undefined> {
    return undefined;
  }

  async meleeDefend(_threat: SurvivalThreat): Promise<number> {
    return 0;
  }

  async retreatFrom(_threat: SurvivalThreat, _ticks: number): Promise<boolean> {
    return false;
  }

  stopMovement(): void {
    void this.backend.sendCancel();
  }
}

function toModAction(action: MinecraftAction): Record<string, JsonValue> {
  switch (action.type) {
    case "move_to": {
      const body: Record<string, JsonValue> = { type: "move_to", position: { ...action.position }, timeoutMs: actionTimeout(action) };
      if (action.range !== undefined) body.range = Math.max(MIN_MOVE_RANGE, action.range);
      return body;
    }
    case "dig_block":
      return { type: "dig_block", position: { ...action.position }, timeoutMs: actionTimeout(action) };
    default:
      return { type: action.type };
  }
}

function actionTimeout(action: MinecraftAction): number {
  const requested = "timeoutMs" in action && typeof action.timeoutMs === "number" ? action.timeoutMs : DEFAULT_ACTION_TIMEOUT_MS;
  return Math.max(1, Math.min(MAX_ACTION_TIMEOUT_MS, Math.round(requested)));
}

function toActionResult(type: MinecraftActionType, response: unknown): ActionResult {
  if (typeof response !== "object" || response === null || typeof (response as { ok?: unknown }).ok !== "boolean") {
    return { ok: false, action: type, message: `unexpected answer from pi-agent: ${JSON.stringify(response).slice(0, 200)}` };
  }
  const raw = response as { ok: boolean; message?: unknown; data?: unknown };
  const result: ActionResult = { ok: raw.ok, action: type };
  if (typeof raw.message === "string") result.message = raw.message;
  if (raw.data !== undefined) result.data = raw.data as JsonValue;
  return result;
}

function messageOf(json: unknown): string | undefined {
  return typeof json === "object" && json !== null && typeof (json as { message?: unknown }).message === "string"
    ? (json as { message: string }).message
    : undefined;
}

function errorMessage(error: unknown): string {
  if (error instanceof Error) {
    const cause = (error as { cause?: unknown }).cause;
    return cause instanceof Error ? `${error.message} (${cause.message})` : error.message;
  }
  return String(error);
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
