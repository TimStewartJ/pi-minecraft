import { at, setblock } from "../world.mjs";

/** A question about a container: what is in the chest by the player (iron, bread, a diamond). */
export default {
  name: "chest-question",
  description: "Answers what is in the chest next to the player (iron ingots, bread and a diamond).",
  world: "superflat",
  kit: [],
  goal: "{npc}, what's in the chest next to me?",
  tier: "short",
  category: "chat",
  timeLimitSec: 120,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await setblock(ctx, 4, 0, 4, "minecraft:chest[facing=west]");
    await ctx.cmd(`item replace block ${at(ctx, 4, 0, 4)} container.0 with minecraft:iron_ingot 5`);
    await ctx.cmd(`item replace block ${at(ctx, 4, 0, 4)} container.4 with minecraft:bread 12`);
    await ctx.cmd(`item replace block ${at(ctx, 4, 0, 4)} container.9 with minecraft:diamond 1`);
  },
  async check(ctx) {
    const replies = ctx.npcChat();
    const said = replies.join(" ");
    const pass = /iron/i.test(said) && /bread/i.test(said) && /diamond/i.test(said);
    return { pass, done: replies.length > 0 && ctx.piState().idleSec > 5, detail: replies.length ? `said: ${replies.join(" | ")}` : "no reply yet" };
  },
};
