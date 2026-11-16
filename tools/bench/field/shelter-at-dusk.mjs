import { FIELD_SEED } from "../format.mjs";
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
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_axe", "stone_sword", "dirt 16", "bread 6"],
  goal: "{npc}, it'll be dark soon. Could you build us a small wooden shelter right around here, with walls, a door and a roof? Use the trees nearby.",
  tier: "short",
  category: "build",
  biome: "minecraft:forest",
  time: 10_500,
  timeLimitSec: 900,
  costLimit: 1,
  // a few steps off the NPC's spot, where the shelter usually goes: at [3, 0, 3] he stood in its wall or doorway and runs
  // asked him to step aside (5 runs, 2026-10-27 to 11-15; one failed for it)
  playerAt: [-6, 0, 6],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    // dirt is natural ground: count only what is new since the request. The window reaches well below the start: on a
    // slope the shelter can stand several blocks lower than where the NPC stood.
    if (!ctx.state.baseline) {
      ctx.state.baseline = [];
      for (let dy = LOW; dy <= HIGH; dy++) ctx.state.baseline.push(await layer(ctx, dy));
    }
    const layers = [];
    for (let dy = LOW; dy <= HIGH; dy++) layers.push(Math.max(0, (await layer(ctx, dy)) - ctx.state.baseline[dy - LOW]));
    const doors = await countBlocks(ctx, [-14, LOW, -14], [14, HIGH, 14], "#minecraft:doors");
    // from the lowest new layer (a floor, or the first course of wall) up to the roof: a full layer with more blocks than
    // the course under it (a roof covers the inside; a wall course still going up does not), over walls two high
    const first = layers.findIndex((count) => count > 0);
    const floorLike = first >= 0 && layers[first] >= 9;
    let top = -1;
    for (let i = layers.length - 1; i > first + 1 && first >= 0; i--) {
      if (layers[i] >= 9 && layers[i] > layers[i - 1]) {
        top = i;
        break;
      }
    }
    const wallCourses = top < 0 ? 0 : top - first - (floorLike ? 1 : 0);
    const roof = top < 0 ? 0 : layers[top];
    const walls = top < 0 ? 0 : layers.slice(first + 1, top).reduce((sum, count) => sum + count, 0) + (floorLike ? 0 : layers[first]);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      // the smallest real shelter: 3x3 outside, walls two high around a doorway (14), a 3x3 roof
      pass: walls >= 14 && wallCourses >= 2 && roof >= 9 && doors >= 1 && !died,
      done: died,
      detail: `new building blocks by layer ${LOW}..${HIGH}: ${layers.join("/")}; walls ${walls}, roof ${roof}; door blocks ${doors}${died ? "; the NPC died" : ""}`,
    };
  },
};

const LOW = -8;
const HIGH = 12;
