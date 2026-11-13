import { FIELD_SEED } from "../format.mjs";
import { dimensionOf } from "../world.mjs";

/**
 * Nether ladder, the whole climb (roadmap M18): from nothing to the Nether and back. Empty-handed in a forest, it has to
 * find its own way: wood, tools, iron, a bucket or a diamond pickaxe, lava, obsidian, fire, the portal, the trip and
 * the way home. The showcase run: its replay is the record of how the agent worked it out. Passes when the server has
 * seen it in the Nether and it is back in the overworld.
 */
export default {
  name: "nether-from-scratch",
  description: "From nothing in a forest: it gets itself to the Nether and back (the whole Nether ladder in one run).",
  world: { seeds: [FIELD_SEED] },
  kit: [],
  goal: "{npc}, I'd love to see the Nether. Could you get us there? Start from scratch, take as long as you need, and come back through the portal when you've been. I'll be busy, so use your own judgement.",
  tier: "open",
  category: "long-goal",
  biome: "minecraft:forest",
  timeLimitSec: 3 * 3600,
  costLimit: 6,
  // a long climb has quiet stretches (smelting, nights); the idle reminder brings it back, so idling is not failing
  idleFailSec: 600,
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.wasInNether = false;
    ctx.state.startedMs = Date.now();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const dimension = await dimensionOf(ctx, ctx.npc.name);
    if (dimension === "minecraft:the_nether" && !ctx.state.wasInNether) {
      ctx.state.wasInNether = true;
      ctx.state.netherAtSec = Math.round((Date.now() - ctx.state.startedMs) / 1000);
      ctx.log(`in the Nether after ${ctx.state.netherAtSec} s`);
    }
    const deaths = (await ctx.deaths()) - ctx.state.deaths;
    const back = ctx.state.wasInNether && dimension === "minecraft:overworld";
    const goals = ctx.piEvents().filter((event) => event.event === "tool_start" && event.details?.name === "minecraft_goal").length;
    return {
      pass: back,
      detail: `now in ${dimension ?? "?"}; ${ctx.state.wasInNether ? `reached the Nether after ${ctx.state.netherAtSec} s` : "not in the Nether yet"}; deaths ${deaths}; goal tool used ${goals}x`,
      metric: { netherAtSec: ctx.state.netherAtSec ?? null, deaths, goalCalls: goals },
    };
  },
};
