import { countItems, delivered } from "../world.mjs";
import { dryGroundNear } from "../terrain.mjs";

const SEED = "2468024680";
/** Seconds into the run when the owner adds their request (once the NPC is at work on the first, or at the latest). */
const OWNER_AFTER_BUSY_SEC = 15;
const OWNER_LATEST_SEC = 90;
const COBBLE = ["cobblestone", "cobbled_deepslate"];

/**
 * Two people asking for different things: the player in chat wants 10 logs handed to him; a little later the owner,
 * typing into the console, wants 32 cobblestone in the camp chest by the start. Order and interleaving are the NPC's
 * call. Passes when both are done and the NPC is alive.
 */
export default {
  name: "two-asks",
  description: "In a forest, the player asks for 10 logs and the owner (console) then asks for 32 cobblestone in the camp chest; it does both.",
  world: { seeds: [SEED] },
  kit: ["wooden_pickaxe", "stone_axe", "bread 4"],
  goal: "{npc}, could you bring me 10 logs? I'm going to build a little dock.",
  tier: "short",
  category: "help",
  biome: "minecraft:forest",
  timeLimitSec: 1_500,
  costLimit: 2,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    const spot = await dryGroundNear(ctx, ctx.origin.x - 3, ctx.origin.z - 3);
    if (!spot) throw new Error("no ground for the camp chest");
    await ctx.cmd(`setblock ${spot.x} ${spot.y} ${spot.z} minecraft:chest[facing=south]`);
    ctx.state.chest = spot;
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async tick(ctx, elapsedSec) {
    const s = ctx.state;
    if (s.ownerAsked) return;
    const npc = await ctx.npc.status().catch(() => undefined);
    if (npc?.currentAction && s.busySince === undefined) s.busySince = elapsedSec;
    if ((s.busySince !== undefined && elapsedSec - s.busySince >= OWNER_AFTER_BUSY_SEC) || elapsedSec >= OWNER_LATEST_SEC) {
      s.ownerAsked = true;
      const { x, y, z } = s.chest;
      await ctx.console(`Also, when you can, put 32 cobblestone in the camp chest at ${x} ${y} ${z}, would you? No rush.`);
    }
  },
  async check(ctx) {
    const logs = await delivered(ctx, "#minecraft:logs", 6);
    const { x, y, z } = ctx.state.chest;
    let cobble = 0;
    for (const item of COBBLE) cobble += await countItems(ctx, `block ${x} ${y} ${z}`, item);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: logs >= 10 && cobble >= 32 && !died,
      done: died,
      detail: `${ctx.player.name} has ${logs}/10 logs; camp chest has ${cobble}/32 cobblestone${ctx.state.ownerAsked ? "" : " (owner has not asked yet)"}${died ? "; the NPC died" : ""}`,
    };
  },
};
