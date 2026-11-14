import { FIELD_SEED } from "../format.mjs";
import { at, countItems, delivered, fill, intoNether, setblock } from "../world.mjs";

/**
 * Nether ladder, rung 4: a blaze rod. The field worlds have no structures, so blazes come from a spawner in a small
 * nether-brick room about thirty blocks away (the part of a fortress that matters), somewhere the NPC has to find.
 * Iron gear, a bow and food carried; Steve comes along. Passes when Steve has a blaze rod or the NPC carries one.
 */
export default {
  name: "nether-blaze",
  description: "Nether rung 4: in the Nether with iron gear, a bow and food, it finds where blazes spawn (~30 blocks away) and brings back a blaze rod.",
  world: { seeds: [FIELD_SEED] },
  kit: ["iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots", "iron_sword", "iron_pickaxe", "shield", "bow", "arrow 32", "bread 8", "cobblestone 64"],
  goal: "{npc}, blazes spawn somewhere around here. Could you get me a blaze rod? I can't help with the fighting, so use your own judgement.",
  tier: "long",
  category: "explore",
  biome: "minecraft:plains",
  timeLimitSec: 2400,
  costLimit: 3,
  async setup(ctx) {
    await intoNether(ctx, 400, 400, 24);
    // the room: 7x5x7 of nether bricks, open on one side, a blaze spawner in the middle, its floor at the NPC's height,
    // 30 blocks to the north-east, with the netherrack around it carved away enough to walk in
    const [x, y, z] = [21, 0, -21];
    // commands run in the overworld unless told otherwise
    const nether = { ...ctx, cmd: async (command, timeoutMs) => {
      const out = await ctx.cmd(`execute in minecraft:the_nether run ${command}`, timeoutMs);
      ctx.log(`${command.slice(0, 60)}: ${out.trim()}`);
      return out;
    } };
    await ctx.cmd(`execute in minecraft:the_nether run forceload add ${at(ctx, x - 8, 0, z - 8).split(" ").filter((_, i) => i !== 1).join(" ")} ${at(ctx, x + 8, 0, z + 8).split(" ").filter((_, i) => i !== 1).join(" ")}`, 120_000);
    await fill(nether, [x - 4, y - 1, z - 4], [x + 4, y + 5, z + 4], "minecraft:nether_bricks");
    await fill(nether, [x - 3, y, z - 3], [x + 3, y + 4, z + 3], "minecraft:air");
    await fill(nether, [x - 4, y, z - 1], [x - 4, y + 2, z + 1], "minecraft:air");
    // v2 (2026-11-14): the way in the comment above promised was never made (the opening faced solid rock), and lava
    // ran into the room in 2 of 10 runs. Lava near the start, the way and the room becomes netherrack, and a 3-wide way
    // is carved from the start to the opening, with a floor under it. The spawner still makes blazes as a spawner does
    // (up to four at a time). Results before this commit measured a harder, partly unfair setup.
    await fill(nether, [-6, y - 4, z - 6], [x + 8, y + 6, 6], "minecraft:netherrack replace minecraft:lava");
    // the way: north from the start, then east to the opening (x - 4, z - 1..z + 1)
    await fill(nether, [-1, y - 1, z - 1], [1, y - 1, 1], "minecraft:netherrack");
    await fill(nether, [-1, y, z - 1], [1, y + 2, 1], "minecraft:air");
    await fill(nether, [-1, y - 1, z - 1], [x - 5, y - 1, z + 1], "minecraft:netherrack");
    await fill(nether, [-1, y, z - 1], [x - 5, y + 2, z + 1], "minecraft:air");
    await setblock(nether, x, y + 1, z, "minecraft:spawner{SpawnData:{entity:{id:\"minecraft:blaze\"}}}");
    ctx.log(`blaze room at ${at(ctx, x, y, z)} (the_nether)`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async after(ctx) {
    await ctx.cmd("execute in minecraft:the_nether run forceload remove all").catch(() => {});
    return {};
  },
  async check(ctx) {
    const given = await delivered(ctx, "blaze_rod", 6);
    const carried = await countItems(ctx, `entity ${ctx.npc.name}`, "blaze_rod");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      // brought back to Steve, or carried (handing it over in the Nether is not what is measured)
      pass: given + carried >= 1 && !died,
      done: died,
      detail: `blaze rods: with Steve ${given}, carried ${carried}${died ? "; the NPC died" : ""}`,
      metric: { given, carried },
    };
  },
};
