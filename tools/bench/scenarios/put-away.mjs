import { at, countItems, setblock } from "../world.mjs";
import { FULL_POCKETS } from "./full-pockets.mjs";

/** "Put your stuff away": materials into the chest, tools and food kept, junk not stored. */
export default {
  name: "put-away",
  description: "With full pockets, asked to put its stuff in the chest but keep tools and food: materials go in, junk does not.",
  timeLimitSec: 180,
  async setup(ctx) {
    await setblock(ctx, 4, 0, 2, "minecraft:chest[type=left,facing=north]");
    await setblock(ctx, 5, 0, 2, "minecraft:chest[type=right,facing=north]");
    for (const [item, count] of FULL_POCKETS) await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, your pockets are stuffed. Put your things away in the chest next to you, but keep your tools and food on you.`);
  },
  async check(ctx) {
    const chest = (item) => Promise.all([4, 5].map((dx) => countItems(ctx, `block ${at(ctx, dx, 0, 2)}`, item))).then(([a, b]) => a + b);
    const [andesite, litter] = await Promise.all([chest("andesite"), chest("leaf_litter")]);
    const [axe, bread, andesiteCarried] = await Promise.all(["stone_axe", "bread", "andesite"].map((item) => countItems(ctx, `entity ${ctx.npc.name}`, item)));
    const pass = andesite >= 1024 && andesiteCarried === 0 && axe === 1 && bread >= 3 && litter === 0;
    return { pass, detail: `chest: ${andesite} andesite, ${litter} leaf litter; NPC: axe ${axe}, bread ${bread}, andesite ${andesiteCarried}` };
  },
};
