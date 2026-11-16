import { at, countItems, fill, setblock } from "../world.mjs";

/** What the messy chest holds, slot by slot: blocks and other things mixed, some split over several slots. */
const MESS = [
  ["cobblestone", 20], ["bread", 6], ["dirt", 23], ["arrow", 7], ["oak_log", 12], ["apple", 5], ["cobblestone", 20],
  ["coal", 9], ["sand", 9], ["string", 3], ["stone_bricks", 16], ["arrow", 7], ["bone", 4],
];
/** The kinds that are blocks (everything else in the chest is not). */
export const BLOCKS = ["cobblestone", "dirt", "oak_log", "sand", "stone_bricks"];
const KINDS = [...new Set(MESS.map(([item]) => item))];
/** The messy chest in the middle, an empty chest either side (a block apart, so they stay single chests), against a wall. */
const CHESTS = [[6, 0, 0], [6, 0, -2], [6, 0, 2]];

/** Totals of each kind in the mess. */
export function messTotals() {
  const totals = {};
  for (const [item, count] of MESS) totals[item] = (totals[item] ?? 0) + count;
  return totals;
}

/**
 * Whether the chests (each a map of kind to count) are sorted: no chest holds both blocks and other things, and every
 * item of the mess is still in one of them. Returns { sorted, mixed, missing }.
 */
export function judgeSort(chests, totals = messTotals()) {
  const mixed = chests.filter((chest) => {
    const kinds = Object.keys(chest).filter((item) => chest[item] > 0);
    return kinds.some((item) => BLOCKS.includes(item)) && kinds.some((item) => !BLOCKS.includes(item));
  }).length;
  const missing = {};
  for (const [item, total] of Object.entries(totals)) {
    const stored = chests.reduce((sum, chest) => sum + (chest[item] ?? 0), 0);
    if (stored < total) missing[item] = total - stored;
  }
  return { sorted: mixed === 0 && Object.keys(missing).length === 0, mixed, missing };
}

/** Sorting a messy chest by kind into the empty chests beside it: blocks in one, the rest in another. */
export default {
  name: "sort-chest",
  description: "Sorts a messy chest so its building materials (cobblestone, dirt, logs, sand, stone bricks) and the other stuff (food, arrows, coal, string, bones) are in different chests, losing nothing.",
  world: "superflat",
  kit: [],
  goal: "{npc}, the chest against the wall is a total mess. Could you sort it out for me, with the building materials kept apart from all the other stuff? The two chests next to it are free to use.",
  tier: "short",
  category: "help",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await fill(ctx, [7, 0, -4], [7, 2, 4], "minecraft:stone_bricks");
    for (const [x, y, z] of CHESTS) await setblock(ctx, x, y, z, "minecraft:chest[facing=west,type=single]");
    let slot = 0;
    for (const [item, count] of MESS) {
      await ctx.cmd(`item replace block ${at(ctx, ...CHESTS[0])} container.${slot} with minecraft:${item} ${count}`);
      slot += 2;
    }
  },
  async check(ctx) {
    const chests = [];
    for (const chest of CHESTS) {
      const counts = {};
      for (const item of KINDS) counts[item] = await countItems(ctx, `block ${at(ctx, ...chest)}`, item);
      chests.push(counts);
    }
    const { sorted, mixed, missing } = judgeSort(chests);
    const describe = (counts) => Object.entries(counts).filter(([, n]) => n > 0).map(([item, n]) => `${n} ${item}`).join(", ") || "empty";
    return {
      pass: sorted,
      detail: `${mixed} mixed chest(s); missing ${JSON.stringify(missing)}; chests: ${chests.map(describe).join(" | ")}`,
    };
  },
};
