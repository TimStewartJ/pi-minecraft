import path from "node:path";
import { describe, expect, it } from "vitest";
import { createBackendFromEnv } from "../backend/create.js";
import {
  loadBackendKindFromEnv,
  loadBridgeOptionsFromEnv,
  loadControlServerOptionsFromEnv,
  loadFabricBackendOptionsFromEnv,
  loadPiRuntimeOptionsFromEnv,
} from "./config.js";

describe("loadBackendKindFromEnv", () => {
  it("defaults to Mineflayer and accepts fabric", () => {
    expect(loadBackendKindFromEnv({})).toBe("mineflayer");
    expect(loadBackendKindFromEnv({ MINECRAFT_BACKEND: "Fabric" })).toBe("fabric");
    expect(() => loadBackendKindFromEnv({ MINECRAFT_BACKEND: "bedrock" })).toThrow("must be");
  });

  it("builds the selected backend", () => {
    expect(createBackendFromEnv({}).kind).toBe("mineflayer");
    const fabric = createBackendFromEnv({ MINECRAFT_BACKEND: "fabric", PI_AGENT_TOKEN: "t".repeat(32) });
    expect(fabric.kind).toBe("fabric");
    expect(fabric.apiAccess).toBeUndefined();
  });
});

describe("loadFabricBackendOptionsFromEnv", () => {
  it("reads the agent URL, token, config file and connect timeout", () => {
    expect(loadFabricBackendOptionsFromEnv({})).toEqual({ chatMode: "intelligent" });
    expect(
      loadFabricBackendOptionsFromEnv({
        PI_AGENT_URL: "http://127.0.0.1:4000",
        PI_AGENT_TOKEN: " secret ",
        PI_AGENT_CONFIG: "E:\\npc\\config\\pi-agent.json",
        PI_AGENT_CONNECT_TIMEOUT_MS: "5000",
        MINECRAFT_CHAT_MODE: "mentions",
        MINECRAFT_WAKE_WORDS: "buddy, npc",
      }),
    ).toEqual({
      url: "http://127.0.0.1:4000",
      token: "secret",
      configFile: "E:\\npc\\config\\pi-agent.json",
      connectTimeoutMs: 5000,
      chatMode: "mentions",
      wakeWords: ["buddy", "npc"],
    });
  });
});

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

describe("loadControlServerOptionsFromEnv", () => {
  it("enables a localhost control server by default", () => {
    expect(loadControlServerOptionsFromEnv({})).toEqual({
      enabled: true,
      host: "127.0.0.1",
      port: 3334,
    });
  });

  it("allows overriding control host, port, token, and enabled flag", () => {
    expect(
      loadControlServerOptionsFromEnv({
        PI_MINECRAFT_CONTROL_ENABLED: "false",
        PI_MINECRAFT_CONTROL_HOST: "0.0.0.0",
        PI_MINECRAFT_CONTROL_PORT: "4444",
        PI_MINECRAFT_CONTROL_TOKEN: "secret",
      }),
    ).toEqual({
      enabled: false,
      host: "0.0.0.0",
      port: 4444,
      token: "secret",
    });
  });
});
