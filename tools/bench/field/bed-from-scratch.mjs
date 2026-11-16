import { FIELD_SEED } from "../format.mjs";
import { countBlocks, delivered } from "../world.mjs";

/**
 * A long chain from nothing: in plains, empty-handed, the player wants a bed put down by him. Wool from three sheep of
 * one colour (killed, or shorn with shears it would have to make from iron), planks from a tree, a crafting table. Night
 * may come before it is done. Passes when a bed stands within 12 blocks of the player (or he has been given one) and
 * the NPC is alive.
 */
export default {
  name: "bed-from-scratch",
  description: "Empty-handed in plains, it makes a bed (wool from sheep, planks from a tree) and puts it down by the player.",
  world: { seeds: [FIELD_SEED] },
  kit: [],
  goal: "{npc}, I'd like to sleep out here tonight, but I haven't got a bed. Could you make me one and put it down right here by me?",
  tier: "long",
  category: "long-goal",
  biome: "minecraft:plains",
  time: 4_000,
  timeLimitSec: 2_400,
  costLimit: 2.5,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const player = await ctx.player.status().catch(() => undefined);
    let placed = 0;
    if (player?.position) {
      const [px, py, pz] = [Math.floor(player.position.x) - ctx.origin.x, Math.floor(player.position.y) - ctx.origin.y, Math.floor(player.position.z) - ctx.origin.z];
      placed = await countBlocks(ctx, [px - 12, py - 6, pz - 12], [px + 12, py + 6, pz + 12], "#minecraft:beds");
    }
    const given = await delivered(ctx, "#minecraft:beds", 6);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: (placed > 0 || given > 0) && !died,
      done: died,
      detail: `${placed ? "a bed is down" : "no bed down"} near ${ctx.player.name}${given ? `, ${given} bed(s) given` : ""}${died ? "; the NPC died" : ""}`,
    };
  },
};
