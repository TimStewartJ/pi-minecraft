import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction } from "../protocol/types.js";
import { changeSettings, describePolicy, InventoryPolicyStore } from "./inventory-policy.js";

const dirs: string[] = [];
afterEach(() => {
  for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true });
});

function backend(accept = true) {
  const sent: MinecraftAction[] = [];
  const fake = {
    act: async (action: MinecraftAction) => {
      sent.push(action);
      return accept ? { ok: true, action: action.type, data: { rules: [] } } : { ok: false, action: action.type, message: "no item, #tag or @class matches flubber" };
    },
  } as unknown as MinecraftBackend;
  return { fake, sent };
}

describe("inventory rules", () => {
  it("puts new rules first, replaces a rule with the same match, removes and resets", () => {
    let settings = changeSettings({ rules: [] }, { set: [{ match: "dirt", carry: 64, discard: "if_full" }] });
    settings = changeSettings(settings, { set: [{ match: "granite", carry: 0, discard: "always" }] });
    expect(settings.rules.map((rule) => rule.match)).toEqual(["granite", "dirt"]);
    settings = changeSettings(settings, { set: [{ match: "Minecraft:Dirt", carry: "all" }] });
    expect(settings.rules).toEqual([
      { match: "Minecraft:Dirt", carry: "all", discard: "never" },
      { match: "granite", carry: 0, discard: "always" },
    ]);
    settings = changeSettings(settings, { remove: ["dirt"], tidyAt: 4.6, autoTidy: false });
    expect(settings).toEqual({ rules: [{ match: "granite", carry: 0, discard: "always" }], tidyAt: 5, autoTidy: false });
    expect(changeSettings(settings, { reset: true })).toEqual({ rules: [] });
    expect(() => changeSettings(settings, { set: [{ match: " " }] })).toThrow(/needs a match/);
  });

  it("saves only what the mod accepted, and reloads it", async () => {
    const dir = mkdtempSync(path.join(tmpdir(), "inv-"));
    dirs.push(dir);
    const file = path.join(dir, "Alex.inventory.json");
    const store = new InventoryPolicyStore(file);
    const ok = backend();
    await store.change(ok.fake, { set: [{ match: "cobblestone", carry: "all" }] });
    expect(ok.sent[0]).toEqual({ type: "inventory_policy", rules: [{ match: "cobblestone", carry: "all", discard: "never" }], tidyAt: 2, autoTidy: true });
    expect(JSON.parse(readFileSync(file, "utf8")).rules).toHaveLength(1);

    const refused = backend(false);
    const result = await store.change(refused.fake, { set: [{ match: "flubber" }] });
    expect(result.ok).toBe(false);
    expect(new InventoryPolicyStore(file).get().rules.map((rule) => rule.match)).toEqual(["cobblestone"]);
  });

  it("describes the policy for the agent", () => {
    const text = describePolicy({
      autoTidy: true,
      tidyAt: 2,
      inventory: { freeSlots: 3, slots: 36 },
      rules: [
        { match: "cobblestone", carry: "all", discard: "never" },
        { match: "leaf_litter", carry: 0, discard: "always", builtIn: true },
      ],
    });
    expect(text).toContain("3 of 36 slots free");
    expect(text).toContain("[yours] cobblestone: carry all, never thrown away");
    expect(text).toContain("leaf_litter: carry 0, rest always thrown away");
  });
});
