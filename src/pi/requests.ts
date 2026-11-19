import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { LitterEntry } from "../protocol/types.js";
import type { Request } from "./chat-router.js";

/** How many requests are kept. */
const KEPT = 4;

/**
 * The latest requests players made of the NPC, kept beside the notebook so a restart (a crash, an update, a bench's
 * restart) does not forget what it was asked: the new session is told them, and idle reminders work from them.
 */
export class RequestLog {
  private requests: Request[] = [];

  constructor(readonly file: string | undefined) {
    if (!file) return;
    try {
      const raw = JSON.parse(readFileSync(file, "utf8")) as { requests?: Request[] };
      this.requests = (raw.requests ?? []).filter((entry) => typeof entry?.text === "string" && typeof entry.at === "number").slice(-KEPT);
    } catch {
      // none yet
    }
  }

  /** Oldest first. */
  list(): Request[] {
    return [...this.requests];
  }

  save(requests: Request[]): void {
    this.requests = requests.slice(-KEPT);
    if (!this.file) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify({ requests: this.requests }, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

/**
 * What a new session is told when there was something going on before it: the requests made before (newest first),
 * the open job, the goal being worked on, and what it put down only for itself that still stands (a pillar a build cut
 * short by the restart left). Facts; what to pick up again is the agent's call. Undefined when there is nothing to tell.
 */
export function restartNotice(options: {
  requests: Request[];
  job?: string | undefined;
  goal?: string | undefined;
  deaths?: string | undefined;
  litter?: { count: number; nearest: LitterEntry[] } | undefined;
  now: number;
}): string | undefined {
  const { requests, job, goal, deaths, litter, now } = options;
  const leftovers = litter && litter.count > 0 ? litter : undefined;
  if (requests.length === 0 && !job && !goal && !deaths && !leftovers) return undefined;
  const lines = ["[restart] This is a new session: the conversation before it is gone (a restart or a crash). What you kept (notebook, goals, areas) is in your instructions."];
  if (requests.length) {
    const described = [...requests].reverse().map((request) => {
      const text = request.text.length > 200 ? `${request.text.slice(0, 200)}…` : request.text;
      return `${request.from ? `${request.from}, ` : ""}${ago(now - request.at)}: "${text}"`;
    });
    lines.push(`Latest requests before it, newest first: ${described.join("; ")}.`);
  }
  if (job) lines.push(`Your open job: ${job}.`);
  if (goal) lines.push(goal);
  if (deaths) lines.push(deaths);
  if (leftovers) {
    const nearest = leftovers.nearest
      .map((entry) => `${entry.block.replace(/^minecraft:/, "")} at ${entry.position.x} ${entry.position.y} ${entry.position.z} (${entry.why}${entry.distance === undefined ? "" : `, ${entry.distance} blocks away`})`)
      .join("; ");
    lines.push(
      `Still standing from before: ${leftovers.count} block${leftovers.count === 1 ? "" : "s"} you put down only for yourself${nearest ? ` (nearest: ${nearest})` : ""}; minecraft_clean_up takes them away.`,
    );
  }
  return lines.join("\n");
}

function ago(ms: number): string {
  const minutes = Math.max(0, Math.round(ms / 60_000));
  if (minutes < 1) return "just now";
  if (minutes < 120) return `${minutes} min ago`;
  const hours = Math.round(minutes / 6) / 10;
  return hours < 48 ? `${hours} h ago` : `${Math.round(hours / 24)} days ago`;
}
