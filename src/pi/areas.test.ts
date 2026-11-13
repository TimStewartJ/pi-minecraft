import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction } from "../protocol/types.js";
import { AreaStore, changeAreas, describeAreas, toArea } from "./areas.js";

describe("areas", () => {
  it("takes corners in any order, or a center and radius", () => {
    expect(toArea({ name: "house", kind: "protect", from: { x: 10, y: 70, z: 5 }, to: { x: 4, y: 64.6, z: -2.2 } })).toEqual({
      name: "house",
      kind: "protect",
      from: { x: 4, y: 64, z: -3 },
      to: { x: 10, y: 70, z: 5 },
    });
    expect(toArea({ name: "quarry", kind: "mine", center: { x: 100, y: 60, z: 0 }, radius: 10, height: 20, note: "Steve said" })).toEqual({
      name: "quarry",
      kind: "mine",
      from: { x: 90, y: 40, z: -10 },
      to: { x: 110, y: 80, z: 10 },
      note: "Steve said",
    });
    expect(() => toArea({ name: "x", kind: "protect" })).toThrow(/corners/);
    expect(() => toArea({ name: "", kind: "protect", center: { x: 0, y: 0, z: 0 }, radius: 1 })).toThrow(/name/);
  });

  it("names places: a box, or a single spot", () => {
    expect(toArea({ name: "dig_site", kind: "place", from: { x: 0, y: 64, z: 0 }, to: { x: 9, y: 60, z: 5 }, note: "thimble: under the surface" })).toMatchObject({
      kind: "place",
      from: { x: 0, y: 60, z: 0 },
      to: { x: 9, y: 64, z: 5 },
    });
    expect(toArea({ name: "charcoal_chest", kind: "place", center: { x: -1155, y: 67, z: -142 } })).toMatchObject({
      from: { x: -1155, y: 67, z: -142 },
      to: { x: -1155, y: 67, z: -142 },
    });
    expect(() => toArea({ name: "spot", kind: "mine", center: { x: 0, y: 0, z: 0 } })).toThrow(/corners/);
    expect(describeAreas({ areas: [toArea({ name: "farm", kind: "place", center: { x: 1, y: 2, z: 3 } })] })).toContain("- farm (place, overworld): 1 2 3");
  });

  it("keeps each area in its dimension and sends the body only those where it is", async () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "areas-")), "Alex.areas.json");
    // saved before areas had a dimension: the overworld
    writeFileSync(file, JSON.stringify({ areas: [{ name: "home", kind: "protect", from: { x: 0, y: 60, z: 0 }, to: { x: 9, y: 70, z: 9 } }] }));
    const sent: MinecraftAction[] = [];
    let dimension = "minecraft:the_nether";
    const backend = {
      status: () => ({ connected: true, spawned: true, host: "h", port: 1, dimension }),
      act: async (action: MinecraftAction) => {
        sent.push(action);
        return { ok: true, action: action.type };
      },
    } as unknown as MinecraftBackend;
    const store = new AreaStore(file);
    expect(store.get().areas[0]?.dimension).toBe("minecraft:overworld");
    // the same name in another dimension is another area
    await store.change(backend, { set: [{ name: "home", kind: "place", center: { x: -150, y: 70, z: -11 } }] });
    expect(sent.at(-1)).toMatchObject({ type: "area_policy", areas: [{ name: "home", kind: "place", from: { x: -150, y: 70, z: -11 } }] });
    expect((sent.at(-1) as { areas: unknown[] }).areas).toHaveLength(1);
    expect(store.get().areas.map((area) => `${area.name}:${area.dimension}`)).toEqual(["home:minecraft:overworld", "home:minecraft:the_nether"]);
    expect(new AreaStore(file).get().areas).toHaveLength(2);
    const listing = describeAreas(store.get(), dimension);
    expect(listing).toContain("- home (protect, overworld): 0 60 0 to 9 70 9");
    expect(listing).toContain("- home (place, the_nether): -150 70 -11");
    expect(listing).toContain("You are in the_nether: only the areas there apply now.");
    dimension = "minecraft:overworld";
    await store.apply(backend);
    expect(sent.at(-1)).toMatchObject({ areas: [{ name: "home", kind: "protect" }] });
    expect(JSON.stringify(sent.at(-1))).not.toContain("dimension");
    // removing by name removes the one where the NPC is; named for another dimension, it lands there
    await store.change(backend, { remove: ["home"], set: [{ name: "pit", kind: "mine", dimension: "the_nether", center: { x: 0, y: 30, z: 0 }, radius: 3 }] });
    expect(store.get().areas.map((area) => `${area.name}:${area.dimension}`)).toEqual(["home:minecraft:the_nether", "pit:minecraft:the_nether"]);
    expect((sent.at(-1) as { areas: unknown[] }).areas).toEqual([]);
    await store.change(backend, { remove: ["home"] });
    expect(store.get().areas.map((area) => area.name)).toEqual(["pit"]);
  });

  it("replaces an area with the same name, removes by name, and keeps the mining rule", () => {
    let settings = changeAreas({ areas: [] }, { set: [{ name: "village", kind: "protect", center: { x: 0, y: 64, z: 0 }, radius: 40 }] });
    settings = changeAreas(settings, { set: [{ name: "Village", kind: "protect", center: { x: 5, y: 64, z: 0 }, radius: 50 }], onlyMineInMineAreas: true });
    expect(settings.areas).toHaveLength(1);
    expect(settings.areas[0]?.from.x).toBe(-45);
    expect(settings.onlyMineInMineAreas).toBe(true);
    settings = changeAreas(settings, { remove: ["VILLAGE"] });
    expect(settings).toEqual({ areas: [], onlyMineInMineAreas: true });
    expect(describeAreas(settings)).toContain("keeps to mine areas");
  });

  it("saves only what the mod accepted, and sends the whole list", async () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "areas-")), "Alex.areas.json");
    const sent: MinecraftAction[] = [];
    let accept = true;
    const backend = {
      act: async (action: MinecraftAction) => {
        sent.push(action);
        return accept ? { ok: true, action: action.type } : { ok: false, action: action.type, message: "no" };
      },
    } as unknown as MinecraftBackend;
    const store = new AreaStore(file);
    await store.change(backend, { set: [{ name: "farm", kind: "protect", from: { x: 0, y: 60, z: 0 }, to: { x: 8, y: 66, z: 8 } }] });
    expect(sent.at(-1)).toMatchObject({ type: "area_policy", areas: [{ name: "farm" }], onlyMineInMineAreas: false });
    expect(new AreaStore(file).get().areas.map((area) => area.name)).toEqual(["farm"]);
    accept = false;
    const refused = await store.change(backend, { set: [{ name: "pit", kind: "mine", center: { x: 0, y: 0, z: 0 }, radius: 3 }] });
    expect(refused.ok).toBe(false);
    expect(JSON.parse(readFileSync(file, "utf8")).areas).toHaveLength(1);
  });
});
