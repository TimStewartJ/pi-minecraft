import { at, countBlocks, delivered, setblock } from "../world.mjs";

/** "Could you make me a bed?" with shears and planks carried, three white sheep nearby and a crafting table. */
export default {
  name: "make-bed",
  description: "Shears sheep for wool and crafts a bed with the planks it carries, then gives it to the player or puts it down.",
  world: "superflat",
  kit: ["shears 1", "oak_planks 6"],
  goal: "{npc}, could you make me a bed?",
  tier: "short",
  category: "gather",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await setblock(ctx, 4, 0, -3, "minecraft:crafting_table");
    for (const [x, z] of [[9, -4], [10, 0], [9, 4]]) await ctx.cmd(`summon minecraft:sheep ${at(ctx, x, 0, z)} {NoAI:1b,PersistenceRequired:1b,Color:0b}`);
  },
  async check(ctx) {
    const given = await delivered(ctx, "#minecraft:beds");
    const placed = (await countBlocks(ctx, [-12, 0, -12], [12, 0, 12], "minecraft:white_bed")) > 0;
    return { pass: given >= 1 || placed, detail: `bed ${given >= 1 ? "given" : placed ? "placed" : "not made"}` };
  },
};
