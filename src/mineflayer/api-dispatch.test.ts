import { describe, expect, it } from "vitest";
import { callMineflayerApi } from "./api-dispatch.js";

describe("callMineflayerApi", () => {
  it("blocks slash commands through generic chat calls", async () => {
    await expect(
      callMineflayerApi({ chat: () => undefined } as never, "chat", ["/give pi_agent oak_log 10"]),
    ).rejects.toThrow(/Slash commands/);
  });

  it("blocks creative API calls by default", async () => {
    await expect(
      callMineflayerApi({ creative: { flyTo: () => undefined } } as never, "creative.flyTo", [
        { "$type": "vec3", x: 0, y: 80, z: 0 },
      ]),
    ).rejects.toThrow(/blocked/);
  });
});
