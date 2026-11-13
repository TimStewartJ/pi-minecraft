import { delivered, setblock } from "../world.mjs";

/** "I'm starving, can you cook me something?" with raw beef, coal and cobblestone carried and a crafting table near. */
export default {
  name: "cook-dinner",
  description: "Cooks the raw beef it carries (a furnace from its cobblestone) and gives the player cooked food.",
  world: "superflat",
  kit: ["beef 3", "coal 2", "cobblestone 8"],
  goal: "{npc}, I'm starving. Could you cook me something?",
  tier: "short",
  category: "help",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await setblock(ctx, 4, 0, -3, "minecraft:crafting_table");
  },
  async check(ctx) {
    const cooked = await delivered(ctx, "minecraft:cooked_beef");
    return { pass: cooked >= 1, detail: `${ctx.player.name} has ${cooked} cooked beef` };
  },
};
