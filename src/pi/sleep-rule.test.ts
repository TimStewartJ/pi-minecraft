import { mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { describeSleepRule, learnSleepRule, SleepRuleStore, sleepersNeeded } from "./sleep-rule.js";

const now = new Date("2026-11-12T16:34:51Z");

describe("sleep rule", () => {
  it("from one player alone being enough with two online: one is enough with two, and with three it is one or two", () => {
    // the live server, 2026-11-12: Dobby lay down, thimble stayed up, and the game said the night would pass
    const rule = learnSleepRule(undefined, { enough: true, active: 2 }, now, 1)!;
    expect(sleepersNeeded(rule, 2)).toEqual({ min: 1, max: 1 });
    expect(sleepersNeeded(rule, 3)).toEqual({ min: 1, max: 2 });
    expect(describeSleepRule(rule, 2)).toBe(
      "With 2 players online, 1 has to be asleep for the night to pass (learned from what the game said: 2 players online, 1 asleep was enough (2026-11-12)).",
    );
  });

  it("pins the percentage down from what it says with different numbers online", () => {
    // the default 100 percent: everyone
    let rule = learnSleepRule(undefined, { enough: false, asleep: 1, needed: 3, active: 3 }, now)!;
    expect(sleepersNeeded(rule, 3)).toEqual({ min: 3, max: 3 });
    expect(sleepersNeeded(rule, 5)).toEqual({ min: 4, max: 5 });
    rule = learnSleepRule(rule, { enough: false, asleep: 2, needed: 5, active: 5 }, now)!;
    // 3 of 3 and 5 of 5: above 80 percent, so with 7 online 6 (81 percent) or all 7
    expect(sleepersNeeded(rule, 7)).toEqual({ min: 6, max: 7 });
    // 50 percent, as many servers set it
    const half = learnSleepRule(undefined, { enough: false, asleep: 0, needed: 2, active: 4 }, now)!;
    expect(sleepersNeeded(half, 4)).toEqual({ min: 2, max: 2 });
    expect(sleepersNeeded(half, 2)).toEqual({ min: 1, max: 1 });
  });

  it("starts again when the server contradicts what was known (its setting changed), and knows a server where sleep never passes the night", () => {
    let rule = learnSleepRule(undefined, { enough: false, asleep: 1, needed: 2, active: 2 }, now)!;
    rule = learnSleepRule(rule, { enough: true, active: 2 }, now, 1)!;
    expect(sleepersNeeded(rule, 2)).toEqual({ min: 1, max: 1 });
    rule = learnSleepRule(rule, { enough: false, never: true }, now)!;
    expect(sleepersNeeded(rule, 2)).toBe("never");
    expect(describeSleepRule(rule, 2)).toMatch(/^On this server sleeping never passes the night/);
    expect(describeSleepRule(undefined, 2)).toMatch(/not seen here yet; the game says it when someone gets into a bed/);
    // nothing to learn: "enough" without a count, or without knowing who is online
    expect(learnSleepRule(undefined, { enough: true }, now, 1)).toBeUndefined();
  });

  it("keeps what it learned across restarts", () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "sleep-rule-")), "Dobby.sleep.json");
    const store = new SleepRuleStore(file);
    expect(store.learn({ enough: true, active: 2 }, 1, now)).toBe(true);
    expect(store.learn({ enough: true, active: 2 }, 1, now)).toBe(false);
    expect(JSON.parse(readFileSync(file, "utf8"))).toMatchObject({ above: -1, atMost: 50 });
    expect(sleepersNeeded(new SleepRuleStore(file).get()!, 2)).toEqual({ min: 1, max: 1 });
    store.learn({ enough: false, never: true }, undefined, now);
    expect(new SleepRuleStore(file).get()?.never).toBe(true);
  });
});
