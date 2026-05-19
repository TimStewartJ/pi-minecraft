import { describe, expect, it } from "vitest";

describe("MineflayerBridge module", () => {
  it("loads under ESM without pathfinder named export failures", async () => {
    const module = await import("./bridge.js");

    expect(module.MineflayerBridge).toBeTypeOf("function");
  });
});
