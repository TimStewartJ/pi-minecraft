import type { BuildBlock, PlanPart } from "../protocol/types.js";

export const MAX_BUILD_BLOCKS = 512;
/** Most parts one plan takes, and most spots its bounds may span (the mod's limits). */
export const MAX_PLAN_PARTS = 256;
export const MAX_PLAN_VOLUME = 1 << 21;

export type BuildPoint = { x: number; y: number; z: number };

/**
 * A cuboid between two corners (inclusive): solid, hollow (outer shell), or walls (shell without floor and roof).
 * `only`: the box applies only where the block there now matches (names, #tags, comma-separated); `keep`: its spots are
 * left as they are (taken out of what earlier boxes planned). A keep box needs no block.
 */
export type BuildBox = {
  from: BuildPoint;
  to: BuildPoint;
  block?: string | undefined;
  fill?: "solid" | "hollow" | "walls" | undefined;
  only?: string | undefined;
  keep?: boolean | undefined;
};

/** A single spot of a build or plan, with `only` and `keep` as for a box. */
export type BuildSpot = BuildPoint & { block?: string | undefined; only?: string | undefined; keep?: boolean | undefined };

/** Whether the boxes and spots need the plan worker: `only` or `keep`, or more spots than one plain build takes. */
export function needsPlan(boxes: readonly BuildBox[] = [], blocks: readonly BuildSpot[] = []): boolean {
  // an empty only or keep: false (tools often fill optional fields) is no rule
  if ([...boxes, ...blocks].some((part) => Boolean(part.only?.trim()) || part.keep === true)) return true;
  let spots = blocks.length;
  for (const box of boxes) spots += shapeSize(box);
  return spots > MAX_BUILD_BLOCKS;
}

/** How many spots the boxes and single blocks cover, counting a spot once per part. */
export function planSpots(boxes: readonly BuildBox[] = [], blocks: readonly BuildSpot[] = []): number {
  return boxes.reduce((spots, box) => spots + shapeSize(box), blocks.length);
}

const NOTHING_THERE = new Set(["air", "cave_air", "void_air", "water"]);

/**
 * Whether every part is limited by `only` to spots where nothing is (air, water) or is a keep part: such a plan places
 * only where nothing is and breaks nothing, which is what onlyEmpty asks. A plan of keep parts only places nothing.
 */
export function onlyWhereNothingIs(boxes: readonly BuildBox[] = [], blocks: readonly BuildSpot[] = []): boolean {
  const parts = [...boxes, ...blocks];
  return parts.some((part) => part.keep !== true) && parts.every((part) => {
    if (part.keep === true) return true;
    const names = (part.only ?? "").split(",").map((name) => name.trim().toLowerCase().replace(/^minecraft:/, "")).filter(Boolean);
    return names.length > 0 && names.every((name) => NOTHING_THERE.has(name));
  });
}

/**
 * Boxes then single spots as plan parts for the mod, in order (later ones win per spot), checked but not expanded: a
 * plan may hold many thousand spots, which the mod works out itself.
 */
export function planParts(boxes: readonly BuildBox[] = [], blocks: readonly BuildSpot[] = []): PlanPart[] {
  if (boxes.length + blocks.length === 0) throw new Error("Nothing to build: give boxes or blocks.");
  if (boxes.length + blocks.length > MAX_PLAN_PARTS) throw new Error(`A plan is at most ${MAX_PLAN_PARTS} boxes and blocks; use bigger boxes.`);
  const parts: PlanPart[] = [];
  let low: BuildPoint | undefined;
  let high: BuildPoint | undefined;
  const extend = (point: BuildPoint) => {
    low = low ? { x: Math.min(low.x, point.x), y: Math.min(low.y, point.y), z: Math.min(low.z, point.z) } : point;
    high = high ? { x: Math.max(high.x, point.x), y: Math.max(high.y, point.y), z: Math.max(high.z, point.z) } : point;
  };
  const extras = (part: { block?: string | undefined; only?: string | undefined; keep?: boolean | undefined }, where: string) => {
    const block = part.block?.trim();
    if (!block && !part.keep) throw new Error(`${where} needs a block (air to remove what is there) or keep: true.`);
    // an empty only (an optional field filled with "") is no rule
    const only = part.only?.split(",").map((name) => name.trim()).filter(Boolean).join(",");
    return { ...(block ? { block } : {}), ...(only ? { only } : {}), ...(part.keep ? { keep: true as const } : {}) };
  };
  for (const box of boxes) {
    const from = corner(box.from);
    const to = corner(box.to);
    extend(from);
    extend(to);
    const where = `Box ${from.x} ${from.y} ${from.z} to ${to.x} ${to.y} ${to.z}`;
    parts.push({ from, to, ...extras(box, where), ...(box.fill && box.fill !== "solid" ? { fill: box.fill } : {}) });
  }
  for (const block of blocks) {
    const at = corner(block);
    extend(at);
    parts.push({ ...at, ...extras(block, `Block ${at.x} ${at.y} ${at.z}`) });
  }
  const volume = (high!.x - low!.x + 1) * (high!.y - low!.y + 1) * (high!.z - low!.z + 1);
  if (volume > MAX_PLAN_VOLUME) {
    throw new Error(`The plan spans ${volume} spots (${high!.x - low!.x + 1} x ${high!.y - low!.y + 1} x ${high!.z - low!.z + 1}); at most ${MAX_PLAN_VOLUME}.`);
  }
  return parts;
}

function corner(point: BuildPoint): BuildPoint {
  if (![point.x, point.y, point.z].every(Number.isFinite)) throw new Error("A corner needs numbers x, y and z.");
  return { x: Math.floor(point.x), y: Math.floor(point.y), z: Math.floor(point.z) };
}

/** How many spots a box covers. */
function shapeSize(box: BuildBox): number {
  const [x0, x1] = span(box.from.x, box.to.x);
  const [y0, y1] = span(box.from.y, box.to.y);
  const [z0, z1] = span(box.from.z, box.to.z);
  const dx = x1 - x0 + 1;
  const dy = y1 - y0 + 1;
  const dz = z1 - z0 + 1;
  const solid = dx * dy * dz;
  const innerXZ = Math.max(0, dx - 2) * Math.max(0, dz - 2);
  if (box.fill === "walls") return solid - innerXZ * dy;
  if (box.fill === "hollow") return solid - innerXZ * Math.max(0, dy - 2);
  return solid;
}

/**
 * Turns boxes and single blocks into one list of block placements for the mod's build action. Boxes come first, in
 * order, then single blocks, and a later entry for the same spot wins, so a single "air" block cuts a door into a wall.
 */
export function planBuild(boxes: readonly BuildBox[] = [], blocks: readonly BuildBlock[] = []): BuildBlock[] {
  const plan = new Map<string, BuildBlock>();
  const put = (x: number, y: number, z: number, block: string) => {
    const key = `${x},${y},${z}`;
    plan.delete(key);
    plan.set(key, { x, y, z, block });
    if (plan.size > MAX_BUILD_BLOCKS) {
      throw new Error(`A build is at most ${MAX_BUILD_BLOCKS} blocks; split it into several builds (for example one per wall or floor).`);
    }
  };
  for (const box of boxes) {
    const [x0, x1] = span(box.from.x, box.to.x);
    const [y0, y1] = span(box.from.y, box.to.y);
    const [z0, z1] = span(box.from.z, box.to.z);
    const volume = (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
    if (volume > 64 * MAX_BUILD_BLOCKS) throw new Error(`Box ${x0} ${y0} ${z0} to ${x1} ${y1} ${z1} is far too large to build.`);
    const fill = box.fill ?? "solid";
    const block = box.block;
    if (!block) throw new Error(`Box ${x0} ${y0} ${z0} to ${x1} ${y1} ${z1} needs a block (air to clear it).`);
    for (let y = y0; y <= y1; y++) {
      for (let x = x0; x <= x1; x++) {
        for (let z = z0; z <= z1; z++) {
          const side = x === x0 || x === x1 || z === z0 || z === z1;
          const cap = y === y0 || y === y1;
          if (fill === "hollow" && !side && !cap) continue;
          if (fill === "walls" && !side) continue;
          put(x, y, z, block);
        }
      }
    }
  }
  for (const block of blocks) put(Math.floor(block.x), Math.floor(block.y), Math.floor(block.z), block.block);
  return [...plan.values()];
}

function span(a: number, b: number): [number, number] {
  const low = Math.floor(Math.min(a, b));
  const high = Math.floor(Math.max(a, b));
  return [low, high];
}

/** How many of each block a plan needs (air excluded), for the tool's answer. */
export function materials(plan: readonly BuildBlock[]): Record<string, number> {
  const counts: Record<string, number> = {};
  for (const entry of plan) {
    const id = entry.block.trim().toLowerCase().replace(/\[.*$/, "").replace(/^minecraft:/, "").trim().replace(/ /g, "_");
    if (id === "air") continue;
    counts[id] = (counts[id] ?? 0) + 1;
  }
  return counts;
}
