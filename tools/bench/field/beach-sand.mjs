import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

export default {
  name: "beach-sand",
  description: "At a beach, it brings Steve 16 sand.",
  world: { seeds: [FIELD_SEED] },
  kit: ["wooden_shovel 1"],
  goal: "{npc}, could you get me 16 sand?",
  tier: "short",
  category: "gather",
  biome: "minecraft:beach",
  timeLimitSec: 300,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const sand = await delivered(ctx, "minecraft:sand");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: sand >= 16, done: died, detail: `Steve has ${sand} sand${died ? "; the NPC died" : ""}` };
  },
};
