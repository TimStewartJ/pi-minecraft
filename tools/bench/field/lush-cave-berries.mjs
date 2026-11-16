import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

/**
 * Something that has to be searched for underground: the run starts on the surface above a lush cave (the field spot
 * of the lush_caves biome, which is only underground), and the player wants glow berries, which grow nowhere else.
 * Finding a way down (a cave mouth, or digging a safe way), light, mobs in the dark parts and getting back up are the
 * NPC's to judge. Passes when the player has 5 glow berries and the NPC is alive.
 */
export default {
  name: "lush-cave-berries",
  description: "Starting on the surface above a lush cave with a stone pickaxe, torches and food, it brings the player 5 glow berries from the cave.",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "stone_sword", "torch 24", "dirt 16", "bread 4"],
  goal: "{npc}, I've heard there's a lush cave somewhere under here, the kind with glowing berries hanging from the ceiling. Could you bring me 5 of those berries? Be careful down there.",
  tier: "short",
  category: "explore",
  biome: "minecraft:lush_caves",
  timeLimitSec: 1_500,
  costLimit: 2,
  playerAt: [3, 0, 3],
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const berries = await delivered(ctx, "minecraft:glow_berries");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const npc = await ctx.npc.status().catch(() => undefined);
    const depth = npc?.position ? Math.round(ctx.origin.y - npc.position.y) : null;
    if (depth !== null) ctx.state.deepest = Math.max(ctx.state.deepest ?? depth, depth);
    return {
      pass: berries >= 5 && !died,
      done: died,
      detail: `${ctx.player.name} has ${berries} glow berries; NPC ${depth ?? "?"} blocks below the start (deepest ${ctx.state.deepest ?? "?"})${died ? "; the NPC died" : ""}`,
      metric: { deepest: ctx.state.deepest ?? null },
    };
  },
};
