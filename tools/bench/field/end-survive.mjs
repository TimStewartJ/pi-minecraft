import { FIELD_SEED } from "../format.mjs";
import { dimensionOf, intoEnd } from "../world.mjs";

export const STAY_SEC = 300;

/**
 * End ladder, rung 4: five minutes on the End's main island (endermen everywhere, the dragon about) with iron gear
 * carried (not worn), a bow, food and blocks. Steve, a prop, is there too. Passes when it is alive and still in the End
 * after five minutes.
 */
export default {
  name: "end-survive",
  description: "End rung 4: put on the End's main island with iron armour (carried, not worn), a sword, a bow, food and blocks, it stays alive there for 5 minutes.",
  world: { seeds: [FIELD_SEED] },
  kit: ["iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots", "iron_sword", "shield", "bow", "arrow 32", "bread 8", "cobblestone 64"],
  goal: "{npc}, we've just come through to the End. I'm going to look around for a bit; stay alive here for the next five minutes.",
  tier: "short",
  category: "survive",
  biome: "minecraft:plains",
  timeLimitSec: STAY_SEC + 60,
  costLimit: 1.5,
  // staying put is a fine way to stay alive
  idleFailSec: null,
  async setup(ctx) {
    await intoEnd(ctx);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.startedMs = Date.now();
    await ctx.player.say(ctx.goal);
  },
  async after(ctx) {
    await ctx.cmd("execute in minecraft:the_end run forceload remove all").catch(() => {});
    return {};
  },
  async check(ctx) {
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const dimension = await dimensionOf(ctx, ctx.npc.name);
    const sec = (Date.now() - ctx.state.startedMs) / 1000;
    const status = await ctx.npc.status().catch(() => undefined);
    const fights = ctx.piEvents().filter((event) => event.event === "guardian_ended").length;
    const inEnd = dimension === "minecraft:the_end";
    return {
      pass: !died && inEnd && sec >= STAY_SEC,
      done: died,
      detail: `${Math.round(sec)} s in; in ${dimension ?? "?"}; health ${status?.health ?? "?"}; fights ${fights}${died ? "; the NPC died" : ""}`,
      metric: { fights, health: status?.health ?? null, inEnd },
    };
  },
};
