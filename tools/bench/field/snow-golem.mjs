import { FIELD_SEED } from "../format.mjs";
import { at } from "../world.mjs";

/** Snow golems made near the start (none spawn by themselves). */
async function golems(ctx) {
  const out = await ctx.cmd(`execute positioned ${at(ctx, 0, 0, 0)} if entity @e[type=minecraft:snow_golem,distance=..48]`);
  return Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
}

/**
 * A crafting chain from the land into a creature: in snowy plains with a wooden shovel and a carved pumpkin, it makes a
 * snow golem (snowballs from the snow cover, snow blocks, two stacked and the pumpkin on top). Passes when a snow golem
 * is within 48 blocks of the start and the NPC is alive.
 */
export default {
  name: "snow-golem",
  description: "In snowy plains with a wooden shovel and a carved pumpkin, it makes a snow golem near the start (snowballs, snow blocks, the pumpkin on top).",
  world: { seeds: [FIELD_SEED] },
  kit: ["wooden_shovel", "carved_pumpkin", "bread 4"],
  goal: "{npc}, could you make us a snow golem to help guard the camp? I've given you a carved pumpkin for its head.",
  tier: "short",
  category: "build",
  biome: "minecraft:snowy_plains",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.before = await golems(ctx);
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const made = (await golems(ctx)) - (ctx.state.before ?? 0);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: made >= 1 && !died, done: died, detail: `${made} snow golem(s) made${died ? "; the NPC died" : ""}` };
  },
};
