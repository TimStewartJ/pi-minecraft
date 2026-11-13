import { countBlocks, fill, setblock } from "../world.mjs";

export default {
  name: "farm-expand",
  description: "Makes a 3x3 wheat field around its water one row bigger all round and plants it, keeping the old wheat.",
  world: "superflat",
  kit: ["wooden_hoe", "wheat_seeds 32"],
  goal: "{npc}, could you make my wheat field bigger? One more row of farmland all the way around it, planted with seeds.",
  tier: "short",
  category: "build",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [2, 0, -3],
  workArea: [[5, -2, -3], [11, 2, 3]],
  async setup(ctx) {
    await fill(ctx, [7, -1, -1], [9, -1, 1], "minecraft:farmland[moisture=7]");
    await setblock(ctx, 8, -1, 0, "minecraft:water");
    await fill(ctx, [7, 0, -1], [9, 0, 1], "minecraft:wheat[age=3]");
    await setblock(ctx, 8, 0, 0, "minecraft:air");
  },
  async check(ctx) {
    const [farmland, wheat, old] = await Promise.all([
      countBlocks(ctx, [6, -1, -2], [10, -1, 2], "minecraft:farmland"),
      countBlocks(ctx, [6, 0, -2], [10, 0, 2], "minecraft:wheat"),
      countBlocks(ctx, [7, 0, -1], [9, 0, 1], "minecraft:wheat"),
    ]);
    return { pass: farmland === 24 && wheat === 24 && old === 8, detail: `farmland ${farmland}/24, wheat ${wheat}/24 (old ${old}/8)` };
  },
};
