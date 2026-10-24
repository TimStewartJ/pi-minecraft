import { countBlocks } from "../world.mjs";

export default {
  name: "build-hut",
  description: "Builds a small oak-plank hut with walls, a doorway and a roof, leaving no scaffolding.",
  timeLimitSec: 480,
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_planks 128`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:dirt 16`);
  },
  async start(ctx) {
    await ctx.player.say(
      `${ctx.npc.name}, please build a small hut out of oak planks just east of you: 5 by 5 blocks, walls 3 high with a doorway, and a flat roof.`,
    );
  },
  async check(ctx) {
    // planks layer by layer near the NPC: walls and a roof-like layer (20+ planks; a wall layer has 16 at most) above
    // dirt above ground would be leftover scaffolding
    const layers = [];
    for (let dy = 0; dy <= 6; dy++) layers.push(await countBlocks(ctx, [-12, dy, -12], [16, dy, 12], "oak_planks"));
    const total = layers.reduce((sum, count) => sum + count, 0);
    const roof = layers.findLastIndex((count) => count >= 20);
    const dirt = await countBlocks(ctx, [-12, 0, -12], [16, 8, 12], "dirt");
    const pass = total >= 60 && roof >= 2 && dirt === 0;
    return { pass, detail: `${total} oak planks (by layer ${layers.join("/")}); ${dirt} dirt blocks left standing` };
  },
};