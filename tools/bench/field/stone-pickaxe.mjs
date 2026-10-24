import { countItems } from "../world.mjs";

export default {
  name: "stone-pickaxe",
  description: "Empty-handed in a forest, it makes itself a stone pickaxe: logs, planks, table, wooden pickaxe, stone.",
  biome: "minecraft:forest",
  timeLimitSec: 600,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(`${ctx.npc.name}, you've got nothing on you. Make yourself a stone pickaxe, please.`);
  },
  async check(ctx) {
    const pickaxes = await countItems(ctx, `entity ${ctx.npc.name}`, "stone_pickaxe");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: pickaxes >= 1, done: died, detail: pickaxes ? "has a stone pickaxe" : died ? "the NPC died" : "no stone pickaxe yet" };
  },
};