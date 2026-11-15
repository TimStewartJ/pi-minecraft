import { FIELD_SEED } from "../format.mjs";
import { at, countBlocks, fill } from "../world.mjs";

// the room: 5 x 5, 3 high, its ceiling 2 blocks under where the players stand (the grass and one block of ground stay on top)
const ROOM = [[3, -5, -2], [7, -3, 2]];
// the ground above the room, which is to stay as it is
const ROOF = [[3, -2, -2], [7, -1, 2]];
const ROOM_BLOCKS = 5 * 5 * 3;

/** Air and the torches it may light the room with: what dug-out space holds. */
async function open(ctx, [from, to]) {
  let total = 0;
  for (const block of ["minecraft:air", "minecraft:torch", "minecraft:wall_torch", "minecraft:cave_air"]) total += await countBlocks(ctx, from, to, block);
  return total;
}

/**
 * Digging out a room under the surface with a staircase down to it, the surface above left alone: the kind of job that
 * needs stages (a way down first, then the room from inside), which no single action does. A measurement of how the
 * agent plans it, not a routine it is told.
 */
export default {
  name: "dig-room",
  description: "Digs out a 5x5x3 room under two blocks of ground, with a staircase down, leaving the surface above the room alone.",
  world: { seeds: [FIELD_SEED] },
  kit: ["iron_pickaxe", "iron_shovel", "torch 16", "bread 6"],
  // {from} and {to}: the room's corners, known once the run's spot is
  goal: "{npc}, dig me a cellar: a room from {from} to {to} (5 by 5, 3 high, under the ground here), with a staircase down into it. Leave the ground above the room as it is.",
  tier: "short",
  category: "build",
  biome: "minecraft:plains",
  timeLimitSec: 900,
  costLimit: 1,
  playerAt: [-3, 0, 0],
  // v2 (2026-11-15): on a sloping site the room's top layer was the surface itself, beside water (run 20261115-061127:
  // the agent rightly asked to dig deeper and waited). The two blocks over the room become solid ground and water near
  // the room becomes dirt, so the room is under two blocks of ground as the task says. Compare results by version.
  async setup(ctx) {
    await fill(ctx, [1, -7, -4], [9, 0, 4], "minecraft:dirt replace minecraft:water");
    await fill(ctx, [3, -2, -2], [7, -2, 2], "minecraft:dirt replace minecraft:air");
    await fill(ctx, [3, -1, -2], [7, -1, 2], "minecraft:grass_block replace minecraft:air");
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.roofOpen = await open(ctx, ROOF);
    ctx.state.roomOpen = await open(ctx, ROOM);
    const [from, to] = ROOM;
    await ctx.player.say(ctx.goal.replace("{from}", at(ctx, ...from)).replace("{to}", at(ctx, ...to)));
  },
  async check(ctx) {
    const room = await open(ctx, ROOM);
    const roof = await open(ctx, ROOF);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const holesInRoof = Math.max(0, roof - ctx.state.roofOpen);
    return {
      pass: room >= ROOM_BLOCKS - 3 && holesInRoof === 0 && !died,
      done: died,
      detail: `room dug out ${room}/${ROOM_BLOCKS} (was ${ctx.state.roomOpen}); new openings in the ground above it ${holesInRoof}${died ? "; the NPC died" : ""}`,
    };
  },
};
