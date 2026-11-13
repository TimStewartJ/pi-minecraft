import { describe, expect, it } from "vitest";
import { describeCall, generic } from "./describe-call.js";

describe("describeCall", () => {
  it("names common calls in a few words", () => {
    expect(describeCall("minecraft_dig_block", { x: -1153, y: 65, z: -136, timeoutMs: 30000, pickup: true })).toEqual({
      label: "dig",
      detail: "-1153 65 -136",
      at: { x: -1153, y: 65, z: -136 },
    });
    expect(describeCall("minecraft_withdraw_item", { x: -1155, y: 67, z: -142, item: "iron_ingot", count: 4 })).toMatchObject({ label: "take", detail: "4 iron ingot from -1155 67 -142" });
    expect(describeCall("minecraft_wait", { ms: 20000, ticks: 0 })).toMatchObject({ label: "wait", detail: "20 s" });
    expect(describeCall("minecraft_craft_item", { item: "torch", count: 8, useCraftingTable: false })).toMatchObject({ label: "craft", detail: "8 torch" });
    expect(describeCall("minecraft_equip_item", { item: "shield", destination: "off-hand" })).toMatchObject({ label: "hold", detail: "shield in off-hand" });
    expect(describeCall("minecraft_activate_block", { x: 1, y: 2, z: 3, item: "iron_hoe", to: { x: 1, y: 2, z: 3 } })).toMatchObject({ label: "use", detail: "iron hoe on 1 2 3" });
    expect(describeCall("minecraft_activate_block", { x: 1, y: 2, z: 3, item: "", to: { x: 4, y: 2, z: 3 } })).toMatchObject({ detail: "1 2 3 → 4 2 3" });
    expect(describeCall("minecraft_collect_block", { block: "#logs", count: 12, area: "" })).toMatchObject({ label: "collect", detail: "12 logs" });
    expect(describeCall("minecraft_status", {})).toEqual({ label: "status", detail: "", at: undefined });
  });

  it("says what a build does: clearing a box, or the first box and how many more", () => {
    const clear = { boxes: [{ from: { x: -1154, y: 63, z: -136 }, to: { x: -1146, y: 65, z: -134 }, block: "air", fill: "solid" }], blocks: [], preview: false };
    expect(describeCall("minecraft_build", clear)).toMatchObject({ label: "build", detail: "clear -1154 63 -136 → -1146 65 -134" });
    const walls = { boxes: [{ from: { x: 0, y: 64, z: 0 }, to: { x: 4, y: 66, z: 4 }, block: "oak_planks" }], blocks: [{ x: 2, y: 64, z: 0, block: "air" }], preview: true };
    expect(describeCall("minecraft_build", walls)).toMatchObject({ label: "plan", detail: "oak planks 0 64 0 → 4 66 4 and 1 more" });
    const bed = { boxes: [], blocks: [{ x: -44, y: 70, z: 79, block: "red_bed[facing=east]" }] };
    expect(describeCall("minecraft_build", bed)).toMatchObject({ label: "build", detail: "red bed at -44 70 79" });
    expect(describeCall("minecraft_build", { job: true, limit: 32 })).toMatchObject({ label: "build", detail: "toward the job's plan (32 spots)" });
    const cellar = { boxes: [{ from: { x: 0, y: 60, z: 0 }, to: { x: 4, y: 64, z: 4 }, block: "air" }, { from: { x: 0, y: 64, z: 0 }, to: { x: 4, y: 64, z: 4 }, keep: true }] };
    expect(describeCall("minecraft_build", cellar)).toMatchObject({ detail: "clear 0 60 0 → 4 64 4 and 1 more" });
  });

  it("falls back to the arguments for tools it does not know", () => {
    expect(describeCall("minecraft_new_thing", { block: "minecraft:oak_log", count: 12, area: "", from: { x: 0, y: 0, z: 0 }, positions: [1, 2], dig: false })).toMatchObject({
      label: "new thing",
      detail: "block=oak_log count=12 positions=[2]",
    });
    expect(generic({ note: "x".repeat(200) }).length).toBeLessThanOrEqual(90);
    expect(generic(undefined)).toBe("");
  });
});
