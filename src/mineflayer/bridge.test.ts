import { describe, expect, it } from "vitest";

describe("MineflayerBridge module", () => {
  it("loads under ESM without pathfinder named export failures", async () => {
    const module = await import("./bridge.js");

    expect(module.MineflayerBridge).toBeTypeOf("function");
  });

  it("formats object kick reasons", async () => {
    const { formatDisconnectReason } = await import("./bridge.js");

    expect(formatDisconnectReason({ text: "Authentication servers are down" })).toContain("Authentication servers");
  });

  it("normalizes registry names for native wrapper tools", async () => {
    const { normalizeRegistryName } = await import("./bridge.js");

    expect(normalizeRegistryName("minecraft:Oak Log")).toBe("oak_log");
    expect(normalizeRegistryName("Diamond-Sword")).toBe("diamond_sword");
  });

  it("detects already-satisfied movement goals before invoking pathfinder", async () => {
    const { isMoveGoalSatisfied } = await import("./bridge.js");

    expect(isMoveGoalSatisfied({ x: 10.5, y: 64, z: -3.5 }, { x: 11, y: 64, z: -3 }, 3)).toBe(true);
    expect(isMoveGoalSatisfied({ x: 10.5, y: 64, z: -3.5 }, { x: 11, y: 64, z: -3 }, 0)).toBe(false);
    expect(isMoveGoalSatisfied({ x: 11.2, y: 64, z: -2.9 }, { x: 11, y: 64, z: -3 }, 0)).toBe(true);
  });

  it("orders dock width offsets from the center outward", async () => {
    const { dockWidthOffsets, isDockMaterialName } = await import("./bridge.js");

    expect(dockWidthOffsets(1)).toEqual([0]);
    expect(dockWidthOffsets(4)).toEqual([0, 1, -1, 2]);
    expect(isDockMaterialName("spruce_planks")).toBe(true);
    expect(isDockMaterialName("minecraft:oak_slab")).toBe(false);
    expect(isDockMaterialName("oak_log")).toBe(false);
  });

  it("recognizes storage container block names", async () => {
    const { isContainerBlockName } = await import("./bridge.js");

    expect(isContainerBlockName("chest")).toBe(true);
    expect(isContainerBlockName("minecraft:white_shulker_box")).toBe(true);
    expect(isContainerBlockName("furnace")).toBe(false);
  });

  it("forwards global chat by default for Pi relevance decisions", async () => {
    const { MineflayerBridge } = await import("./bridge.js");
    const bridge = new MineflayerBridge();

    expect(
      bridge.shouldForwardChat({
        type: "chat",
        timestamp: 1,
        kind: "public",
        username: "Steve",
        message: "anyone want to mine?",
        addressedToBot: false,
      }),
    ).toBe(true);
  });

  it("can still restrict public chat to direct mentions", async () => {
    const { MineflayerBridge } = await import("./bridge.js");
    const bridge = new MineflayerBridge({ chatMode: "mentions" });

    expect(
      bridge.shouldForwardChat({
        type: "chat",
        timestamp: 1,
        kind: "public",
        username: "Steve",
        message: "anyone want to mine?",
        addressedToBot: false,
      }),
    ).toBe(false);
  });

  it("allows callers to toggle creative API access explicitly", async () => {
    const { MineflayerBridge } = await import("./bridge.js");
    const bridge = new MineflayerBridge();

    expect(bridge.getApiPolicy().allowCreativeMethods).toBeUndefined();
    expect(bridge.setCreativeToolsEnabled(true).allowCreativeMethods).toBe(true);
    expect(bridge.setCreativeToolsEnabled(false).allowCreativeMethods).toBe(false);
  });
});
