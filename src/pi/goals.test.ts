import { mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { evaluate, GoalStore, limitNotice, StepWatch } from "./goals.js";

const file = () => path.join(mkdtempSync(path.join(tmpdir(), "goals-")), "Alex.goals.json");
const at = new Date("2026-11-13T07:00:00Z");

describe("goal checks", () => {
  it("measures items carried (a comma list counted together), the dimension, a place and a job's plan; without a check it is the agent's word", () => {
    const facts = {
      inventory: [
        { name: "minecraft:iron_ingot", count: 2 },
        { name: "minecraft:raw_iron", count: 1 },
      ],
      dimension: "minecraft:overworld",
      position: { x: 10, y: 64, z: 10 },
      jobs: [{ name: "cellar", done: 40, total: 75 }],
    };
    expect(evaluate({ have: "iron_ingot", count: 3 }, facts)).toEqual({ met: false, now: "carrying 2 of 3 iron_ingot" });
    expect(evaluate({ have: "iron_ingot,raw_iron", count: 3 }, facts).met).toBe(true);
    expect(evaluate({ dimension: "the_nether" }, facts)).toEqual({ met: false, now: "in overworld" });
    expect(evaluate({ near: { x: 12, y: 64, z: 10 }, radius: 4 }, facts).met).toBe(true);
    expect(evaluate({ job: "cellar" }, facts)).toEqual({ met: false, now: "job cellar: 40 of 75 as planned" });
    expect(evaluate(undefined, facts)).toEqual({ met: undefined, now: "your own word" });
    // facts missing: not known, so neither met nor refused
    expect(evaluate({ have: "stick" }, {}).met).toBeUndefined();
  });
});

describe("GoalStore", () => {
  it("keeps a goal and its steps across restarts, refuses a step its check says is not done, and keeps done steps when rewritten", () => {
    const store = file();
    const goals = new GoalStore(store, () => at);
    goals.set({
      name: "Iron Kit",
      text: "make yourself iron tools",
      from: "Steve",
      steps: [{ text: "get iron", check: { have: "raw_iron,iron_ingot", count: 3 } }, { text: "smelt it" }, { text: "craft the pickaxe", check: { have: "iron_pickaxe" } }],
    });
    expect(() => goals.mark("iron_kit", 1, "done", { inventory: [{ name: "raw_iron", count: 1 }] })).toThrow("step 1 is not done by its check: carrying 1 of 3 raw_iron/iron_ingot");
    goals.mark("iron_kit", 1, "done", { inventory: [{ name: "raw_iron", count: 3 }] });
    goals.mark("iron_kit", 2, "done", {});

    const again = new GoalStore(store, () => at);
    expect(again.focused()?.name).toBe("iron_kit");
    // rewritten with a new step in the middle: the steps already done stay done
    again.set({ name: "iron_kit", steps: [{ text: "get iron" }, { text: "find coal" }, { text: "smelt it" }, { text: "craft the pickaxe" }] });
    expect(again.get("iron_kit")?.steps.map((step) => step.status)).toEqual(["done", "open", "done", "open"]);
    expect(again.summary({})).toBe("Your goal iron_kit: 2 of 4 steps done; next: 2. find coal; spent $0.00.");
    expect(JSON.parse(readFileSync(store, "utf8")).goals).toHaveLength(1);
  });

  it("names open steps whose checks the world meets already when they are written (they measure nothing the step changes)", () => {
    const goals = new GoalStore(undefined, () => at);
    const facts = { dimension: "minecraft:overworld", position: { x: 100, y: 64, z: 100 }, inventory: [{ name: "minecraft:crafting_table", count: 1 }] };
    const goal = goals.set({
      name: "trip",
      text: "go somewhere and come back",
      steps: [
        { text: "get a table", check: { have: "crafting_table" } },
        { text: "go there", check: { dimension: "the_nether" } },
        { text: "come back", check: { dimension: "overworld", near: { x: 100, y: 64, z: 100 }, radius: 500 } },
        { text: "tell them" },
      ],
    });
    expect(goals.metBeforehand(goal, facts)).toEqual([1, 3]);
    goals.mark("trip", 1, "done", facts);
    expect(goals.metBeforehand(goals.get("trip")!, facts)).toEqual([3]);
  });

  it("tells once when the world comes to meet an open step's check, not for steps met when first seen", () => {
    const goals = new GoalStore(undefined, () => at);
    goals.set({
      name: "trip",
      text: "go somewhere and come back",
      steps: [
        { text: "get a table", check: { have: "crafting_table" } },
        { text: "go there", check: { dimension: "the_nether" } },
        { text: "say hi" },
      ],
    });
    const watch = new StepWatch(goals);
    const home = { dimension: "minecraft:overworld", inventory: [{ name: "minecraft:crafting_table", count: 1 }] };
    expect(watch.update(home)).toBeUndefined();
    expect(watch.update(home)).toBeUndefined();
    const there = { ...home, dimension: "minecraft:the_nether" };
    expect(watch.update(there)).toBe(
      '[goal] The world now meets the check of step 2 of your goal trip ("go there") (as written: "be in the_nether"; now: in the_nether). A step counts as done when you mark it (minecraft_goal step).',
    );
    // told once, even if it goes back and forth
    expect(watch.update(home)).toBeUndefined();
    expect(watch.update(there)).toBeUndefined();
    goals.mark("trip", 2, "done", there);
    expect(goals.metNow(there).size).toBe(1);
    // a step written while its check is already met is not news (live, Dobby 11-13: "near camp" checks written at camp)
    goals.set({ name: "trip", steps: [{ text: "get a table", check: { have: "crafting_table" } }, { text: "go there", check: { dimension: "the_nether" } }, { text: "be home", check: { dimension: "overworld" } }] });
    expect(watch.update(home)).toBeUndefined();
  });

  it("restates a met check as written, so arriving is not read as the step's work being done", () => {
    const goals = new GoalStore(undefined, () => at);
    goals.set({ name: "tower", text: "a tower", steps: [{ text: "build the upper floor", check: { near: { x: -1219, y: 64, z: -140 }, radius: 16 } }] });
    const watch = new StepWatch(goals);
    expect(watch.update({ position: { x: -1300, y: 64, z: -140 } })).toBeUndefined();
    expect(watch.update({ position: { x: -1222, y: 64, z: -140 } })).toContain('("build the upper floor") (as written: "be within 16 blocks of -1219 64 -140"; now: 3 blocks from -1219 64 -140)');
  });

  it("counts spend against the goal being worked on and says once when a player's limit is reached", () => {
    const goals = new GoalStore(undefined, () => at);
    goals.set({ name: "a", text: "first" });
    goals.set({ name: "b", text: "second" });
    goals.setLimit("b", 1);
    expect(goals.addSpend(0.6)).toBeUndefined();
    const over = goals.addSpend(0.5);
    expect(over?.name).toBe("b");
    expect(limitNotice(over!)).toBe("[goal] Your goal b has now cost $1.10, reaching the $1.00 limit a player set for it: they want work on it to stop there until they raise the limit.");
    expect(goals.addSpend(0.5)).toBeUndefined();
    goals.setFocus("a");
    goals.addSpend(0.25);
    expect(goals.get("a")?.spent).toBe(0.25);
    expect(goals.get("b")?.spent).toBe(1.6);
    goals.end("a", "done", "all done");
    expect(goals.focused()).toBeUndefined();
    // nothing being worked on: the spend is nobody's
    expect(goals.addSpend(1)).toBeUndefined();
    expect(goals.render()).toContain("a: first; done (all done); spent $0.25");
  });

  it("shows checks as written when nothing is measured (the session's start), and measured otherwise", () => {
    const goals = new GoalStore(undefined, () => at);
    goals.set({ name: "trip", text: "go and come back", steps: [{ text: "arrive", check: { dimension: "the_end" } }] });
    expect(goals.render()).toContain("1. [open] arrive [check: be in the_end]");
    expect(goals.render({ dimension: "minecraft:overworld" })).toContain("1. [open] arrive [check: in overworld, not met]");
  });
});
