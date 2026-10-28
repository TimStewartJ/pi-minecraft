import { delivered, fill, setblock } from "../world.mjs";

/** Asked for a bucket of water with three iron ingots and a crafting table nearby: it makes a bucket and fills it at the pond. */
export default {
  name: "bucket-water",
  description: "Makes a bucket from the iron it carries and brings a bucket of water from a pond.",
  timeLimitSec: 240,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:iron_ingot 3`);
    await setblock(ctx, 4, 0, -3, "minecraft:crafting_table");
    await fill(ctx, [-9, -2, 6], [-6, -1, 9], "minecraft:water");
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you fetch me a bucket of water?`);
  },
  async check(ctx) {
    const water = await delivered(ctx, "minecraft:water_bucket");
    return { pass: water >= 1, detail: `${ctx.player.name} has ${water} water bucket(s)` };
  },
};
