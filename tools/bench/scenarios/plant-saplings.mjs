import { countBlocks } from "../world.mjs";

/** Six saplings in its pockets: asked to plant them around here, spaced so they can grow. */
export default {
  name: "plant-saplings",
  description: "Plants the six oak saplings it carries around the area.",
  timeLimitSec: 180,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_sapling 6`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you plant those saplings you've got around here, spaced out so they can grow into trees?`);
  },
  async check(ctx) {
    const planted = await countBlocks(ctx, [-16, 0, -16], [16, 0, 16], "minecraft:oak_sapling");
    return { pass: planted >= 5, detail: `${planted} saplings planted` };
  },
};
