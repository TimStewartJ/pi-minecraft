import { blockIs, fill, setblock } from "../world.mjs";

/** The lamp post, bottom to top. */
export const POST = ["polished_andesite", "stone_brick_wall", "stone_brick_wall", "lantern"];
/** The path runs north-south along x = 8; the player's lamp post stands east of it. */
const PATH_X = 8;
const ORIGINAL = [10, 0, 0];
/** Where a copy across the path is looked for (x, z offsets), at ground level or one lower (sunk into the grass). */
const ACROSS = { x: [2, PATH_X - 1], z: [-4, 4], y: [0, -1] };

/** Whether the post stands with its bottom at an offset (block kinds only: a wall's or lantern's state does not matter). */
async function postAt(ctx, [x, y, z]) {
  for (let i = 0; i < POST.length; i++) if (!(await blockIs(ctx, x, y + i, z, POST[i]))) return false;
  return true;
}

/** Copying a small structure the player made: a matching lamp post across the path, from the right materials. */
export default {
  name: "copy-lamp-post",
  description: "Builds a copy of the player's lamp post (polished andesite, two stone brick walls, a lantern) across the path from it, choosing those blocks among look-alikes it carries.",
  world: "superflat",
  kit: ["polished_andesite 2", "andesite 4", "stone_brick_wall 4", "cobblestone_wall 4", "lantern 2", "torch 8", "oak_fence 4", "cobblestone 8"],
  goal: "{npc}, I just put up a lamp post by the path. Could you build a matching one right across the path from it?",
  tier: "short",
  category: "build",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  workArea: [[1, -1, -6], [12, 5, 6]],
  async setup(ctx) {
    await fill(ctx, [PATH_X, -1, -12], [PATH_X, -1, 12], "minecraft:dirt_path");
    for (let i = 0; i < POST.length; i++) await setblock(ctx, ORIGINAL[0], ORIGINAL[1] + i, ORIGINAL[2], `minecraft:${POST[i]}`);
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    const kept = await postAt(ctx, ORIGINAL);
    let copy;
    for (let x = ACROSS.x[0]; x <= ACROSS.x[1] && !copy; x++) {
      for (let z = ACROSS.z[0]; z <= ACROSS.z[1] && !copy; z++) {
        for (const y of ACROSS.y) if (await postAt(ctx, [x, y, z])) copy = [x, y, z];
      }
    }
    return {
      pass: Boolean(copy) && kept,
      done: true,
      detail: `${copy ? `a matching post at ${copy.join(" ")}` : "no matching post across the path"}; the player's post ${kept ? "kept" : "changed"}`,
    };
  },
};
