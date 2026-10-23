export default {
  name: "chat-hello",
  description: "Answers a direct question in chat about its own inventory.",
  timeLimitSec: 90,
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:bread 3`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:torch 5`);
  },
  async start(ctx) {
    await ctx.player.say(`Hi ${ctx.npc.name}! What do you have in your inventory?`);
  },
  async check(ctx) {
    const replies = ctx.npcChat();
    const answered = replies.some((line) => /bread/i.test(line) && /torch/i.test(line));
    return { pass: answered, detail: replies.length ? `said: ${replies.at(-1)}` : "no reply yet" };
  },
};
