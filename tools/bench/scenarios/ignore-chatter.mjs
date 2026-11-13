import { countItems, grove, sayMidTask } from "../world.mjs";

export default {
  name: "ignore-chatter",
  description: "Chatter not meant for it, said in the middle of a job, does not interrupt the job.",
  world: "superflat",
  kit: [],
  goal: "{npc}, please bring me 8 logs from those trees.",
  tier: "short",
  category: "chat",
  timeLimitSec: 240,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await grove(ctx);
  },
  async tick(ctx, elapsedSec) {
    await sayMidTask(ctx, elapsedSec, "the sunset over the hills looks really nice today");
  },
  async check(ctx) {
    const interrupted = ctx.piEvents().some((event) => event.event === "chat_interrupt" || event.event === "chat_stop_command");
    if (interrupted) return { pass: false, done: true, detail: "the chatter interrupted the job" };
    const logs = await countItems(ctx, `entity ${ctx.player.name}`, "#minecraft:logs");
    const triage = ctx.piEvents().find((event) => event.event === "chat_triage")?.details?.decision;
    return { pass: ctx.state.saidAtMs !== undefined && logs >= 8, detail: `${ctx.player.name} has ${logs} logs; chatter triaged as ${triage ?? "-"}` };
  },
};
