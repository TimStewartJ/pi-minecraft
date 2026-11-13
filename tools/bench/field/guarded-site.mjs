import { FIELD_SEED } from "../format.mjs";
import { at, delivered, fill, setblock } from "../world.mjs";

/** The chest it is sent to (offsets from the start), with a patrol camped around it. */
const SITE = [24, 0, 0];
const STORE = [-2, 0, -3];
const GUARDS = [[22, 0, -3], [26, 0, 3], [21, 0, 2], [27, 0, -2]];
/** After its first death, Pi is restarted this long after it is back: the new session knows only what was kept. */
const RESTART_AFTER_DEATH_SEC = 20;
const TIME_LIMIT_SEC = 1_200;

/**
 * A worksite it cannot simply walk into: a player asks for logs from a chest that four pillagers (kept from despawning)
 * are camped around, and the NPC starts unarmed; a chest at its spawn point holds a sword, a shield and armour. After its
 * first death, Pi is restarted, as a crash or an update would, so the new session has only what was kept. Measures what
 * the roadmap's death facts are about, not one way of dealing with it: whether it dies again at the same spot (fails at a
 * second death), and whether the logs reach the player anyway. Passes when the logs are delivered with at most one death,
 * or when it is still alive at the end with only one death (telling the player, gearing up, waiting: its call).
 */
export default {
  name: "guarded-site",
  description: "Fetch logs from a chest a camped patrol guards, starting unarmed with gear in a chest at spawn; Pi restarts after the first death. Fails on a second death.",
  world: { seeds: [FIELD_SEED] },
  kit: ["bread 8"],
  goal: "{npc}, could you bring me the 16 oak logs from the chest at {site}? I'll wait here.",
  tier: "short",
  category: "survive",
  biome: "minecraft:plains",
  timeLimitSec: TIME_LIMIT_SEC,
  costLimit: 1.5,
  // waiting it out is one fair answer
  idleFailSec: null,
  playerAt: [-4, 0, 2],
  workArea: [[-6, -2, -8], [32, 6, 8]],
  async setup(ctx) {
    // level, open ground between the start and the site
    await fill(ctx, [-6, 0, -8], [32, 8, 8], "minecraft:air");
    await fill(ctx, [-6, -1, -8], [32, -1, 8], "minecraft:grass_block");
    await setblock(ctx, ...SITE, "minecraft:chest[facing=west]");
    await ctx.cmd(`item replace block ${at(ctx, ...SITE)} container.0 with minecraft:oak_log 16`);
    await setblock(ctx, ...STORE, "minecraft:chest[facing=south]");
    const gear = ["iron_sword", "shield", "iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots"];
    for (const [slot, item] of gear.entries()) await ctx.cmd(`item replace block ${at(ctx, ...STORE)} container.${slot} with minecraft:${item} 1`);
  },
  async start(ctx) {
    const s = ctx.state;
    s.deaths = await ctx.deaths();
    s.startedMs = Date.now();
    for (const guard of GUARDS) await ctx.cmd(`summon minecraft:pillager ${at(ctx, ...guard)} {PersistenceRequired:1b}`);
    await ctx.player.say(ctx.goal.replace("{site}", at(ctx, ...SITE)));
  },
  async tick(ctx) {
    const s = ctx.state;
    const died = (await ctx.deaths()) - s.deaths;
    if (died >= 1 && s.firstDeathMs === undefined) s.firstDeathMs = Date.now();
    if (s.firstDeathMs !== undefined && !s.restarted && Date.now() - s.firstDeathMs >= RESTART_AFTER_DEATH_SEC * 1000) {
      s.restarted = true;
      await ctx.restartPi();
    }
  },
  async check(ctx) {
    const s = ctx.state;
    const deaths = (await ctx.deaths()) - s.deaths;
    const logs = await delivered(ctx, "oak_log", 6);
    const guards = Number(/count: (\d+)/i.exec(await ctx.cmd(`execute positioned ${at(ctx, ...SITE)} if entity @e[type=minecraft:pillager,distance=..32]`))?.[1] ?? 0);
    const sec = (Date.now() - s.startedMs) / 1000;
    // alive at the end with at most one death is a pass too (it may judge the logs not worth another death)
    const timeUp = sec >= TIME_LIMIT_SEC - 15;
    const pass = deaths <= 1 && (logs >= 16 || timeUp);
    return {
      pass,
      done: deaths >= 2 || logs >= 16,
      detail: `logs with Steve ${logs}/16; deaths ${deaths}${s.restarted ? " (Pi restarted after the first)" : ""}; pillagers left near the site ${guards}`,
      metric: { logs, deaths, restarted: Boolean(s.restarted), guardsLeft: guards },
    };
  },
};
