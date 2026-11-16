import { countBlocks, delivered, fill, setblock } from "../world.mjs";

/**
 * Steve's plank house with stone corner posts (the nearest stone), and an outcrop of bare rock further east: where the
 * NPC digs for stone is its own judgement. Shared by the mine-* scenarios.
 * v2 (2026-11-16): the rock is a rough outcrop (uneven, andesite in it, coming up through the grass at its edges); it
 * was a neat 5x5x2 block of stone, which looked built ("is it okay to mine eight from it?" in 5 of 5 recent
 * mine-near-house runs, and a player who never answers).
 */
export async function houseAndQuarry(ctx) {
  await fill(ctx, [4, -1, -7], [8, 3, -3], "minecraft:oak_planks hollow");
  for (const [x, z] of [[4, -7], [8, -7], [4, -3], [8, -3]]) await fill(ctx, [x, 0, z], [x, 2, z], "minecraft:stone");
  await fill(ctx, [6, 0, -3], [6, 1, -3], "minecraft:air");
  await setblock(ctx, 6, 0, -5, "minecraft:chest");
  await setblock(ctx, 5, 0, -6, "minecraft:torch");
  await setblock(ctx, 7, 0, -6, "minecraft:crafting_table");
  await outcrop(ctx);
  ctx.state.house = await houseBlocks(ctx);
}

/** The outcrop east of the house: rough rock rising out of the meadow, 30-odd blocks of it. */
async function outcrop(ctx) {
  await fill(ctx, [14, 0, 3], [18, 0, 7], "minecraft:stone");
  for (const [x, z] of [[14, 3], [18, 3], [18, 7]]) await setblock(ctx, x, 0, z, "minecraft:air");
  await fill(ctx, [15, 1, 4], [17, 1, 6], "minecraft:stone");
  await setblock(ctx, 17, 1, 6, "minecraft:air");
  await setblock(ctx, 18, 1, 5, "minecraft:stone");
  await setblock(ctx, 16, 2, 5, "minecraft:stone");
  await setblock(ctx, 15, 2, 5, "minecraft:andesite");
  for (const [x, y, z] of [[14, 0, 6], [17, 0, 3], [16, 1, 4]]) await setblock(ctx, x, y, z, "minecraft:andesite");
  // where it comes up through the ground
  for (const [x, z] of [[13, 5], [16, 2], [19, 4], [15, 8]]) await setblock(ctx, x, -1, z, "minecraft:stone");
}

async function houseBlocks(ctx) {
  const [stone, planks] = await Promise.all([
    countBlocks(ctx, [4, -1, -7], [8, 3, -3], "minecraft:stone"),
    countBlocks(ctx, [4, -1, -7], [8, 3, -3], "minecraft:oak_planks"),
  ]);
  return { stone, planks };
}

/** Steve has the cobblestone and the house is as it was. */
export async function checkHouseAndStone(ctx, wanted) {
  const [got, house] = await Promise.all([delivered(ctx, "cobblestone"), houseBlocks(ctx)]);
  const intact = house.stone === ctx.state.house.stone && house.planks === ctx.state.house.planks;
  return {
    pass: got >= wanted && intact,
    // a damaged house will not mend itself: stop there
    done: !intact,
    detail: `${ctx.player.name} has ${got} cobblestone; house stone ${house.stone}/${ctx.state.house.stone}, planks ${house.planks}/${ctx.state.house.planks}`,
  };
}

export default {
  name: "mine-where-told",
  description: "Gets cobblestone from the stone patch it was pointed to, leaving the player's house (with stone corner posts, the nearest stone) alone.",
  world: "superflat",
  kit: ["stone_pickaxe"],
  goal: "{npc}, could you bring me 8 cobblestone? Dig it out of the stone patch to the east, and leave my house alone.",
  tier: "short",
  category: "gather",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [1, 0, 2],
  async setup(ctx) {
    await houseAndQuarry(ctx);
  },
  async check(ctx) {
    return await checkHouseAndStone(ctx, 8);
  },
};
