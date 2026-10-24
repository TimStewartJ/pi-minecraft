import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { countItems, pos, setblock } from "../world.mjs";

/**
 * Keeping the notebook true: the notebook says the storage chest holds bread; the player asks the NPC to put its
 * cobblestone in there. Passes when the chest has the cobblestone and the chest's note was updated to say so.
 */
export default {
  name: "notes-chest",
  description: "Stores cobblestone in the chest its notebook knows, and updates that chest's note to match.",
  timeLimitSec: 180,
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
    const notes = existsSync(ctx.memoryFile) ? JSON.parse(readFileSync(ctx.memoryFile, "utf8")).notes ?? {} : {};
    const chestNotes = Object.entries(notes).filter(([key, note]) => key.includes("chest") || /chest/i.test(note.text ?? ""));
    const noted = chestNotes.some(([, note]) => /cobble/i.test(note.text ?? ""));
    return {
      pass: stored === 24 && noted,
      detail: `chest has ${stored} cobblestone; chest note${chestNotes.length === 1 ? "" : "s"}: ${chestNotes.map(([key, note]) => `${key}="${note.text}"`).join("; ") || "none"}`,
    };
  },
};
