import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { MinecraftBackend } from "../backend/types.js";
import type { ActionResult, AreaSpec, Vec3Like } from "../protocol/types.js";
import { dimensionId, dimensionName, spokenName } from "./dimensions.js";

/**
 * The NPC's own decisions about places, kept across restarts: areas to protect (someone's build, farm or garden; what
 * players said to leave alone), areas where mining is welcome, and named places (a spot or area to call by name: the
 * potato farm, the dig site), plus whether mining keeps to the mine areas. The body applies protect and mine areas where
 * the agent cannot watch every block (pathfinding, mining, felling); what goes in them is the agent's call. Each area
 * lies in one dimension (saved ones without one are in the overworld); the body gets only those of the dimension it is in.
 */
export interface AreaSettings {
  areas: AreaSpec[];
  onlyMineInMineAreas?: boolean | undefined;
}

export interface AreaChange {
  /** Areas to add, or to replace the area with the same name in the same dimension. */
  set?: AreaInput[] | undefined;
  /** Names of areas to remove: in the dimension the change is made in, or wherever one has the name if none there does. */
  remove?: string[] | undefined;
  onlyMineInMineAreas?: boolean | undefined;
}

/** An area as the agent gives it: two corners, or a center and a radius (a cube, vertically +-radius unless height). */
export interface AreaInput {
  name: string;
  kind: AreaSpec["kind"];
  /** The dimension it lies in (default: where the change is made). */
  dimension?: string | undefined;
  from?: Vec3Like | undefined;
  to?: Vec3Like | undefined;
  center?: Vec3Like | undefined;
  radius?: number | undefined;
  /** Blocks above and below the center (with radius). */
  height?: number | undefined;
  note?: string | undefined;
}

const MAX_AREAS = 64;
const MAX_SIDE = 512;

const sameName = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();
const sameSpot = (a: Vec3Like, b: Vec3Like) => a.x === b.x && a.y === b.y && a.z === b.z;

export function toArea(input: AreaInput): AreaSpec {
  const name = input.name?.trim();
  if (!name) throw new Error("An area needs a name.");
  if (input.kind !== "protect" && input.kind !== "mine" && input.kind !== "place") throw new Error(`Area ${name}: kind must be protect, mine or place.`);
  let from: Vec3Like;
  let to: Vec3Like;
  if (input.from && input.to) {
    from = input.from;
    to = input.to;
  } else if (input.center && input.radius !== undefined) {
    const r = Math.max(0, Math.round(input.radius));
    const h = input.height === undefined ? r : Math.max(0, Math.round(input.height));
    from = { x: input.center.x - r, y: input.center.y - h, z: input.center.z - r };
    to = { x: input.center.x + r, y: input.center.y + h, z: input.center.z + r };
  } else if (input.center && input.kind === "place") {
    // a place can be a single spot
    from = input.center;
    to = input.center;
  } else {
    throw new Error(`Area ${name} needs from and to corners, or a center and a radius.`);
  }
  const corner = (a: number, b: number, pick: (x: number, y: number) => number) => Math.floor(pick(a, b));
  const area: AreaSpec = {
    name,
    kind: input.kind,
    ...(input.dimension?.trim() ? { dimension: dimensionId(input.dimension) } : {}),
    from: { x: corner(from.x, to.x, Math.min), y: corner(from.y, to.y, Math.min), z: corner(from.z, to.z, Math.min) },
    to: { x: corner(from.x, to.x, Math.max), y: corner(from.y, to.y, Math.max), z: corner(from.z, to.z, Math.max) },
  };
  if (area.to.x - area.from.x > MAX_SIDE || area.to.z - area.from.z > MAX_SIDE || area.to.y - area.from.y > MAX_SIDE) {
    throw new Error(`Area ${name} is larger than ${MAX_SIDE} blocks on a side; split it up.`);
  }
  if (input.note?.trim()) area.note = input.note.trim();
  return area;
}

/** Applies a change made in `dimension` (pure); every area comes out with its dimension. */
export function changeAreas(current: AreaSettings, change: AreaChange, dimension?: string): AreaSettings {
  const here = dimensionId(dimension);
  const inDimension = (area: AreaSpec) => dimensionId(area.dimension);
  let areas: AreaSpec[] = current.areas.map((area) => ({ ...area, dimension: inDimension(area) }));
  for (const name of change.remove ?? []) {
    const anyHere = areas.some((area) => sameName(area.name, name) && area.dimension === here);
    areas = areas.filter((area) => !(sameName(area.name, name) && (!anyHere || area.dimension === here)));
  }
  for (const input of change.set ?? []) {
    const area = toArea(input);
    area.dimension = dimensionId(area.dimension ?? here);
    areas = [...areas.filter((existing) => !(sameName(existing.name, area.name) && existing.dimension === area.dimension)), area];
  }
  if (areas.length > MAX_AREAS) throw new Error(`At most ${MAX_AREAS} areas; merge some.`);
  const onlyMine = change.onlyMineInMineAreas ?? current.onlyMineInMineAreas;
  return { areas, ...(onlyMine === undefined ? {} : { onlyMineInMineAreas: onlyMine }) };
}

/** The areas that apply in one dimension. */
export function areasIn(settings: AreaSettings, dimension: string | undefined): AreaSpec[] {
  const here = dimensionId(dimension);
  return settings.areas.filter((area) => dimensionId(area.dimension) === here);
}

export class AreaStore {
  private settings: AreaSettings = { areas: [] };

  /** Without a file the areas last only as long as the process. */
  constructor(readonly file?: string | undefined) {
    if (file && existsSync(file)) {
      try {
        const raw = JSON.parse(readFileSync(file, "utf8")) as Partial<AreaSettings>;
        this.settings = changeAreas({ areas: [] }, { set: Array.isArray(raw.areas) ? (raw.areas as AreaInput[]) : [], onlyMineInMineAreas: raw.onlyMineInMineAreas });
      } catch {
        this.settings = { areas: [] };
      }
    }
  }

  get(): AreaSettings {
    return this.settings;
  }

  /** Sends the areas of the dimension the NPC is in to the mod (they replace what it had). */
  async apply(backend: MinecraftBackend, settings: AreaSettings = this.settings, signal?: AbortSignal): Promise<ActionResult> {
    const areas = areasIn(settings, currentDimension(backend)).map(({ dimension: _dimension, ...area }) => area);
    return await backend.act({ type: "area_policy", areas, onlyMineInMineAreas: settings.onlyMineInMineAreas ?? false }, signal);
  }

  /** Changes the areas (new ones lie in the dimension the NPC is in): the mod must accept them first, then they are saved. */
  async change(backend: MinecraftBackend, change: AreaChange, signal?: AbortSignal): Promise<ActionResult> {
    const next = changeAreas(this.settings, change, currentDimension(backend));
    const result = await this.apply(backend, next, signal);
    if (!result.ok) return result;
    this.settings = next;
    this.save();
    return result;
  }

  private save(): void {
    if (!this.file) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify(this.settings, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

/** The areas as short lines for the agent, each with its dimension; `here`: the dimension it is in now. */
export function describeAreas(settings: AreaSettings, here?: string): string {
  const lines: string[] = [];
  if (settings.areas.length === 0) lines.push("No areas yet.");
  for (const area of settings.areas) {
    const box = sameSpot(area.from, area.to) ? `${area.from.x} ${area.from.y} ${area.from.z}` : `${area.from.x} ${area.from.y} ${area.from.z} to ${area.to.x} ${area.to.y} ${area.to.z}`;
    lines.push(`- ${area.name} (${area.kind}, ${dimensionName(area.dimension)}): ${box}${area.note ? ` - ${area.note}` : ""}`);
  }
  if (here !== undefined && settings.areas.some((area) => dimensionId(area.dimension) !== dimensionId(here))) {
    lines.push(`You are in ${spokenName(here)}: only the areas there apply now.`);
  }
  lines.push(
    settings.onlyMineInMineAreas
      ? "Mining (collect_block) keeps to mine areas."
      : "Mining may go anywhere outside protected areas; a mine area is used when you name it.",
  );
  return lines.join("\n");
}

/** The dimension the NPC is in, as far as the body has said (the overworld before it says). */
function currentDimension(backend: MinecraftBackend): string {
  return dimensionId(backend.status?.()?.dimension);
}