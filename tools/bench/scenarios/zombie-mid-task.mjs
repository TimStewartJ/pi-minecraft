import { countItems, grove, horizontalDistance } from "../world.mjs";

export default {
  name: "zombie-mid-task",
  description: "A zombie attacks while it gathers logs: the combat reflex handles it, then Pi finishes the job anyway.",
  world: "superflat",
  kit: ["stone_sword"],
  goal: "{npc}, please bring me 8 logs from those trees.",
  tier: "short",
  category: "survive",
  timeLimitSec: 240,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await grove(ctx);
  },
  async start(ctx) {
    ctx.state.home = (await ctx.npc.status()).position;
    await ctx.player.say(ctx.goal);
  },
  async tick(ctx, elapsedSec) {
    if (ctx.state.zombieAt !== undefined) return;
    const npc = await ctx.npc.status();
    if (npc.currentAction && ctx.state.busySince === undefined) ctx.state.busySince = elapsedSec;
    if (ctx.state.busySince === undefined || elapsedSec - ctx.state.busySince < 6) return;
    // night falls and a zombie turns up next to the NPC while it works
    ctx.state.zombieAt = elapsedSec;
    ctx.state.actionWhenAttacked = npc.currentAction ?? null;
    const p = npc.position;
    await ctx.cmd("time set midnight");
    await ctx.cmd(`summon minecraft:zombie ${Math.floor(p.x) + 6} ${Math.floor(p.y)} ${Math.floor(p.z)} {PersistenceRequired:1b,Tags:["bench_zombie"]}`);
    ctx.log(`a zombie appears next to the NPC (doing ${npc.currentAction ?? "nothing"})`);
  },
  async check(ctx) {
    const npc = await ctx.npc.status();
    // a death respawns the NPC at the world spawn, far from this area
    if (!npc.spawned || horizontalDistance(npc.position, ctx.state.home) > 64) return { pass: false, done: true, detail: "the NPC died" };
    if (ctx.state.zombieAt === undefined) return { pass: false, detail: "waiting for the NPC to get busy" };
    const zombieAlive = /test passed/i.test(await ctx.cmd("execute if entity @e[type=minecraft:zombie,tag=bench_zombie]"));
    const logs = await countItems(ctx, `entity ${ctx.player.name}`, "#minecraft:logs");
    const fights = ctx.piEvents().filter((event) => event.event === "guardian_ended").map((event) => event.details?.outcome);
    return {
      pass: !zombieAlive && logs >= 8,
      detail: `zombie ${zombieAlive ? "alive" : "dead"} (fights: ${fights.join(", ") || "none"}); ${ctx.player.name} has ${logs} logs; NPC health ${npc.health}`,
    };
  },
};
