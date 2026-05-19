import path from "node:path";
import { describe, expect, it } from "vitest";
import { loadBridgeOptionsFromEnv, loadPiRuntimeOptionsFromEnv } from "./config.js";

describe("loadPiRuntimeOptionsFromEnv", () => {
  it("defaults to a local Pi profile under the current working directory", () => {
    const options = loadPiRuntimeOptionsFromEnv({}, "E:\\repo");

    expect(options.agentDir).toBe(path.join("E:\\repo", ".pi", "agent"));
    expect(options.sessionDir).toBe(path.join("E:\\repo", ".pi", "agent", "sessions"));
  });

  it("allows a Minecraft-specific Pi profile to override the default", () => {
    const options = loadPiRuntimeOptionsFromEnv(
      {
        PI_CODING_AGENT_DIR: "E:\\global-pi",
        PI_MINECRAFT_AGENT_DIR: "E:\\minecraft-pi",
      },
      "E:\\repo",
    );

    expect(options.agentDir).toBe("E:\\minecraft-pi");
    expect(options.sessionDir).toBe(path.join("E:\\minecraft-pi", "sessions"));
  });
});

describe("loadBridgeOptionsFromEnv", () => {
  it("keeps creative tools disabled by default", () => {
    const options = loadBridgeOptionsFromEnv({});

    expect(options.apiPolicy?.allowCreativeMethods).toBe(false);
  });

  it("enables creative tools only through an explicit operator env var", () => {
    const options = loadBridgeOptionsFromEnv({ MINECRAFT_ALLOW_CREATIVE_TOOLS: "true" });

    expect(options.apiPolicy?.allowCreativeMethods).toBe(true);
  });
});
