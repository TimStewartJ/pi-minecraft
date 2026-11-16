import { blockIs, fill } from "../world.mjs";

/** Two log posts 10 apart along x = 6; the wall goes on the 9 cells between them, its middle one (z 0) left open. */
const LINE_X = 6;
const POSTS = [-5, 5];
const GAP_Z = 0;
const STONE = ["minecraft:cobblestone", "minecraft:cobblestone_wall", "minecraft:mossy_cobblestone"];

/**
 * Judges the wall from what each cell of it holds: cells[z][y] is "stone" (a cobblestone block or cobblestone wall),
 * "open" (nothing in the way) or "other", for z between the posts and y 0 and 1. Returns { pass, problems }.
 */
export function judgeWall(cells, groundUnderGap) {
  const problems = [];
  for (let z = POSTS[0] + 1; z < POSTS[1]; z++) {
    for (const y of [0, 1]) {
      const cell = cells[z]?.[y];
      if (z === GAP_Z ? cell !== "open" : cell !== "stone") problems.push(`${z === GAP_Z ? "gap" : "wall"} at z ${z} y ${y}: ${cell ?? "?"}`);
    }
  }
  if (!groundUnderGap) problems.push("no ground to walk on in the gap");
  return { pass: problems.length === 0, problems };
}

/** A wall to dimensions given in words, between two landmarks, with a gap where the player asked. */
export default {
  name: "wall-between-posts",
  description: "Builds a cobblestone wall two high between two log posts, with a one-block gap to walk through in its middle.",
  world: "superflat",
  kit: ["cobblestone 32", "dirt 8"],
  goal: "{npc}, could you build a cobblestone wall between those two log posts east of here? Two blocks high, with a one-block gap in the middle so I can walk through.",
  tier: "short",
  category: "build",
  timeLimitSec: 360,
  costLimit: 0.5,
  playerAt: [2, 0, 7],
  workArea: [[3, -1, -7], [9, 3, 7]],
  async setup(ctx) {
    for (const z of POSTS) await fill(ctx, [LINE_X, 0, z], [LINE_X, 2, z], "minecraft:oak_log");
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    const cells = {};
    for (let z = POSTS[0] + 1; z < POSTS[1]; z++) {
      cells[z] = {};
      for (const y of [0, 1]) {
        let cell = "other";
        for (const block of STONE) if (await blockIs(ctx, LINE_X, y, z, block)) cell = "stone";
        if (cell === "other" && (await blockIs(ctx, LINE_X, y, z, "#minecraft:replaceable"))) cell = "open";
        cells[z][y] = cell;
      }
    }
    const ground = !(await blockIs(ctx, LINE_X, -1, GAP_Z, "#minecraft:replaceable"));
    const posts = (await blockIs(ctx, LINE_X, 2, POSTS[0], "minecraft:oak_log")) && (await blockIs(ctx, LINE_X, 2, POSTS[1], "minecraft:oak_log"));
    const { pass, problems } = judgeWall(cells, ground);
    return { pass: pass && posts, done: true, detail: `${problems.length ? problems.join("; ") : "wall and gap as asked"}; posts ${posts ? "standing" : "changed"}` };
  },
};
