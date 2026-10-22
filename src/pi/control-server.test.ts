import { describe, expect, it } from "vitest";
import { parseControlPromptRequest } from "./control-server.js";

describe("parseControlPromptRequest", () => {
  it("accepts text or prompt fields", () => {
    expect(parseControlPromptRequest({ text: "hello" })).toEqual({ text: "hello", mode: "queue" });
    expect(parseControlPromptRequest({ prompt: "go now", mode: "steer" })).toEqual({ text: "go now", mode: "steer" });
  });

  it("rejects empty prompt bodies", () => {
    expect(() => parseControlPromptRequest({ text: "   " })).toThrow("Expected non-empty");
  });
});
