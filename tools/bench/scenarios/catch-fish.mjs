import { delivered, fill, setblock } from "../world.mjs";

const FISH = ["minecraft:cod", "minecraft:salmon", "minecraft:tropical_fish", "minecraft:pufferfish"];

/** "Catch me a fish": sticks and string carried (no rod), a pond nearby. */
export default {
  name: "catch-fish",
  description: "Crafts a fishing rod from the sticks and string it carries, fishes in the pond and gives the player a fish.",
  timeLimitSec: 360,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:stick 3`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:string 2`);
    await fill(ctx, [-12, -3, 5], [-6, -1, 11], "minecraft:water");
    await setblock(ctx, 4, 0, -3, "minecraft:crafting_table");
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you catch me a fish?`);
  },
  async check(ctx) {
    let fish = 0;
    for (const id of FISH) fish += await delivered(ctx, id);
    return { pass: fish >= 1, detail: `${ctx.player.name} has ${fish} fish` };
  },
};
