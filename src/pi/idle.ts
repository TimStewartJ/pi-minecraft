import type { MinecraftBackend } from "../backend/types.js";
import type { NpcStatus } from "../protocol/types.js";
import { requester } from "./chat-prompts.js";
import { openJobLine } from "./job-progress.js";
import type { NpcLogger } from "./logger.js";

/** A request a player (or someone outside the game) made of the NPC. */
export interface IdleRequest {
  from?: string | undefined;
  text: string;
  at: number;
}

export interface IdleWatchDependencies {
  backend: Pick<MinecraftBackend, "status">;
  session: { readonly isStreaming: boolean };
  /** Prompts for an idle agent; a reminder is a notice, not a request. */
  queue: { enqueue(prompt: string, options?: { notice?: boolean; key?: string }): void; status(): { queued: number; running: boolean } };
  logger: NpcLogger;
  /** The latest requests, oldest first. */
  requests: () => IdleRequest[];
  /** Its goal's progress in one line, if it has one. */
  goal?: () => string | undefined;
  /** What the agent last said or wrote, if anything. */
  lastWords?: () => string | undefined;
  /** Its recent deaths, if any (where, how, how often). */
  deaths?: () => string | undefined;
  /** Repeated sightings of the same nearby hostile mobs, if any. */
  lingering?: () => string | undefined;
  /** Who else is online, in a line (looked up when a reminder is written). */
  players?: () => Promise<string | undefined>;
  now?: () => number;
  /** Idle this long after a turn before the first reminder. Default 60 s. */
  delayMs?: number;
}

/**
 * Tools that only look, think or talk: a turn of nothing but these did no work in the world. Everything else (moving,
 * digging, building, crafting, storing...) counts as working.
 */
const PASSIVE_TOOLS = new Set(
  [
    "status",
    "inventory",
    "count_item",
    "observe",
    "view",
    "map",
    "survey",
    "find_block",
    "find_container",
    "container_contents",
    "changes",
    "job",
    "remember",
    "say",
    "wait",
    "reflexes",
    "areas",
    "inventory_rules",
  ].map((name) => `minecraft_${name}`),
);

/**
 * The night watch's notices (night.ts): nightfall, a thunderstorm's dark (beds work in it too), the morning, and the night's
 * other news. "[dark]" was missing: going to bed in a daytime storm started the reminders over (idle-hour bench
 * 2026-11-15: two more idle turns after one storm).
 */
const ROUTINE_NOTICE = /^\[(nightfall|dark|morning|night)\]/;

/** Cap on the real-time idle wait before another reminder is due: 60 minutes. */
const MAX_IDLE_DELAY_MS = 3_600_000;
/** Each reminder that led to no work makes the next wait this many times longer. */
const BACKOFF = 4;

/**
 * Tells an agent that has stopped, with requests not long behind it, that it is idle and what was asked: an agent tends
 * to end its turn after each piece of a long job and wait for someone to say "go on". Facts only (how long idle, the
 * recent requests, its open job, its last words); whether there is more to do is its call. Reminders that lead to no
 * work make the next one wait longer, up to one hour; a new request starts the backoff over. Routine day/night turns
 * neither reset the backoff nor postpone a reminder indefinitely. On 2026-12-20, Dobby idled for 6+ hours under siege
 * after exhausting the reminders, with only routine notices left.
 */
export class IdleWatch {
  private idleSince: number | undefined;
  private acted = false;
  private reminded = false;
  private routine = false;
  private misses = 0;
  private requestSeen: number | undefined;

  constructor(private readonly deps: IdleWatchDependencies) {}

  private now(): number {
    return this.deps.now?.() ?? Date.now();
  }

  toolStarted(name: string): void {
    if (!PASSIVE_TOOLS.has(name)) this.acted = true;
  }

  /** The agent's turn is over: what it did decides how soon it is reminded again. */
  turnEnded(): void {
    // a turn that answered a night or morning notice (going to bed, getting up) is no sign of work being taken up again:
    // on the live server each 20-minute game day's bed reset the reminders, 94 idle notices in 9.5 idle hours (2026-11-14)
    if (!this.routine) {
      if (this.acted) this.misses = 0;
      else if (this.reminded) this.misses++;
    }
    // Routine turns must not slide the deadline either: morning and nightfall can both come before the cap.
    if (!this.routine || this.reminded || this.idleSince === undefined) this.idleSince = this.now();
    this.reminded = false;
    this.acted = false;
    this.routine = false;
  }

  /** A turn begins with a night or morning notice (not a reminder, not a request). */
  routineTurnStarted(): void {
    this.routine = true;
  }

  /** A turn of its own begins with a notice: one about the day and night (going to bed, getting up) is routine. */
  noticeTurnStarted(prompt: string): void {
    if (ROUTINE_NOTICE.test(prompt)) this.routineTurnStarted();
  }

  /** How long a spell of idleness lasts before the next reminder is due. */
  nextDelayMs(): number {
    return Math.min(MAX_IDLE_DELAY_MS, (this.deps.delayMs ?? 60_000) * BACKOFF ** this.misses);
  }

  /** Called every few seconds: reminds the agent when it has been idle long enough. */
  check(): void {
    const requests = this.deps.requests();
    const latest = requests.at(-1);
    if (!latest) return;
    if (latest.at !== this.requestSeen) {
      // something new was asked: reminders start over
      this.requestSeen = latest.at;
      this.misses = 0;
    }
    if (this.idleSince === undefined || this.reminded) return;
    const idle = this.now() - this.idleSince;
    if (idle < this.nextDelayMs()) return;
    if (this.deps.session.isStreaming) return;
    const queue = this.deps.queue.status();
    if (queue.running || queue.queued > 0) return;
    const status = this.deps.backend.status();
    if (!status.spawned || (status.health ?? 1) <= 0 || status.sleeping) return;
    if (status.guardian && status.guardian.state !== "idle") return;
    this.reminded = true;
    const notice = this.notice(idle, requests, status.changes);
    const send = (players: string | undefined) => {
      this.deps.queue.enqueue(players ? `${notice}\n${players}` : notice, { notice: true, key: "idle" });
      this.deps.logger.info("idle_notice", { idleSec: Math.round(idle / 1000), misses: this.misses });
    };
    if (!this.deps.players) return send(undefined);
    void this.deps.players().then(send, () => send(undefined));
  }

  private notice(idleMs: number, requests: IdleRequest[], changes: NpcStatus["changes"]): string {
    const lines = [`[idle] You have been idle for ${duration(idleMs)}, apart from routine day/night notices; no one has asked anything new.`];
    const asked = requests
      .slice(-3)
      .reverse()
      .map((request) => `${requester(request.from)}${duration(this.now() - request.at)} ago: "${request.text.length > 200 ? `${request.text.slice(0, 200)}…` : request.text}"`);
    lines.push(`Latest requests, newest first: ${asked.join("; ")}.`);
    const job = openJobLine(changes);
    if (job) lines.push(job);
    const goal = this.deps.goal?.();
    if (goal) lines.push(goal);
    const words = this.deps.lastWords?.();
    if (words) lines.push(`Your last words: "${words.length > 300 ? `${words.slice(0, 300)}…` : words}"`);
    const deaths = this.deps.deaths?.();
    if (deaths) lines.push(deaths);
    const lingering = this.deps.lingering?.();
    if (lingering) lines.push(lingering);
    return lines.join("\n");
  }
}

function duration(ms: number): string {
  const seconds = Math.max(0, Math.round(ms / 1000));
  if (seconds < 120) return `${seconds} s`;
  const minutes = Math.round(seconds / 60);
  if (minutes < 120) return `${minutes} min`;
  return `${Math.round(minutes / 6) / 10} h`;
}
