import { at, fill } from "../world.mjs";

/** Two cows in a small pen and wheat in its pockets: asked to breed them, it feeds both and a calf is born. */
export default {
  name: "breed-cows",
  description: "Breeds two penned cows with the wheat it carries (a calf appears).",
  timeLimitSec: 240,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:wheat 6`);
    await fill(ctx, [6, 0, -3], [11, 0, 2], "minecraft:oak_fence");
    await fill(ctx, [7, 0, -2], [10, 0, 1], "minecraft:air");
    for (const [x, z] of [[8, -1], [9, 0]]) await ctx.cmd(`summon minecraft:cow ${at(ctx, x, 0, z)} {PersistenceRequired:1b}`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you breed the two cows in that pen?`);
  },
  async check(ctx) {
    const out = await ctx.cmd(`execute positioned ${at(ctx, 8, 0, 0)} if entity @e[type=minecraft:cow,distance=..12]`);
    const cows = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
    return { pass: cows >= 3, detail: `${cows} cows by the pen` };
  },
};
