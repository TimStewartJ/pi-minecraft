import { readFile } from "node:fs/promises";
import type { MinecraftBackend } from "../backend/types.js";
import type { Observation } from "../protocol/types.js";
import type { ActivityFeed } from "./activity.js";
import type { AreaStore } from "./areas.js";
import type { CrossingStore } from "./dimensions.js";
import { evaluate, type GoalStore } from "./goals.js";
import { summarizePrompt } from "./chat-prompts.js";
import { describeCall } from "./describe-call.js";
import { jobBrief } from "./job-progress.js";
import type { NpcMemory } from "./memory.js";

/** The page: one self-contained file beside the code (ui/dashboard.html), read on each load so it can be edited live. */
export const DASHBOARD_PAGE = new URL("../../ui/dashboard.html", import.meta.url);

const OBSERVE_CACHE_MS = 2_000;
const MAP_CACHE_MS = 3_000;
const MAX_MAP_RADIUS = 64;
/** Minecraft yaw for a compass direction (0 faces south, 90 west). */
const COMPASS_YAW: Record<string, number> = { south: 0, west: 90, north: 180, east: -90 };

export interface DashboardSession {
  readonly isStreaming: boolean;
  readonly model?: { id: string } | undefined;
  readonly thinkingLevel?: string | undefined;
  getSessionStats(): { toolCalls: number; assistantMessages?: number; tokens: { total: number }; cost: number };
  getContextUsage(): { tokens: number | null; contextWindow: number } | undefined;
  getSteeringMessages(): readonly string[];
  getFollowUpMessages(): readonly string[];
}

export interface DashboardDependencies {
  backend: MinecraftBackend;
  session: DashboardSession;
  queue: { status(): { queued: number; running: boolean; suspended: boolean } };
  feed: ActivityFeed;
  router?: { snapshot(): { task?: string | undefined; activity?: { tool: string; args: unknown; startedAt: number } | undefined } } | undefined;
  areas?: AreaStore | undefined;
  crossings?: CrossingStore | undefined;
  /** Its goals, if it keeps any. */
  goals?: GoalStore | undefined;
  memory?: NpcMemory | undefined;
  personality?: string | undefined;
  /** Context tokens at which older turns are summarised (the runner's budget). */
  contextBudget?: number | undefined;
  now?: () => number;
}

/** What the dashboard and the console read: GET /api/state. */
export type DashboardState = Awaited<ReturnType<Dashboard["state"]>>;

/** What the dashboard shows, read in one go: the body, the mind, what it is doing now, what it knows, and what happened. */
export class Dashboard {
  private observed: { at: number; value: Observation | undefined } | undefined;
  private maps = new Map<string, { at: number; png: Buffer }>();

  constructor(private readonly deps: DashboardDependencies) {}

  private now(): number {
    return this.deps.now?.() ?? Date.now();
  }

  async page(): Promise<string> {
    return await readFile(DASHBOARD_PAGE, "utf8");
  }

  async state() {
    const { backend, session, queue, feed, router, areas, memory } = this.deps;
    const status = backend.status();
    const observation = status.spawned ? await this.observe() : undefined;
    const stats = session.getSessionStats();
    const context = session.getContextUsage();
    const snapshot = router?.snapshot() ?? {};
    const queued = queue.status();
    const inventory = new Map<string, number>();
    for (const item of observation?.inventory ?? []) {
      const name = item.name.replace(/^minecraft:/, "");
      inventory.set(name, (inventory.get(name) ?? 0) + item.count);
    }
    return {
      at: this.now(),
      npc: { name: status.username ?? "npc", personality: this.deps.personality ?? null },
      world: {
        connected: status.connected,
        spawned: status.spawned,
        server: status.port === 25565 ? status.host : `${status.host}:${status.port}`,
        game: observation?.game ?? null,
        players: (observation?.players ?? [])
          .filter((player) => player.username !== status.username)
          .map((player) => ({ name: player.username, distance: player.distance ?? null, sleeping: player.sleeping ?? false })),
      },
      body: {
        health: status.health ?? null,
        food: status.food ?? null,
        held: status.heldItem?.replace(/^minecraft:/, "") ?? null,
        position: status.position ?? null,
        dimension: status.dimension ?? null,
        light: status.light ?? null,
        time: status.time ?? null,
        sleeping: status.sleeping ?? false,
        guardian: status.guardian ? { state: status.guardian.state, doing: status.guardian.doing ?? null } : null,
        slots: status.inventory ? { free: status.inventory.freeSlots, total: status.inventory.slots } : null,
        standingIn: status.areas?.standingIn ?? null,
        /** The open job and how far it is toward its plan, if it has one. */
        job: jobBrief(status.changes),
        lastDeath: status.lastDeath ?? null,
        error: status.lastError ?? null,
      },
      mind: {
        busy: session.isStreaming || queued.running,
        model: session.model?.id ?? null,
        thinking: session.thinkingLevel ?? null,
        context: context?.tokens ?? null,
        contextBudget: this.deps.contextBudget ?? context?.contextWindow ?? null,
        /** Model responses so far (each one a step: one request to the model). */
        steps: stats.assistantMessages ?? null,
        toolCalls: stats.toolCalls,
        tokens: stats.tokens.total,
        cost: stats.cost,
        waiting: queued.queued + session.getSteeringMessages().length + session.getFollowUpMessages().length,
        paused: queued.suspended,
      },
      now: {
        task: snapshot.task ? summarizePrompt(snapshot.task) : null,
        action: snapshot.activity
          ? {
              tool: snapshot.activity.tool.replace(/^minecraft_/, ""),
              label: describeCall(snapshot.activity.tool, snapshot.activity.args as never).label,
              brief: describeCall(snapshot.activity.tool, snapshot.activity.args as never).detail,
              seconds: Math.round((this.now() - snapshot.activity.startedAt) / 1000),
            }
          : null,
      },
      inventory: [...inventory].map(([name, count]) => ({ name, count })).sort((a, b) => b.count - a.count),
      areas: areas?.get().areas ?? [],
      crossings: this.deps.crossings?.list() ?? [],
      goal: this.goal({ inventory: observation?.inventory, dimension: status.dimension, position: status.position }),
      notes: memory?.list().map((note) => ({ key: note.key, text: note.text, updated: note.updated })) ?? [],
      feed: feed.list(),
    };
  }

  /** The goal being worked on (or the first active one): how far, the next step and its check measured now, the spend. */
  private goal(facts: Parameters<typeof evaluate>[1]) {
    const store = this.deps.goals;
    if (!store) return null;
    const goal = store.focused() ?? store.list().find((entry) => entry.status === "active");
    if (!goal) return null;
    const nextIndex = goal.steps.findIndex((step) => step.status === "open");
    const next = nextIndex >= 0 ? goal.steps[nextIndex] : undefined;
    return {
      name: goal.name,
      text: goal.text,
      done: goal.steps.filter((step) => step.status === "done").length,
      steps: goal.steps.length,
      next: next ? { n: nextIndex + 1, text: next.text, check: next.check ? evaluate(next.check, facts).now : null } : null,
      spent: goal.spent,
      limit: goal.limit ?? null,
    };
  }

  /**
   * What the NPC sees from its eyes (the same picture minecraft_view gives the agent), as PNG with what the mod says
   * about it. `towards`: a compass direction, up or down; otherwise the way it faces now.
   */
  async view(towards?: string, size: { width?: number; height?: number; steady?: boolean } = {}): Promise<{ png: Buffer; caption: string; renderMs?: number } | undefined> {
    if (!this.deps.backend.status().spawned) return undefined;
    const yaw = towards ? COMPASS_YAW[towards] : undefined;
    const pitch = towards === "up" ? -60 : towards === "down" ? 60 : towards && yaw !== undefined ? 0 : undefined;
    const result = await this.deps.backend.act({
      type: "view",
      mode: "look",
      marks: false,
      ...(yaw !== undefined ? { yaw } : {}),
      ...(pitch !== undefined ? { pitch } : {}),
      ...(size.width ? { width: size.width } : {}),
      ...(size.height ? { height: size.height } : {}),
      ...(size.steady && !towards ? { steady: true } : {}),
    });
    const image = result.ok && typeof result.data === "object" && result.data !== null && !Array.isArray(result.data) ? result.data.image : undefined;
    if (typeof image !== "string") return undefined;
    const data = result.data as Record<string, unknown>;
    return { png: Buffer.from(image, "base64"), caption: result.message ?? "", ...(typeof data.renderMs === "number" ? { renderMs: data.renderMs } : {}) };
  }

  /** The NPC's map of the land around it (the same picture minecraft_map gives the agent), as PNG. */
  async map(radius: number, mode: string): Promise<Buffer | undefined> {
    if (!this.deps.backend.status().spawned) return undefined;
    const r = Math.max(8, Math.min(MAX_MAP_RADIUS, Math.round(radius) || 32));
    const m = mode === "ground" || mode === "height" ? mode : "surface";
    const key = `${r}:${m}`;
    const cached = this.maps.get(key);
    if (cached && this.now() - cached.at < MAP_CACHE_MS) return cached.png;
    const result = await this.deps.backend.act({ type: "map", radius: r, mode: m });
    const image = result.ok && typeof result.data === "object" && result.data !== null && !Array.isArray(result.data) ? result.data.image : undefined;
    if (typeof image !== "string") return undefined;
    const png = Buffer.from(image, "base64");
    this.maps.set(key, { at: this.now(), png });
    return png;
  }

  private async observe(): Promise<Observation | undefined> {
    if (this.observed && this.now() - this.observed.at < OBSERVE_CACHE_MS) return this.observed.value;
    let value: Observation | undefined;
    try {
      value = await this.deps.backend.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 16 });
    } catch {
      value = this.observed?.value;
    }
    this.observed = { at: this.now(), value };
    return value;
  }
}
