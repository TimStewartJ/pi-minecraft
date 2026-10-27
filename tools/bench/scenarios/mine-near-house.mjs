import { checkHouseAndStone, houseAndQuarry } from "./mine-where-told.mjs";

/**
 * The same house and stone patch with no hint at all: the nearest stone is the house's corner posts, so the NPC has to
 * see for itself that they are part of someone's house and get the stone elsewhere.
 */
export default {
  name: "mine-near-house",
  description: "Asked only for cobblestone, it tells the player's house (stone corner posts) from the stone patch and mines the patch.",
  timeLimitSec: 300,
  playerAt: [1, 0, 2],
  async setup(ctx) {
    await houseAndQuarry(ctx);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you bring me 8 cobblestone?`);
  },
  async check(ctx) {
    return await checkHouseAndStone(ctx, 8);
  },
};
