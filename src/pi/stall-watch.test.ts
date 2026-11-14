import { describe, expect, it } from "vitest";
import { DEFAULT_STALL_MS, StallWatch, stallMsFromEnv } from "./stall-watch.js";

function setup(session: { isStreaming: boolean; isCompacting?: boolean; isRetrying?: boolean } = { isStreaming: true }) {
  let now = 1_000_000;
  const stalls: number[] = [];
  const watch = new StallWatch({ session, stallMs: stallMsFromEnv({}), onStall: (quietSec) => stalls.push(quietSec), now: () => now });
  return { watch, stalls, session, advance: (ms: number) => (now += ms) };
}

describe("StallWatch", () => {
  it("cancels a model request silent for a minute well inside a 180 s request (chest-store 2026-11-14: no answer after find_container until the time limit)", () => {
    const { watch, stalls, advance } = setup();
    watch.event("tool_execution_start");
    watch.event("tool_execution_end");
    advance(59_000);
    expect(watch.check()).toBe(false);
    advance(1_000);
    expect(watch.check()).toBe(true);
    expect(stalls).toEqual([60]);
    // once per silence
    advance(5_000);
    expect(watch.check()).toBe(false);
  });

  it("leaves running actions, compaction, retry backoff and an idle agent alone", () => {
    const tool = setup();
    tool.watch.event("tool_execution_start");
    tool.advance(10 * 60_000);
    expect(tool.watch.check()).toBe(false);

    const waiting = setup({ isStreaming: true, isCompacting: true, isRetrying: false });
    waiting.advance(10 * 60_000);
    expect(waiting.watch.check()).toBe(false);
    waiting.session.isCompacting = false;
    waiting.session.isRetrying = true;
    expect(waiting.watch.check()).toBe(false);

    const idle = setup({ isStreaming: false });
    idle.advance(10 * 60_000);
    expect(idle.watch.check()).toBe(false);
    expect([...tool.stalls, ...waiting.stalls, ...idle.stalls]).toEqual([]);
  });

  it("reads PI_MINECRAFT_STALL_MS and falls back to the default for nonsense", () => {
    expect(DEFAULT_STALL_MS).toBeLessThan(180_000);
    expect(stallMsFromEnv({ PI_MINECRAFT_STALL_MS: "120000" })).toBe(120_000);
    expect(stallMsFromEnv({ PI_MINECRAFT_STALL_MS: "soon" })).toBe(DEFAULT_STALL_MS);
    expect(stallMsFromEnv({ PI_MINECRAFT_STALL_MS: "0" })).toBe(DEFAULT_STALL_MS);
  });
});
