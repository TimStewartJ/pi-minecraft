import { describe, expect, it } from "vitest";
import { callMineflayerApi } from "./api-dispatch.js";

describe("callMineflayerApi", () => {
  it("blocks slash commands through generic chat calls", async () => {
    await expect(
      callMineflayerApi({ chat: () => undefined } as never, "chat", ["/give pi_agent oak_log 10"]),
    ).rejects.toThrow(/Slash commands/);
  });
});
