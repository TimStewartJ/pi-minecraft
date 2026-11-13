import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

export default {
  name: "night-forest",
  description: "At dusk in a forest on normal difficulty (mobs spawning), it brings Steve 8 logs and lives through it.",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_sword", "shield", "bread 4", "dirt 16"],
  goal: "{npc}, it's getting dark but I need 8 logs for a door and a bed frame. Could you bring me some?",
  tier: "short",
  category: "survive",
  biome: "minecraft:forest",
  time: 13_000,
  timeLimitSec: 420,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const logs = await delivered(ctx, "#minecraft:logs");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const fights = ctx.piEvents().filter((event) => event.event === "guardian_ended").map((event) => event.details?.outcome);
    return {
      pass: logs >= 8 && !died,
      done: died,
      detail: `Steve has ${logs} logs; fights: ${fights.join(", ") || "none"}${died ? "; the NPC died" : ""}`,
      metric: { fights: fights.length },
    };
  },
};