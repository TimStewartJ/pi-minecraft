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
