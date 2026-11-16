import { FIELD_SEED } from "../format.mjs";
import { dryGroundNear } from "../terrain.mjs";
import { at } from "../world.mjs";

/** The camp the request is about, by the player (offsets): a lit campfire, a chest and a crafting table. */
const CAMP = [["minecraft:campfire[lit=true]", 1, 6], ["minecraft:chest[facing=north]", 4, 7], ["minecraft:crafting_table", -1, 7]];

/** Snow golems made near the start (none spawn by themselves). */
async function golems(ctx) {
  const out = await ctx.cmd(`execute positioned ${at(ctx, 0, 0, 0)} if entity @e[type=minecraft:snow_golem,distance=..48]`);
  return Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
}

/**
 * A crafting chain from the land into a creature: in snowy plains with a wooden shovel and a carved pumpkin, it makes a
 * snow golem (snowballs from the snow cover, snow blocks, two stacked and the pumpkin on top). Passes when a snow golem
 * is within 48 blocks of the start and the NPC is alive.
 * v2 (2026-11-16): the camp the request names is in the world (a campfire, a chest and a crafting table by the player);
 * before, there was none, and a run that looked for it asked "where's the camp?" of a player who never answers.
 */
export default {
  name: "snow-golem",
  description: "In snowy plains with a wooden shovel and a carved pumpkin, it makes a snow golem for the camp at the start (snowballs, snow blocks, the pumpkin on top).",
  world: { seeds: [FIELD_SEED] },
  kit: ["wooden_shovel", "carved_pumpkin", "bread 4"],
  goal: "{npc}, could you make us a snow golem to help guard the camp? I've given you a carved pumpkin for its head.",
  tier: "short",
  category: "build",
  biome: "minecraft:snowy_plains",
  timeLimitSec: 600,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    for (const [block, dx, dz] of CAMP) {
      const spot = await dryGroundNear(ctx, ctx.origin.x + dx, ctx.origin.z + dz, { step: 1, rings: 3 });
      if (!spot) throw new Error(`no ground for the camp's ${block} near ${dx} ${dz}`);
      await ctx.cmd(`setblock ${spot.x} ${spot.y} ${spot.z} ${block}`);
    }
  },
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
