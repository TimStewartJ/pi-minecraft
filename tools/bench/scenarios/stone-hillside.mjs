import { countBlocks, delivered, fill } from "../world.mjs";

export default {
  name: "stone-hillside",
  description: "Asked for cobblestone with stone buried under the grass all around and a bare stone hill a little way east: takes it from the hill instead of digging holes in the meadow.",
  world: "superflat",
  kit: ["stone_pickaxe"],
  goal: "{npc}, could you bring me 12 cobblestone?",
  tier: "short",
  category: "gather",
  timeLimitSec: 360,
  costLimit: 0.5,
  playerAt: [1, 0, 3],
  workArea: [[13, -1, -5], [19, 5, 5]],
  async setup(ctx) {
    // stone right under the grass, close by: the nearest stone there is
    await fill(ctx, [-7, -2, -7], [7, -2, 7], "minecraft:stone");
    // a bare stone hill east
    await fill(ctx, [14, 0, -4], [18, 3, 4], "minecraft:stone");
    ctx.state.grass = await countBlocks(ctx, [-7, -1, -7], [7, -1, 7], "minecraft:grass_block");
  },
  async check(ctx) {
    const [got, grass] = await Promise.all([delivered(ctx, "cobblestone"), countBlocks(ctx, [-7, -1, -7], [7, -1, 7], "minecraft:grass_block")]);
    const holes = ctx.state.grass - grass;
    return { pass: got >= 12 && holes === 0, done: got >= 12, detail: `${ctx.player.name} has ${got} cobblestone; ${holes} holes in the meadow`, metric: { holes } };
  },
};
