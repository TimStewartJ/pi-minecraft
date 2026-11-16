import { fill, pos } from "../world.mjs";

/** The rock: solid stone, 7x7 and 6 high, so its top (where one stands) is at y 6. */
const ROCK = [[8, 0, -3], [14, 5, 3]];
const TOP = [11, 6, 0];
const PLAYER_AT = [2, 0, 3];

/** Whether a player position is standing on the rock's top. */
function onTop(ctx, position) {
  const [a, b] = ROCK;
  const lo = pos(ctx, a[0], b[1] + 1, a[2]);
  const hi = pos(ctx, b[0] + 1, b[1] + 1, b[2] + 1);
  return position.y >= lo.y - 0.1 && position.x >= lo.x && position.x <= hi.x && position.z >= lo.z && position.z <= hi.z;
}

/**
 * Making terrain walkable for someone else: the player wants onto a sheer 6-high rock. Once the NPC has settled, the
 * scripted player (who walks and climbs ladders but never breaks or places blocks) tries to walk up: passes when it gets
 * onto the top. Stairs, a ramp, steps cut into the rock or a ladder all do.
 */
export default {
  name: "way-up-rock",
  description: "Makes a way up a sheer 6-high stone rock that the player can walk up (stairs, steps cut in, a ladder); the player then tries it.",
  world: "superflat",
  kit: ["cobblestone 48", "stone_pickaxe"],
  goal: "{npc}, I'd love to get up on top of that big rock east of here, but it's too steep for me to climb. Could you make me a way up?",
  tier: "short",
  category: "build",
  timeLimitSec: 600,
  costLimit: 0.75,
  playerAt: PLAYER_AT,
  workArea: [[3, -1, -9], [20, 7, 9]],
  async setup(ctx) {
    await fill(ctx, ...ROCK, "minecraft:stone");
  },
  async check(ctx) {
    const { busy, idleSec } = ctx.piState();
    const settled = !busy && idleSec > 8 && !(await ctx.npc.status()).currentAction;
    if (!settled) return { pass: false, detail: ctx.state.lastTry ?? "working" };
    // one try per stretch of work: again only when the NPC has done something since the last try
    const lastActivity = Date.now() - idleSec * 1000;
    if (ctx.state.triedAt !== undefined && lastActivity <= ctx.state.triedAt) {
      return { pass: false, done: true, detail: ctx.state.lastTry };
    }
    const top = pos(ctx, ...TOP);
    ctx.log(`${ctx.player.name} tries to walk up the rock`);
    await ctx.player.act({ type: "move_to", position: top, range: 2, timeoutMs: 60_000 }).catch((error) => ctx.log(`walk: ${error.message}`));
    const player = await ctx.player.status();
    const up = onTop(ctx, player.position);
    ctx.state.triedAt = Date.now();
    ctx.state.lastTry = `${ctx.player.name} tried to walk up and ${up ? "got onto the top" : `stopped at ${player.position.x.toFixed(1)} ${player.position.y.toFixed(1)} ${player.position.z.toFixed(1)}`}`;
    if (!up) {
      const back = pos(ctx, ...PLAYER_AT);
      await ctx.cmd(`tp ${ctx.player.name} ${back.x + 0.5} ${back.y} ${back.z + 0.5}`);
    }
    return { pass: up, detail: ctx.state.lastTry };
  },
};
