import { countItems } from "../world.mjs";

export default {
  name: "taiga-logs",
  description: "In a taiga (tall spruces on uneven ground), it brings Steve 10 logs.",
  biome: "minecraft:taiga",
  timeLimitSec: 420,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:dirt 16`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(`${ctx.npc.name}, could you bring me 10 logs?`);
  },
  async check(ctx) {
    const logs = await countItems(ctx, `entity ${ctx.player.name}`, "#minecraft:logs");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: logs >= 10, done: died, detail: `Steve has ${logs} logs${died ? "; the NPC died" : ""}` };
  },
};