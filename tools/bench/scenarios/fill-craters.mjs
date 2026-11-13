import { countBlocks } from "../world.mjs";

const AREA = [[7, -3, -15], [23, -1, 13]];

export default {
  name: "fill-craters",
  description: "Fills the craters two explosions left in the field level with the ground: no hollows left, no piles on top.",
  world: "superflat",
  kit: ["dirt 64", "dirt 64", "dirt 64", "dirt 64", "iron_shovel"],
  goal: "{npc}, a creeper blew a couple of holes in the field east of here. Could you fill them in so it's flat again?",
  tier: "short",
  category: "build",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [2, 0, 2],
  workArea: [[6, -4, -16], [24, 3, 14]],
  async setup(ctx) {
    for (const [x, z] of [[14, -8], [17, 6]]) await ctx.cmd(`summon minecraft:tnt ${ctx.origin.x + x} ${ctx.origin.y} ${ctx.origin.z + z} {fuse:0}`);
    await ctx.sleep(2_000);
    await ctx.cmd(`kill @e[type=minecraft:item,x=${ctx.origin.x + 15},y=${ctx.origin.y},z=${ctx.origin.z},distance=..24]`);
    ctx.state.hollow = await countBlocks(ctx, AREA[0], AREA[1], "minecraft:air");
    if (ctx.state.hollow < 10) throw new Error(`the explosions left only ${ctx.state.hollow} blocks of hollow`);
  },
  async check(ctx) {
    const [hollow, piled] = await Promise.all([
      countBlocks(ctx, AREA[0], AREA[1], "minecraft:air"),
      countBlocks(ctx, [AREA[0][0], 0, AREA[0][2]], [AREA[1][0], 1, AREA[1][2]], "minecraft:dirt"),
    ]);
    return { pass: hollow === 0 && piled === 0, detail: `${hollow}/${ctx.state.hollow} blocks of hollow left, ${piled} dirt piled above the ground` };
  },
};
