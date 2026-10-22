import { describe, expect, it, vi } from "vitest";
import type { MinecraftBackend, SurvivalBody, SurvivalSnapshot } from "../backend/types.js";
import type { NpcLogger } from "./logger.js";
import {
  classifySurvivalState,
  isHostileEntity,
  isSurvivalWatchdogGameMode,
  normalizeMobName,
  SurvivalWatchdog,
  type WatchdogSession,
} from "./survival-watchdog.js";

function fakeBody(snapshot: SurvivalSnapshot) {
  return {
    snapshot: vi.fn(() => snapshot),
    eatBestFood: vi.fn(async () => "bread"),
    meleeDefend: vi.fn(async () => 0),
    retreatFrom: vi.fn(async () => true),
    stopMovement: vi.fn(),
  } satisfies SurvivalBody;
}

const quietLogger = { info: () => {}, error: () => {} } as unknown as NpcLogger;

describe("SurvivalWatchdog with a survival body", () => {
  it("is inactive outside survival and safe when healthy", () => {
    const backend = { act: vi.fn() } as unknown as MinecraftBackend;
    const session = { isStreaming: false, abort: vi.fn(), prompt: vi.fn() } as unknown as WatchdogSession;
    expect(new SurvivalWatchdog(backend, fakeBody({ gameMode: "creative", health: 2, food: 2, threats: [] }), session, quietLogger).assess().active).toBe(false);
    expect(new SurvivalWatchdog(backend, fakeBody({ gameMode: "survival", health: 20, food: 20, threats: [] }), session, quietLogger).assess().mode).toBe("safe");
  });

  it("cancels the current action, pauses prompts and uses the body's reflexes when in danger", async () => {
    const act = vi.fn(async () => ({ ok: true, action: "cancel" as const }));
    const backend = { act } as unknown as MinecraftBackend;
    const session = { isStreaming: false, abort: vi.fn(), prompt: vi.fn(async () => {}) } as unknown as WatchdogSession;
    const threat = { id: 7, name: "zombie", distance: 3, position: { x: 1, y: 64, z: 1 } };
    const body = fakeBody({ gameMode: "survival", health: 8, food: 6, threats: [threat] });
    const suspendPrompts = vi.fn();

    const watchdog = new SurvivalWatchdog(backend, body, session, quietLogger, { policy: { intervalMs: 5 }, suspendPrompts });
    watchdog.start();
    await vi.waitFor(() => expect(body.retreatFrom).toHaveBeenCalled());
    watchdog.stop();

    expect(act).toHaveBeenCalledWith({ type: "cancel" });
    expect(suspendPrompts).toHaveBeenCalled();
    expect(body.eatBestFood).toHaveBeenCalled();
    expect(body.meleeDefend).toHaveBeenCalledWith(threat);
    expect(body.retreatFrom).toHaveBeenCalledWith(threat, 100);
  });
});

describe("survival watchdog helpers", () => {
  it("only runs in non-creative player modes", () => {
    expect(isSurvivalWatchdogGameMode("survival")).toBe(true);
    expect(isSurvivalWatchdogGameMode("adventure")).toBe(true);
    expect(isSurvivalWatchdogGameMode("creative")).toBe(false);
    expect(isSurvivalWatchdogGameMode("spectator")).toBe(false);
    expect(isSurvivalWatchdogGameMode(undefined)).toBe(false);
  });

  it("normalizes mob names and detects common hostile mobs", () => {
    expect(normalizeMobName("minecraft:Zombie Villager")).toBe("zombie_villager");
    expect(isHostileEntity({ type: "mob", name: "zombie", displayName: undefined, kind: undefined })).toBe(true);
    expect(isHostileEntity({ type: "hostile", name: undefined, displayName: undefined, kind: undefined })).toBe(true);
    expect(isHostileEntity({ type: "mob", name: "cow", displayName: undefined, kind: undefined })).toBe(false);
  });

  it("interrupts on critical health and recent damage", () => {
    expect(
      classifySurvivalState({
        active: true,
        health: 6,
        food: 20,
        threats: [],
        recentDamage: false,
        gameMode: "survival",
      }).shouldInterrupt,
    ).toBe(true);

    expect(
      classifySurvivalState({
        active: true,
        health: 18,
        food: 20,
        threats: [],
        recentDamage: true,
        gameMode: "survival",
      }).mode,
    ).toBe("danger");
  });

  it("treats close hostiles as danger but distant hostiles as warnings", () => {
    expect(
      classifySurvivalState({
        active: true,
        health: 20,
        food: 20,
        threats: [{ id: 1, name: "zombie", distance: 4, position: { x: 1, y: 64, z: 1 } }],
        recentDamage: false,
        gameMode: "survival",
      }).shouldInterrupt,
    ).toBe(true);

    const warning = classifySurvivalState({
      active: true,
      health: 20,
      food: 20,
      threats: [{ id: 1, name: "zombie", distance: 9, position: { x: 1, y: 64, z: 1 } }],
      recentDamage: false,
      gameMode: "survival",
    });
    expect(warning.mode).toBe("warning");
    expect(warning.shouldInterrupt).toBe(false);
  });
});
