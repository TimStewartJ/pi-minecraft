import type { MinecraftBackend } from "../backend/types.js";
import type { JsonValue, MinecraftEvent, Observation, Vec3Like } from "../protocol/types.js";
import type { NpcLogger } from "./logger.js";

type TimeEvent = Extract<MinecraftEvent, { type: "dusk" | "dawn" | "slept" | "woke" }>;

export interface NightWatchDependencies {
  backend: MinecraftBackend;
  session: {
    readonly isStreaming: boolean;
    prompt(text: string, options?: { expandPromptTemplates?: boolean; streamingBehavior?: "steer" | "followUp" }): Promise<void>;
  };
  queue: { enqueue(prompt: string): void };
  logger: NpcLogger;
  now?: () => number;
}

/** A thunderstorm can flicker between dark and light: one nightfall notice in this long. */
const DUSK_QUIET_MS = 120_000;
const BED_RADIUS = 48;
/** Time of day from which it is night (sunset); before that, dark outside means a thunderstorm. */
const NIGHT_FROM = 12_000;

/**
 * Tells the agent when it gets dark (beds work from then on) and when it gets out of bed, with the facts that bear on
 * the night: where it is, the beds near it, whether it carries one, who is online and asleep. What to do about it is the
 * agent's call; nothing here decides it. Busy, it hears this after its current action; idle, it is a new prompt.
 */
export class NightWatch {
  private lastDusk = Number.NEGATIVE_INFINITY;

  constructor(private readonly deps: NightWatchDependencies) {}

  private now(): number {
    return this.deps.now?.() ?? Date.now();
  }

  async handle(event: TimeEvent): Promise<void> {
    const status = this.deps.backend.status();
    if (!status.spawned || (status.health ?? 1) <= 0) return;
    if (event.type === "dusk") {
      if (status.sleeping || this.now() - this.lastDusk < DUSK_QUIET_MS) return;
      this.lastDusk = this.now();
      await this.tell(await this.duskNotice(event.day), "dusk");
      return;
    }
    // getting up while acting is the agent's own doing (it asked the body to move); idle, it is news
    if (event.type === "woke" && !this.deps.session.isStreaming) {
      const day = event.day ?? status.time?.day;
      const text = event.dark
        ? `[night] You are out of bed and it is still dark${day === undefined ? "" : ` (time ${day} of 24000)`}: something woke you or got you up.`
        : `[morning] You got out of bed: it is light again${day === undefined ? "" : ` (time ${day} of 24000)`}.`;
      await this.tell(text, "woke");
    }
  }

  /** The facts at nightfall, in one message. */
  async duskNotice(day: number): Promise<string> {
    const status = this.deps.backend.status();
    const observation = await this.deps.backend.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 16 }).catch(() => undefined);
    const beds = await this.beds();
    const lines: string[] = [];
    lines.push(
      day >= NIGHT_FROM
        ? `[nightfall] It is getting dark (time ${day} of 24000; morning comes at 24000). Beds can be slept in from now until it is light again.`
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

  private async tell(text: string, kind: string): Promise<void> {
    const { session, queue, logger } = this.deps;
    try {
      if (session.isStreaming) {
        // not an interruption: the agent reads it once its current action is done
        await session.prompt(text, { expandPromptTemplates: false, streamingBehavior: "steer" });
      } else {
        queue.enqueue(text);
      }
      logger.info("night_notice", { kind, busy: session.isStreaming });
    } catch (error) {
      logger.error("night_notice_failed", { kind, message: error instanceof Error ? error.message : String(error) });
    }
  }
}

function players(observation: Observation | undefined, self: string | undefined): string {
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
const short = (id: string) => id.replace(/^minecraft:/, "").replace(/_/g, " ");
