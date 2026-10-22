import { describe, expect, it } from "vitest";
import { classifySurvivalState, isHostileEntity, isSurvivalWatchdogGameMode, normalizeMobName } from "./survival-watchdog.js";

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
