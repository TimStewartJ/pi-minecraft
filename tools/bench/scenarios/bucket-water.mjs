import { delivered, fill, setblock } from "../world.mjs";

/** Asked for a bucket of water with three iron ingots and a crafting table nearby: it makes a bucket and fills it at the pond. */
export default {
  name: "bucket-water",
  description: "Makes a bucket from the iron it carries and brings a bucket of water from a pond.",
  world: "superflat",
  kit: ["iron_ingot 3"],
  goal: "{npc}, could you fetch me a bucket of water?",
  tier: "short",
  category: "gather",
  timeLimitSec: 240,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await setblock(ctx, 4, 0, -3, "minecraft:crafting_table");
    await fill(ctx, [-9, -2, 6], [-6, -1, 9], "minecraft:water");
  },
  async check(ctx) {
    const water = await delivered(ctx, "minecraft:water_bucket");
    return { pass: water >= 1, detail: `${ctx.player.name} has ${water} water bucket(s)` };
  },
};
