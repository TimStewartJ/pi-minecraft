import { describe, expect, it } from "vitest";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { ReflexStore } from "./reflexes.js";
import type { MinecraftBackend } from "../backend/types.js";

describe("ReflexStore", () => {
  it("sends the whole policy from the defaults, saves only what the mod accepted, and reloads it", async () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "reflexes-")), "npc.reflexes.json");
    const sent: unknown[] = [];
    let ok = true;
    const backend = { act: async (action: unknown) => (sent.push(action), { ok, action: "reflex_policy", message: ok ? "ok" : "no" }) } as unknown as MinecraftBackend;
    const store = new ReflexStore(file);
    expect(store.get()).toMatchObject({ fleeAtHealth: 6, fleeWhenShotAtHealth: 10, fleeFromPackOf: 4, escape: "either", torches: true, replant: true });
    await store.change(backend, { fleeFromPackOf: 6, fleeAtHealth: 99, replant: false });
    expect(sent.at(-1)).toEqual({ type: "reflex_policy", reset: true, fleeFromPackOf: 6, fleeAtHealth: 20, replant: false });
    ok = false;
    await store.change(backend, { escape: "run" });
    expect(new ReflexStore(file).get()).toMatchObject({ fleeAtHealth: 20, fleeWhenShotAtHealth: 10, fleeFromPackOf: 6, escape: "either", replant: false, torches: true });
  });
});
