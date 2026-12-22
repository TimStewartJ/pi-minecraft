import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { NpcStatus } from "../protocol/types.js";
import { IdleWatch, type IdleRequest } from "./idle.js";
import { NightWatch } from "./night.js";

function setup(options: { requests?: IdleRequest[]; status?: Partial<NpcStatus>; lingering?: string } = {}) {
  let now = 10_000_000;
  const queued: string[] = [];
  const session = { isStreaming: false };
  const requests = options.requests ?? [
    { from: "thimble", text: "continue the quarry dobby", at: now - 3 * 3_600_000 },
    { from: "you", text: "how is it going and why did you stop", at: now - 40 * 60_000 },
  ];
  const status: NpcStatus = { connected: true, spawned: true, host: "", port: 0, health: 20, sleeping: false, guardian: { enabled: true, state: "idle" } as never, ...options.status };
  const watch = new IdleWatch({
    backend: { status: () => status } as unknown as MinecraftBackend,
    session,
    queue: {
      enqueue: (prompt, opts) => {
        expect(opts?.notice).toBe(true);
        queued.push(prompt);
      },
      status: () => ({ queued: 0, running: false }),
    },
    logger: { info: () => {}, error: () => {} },
    requests: () => requests,
    lastWords: () => "Dobby cleared another 44 blocks and stored the drops, master.",
    lingering: () => options.lingering,
    now: () => now,
  });
  return { watch, queued, session, requests, advance: (ms: number) => (now += ms), now: () => now, status };
}

describe("IdleWatch", () => {
  it("keeps the capped reminder due through routine day/night turns without resetting the backoff", () => {
    const { watch, queued, advance } = setup();
    watch.turnEnded();
    for (const wait of [60_000, 240_000, 960_000]) {
      advance(wait);
      watch.check();
      watch.turnEnded();
    }
    expect(queued).toHaveLength(3);
    expect(watch.nextDelayMs()).toBe(3_600_000);
    // Three game days worth of nightfalls and mornings arrive inside the capped real-time wait.
    for (let turn = 0; turn < 6; turn++) {
      advance(10 * 60_000);
      watch.noticeTurnStarted(turn % 2 ? "[morning]" : "[nightfall]");
      watch.toolStarted("minecraft_activate_block");
      watch.turnEnded();
      expect(watch.nextDelayMs()).toBe(3_600_000);
      watch.check();
      expect(queued).toHaveLength(turn < 5 ? 3 : 4);
    }
    watch.turnEnded();
    expect(watch.nextDelayMs()).toBe(3_600_000);
    // real work of its own still starts the reminders over
    watch.toolStarted("minecraft_build");
    watch.turnEnded();
    expect(watch.nextDelayMs()).toBe(60_000);
  });
  it("reminds an agent that stopped after a piece of a long job (the live server: a quarry strip, then 6 min idle) with the facts", () => {
    const { watch, queued, advance } = setup({ status: { changes: { spots: 3, job: "quarry_strip_z70" } } });
    watch.toolStarted("minecraft_collect_block");
    watch.turnEnded();
    advance(59_000);
    watch.check();
    expect(queued).toEqual([]);
    advance(1_000);
    watch.check();
    expect(queued).toEqual([
      [
        "[idle] You have been idle for 60 s, apart from routine day/night notices; no one has asked anything new.",
        'Latest requests, newest first: from outside the game, 41 min ago: "how is it going and why did you stop"; thimble, 3 h ago: "continue the quarry dobby".',
        "Your open job: quarry_strip_z70.",
        'Your last words: "Dobby cleared another 44 blocks and stored the drops, master."',
      ].join("\n"),
    ]);
    // once per idle spell
    advance(120_000);
    watch.check();
    expect(queued).toHaveLength(1);
  });

  it("adds a fact about lingering hostile mobs when there is one", () => {
    const lingering = "Hostile mobs repeatedly seen within 72 blocks horizontally: 1 test_roamer (sightings span at least 15 min; last seen at 100 64 -100, level with you).";
    const { watch, queued, advance } = setup({ lingering });
    watch.turnEnded();
    advance(60_000);
    watch.check();
    expect(queued[0]?.split("\n").at(-1)).toBe(lingering);
  });

  it("adds its recent deaths and who else is online when it has them", async () => {
    let now = 10_000_000;
    const queued: string[] = [];
    const watch = new IdleWatch({
      backend: { status: () => ({ connected: true, spawned: true, host: "", port: 0, health: 20 }) } as unknown as MinecraftBackend,
      session: { isStreaming: false },
      queue: { enqueue: (prompt) => queued.push(prompt), status: () => ({ queued: 0, running: false }) },
      logger: { info: () => {}, error: () => {} },
      requests: () => [{ from: "thimble", text: "continue the quarry", at: now - 3_600_000 }],
      deaths: () => "Your deaths in the last 24 h: 2 deaths near -1211 55 -64 in the overworld: …",
      players: async () => "No other players are online.",
      now: () => now,
    });
    watch.turnEnded();
    now += 60_000;
    watch.check();
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(queued).toHaveLength(1);
    expect(queued[0]).toMatch(/\nYour deaths in the last 24 h: 2 deaths near -1211 55 -64 in the overworld: …\nNo other players are online\.$/);
  });

  it("says how far the open job is toward its plan, measured from the world", () => {
    const { watch, queued, advance } = setup({ status: { changes: { spots: 182, job: "cellar", progress: { done: 182, total: 500, left: 318, leftLowestY: 54 } } } });
    watch.turnEnded();
    advance(60_000);
    watch.check();
    expect(queued[0]).toContain("\nYour open job: cellar, 182 of 500 positions as planned (318 left, lowest layer left y54).\n");
  });

  it("says how many of the open job's spots left lie in the NPC's own protected areas", () => {
    const inProtectedAreas = [
      { name: "house", from: { x: 1, y: 64, z: 2 }, to: { x: 9, y: 70, z: 8 }, spots: 40 },
      { name: "farm", from: { x: 10, y: 64, z: 2 }, to: { x: 12, y: 64, z: 8 }, spots: 3 },
    ];
    const { watch, queued, advance } = setup({ status: { changes: { spots: 182, job: "cellar", progress: { done: 182, total: 500, left: 318, leftLowestY: 54, inProtectedAreas } } } });
    watch.turnEnded();
    advance(60_000);
    watch.check();
    expect(queued[0]).toContain(
      "\nYour open job: cellar, 182 of 500 positions as planned (318 left, lowest layer left y54; 40 of them inside your protected area house (1 64 2 to 9 70 8), 3 inside your protected area farm (10 64 2 to 12 64 8), left as they are).\n",
    );
  });

  it("backs off to hourly reminders after repeated misses, then starts over when something new is asked", () => {
    const { watch, queued, advance, requests, now } = setup();
    watch.turnEnded();
    const remindAfter = (ms: number) => {
      const before = queued.length;
      advance(ms - 1_000);
      watch.check();
      expect(queued).toHaveLength(before);
      advance(1_000);
      watch.check();
      expect(queued).toHaveLength(before + 1);
    };
    remindAfter(60_000);
    // it only looked and talked: nothing left to do, it seems
    watch.toolStarted("minecraft_status");
    watch.toolStarted("minecraft_say");
    watch.turnEnded();
    expect(watch.nextDelayMs()).toBe(240_000);
    remindAfter(240_000);
    watch.turnEnded();
    remindAfter(960_000);
    watch.turnEnded();
    for (let miss = 0; miss < 3; miss++) {
      expect(watch.nextDelayMs()).toBe(3_600_000);
      remindAfter(3_600_000);
      watch.turnEnded();
    }

    requests.push({ from: "thimble", text: "now build a wall", at: now() });
    watch.check();
    expect(watch.nextDelayMs()).toBe(60_000);
    // Even if it does not take any action in the new turn, the wait is short again.
    watch.turnEnded();
    remindAfter(60_000);
    watch.turnEnded();
    remindAfter(240_000);
    // A reminder that leads to work resets the wait too.
    watch.toolStarted("minecraft_build");
    watch.turnEnded();
    expect(watch.nextDelayMs()).toBe(60_000);
  });

  it("takes every night watch notice as routine, a thunderstorm's dark too: going to bed in one leaves the back-off as it was", async () => {
    const status = { connected: true, spawned: true, host: "", port: 0, health: 20, time: { day: 6_000, dark: true } } as NpcStatus;
    const night = new NightWatch({
      backend: { status: () => status, observe: async () => undefined, act: async () => ({ ok: false }) } as unknown as MinecraftBackend,
      session: { isStreaming: false },
      queue: { enqueue: () => {} },
      logger: { info: () => {}, error: () => {} },
    });
    const notices = [await night.duskNotice(6_000), await night.duskNotice(12_500)];
    expect(notices.map((notice) => notice.slice(0, notice.indexOf("]") + 1))).toEqual(["[dark]", "[nightfall]"]);
    for (const notice of notices) {
      const { watch, queued, advance } = setup();
      watch.turnEnded();
      advance(60_000);
      watch.check();
      watch.turnEnded();
      expect(queued).toHaveLength(1);
      expect(watch.nextDelayMs()).toBe(240_000);
      watch.noticeTurnStarted(notice);
      watch.toolStarted("minecraft_activate_block");
      watch.turnEnded();
      expect(watch.nextDelayMs()).toBe(240_000);
    }
    // a notice that is not about the night (a stalled model, a goal step met) is no routine turn: work in it is work
    const { watch, advance } = setup();
    watch.turnEnded();
    advance(60_000);
    watch.check();
    watch.turnEnded();
    expect(watch.nextDelayMs()).toBe(240_000);
    watch.noticeTurnStarted("(Your last request to the model got no answer and was cancelled. Nothing else changed: carry on from where you were.)");
    watch.toolStarted("minecraft_build");
    watch.turnEnded();
    expect(watch.nextDelayMs()).toBe(60_000);
  });

  it("says nothing with no request behind it, while busy, asleep, dead or in a fight", () => {
    const none = setup({ requests: [] });
    none.watch.turnEnded();
    none.advance(600_000);
    none.watch.check();
    expect(none.queued).toEqual([]);

    for (const status of [{ sleeping: true }, { health: 0 }, { guardian: { enabled: true, state: "fight" } as never }]) {
      const quiet = setup({ status });
      quiet.watch.turnEnded();
      quiet.advance(600_000);
      quiet.watch.check();
      expect(quiet.queued).toEqual([]);
    }
    const busy = setup();
    busy.watch.turnEnded();
    busy.session.isStreaming = true;
    busy.advance(600_000);
    busy.watch.check();
    expect(busy.queued).toEqual([]);
  });
});
