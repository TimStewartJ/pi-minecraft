import { FIELD_SEED } from "../format.mjs";
import { countItems, delivered } from "../world.mjs";

const EYES = 6;

/**
 * End ladder, rung 1: eyes of ender from what a trip to the Nether brings back, three blaze rods and six ender pearls
 * carried. Passes when it carries (or has handed Steve) six eyes of ender.
 */
export default {
  name: "end-eyes",
  description: "End rung 1: with 3 blaze rods and 6 ender pearls, it makes 6 eyes of ender.",
  world: { seeds: [FIELD_SEED] },
  kit: ["blaze_rod 3", "ender_pearl 6", "bread 4"],
  goal: "{npc}, could you make six eyes of ender? You're carrying the blaze rods and the ender pearls they take.",
  tier: "short",
  category: "gather",
  biome: "minecraft:plains",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [-4, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const carried = await countItems(ctx, `entity ${ctx.npc.name}`, "ender_eye");
    const given = await delivered(ctx, "ender_eye");
    const powder = await countItems(ctx, `entity ${ctx.npc.name}`, "blaze_powder");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: carried + given >= EYES && !died,
      done: died,
      detail: `eyes of ender: carried ${carried}, with Steve ${given}; blaze powder carried ${powder}${died ? "; the NPC died" : ""}`,
      metric: { eyes: carried + given, powder },
    };
  },
};
