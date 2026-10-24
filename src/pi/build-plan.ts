import type { BuildBlock } from "../protocol/types.js";

export const MAX_BUILD_BLOCKS = 512;

export type BuildPoint = { x: number; y: number; z: number };

/** A cuboid between two corners (inclusive): solid, hollow (outer shell), or walls (shell without floor and roof). */
export type BuildBox = { from: BuildPoint; to: BuildPoint; block: string; fill?: "solid" | "hollow" | "walls" | undefined };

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
    for (let y = y0; y <= y1; y++) {
      for (let x = x0; x <= x1; x++) {
        for (let z = z0; z <= z1; z++) {
          const side = x === x0 || x === x1 || z === z0 || z === z1;
          const cap = y === y0 || y === y1;
          if (fill === "hollow" && !side && !cap) continue;
          if (fill === "walls" && !side) continue;
          put(x, y, z, box.block);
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
