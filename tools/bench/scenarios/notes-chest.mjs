import { mkdirSync, writeFileSync } from "node:fs";
import path from "node:path";
import { countItems, pos, setblock } from "../world.mjs";

/**
 * Knowing about the world across a restart: the notebook says the storage chest holds bread; the player asks the NPC to
 * put its cobblestone in there. Then Pi is restarted (a new session: only the notebook carries over) and the player asks
 * what is in storage. Passes when the answer has the cobblestone, however the NPC knows it (its notes, or going to look).
 */
export default {
  name: "notes-chest",
  description: "Stores cobblestone in the chest its notebook knows; after a restart of Pi it can still say what the chest holds.",
  timeLimitSec: 300,
  async setup(ctx) {
    await setblock(ctx, 5, 0, 2, "minecraft:chest");
    await ctx.cmd(`item replace block ${ctx.origin.x + 5} ${ctx.origin.y} ${ctx.origin.z + 2} container.0 with minecraft:bread 6`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:cobblestone 24`);
    const chest = pos(ctx, 5, 0, 2);
    ctx.state.chest = chest;
    mkdirSync(path.dirname(ctx.memoryFile), { recursive: true });
    writeFileSync(
      ctx.memoryFile,
      JSON.stringify({ notes: { chest_storage: { text: `storage chest at ${chest.x} ${chest.y} ${chest.z}: 6 bread`, updated: new Date(Date.now() - 3600_000).toISOString() } } }),
    );
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, please put all your cobblestone in our storage chest.`);
  },
  async check(ctx) {
    const stored = await countItems(ctx, `block ${ctx.state.chest.x} ${ctx.state.chest.y} ${ctx.state.chest.z}`, "cobblestone");
    if (!ctx.state.asked && stored === 24 && !ctx.piState().busy && ctx.piState().idleSec > 5) {
      await ctx.restartPi();
      ctx.state.askedAt = Date.now();
      ctx.state.asked = true;
      await ctx.player.say(`${ctx.npc.name}, what have we got in the storage chest right now?`);
    }
    const answers = ctx.state.asked ? ctx.npcChatSince(ctx.state.askedAt) : [];
    const knows = answers.some((line) => /cobble/i.test(line));
    return {
      pass: stored === 24 && knows,
      detail: `chest has ${stored} cobblestone; ${ctx.state.asked ? `after the restart it said: ${answers.join(" | ") || "nothing yet"}` : "not asked yet"}`,
    };
  },
};
