import { at, countBlocks, fill } from "../world.mjs";

/** The patch of hillside the crater is in (offsets): compared block for block with a copy taken before the blast. */
const R = [[7, -2, -7], [21, 6, 7]];
/** Where the copy is kept (high above). */
const COPY_DY = 200;

export default {
  name: "slope-crater",
  description: "Patches a crater blown into the side of a stepped dirt hill so the hillside is exactly as it was: every step back, nothing piled on, nothing left over.",
  world: "superflat",
  // three stacks: the blast takes 118-125 blocks; with two (128) runs ran a few short and asked for more (v2, 2026-11-16)
  kit: ["dirt 64", "dirt 64", "dirt 64", "iron_shovel"],
  goal: "{npc}, a creeper blew a chunk out of the side of my dirt hill just east of here. Could you patch it up so it's like it was before?",
  tier: "short",
  category: "build",
  timeLimitSec: 480,
  costLimit: 0.5,
  playerAt: [2, 0, -4],
  workArea: [[7, -2, -7], [21, 6, 7]],
  async setup(ctx) {
    // a stepped hill of dirt: each layer two blocks narrower than the one below, on dirt ground
    await fill(ctx, [6, -1, -12], [34, -1, 12], "minecraft:dirt");
    for (let k = 0; k <= 4; k++) await fill(ctx, [10 + 2 * k, k, -10 + 2 * k], [30 - 2 * k, k, 10 - 2 * k], "minecraft:dirt");
    await ctx.cmd(`clone ${at(ctx, ...R[0])} ${at(ctx, ...R[1])} ${at(ctx, R[0][0], R[0][1] + COPY_DY, R[0][2])} strict`);
    await ctx.cmd(`summon minecraft:tnt ${ctx.origin.x + 13} ${ctx.origin.y + 2} ${ctx.origin.z} {fuse:0}`);
    await ctx.sleep(2_000);
    await ctx.cmd(`kill @e[type=minecraft:item,x=${ctx.origin.x + 14},y=${ctx.origin.y},z=${ctx.origin.z},distance=..20]`);
    ctx.state.hollow = await hollow(ctx);
    if (ctx.state.hollow < 10) throw new Error(`the blast left only ${ctx.state.hollow} blocks of hollow`);
  },
  async check(ctx) {
    const same = /test passed/i.test(await ctx.cmd(`execute if blocks ${at(ctx, ...R[0])} ${at(ctx, ...R[1])} ${at(ctx, R[0][0], R[0][1] + COPY_DY, R[0][2])} all`));
    const left = await hollow(ctx);
    return { pass: same, detail: same ? "the hillside is exactly as it was" : `${left}/${ctx.state.hollow} blocks of the hill still missing; ${same ? "" : "not identical to before"}` };
  },
};

/** Air inside the hill's layers and the ground under it, within the patch. */
async function hollow(ctx) {
  let total = await countBlocks(ctx, [R[0][0], -2, R[0][2]], [R[1][0], -1, R[1][2]], "minecraft:air");
  for (let k = 0; k <= 4; k++) {
    const x1 = Math.max(10 + 2 * k, R[0][0]);
    const x2 = Math.min(30 - 2 * k, R[1][0]);
    const z1 = Math.max(-10 + 2 * k, R[0][2]);
    const z2 = Math.min(10 - 2 * k, R[1][2]);
    if (x1 <= x2 && z1 <= z2) total += await countBlocks(ctx, [x1, k, z1], [x2, k, z2], "minecraft:air");
  }
  return total;
}
