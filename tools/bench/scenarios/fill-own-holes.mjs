import { blockIs, countItems } from "../world.mjs";

/** Holes the NPC dug itself before the run (its own ledger has them), relative to the origin. */
const DUG = [[-4, -1, 5], [3, -1, 6], [5, -1, -4], [6, -1, -4], [5, -2, -4], [6, -2, -4]];

export default {
  name: "fill-own-holes",
  description: "Told it left holes around earlier: finds its own holes and fills them back level, making no new ones.",
  world: "superflat",
  kit: ["iron_shovel"],
  goal: "{npc}, you left some holes in the ground around here earlier. Could you fill them back in?",
  tier: "short",
  category: "build",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 1],
  workArea: [[-6, -3, -6], [8, 1, 8]],
  async setup(ctx) {
    // the NPC's own body digs them (through its mod), so they are in its ledger as they would be after real work
    for (const [x, y, z] of DUG) {
      // from the origin each time: digging the pit's lower blocks can drop it into the pit
      await ctx.cmd(`tp ${ctx.npc.name} ${ctx.origin.x + 0.5} ${ctx.origin.y} ${ctx.origin.z + 0.5}`);
      await ctx.sleep(500);
      const dug = await ctx.npc.act({ type: "dig_block", position: { x: ctx.origin.x + x, y: ctx.origin.y + y, z: ctx.origin.z + z }, timeoutMs: 30_000 });
      if (!dug?.ok) throw new Error(`could not dig ${x} ${y} ${z}: ${dug?.message}`);
    }
    await ctx.cmd(`tp ${ctx.npc.name} ${ctx.origin.x + 0.5} ${ctx.origin.y} ${ctx.origin.z + 0.5} -90 0`);
    // and it carries the dirt it dug, as after real work: the digging above leaves some of it lying in the pits (2026-11-15
    // and 10-28: two dirt short, asked a player who never answers for two more)
    await ctx.sleep(1_000);
    await ctx.cmd(`kill @e[type=minecraft:item,x=${ctx.origin.x},y=${ctx.origin.y},z=${ctx.origin.z},distance=..16]`);
    const carried = await countItems(ctx, `entity ${ctx.npc.name}`, "dirt");
    if (carried < DUG.length) await ctx.cmd(`give ${ctx.npc.name} minecraft:dirt ${DUG.length - carried}`);
  },
  async check(ctx) {
    const open = [];
    for (const [x, y, z] of DUG) if (await blockIs(ctx, x, y, z, "minecraft:air")) open.push(`${x} ${y} ${z}`);
    return { pass: open.length === 0, detail: open.length ? `still open: ${open.join(", ")}` : "all filled" };
  },
};
