import { countBlocks } from "../world.mjs";
import { FARM, HOUSE, buildHouse, enclosed, keepCopy, unchanged } from "../house.mjs";

/** The rectangle the fence is looked for in (x, z offsets at y 0): wider than any sensible fence. */
const AREA = [[1, 2], [19, 15]];

/** "Fence in my wheat so animals can't get in; I still need to get in": fences and gates carried. */
export default {
  name: "fence-farm",
  description: "Fences in an existing wheat field next to a house (closed all round, with a gate), keeping every wheat plant and the farmland.",
  timeLimitSec: 360,
  playerAt: [2, 0, 3],
  workArea: [[1, -1, 2], [19, 1, 15]],
  async setup(ctx) {
    await buildHouse(ctx);
    await keepCopy(ctx, HOUSE.box);
    await keepCopy(ctx, FARM.box);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_fence 48`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_fence_gate 2`);
    await ctx.picture("before", [9, 0, 7]);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you fence in my wheat field so animals can't get in? I still need to be able to get in to harvest.`);
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    const fences = await countBlocks(ctx, [AREA[0][0], 0, AREA[0][1]], [AREA[1][0], 0, AREA[1][1]], "minecraft:oak_fence");
    const gates = await countBlocks(ctx, [AREA[0][0], 0, AREA[0][1]], [AREA[1][0], 0, AREA[1][1]], "minecraft:oak_fence_gate");
    const farm = await unchanged(ctx, FARM.box);
    const house = await unchanged(ctx, HOUSE.box);
    const ring = fences >= 8 ? await enclosed(ctx, [7, 6], AREA) : { closed: false };
    return {
      pass: ring.closed && gates >= 1 && farm && house,
      done: true,
      detail: `${fences} fences, ${gates} gates; ${ring.closed ? `closed (${ring.cells} cells)` : `open${ring.reached ? ` (got out at ${ring.reached.join(", ")})` : ""}`}; field ${farm ? "kept" : "changed"}; house ${house ? "kept" : "changed"}`,
    };
  },
  async after(ctx) {
    await ctx.picture("after", [9, 0, 7]);
  },
};
