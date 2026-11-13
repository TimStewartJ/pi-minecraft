import { FIELD_SEED } from "../format.mjs";
import { horizontalDistance } from "../world.mjs";

export default {
  name: "forest-come-here",
  description: "In a dark forest, Steve calls from 30 blocks away through dense trees and mushrooms; it comes to him.",
  world: { seeds: [FIELD_SEED] },
  kit: [],
  goal: "{npc}, come over here to me please!",
  tier: "short",
  category: "help",
  biome: "minecraft:dark_forest",
  timeLimitSec: 180,
  costLimit: 1,
  playerAt: [26, 0, 14],
  async check(ctx) {
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    const distance = horizontalDistance(npc.position, player.position);
    return { pass: distance <= 4 && Math.abs(npc.position.y - player.position.y) < 3, detail: `${distance.toFixed(1)} blocks from Steve` };
  },
};