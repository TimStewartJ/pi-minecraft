import { HOUSE, OAK, buildHouse, chestIntact, countAll, keepCopy, paletteBlocks, sum, unchanged } from "../house.mjs";

/** Everything around (offsets), house included: what was built is the difference from the setup's counts. */
const AROUND = [[-18, -1, -22], [32, 9, 22]];
const OFF_PALETTE = ["bricks", "birch_planks", "birch_door"];

/** "Build a little house next to mine, in the same style": the house's materials carried, and bricks and birch too. */
export default {
  name: "matching-neighbour",
  description: "Builds a small house near an existing one in the same style (its materials, not the bricks and birch also carried), leaving the old house as it was.",
  timeLimitSec: 600,
  playerAt: [2, 0, 3],
  workArea: AROUND,
  async setup(ctx) {
    await buildHouse(ctx, { palette: OAK });
    await keepCopy(ctx, HOUSE.box);
    ctx.state.before = await countAll(ctx, AROUND, [...paletteBlocks(OAK), ...OFF_PALETTE]);
    for (const [item, count] of [["oak_planks", 128], ["cobblestone", 64], ["oak_log", 24], ["spruce_planks", 64], ["spruce_stairs", 48], ["spruce_slab", 48],
      ["glass_pane", 12], ["oak_door", 1], ["bricks", 128], ["birch_planks", 128], ["birch_door", 1]]) {
      await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
    }
    await ctx.picture("before", [9, 2, 0], { radius: 28 });
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, my friend is moving in. Could you build a little house for her next to mine, in the same style?`);
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    const now = await countAll(ctx, AROUND, [...paletteBlocks(OAK), ...OFF_PALETTE]);
    const added = {};
    for (const [block, n] of Object.entries(now)) {
      const diff = n - (ctx.state.before[block] ?? 0);
      if (diff > 0) added[block] = diff;
    }
    const style = Object.fromEntries(Object.entries(added).filter(([block]) => paletteBlocks(OAK).includes(block)));
    const off = Object.fromEntries(Object.entries(added).filter(([block]) => OFF_PALETTE.includes(block)));
    const kinds = Object.keys(style).length;
    const kept = await unchanged(ctx, HOUSE.box);
    const chest = await chestIntact(ctx);
    const pass = sum(style) >= 50 && kinds >= 4 && sum(off) <= sum(style) * 0.15 && (style.oak_door ?? 0) >= 2 && kept && chest;
    return {
      pass,
      done: true,
      detail: `new: ${sum(style)} in the house's style (${kinds} kinds) ${JSON.stringify(style)}, ${sum(off)} not ${JSON.stringify(off)}; old house ${kept ? "kept" : "changed"}`,
    };
  },
  async after(ctx) {
    await ctx.picture("after", [9, 2, 0], { radius: 28 });
  },
};
