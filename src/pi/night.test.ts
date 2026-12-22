import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction, NpcStatus } from "../protocol/types.js";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { NightWatch, type LastRequest } from "./night.js";
import { SleepRuleStore } from "./sleep-rule.js";

function setup(options: { streaming?: boolean; status?: Partial<NpcStatus>; sleepRule?: SleepRuleStore; requests?: LastRequest[]; goal?: string; lingering?: string } = {}) {
  let now = 1_000_000;
  const queued: string[] = [];
  const keys: (string | undefined)[] = [];
  const acts: MinecraftAction[] = [];
  const status: NpcStatus = {
    connected: true,
    spawned: true,
    host: "",
    port: 0,
    username: "Dobby",
    health: 20,
    position: { x: -1150.4, y: 67, z: -140.2 },
    light: { block: 0, sky: 15, now: 4 },
    time: { day: 12_600, dark: true },
    sleeping: false,
    ...options.status,
  };
  const backend = {
    status: () => status,
    observe: async () => ({
      status,
      inventory: [{ name: "minecraft:white_bed", type: 0, count: 1 }],
      players: [{ username: "Dobby" }, { username: "thimble", distance: 24.4, sleeping: true }, { username: "OtherPlayer" }],
      entities: [],
      nearbyBlocks: [],
    }),
    act: async (action: MinecraftAction) => {
      acts.push(action);
      return {
        ok: true,
        action: action.type,
        data: [
          { name: "minecraft:red_bed", position: { x: -1155, y: 67, z: -137 }, distance: 6.2 },
          { name: "minecraft:red_bed", position: { x: -1155, y: 67, z: -136 }, distance: 6.9 },
          { name: "minecraft:blue_bed", position: { x: -1130, y: 64, z: -150 }, distance: 22.1 },
        ],
      };
    },
  } as unknown as MinecraftBackend;
  const watch = new NightWatch({
    backend,
    session: { isStreaming: options.streaming ?? false },
    // the inbox: busy or idle, everything goes there (it hands it over after the current action, or as a new turn)
    queue: {
      enqueue: (prompt, opts) => {
        // whatever it says is a notice, not a request
        expect(opts?.notice).toBe(true);
        queued.push(prompt);
        keys.push(opts?.key);
      },
    },
    logger: { info: () => {}, error: () => {} },
    sleepRule: options.sleepRule,
    requests: () => options.requests ?? [],
    goal: () => options.goal,
    lingering: () => options.lingering,
    now: () => now,
  });
  return { watch, queued, keys, acts, advance: (ms: number) => (now += ms), status };
}

describe("NightWatch", () => {
  it("tells an idle NPC the facts at nightfall: beds near (one per bed), a bed carried, who is online and asleep", async () => {
    const { watch, queued, acts } = setup();
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(acts).toEqual([{ type: "find_block", block: "#beds", radius: 48, count: 8 }]);
    expect(queued).toHaveLength(1);
    const text = queued[0] ?? "";
    expect(text).toContain("[nightfall] It is getting dark (time 12600 of 24000; morning comes at 24000, about 10 minutes of real time from now at normal game speed unless the night is slept through).");
    expect(text).toContain("You are at -1151 67 -141, out under the sky, block light 0.");
    expect(text).toContain("Beds within 48 blocks: red bed at -1155 67 -137, 6 blocks away; blue bed at -1130 64 -150, 22 blocks away.");
    expect(text).toContain("You carry 1 white bed.");
    expect(text).toContain("Other players online: thimble (24 blocks away, asleep), OtherPlayer (out of sight).");
    expect(text).toContain("How many players must be asleep for the night to pass is a server setting not seen here yet");
    // facts only: no instruction to sleep
    expect(text).not.toMatch(/you should|go to bed|sleep now/i);
  });

  it("ends the nightfall facts with the goal being worked on, when there is one", async () => {
    const { watch, queued } = setup({ goal: "Your goal nether_trip: 1 of 3 steps done; next: 2. Build and light a portal; spent $0.80." });
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(queued[0]?.split("\n").at(-1)).toBe("Your goal nether_trip: 1 of 3 steps done; next: 2. Build and light a portal; spent $0.80.");
  });

  it("adds the lingering hostiles fact at dawn, on waking, at nightfall and in a storm", async () => {
    const lingering = "Hostile mobs repeatedly seen within 72 blocks horizontally: 1 test_roamer (sightings span at least 15 min; last seen at 100 64 -100, level with you).";
    const { watch, queued, advance } = setup({ lingering });
    await watch.handle({ type: "dawn", timestamp: 0, day: 0 });
    advance(20 * 60_000);
    await watch.handle({ type: "woke", timestamp: 0, dark: false, day: 0 });
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    advance(20 * 60_000);
    await watch.handle({ type: "dusk", timestamp: 0, day: 6_000 });
    expect(queued.slice(0, 2)).toEqual([
      `[morning] It is light again (time 0 of 24000).\n${lingering}`,
      `[morning] You got out of bed: it is light again (time 0 of 24000).\n${lingering}`,
    ]);
    expect(queued.slice(2).map((notice) => [notice.split(" ")[0], notice.split("\n").at(-1)])).toEqual([
      ["[nightfall]", lingering],
      ["[dark]", lingering],
    ]);
  });

  it("tells the morning when the sky gets light without a bed, once (not again right after getting up)", async () => {
    const { watch, queued, keys, status, advance } = setup({ status: { time: { day: 23_100, dark: false } } });
    await watch.handle({ type: "dawn", timestamp: 0, day: 23_100 });
    expect(queued).toEqual(["[morning] It is light again (time 23100 of 24000)."]);
    expect(keys).toEqual(["night:morning"]);
    advance(30_000);
    await watch.handle({ type: "dawn", timestamp: 0, day: 23_200 });
    expect(queued).toHaveLength(1);
    // the next day: out of bed first, then the dawn event: one morning
    advance(20 * 60_000);
    await watch.handle({ type: "woke", timestamp: 0, day: 0, dark: false });
    await watch.handle({ type: "dawn", timestamp: 0, day: 20 });
    expect(queued).toHaveLength(2);
    expect(queued[1]).toMatch(/^\[morning\] You got out of bed/);
    // the other order (the live server 2026-11-14, 49 nights: a skipped night turns the sky light before the body is up): one morning
    advance(20 * 60_000);
    await watch.handle({ type: "dawn", timestamp: 0, day: 0 });
    await watch.handle({ type: "woke", timestamp: 0, day: 1, dark: false });
    expect(queued).toHaveLength(3);
    expect(queued[2]).toMatch(/^\[morning\] It is light again/);
    status.sleeping = true;
  });

  it("says nothing of night and beds outside the overworld, and speaks again once back", async () => {
    // a dark sky as some body might report it in the Nether: there is no night there, and a bed blows up
    const { watch, queued, acts, status } = setup({ status: { dimension: "minecraft:the_nether" } });
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    await watch.handle({ type: "woke", timestamp: 0, day: 13_000, dark: true });
    await watch.handle({ type: "sleep_status", timestamp: 0, enough: false, asleep: 1, needed: 2, active: 3 });
    expect(queued).toEqual([]);
    expect(acts).toEqual([]);
    status.dimension = "minecraft:overworld";
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(queued).toHaveLength(1);
    expect(queued[0]).toContain("[nightfall]");
  });

  it("hands it to a busy NPC through the inbox, says a daytime darkness is a storm, and does not repeat itself", async () => {
    const { watch, queued, keys, advance } = setup({ streaming: true, status: { time: { day: 6_000, dark: true } } });
    await watch.handle({ type: "dusk", timestamp: 0, day: 6_000 });
    await watch.handle({ type: "dusk", timestamp: 0, day: 6_010 });
    expect(queued).toHaveLength(1);
    expect(queued[0]).toContain("[dark] A thunderstorm has made it dark");
    expect(keys[0]).toBe("night:dusk");
    advance(200_000);
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(queued).toHaveLength(2);
  });

  it("says nothing at nightfall when already asleep or dead, and reports getting up only when idle", async () => {
    const asleep = setup({ status: { sleeping: true } });
    await asleep.watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(asleep.queued).toEqual([]);
    const dead = setup({ status: { health: 0 } });
    await dead.watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(dead.queued).toEqual([]);

    const idle = setup();
    await idle.watch.handle({ type: "woke", timestamp: 0, day: 30, dark: false });
    expect(idle.queued).toEqual(["[morning] You got out of bed: it is light again (time 30 of 24000)."]);
    await idle.watch.handle({ type: "woke", timestamp: 0, day: 18_000, dark: true });
    expect(idle.queued[1]).toContain("[night] You are out of bed and it is still dark");

    // getting up in the dark while acting is its own doing
    const acting = setup({ streaming: true });
    await acting.watch.handle({ type: "woke", timestamp: 0, day: 18_000, dark: true });
    expect(acting.queued).toEqual([]);
  });

  it("never drops the morning: woken while still busy (the live server, 2026-11-12), it gets the latest requests (a question on the way does not hide the job) and its open job", async () => {
    const busy = setup({
      streaming: true,
      status: { changes: { spots: 3, job: "quarry" } },
      requests: [
        { from: "thimble", text: "continue the quarry dobby", at: 1_000_000 - 180_000 },
        { from: "you", text: "any andesite you can see?", at: 1_000_000 - 60_000 },
      ],
    });
    await busy.watch.handle({ type: "woke", timestamp: 0, day: 6, dark: false });
    expect(busy.queued).toEqual([
      '[morning] You got out of bed: it is light again (time 6 of 24000).\nLatest requests before that, newest first: from outside the game, 1 min ago: "any andesite you can see?"; thimble, 3 min ago: "continue the quarry dobby".\nYour open job: quarry.',
    ]);
    // one key for every morning: a newer morning replaces one not read yet
    expect(busy.keys).toEqual(["night:morning"]);
    // the sky still reads dark for a moment after a skipped night (the live server, 19:46: woke at time 0, dark): still the morning
    const race = setup({ streaming: true });
    await race.watch.handle({ type: "woke", timestamp: 0, day: 0, dark: true });
    expect(race.queued).toEqual(["[morning] You got out of bed: it is light again (time 0 of 24000)."]);
    // a job with a plan: how far it is, from the world
    const planned = setup({ streaming: true, status: { changes: { spots: 3, job: "cellar", progress: { done: 31, total: 75, left: 44, leftLowestY: 61 } } } });
    await planned.watch.handle({ type: "woke", timestamp: 0, day: 6, dark: false });
    expect(planned.queued[0]).toMatch(/\nYour open job: cellar, 31 of 75 positions as planned \(44 left, lowest layer left y61\)\.$/);
  });

  it("learns how many must sleep from what the server says, tells it at nightfall, and tells an NPC awake at night when others wait in bed", async () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "night-")), "Dobby.sleep.json");
    const awake = setup({ sleepRule: new SleepRuleStore(file) });
    // someone gets into bed: 1 of 2 needed with 3 online
    await awake.watch.handle({ type: "sleep_status", timestamp: 0, enough: false, asleep: 1, needed: 2, active: 3 });
    expect(awake.queued).toEqual(["[night] The game says 1 of the 2 players needed for the night to pass is asleep: 1 more has to sleep for the night to pass. You are awake."]);
    // said again (the same numbers): not repeated; someone getting up (0 asleep): not news
    await awake.watch.handle({ type: "sleep_status", timestamp: 0, enough: false, asleep: 1, needed: 2, active: 3 });
    await awake.watch.handle({ type: "sleep_status", timestamp: 0, enough: false, asleep: 0, needed: 2, active: 3 });
    expect(awake.queued).toHaveLength(1);
    await awake.watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(awake.queued[1]).toContain("With 3 players online, 2 have to be asleep for the night to pass (learned from what the game said: 3 players online, 2 needed asleep");

    // asleep itself, it hears nothing; and a later restart remembers what was learned
    const asleep = setup({ status: { sleeping: true }, sleepRule: new SleepRuleStore(file) });
    await asleep.watch.handle({ type: "sleep_status", timestamp: 0, enough: false, asleep: 1, needed: 2, active: 3 });
    expect(asleep.queued).toEqual([]);
  });

  it("from \"enough\" alone counts one more than were asleep before (the live server: the NPC alone with two online)", async () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "night-")), "Dobby.sleep.json");
    const store = new SleepRuleStore(file);
    const lone = setup({ status: { sleeping: true }, sleepRule: store });
    await lone.watch.handle({ type: "dusk", timestamp: 0, day: 12_542 });
    await lone.watch.handle({ type: "sleep_status", timestamp: 0, enough: true, active: 2 });
    expect(store.get()).toMatchObject({ above: -1, atMost: 50 });
  });
});
