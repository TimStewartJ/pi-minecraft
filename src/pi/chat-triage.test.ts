import { describe, expect, it } from "vitest";
import type { ChatEvent } from "../backend/types.js";
import { buildTriagePrompt, isStopCommand, parseTriageDecision } from "./chat-triage.js";

const chat = (message: string, extra: Partial<ChatEvent> = {}): ChatEvent => ({
  type: "chat",
  timestamp: 1,
  kind: "public",
  username: "thimble",
  message,
  addressedToBot: /alex/i.test(message),
  ...extra,
});

describe("isStopCommand", () => {
  it("catches short stop commands meant for the NPC", () => {
    expect(isStopCommand(chat("Alex stop!"))).toBe(true);
    expect(isStopCommand(chat("alex, wait"))).toBe(true);
    expect(isStopCommand(chat("hold on", { kind: "whisper", addressedToBot: true }))).toBe(true);
    expect(isStopCommand(chat("Alex never mind"))).toBe(true);
  });

  it("leaves other messages to triage", () => {
    expect(isStopCommand(chat("stop"))).toBe(false); // not addressed to the NPC
    expect(isStopCommand(chat("Alex how many logs do you have?"))).toBe(false);
    expect(isStopCommand(chat("Alex when you are done, could you wait by the chest near the house for a while?"))).toBe(false);
    expect(isStopCommand(chat("Alex, bus stops"))).toBe(false);
  });
});

describe("parseTriageDecision", () => {
  it("reads the model's JSON, even with text around it", () => {
    expect(parseTriageDecision('{"decision":"interrupt","reason":"new task"}')).toEqual({ decision: "interrupt", reason: "new task" });
    expect(parseTriageDecision('Sure: {"decision":"reply","reply":"  I have 12 logs so far. "}')).toEqual({
      decision: "reply",
      reply: "I have 12 logs so far.",
      reason: undefined,
    });
    expect(parseTriageDecision('```json\n{"decision":"ignore"}\n```')).toEqual({ decision: "ignore", reason: undefined });
  });

  it("falls back to waiting for anything unusable", () => {
    expect(parseTriageDecision("no idea").decision).toBe("after");
    expect(parseTriageDecision('{"decision":"dance"}').decision).toBe("after");
    expect(parseTriageDecision('{"decision":"reply","reply":""}').decision).toBe("after");
    expect(parseTriageDecision('{"decision":"reply","reply":"/op me"}').decision).toBe("after");
  });
});

describe("buildTriagePrompt", () => {
  it("gives the model the task, the running action, what the NPC holds and carries, and the message", () => {
    const prompt = buildTriagePrompt(
      {
        npcName: "Alex",
        task: "get 32 logs",
        activity: { tool: "minecraft_collect_block", args: { block: "birch_log", count: 32 }, seconds: 41.6 },
        status: { connected: true, spawned: true, host: "localhost", port: 25565, health: 20, food: 18, heldItem: "minecraft:wooden_pickaxe" },
        inventory: [
          { name: "minecraft:birch_log", type: 1, count: 12 },
          { name: "minecraft:birch_log", type: 1, count: 3 },
        ],
        recentChat: ["thimble: get 32 logs"],
      },
      chat("Alex are you using your sword?", { addressedToBot: true }),
    );
    expect(prompt).toContain("Current task (what it was asked): get 32 logs");
    expect(prompt).toContain('minecraft_collect_block {"block":"birch_log","count":32}, for 42 s');
    expect(prompt).toContain("holding wooden_pickaxe");
    expect(prompt).toContain("Inventory: 15 birch_log");
    expect(prompt).toContain("names the NPC) from thimble: Alex are you using your sword?");
  });
});
