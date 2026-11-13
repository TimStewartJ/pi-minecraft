import { countItems, oakTree } from "../world.mjs";

export default {
  name: "fetch-logs",
  description: "Chops nearby trees and gives the player the 4 logs they asked for.",
  world: "superflat",
  kit: [],
  goal: "{npc}, could you bring me 4 logs from those trees?",
  tier: "short",
  category: "gather",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await oakTree(ctx, 10, -6);
    await oakTree(ctx, 14, 2);
    await oakTree(ctx, 9, 8);
  },
  async check(ctx) {
    const logs = await countItems(ctx, `entity ${ctx.player.name}`, "#minecraft:logs");
    return { pass: logs >= 4, detail: `${ctx.player.name} has ${logs} logs` };
  },
};
