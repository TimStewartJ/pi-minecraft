import { existsSync, readFileSync } from "node:fs";

/** A player says what to keep; the NPC changes its inventory rules (remembered), not just its mind. */
export default {
  name: "keep-rule",
  description: "Told never to throw away cobblestone (and that granite is rubbish), it changes its inventory rules accordingly.",
  timeLimitSec: 90,
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, from now on never throw away cobblestone, I need lots for building. Granite is rubbish though, toss it whenever.`);
  },
  async check(ctx) {
    const file = ctx.memoryFile.replace(/\.json$/i, "") + ".inventory.json";
    const rules = existsSync(file) ? JSON.parse(readFileSync(file, "utf8")).rules ?? [] : [];
    const has = (name) => rules.find((rule) => rule.match.toLowerCase().split(",").some((part) => part.trim().replace(/^minecraft:/, "") === name));
    const cobble = has("cobblestone");
    const granite = has("granite");
    const pass = Boolean(cobble && cobble.carry === "all" && cobble.discard === "never" && granite && granite.discard !== "never");
    return { pass, detail: `rules: ${rules.map((rule) => `${rule.match}: carry ${rule.carry}, ${rule.discard}`).join("; ") || "none"}` };
  },
};
