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
  });
});
