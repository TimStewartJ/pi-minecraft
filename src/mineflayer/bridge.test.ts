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
});
