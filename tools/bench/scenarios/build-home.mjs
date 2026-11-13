import { countBlocks } from "../world.mjs";

const BOX = [[-14, -1, -14], [14, 8, 14]];

/** Open-ended: "build something nice for us to live in, right here", with planks, cobblestone, glass and a door carried. */
export default {
  name: "build-home",
  description: "Builds a home of its own design from the planks, cobblestone, glass and door it carries (walls, a roof, a door).",
  world: "superflat",
  kit: ["oak_planks 128", "cobblestone 64", "glass 12", "oak_door 1"],
  goal: "{npc}, build something nice for us to live in, right around here. Your design!",
  tier: "short",
  category: "build",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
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
