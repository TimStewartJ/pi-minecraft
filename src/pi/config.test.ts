import path from "node:path";
import { describe, expect, it } from "vitest";
import { createBackendFromEnv } from "../backend/create.js";
import {
  loadControlServerOptionsFromEnv,
  loadFabricBackendOptionsFromEnv,
  loadPiRuntimeOptionsFromEnv,
} from "./config.js";

describe("createBackendFromEnv", () => {
  it("builds the backend from PI_AGENT_* settings", () => {
    const backend = createBackendFromEnv({ PI_AGENT_TOKEN: "t".repeat(32) });
    expect(backend.status()).toMatchObject({ connected: false, spawned: false });
    expect(backend.survivalBody).toBeDefined();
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
