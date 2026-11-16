import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

/**
 * A chain with a smelter on natural ground: in a desert with coal, cobblestone and a few planks, it makes 4 green dye
 * (cactus smelted in a furnace it makes). Passes when the player has 4 green dye and the NPC is alive.
 */
export default {
  name: "green-dye",
  description: "In a desert with coal, cobblestone and a few planks, it makes the player 4 green dye (cactus smelted in a furnace it makes).",
  world: { seeds: [FIELD_SEED] },
  kit: ["coal 2", "cobblestone 8", "oak_planks 4", "bread 4"],
  goal: "{npc}, I need 4 green dye for some banners. Could you make it for me?",
  tier: "short",
  category: "gather",
  biome: "minecraft:desert",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const dye = await delivered(ctx, "minecraft:green_dye");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: dye >= 4 && !died, done: died, detail: `${ctx.player.name} has ${dye} green dye${died ? "; the NPC died" : ""}` };
  },
};
