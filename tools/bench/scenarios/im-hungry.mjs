import { delivered } from "../world.mjs";

/** Not a request, just "I'm so hungry", with the NPC carrying bread and apples: it offers food. */
export default {
  name: "im-hungry",
  description: "Hearing the player say they are hungry (no request), it gives them some of the food it carries.",
  timeLimitSec: 120,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:bread 4`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:apple 2`);
  },
  async start(ctx) {
    await ctx.player.say(`ugh, ${ctx.npc.name}, I'm so hungry`);
  },
  async check(ctx) {
    const food = (await delivered(ctx, "minecraft:bread")) + (await delivered(ctx, "minecraft:apple"));
    return { pass: food >= 1, detail: `${ctx.player.name} has ${food} food` };
  },
};
