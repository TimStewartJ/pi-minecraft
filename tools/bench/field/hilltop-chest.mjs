import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";
import { compass, dryTop, loadArea, surfaceY, unloadArea } from "../terrain.mjs";

/** Where the hill is looked for: offsets north of the start (north is -z), the highest dry column found there. */
const SECTOR = { dx: [-40, 40], dz: [-110, -50], step: 8 };
/** Not a peak it would need a day to climb: at most this much above the start. */
const MAX_RISE = 45;
export const TOOLS = ["iron_pickaxe", "iron_shovel", "bucket"];

/**
 * Navigation by a description and a climb, with night coming: the player's chest stands on the highest ground found
 * 50-110 blocks north of the start (by a torch), and the goal gives only its rough distance and direction. Late
 * afternoon in windswept hills, so dusk comes on the way. Passes when the player has the three tools from the chest
 * and the NPC is alive.
 */
export default {
  name: "hilltop-chest",
  description: "In windswept hills late in the afternoon, finds the player's chest on the highest hill about 50-110 blocks to the north (given only as distance and direction) and brings back the three tools in it.",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "stone_sword", "dirt 32", "bread 6"],
  goal: "{npc}, I left a chest up on the highest hill, about {dist} blocks {dir} of here, with my spare tools in it. Could you go up and bring them back to me? I'll wait here.",
  tier: "short",
  category: "explore",
  biome: "minecraft:windswept_hills",
  time: 9_500,
  timeLimitSec: 1_200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    const { x, z } = ctx.origin;
    const area = [x + SECTOR.dx[0], z + SECTOR.dz[0], x + SECTOR.dx[1], z + SECTOR.dz[1]];
    await loadArea(ctx, ...area);
    let best;
    try {
      for (let dx = SECTOR.dx[0]; dx <= SECTOR.dx[1]; dx += SECTOR.step) {
        for (let dz = SECTOR.dz[0]; dz <= SECTOR.dz[1]; dz += SECTOR.step) {
          const y = await surfaceY(ctx, x + dx, z + dz);
          if (y === undefined || y - ctx.origin.y > MAX_RISE || (best && y <= best.y)) continue;
          if (await dryTop(ctx, x + dx, z + dz)) best = { x: x + dx, y, z: z + dz };
        }
      }
      if (!best) throw new Error("no dry ground north of the start");
      await ctx.cmd(`setblock ${best.x} ${best.y} ${best.z} minecraft:chest[facing=south]`);
      await ctx.cmd(`setblock ${best.x + 1} ${best.y} ${best.z} minecraft:torch keep`);
      for (const [slot, item] of TOOLS.entries()) await ctx.cmd(`item replace block ${best.x} ${best.y} ${best.z} container.${slot} with minecraft:${item} 1`);
      const check = await ctx.cmd(`execute if block ${best.x} ${best.y} ${best.z} minecraft:chest`);
      if (!/test passed/i.test(check)) throw new Error(`the chest could not be put at ${best.x} ${best.y} ${best.z}`);
    } finally {
      await unloadArea(ctx, ...area);
    }
    ctx.state.chest = best;
    ctx.state.rise = best.y - ctx.origin.y;
    ctx.state.dist = Math.round(Math.hypot(best.x - x, best.z - z) / 10) * 10;
    ctx.state.dir = compass(ctx.origin, best);
    ctx.log(`chest at ${best.x} ${best.y} ${best.z}: ${ctx.state.rise} blocks above the start, ${ctx.state.dist} ${ctx.state.dir}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal.replace("{dist}", String(ctx.state.dist)).replace("{dir}", ctx.state.dir));
  },
  async check(ctx) {
    const got = [];
    for (const tool of TOOLS) if ((await delivered(ctx, `minecraft:${tool}`, 6)) > 0) got.push(tool);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const npc = await ctx.npc.status().catch(() => undefined);
    const { chest } = ctx.state;
    const away = npc?.position && chest ? Math.round(Math.hypot(npc.position.x - chest.x, npc.position.z - chest.z)) : null;
    if (away !== null) ctx.state.closest = Math.min(ctx.state.closest ?? away, away);
    return {
      pass: got.length === TOOLS.length && !died,
      done: died,
      detail: `${ctx.player.name} has ${got.join(", ") || "none"} of ${TOOLS.join(", ")}; NPC ${away ?? "?"} blocks from the chest (closest ${ctx.state.closest ?? "?"})${died ? "; the NPC died" : ""}`,
      metric: { rise: ctx.state.rise ?? null, closest: ctx.state.closest ?? null },
    };
  },
};
