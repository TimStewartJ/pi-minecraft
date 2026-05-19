import { describe, expect, it } from "vitest";
import { validateApiPath, validateChatMessage } from "./api-policy.js";

describe("validateApiPath", () => {
  it("allows public dot paths", () => {
    expect(validateApiPath("entity.position")).toEqual(["entity", "position"]);
  });

  it("blocks private and dangerous paths by default", () => {
    expect(() => validateApiPath("_client")).toThrow(/Invalid|blocked/);
    expect(() => validateApiPath("quit")).toThrow(/blocked/);
    expect(() => validateApiPath("creative.flyTo")).toThrow(/blocked/);
    expect(() => validateApiPath("registry")).toThrow(/too broad/);
    expect(() => validateApiPath("__proto__")).toThrow(/Invalid|blocked/);
  });

  it("blocks slash commands in chat by default", () => {
    expect(() => validateChatMessage("/give pi_agent oak_log 10")).toThrow(/Slash commands/);
    expect(() => validateChatMessage("hello there")).not.toThrow();
  });
});
