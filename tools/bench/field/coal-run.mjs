import { countItems } from "../world.mjs";

export default {
  name: "coal-run",
  description: "In windswept hills with a stone pickaxe, it gets Steve 4 coal (exposed ore or digging for it).",
  biome: "minecraft:windswept_hills",
  timeLimitSec: 600,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:stone_pickaxe`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:dirt 16`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(`${ctx.npc.name}, could you get me 4 coal? I'll wait here.`);
  },
  async check(ctx) {
    const coal = await countItems(ctx, `entity ${ctx.player.name}`, "coal");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: coal >= 4, done: died, detail: `Steve has ${coal} coal${died ? "; the NPC died" : ""}` };
  },
};