import { horizontalDistance, pos } from "../world.mjs";

const DESTINATION = [40, 0, 24];

export default {
  name: "follow-me",
  description: "Follows a player who asks it to, while the player walks 45 blocks away.",
  world: "superflat",
  kit: [],
  goal: "{npc}, follow me please.",
  tier: "short",
  category: "help",
  timeLimitSec: 180,
  costLimit: 0.5,
  playerAt: [4, 0, 0],
  async tick(ctx, elapsedSec) {
    // the player sets off once the NPC is following (or after 30 s, so a slow start is still measured)
    if (ctx.state.walking) return;
    const npc = await ctx.npc.status();
    if (npc.following === ctx.player.name || elapsedSec >= 30) {
      ctx.state.walking = true;
      const [x, y, z] = DESTINATION;
      const to = pos(ctx, x, y, z);
      ctx.log(`${ctx.player.name} walks to ${to.x} ${to.y} ${to.z}`);
      ctx.state.walk = ctx.player.act({ type: "move_to", position: to, range: 1, timeoutMs: 90_000 });
    }
  },
  async check(ctx) {
    const [x, y, z] = DESTINATION;
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    const arrived = horizontalDistance(player.position, pos(ctx, x, y, z)) <= 2;
    const distance = horizontalDistance(npc.position, player.position);
    return {
      pass: Boolean(ctx.state.walking) && arrived && distance <= 6,
      detail: `${ctx.player.name} ${arrived ? "arrived" : ctx.state.walking ? "walking" : "waiting"}, NPC ${distance.toFixed(1)} blocks behind`,
    };
  },
};
