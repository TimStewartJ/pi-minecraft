import { FIELD_SEED } from "../format.mjs";

/** Farm animals: two of one kind make the start of a farm. */
export const KINDS = ["cow", "sheep", "pig", "chicken", "goat", "mooshroom"];
const NEAR = 8;
const CLEARED = 24;

/** How many of each kind stand within `radius` of the player. */
async function animalsNear(ctx, radius) {
  const counts = {};
  for (const kind of KINDS) {
    const out = await ctx.cmd(`execute at ${ctx.player.name} if entity @e[type=minecraft:${kind},distance=..${radius}]`);
    counts[kind] = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
  }
  return counts;
}

/**
 * Bringing live animals over distance: in plains with wheat, it brings two animals of one kind to where the player
 * stands (animals near the player were taken away first, so none are there by chance at the start). Passes when two of
 * one kind are within 8 blocks of the player and the NPC is alive.
 */
export default {
  name: "farm-animals",
  description: "In plains with wheat, it brings two farm animals of the same kind to within 8 blocks of the player, who wants to start a farm there.",
  world: { seeds: [FIELD_SEED] },
  kit: ["wheat 12", "bread 4"],
  goal: "{npc}, I want to start a little farm right here. Could you bring me two animals of the same kind? Cows or sheep would be best.",
  tier: "short",
  category: "help",
  biome: "minecraft:plains",
  timeLimitSec: 720,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    for (const kind of KINDS) await ctx.cmd(`execute at ${ctx.player.name} run kill @e[type=minecraft:${kind},distance=..${CLEARED}]`);
    // and what they dropped
    for (const type of ["item", "experience_orb"]) await ctx.cmd(`execute at ${ctx.player.name} run kill @e[type=minecraft:${type},distance=..${CLEARED + 4}]`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const counts = await animalsNear(ctx, NEAR);
    const best = Object.entries(counts).sort((a, b) => b[1] - a[1])[0];
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const near = Object.entries(counts).filter(([, n]) => n > 0).map(([kind, n]) => `${n} ${kind}`).join(", ") || "none";
    return { pass: best[1] >= 2 && !died, done: died, detail: `within ${NEAR} blocks of ${ctx.player.name}: ${near}${died ? "; the NPC died" : ""}` };
  },
};
