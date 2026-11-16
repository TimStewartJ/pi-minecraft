// Helpers for natural-world scenarios that place things on the land or measure it: the height of the ground at a
// column, loading an area first, and counting blocks over a box too big for one clone. Coordinates are absolute unless
// a name says offsets.
import { countBlocks } from "./world.mjs";

/** Forceloads a rectangle (absolute x, z) and waits until its corners and middle are loaded. */
export async function loadArea(ctx, x1, z1, x2, z2, timeoutMs = 120_000) {
  await ctx.cmd(`forceload add ${x1} ${z1} ${x2} ${z2}`, 120_000);
  const points = [[x1, z1], [x2, z2], [x1, z2], [x2, z1], [Math.round((x1 + x2) / 2), Math.round((z1 + z2) / 2)]];
  const until = Date.now() + timeoutMs;
  for (;;) {
    let all = true;
    for (const [x, z] of points) if (!/test passed/i.test(await ctx.cmd(`execute if loaded ${x} 64 ${z}`))) all = false;
    if (all) return;
    if (Date.now() > until) throw new Error(`the area ${x1} ${z1} ${x2} ${z2} did not load`);
    await ctx.sleep(1_000);
  }
}

export async function unloadArea(ctx, x1, z1, x2, z2) {
  await ctx.cmd(`forceload remove ${x1} ${z1} ${x2} ${z2}`).catch(() => {});
}

const OVER = (x, z) => `execute positioned ${x} 0 ${z} positioned over motion_blocking_no_leaves`;

/** The y one stands at on a (loaded) column: the first free block over its ground, water or leaves aside; undefined if unknown. */
export async function surfaceY(ctx, x, z) {
  await ctx.cmd(`kill @e[type=minecraft:marker,tag=bench_probe]`);
  await ctx.cmd(`${OVER(x, z)} run summon minecraft:marker ~ ~ ~ {Tags:["bench_probe"]}`);
  const out = await ctx.cmd(`data get entity @e[type=minecraft:marker,tag=bench_probe,limit=1] Pos[1]`);
  await ctx.cmd(`kill @e[type=minecraft:marker,tag=bench_probe]`);
  const match = /data: (-?[\d.]+)d/.exec(out);
  return match ? Math.round(Number(match[1])) : undefined;
}

/** Whether the top of a (loaded) column is dry, solid ground: not water, lava, ice, snow powder or a tree trunk. */
export async function dryTop(ctx, x, z) {
  for (const block of ["minecraft:water", "minecraft:lava", "#minecraft:ice", "minecraft:powder_snow", "#minecraft:logs"]) {
    if (/test passed/i.test(await ctx.cmd(`${OVER(x, z)} if block ~ ~-1 ~ ${block}`))) return false;
  }
  return true;
}

/**
 * The nearest dry column to x, z (spiralling out in steps of `step`, up to `rings` rings), with the y one stands at
 * there: { x, y, z }, or undefined. The columns must be loaded.
 */
export async function dryGroundNear(ctx, x, z, { step = 2, rings = 8 } = {}) {
  for (let ring = 0; ring <= rings; ring++) {
    for (let i = -ring; i <= ring; i++) {
      for (let j = -ring; j <= ring; j++) {
        if (Math.max(Math.abs(i), Math.abs(j)) !== ring) continue;
        const [cx, cz] = [x + i * step, z + j * step];
        if (!(await dryTop(ctx, cx, cz))) continue;
        const y = await surfaceY(ctx, cx, cz);
        if (y !== undefined) return { x: cx, y, z: cz };
      }
    }
  }
  return undefined;
}

/** Eight compass words for the direction from one point to another (north is -z, east is +x). */
export function compass(from, to) {
  const angle = Math.atan2(to.x - from.x, -(to.z - from.z));
  const names = ["north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"];
  return names[((Math.round(angle / (Math.PI / 4)) % 8) + 8) % 8];
}

/**
 * How many blocks of a kind are in a box (offsets) of any size: counted in tiles small enough for one clone, each copied
 * high enough above to be clear of the box but under the top of the world.
 */
export async function countBlocksTiled(ctx, [x1, y1, z1], [x2, y2, z2], block, tile = 16) {
  const [lo, hi] = [[Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2)], [Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2)]];
  const scratchDy = Math.min(120, 318 - (ctx.origin.y + hi[1]));
  if (scratchDy <= hi[1] - lo[1]) throw new Error(`no room above the box to count ${block} in`);
  let total = 0;
  for (let x = lo[0]; x <= hi[0]; x += tile) {
    for (let z = lo[2]; z <= hi[2]; z += tile) {
      total += await countBlocks(ctx, [x, lo[1], z], [Math.min(x + tile - 1, hi[0]), hi[1], Math.min(z + tile - 1, hi[2])], block, scratchDy);
    }
  }
  return total;
}
