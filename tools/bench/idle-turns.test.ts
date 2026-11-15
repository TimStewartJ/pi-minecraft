import { describe, expect, it } from "vitest";
import { allowedTurns, idleTurns, turnSource } from "./idle-turns.mjs";
import scenario from "./scenarios/idle-hour.mjs";

type Event = { at: number; event: string; details?: Record<string, unknown> };

/** One turn as the runner logs it: sent, read, ended, then the session's running totals. */
function turn(at: number, read: { from?: string; text: string }, totals: { steps: number; cost: number }): Event[] {
  return [
    { at, event: "chat_prompt_sent", details: { streaming: false } },
    { at: at + 1, event: "prompt_read", details: { from: read.from ?? null, ...read } },
    { at: at + 5, event: "agent_end" },
    { at: at + 5, event: "session_stats", details: { assistantMessages: totals.steps, cost: totals.cost } },
  ];
}

const world = (at: number, type: string): Event => ({ at, event: "minecraft_event", details: { type } });

describe("idle turns", () => {
  it("names what started a turn", () => {
    expect(turnSource({ from: "Steve", text: "hi" })).toBe("chat");
    expect(turnSource({ from: "you", text: "how is it going" })).toBe("console");
    expect(turnSource({ text: "[idle] Your last turn ended 60 s ago" })).toBe("idle");
    expect(turnSource({ text: "[dark] A thunderstorm has made it dark" })).toBe("nightfall");
    expect(turnSource({ text: "[morning] It is light again" })).toBe("morning");
    expect(turnSource(undefined)).toBe("unknown");
  });

  it("counts the turns started in the window by source, with each turn's steps and cost, and whether it was in bed", () => {
    const events = [
      ...turn(0, { from: "Steve", text: "toss me a bread" }, { steps: 3, cost: 0.01 }),
      ...turn(100, { text: "[idle] Your last turn ended 60 s ago" }, { steps: 4, cost: 0.012 }),
      { at: 200, event: "night_notice", details: { kind: "dusk", busy: false } },
      ...turn(200, { text: "[nightfall] It is getting dark" }, { steps: 7, cost: 0.02 }),
      world(210, "slept"),
      ...turn(220, { text: "[night] The game says 1 of the 2 players" }, { steps: 8, cost: 0.022 }),
      world(300, "woke"),
      { at: 300, event: "night_notice", details: { kind: "morning", busy: false } },
      ...turn(300, { text: "[morning] You got out of bed" }, { steps: 9, cost: 0.025 }),
      { at: 400, event: "idle_notice", details: { idleSec: 240 } },
    ];
    const seen = idleTurns(events, { from: 50, to: 1_000 });
    expect(seen.total).toEqual({ turns: 4, steps: 6, cost: expect.closeTo(0.015, 6) });
    expect(Object.fromEntries(Object.entries(seen.bySource).map(([source, entry]) => [source, (entry as { turns: number }).turns]))).toEqual({ idle: 1, nightfall: 1, night: 1, morning: 1 });
    expect(seen.bySource.nightfall).toMatchObject({ steps: 3 });
    expect(seen.asleepTurns).toBe(1);
    expect(seen.notices).toEqual({ dusk: 1, morning: 1, idle: 1 });
    expect(seen.world).toMatchObject({ slept: 1, woke: 1 });
  });

  it("allows a nightfall and a morning turn per night, three reminders and a turn per thing said", () => {
    expect(allowedTurns({ nights: 5 })).toBe(13);
    expect(allowedTurns({ nights: 5, chats: 2 })).toBe(15);
  });
});

describe("idle-hour check", () => {
  async function check(events: Event[], idleMs: number) {
    const now = Date.now();
    const from = now - idleMs;
    const shifted = events.map((event) => ({ ...event, at: from + event.at }));
    const ctx = { state: { fromMs: from, fed: true, requestSeconds: 30 }, piEvents: () => shifted };
    return await scenario.check(ctx as never);
  }

  it("is not done before the hour is out, and passes at the hour within the turns allowed", async () => {
    const quiet = [world(1_000, "dusk"), ...turn(2_000, { text: "[nightfall] It is getting dark" }, { steps: 2, cost: 0.01 }), ...turn(600_000, { text: "[morning] You got out of bed" }, { steps: 3, cost: 0.02 })];
    expect(await check(quiet, 1_800_000)).toMatchObject({ pass: false, done: false });
    const done = await check(quiet, 3_600_000);
    expect(done).toMatchObject({ pass: true, done: true, metric: { turns: 2, turnsPerHour: 2, allowed: 5 } });
  });

  it("fails an hour with more turns than the nights and three reminders allow", async () => {
    const reminders = Array.from({ length: 6 }, (_, i) => turn(10_000 + i * 60_000, { text: "[idle] Your last turn ended 60 s ago" }, { steps: i + 1, cost: 0 })).flat();
    expect(await check(reminders, 3_600_000)).toMatchObject({ pass: false, done: true, metric: { turns: 6, allowed: 3, bySource: { idle: { turns: 6 } } } });
  });

  it("brings a thunderstorm two minutes after the first morning 15 idle minutes in, and ends it four minutes later", async () => {
    const from = Date.now() - 20 * 60_000;
    const commands: string[] = [];
    const events: Event[] = [world(from + 10 * 60_000, "woke")];
    const ctx = { state: { fromMs: from } as Record<string, unknown>, piEvents: () => events, cmd: async (command: string) => commands.push(command), log() {} };
    const tick = async () => await scenario.tick!(ctx as never, 0);
    await tick();
    expect(ctx.state.stormAtMs).toBeUndefined();
    events.push(world(Date.now() - 3 * 60_000, "woke"));
    await tick();
    await tick();
    expect(commands).toEqual(["weather thunder"]);
    (ctx.state as { stormFromMs: number }).stormFromMs -= 4 * 60_000;
    await tick();
    await tick();
    expect(commands).toEqual(["weather thunder", "weather clear"]);
  });

  it("ends the storm when the NPC gets out of bed, as sleeping through one does in a game", async () => {
    const from = Date.now() - 20 * 60_000;
    const commands: string[] = [];
    const events: Event[] = [];
    const ctx = { state: { fromMs: from, stormAtMs: from, stormFromMs: Date.now() - 30_000 } as Record<string, unknown>, piEvents: () => events, cmd: async (command: string) => commands.push(command), log() {} };
    await scenario.tick!(ctx as never, 0);
    expect(commands).toEqual([]);
    events.push(world(Date.now(), "woke"));
    await scenario.tick!(ctx as never, 0);
    expect(commands).toEqual(["weather clear"]);
  });
});
