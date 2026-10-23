import { horizontalDistance, wall } from "../world.mjs";

export default {
  name: "come-here",
  description: "Walks to a player who asks it to come over, around a wall between them.",
  timeLimitSec: 120,
  playerAt: [16, 0, 0],
  async setup(ctx) {
    await wall(ctx, 8, -6, 6);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, come over here to me please.`);
  },
  async check(ctx) {
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    const distance = horizontalDistance(npc.position, player.position);
    return { pass: distance <= 4, detail: `${distance.toFixed(1)} blocks from ${ctx.player.name}` };
  },
};
