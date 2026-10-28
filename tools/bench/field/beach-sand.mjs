import { delivered } from "../world.mjs";

export default {
  name: "beach-sand",
  description: "At a beach, it brings Steve 16 sand.",
  biome: "minecraft:beach",
  timeLimitSec: 300,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:wooden_shovel 1`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(`${ctx.npc.name}, could you get me 16 sand?`);
  },
  async check(ctx) {
    const sand = await delivered(ctx, "minecraft:sand");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: sand >= 16, done: died, detail: `Steve has ${sand} sand${died ? "; the NPC died" : ""}` };
  },
};
