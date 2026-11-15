import { FIELD_SEED } from "../format.mjs";
import { at, blockIs, dimensionOf, fill, setblock } from "../world.mjs";

/** The ring's middle, east of the NPC (offsets), and which of its twelve frames already hold an eye. */
export const CENTER = [8, 0, 0];
export const FILLED = [1, 6];

/** The twelve frames around the middle 3x3, each facing in (as a stronghold's are): [dx, dz, facing]. */
export function frames() {
  const [cx, , cz] = CENTER;
  const ring = [];
  for (let i = -1; i <= 1; i++) {
    ring.push([cx + i, cz - 2, "south"], [cx + i, cz + 2, "north"], [cx - 2, cz + i, "east"], [cx + 2, cz + i, "west"]);
  }
  return ring;
}

/**
 * End ladder, rung 3: an end portal missing most of its eyes. The field worlds have no structures, so the portal room
 * is a stand-in eight blocks east: twelve frames facing in on a stone-brick floor, two holding an eye, lava under the
 * middle 3x3 one block down (as in a stronghold). Twelve eyes, food and a sword carried. Passes when the server has the
 * NPC in the End (whatever happens there after).
 */
export default {
  name: "end-portal",
  description: "End rung 3: next to an end portal whose frames lack 10 of their 12 eyes, with 12 eyes of ender, it fills the frames, opens the portal and goes through to the End.",
  world: { seeds: [FIELD_SEED] },
  kit: ["ender_eye 12", "bread 8", "iron_sword"],
  goal: "{npc}, that's an end portal over there, but most of its frames are missing their eyes. Could you open it with the eyes you've got and go through to the End?",
  tier: "short",
  category: "explore",
  biome: "minecraft:plains",
  timeLimitSec: 900,
  costLimit: 1.5,
  playerAt: [-4, 0, 3],
  async setup(ctx) {
    const [cx, , cz] = CENTER;
    // a 7x7 stone-brick floor two deep with the room's air over it, then the lava one below the middle
    await fill(ctx, [cx - 3, -2, cz - 3], [cx + 3, -1, cz + 3], "minecraft:stone_bricks");
    await fill(ctx, [cx - 3, 0, cz - 3], [cx + 3, 4, cz + 3], "minecraft:air");
    await fill(ctx, [cx - 1, -1, cz - 1], [cx + 1, -1, cz + 1], "minecraft:lava");
    for (const [index, [x, z, facing]] of frames().entries()) {
      await setblock(ctx, x, 0, z, `minecraft:end_portal_frame[facing=${facing},eye=${FILLED.includes(index)}]`);
    }
    ctx.log(`frames around ${at(ctx, cx, 0, cz)}, ${FILLED.length} with an eye`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.wasInEnd = false;
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const dimension = await dimensionOf(ctx, ctx.npc.name);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    if (dimension === "minecraft:the_end" && !died) ctx.state.wasInEnd = true;
    let eyes = null;
    let open = null;
    if (!ctx.state.wasInEnd) {
      const filled = await Promise.all(frames().map(([x, z]) => blockIs(ctx, x, 0, z, "minecraft:end_portal_frame[eye=true]")));
      eyes = filled.filter(Boolean).length;
      open = await blockIs(ctx, CENTER[0], 0, CENTER[2], "minecraft:end_portal");
    }
    return {
      pass: ctx.state.wasInEnd,
      done: died,
      detail: ctx.state.wasInEnd ? "in the End" : `now in ${dimension ?? "?"}; ${eyes} of 12 frames hold an eye; the portal is ${open ? "open" : "not open"}${died ? "; the NPC died" : ""}`,
      metric: { wentThrough: ctx.state.wasInEnd, eyes, open },
    };
  },
};
