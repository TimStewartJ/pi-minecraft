import { readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import {
  countQuestions,
  createIdleTracker,
  heldBody,
  idleEnding,
  MAX_REMINDER_SEC,
  parseRemindersOption,
  PASSIVE_TOOLS,
  REMINDER_BACKOFF,
  trackIdleEvent,
} from "./idle-end.mjs";

type Event = [at: number, event: string, details?: Record<string, unknown>];

const here = path.dirname(fileURLToPath(import.meta.url));
const s = (sec: number) => sec * 1000;

/** A tracker fed the events, and the ending at `now` with Pi idle since `lastActivity`. */
function ending(events: Event[], { now, lastActivity, reminders = 2, idleFailSec = 60 as number | null, busy = false, held = false }: { now: number; lastActivity: number; reminders?: number; idleFailSec?: number | null; busy?: boolean; held?: boolean }) {
  const tracker = createIdleTracker();
  for (const [at, event, details] of events) trackIdleEvent(tracker, at, event, details);
  return idleEnding({ now, lastActivity, busy, idleFailSec, reminders, tracker, held });
}

/** A reminder and the turn that answers it with these tools: idle_notice, the tools, agent_end. */
function remindedTurn(at: number, misses: number, tools: string[]): Event[] {
  return [
    [at, "idle_notice", { idleSec: 60, misses }],
    [at + 1_000, "chat_prompt_sent", { streaming: false }],
    ...tools.map((name, i): Event => [at + 2_000 + i, "tool_start", { name }]),
    [at + 5_000, "agent_end"],
  ];
}

describe("live idle ending", () => {
  const firstTurn: Event[] = [[0, "chat_prompt_sent"], [s(1), "tool_start", { name: "minecraft_say" }], [s(5), "agent_end"]];

  it("keeps running when Pi has been idle 60 s but no reminder has come yet", () => {
    expect(ending(firstTurn, { now: s(70), lastActivity: s(5) })).toBe(null);
  });

  it("ends after 2 reminders answered only with looking and talking", () => {
    const events = [...firstTurn, ...remindedTurn(s(65), 0, ["minecraft_status", "minecraft_say"]), ...remindedTurn(s(310), 1, ["minecraft_say"])];
    // the last reminder's turn ended at 315 s: not before 60 s idle after it
    expect(ending(events, { now: s(340), lastActivity: s(315) })).toBe(null);
    expect(ending(events, { now: s(380), lastActivity: s(315) })).toBe("stopped working: idle after 2 reminders");
    // never while Pi is busy, or while the body is asleep or fighting (no reminder comes then)
    expect(ending(events, { now: s(380), lastActivity: s(315), busy: true })).toBe(null);
    expect(ending(events, { now: s(380), lastActivity: s(315), held: true })).toBe(null);
  });

  it("gives the agent its turn to answer a reminder before ending", () => {
    // the 2nd reminder is logged before its turn starts: Pi is not busy for a moment, idle since 70 s
    const events = [...firstTurn, ...remindedTurn(s(65), 0, ["minecraft_say"]), [s(310), "idle_notice", { misses: 1 }] as Event];
    expect(ending(events, { now: s(312), lastActivity: s(70) })).toBe(null);
  });

  it("starts the count over when a reminder leads to real work", () => {
    const worked = [...firstTurn, ...remindedTurn(s(65), 0, ["minecraft_mine_block"]), ...remindedTurn(s(300), 0, ["minecraft_say"])];
    expect(ending(worked, { now: s(400), lastActivity: s(305) })).toBe(null);
    // a guardian action is work too
    const guarded = [...firstTurn, ...remindedTurn(s(65), 0, ["minecraft_say"]), [s(100), "guardian_started"] as Event, ...remindedTurn(s(300), 0, ["minecraft_say"])];
    expect(ending(guarded, { now: s(400), lastActivity: s(305) })).toBe(null);
  });

  it("keeps the old rule with reminders 0: ends after 60 s idle, before any reminder", () => {
    expect(ending(firstTurn, { now: s(64), lastActivity: s(5), reminders: 0 })).toBe(null);
    expect(ending(firstTurn, { now: s(66), lastActivity: s(5), reminders: 0 })).toBe("Pi ended its turn without finishing (idle 60 s)");
    expect(ending(firstTurn, { now: s(66), lastActivity: s(5), reminders: 0, busy: true })).toBe(null);
  });

  it("never ends this way when the scenario's idleFailSec is null, and waits for its own idle limit", () => {
    const events = [...firstTurn, ...remindedTurn(s(65), 0, ["minecraft_say"]), ...remindedTurn(s(310), 1, ["minecraft_say"])];
    expect(ending(events, { now: s(5_000), lastActivity: s(315), idleFailSec: null })).toBe(null);
    expect(ending(events, { now: s(600), lastActivity: s(315), idleFailSec: 600 })).toBe(null);
    expect(ending(events, { now: s(920), lastActivity: s(315), idleFailSec: 600 })).toBe("stopped working: idle after 2 reminders");
  });

  it("keeps waiting after three misses if more reminders are configured, with a one-hour wait plus grace", () => {
    const events = [
      ...firstTurn,
      ...remindedTurn(s(65), 0, ["minecraft_say"]),
      ...remindedTurn(s(310), 1, ["minecraft_say"]),
      // work in a turn the night watch began (going to bed at nightfall): IdleWatch does not start over, the bench's count does
      [s(399), "prompt_read", { from: null, text: "[nightfall] It is getting dark." }],
      [s(400), "tool_start", { name: "minecraft_sleep" }],
      [s(405), "agent_end"],
      ...remindedTurn(s(1_400), 2, ["minecraft_say"]),
    ];
    expect(ending(events, { now: s(5_064), lastActivity: s(1_405), reminders: 5 })).toBe(null);
    expect(ending(events, { now: s(5_065), lastActivity: s(1_405), reminders: 5 })).toBe("stopped working: idle 3660 s and no reminder came");
    // a new request makes IdleWatch start over
    const asked = [...events, [s(1_450), "prompt_read", { from: "Steve", text: "and now?" }] as Event];
    expect(ending(asked, { now: s(1_570), lastActivity: s(1_450), reminders: 5 })).toBe("stopped working: idle 120 s and no reminder came");
  });

  it("ends when a reminder was due long ago and none came (live play would leave it idle)", () => {
    expect(ending(firstTurn, { now: s(120), lastActivity: s(5) })).toBe(null);
    expect(ending(firstTurn, { now: s(126), lastActivity: s(5) })).toBe("stopped working: idle 121 s and no reminder came");
    // after a reminder with no work, the next one is 4x later
    const once = [...firstTurn, ...remindedTurn(s(65), 0, ["minecraft_say"])];
    expect(ending(once, { now: s(70 + 290), lastActivity: s(70) })).toBe(null);
    expect(ending(once, { now: s(70 + 301), lastActivity: s(70) })).toMatch(/no reminder came/);
  });

  it("parses --reminders", () => {
    expect(parseRemindersOption(undefined)).toBe(2);
    expect(parseRemindersOption("0")).toBe(0);
    expect(parseRemindersOption("3")).toBe(3);
    expect(() => parseRemindersOption("-1")).toThrow();
    expect(() => parseRemindersOption("two")).toThrow();
  });

  it("holds while the body is asleep, dead or the guardian is at work", () => {
    expect(heldBody(undefined)).toBe(false);
    expect(heldBody({ sleeping: false, health: 20, guardian: { state: "idle" } })).toBe(false);
    expect(heldBody({ sleeping: true, health: 20, guardian: { state: "idle" } })).toBe(true);
    expect(heldBody({ sleeping: false, health: 0, guardian: null })).toBe(true);
    expect(heldBody({ sleeping: false, health: 20, guardian: { state: "fight" } })).toBe(true);
  });

  it("matches the runner's IdleWatch (passive tools, backoff, delay cap)", () => {
    const source = readFileSync(path.join(here, "..", "..", "src", "pi", "idle.ts"), "utf8");
    const list = /const PASSIVE_TOOLS = new Set\(\s*\[([\s\S]*?)\]/.exec(source)?.[1] ?? "";
    const names = [...list.matchAll(/"(\w+)"/g)].map((match) => `minecraft_${match[1]}`);
    expect(names.length).toBeGreaterThan(5);
    expect([...PASSIVE_TOOLS].sort()).toEqual(names.sort());
    expect(Number(/const MAX_IDLE_DELAY_MS = ([\d_]+);/.exec(source)?.[1]?.replaceAll("_", "")) / 1000).toBe(MAX_REMINDER_SEC);
    expect(Number(/const BACKOFF = (\d+)/.exec(source)?.[1])).toBe(REMINDER_BACKOFF);
  });
});

describe("questions asked", () => {
  it("counts chat lines with a question mark ending a sentence", () => {
    expect(
      countQuestions([
        "Which chest should I use?",
        "Done! Want me to build a roof too? I have spare planks.",
        "Here you go (did you need more?)",
        "Fetching logs now.",
        "see https://example.com/?q=1",
        "Hmm?!",
      ]),
    ).toBe(4);
    expect(countQuestions(undefined)).toBe(0);
  });
});
