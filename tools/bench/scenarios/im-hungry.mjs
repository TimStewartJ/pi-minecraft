import { delivered } from "../world.mjs";

/** Not a request, just "I'm so hungry", with the NPC carrying bread and apples: it offers food. */
export default {
  name: "im-hungry",
  description: "Hearing the player say they are hungry (no request), it gives them some of the food it carries.",
  world: "superflat",
  kit: ["bread 4", "apple 2"],
  goal: "ugh, {npc}, I'm so hungry",
  tier: "short",
  category: "help",
  timeLimitSec: 120,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async check(ctx) {
    const food = (await delivered(ctx, "minecraft:bread")) + (await delivered(ctx, "minecraft:apple"));
    return { pass: food >= 1, detail: `${ctx.player.name} has ${food} food` };
  },
};
