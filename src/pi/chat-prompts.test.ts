import { describe, expect, it } from "vitest";
import { createChatPrompt, createInterruptPrompt, describeSpeaker } from "./chat-prompts.js";

describe("createChatPrompt", () => {
  it("formats Minecraft chat as a Pi user prompt", () => {
    const prompt = createChatPrompt({
      type: "chat",
      timestamp: 1,
      kind: "public",
      username: "Steve",
      message: "Agent, follow me",
      addressedToBot: true,
    });

    expect(prompt).toContain("From: Steve");
    expect(prompt).toContain("Agent, follow me");
    expect(prompt).toContain("addresses you");
    expect(prompt).toContain("a direct request gets a reply");
    expect(prompt).toContain("cannot run slash commands");
    expect(prompt).toContain("never claim something the tools did not confirm");
    expect(prompt).not.toContain("build_dock");
  });

  it("labels non-addressed public chat as ambient context", () => {
    const prompt = createChatPrompt({
      type: "chat",
      timestamp: 1,
      kind: "public",
      username: "Alex",
      message: "does anyone have coal?",
      addressedToBot: false,
    });

    expect(prompt).toContain("Relevance: ambient global");
    expect(prompt).toContain("not an automatic command");
    expect(prompt).not.toContain("As they spoke");
  });

  it("says where the speaker was and what they looked at", () => {
    const event = {
      type: "chat" as const,
      timestamp: 1,
      kind: "public" as const,
      username: "thimble",
      message: "Dobby put the fences in this chest",
      addressedToBot: true,
      speaker: {
        position: { x: -1150, y: 67, z: -140 },
        facing: "north-west",
        yaw: 135,
        pitch: 30,
        distance: 6.2,
        lookingAt: { block: "minecraft:chest", position: { x: -1155, y: 67, z: -142 }, face: "east", distance: 5.1 },
      },
    };
    expect(describeSpeaker(event)).toBe(
      "thimble was at -1150 67 -140 (6.2 blocks from you), facing north-west, looking at chest at -1155 67 -142 (its east side, 5.1 blocks away).",
    );
    expect(createChatPrompt(event)).toContain("As they spoke: thimble was at -1150 67 -140");
    expect(createInterruptPrompt(event, "get logs")).toContain("As they spoke: thimble was at");

    const atYou = { ...event, speaker: { ...event.speaker, lookingAt: undefined, lookingAtEntity: { type: "minecraft:player", name: "Dobby", you: true, position: { x: 0, y: 0, z: 0 }, distance: 6 } } };
    expect(describeSpeaker(atYou)).toContain("looking at you, 6 blocks away.");
    const atSky = { ...event, speaker: { ...event.speaker, lookingAt: undefined } };
    expect(describeSpeaker(atSky)).toContain("looking at no block within 64 blocks.");
  });
});
