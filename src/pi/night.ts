import type { MinecraftBackend } from "../backend/types.js";
import type { JsonValue, MinecraftEvent, NpcStatus, Observation, SleepStatusEvent, Vec3Like } from "../protocol/types.js";
import type { NpcLogger } from "./logger.js";
import { requester } from "./chat-prompts.js";
import { dimensionId, OVERWORLD } from "./dimensions.js";
import { openJobLine } from "./job-progress.js";
import { describeSleepRule, type SleepRuleStore } from "./sleep-rule.js";

type TimeEvent = Extract<MinecraftEvent, { type: "dusk" | "dawn" | "slept" | "woke" }> | SleepStatusEvent;

/** Something a player asked of the NPC, for the morning notice. */
export interface LastRequest {
  from?: string | undefined;
  text: string;
  at: number;
}

export interface NightWatchDependencies {
  backend: MinecraftBackend;
  session: { readonly isStreaming: boolean };
  /** The agent's inbox: read after its current action, or as a new turn when idle; a notice does not replace the request it is working on. */
  queue: { enqueue(prompt: string, options?: { notice?: boolean; key?: string }): void };
  logger: NpcLogger;
  /** What the server's sleeping messages taught about this server (kept across restarts). */
  sleepRule?: SleepRuleStore | undefined;
  /** Its goal's progress in one line, if it has one. */
  goal?: () => string | undefined;
  /** Its recent deaths, if any (told in the morning with what it was doing). */
  deaths?: () => string | undefined;
  /** Repeated sightings of the same nearby hostile mobs, if any. */
  lingering?: () => string | undefined;
  /** The latest requests players made, oldest first. */
  requests?: () => LastRequest[];
  now?: () => number;
}

/** A thunderstorm can flicker between dark and light: one nightfall notice in this long. */
const DUSK_QUIET_MS = 120_000;
/** A morning told (out of bed, or the sky getting light) is not told again within this long. */
const MORNING_QUIET_MS = 120_000;
const BED_RADIUS = 48;
/** Time of day from which it is night (sunset); before that, dark outside means a thunderstorm. */
const NIGHT_FROM = 12_000;

/**
 * Tells the agent when it gets dark (beds work from then on), when someone else is in bed waiting for the night to
 * pass, and when it gets out of bed, with the facts that bear on the night: where it is, the beds near it, whether it
 * carries one, who is online and asleep, how many must sleep on this server, and in the morning what it was asked to do.
 * What to do about it is the agent's call; nothing here decides it. Busy, it hears this after its current action;
 * idle, it is a new prompt. Nothing it is told is dropped for being busy, and a newer notice of the same kind
 * replaces one it has not read yet (a second morning, say, while it was in a long action). Only in the overworld: the
 * other dimensions have no day or night.
 */
export class NightWatch {
  private lastDusk = Number.NEGATIVE_INFINITY;
  private lastMorning = Number.NEGATIVE_INFINITY;
  /** Players asleep as the server last said, this night (to know how many it took when it says only "enough"). */
  private asleepTonight = 0;
  /** The last "a of k asleep" the agent was told of, this night (each is told once). */
  private toldTonight = "";

  constructor(private readonly deps: NightWatchDependencies) {}

  private now(): number {
    return this.deps.now?.() ?? Date.now();
  }

  async handle(event: TimeEvent): Promise<void> {
    if (event.type === "sleep_status") {
      await this.sleepStatus(event);
      return;
    }
    if (event.type === "dusk" || event.type === "dawn") {
      this.asleepTonight = 0;
      this.toldTonight = "";
    }
    const status = this.deps.backend.status();
    if (!status.spawned || (status.health ?? 1) <= 0) return;
    // day and night are the overworld's: elsewhere there is none, and a bed blows up (the dimension notice says so)
    if (!inOverworld(status)) return;
    if (event.type === "dusk") {
      if (status.sleeping || this.now() - this.lastDusk < DUSK_QUIET_MS) return;
      this.lastDusk = this.now();
      await this.tell(await this.duskNotice(event.day), "dusk");
      return;
    }
    if (event.type === "dawn") {
      // light again without having slept (in a bed the morning comes with getting up): nothing else tells it
      // (nether-from-scratch: 1,101 s idle after dawns in one run)
      if (status.sleeping || this.now() - this.lastMorning < MORNING_QUIET_MS) return;
      this.lastMorning = this.now();
      const at = event.day === undefined ? "" : ` (time ${event.day} of 24000)`;
      await this.tell(`[morning] It is light again${at}.${this.before()}`, "morning");
      return;
    }
    if (event.type !== "woke") return;
    const day = event.day ?? status.time?.day;
    const at = day === undefined ? "" : ` (time ${day} of 24000)`;
    // a skipped night sets the time to sunrise; the sky reads dark a moment longer (the live server, 2026-11-12: woke at time 0, dark)
    if (!event.dark || (day !== undefined && isSunrise(day))) {
      // the morning, whatever the agent is doing: it hears it after its current action. Once: the night skipped by
      // sleeping also turns the sky light, and that dawn may have told it a moment ago (the live server 2026-11-14: both, 49 nights)
      if (this.now() - this.lastMorning < MORNING_QUIET_MS) return;
      this.lastMorning = this.now();
      await this.tell(`[morning] You got out of bed: it is light again${at}.${this.before()}`, "morning");
      return;
    }
    // getting up in the dark while acting is the agent's own doing (it asked the body to move); idle, it is news
    if (!this.deps.session.isStreaming) {
      await this.tell(`[night] You are out of bed and it is still dark${at}: something woke you or got you up.`, "woke");
    }
  }

  /** What the server said about sleeping: learned for later nights, and news when someone else waits in bed. */
  private async sleepStatus(event: SleepStatusEvent): Promise<void> {
    const { sleepRule, logger } = this.deps;
    // when it says only "enough", it took at most one more than were asleep before (it speaks at every change)
    const asleepAtLeast = event.asleep ?? this.asleepTonight + 1;
    if (sleepRule?.learn(event, asleepAtLeast)) {
      logger.info("sleep_rule_learned", { rule: { ...sleepRule.get() } as unknown as JsonValue, from: event as unknown as JsonValue });
    }
    if (event.asleep !== undefined) this.asleepTonight = event.asleep;
    const status = this.deps.backend.status();
    if (!status.spawned || status.sleeping || !status.time?.dark || event.enough || event.never || !inOverworld(status)) return;
    if (event.asleep === undefined || event.needed === undefined || event.asleep < 1) return;
    const key = `${event.asleep}/${event.needed}`;
    if (key === this.toldTonight) return;
    this.toldTonight = key;
    const more = event.needed - event.asleep;
    await this.tell(
      `[night] The game says ${event.asleep} of the ${event.needed} players needed for the night to pass ${event.asleep === 1 ? "is" : "are"} asleep: ${more} more ${more === 1 ? "has" : "have"} to sleep for the night to pass. You are awake.`,
      "sleepers",
    );
  }

  /** What the agent was doing before it slept: the latest requests (a question asked on the way does not hide the job) and its open job. */
  private before(): string {
    const lines: string[] = [];
    const requests = (this.deps.requests?.() ?? []).slice(-3).reverse();
    if (requests.length) {
      const described = requests.map((request) => {
        const ago = Math.max(0, Math.round((this.now() - request.at) / 60_000));
        const text = request.text.length > 200 ? `${request.text.slice(0, 200)}…` : request.text;
        return `${requester(request.from)}${ago < 1 ? "just now" : `${ago} min ago`}: "${text}"`;
      });
      lines.push(`Latest requests before that, newest first: ${described.join("; ")}.`);
    }
    const job = openJobLine(this.deps.backend.status().changes);
    if (job) lines.push(job);
    const goal = this.deps.goal?.();
    if (goal) lines.push(goal);
    const deaths = this.deps.deaths?.();
    if (deaths) lines.push(deaths);
    const lingering = this.deps.lingering?.();
    if (lingering) lines.push(lingering);
    return lines.length ? `\n${lines.join("\n")}` : "";
  }

  /** The facts at nightfall, in one message. */
  async duskNotice(day: number): Promise<string> {
    const status = this.deps.backend.status();
    const observation = await this.deps.backend.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 16 }).catch(() => undefined);
    const beds = await this.beds();
    const lines: string[] = [];
    lines.push(
      day >= NIGHT_FROM
        ? `[nightfall] It is getting dark (time ${day} of 24000; morning comes at 24000, ${untilMorning(day)} of real time from now at normal game speed unless the night is slept through). Beds can be slept in from now until it is light again.`
        : `[dark] A thunderstorm has made it dark (time ${day} of 24000). Beds can be slept in while it lasts.`,
    );
    lines.push("Monsters spawn wherever the block light is 0, and nobody can get into a bed while a monster is within about 8 blocks of it.");
    const where = status.position ? `${round(status.position)}` : "an unknown spot";
    const cover = status.light ? (status.light.sky === 0 ? ", under cover (no sky above you)" : ", out under the sky") : "";
    lines.push(`You are at ${where}${cover}${status.light ? `, block light ${status.light.block}` : ""}.`);
    lines.push(beds.length ? `Beds within ${BED_RADIUS} blocks: ${beds.join("; ")}.` : `No bed within ${BED_RADIUS} blocks that you can see.`);
    const carried = (observation?.inventory ?? []).filter((item) => /_bed$/.test(item.name));
    lines.push(carried.length ? `You carry ${carried.map((item) => `${item.count} ${short(item.name)}`).join(", ")}.` : "You carry no bed.");
    lines.push(players(observation, status.username));
    if (observation) {
      // who the server counts: everyone online but spectators (the tab list), the NPC included
      const active = 1 + observation.players.filter((player) => player.username !== status.username && player.gamemode !== "spectator").length;
      lines.push(describeSleepRule(this.deps.sleepRule?.get(), active));
    }
    // what it is working toward, so a long night does not hide it (nether-from-scratch: notices with the goal never fired
    // in two 3-hour runs, and it never marked a step)
    const goal = this.deps.goal?.();
    if (goal) lines.push(goal);
    // deaths are most often at night (nether-from-scratch: 4 of 7 in the open after dark)
    const deaths = this.deps.deaths?.();
    if (deaths) lines.push(deaths);
    const lingering = this.deps.lingering?.();
    if (lingering) lines.push(lingering);
    return lines.join("\n");
  }

  /** The nearest beds, one per bed (a bed is two blocks), nearest first. */
  private async beds(): Promise<string[]> {
    const result = await this.deps.backend.act({ type: "find_block", block: "#beds", radius: BED_RADIUS, count: 8 }).catch(() => undefined);
    if (!result?.ok || !Array.isArray(result.data)) return [];
    const seen: Vec3Like[] = [];
    const beds: string[] = [];
    for (const raw of result.data as JsonValue[]) {
      if (typeof raw !== "object" || raw === null || Array.isArray(raw)) continue;
      const position = raw.position as Vec3Like | undefined;
      if (!position) continue;
      if (seen.some((other) => Math.abs(other.x - position.x) + Math.abs(other.y - position.y) + Math.abs(other.z - position.z) <= 1)) continue;
      seen.push(position);
      const distance = typeof raw.distance === "number" ? `, ${Math.round(raw.distance)} blocks away` : "";
      beds.push(`${short(String(raw.name ?? "bed"))} at ${round(position)}${distance}`);
      if (beds.length === 3) break;
    }
    return beds;
  }

  /** Into the agent's inbox, under its kind: read after its current action, or a new turn when idle. */
  private async tell(text: string, kind: string): Promise<void> {
    const { session, queue, logger } = this.deps;
    try {
      const busy = session.isStreaming;
      queue.enqueue(text, { notice: true, key: `night:${kind}` });
      logger.info("night_notice", { kind, busy });
    } catch (error) {
      logger.error("night_notice_failed", { kind, message: error instanceof Error ? error.message : String(error) });
    }
  }
}

export function players(observation: Observation | undefined, self: string | undefined): string {
  const others = (observation?.players ?? []).filter((player) => player.username !== self);
  if (!observation) return "Who else is online is unknown.";
  if (others.length === 0) return "No other players are online.";
  const described = others.map((player) => {
    const facts = [player.distance !== undefined ? `${Math.round(player.distance)} blocks away` : "out of sight", player.sleeping ? "asleep" : undefined];
    return `${player.username} (${facts.filter(Boolean).join(", ")})`;
  });
  return `Other players online: ${described.join(", ")}.`;
}

const round = (p: Vec3Like) => `${Math.floor(p.x)} ${Math.floor(p.y)} ${Math.floor(p.z)}`;

/** How long until time 24000 at 20 ticks a second (nightfall at 12500: about 9.5 minutes). */
export function untilMorning(day: number): string {
  const minutes = Math.max(0, (24_000 - day) / 20 / 60);
  return minutes < 1 ? "under a minute" : `about ${Math.round(minutes)} minutes`;
}
/** In the overworld, or nothing says otherwise (a body that does not report its dimension). */
const inOverworld = (status: NpcStatus) => status.dimension === undefined || dimensionId(status.dimension) === OVERWORLD;
/** Around sunrise: from just before the night ends (23460) to a little after (1000). */
const isSunrise = (day: number) => {
  const t = ((day % 24_000) + 24_000) % 24_000;
  return t >= 23_460 || t < 1_000;
};
const short = (id: string) => id.replace(/^minecraft:/, "").replace(/_/g, " ");
