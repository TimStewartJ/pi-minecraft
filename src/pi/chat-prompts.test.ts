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
    expect(prompt).toContain("call the Minecraft tools");
  });
});
