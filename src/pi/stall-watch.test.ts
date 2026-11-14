import { describe, expect, it } from "vitest";
import { BLANK_RUNAWAY_CHARS, BlankRunaway, DEFAULT_STALL_MS, StallWatch, stallMsFromEnv } from "./stall-watch.js";

function setup(session: { isStreaming: boolean; isCompacting?: boolean; isRetrying?: boolean } = { isStreaming: true }) {
  let now = 1_000_000;
  const stalls: number[] = [];
  const watch = new StallWatch({ session, stallMs: stallMsFromEnv({}), onStall: (quietSec) => stalls.push(quietSec), now: () => now });
  return { watch, stalls, session, advance: (ms: number) => (now += ms) };
}

describe("StallWatch", () => {
  it("cancels a model request silent for 90 s, well inside a 180 s request (chest-store 2026-11-14: no answer after find_container until the time limit)", () => {
    const { watch, stalls, advance } = setup();
    watch.event("tool_execution_start");
    watch.event("tool_execution_end");
    advance(89_000);
    expect(watch.check()).toBe(false);
    advance(1_000);
    expect(watch.check()).toBe(true);
    expect(stalls).toEqual([90]);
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

  it("says once why it held off when no tool has ended for 90 s yet events keep coming or a retry waits", () => {
    let now = 1_000_000;
    const held: unknown[] = [];
    const session = { isStreaming: true, isRetrying: false };
    const watch = new StallWatch({ session, stallMs: 90_000, onStall: () => held.push("stall"), onHeldOff: (info) => held.push(info), now: () => now });
    watch.event("tool_execution_end");
    for (let i = 0; i < 20; i++) {
      now += 5_000;
      watch.event("message_update");
      expect(watch.check()).toBe(false);
    }
    expect(held).toEqual([{ quietSec: 90, sinceEventSec: 0, lastEvent: "message_update", streaming: true, compacting: false, retrying: false, toolsRunning: 0 }]);
    session.isRetrying = true;
    now += 60_000;
    expect(watch.check()).toBe(false);
    expect(held).toHaveLength(1);
    watch.event("tool_execution_end");
    now += 95_000;
    expect(watch.check()).toBe(false);
    expect(held.at(-1)).toMatchObject({ quietSec: 95, retrying: true });
  });

  it("calls a tool call that runs on as blank space a runaway once, and leaves real arguments alone (chest-store x8, 2026-11-14)", () => {
    const runaway = new BlankRunaway();
    expect(runaway.feed('{"x":3005,"y":-60,"z":2,"item":"cobblestone","keep":["dirt"]')).toBe(false);
    let told = 0;
    for (let i = 0; i < 400; i++) if (runaway.feed("\t \t  \n")) told++;
    expect(told).toBe(1);
    expect(runaway.blankRun).toBeGreaterThanOrEqual(BLANK_RUNAWAY_CHARS);
    runaway.reset();
    for (let i = 0; i < 400; i++) expect(runaway.feed(' "a": 1, ')).toBe(false);
  });
});
