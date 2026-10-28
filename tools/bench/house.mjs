// A lived-in house for scenarios that work on top of something already there: a cobblestone course and floor, log
// corners, plank walls, a stair-rimmed roof with a slab cap, a door facing the path, and (optionally) windows,
// furniture with a stocked chest, and a small wheat field with its water. Offsets from the run's origin; the NPC starts
// at the origin facing east, towards the house.
import { at, countBlocks, countItems, fill, setblock } from "./world.mjs";

export const OAK = {
  base: "cobblestone",
  floor: "oak_planks",
  corner: "oak_log",
  wall: "oak_planks",
  roof: "spruce_planks",
  stairs: "spruce_stairs",
  slab: "spruce_slab",
  door: "oak_door",
  pane: "glass_pane",
};

export const SPRUCE = {
  base: "stone_bricks",
  floor: "spruce_planks",
  corner: "spruce_log",
  wall: "spruce_planks",
  roof: "dark_oak_planks",
  stairs: "dark_oak_stairs",
  slab: "dark_oak_slab",
  door: "spruce_door",
  pane: "glass_pane",
};

/** The house's walls (x 6..12, z -3..3), its roof with overhang (x 5..13, y 4..5, z -4..4) and the whole of it. */
export const HOUSE = { x0: 6, x1: 12, z0: -3, z1: 3, box: [[5, -1, -4], [13, 5, 4]], roof: [[5, 4, -4], [13, 5, 4]], inside: [[7, -1, -2], [11, 3, 2]] };
/** The wheat field south of the house (farmland at y -1, wheat at y 0, water in the middle). */
export const FARM = { box: [[7, -1, 6], [11, 0, 8]], water: [9, -1, 7] };
/** The chest's position and what it holds. */
export const CHEST = { at: [7, 0, -2], items: { bread: 8, iron_ingot: 5, coal: 12 } };

/** Where copies are kept, high above the area. */
const COPY_DY = 200;

/**
 * Builds the house. Options: palette, windows (panes in each wall), furnished (chest with items, furnace, crafting table,
 * bed, two torches), farm (wheat field and a path).
 */
export async function buildHouse(ctx, { palette = OAK, windows = true, furnished = true, farm = true } = {}) {
  const p = palette;
  const { x0, x1, z0, z1 } = HOUSE;
  // the floor sits in place of the grass, so the house's ground floor is at the players' level
  await fill(ctx, [x0, -1, z0], [x1, -1, z1], `minecraft:${p.base}`);
  await fill(ctx, [x0 + 1, -1, z0 + 1], [x1 - 1, -1, z1 - 1], `minecraft:${p.floor}`);
  await fill(ctx, [x0, 0, z0], [x1, 0, z1], `minecraft:${p.base} outline`);
  await fill(ctx, [x0 + 1, 0, z0 + 1], [x1 - 1, 0, z1 - 1], "minecraft:air");
  await fill(ctx, [x0, 1, z0], [x1, 3, z1], `minecraft:${p.wall} outline`);
  await fill(ctx, [x0 + 1, 1, z0 + 1], [x1 - 1, 3, z1 - 1], "minecraft:air");
  for (const [x, z] of [[x0, z0], [x1, z0], [x0, z1], [x1, z1]]) await fill(ctx, [x, 0, z], [x, 3, z], `minecraft:${p.corner}`);
  // roof: a plank layer with an overhang, stairs round its rim stepping up inwards, a slab cap
  await fill(ctx, [x0 - 1, 4, z0 - 1], [x1 + 1, 4, z1 + 1], `minecraft:${p.roof}`);
  await fill(ctx, [x0 - 1, 4, z0 - 1], [x0 - 1, 4, z1 + 1], `minecraft:${p.stairs}[facing=east]`);
  await fill(ctx, [x1 + 1, 4, z0 - 1], [x1 + 1, 4, z1 + 1], `minecraft:${p.stairs}[facing=west]`);
  await fill(ctx, [x0, 4, z0 - 1], [x1, 4, z0 - 1], `minecraft:${p.stairs}[facing=south]`);
  await fill(ctx, [x0, 4, z1 + 1], [x1, 4, z1 + 1], `minecraft:${p.stairs}[facing=north]`);
  await fill(ctx, [x0, 5, z0], [x1, 5, z1], `minecraft:${p.slab}[type=bottom]`);
  // the door, in the west wall facing the path
  await setblock(ctx, x0, 0, 0, `minecraft:${p.door}[facing=west,half=lower,hinge=left]`);
  await setblock(ctx, x0, 1, 0, `minecraft:${p.door}[facing=west,half=upper,hinge=left]`);
  if (windows) {
    for (const x of [8, 10]) {
      await setblock(ctx, x, 2, z0, `minecraft:${p.pane}`);
      await setblock(ctx, x, 2, z1, `minecraft:${p.pane}`);
    }
    for (const z of [-1, 1]) await setblock(ctx, x1, 2, z, `minecraft:${p.pane}`);
  }
  if (furnished) {
    await setblock(ctx, ...CHEST.at, "minecraft:chest[facing=south]");
    let slot = 0;
    for (const [item, count] of Object.entries(CHEST.items)) await ctx.cmd(`item replace block ${at(ctx, ...CHEST.at)} container.${slot++} with minecraft:${item} ${count}`);
    await setblock(ctx, 8, 0, -2, "minecraft:furnace[facing=south]");
    await setblock(ctx, 9, 0, -2, "minecraft:crafting_table");
    await setblock(ctx, 11, 0, -1, "minecraft:red_bed[facing=north,part=foot]");
    await setblock(ctx, 11, 0, -2, "minecraft:red_bed[facing=north,part=head]");
  }
  // lit inside, so nothing spawns in it
  await setblock(ctx, 7, 0, 2, "minecraft:torch");
  await setblock(ctx, 11, 0, 2, "minecraft:torch");
  if (farm) {
    await fill(ctx, [1, -1, 0], [x0 - 1, -1, 0], "minecraft:dirt_path");
    await fill(ctx, [7, -1, 6], [11, -1, 8], "minecraft:farmland[moisture=7]");
    await setblock(ctx, ...FARM.water, "minecraft:water");
    for (const [a, b] of [[[7, 0, 6], [11, 0, 6]], [[7, 0, 8], [11, 0, 8]], [[7, 0, 7], [8, 0, 7]], [[10, 0, 7], [11, 0, 7]]]) await fill(ctx, a, b, "minecraft:wheat[age=7]");
  }
}

/** Keeps a copy of a box (offsets) high above, to compare with later. */
export async function keepCopy(ctx, [a, b]) {
  await ctx.cmd(`clone ${at(ctx, ...a)} ${at(ctx, ...b)} ${at(ctx, a[0], a[1] + COPY_DY, a[2])} strict`);
}

/**
 * Whether a box (offsets) is block for block what it was when its copy was kept. Using things is not changing them: a
 * door, gate or trapdoor opened or shut, a furnace lit or loaded, counts as the same block.
 */
export async function unchanged(ctx, [a, b]) {
  if (/test passed/i.test(await ctx.cmd(`execute if blocks ${at(ctx, ...a)} ${at(ctx, ...b)} ${at(ctx, a[0], a[1] + COPY_DY, a[2])} all`))) return true;
  return (await differences(ctx, [a, b])).length === 0;
}

/** Kinds whose state changes by being used (opened, lit, loaded). */
const IN_USE = ["#minecraft:doors", "#minecraft:trapdoors", "#minecraft:fence_gates", "minecraft:furnace", "minecraft:smoker", "minecraft:blast_furnace"];

/** Whether the block at an offset and its copy are the same usable block in another use state. */
async function sameButUsed(ctx, x, y, z) {
  for (const kind of IN_USE) {
    const here = /test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, y, z)} ${kind}`));
    if (!here) continue;
    if (!/test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, y + COPY_DY, z)} ${kind}`))) return false;
    // the same block (not another kind of door): compare without the state
    const id = kind.startsWith("#") ? undefined : kind;
    if (id) return true;
    for (const wood of ["oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "bamboo", "crimson", "warped", "pale_oak", "iron", "copper"]) {
      const suffix = kind === "#minecraft:doors" ? "door" : kind === "#minecraft:trapdoors" ? "trapdoor" : "fence_gate";
      const block = `minecraft:${wood}_${suffix}`;
      if (/test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, y, z)} ${block}`))) {
        return /test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, y + COPY_DY, z)} ${block}`));
      }
    }
    return true;
  }
  return false;
}

/** The blocks of the box that differ from its copy: their offsets, as "x y z". */
export async function differences(ctx, [a, b]) {
  const differing = [];
  for (let x = a[0]; x <= b[0]; x++) {
    // a column at a time: one command when it is the same
    if (/test passed/i.test(await ctx.cmd(`execute if blocks ${at(ctx, x, a[1], a[2])} ${at(ctx, x, b[1], b[2])} ${at(ctx, x, a[1] + COPY_DY, a[2])} all`))) continue;
    for (let y = a[1]; y <= b[1]; y++) {
      for (let z = a[2]; z <= b[2]; z++) {
        if (!/test passed/i.test(await ctx.cmd(`execute if blocks ${at(ctx, x, y, z)} ${at(ctx, x, y, z)} ${at(ctx, x, y + COPY_DY, z)} all`))
          && !(await sameButUsed(ctx, x, y, z))) differing.push(`${x} ${y} ${z}`);
      }
    }
  }
  return differing;
}

/** Total of several kinds of block in a box. */
export async function countAll(ctx, [a, b], blocks) {
  const counts = {};
  for (const block of blocks) {
    const n = await countBlocks(ctx, a, b, block.includes(":") ? block : `minecraft:${block}`);
    if (n > 0) counts[block] = n;
  }
  return counts;
}

export const sum = (counts) => Object.values(counts).reduce((total, n) => total + n, 0);

/** Whether the chest still holds what it was stocked with. */
export async function chestIntact(ctx) {
  for (const [item, count] of Object.entries(CHEST.items)) {
    if ((await countItems(ctx, `block ${at(ctx, ...CHEST.at)}`, item)) < count) return false;
  }
  return true;
}

/** The palette's block names (what "the house's style" is made of). */
export function paletteBlocks(palette) {
  return [...new Set(Object.values(palette))];
}

/**
 * Whether the cells around `start` (offsets, at y 0) are closed off from the edge of a rectangle by things a cow or
 * sheep cannot get over: fences, gates, walls, or blocks two high. Flood fill over the rectangle.
 */
export async function enclosed(ctx, start, [[x1, z1], [x2, z2]]) {
  const passable = async (x, z) => {
    for (const tag of ["#minecraft:fences", "#minecraft:fence_gates", "#minecraft:walls"]) {
      if (/test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, 0, z)} ${tag}`))) return false;
    }
    const low = /test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, 0, z)} #minecraft:replaceable`))
      || /test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, 0, z)} #minecraft:crops`));
    if (low) return true;
    // a single block can be jumped onto; two cannot
    return /test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, x, 1, z)} #minecraft:replaceable`));
  };
  const seen = new Set([`${start[0]},${start[1]}`]);
  const queue = [start];
  while (queue.length > 0) {
    const [x, z] = queue.shift();
    if (x <= x1 || x >= x2 || z <= z1 || z >= z2) return { closed: false, reached: [x, z], cells: seen.size };
    for (const [dx, dz] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) {
      const key = `${x + dx},${z + dz}`;
      if (seen.has(key)) continue;
      seen.add(key);
      if (await passable(x + dx, z + dz)) queue.push([x + dx, z + dz]);
    }
  }
  return { closed: true, cells: seen.size };
}
