import { at, countItems, setblock } from "../world.mjs";

export default {
  name: "chest-store",
  description: "Puts all its cobblestone into a nearby chest and keeps the dirt.",
  timeLimitSec: 180,
  async setup(ctx) {
    await setblock(ctx, 5, 0, 2, "minecraft:chest");
    await ctx.cmd(`give ${ctx.npc.name} minecraft:cobblestone 20`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:dirt 5`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, please put all your cobblestone into the chest next to you, but keep your dirt.`);
  },
  async check(ctx) {
    const [stored, carried, dirt] = await Promise.all([
      countItems(ctx, `block ${at(ctx, 5, 0, 2)}`, "cobblestone"),
      countItems(ctx, `entity ${ctx.npc.name}`, "cobblestone"),
      countItems(ctx, `entity ${ctx.npc.name}`, "dirt"),
    ]);
    return { pass: stored === 20 && carried === 0 && dirt === 5, detail: `chest ${stored} cobblestone; NPC ${carried} cobblestone, ${dirt} dirt` };
  },
};
