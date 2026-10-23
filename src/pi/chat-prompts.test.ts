import { describe, expect, it } from "vitest";
import { createChatPrompt } from "./chat-prompts.js";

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
    expect(prompt).toContain("clearly addresses the NPC");
    expect(prompt).toContain("minecraft_say");
    expect(prompt).toContain("Do not silently complete direct requests");
    expect(prompt).toContain("cannot run slash commands");
    expect(prompt).toContain("Never claim a task is done");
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
    expect(prompt).toContain("not as an automatic command");
  });
});
