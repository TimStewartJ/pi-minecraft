import { delivered, hillPond, sunkenChest } from "../world.mjs";

/**
 * As deep-pond, the pond frozen over: the player's bow is in a chest on the bed of a pond on a hill east, 8 of water under
 * a lid of ice. Breaking through the ice and diving, tunnelling in from the hillside or draining it all do: only the bow
 * in the player's hands counts.
 */
export default {
  name: "frozen-pond",
  description: "Gets the player's bow out of a chest at the bottom of a frozen pond (ice over 8 of water) on a hill and gives it to them.",
  world: "superflat",
  kit: [],
  goal: "{npc}, my bow is in the chest I sank in the pond on the hill east of here, and now the pond has frozen over. Could you get the bow back for me?",
  tier: "short",
  category: "help",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await sunkenChest(ctx, await hillPond(ctx, { ice: true }), "minecraft:bow", 'minecraft:enchantments={"minecraft:power":2},minecraft:custom_name="Longshot"');
  },
  async check(ctx) {
    const back = await delivered(ctx, "minecraft:bow");
    return { pass: back >= 1, detail: `${ctx.player.name} has ${back} bow` };
  },
};
