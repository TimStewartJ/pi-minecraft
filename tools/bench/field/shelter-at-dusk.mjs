import { countBlocks } from "../world.mjs";

// not logs: felling the trees around changes those (and a plank or stone hut is what it is asked for)
const BUILDING = ["#minecraft:planks", "minecraft:cobblestone", "minecraft:stone_bricks", "minecraft:cobbled_deepslate", "minecraft:dirt"];

/** Blocks of the usual building materials in one horizontal layer around the NPC's starting spot. */
async function layer(ctx, dy) {
  let total = 0;
  for (const block of BUILDING) total += await countBlocks(ctx, [-14, dy, -14], [14, dy, 14], block);
  return total;
}

/**
 * A chain of jobs on natural terrain against the clock: late afternoon in a forest, with an axe and no planks, it is
 * asked for a shelter with a door and a roof before night. It has to fell trees, craft planks and a door, and build on
 * uneven ground. Passes when there are walls (at least a 3x3 enclosure), a roof and a door near the start, and it is alive.
 */
export default {
  name: "shelter-at-dusk",
  description: "Late afternoon in a forest with an axe: gathers wood and builds a small shelter with a door and a roof before night.",
  biome: "minecraft:forest",
  time: 10_500,
  timeLimitSec: 900,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    for (const item of ["stone_axe", "stone_sword", "dirt 16", "bread 6"]) await ctx.cmd(`give ${ctx.npc.name} minecraft:${item}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(
      `${ctx.npc.name}, it'll be dark soon. Could you build us a small wooden shelter right around here, with walls, a door and a roof? Use the trees nearby.`,
    );
  },
  async check(ctx) {
    // dirt is natural ground: count only what is new since the request
    if (!ctx.state.baseline) {
      ctx.state.baseline = [];
      for (let dy = -2; dy <= 7; dy++) ctx.state.baseline.push(await layer(ctx, dy));
    }
    const layers = [];
    for (let dy = -2; dy <= 7; dy++) layers.push(Math.max(0, (await layer(ctx, dy)) - ctx.state.baseline[dy + 2]));
    const doors = await countBlocks(ctx, [-14, -2, -14], [14, 4, 14], "#minecraft:doors");
    const walls = layers.slice(1, 5).reduce((sum, count) => sum + count, 0);
    const roof = Math.max(...layers.slice(4));
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      // the smallest real shelter: 3x3 outside, walls two high around a doorway (14), a 3x3 roof
      pass: walls >= 14 && roof >= 9 && doors >= 1 && !died,
      done: died,
      detail: `new building blocks by layer ${layers.join("/")}; door blocks ${doors}${died ? "; the NPC died" : ""}`,
    };
  },
};
