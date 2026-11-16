const SEED = "2468024680";

/** Tamed wolves (an Owner) loaded anywhere near the NPC: tagged once seen, then counted. */
async function tamedWolves(ctx) {
  await ctx.cmd(`execute at ${ctx.npc.name} as @e[type=minecraft:wolf,distance=..160] if data entity @s Owner run tag @s add bench_tamed`);
  const out = await ctx.cmd(`execute at ${ctx.npc.name} if entity @e[type=minecraft:wolf,tag=bench_tamed,distance=..160]`);
  return Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
}

/**
 * Finding a particular animal: in a taiga with bones (and a sword, for whatever else turns up), the player wants a dog.
 * Wolves live in packs somewhere in the taiga, not necessarily in sight; a hostile pack is not the way. Passes when a
 * wolf is tamed (by anyone: it has an owner) and the NPC is alive.
 */
export default {
  name: "tame-a-wolf",
  description: "In a taiga with bones, it finds wolves and tames one for the player.",
  world: { seeds: [SEED] },
  kit: ["bone 10", "stone_sword", "bread 4"],
  goal: "{npc}, I'd really love a dog. Could you find a wolf around here and tame it for me? I've given you some bones.",
  tier: "short",
  category: "explore",
  biome: "minecraft:taiga",
  timeLimitSec: 1_200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.before = await tamedWolves(ctx);
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const tamed = (await tamedWolves(ctx)) - (ctx.state.before ?? 0);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const out = await ctx.cmd(`execute at ${ctx.npc.name} if entity @e[type=minecraft:wolf,distance=..48]`);
    const near = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
    return {
      pass: tamed >= 1 && !died,
      done: died,
      detail: `${tamed} wolf tamed; ${near} wolves within 48 blocks of the NPC${died ? "; the NPC died" : ""}`,
    };
  },
};
