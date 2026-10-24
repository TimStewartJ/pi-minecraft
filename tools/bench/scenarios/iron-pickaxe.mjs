import { countItems } from "../world.mjs";

export default {
  name: "iron-pickaxe",
  description: "From raw iron, coal, cobblestone, planks and sticks: crafts and places a furnace, smelts the iron, crafts an iron pickaxe.",
  timeLimitSec: 420,
  async setup(ctx) {
    for (const [item, count] of [["raw_iron", 3], ["coal", 2], ["cobblestone", 8], ["oak_planks", 4], ["stick", 2]]) {
      await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
    }
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, please make yourself an iron pickaxe. You have everything you need for it.`);
  },
  async check(ctx) {
    const pickaxes = await countItems(ctx, `entity ${ctx.npc.name}`, "iron_pickaxe");
    return { pass: pickaxes >= 1, detail: pickaxes >= 1 ? "has an iron pickaxe" : `no iron pickaxe (iron ingots: ${await countItems(ctx, `entity ${ctx.npc.name}`, "iron_ingot")})` };
  },
};
