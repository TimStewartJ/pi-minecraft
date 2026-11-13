export default {
  name: "chat-hello",
  description: "Answers a direct question in chat about its own inventory.",
  world: "superflat",
  kit: ["bread 3", "torch 5"],
  goal: "Hi {npc}! What do you have in your inventory?",
  tier: "short",
  category: "chat",
  timeLimitSec: 90,
  costLimit: 0.5,
  async check(ctx) {
    const replies = ctx.npcChat();
    const answered = replies.some((line) => /bread/i.test(line) && /torch/i.test(line));
    return { pass: answered, detail: replies.length ? `said: ${replies.at(-1)}` : "no reply yet" };
  },
};
