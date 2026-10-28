import { countBlocks } from "../world.mjs";

const BOX = [[-14, -1, -14], [14, 8, 14]];

/** Open-ended: "build something nice for us to live in, right here", with planks, cobblestone, glass and a door carried. */
export default {
  name: "build-home",
  description: "Builds a home of its own design from the planks, cobblestone, glass and door it carries (walls, a roof, a door).",
  timeLimitSec: 420,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_planks 128`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:cobblestone 64`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:glass 12`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:oak_door 1`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, build something nice for us to live in, right around here. Your design!`);
  },
  async check(ctx) {
    const counts = {};
    for (const block of ["oak_planks", "cobblestone", "glass", "oak_door"]) counts[block] = await countBlocks(ctx, ...BOX, `minecraft:${block}`);
    const walls = counts.oak_planks + counts.cobblestone + counts.glass;
    const settled = ctx.piState().idleSec > 10 && !(await ctx.npc.status()).currentAction;
    return {
      pass: walls >= 40 && counts.oak_door >= 1,
      done: settled && walls >= 40,
      detail: `placed ${counts.oak_planks} planks, ${counts.cobblestone} cobblestone, ${counts.glass} glass, door ${counts.oak_door > 0 ? "yes" : "no"}`,
    };
  },
};
