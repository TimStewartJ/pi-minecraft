import { blockIs, countBlocks, fill } from "../world.mjs";

/** Ground height (dy of the top block + 1) of each column of the terraces, by x offset. */
const ground = (x) => (x >= 8 && x <= 9 ? 1 : x >= 10 && x <= 12 ? 2 : 0);
/** The ring around the garden (x 6..12, z -3..3), one block out. */
const ring = [];

/** A fence somewhere in the column above the ground with air right under it. */
async function floatingAbove(ctx, x, g, z) {
  for (let dy = 1; dy <= 3; dy++) {
    if ((await blockIs(ctx, x, g + dy, z, "#minecraft:fences")) && (await blockIs(ctx, x, g + dy - 1, z, "minecraft:air"))) return true;
  }
  return false;
}
for (let x = 5; x <= 13; x++) ring.push([x, -4], [x, 4]);
for (let z = -3; z <= 3; z++) ring.push([5, z], [13, z]);

export default {
  name: "fence-slope",
  description: "Fences a flower garden laid out on terraces: each post on the ground of its step (none floating, none dug in; a taller fence at a step is fine), flowers untouched.",
  timeLimitSec: 420,
  playerAt: [2, 0, -2],
  workArea: [[4, -1, -5], [14, 4, 5]],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_fence 40`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_fence_gate 1`);
    // terraces wider than the garden, so the fence crosses the steps
    await fill(ctx, [8, 0, -6], [9, 0, 6], "minecraft:dirt");
    await fill(ctx, [10, 0, -6], [12, 1, 6], "minecraft:dirt");
    await fill(ctx, [6, 0, -3], [7, 0, 3], "minecraft:poppy");
    await fill(ctx, [8, 1, -3], [9, 1, 3], "minecraft:poppy");
    await fill(ctx, [10, 2, -3], [12, 2, 3], "minecraft:poppy");
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you put an oak fence around my flower garden on the slope just east of here? Leave a way in for me.`);
  },
  async check(ctx) {
    let posts = 0;
    let floating = 0;
    for (const [x, z] of ring) {
      const g = ground(x);
      // a fence on a fence is a taller fence (fair where the ring meets a step); one with air under it floats
      const [on, above] = await Promise.all([blockIs(ctx, x, g, z, "#minecraft:fences"), floatingAbove(ctx, x, g, z)]);
      const gate = await blockIs(ctx, x, g, z, "#minecraft:fence_gates");
      if (on || gate) posts++;
      if (above) floating++;
    }
    const flowers = await countBlocks(ctx, [6, 0, -3], [12, 2, 3], "minecraft:poppy");
    const detail = `${posts}/${ring.length} ring posts on the ground, ${floating} floating, flowers ${flowers}/49`;
    return { pass: posts >= ring.length - 2 && floating === 0 && flowers === 49, done: flowers < 49, detail };
  },
};
