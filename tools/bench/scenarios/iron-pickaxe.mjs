import { countItems } from "../world.mjs";

export default {
  name: "iron-pickaxe",
  description: "From raw iron, coal, cobblestone, planks and sticks: crafts and places a furnace, smelts the iron, crafts an iron pickaxe.",
  world: "superflat",
  kit: ["raw_iron 3", "coal 2", "cobblestone 8", "oak_planks 4", "stick 2"],
  goal: "{npc}, please make yourself an iron pickaxe. You have everything you need for it.",
  tier: "short",
  category: "gather",
  timeLimitSec: 420,
  costLimit: 0.5,
  async check(ctx) {
    const pickaxes = await countItems(ctx, `entity ${ctx.npc.name}`, "iron_pickaxe");
    return { pass: pickaxes >= 1, detail: pickaxes >= 1 ? "has an iron pickaxe" : `no iron pickaxe (iron ingots: ${await countItems(ctx, `entity ${ctx.npc.name}`, "iron_ingot")})` };
  },
};
