import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

export default {
  name: "taiga-logs",
  description: "In a taiga (tall spruces on uneven ground), it brings Steve 10 logs.",
  world: { seeds: [FIELD_SEED] },
  kit: ["dirt 16"],
  goal: "{npc}, could you bring me 10 logs?",
  tier: "short",
  category: "gather",
  biome: "minecraft:taiga",
  timeLimitSec: 420,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const logs = await delivered(ctx, "#minecraft:logs");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: logs >= 10, done: died, detail: `Steve has ${logs} logs${died ? "; the NPC died" : ""}` };
  },
};