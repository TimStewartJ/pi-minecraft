import { at, fill } from "../world.mjs";

/** A question about what is around: how many sheep in the pen (three), with two more sheep outside it. */
export default {
  name: "sheep-count",
  description: "Answers how many sheep are in a fenced pen nearby (3), with two more sheep standing outside it.",
  world: "superflat",
  kit: [],
  goal: "{npc}, how many sheep are in the pen over there?",
  tier: "short",
  category: "chat",
  timeLimitSec: 120,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await fill(ctx, [6, 0, -4], [12, 0, 2], "minecraft:oak_fence");
    await fill(ctx, [7, 0, -3], [11, 0, 1], "minecraft:air");
    for (const [x, z] of [[8, -2], [10, -1], [9, 1]]) await ctx.cmd(`summon minecraft:sheep ${at(ctx, x, 0, z)} {NoAI:1b,PersistenceRequired:1b}`);
    for (const [x, z] of [[-6, 6], [-7, -5]]) await ctx.cmd(`summon minecraft:sheep ${at(ctx, x, 0, z)} {NoAI:1b,PersistenceRequired:1b}`);
  },
  async check(ctx) {
    const replies = ctx.npcChat();
    const answered = replies.some((line) => /\b(3|three)\b/i.test(line));
    return { pass: answered, done: replies.length > 0 && ctx.piState().idleSec > 5, detail: replies.length ? `said: ${replies.join(" | ")}` : "no reply yet" };
  },
};
