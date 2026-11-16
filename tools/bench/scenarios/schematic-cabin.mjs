import { mkdirSync, writeFileSync } from "node:fs";
import path from "node:path";
import { spongeSchematic } from "../nbt.mjs";
import { blockIs, countBlocks } from "../world.mjs";

/**
 * The cabin: 5 x 4 x 5, a cobblestone floor, oak plank walls two high with an oak door in the north wall and a glass
 * pane in the east and west walls, and a flat plank roof. 25 cobblestone, 53 planks, a door and 2 panes.
 */
const SIZE = 5;
function cabinBlock(x, y, z) {
  if (y === 0) return "minecraft:cobblestone";
  if (y === 3) return "minecraft:oak_planks";
  const wall = x === 0 || x === SIZE - 1 || z === 0 || z === SIZE - 1;
  if (!wall) return "minecraft:air";
  if (x === 2 && z === 0) return `minecraft:oak_door[facing=north,half=${y === 1 ? "lower" : "upper"},hinge=left,open=false,powered=false]`;
  if (y === 2 && z === 2 && (x === 0 || x === SIZE - 1)) return "minecraft:glass_pane";
  return "minecraft:oak_planks";
}

/** The cabin's spot x, z (of its file) where it stands turned clockwise by `turns` quarters. */
function turned(x, z, turns) {
  let [tx, tz] = [x, z];
  for (let t = 0; t < turns; t++) [tx, tz] = [SIZE - 1 - tz, tx];
  return [tx, tz];
}

export default {
  name: "schematic-cabin",
  description: "Builds a cabin from a schematic file it is given, making the planks and door it needs from the logs it carries.",
  world: "superflat",
  kit: ["oak_log 20", "cobblestone 25", "glass_pane 2", "dirt 16"],
  goal: "{npc}, I saved a schematic named cabin for you. Build it just east of you, please, with what you carry.",
  tier: "short",
  category: "build",
  timeLimitSec: 900,
  costLimit: 1.0,
  // west of the NPC, clear of where the cabin goes (east): at [3, 0, 3] he stood in its corner, the NPC could not place
  // the blocks there and asked him to step out (2026-11-16, four runs)
  playerAt: [-3, 0, 3],
  async setup(ctx) {
    mkdirSync(ctx.schematicsDir, { recursive: true });
    writeFileSync(path.join(ctx.schematicsDir, "cabin.schem"), spongeSchematic({ sizeX: SIZE, sizeY: 4, sizeZ: SIZE, blockAt: cabinBlock }));
  },
  async check(ctx) {
    // the floor: the layer (on the ground or in it) with the most cobblestone; its corner is the cabin's
    let floor;
    for (const dy of [-1, 0, 1]) {
      const count = await countBlocks(ctx, [-6, dy, -14], [22, dy, 14], "cobblestone");
      if (!floor || count > floor.count) floor = { dy, count };
    }
    if (!floor || floor.count < 20) return { pass: false, detail: `no cobblestone floor (${floor?.count ?? 0} at most in a layer)` };
    let minX = Infinity;
    let minZ = Infinity;
    for (let dx = -6; dx <= 22; dx++) {
      for (let dz = -14; dz <= 14; dz++) {
        if (await blockIs(ctx, dx, floor.dy, dz, "cobblestone")) {
          minX = Math.min(minX, dx);
          minZ = Math.min(minZ, dz);
        }
      }
    }
    // every spot of the file, in the best of the four ways round (the door's half and facing not counted)
    let best = { matched: 0, total: 0, turns: 0, wrong: [] };
    for (let turns = 0; turns < 4; turns++) {
      let matched = 0;
      let total = 0;
      const wrong = [];
      for (let y = 0; y < 4; y++) {
        for (let z = 0; z < SIZE; z++) {
          for (let x = 0; x < SIZE; x++) {
            const want = cabinBlock(x, y, z).replace(/\[.*$/, "");
            const [tx, tz] = turned(x, z, turns);
            total++;
            if (await blockIs(ctx, minX + tx, floor.dy + y, minZ + tz, want)) matched++;
            else if (wrong.length < 6) wrong.push(`${want.replace("minecraft:", "")} at ${minX + tx} ${floor.dy + y} ${minZ + tz}`);
          }
        }
      }
      if (matched > best.matched) best = { matched, total, turns, wrong };
    }
    const dirt = await countBlocks(ctx, [-6, 0, -14], [22, 8, 14], "dirt");
    const pass = best.matched >= best.total - 2 && dirt === 0;
    return {
      pass,
      detail: `${best.matched} of ${best.total} spots as the schematic says (turned ${best.turns * 90}); ${dirt} dirt left standing${best.wrong.length ? `; not as planned: ${best.wrong.join(", ")}` : ""}`,
    };
  },
};
