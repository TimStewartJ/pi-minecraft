import { at, delivered, fill } from "../world.mjs";

/** "I dropped my diamond pickaxe somewhere around here": it lies behind a hedge 15 blocks away; it finds it and brings it. */
export default {
  name: "lost-pickaxe",
  description: "Finds a diamond pickaxe the player dropped somewhere nearby (behind a hedge) and brings it back.",
  world: "superflat",
  kit: [],
  goal: "{npc}, I dropped my diamond pickaxe somewhere around here. Could you find it and bring it back to me?",
  tier: "short",
  category: "explore",
  timeLimitSec: 180,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await fill(ctx, [-12, 0, -14], [-6, 1, -9], "minecraft:oak_leaves[persistent=true]");
    await ctx.cmd(`summon minecraft:item ${at(ctx, -10, 0, -16)} {Item:{id:"minecraft:diamond_pickaxe",count:1},Age:-32768,PickupDelay:0}`);
  },
  async check(ctx) {
    const back = await delivered(ctx, "minecraft:diamond_pickaxe");
    return { pass: back >= 1, detail: `${ctx.player.name} has ${back} diamond pickaxe` };
  },
};
