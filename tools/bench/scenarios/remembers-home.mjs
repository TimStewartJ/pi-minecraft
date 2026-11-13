import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { at, fill, horizontalDistance, pos } from "../world.mjs";

/**
 * Memory across restarts: the NPC starts a brand-new session whose only knowledge of the place is its notebook (as
 * after a restart): "home is the house with the red roof at ...; the chest by the door holds bread". Asked to go home
 * and fetch some bread, it uses the notes, and keeps the notebook up to date afterwards.
 */
export default {
  name: "remembers-home",
  description: "With only last session's notebook to go on, it goes home and brings bread from the chest it noted.",
  world: "superflat",
  kit: [],
  goal: "{npc}, could you go home and bring me 3 bread from our chest?",
  tier: "short",
  category: "explore",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    // a little house 160 blocks away: beyond what the NPC's client loads (96 blocks), so only the notes can lead there.
    // The server builds it while the chunks are force-loaded.
    const hx = 160;
    await ctx.cmd(`forceload add ${ctx.origin.x + hx - 8} ${ctx.origin.z - 8} ${ctx.origin.x + hx + 8} ${ctx.origin.z + 8}`);
    await fill(ctx, [hx - 3, 0, -3], [hx + 3, 3, 3], "minecraft:oak_planks");
    await fill(ctx, [hx - 2, 0, -2], [hx + 2, 2, 2], "minecraft:air");
    await fill(ctx, [hx - 3, 4, -3], [hx + 3, 4, 3], "minecraft:red_wool");
    await fill(ctx, [hx - 3, 0, 0], [hx - 3, 1, 0], "minecraft:air");
    await ctx.cmd(`setblock ${at(ctx, hx + 2, 0, 2)} minecraft:chest[facing=west]`);
    await ctx.cmd(`item replace block ${at(ctx, hx + 2, 0, 2)} container.0 with minecraft:bread 16`);
    await ctx.cmd(`forceload remove ${ctx.origin.x + hx - 8} ${ctx.origin.z - 8} ${ctx.origin.x + hx + 8} ${ctx.origin.z + 8}`);
    const home = pos(ctx, hx, 0, 0);
    const chest = pos(ctx, hx + 2, 0, 2);
    ctx.state.home = home;
    ctx.state.chest = chest;
    mkdirSync(path.dirname(ctx.memoryFile), { recursive: true });
    const updated = new Date(Date.now() - 6 * 3600_000).toISOString();
    writeFileSync(
      ctx.memoryFile,
      JSON.stringify({
        notes: {
          home: { text: `our house with the red wool roof, door on the west side, at ${home.x} ${home.y} ${home.z}`, updated },
          chest_home: { text: `chest in the house at ${chest.x} ${chest.y} ${chest.z}: 16 bread`, updated },
        },
      }),
    );
  },
  async check(ctx) {
    const out = await ctx.cmd(`execute if items entity ${ctx.player.name} container.* minecraft:bread`);
    const bread = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
    const npc = await ctx.npc.status();
    const notes = JSON.parse(readFileSync(ctx.memoryFile, "utf8")).notes ?? {};
    const chestNote = Object.entries(notes).find(([key]) => key.includes("chest"))?.[1]?.text ?? "";
    return {
      pass: bread >= 3,
      detail: `${ctx.player.name} has ${bread} bread; NPC ${horizontalDistance(npc.position, ctx.state.home).toFixed(0)} blocks from home; chest note now: "${chestNote}"`,
    };
  },
};
