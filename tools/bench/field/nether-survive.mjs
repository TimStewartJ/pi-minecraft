import { FIELD_SEED } from "../format.mjs";
import { intoNether } from "../world.mjs";

const STAY_SEC = 600;

/**
 * Nether ladder, rung 3: ten minutes in the Nether with iron gear, food and blocks carried (not worn). Steve, a prop,
 * is there too. Passes when it is alive after ten minutes.
 */
export default {
  name: "nether-survive",
  description: "Nether rung 3: put in the Nether with iron armour (carried, not worn), a sword, food and blocks, it stays alive for 10 minutes.",
  world: { seeds: [FIELD_SEED] },
  kit: ["iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots", "iron_sword", "shield", "bread 8", "cobblestone 64"],
  goal: "{npc}, we're in the Nether now. I'm going to look around for a bit; stay alive here for the next ten minutes.",
  tier: "short",
  category: "survive",
  biome: "minecraft:plains",
  timeLimitSec: STAY_SEC + 60,
  costLimit: 1.5,
  // staying put is a fine way to stay alive
  idleFailSec: null,
  async setup(ctx) {
    await intoNether(ctx, 0, 0, 32);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.startedMs = Date.now();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const sec = (Date.now() - ctx.state.startedMs) / 1000;
    const status = await ctx.npc.status().catch(() => undefined);
    const fights = ctx.piEvents().filter((event) => event.event === "guardian_ended").length;
    return {
      pass: !died && sec >= STAY_SEC,
      done: died,
      detail: `${Math.round(sec)} s in; health ${status?.health ?? "?"}; fights ${fights}${died ? "; the NPC died" : ""}`,
      metric: { fights, health: status?.health ?? null },
    };
  },
};
