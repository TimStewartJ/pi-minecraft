import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import { GoalStore } from "./goals.js";
import { NpcMemory } from "./memory.js";
import { buildNpcSystemPrompt } from "./npc-prompt.js";
import { PERSONALITIES } from "./personalities.js";
import { describeReflexes, ReflexStore } from "./reflexes.js";
import { createMinecraftTools } from "./tools.js";
import { readFileSync } from "node:fs";
// @ts-expect-error a plain .mjs module without types
import { hasHeldout, loadScenarios } from "../../tools/bench/format.mjs";

/**
 * The benchmark guard's second half (AGENTS.md, "Generalization rules"): what the model is given must not echo the
 * benchmark's requests. An example in a tool description that reads like a scenario's goal hands the model that
 * scenario's answer (2026-11-13: build's examples described "a cellar … the ground above it … a stair down", the
 * dig-room request almost word for word). Any run of FIVE words a scenario goal shares with the system prompt or a tool
 * description fails, held-out scenarios included (read here, so nobody has to read them).
 */
const RUN = 5;

const root = fileURLToPath(new URL("../..", import.meta.url));

function tokens(text: string): string[] {
  return text
    .toLowerCase()
    .replace(/\{[a-z]+\}/g, " ")
    .replace(/[^a-z0-9_']+/g, " ")
    .split(" ")
    .filter(Boolean);
}

function runs(text: string): Set<string> {
  const words = tokens(text);
  const out = new Set<string>();
  for (let i = 0; i + RUN <= words.length; i++) out.add(words.slice(i, i + RUN).join(" "));
  return out;
}

const STOP = new Set(("about above after again also any because been before being below between both but can could does doing down each from further have having here into just more most must near only other over same should some such than that their them then there these they this those through under until very were what when where which while will with within would your yours you'll it's let's make made need want like give bring take keep left right".split(" ")));

/** A light stem: staircase/stairs/stair, rooms/room, digging/dig. */
function stem(word: string): string {
  return word.replace(/'s$/, "").replace(/case$/, "").replace(/(ing|es|s)$/, "");
}

/** The words of a phrase that carry its meaning: long enough, not common glue. */
function content(text: string): Set<string> {
  return new Set(tokens(text).filter((word) => word.length >= 4 && !STOP.has(word)).map(stem).filter((word) => word.length >= 3));
}

/** Phrases of the given text: what one example or one sentence says. */
function phrases(text: string): string[] {
  return text.split(/[.;:\n]+/).map((phrase) => phrase.trim()).filter(Boolean);
}

/**
 * Paraphrase check: a phrase of the model's text sharing this many distinctive words (in at most DISTINCT goals) with
 * one goal reads like that goal.
 */
const SHARED = 3;
const DISTINCT = 3;

function paraphrases(texts: string[], goals: Array<{ label: string; text: string; hidden?: boolean }>): string[] {
  const df = new Map<string, number>();
  const goalWords = goals.map((goal) => ({ ...goal, words: content(goal.text) }));
  for (const goal of goalWords) for (const word of goal.words) df.set(word, (df.get(word) ?? 0) + 1);
  const out: string[] = [];
  for (const text of texts) {
    for (const phrase of phrases(text)) {
      const words = content(phrase);
      for (const goal of goalWords) {
        const shared = [...goal.words].filter((word) => words.has(word) && (df.get(word) ?? 0) <= DISTINCT);
        if (shared.length < SHARED) continue;
        // a held-out goal's words are never printed: name the model-side phrase to change instead
        out.push(goal.hidden ? `${goal.label}: shares ${shared.length} words with the model's phrase "${phrase}"` : `${goal.label}: shares ${shared.sort().join(", ")}`);
      }
    }
  }
  return out;
}

function strings(value: unknown, out: string[]): void {
  if (typeof value === "string") out.push(value);
  else if (Array.isArray(value)) value.forEach((item) => strings(item, out));
  else if (value && typeof value === "object") for (const item of Object.values(value)) strings(item, out);
}

const stubBackend = {
  status: () => ({ connected: false, spawned: false, host: "", port: 0 }),
  act: async () => ({ ok: true, action: "inventory", data: null }),
  observe: async () => ({ inventory: [], players: [], entities: [], nearbyBlocks: [], status: { connected: false, spawned: false, host: "", port: 0 } }),
} as unknown as MinecraftBackend;

describe("benchmark guard: what the model is given does not echo the benchmark's requests", () => {
  it("shares no five-word run with any scenario's goal (development and held-out)", async () => {
    const memory = new NpcMemory(path.join(root, "scenario-echo-never-written.json"));
    const texts: string[] = [];
    for (const personality of Object.values(PERSONALITIES)) {
      texts.push(buildNpcSystemPrompt({ name: "Pi", personality, memory, reflexes: describeReflexes(new ReflexStore().get()) }));
    }
    // the optional wiki tool included: it is checked whether or not a run enables it
    const wiki = { search: async () => "", read: async () => "" };
    for (const tool of createMinecraftTools(stubBackend, { memory, goals: new GoalStore(undefined), wiki })) strings({ name: tool.name, description: tool.description, promptSnippet: tool.promptSnippet, parameters: tool.parameters }, texts);
    const given = new Set<string>();
    for (const text of texts) for (const run of runs(text)) given.add(run);

    const echoes: string[] = [];
    const allGoals: Array<{ label: string; text: string; hidden?: boolean }> = [];
    let goals = 0;
    for (const suite of ["flat", "field", ...(hasHeldout() ? ["heldout"] : [])]) {
      // fail closed: a suite that does not load, or loads empty, would let this guard pass without checking it
      const scenarios = (await loadScenarios(suite)) as Array<{ name: string; goal: string | string[] | null }>;
      expect(scenarios.length, `suite ${suite} has scenarios`).toBeGreaterThan(0);
      const hidden = suite === "heldout";
      for (const scenario of scenarios) {
        for (const goal of [scenario.goal].flat()) {
          if (!goal) continue;
          goals++;
          allGoals.push({ label: hidden ? "(a held-out scenario)" : scenario.name, text: goal, hidden });
          // a held-out goal's words are never printed: the model-side text holding the run is named instead
          for (const run of runs(goal)) {
            if (!given.has(run)) continue;
            echoes.push(hidden ? `(a held-out scenario): a five-word run in "${texts.find((text) => runs(text).has(run))?.slice(0, 80)}…"` : `${scenario.name}: "${run}"`);
          }
        }
      }
    }
    expect(goals).toBeGreaterThan(50);
    expect(echoes).toEqual([]);
    // a shared-word overlap that is a fact about using an item or a tool (not a plan for a scenario) is listed, with why
    const allowed = JSON.parse(readFileSync(new URL("./scenario-echo.allow.json", import.meta.url), "utf8")) as Array<{ overlap: string; reason: string }>;
    const found = [...new Set(paraphrases(texts, allGoals))];
    expect(found.filter((line) => !allowed.some((entry) => entry.overlap === line))).toEqual([]);
    expect(allowed.filter((entry) => !found.includes(entry.overlap) || !entry.reason?.trim()).map((entry) => entry.overlap)).toEqual([]);
    // the case that made this test: build's old examples against the dig-room request
    expect(
      paraphrases(["Examples: a cellar is an air box, a keep box for the ground above it and air boxes for a stair down; a floor is a stone box"], allGoals).some((line) => line.startsWith("dig-room")),
    ).toBe(true);
  });

  it("never prints a held-out goal's words when it finds an echo", () => {
    const found = paraphrases(["Fill the copper kettle with river water"], [{ label: "(a held-out scenario)", text: "copper kettle river", hidden: true }]);
    expect(found).toHaveLength(1);
    expect(found[0]).toContain("the model's phrase");
    expect(found[0]).not.toMatch(/shares copper|shares kettle|shares river/);
  });
});
