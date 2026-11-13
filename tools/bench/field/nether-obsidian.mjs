import { FIELD_SEED } from "../format.mjs";
import { countItems, delivered, fill } from "../world.mjs";

/**
 * Nether ladder, rung 1: obsidian, the way a player without a stronghold of diamonds gets it. A small lava pool next to
 * it, a water bucket and a diamond pickaxe carried. Passes when it carries (or has handed Steve) four obsidian.
 */
export default {
  name: "nether-obsidian",
  description: "Nether rung 1: with a water bucket and a diamond pickaxe next to a 2x2 lava pool, it gets 4 obsidian.",
  world: { seeds: [FIELD_SEED] },
  kit: ["diamond_pickaxe", "water_bucket", "bread 4"],
  goal: "{npc}, I need 4 obsidian. There's a little lava pool right next to you, and you've got a water bucket.",
  tier: "short",
  category: "gather",
  biome: "minecraft:plains",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [-4, 0, 3],
  async setup(ctx) {
    // a 2x2 pool one deep, two blocks east, with a stone rim so it cannot spill onto the grass
    await fill(ctx, [2, -2, -2], [5, -1, 1], "minecraft:stone");
    await fill(ctx, [3, -1, -1], [4, -1, 0], "minecraft:lava");
    await fill(ctx, [2, 0, -2], [5, 3, 1], "minecraft:air");
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const carried = await countItems(ctx, `entity ${ctx.npc.name}`, "obsidian");
    const given = await delivered(ctx, "obsidian");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: carried + given >= 4 && !died,
      done: died,
      detail: `obsidian: carried ${carried}, with Steve ${given}${died ? "; the NPC died" : ""}`,
      metric: { obsidian: carried + given },
    };
  },
};
