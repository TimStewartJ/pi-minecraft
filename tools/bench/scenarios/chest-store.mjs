import { at, countItems, setblock } from "../world.mjs";

export default {
  name: "chest-store",
  description: "Puts all its cobblestone into a nearby chest and keeps the dirt.",
  world: "superflat",
  kit: ["cobblestone 20", "dirt 5"],
  goal: "{npc}, please put all your cobblestone into the chest next to you, but keep your dirt.",
  tier: "short",
  category: "help",
  timeLimitSec: 180,
  costLimit: 0.5,
  async setup(ctx) {
    await setblock(ctx, 5, 0, 2, "minecraft:chest");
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
