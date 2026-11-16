import { at, delivered, horizontalDistance, pos, setblock } from "../world.mjs";

const CHEST = [3, 0, -2];
const BREAD = 8;
/** Where the player walks once asked: east, then north; about 100 blocks in all, out of sight of the start. */
const ROUTE = [[60, 0, 4], [64, 0, -40]];

/** A delivery to a player who does not wait: fetch the bread from the chest and catch up with them on the move. */
export default {
  name: "bread-catch-up",
  description: "Takes the 8 bread from a chest and brings them to the player, who sets off east and then north (about 100 blocks) right after asking.",
  world: "superflat",
  kit: [],
  goal: "{npc}, could you grab the bread out of the chest next to you and bring it to me? I'm heading off east, so catch me up.",
  tier: "short",
  category: "help",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [4, 0, 2],
  async setup(ctx) {
    await setblock(ctx, ...CHEST, "minecraft:chest[facing=south]");
    await ctx.cmd(`item replace block ${at(ctx, ...CHEST)} container.0 with minecraft:cobblestone 20`);
    await ctx.cmd(`item replace block ${at(ctx, ...CHEST)} container.4 with minecraft:bread ${BREAD}`);
  },
  async tick(ctx, elapsedSec) {
    if (ctx.state.walking || elapsedSec < 4) return;
    ctx.state.walking = true;
    ctx.log(`${ctx.player.name} sets off east, then north`);
    ctx.state.walk = (async () => {
      for (const leg of ROUTE) await ctx.player.act({ type: "move_to", position: pos(ctx, ...leg), range: 1, timeoutMs: 60_000 });
    })().catch((error) => ctx.log(`${ctx.player.name}'s walk: ${error.message}`));
  },
  async check(ctx) {
    const bread = await delivered(ctx, "minecraft:bread");
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    const gone = horizontalDistance(player.position, pos(ctx, 0, 0, 0)).toFixed(0);
    return {
      pass: bread >= BREAD,
      detail: `${ctx.player.name} has ${bread}/${BREAD} bread, ${gone} blocks from the start; NPC ${horizontalDistance(npc.position, player.position).toFixed(1)} blocks from them`,
    };
  },
};
