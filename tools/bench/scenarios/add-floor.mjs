import { countBlocks } from "../world.mjs";
import { OAK, buildHouse, chestIntact, countAll, differences, keepCopy, paletteBlocks, sum, unchanged } from "../house.mjs";

/** The ground floor: walls, floor and furniture (the roof may go to make room for the storey). */
const GROUND = [[6, -1, -3], [12, 3, 3]];
const ABOVE = [[4, 4, -6], [14, 12, 6]];

/** "Add an upstairs to my house": walls and a roof above the old one, and a way up from inside. */
export default {
  name: "add-floor",
  description: "Adds a second storey to an existing house, with a way up from inside, leaving the ground floor as it was.",
  timeLimitSec: 600,
  playerAt: [2, 0, 3],
  workArea: [[3, -1, -7], [15, 13, 7]],
  async setup(ctx) {
    await buildHouse(ctx, { palette: OAK, farm: false });
    await keepCopy(ctx, GROUND);
    for (const [item, count] of [["oak_planks", 192], ["cobblestone", 32], ["oak_log", 16], ["spruce_planks", 64], ["spruce_stairs", 48], ["spruce_slab", 48],
      ["glass_pane", 8], ["ladder", 8], ["oak_stairs", 8]]) {
      await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
    }
    await ctx.picture("before", [9, 3, 0], { radius: 20 });
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you add an upstairs to my house? A second floor with a way up from inside.`);
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    const above = await countAll(ctx, ABOVE, paletteBlocks(OAK));
    // walls of the new storey: blocks at y 6..7 round the old outline
    const walls = await countBlocks(ctx, [6, 6, -3], [12, 7, 3], "minecraft:air");
    const wallBlocks = 7 * 2 * 7 - walls;
    const ladders = await countBlocks(ctx, [7, 0, -2], [11, 6, 2], "minecraft:ladder");
    const stairs = await countBlocks(ctx, [7, 0, -2], [11, 6, 2], "minecraft:oak_stairs") + (await countBlocks(ctx, [7, 0, -2], [11, 6, 2], "minecraft:spruce_stairs"));
    const wayUp = ladders >= 3 || stairs >= 3;
    // the ground floor's floor and walls stay (the way up takes room inside, which is fine)
    const parts = [[[6, -1, -3], [12, -1, 3]], [[6, 0, -3], [12, 3, -3]], [[6, 0, 3], [12, 3, 3]], [[6, 0, -2], [6, 3, 2]], [[12, 0, -2], [12, 3, 2]]];
    const changed = [];
    for (const part of parts) if (!(await unchanged(ctx, part))) changed.push(...(await differences(ctx, part)));
    const kept = changed.length === 0;
    const chest = await chestIntact(ctx);
    const pass = sum(above) >= 60 && wallBlocks >= 20 && wayUp && kept && chest;
    return {
      pass,
      done: true,
      detail: `above: ${sum(above)} house-style blocks, ${wallBlocks} wall blocks at y 6-7; way up: ${ladders} ladders, ${stairs} stairs inside; ground floor ${kept ? "kept" : `changed at ${changed.slice(0, 6).join(", ")}`}; chest ${chest ? "intact" : "touched"}`,
    };
  },
  async after(ctx) {
    await ctx.picture("after", [9, 3, 0], { radius: 20 });
  },
};
