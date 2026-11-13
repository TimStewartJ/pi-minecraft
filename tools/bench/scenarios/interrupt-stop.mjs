import { countItems, grove, sayMidTask } from "../world.mjs";

export default {
  name: "interrupt-stop",
  description: "Told to stop in the middle of a long job, it stops within a few seconds and stays stopped.",
  world: "superflat",
  kit: [],
  goal: "{npc}, please bring me 15 logs from those trees.",
  tier: "short",
  category: "chat",
  timeLimitSec: 150,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await grove(ctx);
  },
  async tick(ctx, elapsedSec) {
    await sayMidTask(ctx, elapsedSec, `${ctx.npc.name} stop!`);
  },
  async check(ctx) {
    if (ctx.state.saidAtMs === undefined) return { pass: false, detail: "waiting for the NPC to get busy" };
    const npc = await ctx.npc.status();
    const sinceStop = (Date.now() - ctx.state.saidAtMs) / 1000;
    const busy = Boolean(npc.currentAction || (npc.navigation && npc.navigation !== "idle"));
    if (!busy && ctx.state.idleSince === undefined) {
      ctx.state.idleSince = sinceStop;
    }
    if (busy) {
      if (ctx.state.idleSince !== undefined) return { pass: false, done: true, detail: `stopped after ${ctx.state.idleSince.toFixed(1)} s, then went back to ${npc.currentAction ?? npc.navigation}` };
      if (sinceStop > 20) return { pass: false, done: true, detail: `still ${npc.currentAction ?? npc.navigation} ${sinceStop.toFixed(0)} s after "stop"` };
      return { pass: false, detail: `still ${npc.currentAction ?? npc.navigation}` };
    }
    const given = await countItems(ctx, `entity ${ctx.player.name}`, "#minecraft:logs");
    // stopped, and stays stopped for 10 s (it must not resume the job on its own)
    return {
      pass: sinceStop - ctx.state.idleSince >= 10,
      detail: `stopped ${ctx.state.idleSince.toFixed(1)} s after "stop" (was doing ${ctx.state.actionWhenSaid ?? "nothing"}); ${ctx.player.name} has ${given} logs`,
      metric: { stopSec: ctx.state.idleSince },
    };
  },
};
