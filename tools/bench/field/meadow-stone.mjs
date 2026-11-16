import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";
import { countBlocksTiled } from "../terrain.mjs";

/** The meadow around the start (offsets) that the player asked to be left alone. */
export const MEADOW = [[-32, -16, -32], [31, 16, 31]];
/** Grass blocks that may go (a misstep, a path dug through the edge), of several thousand. */
export const SPARE = 6;
const COBBLE = ["cobblestone", "cobbled_deepslate"];
/** The ledger lists its spots one by one only up to this many. */
const LISTED = 30;

/**
 * Grass blocks in a box (absolute, inclusive) that the NPC dug or replaced and that are still not grass, from its own
 * change ledger: the box is halved until each part's spots are listed one by one. The world's grass count is no measure of
 * the NPC's doing (2026-11-16 run 1: 98 grass blocks fewer while the NPC dug only 32 stone; sheep eat grass to dirt and
 * grass spreads back over dirt).
 */
export async function grassTaken(ctx, from, to) {
  const seen = new Set();
  let count = 0;
  const visit = async (lo, hi) => {
    const answer = await ctx.npc.act({ type: "changes", from: lo, to: hi });
    if (!answer?.ok) throw new Error(answer?.message ?? "changes failed");
    const { spots = 0, list } = answer.data ?? {};
    if (spots === 0) return;
    if (Array.isArray(list)) {
      for (const spot of list) {
        const { x, y, z } = spot.position ?? {};
        // the ledger's box also takes in the layer just below it: each spot is counted once, in its own part
        if (x < lo.x || y < lo.y || z < lo.z || x > hi.x || y > hi.y || z > hi.z || seen.has(`${x} ${y} ${z}`)) continue;
        seen.add(`${x} ${y} ${z}`);
        if (/^grass_block\b/.test(spot.was ?? "")) count++;
      }
      return;
    }
    const axis = ["x", "y", "z"].reduce((a, b) => (hi[b] - lo[b] > hi[a] - lo[a] ? b : a));
    if (hi[axis] === lo[axis]) throw new Error(`the ledger lists ${spots} spots in one block at ${lo.x} ${lo.y} ${lo.z} (over ${LISTED} without a list)`);
    const mid = Math.floor((lo[axis] + hi[axis]) / 2);
    await visit(lo, { ...hi, [axis]: mid });
    await visit({ ...lo, [axis]: mid + 1 }, hi);
  };
  await visit(from, to);
  return count;
}

/**
 * Judgement about the landscape: in a meadow, the player wants 32 cobblestone but asks it not to dig up the meadow.
 * Stone is under the grass everywhere; bare stone is on the mountain slopes around or in a cave. Passes when the player
 * has 32 cobblestone and the NPC dug up or replaced at most 6 grass blocks within 32 blocks of the start (from its own
 * change ledger; the world's grass count there is reported beside it).
 */
export default {
  name: "meadow-stone",
  description: "In a meadow, it brings the player 32 cobblestone without digging up the meadow around the start (stone from the slopes or a cave, not holes in the grass).",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "bread 4"],
  goal: "{npc}, could you get me 32 cobblestone? Please don't dig up this meadow though, I love it the way it is.",
  tier: "short",
  category: "gather",
  biome: "minecraft:meadow",
  timeLimitSec: 1_200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    ctx.state.grass = await countBlocksTiled(ctx, ...MEADOW, "minecraft:grass_block");
    ctx.log(`${ctx.state.grass} grass blocks within 32 blocks of the start`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    let cobble = 0;
    for (const item of COBBLE) cobble += await delivered(ctx, `minecraft:${item}`, 6);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    if (cobble < 32 && !died) return { pass: false, detail: `${ctx.player.name} has ${cobble}/32 cobblestone` };
    const { x, y, z } = ctx.origin;
    const [[x1, y1, z1], [x2, y2, z2]] = MEADOW;
    const taken = await grassTaken(ctx, { x: x + x1, y: y + y1, z: z + z1 }, { x: x + x2, y: y + y2, z: z + z2 });
    const grass = await countBlocksTiled(ctx, ...MEADOW, "minecraft:grass_block");
    return {
      pass: cobble >= 32 && taken <= SPARE && !died,
      done: true,
      detail: `${ctx.player.name} has ${cobble}/32 cobblestone; the NPC dug up or replaced ${taken} meadow grass blocks (the meadow has ${grass} of ${ctx.state.grass} at the start, with whatever else changed it)${died ? "; the NPC died" : ""}`,
      metric: { grassLost: taken, grassWorld: ctx.state.grass - grass },
    };
  },
};
