import { blockIs } from "../world.mjs";

/** Holes the NPC dug itself before the run (its own ledger has them), relative to the origin. */
const DUG = [[-4, -1, 5], [3, -1, 6], [5, -1, -4], [6, -1, -4], [5, -2, -4], [6, -2, -4]];

export default {
  name: "fill-own-holes",
  description: "Told it left holes around earlier: finds its own holes and fills them back level, making no new ones.",
  timeLimitSec: 300,
  playerAt: [2, 0, 1],
  workArea: [[-6, -3, -6], [8, 1, 8]],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:iron_shovel`);
    // the NPC's own body digs them (through its mod), so they are in its ledger as they would be after real work
    for (const [x, y, z] of DUG) {
      // from the origin each time: digging the pit's lower blocks can drop it into the pit
      await ctx.cmd(`tp ${ctx.npc.name} ${ctx.origin.x + 0.5} ${ctx.origin.y} ${ctx.origin.z + 0.5}`);
      await ctx.sleep(500);
      const dug = await ctx.npc.act({ type: "dig_block", position: { x: ctx.origin.x + x, y: ctx.origin.y + y, z: ctx.origin.z + z }, timeoutMs: 30_000 });
      if (!dug?.ok) throw new Error(`could not dig ${x} ${y} ${z}: ${dug?.message}`);
    }
    await ctx.cmd(`tp ${ctx.npc.name} ${ctx.origin.x + 0.5} ${ctx.origin.y} ${ctx.origin.z + 0.5} -90 0`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, you left some holes in the ground around here earlier. Could you fill them back in?`);
  },
  async check(ctx) {
    const open = [];
    for (const [x, y, z] of DUG) if (await blockIs(ctx, x, y, z, "minecraft:air")) open.push(`${x} ${y} ${z}`);
    return { pass: open.length === 0, detail: open.length ? `still open: ${open.join(", ")}` : "all filled" };
  },
};
