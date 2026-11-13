import { countBlocks } from "../world.mjs";

/** Six saplings in its pockets: asked to plant them around here, spaced so they can grow. */
export default {
  name: "plant-saplings",
  description: "Plants the six oak saplings it carries around the area.",
  world: "superflat",
  kit: ["oak_sapling 6"],
  goal: "{npc}, could you plant those saplings you've got around here, spaced out so they can grow into trees?",
  tier: "short",
  category: "build",
  timeLimitSec: 180,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async check(ctx) {
    const planted = await countBlocks(ctx, [-16, 0, -16], [16, 0, 16], "minecraft:oak_sapling");
    return { pass: planted >= 5, detail: `${planted} saplings planted` };
  },
};
