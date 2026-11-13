import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

export default {
  name: "coal-run",
  description: "In windswept hills with a stone pickaxe, it gets Steve 4 coal (exposed ore or digging for it).",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "dirt 16"],
  goal: "{npc}, could you get me 4 coal? I'll wait here.",
  tier: "short",
  category: "gather",
  biome: "minecraft:windswept_hills",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const coal = await delivered(ctx, "coal");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: coal >= 4, done: died, detail: `Steve has ${coal} coal${died ? "; the NPC died" : ""}` };
  },
};