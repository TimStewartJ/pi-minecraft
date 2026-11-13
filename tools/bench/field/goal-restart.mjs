import { existsSync, readFileSync } from "node:fs";
import { FIELD_SEED } from "../format.mjs";
import { countItems } from "../world.mjs";

/** When Pi is restarted: well into the work, so whatever plan it had must survive a new session. */
const RESTART_AT_SEC = 150;
const TOOLS = ["iron_pickaxe", "iron_axe", "iron_sword"];

/**
 * A goal of several jobs that outlives a session: three iron tools from a stone pickaxe and planks (iron and coal to
 * find, a furnace, smelting, crafting), with Pi restarted two and a half minutes in, so the conversation is gone and only what it
 * kept (notebook, goals) and what it can see carry over. Passes when it carries all three tools. Whether it keeps its
 * plan as a goal, in its notebook or not at all is its own choice; the run records which.
 */
export default {
  name: "goal-restart",
  description: "Makes an iron pickaxe, axe and sword from a stone pickaxe and planks, with Pi restarted 2.5 minutes in.",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "oak_planks 16", "dirt 16", "bread 8"],
  goal: "{npc}, could you make yourself an iron pickaxe, an iron axe and an iron sword? You'll have to find the iron and coal around here.",
  tier: "long",
  category: "long-goal",
  biome: "minecraft:windswept_hills",
  timeLimitSec: 2700,
  costLimit: 3,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.startedMs = Date.now();
    await ctx.player.say(ctx.goal);
  },
  async tick(ctx, elapsedSec) {
    if (!ctx.state.restarted && elapsedSec >= RESTART_AT_SEC) {
      ctx.state.restarted = true;
      await ctx.restartPi();
    }
  },
  async check(ctx) {
    const counts = await Promise.all(TOOLS.map((item) => countItems(ctx, `entity ${ctx.npc.name}`, item)));
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const events = ctx.piEvents();
    const goalCalls = events.filter((event) => event.event === "tool_start" && event.details?.name === "minecraft_goal").length;
    const goalsFile = ctx.memoryFile.replace(/\.json$/i, "") + ".goals.json";
    const goals = existsSync(goalsFile) ? JSON.parse(readFileSync(goalsFile, "utf8")).goals ?? [] : [];
    const steps = goals.reduce((sum, goal) => sum + (goal.steps?.length ?? 0), 0);
    const have = TOOLS.filter((_, i) => counts[i] > 0);
    return {
      pass: have.length === TOOLS.length,
      done: died,
      detail: `has ${have.join(", ") || "none of the tools"}${ctx.state.restarted ? "; Pi was restarted" : ""}; goal tool used ${goalCalls}x, ${goals.length} goal(s) with ${steps} steps${died ? "; the NPC died" : ""}`,
      metric: { tools: have.length, goalCalls, goals: goals.length, goalSteps: steps },
    };
  },
};
