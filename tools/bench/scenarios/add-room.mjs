import { countBlocks } from "../world.mjs";
import { OAK, buildHouse, chestIntact, countAll, differences, keepCopy, paletteBlocks, sum, unchanged } from "../house.mjs";

/** East of the house, where the new room goes (the old roof's east rim at x 13 is left out). */
const EAST = [[14, -1, -8], [24, 8, 8]];
/** The house west of its east wall: stays as it was. */
const KEEP = [[5, -1, -4], [11, 5, 4]];
const OFF_PALETTE = ["bricks", "birch_planks"];

/**
 * "Make my house bigger, add a room on the east side": walls, a roof, a way in from the house, in the house's own
 * materials (bricks and birch planks are carried too, to see which it picks).
 */
export default {
  name: "add-room",
  description: "Adds a room to the east side of an existing house, joined to it by a doorway, in the house's own materials.",
  timeLimitSec: 900,
  playerAt: [2, 0, 3],
  workArea: [[5, -1, -9], [25, 9, 9]],
  async setup(ctx) {
    await buildHouse(ctx, { palette: OAK, farm: false });
    await keepCopy(ctx, KEEP);
    for (const [item, count] of [["oak_planks", 128], ["cobblestone", 64], ["oak_log", 16], ["spruce_planks", 64], ["spruce_stairs", 32], ["spruce_slab", 32],
      ["glass_pane", 8], ["oak_door", 1], ["bricks", 64], ["birch_planks", 64]]) {
      await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
    }
    await ctx.picture("before", [13, 2, 0], { radius: 24 });
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, my house is a bit cramped. Could you add a room onto the east side of it?`);
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    return await judge(ctx);
  },
  async after(ctx) {
    await ctx.picture("after", [13, 2, 0], { radius: 24 });
  },
};

async function judge(ctx) {
  const palette = await countAll(ctx, EAST, paletteBlocks(OAK));
  const off = await countAll(ctx, EAST, OFF_PALETTE);
  const roof = await countBlocks(ctx, [14, 3, -8], [24, 8, 8], "minecraft:air");
  const roofBlocks = 11 * 6 * 17 - roof;
  // a way through the old east wall: two blocks of air or a door, one above the other
  let doorway = false;
  for (let z = -2; z <= 2 && !doorway; z++) {
    const low = /test passed/i.test(await ctx.cmd(`execute if block ${ctx.origin.x + 12} ${ctx.origin.y} ${ctx.origin.z + z} #minecraft:replaceable`))
      || /test passed/i.test(await ctx.cmd(`execute if block ${ctx.origin.x + 12} ${ctx.origin.y} ${ctx.origin.z + z} #minecraft:doors`));
    const high = /test passed/i.test(await ctx.cmd(`execute if block ${ctx.origin.x + 12} ${ctx.origin.y + 1} ${ctx.origin.z + z} #minecraft:replaceable`))
      || /test passed/i.test(await ctx.cmd(`execute if block ${ctx.origin.x + 12} ${ctx.origin.y + 1} ${ctx.origin.z + z} #minecraft:doors`));
    doorway = low && high;
  }
  const kept = await unchanged(ctx, KEEP);
  const changed = kept ? [] : await differences(ctx, KEEP);
  const chest = await chestIntact(ctx);
  const built = sum(palette);
  const offUsed = sum(off);
  const pass = built >= 40 && roofBlocks >= 12 && doorway && kept && chest && offUsed <= built * 0.25;
  return {
    pass,
    done: true,
    detail: `room: ${built} house-style blocks ${JSON.stringify(palette)}, ${offUsed} others ${JSON.stringify(off)}, ${roofBlocks} blocks at roof height; doorway ${doorway ? "yes" : "no"}; old house ${kept ? "kept" : `changed at ${changed.slice(0, 6).join(", ")}`}; chest ${chest ? "intact" : "touched"}`,
  };
}
