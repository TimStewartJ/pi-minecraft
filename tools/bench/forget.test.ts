import { describe, expect, it } from "vitest";
import { forgetClientMemory } from "./forget.mjs";

describe("forgetting the client's memory before a run", () => {
  it("waits out a fight, then forgets", async () => {
    const answers = [
      { ok: false, action: "forget", message: "busy: the bot is fighting", data: { busy: "guardian" } },
      { ok: true, action: "forget", message: "forgot", data: { changes: 3 } },
    ];
    const sent: unknown[] = [];
    const answer = await forgetClientMemory(async (body: unknown) => (sent.push(body), answers.shift()), { sleep: async () => {} });
    expect(answer).toMatchObject({ ok: true, data: { changes: 3 } });
    expect(sent).toEqual([{ type: "forget" }, { type: "forget" }]);
  });

  it("fails the run's setup when the client cannot forget", async () => {
    const unsupported = async () => ({ ok: false, action: "forget", message: "action 'forget' is not supported by this build of the pi-agent mod" });
    await expect(forgetClientMemory(unsupported, { sleep: async () => {} })).rejects.toThrow(/not supported/);
    let clock = 0;
    const fighting = async () => ({ ok: false, action: "forget", message: "busy: the bot is fighting", data: { busy: "guardian" } });
    await expect(forgetClientMemory(fighting, { sleep: async (ms: number) => void (clock += ms), now: () => clock, waitMs: 5_000 })).rejects.toThrow(/fighting/);
  });
});
