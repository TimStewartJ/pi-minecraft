import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { SpawnBedGoneEvent, Vec3Like } from "../protocol/types.js";
import { dimensionId, spokenName } from "./dimensions.js";

/** One death: when, where, how, what was still there, and where it came back to life. */
export interface DeathRecord {
  at: number;
  /** The game's death message (Alex was shot by Pillager). */
  cause?: string | undefined;
  position?: Vec3Like | undefined;
  dimension?: string | undefined;
  /** What the combat reflex saw still there when it died (5 pillagers still within 24 blocks). */
  left?: string | undefined;
  /** Where it came back to life (its spawn point: a bed, or the world's spawn). */
  respawn?: Vec3Like | undefined;
  respawnDimension?: string | undefined;
}

/** How many deaths are kept. */
const KEPT = 20;
/** Deaths told in notices: the ones this recent. */
const RECENT_MS = 24 * 3_600_000;
/** Deaths this close together (same dimension) are one place: about a chunk and a half, the size of a camp or a pit. */
const SAME_PLACE = 32;
export const SAME_PLACE_BLOCKS = SAME_PLACE;

/**
 * The NPC's deaths, kept beside the notebook so a restart does not forget them: a new session would otherwise walk
 * back to where it was killed without knowing it had been (2026-11-13: Dobby, told "resume the quarry" after a restart,
 * went back to the pit where a patrol had shot him and was shot again). Facts only: where, how, how often, what was
 * still there, and how far its spawn point is; what to do about it is the agent's call.
 */
export class DeathLog {
  private deaths: DeathRecord[] = [];

  constructor(
    readonly file: string | undefined,
    private readonly now: () => number = Date.now,
  ) {
    if (!file) return;
    try {
      const raw = JSON.parse(readFileSync(file, "utf8")) as { deaths?: DeathRecord[] };
      this.deaths = (raw.deaths ?? []).filter((entry) => typeof entry?.at === "number").slice(-KEPT);
    } catch {
      // none yet
    }
  }

  /** Oldest first. */
  list(): DeathRecord[] {
    return [...this.deaths];
  }

  add(record: DeathRecord): void {
    this.deaths = [...this.deaths, record].slice(-KEPT);
    this.save();
  }

  /** How many recent deaths were within SAME_PLACE blocks of this spot (same dimension). */
  countNear(position: Vec3Like | undefined, dimension: string | undefined): number {
    if (!position) return 0;
    return this.recent().filter((death) => death.position && sameDimension(death.dimension, dimension) && distance(death.position, position) <= SAME_PLACE).length;
  }

  /**
   * The recent deaths in a few lines, grouped by place, newest place first; undefined when there were none. Each place:
   * how many, when, how, what was still there, and how far the spot it came back to life is from it.
   */
  describe(): string | undefined {
    const recent = this.recent();
    if (recent.length === 0) return undefined;
    const places: DeathRecord[][] = [];
    for (const death of [...recent].reverse()) {
      const place = places.find((group) => {
        const first = group[0]!;
        return first.position && death.position && sameDimension(first.dimension, death.dimension) && distance(first.position, death.position) <= SAME_PLACE;
      });
      if (place) place.push(death);
      else places.push([death]);
    }
    const now = this.now();
    const lines = places.slice(0, 3).map((group) => {
      const latest = group[0]!;
      const where = latest.position ? `near ${round(latest.position)} in ${spokenName(latest.dimension)}` : "at an unknown spot";
      const each = group
        .slice(0, 3)
        .map((death, i) => `${ago(now - death.at)} ago${death.cause ? ` (${death.cause}${i === 0 && death.left ? `; ${death.left}` : ""})` : i === 0 && death.left ? ` (${death.left})` : ""}`)
        .join(", ");
      const respawn = latest.respawn && latest.position && sameDimension(latest.respawnDimension, latest.dimension) ? `; you came back to life at ${round(latest.respawn)}, ${Math.round(distance(latest.respawn, latest.position))} blocks from there` : "";
      return `${group.length} ${group.length === 1 ? "death" : "deaths"} ${where}: ${each}${respawn}.`;
    });
    const more = places.length > 3 ? ` (and ${places.length - 3} other places)` : "";
    return `Your deaths in the last 24 h${more}: ${lines.join(" ")}`;
  }

  private recent(): DeathRecord[] {
    const since = this.now() - RECENT_MS;
    return this.deaths.filter((death) => death.at >= since);
  }

  private save(): void {
    if (!this.file) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify({ deaths: this.deaths }, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

/** What the combat reflex said was still around when it died, from its summary (5 pillagers still within 24 blocks). */
export function leftAround(summary: string | undefined): string | undefined {
  return summary?.match(/\d+ [^;()]+? still within \d+ blocks/)?.[0];
}

/** The fact that the bed it last slept in is gone, and where it would come back to life instead. */
export function spawnBedNotice(event: SpawnBedGoneEvent): string {
  const where = `${round(event.position)}${event.dimension && dimensionId(event.dimension) !== "minecraft:overworld" ? ` in ${spokenName(event.dimension)}` : ""}`;
  const spawn = event.worldSpawn
    ? ` at the world spawn (${round(event.worldSpawn)}${event.worldSpawnDistance !== undefined ? `, ${Math.round(event.worldSpawnDistance)} blocks from here` : ""})`
    : " at the world spawn";
  return `[respawn] ${event.slept === false ? "The bed that set your respawn point" : "The bed you last slept in"} (${where}) is gone${event.byYou ? " (you broke it)" : ""}: if you die you come back to life${spawn} until you sleep in a bed again.`;
}

function sameDimension(a: string | undefined, b: string | undefined): boolean {
  return dimensionId(a) === dimensionId(b);
}

function distance(a: Vec3Like, b: Vec3Like): number {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

const round = (p: Vec3Like) => `${Math.floor(p.x)} ${Math.floor(p.y)} ${Math.floor(p.z)}`;

function ago(ms: number): string {
  const minutes = Math.max(0, Math.round(ms / 60_000));
  if (minutes < 1) return "under a minute";
  if (minutes < 120) return `${minutes} min`;
  return `${Math.round(minutes / 6) / 10} h`;
}
