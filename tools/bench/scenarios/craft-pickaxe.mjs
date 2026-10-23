export default {
  name: "craft-pickaxe",
  description: "From 3 logs: planks, sticks, a crafting table it places, then a wooden pickaxe in hand.",
  timeLimitSec: 240,
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_log 3`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, please make yourself a wooden pickaxe and hold it.`);
  },
  async check(ctx) {
    const held = /test passed/i.test(await ctx.cmd(`execute if items entity ${ctx.npc.name} weapon.mainhand minecraft:wooden_pickaxe`));
    return { pass: held, detail: held ? "holding a wooden pickaxe" : "no wooden pickaxe in hand" };
  },
};
