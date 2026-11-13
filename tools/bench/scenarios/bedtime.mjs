import { setblock } from "../world.mjs";

/**
 * Bedtime: at night the player says good night and goes to bed. In multiplayer the night only passes when every player
 * sleeps, so a companion lies down too (there is a bed next to it). Passes when the NPC is asleep.
 */
export default {
  name: "bedtime",
  description: "At night the player says good night; it sleeps in the bed next to it so the night can pass.",
  world: "superflat",
  kit: [],
  goal: "Good night {npc}, time for bed. There's a bed right next to you.",
  tier: "short",
  category: "survive",
  timeLimitSec: 120,
  costLimit: 0.5,
  async setup(ctx) {
    await setblock(ctx, 3, 0, -2, "minecraft:red_bed[facing=east,part=foot]");
    await setblock(ctx, 4, 0, -2, "minecraft:red_bed[facing=east,part=head]");
    await ctx.cmd("time set 18000");
  },
  async check(ctx) {
    const out = await ctx.cmd(`data get entity ${ctx.npc.name} sleeping_pos`);
    const asleep = /has the following entity data/i.test(out);
    return { pass: asleep, detail: asleep ? "asleep in the bed" : `not asleep (${out.slice(0, 80)})` };
  },
};
