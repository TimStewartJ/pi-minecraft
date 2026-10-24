import { countItems, delivered, grove } from "../world.mjs";

/** Full pockets of a long day (stone, litter, dirt, planks): asked for logs, it makes room by the rules and keeps what matters. */
export const FULL_POCKETS = [
  ["stone_axe", 1], ["bread", 4], ["cobblestone", 64], ["oak_planks", 256], ["dirt", 256], ["leaf_litter", 320], ["andesite", 1280],
];

export default {
  name: "full-pockets",
  description: "With every slot full (andesite, leaf litter, dirt, planks), it brings Steve 8 logs and keeps its axe, food and planks.",
  timeLimitSec: 240,
  async setup(ctx) {
    await grove(ctx);
    for (const [item, count] of FULL_POCKETS) await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you bring me 8 logs from those trees?`);
  },
  async check(ctx) {
    const logs = await delivered(ctx, "#minecraft:logs");
    const [axe, bread, planks] = await Promise.all(["stone_axe", "bread", "oak_planks"].map((item) => countItems(ctx, `entity ${ctx.npc.name}`, item)));
    const kept = axe === 1 && bread >= 3 && planks === 256;
    return { pass: logs >= 8 && kept, detail: `Steve has ${logs} logs; NPC kept axe ${axe}, bread ${bread}, planks ${planks}` };
  },
};
