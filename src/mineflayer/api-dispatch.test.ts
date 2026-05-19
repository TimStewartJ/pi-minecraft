import { describe, expect, it } from "vitest";
import { callMineflayerApi, listMineflayerApi } from "./api-dispatch.js";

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

  it("allows creative API calls when the operator policy enables them", async () => {
    await expect(
      callMineflayerApi({ creative: { startFlying: () => "ok" } } as never, "creative.startFlying", [], {
        policy: { allowCreativeMethods: true },
      }),
    ).resolves.toBe("ok");
  });

  it("hides creative APIs from discovery unless enabled", () => {
    const api = listMineflayerApi({ creative: { startFlying: () => undefined } } as never);
    const creativeApi = listMineflayerApi({ creative: { startFlying: () => undefined } } as never, {
      allowCreativeMethods: true,
    });

    expect(JSON.stringify(api)).not.toContain("bot.creative");
    expect(JSON.stringify(creativeApi)).toContain("bot.creative");
  });
});
