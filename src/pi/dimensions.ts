import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { MinecraftBackend } from "../backend/types.js";
import type { DimensionEvent, NpcStatus, Vec3Like } from "../protocol/types.js";
import type { AreaSettings } from "./areas.js";
import type { NpcLogger } from "./logger.js";

export const OVERWORLD = "minecraft:overworld";

/** A dimension id as the game writes it: the_nether and minecraft:the_nether are the same. */
export function dimensionId(name: string | undefined): string {
  const id = name?.trim().toLowerCase();
  if (!id) return OVERWORLD;
  return id.includes(":") ? id : `minecraft:${id}`;
}

/** The dimension as the agent reads it: overworld, the_nether, the_end (other namespaces in full). */
export function dimensionName(id: string | undefined): string {
  return dimensionId(id).replace(/^minecraft:/, "");
}

/** The dimension in a sentence: the overworld, the_nether. */
export function spokenName(id: string | undefined): string {
  const name = dimensionName(id);
  return name === "overworld" ? "the overworld" : name;
}

/** What a player knows about a dimension that differs from the overworld (nothing for the overworld or unknown ones). */
export function dimensionFacts(id: string | undefined): string | undefined {
  const dimension = dimensionId(id);
  if (dimension === "minecraft:the_nether" || dimension === "minecraft:the_end") {
    return `There is no day or night in ${dimensionName(dimension)}, and beds blow up when used outside the overworld.`;
  }
  return undefined;
}

export interface CrossingEnd {
  dimension: string;
  position: Vec3Like;
}

/** One way between two dimensions the NPC has gone through, either way round. */
export interface Crossing {
  a: CrossingEnd;
  b: CrossingEnd;
  count: number;
  first: string;
  last: string;
}

/** Arrivals and departures within this many blocks of a known end are the same crossing. */
const SAME_SPOT = 16;
const MAX_CROSSINGS = 32;
const SHOWN = 5;

const block = (p: Vec3Like): Vec3Like => ({ x: Math.floor(p.x), y: Math.floor(p.y), z: Math.floor(p.z) });
const near = (end: CrossingEnd, dimension: string, p: Vec3Like) => end.dimension === dimension && Math.hypot(end.position.x - p.x, end.position.y - p.y, end.position.z - p.z) <= SAME_SPOT;
const at = (p: Vec3Like) => `${Math.floor(p.x)} ${Math.floor(p.y)} ${Math.floor(p.z)}`;

/** The crossings the NPC has made between dimensions, kept in a file beside its notebook. */
export class CrossingStore {
  private crossings: Crossing[] = [];

  constructor(readonly file?: string | undefined) {
    if (file && existsSync(file)) {
      try {
        const raw = JSON.parse(readFileSync(file, "utf8")) as { crossings?: unknown };
        if (Array.isArray(raw.crossings)) this.crossings = (raw.crossings as Crossing[]).filter((c) => isEnd(c?.a) && isEnd(c?.b) && typeof c.count === "number");
      } catch {
        this.crossings = [];
      }
    }
  }

  list(): Crossing[] {
    return this.crossings;
  }

  /** Counts one crossing from one spot to another: the same way again (either direction) or a new one. */
  record(from: CrossingEnd, to: CrossingEnd, now = new Date()): Crossing {
    const stamp = now.toISOString();
    const source = { dimension: from.dimension, position: block(from.position) };
    const target = { dimension: to.dimension, position: block(to.position) };
    let crossing = this.crossings.find((c) => (near(c.a, source.dimension, source.position) && near(c.b, target.dimension, target.position)) || (near(c.b, source.dimension, source.position) && near(c.a, target.dimension, target.position)));
    if (crossing) {
      // the latest spots, kept the way round they were first written
      const forward = near(crossing.a, source.dimension, source.position);
      crossing.a = forward ? source : target;
      crossing.b = forward ? target : source;
      crossing.count++;
      crossing.last = stamp;
    } else {
      crossing = { a: source, b: target, count: 1, first: stamp, last: stamp };
      this.crossings.push(crossing);
      if (this.crossings.length > MAX_CROSSINGS) {
        this.crossings.sort((x, y) => y.last.localeCompare(x.last));
        this.crossings.length = MAX_CROSSINGS;
      }
    }
    this.save();
    return crossing;
  }

  /** One line for the agent, latest first; undefined when it has made none. */
  describe(now = Date.now()): string | undefined {
    if (this.crossings.length === 0) return undefined;
    const latest = [...this.crossings].sort((x, y) => y.last.localeCompare(x.last));
    const described = latest.slice(0, SHOWN).map((c) => {
      const times = c.count === 1 ? "once" : `${c.count} times`;
      return `${dimensionName(c.a.dimension)} ${at(c.a.position)} ↔ ${dimensionName(c.b.dimension)} ${at(c.b.position)} (${times}, last ${ago(now - Date.parse(c.last))})`;
    });
    const more = latest.length > SHOWN ? `; and ${latest.length - SHOWN} older` : "";
    return `Crossings you have made: ${described.join("; ")}${more}.`;
  }

  private save(): void {
    if (!this.file) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify({ crossings: this.crossings }, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

function isEnd(value: unknown): value is CrossingEnd {
  const end = value as CrossingEnd | undefined;
  return typeof end?.dimension === "string" && typeof end.position?.x === "number" && typeof end.position.y === "number" && typeof end.position.z === "number";
}

function ago(ms: number): string {
  const minutes = Math.round(Math.max(0, ms) / 60_000);
  if (minutes < 1) return "just now";
  if (minutes < 60) return `${minutes} min ago`;
  const hours = Math.round(minutes / 60);
  if (hours < 48) return `${hours} h ago`;
  return `${Math.round(hours / 24)} days ago`;
}

/** The agent's areas seen from one dimension: those that apply there, and how many lie elsewhere. */
export function describeAreasHere(settings: AreaSettings, dimension: string): string | undefined {
  if (settings.areas.length === 0) return undefined;
  const here = settings.areas.filter((area) => dimensionId(area.dimension) === dimension);
  const elsewhere = new Map<string, number>();
  for (const area of settings.areas) {
    const where = dimensionId(area.dimension);
    if (where !== dimension) elsewhere.set(where, (elsewhere.get(where) ?? 0) + 1);
  }
  const name = spokenName(dimension);
  const parts = [here.length ? `Your areas in ${name}: ${here.map((area) => `${area.name} (${area.kind})`).join(", ")}.` : `You have no areas in ${name}.`];
  if (elsewhere.size) {
    parts.push(`Those in other dimensions do not apply here: ${[...elsewhere].map(([where, count]) => `${count} in ${spokenName(where)}`).join(", ")}.`);
  }
  return parts.join(" ");
}

/** Time of day where there is one, as facts for an arrival. */
function timeHere(status: NpcStatus): string | undefined {
  const time = status.time;
  if (!time) return undefined;
  return time.dark
    ? `It is dark outside here (time ${time.day} of 24000; morning comes at 24000): beds can be slept in.`
    : `It is light outside here (time ${time.day} of 24000; nightfall comes at about 13000).`;
}

export interface DimensionWatchDependencies {
  backend: MinecraftBackend;
  /** The agent's inbox: read after its current action, or as a new turn when idle. */
  queue: { enqueue(prompt: string, options?: { notice?: boolean; key?: string }): void };
  logger: NpcLogger;
  crossings: CrossingStore;
  /** The agent's areas, to tell which apply where it arrived. */
  areas?: (() => AreaSettings) | undefined;
  now?: () => number;
}

/**
 * Tells the agent when it is in another dimension: where it left and where it arrived, what differs there, which of its
 * areas apply, and the crossings it has made (remembered across restarts). A respawn after dying elsewhere is not a
 * crossing and is reported with the death.
 */
export class DimensionWatch {
  constructor(private readonly deps: DimensionWatchDependencies) {}

  private now(): number {
    return this.deps.now?.() ?? Date.now();
  }

  handle(event: DimensionEvent): void {
    const { crossings, logger } = this.deps;
    if (event.respawn) return;
    if (event.fromPosition && event.toPosition) {
      try {
        const crossing = crossings.record({ dimension: event.from, position: event.fromPosition }, { dimension: event.to, position: event.toPosition }, new Date(this.now()));
        logger.info("crossing_recorded", { from: event.from, to: event.to, count: crossing.count });
      } catch (error) {
        logger.error("crossing_record_failed", { message: error instanceof Error ? error.message : String(error) });
      }
    }
    try {
      this.deps.queue.enqueue(this.notice(event), { notice: true, key: "dimension" });
      logger.info("dimension_notice", { from: event.from, to: event.to });
    } catch (error) {
      logger.error("dimension_notice_failed", { message: error instanceof Error ? error.message : String(error) });
    }
  }

  notice(event: DimensionEvent): string {
    const left = `${spokenName(event.from)}${event.fromPosition ? ` at ${at(event.fromPosition)}` : ""}`;
    const arrived = `${spokenName(event.to)}${event.toPosition ? ` at ${at(event.toPosition)}` : ""}`;
    const lines = [`[dimension] You changed dimension: you left ${left} and arrived in ${arrived}.`];
    const status = this.deps.backend.status();
    const facts = dimensionFacts(event.to) ?? (dimensionId(event.to) === OVERWORLD ? timeHere(status) : undefined);
    if (facts) lines.push(facts);
    const areas = this.deps.areas?.();
    const here = areas ? describeAreasHere(areas, dimensionId(event.to)) : undefined;
    if (here) lines.push(here);
    const crossed = this.deps.crossings.describe(this.now());
    if (crossed) lines.push(crossed);
    return lines.join("\n");
  }
}
