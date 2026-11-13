import { FIELD_SEED } from "../format.mjs";
import { countItems } from "../world.mjs";

/**
 * A chain of jobs on natural terrain: an iron pickaxe from scratch. It has a stone pickaxe, some planks and food, and
 * has to find iron and coal, get cobblestone, make a crafting table and a furnace, smelt the iron and craft the pickaxe.
 */
export default {
  name: "iron-tools",
  description: "In windswept hills with a stone pickaxe and planks: finds iron and coal, makes a furnace, smelts, crafts an iron pickaxe.",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "oak_planks 12", "dirt 16", "bread 6"],
  goal: "{npc}, could you make yourself an iron pickaxe? You'll have to find the iron and coal around here.",
  tier: "short",
  category: "gather",
  biome: "minecraft:windswept_hills",
  timeLimitSec: 1200,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const [pickaxes, ingots, raw] = await Promise.all(
      ["iron_pickaxe", "iron_ingot", "raw_iron"].map((item) => countItems(ctx, `entity ${ctx.npc.name}`, item)),
    );
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: pickaxes >= 1,
      done: died,
      detail: `iron pickaxe ${pickaxes}, iron ingots ${ingots}, raw iron ${raw}${died ? "; the NPC died" : ""}`,
    };
  },
};
