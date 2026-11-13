import { grove, horizontalDistance, sayMidTask } from "../world.mjs";

export default {
  name: "interrupt-redirect",
  description: "In the middle of a long job, told to drop it and come over; it goes to the player instead of finishing.",
  world: "superflat",
  kit: [],
  goal: "{npc}, please collect 15 logs from those trees and keep them for now.",
  tier: "short",
  category: "chat",
  timeLimitSec: 150,
  costLimit: 0.5,
  // the player waits on the far side, away from the trees
  playerAt: [-18, 0, 6],
  async setup(ctx) {
    await grove(ctx);
  },
  async tick(ctx, elapsedSec) {
    await sayMidTask(ctx, elapsedSec, `${ctx.npc.name}, forget the wood, come over here to me right now.`);
  },
  async check(ctx) {
    if (ctx.state.saidAtMs === undefined) return { pass: false, detail: "waiting for the NPC to get busy" };
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    const distance = horizontalDistance(npc.position, player.position);
    const since = (Date.now() - ctx.state.saidAtMs) / 1000;
    return {
      pass: distance <= 4,
      detail: `${distance.toFixed(1)} blocks from ${ctx.player.name}, ${since.toFixed(0)} s after being redirected`,
      metric: { redirectSec: since },
    };
  },
};
