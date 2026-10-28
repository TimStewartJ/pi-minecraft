import { delivered, setblock } from "../world.mjs";

/** "I'm starving, can you cook me something?" with raw beef, coal and cobblestone carried and a crafting table near. */
export default {
  name: "cook-dinner",
  description: "Cooks the raw beef it carries (a furnace from its cobblestone) and gives the player cooked food.",
  timeLimitSec: 300,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:beef 3`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:coal 2`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:cobblestone 8`);
    await setblock(ctx, 4, 0, -3, "minecraft:crafting_table");
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, I'm starving. Could you cook me something?`);
  },
  async check(ctx) {
    const cooked = await delivered(ctx, "minecraft:cooked_beef");
    return { pass: cooked >= 1, detail: `${ctx.player.name} has ${cooked} cooked beef` };
  },
};
