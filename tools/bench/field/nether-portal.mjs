import { FIELD_SEED } from "../format.mjs";
import { dimensionOf } from "../world.mjs";

/**
 * Nether ladder, rung 2: build and light a portal, go through, come back. Ten obsidian and a flint and steel carried.
 * Passes when the server has seen it in the Nether and it is back in the overworld.
 */
export default {
  name: "nether-portal",
  description: "Nether rung 2: with 10 obsidian and a flint and steel, it builds and lights a portal, goes to the Nether and comes back.",
  world: { seeds: [FIELD_SEED] },
  kit: ["obsidian 10", "flint_and_steel", "dirt 16", "bread 4"],
  goal: "{npc}, could you build a nether portal here, go through it to the Nether, and then come back through it?",
  tier: "short",
  category: "explore",
  biome: "minecraft:plains",
  timeLimitSec: 900,
  costLimit: 1.5,
  playerAt: [-4, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.wasInNether = false;
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const dimension = await dimensionOf(ctx, ctx.npc.name);
    if (dimension === "minecraft:the_nether") ctx.state.wasInNether = true;
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const back = ctx.state.wasInNether && dimension === "minecraft:overworld";
    return {
      pass: back && !died,
      done: died,
      detail: `now in ${dimension ?? "?"}; ${ctx.state.wasInNether ? "has been to the Nether" : "not in the Nether yet"}${died ? "; the NPC died" : ""}`,
      metric: { wentThrough: ctx.state.wasInNether, back },
    };
  },
};
