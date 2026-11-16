import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import { NpcMemory } from "./memory.js";
import { buildNpcSystemPrompt } from "./npc-prompt.js";
import { PERSONALITIES, personalityVoice } from "./personalities.js";
import { describeReflexes, ReflexStore } from "./reflexes.js";
import { createMinecraftTools } from "./tools.js";

/**
 * The generalization guard (AGENTS.md, "Generalization rules"): what the model sees (system prompt, personalities,
 * tool names, descriptions and parameter schemas, the runner's notices) and the decision code (src/ and the mod's
 * Java) must not name things that are only steps of particular long goals. Strategy for a goal belongs to the agent.
 * Scenarios (tools/bench/**, game tests) may name them and are not scanned. This list must never reach the prompt.
 */
const GOAL_WORDS = [
  "portal",
  "obsidian",
  "stronghold",
  "eye of ender",
  "eyes of ender",
  "ender eye",
  "ender pearl",
  "blaze",
  "fortress",
  "bastion",
  "dragon",
  "elytra",
  "end city",
  "end cities",
  "end crystal",
  "end gateway",
  "beacon",
  "wither",
  "nether star",
  "netherite",
  "ancient debris",
  "ghast tear",
  "shulker shell",
  "chorus fruit",
  "respawn anchor",
  "ancient city",
  "ancient cities",
  "trial chamber",
];

interface Hit {
  /** The source file the text comes from: the key the allowlist uses. */
  file: string;
  word: string;
  /** Where in that file or built object, for the failure message. */
  where: string;
  text: string;
}

interface Allowed {
  file: string;
  word: string;
  /** How many lines of the file may name the word: one more (a new use) fails until it is reviewed and counted. */
  count: number;
  reason: string;
}

const root = fileURLToPath(new URL("../..", import.meta.url));
const allowFile = fileURLToPath(new URL("./goal-words.allow.json", import.meta.url));

const patterns = GOAL_WORDS.map((word) => ({
  word,
  pattern: new RegExp(`\\b${word.split(" ").join("\\s+")}(?:s|es)?\\b`, "i"),
}));

/** Splits identifiers into words (camelCase, CONSTANT_CASE, snake_case) so whole words match inside them. */
function words(text: string): string {
  return text
    .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
    .replace(/([A-Z]+)([A-Z][a-z])/g, "$1 $2")
    .replace(/_/g, " ");
}

function scan(file: string, where: string, text: string): Hit[] {
  const hits: Hit[] = [];
  text.split(/\r?\n/).forEach((line, index) => {
    const split = words(line);
    for (const { word, pattern } of patterns) {
      if (pattern.test(split)) hits.push({ file, word, where: `${where}:${index + 1}`, text: line.trim().slice(0, 160) });
    }
  });
  return hits;
}

/** Every string a built object carries, keys included (parameter names are model-visible too). */
function strings(value: unknown, at: string, out: Array<{ at: string; text: string }>): void {
  if (typeof value === "string") out.push({ at, text: value });
  else if (Array.isArray(value)) value.forEach((item, index) => strings(item, `${at}[${index}]`, out));
  else if (value && typeof value === "object") {
    for (const [key, item] of Object.entries(value)) {
      out.push({ at: `${at}.${key}(key)`, text: key });
      strings(item, `${at}.${key}`, out);
    }
  }
}

function files(dir: string, extension: string): string[] {
  return readdirSync(path.join(root, dir), { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile() && entry.name.endsWith(extension))
    .map((entry) => path.relative(root, path.join(entry.parentPath, entry.name)).split(path.sep).join("/"))
    .sort();
}

const stubBackend: MinecraftBackend = {
  connect: async () => {},
  shutdown: async () => {},
  act: async () => ({ ok: true, action: "inventory", data: null }),
  observe: async () => ({ inventory: [], players: [], entities: [], nearbyBlocks: [], status: { connected: false, spawned: false, host: "", port: 0 } }),
  status: () => ({ connected: false, spawned: false, host: "", port: 0 }),
  events: () => ({ [Symbol.asyncIterator]: () => ({ next: async () => ({ value: undefined, done: true }) }) }),
  shouldForwardChat: () => false,
};

/** What the model is given, built the way the runner builds it. */
function modelFacingHits(): { hits: Hit[]; toolStrings: number } {
  const hits: Hit[] = [];
  const memory = new NpcMemory(path.join(root, "goal-words-never-written.json"));
  const reflexes = describeReflexes(new ReflexStore().get());
  for (const [key, personality] of Object.entries(PERSONALITIES)) {
    const prompt = buildNpcSystemPrompt({ name: "Pi", personality, memory, reflexes });
    hits.push(...scan("src/pi/npc-prompt.ts", `system prompt (${key})`, prompt));
    hits.push(...scan("src/pi/personalities.ts", `voice (${key})`, personalityVoice(personality, "Pi")));
  }
  const found: Array<{ at: string; text: string }> = [];
  // the optional wiki tool too: what the model may be given is checked whether or not a run enables it
  const wiki = { search: async () => "", read: async () => "" };
  for (const tool of createMinecraftTools(stubBackend, { memory, wiki })) strings(tool, `tool ${tool.name}`, found);
  for (const { at, text } of found) hits.push(...scan("src/pi/tools.ts", at, text));
  return { hits, toolStrings: found.length };
}

/** The source of the brain (notices, chat prompts, decision code) and the mod's decision code. */
function sourceHits(): Hit[] {
  const sources = [
    ...files("src", ".ts").filter((file) => !file.endsWith(".test.ts")),
    ...files("fabric-mod/src/client/java", ".java"),
    ...files("fabric-mod/src/main/java", ".java"),
  ];
  return sources.flatMap((file) => scan(file, file, readFileSync(path.join(root, file), "utf8")));
}

const allowed = JSON.parse(readFileSync(allowFile, "utf8")) as Allowed[];
const key = (entry: { file: string; word: string }) => `${entry.file} ${entry.word}`;

describe("generalization guard: no goal-specific words in what the model sees or in decision code", () => {
  it("matches whole words inside identifiers of any case", () => {
    const found = (text: string) => scan("x", "x", text).map((hit) => hit.word);
    expect(found("Items.BLAZE_ROD, Blocks.NETHER_PORTAL")).toEqual(["portal", "blaze"]);
    expect(found("new EnderPearl(); go to the Strongholds")).toEqual(["stronghold", "ender pearl"]);
    expect(found("a portable enderman with an end_rod")).toEqual([]);
  });

  it("finds nothing outside the allowlist, and no more uses in an allowed file than the entry counts", () => {
    const { hits, toolStrings } = modelFacingHits();
    expect(toolStrings).toBeGreaterThan(200);
    const allowedByKey = new Map(allowed.map((entry) => [key(entry), entry]));
    const all = [...hits, ...sourceHits()];
    const violations = all.filter((hit) => !allowedByKey.has(key(hit)));
    expect(violations.map((hit) => `${hit.word} in ${hit.where}: ${hit.text}`)).toEqual([]);
    const over = allowed
      .map((entry) => ({ entry, found: all.filter((hit) => key(hit) === key(entry)) }))
      .filter(({ entry, found }) => found.length > entry.count)
      .map(({ entry, found }) => `${key(entry)}: ${found.length} uses, ${entry.count} allowed: ${found.map((hit) => `${hit.where}: ${hit.text}`).join(" | ")}`);
    expect(over).toEqual([]);
  });

  it("keeps the allowlist current: every entry still matches as often as it counts, names a listed word and gives a reason", () => {
    const all = [...modelFacingHits().hits, ...sourceHits()];
    expect(allowed.filter((entry) => all.filter((hit) => key(hit) === key(entry)).length !== entry.count).map(key)).toEqual([]);
    expect(allowed.filter((entry) => !GOAL_WORDS.includes(entry.word) || !entry.reason?.trim() || !Number.isInteger(entry.count)).map(key)).toEqual([]);
    expect(allowed.length).toBe(new Set(allowed.map(key)).size);
  });
});
