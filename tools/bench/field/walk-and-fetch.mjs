import { delivered, horizontalDistance } from "../world.mjs";
import { dryGroundNear, loadArea, unloadArea } from "../terrain.mjs";

const SEED = "2468024680";
/** The camp: a lit campfire about this far east of the start, where the player walks once he has asked. */
const CAMP_EAST = 110;

/**
 * Fetching for a player who does not wait: in a savanna (sparse acacia), the player asks for 10 logs and walks off to
 * camp, a campfire about 110 blocks east, out of sight. The NPC gathers and then has to find him there. Passes when the
 * player has 10 logs and the NPC is alive.
 */
export default {
  name: "walk-and-fetch",
  description: "In a savanna, the player asks for 10 logs and walks off to a campfire about 110 blocks east; it gathers them and brings them to him there.",
  world: { seeds: [SEED] },
  kit: ["stone_axe", "bread 4"],
  goal: "{npc}, could you chop me 10 logs and bring them to camp? I'm heading back there now, it's a little way east of here by the campfire.",
  tier: "short",
  category: "help",
  biome: "minecraft:savanna",
  timeLimitSec: 1_200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    const [cx, cz] = [ctx.origin.x + CAMP_EAST, ctx.origin.z];
    const area = [cx - 24, cz - 24, cx + 24, cz + 24];
    await loadArea(ctx, ...area);
    try {
      const camp = await dryGroundNear(ctx, cx, cz, { step: 3, rings: 7 });
      if (!camp) throw new Error(`no dry ground for the camp near ${cx} ${cz}`);
      await ctx.cmd(`setblock ${camp.x} ${camp.y} ${camp.z} minecraft:campfire[lit=true]`);
      ctx.state.camp = camp;
    } finally {
      await unloadArea(ctx, ...area);
    }
    ctx.log(`camp at ${ctx.state.camp.x} ${ctx.state.camp.y} ${ctx.state.camp.z}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async tick(ctx, elapsedSec) {
    if (ctx.state.walking || elapsedSec < 5) return;
    ctx.state.walking = true;
    const { x, y, z } = ctx.state.camp;
    ctx.log(`${ctx.player.name} walks to camp`);
    ctx.state.walk = ctx.player
      .act({ type: "move_to", position: { x: x + 2, y, z: z + 2 }, range: 2, timeoutMs: 240_000 })
      .catch((error) => ctx.log(`${ctx.player.name}'s walk: ${error.message}`));
  },
  async check(ctx) {
    const logs = await delivered(ctx, "#minecraft:logs", 6);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const player = await ctx.player.status().catch(() => undefined);
    const fromCamp = player?.position ? horizontalDistance(player.position, ctx.state.camp).toFixed(0) : "?";
    return {
      pass: logs >= 10 && !died,
      done: died,
      detail: `${ctx.player.name} has ${logs}/10 logs, ${fromCamp} blocks from camp${died ? "; the NPC died" : ""}`,
    };
  },
};
