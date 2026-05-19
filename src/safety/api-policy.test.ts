import { describe, expect, it } from "vitest";
import { validateApiPath } from "./api-policy.js";

describe("validateApiPath", () => {
  it("allows public dot paths", () => {
    expect(validateApiPath("entity.position")).toEqual(["entity", "position"]);
  });

  it("blocks private and dangerous paths by default", () => {
    expect(() => validateApiPath("_client")).toThrow(/Invalid|blocked/);
    expect(() => validateApiPath("quit")).toThrow(/blocked/);
    expect(() => validateApiPath("__proto__")).toThrow(/Invalid|blocked/);
  });
});
