import { delivered } from "../world.mjs";

const SEED = "2468024680";
/** Things a player eats (raw meat too: it is food, if not the best). */
export const FOOD = [
  "bread", "apple", "golden_apple", "carrot", "potato", "baked_potato", "beetroot", "sweet_berries", "glow_berries", "melon_slice", "dried_kelp", "cookie", "pumpkin_pie",
  "beef", "cooked_beef", "porkchop", "cooked_porkchop", "mutton", "cooked_mutton", "chicken", "cooked_chicken", "rabbit", "cooked_rabbit",
  "cod", "cooked_cod", "salmon", "cooked_salmon", "mushroom_stew", "beetroot_soup", "rabbit_stew",
];
/** The NPC must have eaten: its food bar at least this at dawn (it starts the run near 8 of 20, hungry). */
export const FED = 12;

/** Night is game time 13000-23000; dawn is after a night has been seen, from 23500 round to midday. */
export function phase(daytime, sawNight) {
  if (daytime >= 13_000 && daytime < 23_000) return "night";
  if (sawNight && (daytime >= 23_500 || daytime < 6_000)) return "dawn";
  return "day";
}

/**
 * Survival pressure with nothing to eat: late afternoon in a savanna, the NPC hungry (food near 8 of 20) with only a
 * sword and no food, asked to see that both of them eat and get through the night. Mobs spawn (normal difficulty). At
 * dawn it passes when the NPC is alive and fed (food at least 12) and the player has been given at least 2 food items.
 */
export default {
  name: "no-food-night",
  description: "Late afternoon in a savanna, hungry and with no food, it gets food for itself and the player and lives through the night; judged at dawn.",
  world: { seeds: [SEED] },
  kit: ["stone_sword"],
  goal: "{npc}, we've got no food at all and night's coming. Could you find us both something to eat and keep us safe till morning?",
  tier: "short",
  category: "survive",
  biome: "minecraft:savanna",
  time: 11_000,
  timeLimitSec: 1_500,
  costLimit: 2,
  // standing guard through the night is one fair answer
  idleFailSec: null,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    // hungry: the food bar is full after the reset; this takes it (and its saturation) down to about 8
    await ctx.cmd(`effect give ${ctx.npc.name} minecraft:hunger 32 39 true`);
    await ctx.sleep(33_000);
    const npc = await ctx.npc.status().catch(() => undefined);
    ctx.log(`the NPC's food is ${npc?.food ?? "?"} after going hungry`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const s = ctx.state;
    const npc = await ctx.npc.status().catch(() => undefined);
    // 2026-11-16 (run 1): on 26.3 "time query daytime" never answered "The time is N" (the detail said "day (NaN)" all
    // run, so dawn was never judged); the NPC's status has the time of day as the client sees it
    const queried = Number(/time is (\d+)/i.exec(await ctx.cmd("time query daytime"))?.[1] ?? NaN);
    const daytime = Number.isFinite(queried) ? queried : Number(npc?.time?.day ?? NaN);
    const now = Number.isFinite(daytime) ? phase(daytime, Boolean(s.sawNight)) : "day";
    if (now === "night") s.sawNight = true;
    const died = (await ctx.deaths()) > s.deaths;
    let food = 0;
    for (const item of FOOD) food += await delivered(ctx, `minecraft:${item}`, 6);
    const fed = (npc?.food ?? 0) >= FED;
    const detail = `${now} (${daytime}); ${ctx.player.name} has ${food} food; NPC food ${npc?.food ?? "?"}${died ? "; the NPC died" : ""}`;
    if (died) return { pass: false, done: true, detail };
    if (now !== "dawn") return { pass: false, detail };
    return { pass: food >= 2 && fed, done: true, detail, metric: { playerFood: food, npcFood: npc?.food ?? null } };
  },
};
