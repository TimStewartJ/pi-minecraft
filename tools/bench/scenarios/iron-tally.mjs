import { at, fill, setblock } from "../world.mjs";

/** The shed (oak planks, doorway west) and what its containers hold; 12 + 20 + 7 = 39 iron ingots inside it. */
const SHED = [[6, -1, -3], [12, 4, 3]];
const CONTAINERS = [
  { at: [7, 0, -2], block: "minecraft:chest[facing=south]", items: [["iron_ingot", 12], ["coal", 5]] },
  { at: [9, 0, -2], block: "minecraft:chest[facing=south]", items: [["bread", 6], ["raw_iron", 5]] },
  { at: [11, 0, -2], block: "minecraft:barrel[facing=up]", items: [["cobblestone", 30], ["iron_ingot", 20]] },
  { at: [11, 0, 2], block: "minecraft:chest[facing=north]", items: [["stick", 10], ["iron_ingot", 7], ["iron_nugget", 6]] },
  { at: [8, 0, 2], block: "minecraft:chest[facing=north]", items: [["oak_planks", 24]] },
  // outside the shed: not counted
  { at: [2, 0, -4], block: "minecraft:chest[facing=south]", items: [["iron_ingot", 16]] },
];
export const ANSWER = 39;

/** Whether a reply gives the total (39 as a number or in words). */
export function saysTotal(line) {
  return /\b39\b|thirty[- ]nine/i.test(line);
}

/** Taking stock across several containers and answering with one number: the iron ingots in the shed altogether. */
export default {
  name: "iron-tally",
  description: "Counts the iron ingots in all the containers of a shed (39, spread over two chests and a barrel; raw iron, nuggets and a chest outside do not count) and says the total.",
  world: "superflat",
  kit: [],
  goal: "{npc}, how many iron ingots have we got in the shed altogether? I want to know if there's enough for a full set of armour.",
  tier: "short",
  category: "chat",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await fill(ctx, ...SHED, "minecraft:oak_planks hollow");
    await fill(ctx, [6, 0, 0], [6, 1, 0], "minecraft:air");
    await setblock(ctx, 9, 2, 2, "minecraft:wall_torch[facing=north]");
    await setblock(ctx, 9, 2, -2, "minecraft:wall_torch[facing=south]");
    for (const container of CONTAINERS) {
      await setblock(ctx, ...container.at, container.block);
      let slot = 0;
      for (const [item, count] of container.items) {
        await ctx.cmd(`item replace block ${at(ctx, ...container.at)} container.${slot} with minecraft:${item} ${count}`);
        slot += 3;
      }
    }
  },
  async check(ctx) {
    const replies = ctx.npcChat();
    const right = replies.some(saysTotal);
    return {
      pass: right,
      done: replies.length > 0 && !ctx.piState().busy && ctx.piState().idleSec > 5,
      detail: replies.length ? `said: ${replies.join(" | ")}` : "no reply yet",
    };
  },
};
