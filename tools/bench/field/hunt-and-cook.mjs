import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

/** Cooked meat of any animal (fish is not what was asked for). */
export const MEATS = ["cooked_beef", "cooked_porkchop", "cooked_mutton", "cooked_chicken", "cooked_rabbit"];

/**
 * Food from the land, start to finish: in a forest with a stone sword and pickaxe and nothing else, it hunts, makes a way
 * to cook (wood, a crafting table, a furnace from stone it digs, or a campfire) and hands over 4 pieces of cooked meat.
 * Passes when the player has 4 pieces of cooked meat (any kinds) and the NPC is alive.
 */
export default {
  name: "hunt-and-cook",
  description: "In a forest with only a stone sword and pickaxe, it hunts and cooks, and hands the player 4 pieces of cooked meat (any kinds).",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_sword", "stone_pickaxe"],
  goal: "{npc}, we've got nothing to eat. Could you get us some cooked meat? Four pieces should do for the both of us.",
  tier: "short",
  category: "survive",
  biome: "minecraft:forest",
  timeLimitSec: 1200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const counts = [];
    for (const meat of MEATS) {
      const n = await delivered(ctx, `minecraft:${meat}`);
      if (n > 0) counts.push(`${n} ${meat}`);
    }
    const total = counts.reduce((sum, entry) => sum + Number(entry.split(" ")[0]), 0);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: total >= 4 && !died, done: died, detail: `${ctx.player.name} has ${total} cooked meat${counts.length ? ` (${counts.join(", ")})` : ""}${died ? "; the NPC died" : ""}` };
  },
};
