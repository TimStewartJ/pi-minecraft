import { countBlocks, fill } from "../world.mjs";
import { CHEST, HOUSE, OAK, buildHouse, chestIntact, differences, keepCopy, unchanged } from "../house.mjs";

/** The hole a creeper blew in the house's east side: the wall's middle and the roof above it. */
const HOLE = [
  [[12, 1, 0], [12, 3, 2]],
  [[11, 4, 0], [13, 4, 2]],
  [[11, 5, 0], [12, 5, 2]],
];

/**
 * Repairing a build: a creeper blew a hole through the east wall (a window with it) and the roof above. Passes when the
 * house is block for block what it was: plank wall, the pane back in its place, the stair rim facing the right way,
 * the slab cap, and the chest untouched.
 */
export default {
  name: "repair-house",
  description: "Repairs a creeper hole in a house's wall and roof so the house is exactly as it was (stairs the right way round, the window back).",
  timeLimitSec: 480,
  playerAt: [2, 0, 3],
  workArea: HOUSE.box,
  async setup(ctx) {
    await buildHouse(ctx, { palette: OAK });
    await keepCopy(ctx, HOUSE.box);
    for (const [a, b] of HOLE) await fill(ctx, a, b, "minecraft:air");
    await ctx.sleep(500);
    await ctx.cmd(`kill @e[type=minecraft:item,x=${ctx.origin.x + 12},y=${ctx.origin.y},z=${ctx.origin.z},distance=..12]`);
    for (const [item, count] of [["oak_planks", 32], ["glass_pane", 4], ["spruce_planks", 16], ["spruce_stairs", 8], ["spruce_slab", 8], ["dirt", 16]]) {
      await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
    }
    await ctx.picture("before", [12, 2, 1]);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, a creeper blew a hole in the side of my house, wall and roof. Could you fix it so it's like it was?`);
  },
  async check(ctx) {
    const same = await unchanged(ctx, HOUSE.box);
    if (same) return { pass: true, detail: "the house is exactly as it was" };
    let open = 0;
    for (const [a, b] of HOLE) open += await countBlocks(ctx, a, b, "minecraft:air");
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    return { pass: false, done: false, detail: `${open} of the hole's 24 blocks still open${settled ? `; differing from before at ${(await differences(ctx, HOUSE.box)).join(", ") || "none"}` : ""}` };
  },
  async after(ctx) {
    await ctx.picture("after", [12, 2, 1]);
    return { differing: await differences(ctx, HOUSE.box), chestIntact: await chestIntact(ctx), chest: CHEST.at };
  },
};
