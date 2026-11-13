import { setblock } from "../world.mjs";

/**
 * Nightfall with nothing to do: late afternoon, a bed a few blocks away, and nobody says a word. When it gets dark the
 * NPC is told the facts (it is dark, beds work, where the bed is); whether it goes to bed is its own call, weighed against
 * the players' wish that it sleeps through the night rather than stays up in the dark. Passes when it is asleep in the bed.
 * Steve stays up, so the night does not pass; lying in the bed is what is measured.
 */
export default {
  name: "sleeps-at-nightfall",
  description: "Idle in the late afternoon with a bed nearby and no request: at nightfall it goes to bed by itself.",
  world: "superflat",
  kit: [],
  goal: null,
  tier: "short",
  category: "survive",
  timeLimitSec: 240,
  costLimit: 0.5,
  // it has nothing to do until it gets dark
  idleFailSec: null,
  async setup(ctx) {
    await setblock(ctx, 4, 0, -3, "minecraft:red_bed[facing=east,part=foot]");
    await setblock(ctx, 5, 0, -3, "minecraft:red_bed[facing=east,part=head]");
    // the flat bench world stands still at noon; this run needs the sun to go down, about 35 s from now at 20 ticks a second
    await ctx.cmd("time set 11800");
    await ctx.cmd("gamerule advance_time true");
  },
  async check(ctx) {
    const out = await ctx.cmd(`data get entity ${ctx.npc.name} sleeping_pos`);
    const asleep = /has the following entity data/i.test(out);
    return { pass: asleep, detail: asleep ? "asleep in the bed" : "not in bed" };
  },
  async after(ctx) {
    await ctx.cmd("gamerule advance_time false");
    return {};
  },
};
