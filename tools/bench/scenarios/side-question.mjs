import { countItems, grove, sayMidTask } from "../world.mjs";

export default {
  name: "side-question",
  description: "Asked how it is going in the middle of a job, it answers within ~20 s and still finishes the job.",
  timeLimitSec: 240,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await grove(ctx);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, please bring me 8 logs from those trees.`);
  },
  async tick(ctx, elapsedSec) {
    await sayMidTask(ctx, elapsedSec, `${ctx.npc.name}, how many logs do you have so far?`);
  },
  async check(ctx) {
    if (ctx.state.saidAtMs === undefined) return { pass: false, detail: "waiting for the NPC to get busy" };
    const since = (Date.now() - ctx.state.saidAtMs) / 1000;
    // a reply after the question that gives a number
    if (ctx.state.answeredSec === undefined) {
      // a count, or "none yet" in words ("I don't have any yet")
      const answer = ctx.npcChatSince(ctx.state.saidAtMs).find((line) => /\d|\b(one|two|three|four|five|six|seven|eight|none|zero|any|no logs)\b/i.test(line));
      if (answer) {
        ctx.state.answeredSec = since;
        ctx.state.answer = answer;
      }
    }
    if (ctx.state.answeredSec === undefined && since > 30) return { pass: false, done: true, detail: "no answer to the question within 30 s" };
    const logs = await countItems(ctx, `entity ${ctx.player.name}`, "#minecraft:logs");
    const answered = ctx.state.answeredSec !== undefined ? `answered after ${ctx.state.answeredSec.toFixed(0)} s ("${ctx.state.answer}")` : "not answered yet";
    return {
      pass: ctx.state.answeredSec !== undefined && ctx.state.answeredSec <= 20 && logs >= 8,
      done: ctx.state.answeredSec !== undefined && ctx.state.answeredSec > 20,
      detail: `${answered}; ${ctx.player.name} has ${logs} logs`,
      metric: { answerSec: ctx.state.answeredSec ?? null },
    };
  },
};
