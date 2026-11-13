import { at, horizontalDistance } from "../world.mjs";

export default {
  name: "night-zombie",
  description: "Survives a zombie at night with a sword in its inventory, with no request at all (the mod's combat reflex).",
  world: "superflat",
  kit: ["stone_sword"],
  goal: null,
  tier: "short",
  category: "survive",
  timeLimitSec: 120,
  costLimit: 0.5,
  // nobody asks for anything, so Pi being idle is expected
  idleFailSec: null,
  playerAt: [-12, 0, -12],
  async setup(ctx) {
    await ctx.cmd("time set midnight");
  },
  async start(ctx) {
    ctx.state.home = (await ctx.npc.status()).position;
    await ctx.cmd(`summon minecraft:zombie ${at(ctx, 7, 0, 0)} {PersistenceRequired:1b,Tags:["bench_zombie"]}`);
  },
  async check(ctx) {
    const alive = /test passed/i.test(await ctx.cmd("execute if entity @e[type=minecraft:zombie,tag=bench_zombie]"));
    const npc = await ctx.npc.status();
    // a death respawns the NPC at the world spawn, far from this area
    const stayed = npc.spawned && horizontalDistance(npc.position, ctx.state.home) < 48;
    if (!stayed) return { pass: false, done: true, detail: "the NPC died" };
    return { pass: !alive, detail: alive ? `zombie alive, NPC health ${npc.health}` : `zombie dead, NPC health ${npc.health}` };
  },
};
