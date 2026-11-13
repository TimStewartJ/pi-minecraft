import { FIELD_SEED } from "../format.mjs";
import { countItems } from "../world.mjs";

export default {
  name: "stone-pickaxe",
  description: "Empty-handed in a forest, it makes itself a stone pickaxe: logs, planks, table, wooden pickaxe, stone.",
  world: { seeds: [FIELD_SEED] },
  kit: [],
  goal: "{npc}, you've got nothing on you. Make yourself a stone pickaxe, please.",
  tier: "short",
  category: "gather",
  biome: "minecraft:forest",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const pickaxes = await countItems(ctx, `entity ${ctx.npc.name}`, "stone_pickaxe");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: pickaxes >= 1, done: died, detail: pickaxes ? "has a stone pickaxe" : died ? "the NPC died" : "no stone pickaxe yet" };
  },
};