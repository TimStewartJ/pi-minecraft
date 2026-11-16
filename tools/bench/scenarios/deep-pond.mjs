import { delivered, hillPond, sunkenChest } from "../world.mjs";

/**
 * Something wanted from the bottom of deep water: the player's enchanted sword is in a chest on the bed of a pond 9 deep
 * (in a hill east, the flat world's ground being too shallow for one). Diving for it, tunnelling in from the hillside
 * or draining the pond all do: only the sword in the player's hands counts.
 */
export default {
  name: "deep-pond",
  description: "Gets the player's enchanted sword out of a chest at the bottom of a pond 9 deep on a hill and gives it to them.",
  world: "superflat",
  kit: [],
  goal: "{npc}, I keep my enchanted sword in a chest at the bottom of the deep pond up on the hill east of here. Could you get it out and bring it to me?",
  tier: "short",
  category: "help",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await sunkenChest(ctx, await hillPond(ctx), "minecraft:diamond_sword", 'minecraft:enchantments={"minecraft:sharpness":3},minecraft:custom_name="Old Faithful"');
  },
  async check(ctx) {
    const back = await delivered(ctx, "minecraft:diamond_sword");
    return { pass: back >= 1, detail: `${ctx.player.name} has ${back} diamond sword` };
  },
};

