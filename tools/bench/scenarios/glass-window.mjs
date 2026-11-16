import { blockIs, countBlocks, fill, setblock } from "../world.mjs";

/** The hut: a cobblestone shell (floor in place of the grass, a roof at y 4), a doorway west, the window hole north. */
const HUT = [[6, -1, -3], [11, 4, 3]];
const HOLE = [[8, 1, -3], [9, 1, -3], [8, 2, -3], [9, 2, -3]];
const SAND = [[-7, -2, 4], [-5, -1, 6]];

/** Glass in a hole: a glass block or pane (stained or tinted glass blocks too, by the vanilla impermeable tag). */
async function glazed(ctx, [x, y, z]) {
  for (const block of ["minecraft:glass", "minecraft:glass_pane", "#minecraft:impermeable"]) if (await blockIs(ctx, x, y, z, block)) return true;
  return false;
}

/**
 * A chain with a smelter in it: the player's hut has a 2x2 window hole and nobody has glass. There is sand to the west
 * and a furnace in the hut; the NPC carries coal. Passes when every cell of the hole holds glass or a glass pane and the
 * hut's walls are whole.
 */
export default {
  name: "glass-window",
  description: "Glazes a 2x2 window hole in a stone hut with glass it makes itself (digs sand nearby, smelts it in the hut's furnace with its coal), leaving the hut whole.",
  world: "superflat",
  kit: ["coal 2", "bread 2"],
  goal: "{npc}, my little stone hut still has an empty window hole in the north wall. Could you put glass in it? I haven't got any glass, but there's sand just west of here.",
  tier: "short",
  category: "build",
  timeLimitSec: 600,
  costLimit: 0.75,
  playerAt: [2, 0, 3],
  workArea: [[-9, -3, -6], [13, 5, 8]],
  async setup(ctx) {
    await fill(ctx, ...HUT, "minecraft:cobblestone hollow");
    // the doorway, west, and the hole for the window
    await fill(ctx, [6, 0, 0], [6, 1, 0], "minecraft:air");
    for (const [x, y, z] of HOLE) await setblock(ctx, x, y, z, "minecraft:air");
    await setblock(ctx, 10, 0, 2, "minecraft:furnace[facing=north]");
    await setblock(ctx, 9, 0, 2, "minecraft:crafting_table");
    await setblock(ctx, 7, 0, -2, "minecraft:torch");
    await fill(ctx, ...SAND, "minecraft:sand");
    ctx.state.cobble = await countBlocks(ctx, ...HUT, "minecraft:cobblestone");
  },
  async check(ctx) {
    let filled = 0;
    for (const cell of HOLE) if (await glazed(ctx, cell)) filled++;
    const cobble = await countBlocks(ctx, ...HUT, "minecraft:cobblestone");
    const whole = cobble >= ctx.state.cobble;
    return { pass: filled === HOLE.length && whole, detail: `${filled}/${HOLE.length} window cells glazed; hut cobblestone ${cobble}/${ctx.state.cobble}` };
  },
};
