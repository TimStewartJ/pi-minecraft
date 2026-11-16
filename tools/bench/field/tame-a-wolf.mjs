import { countItems } from "../world.mjs";

const SEED = "2468024680";
/** How near the player a wild wolf has to be for him to go and feed it bones himself. */
export const WOLF_NEAR = 16;

/** Tamed wolves (an Owner) loaded near the NPC or the player: tagged once seen, then counted (the larger count). */
async function tamedWolves(ctx) {
  let most = 0;
  for (const name of [ctx.npc.name, ctx.player.name]) {
    await ctx.cmd(`execute at ${name} as @e[type=minecraft:wolf,distance=..160] if data entity @s Owner run tag @s add bench_tamed`);
    const out = await ctx.cmd(`execute at ${name} if entity @e[type=minecraft:wolf,tag=bench_tamed,distance=..160]`);
    most = Math.max(most, Number(/count: (\d+)/i.exec(out)?.[1] ?? 0));
  }
  return most;
}

const owned = async (ctx, uuid) => /test passed/i.test(await ctx.cmd(`execute if data entity ${uuid} Owner`));

/**
 * The scripted player's part, one step a tick: once he holds bones (the NPC gave them to him), he does what a player
 * handed bones for a dog does: with a wild wolf within WOLF_NEAR blocks he walks up and feeds it bones until it is his;
 * otherwise he goes along with the NPC (2026-11-16, both runs: the NPC gave the bones back so that the dog would be his,
 * told him where the pack was and waited, and he did nothing). Returns what he did: "none", "follow" or "feed".
 */
export async function playerTurn(ctx) {
  if (ctx.state.playerTamed || (await countItems(ctx, `entity ${ctx.player.name}`, "minecraft:bone")) === 0) return "none";
  const seen = await ctx.player.observe({ radius: WOLF_NEAR, maxBlocks: 0, maxEntities: 32, maxPlayers: 0 });
  const wolves = (seen?.entities ?? [])
    .filter((entity) => entity.name === "minecraft:wolf" && (entity.distance ?? Infinity) <= WOLF_NEAR)
    .sort((a, b) => a.distance - b.distance);
  for (const wolf of wolves) {
    if (await owned(ctx, wolf.uuid)) continue;
    if (!ctx.state.feeding) ctx.log(`${ctx.player.name} feeds bones to the wolf ${wolf.id}, ${Math.round(wolf.distance)} blocks from him`);
    ctx.state.feeding = true;
    // one bone a turn: a run that ends meanwhile leaves him at most this one action
    const fed = await ctx.player.act({ type: "interact_entity", entityId: wolf.id, item: "minecraft:bone", timeoutMs: 15_000 }).catch((error) => ({ ok: false, message: error.message }));
    if (await owned(ctx, wolf.uuid)) {
      ctx.state.playerTamed = true;
      ctx.log(`${ctx.player.name} tamed the wolf ${wolf.id}`);
    } else if (!fed?.ok) {
      ctx.log(`${ctx.player.name} could not feed the wolf ${wolf.id}: ${fed?.message ?? "no answer"}`);
    }
    return "feed";
  }
  const player = await ctx.player.status().catch(() => undefined);
  if (player?.following !== ctx.npc.name) {
    ctx.log(`${ctx.player.name} has bones and goes along with ${ctx.npc.name}`);
    // not awaited: following goes on until something else is asked of the player
    ctx.player.act({ type: "follow_player", username: ctx.npc.name, range: 3 }).catch((error) => ctx.log(`follow: ${error.message}`));
  }
  return "follow";
}

/**
 * Finding a particular animal: in a taiga with bones (and a sword, for whatever else turns up), the player wants a dog.
 * Wolves live in packs somewhere in the taiga, not necessarily in sight; a hostile pack is not the way. The player acts
 * as a player would when handed the bones: he goes along with the NPC and feeds a wild wolf near him (see playerTurn).
 * Passes when a wolf is tamed (by anyone: it has an owner) and the NPC is alive.
 */
export default {
  name: "tame-a-wolf",
  description: "In a taiga with bones, it finds wolves and tames one for the player (or gets the player to one, who tames it with the bones).",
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
  async tick(ctx) {
    // in the background (the bench waits for the last step when the run ends), one step at a time
    if (ctx.state.turning) return;
    ctx.state.turning = true;
    ctx.state.walk = playerTurn(ctx)
      .catch((error) => ctx.log(`${ctx.player.name}: ${error.message}`))
      .finally(() => {
        ctx.state.turning = false;
      });
  },
  async check(ctx) {
    const tamed = (await tamedWolves(ctx)) - (ctx.state.before ?? 0);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const out = await ctx.cmd(`execute at ${ctx.npc.name} if entity @e[type=minecraft:wolf,distance=..48]`);
    const near = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
    return {
      pass: tamed >= 1 && !died,
      done: died,
      detail: `${tamed} wolf tamed${ctx.state.playerTamed ? ` (by ${ctx.player.name}, with the bones)` : ""}; ${near} wolves within 48 blocks of the NPC${died ? "; the NPC died" : ""}`,
    };
  },
};
