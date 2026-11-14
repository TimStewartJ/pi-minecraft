import { afterEach, describe, expect, it, vi } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftEvent } from "../protocol/types.js";
import type { NpcLogger } from "./logger.js";
import { DeathLog } from "./deaths.js";
import { isDeathMessage, SurvivalWatchdog, type SurvivalWatchdogOptions, type WatchdogSession } from "./survival-watchdog.js";

const quietLogger = { info: () => {}, error: () => {} } as unknown as NpcLogger;

function setup(streaming = false, extra: Partial<SurvivalWatchdogOptions> = {}) {
  const act = vi.fn(async () => ({ ok: true, action: "cancel" as const }));
  const backend = {
    act,
    status: () => ({
      connected: true,
      spawned: true,
      host: "",
      port: 0,
      username: "Alex",
      position: { x: 10.4, y: 64, z: -3.6 },
      lastDeath: { position: { x: 120, y: 58, z: -40 }, dimension: "minecraft:overworld", distance: 116, secondsAgo: 4, itemsLastAtLeastSeconds: 296 },
    }),
  } as unknown as MinecraftBackend;
  const session = { isStreaming: streaming, abort: vi.fn(async () => {}), prompt: vi.fn(async () => {}) };
  const options = { suspendPrompts: vi.fn(), resumePrompts: vi.fn(), clearPrompts: vi.fn(), respawnSettleMs: 5, deathHoldMs: 1_000, ...extra };
  const watchdog = new SurvivalWatchdog(backend, session as unknown as WatchdogSession, quietLogger, options);
  watchdogs.push(watchdog);
  return { watchdog, session, options, act };
}

const watchdogs: SurvivalWatchdog[] = [];
afterEach(() => watchdogs.splice(0).forEach((watchdog) => watchdog.stop()));

const started = (interrupted?: string): MinecraftEvent => ({ type: "guardian_started", timestamp: 0, kind: "fight", reason: "zombie coming at it 7 blocks away", interrupted });
const ended = (outcome: string, summary: string, health = 18): MinecraftEvent => ({ type: "guardian_ended", timestamp: 0, kind: "fight", outcome, summary, health });

describe("SurvivalWatchdog", () => {
  it("holds chat prompts while the guardian has the body", () => {
    const { watchdog, options } = setup();
    watchdog.handleEvent(started());
    expect(options.suspendPrompts).toHaveBeenCalledTimes(1);
    expect(options.resumePrompts).not.toHaveBeenCalled();
    watchdog.handleEvent(ended("won", "killed 1 zombie"));
    expect(options.resumePrompts).toHaveBeenCalledTimes(1);
  });

  it("tells an idle Pi about escapes and heavy damage, not about a clean win", async () => {
    const { watchdog, session } = setup();
    watchdog.handleEvent(started());
    watchdog.handleEvent(ended("won", "killed 1 zombie; health 18/20"));
    expect(session.prompt).not.toHaveBeenCalled();

    watchdog.handleEvent(started());
    watchdog.handleEvent(ended("sheltered", "pillared 3 blocks up out of reach at 1 67 2; 3 zombies below"));
    await vi.waitFor(() => expect(session.prompt).toHaveBeenCalledTimes(1));
    expect(session.prompt.mock.calls[0]?.[0]).toBe(
      "[survival] Your combat reflex handled a fight (zombie coming at it 7 blocks away): pillared 3 blocks up out of reach at 1 67 2; 3 zombies below.",
    );

    // a chase is several short escapes in a row: one report is enough
    watchdog.handleEvent(started());
    watchdog.handleEvent(ended("escaped", "ran away"));
    expect(session.prompt).toHaveBeenCalledTimes(1);
  });

  it("leaves the report to the interrupted tool's result while Pi is waiting on it", () => {
    const { watchdog, session } = setup(true);
    watchdog.handleEvent(started("collect_block"));
    watchdog.handleEvent(ended("escaped", "ran away; 2 zombies still within 24 blocks", 9));
    expect(session.prompt).not.toHaveBeenCalled();
  });

  it("on death stops everything, then tells Pi once it has respawned", async () => {
    const { watchdog, session, options, act } = setup(true);
    const death: MinecraftEvent = { type: "chat", timestamp: 0, kind: "system", message: "Alex was slain by Zombie", addressedToBot: true };
    expect(watchdog.isOwnDeathMessage(death)).toBe(true);
    watchdog.handleEvent(death);
    watchdog.handleEvent({ type: "death", timestamp: 0 });
    expect(options.suspendPrompts).toHaveBeenCalled();
    expect(options.clearPrompts).toHaveBeenCalled();
    await vi.waitFor(() => expect(act).toHaveBeenCalledWith({ type: "cancel" }));
    expect(session.abort).toHaveBeenCalled();

    // the guardian's own report of the lost fight is not repeated
    watchdog.handleEvent(ended("died", "died fighting", 0));
    watchdog.handleEvent({ type: "respawned", timestamp: 0 });
    await vi.waitFor(() => expect(session.prompt).toHaveBeenCalledTimes(1));
    expect(session.prompt.mock.calls[0]?.[0]).toBe(
      "[survival] You died (Alex was slain by Zombie) and respawned at 10 64 -4. What you carried was dropped where you died: 120 58 -40, 116 blocks from here;" +
        " dropped items vanish about 5 minutes after the death (while someone is near enough to keep the spot loaded) (at least 4 min 56 s left)." +
        " minecraft_pick_up_items with that spot collects them.",
    );
    expect(options.resumePrompts).toHaveBeenCalled();
  });

  it("records each death (cause, spot, what was still there, where it came back) and says when it died near the same spot before", async () => {
    const deaths = new DeathLog(undefined);
    const { watchdog, session } = setup(false, { deaths });
    for (let i = 0; i < 2; i++) {
      watchdog.handleEvent({ type: "chat", timestamp: 0, kind: "system", message: "Alex was shot by Pillager", addressedToBot: true });
      watchdog.handleEvent({ type: "death", timestamp: 0 });
      watchdog.handleEvent(ended("died", "died fighting; health 0/20, food 14/20; 5 pillagers still within 24 blocks (got away: shot at)", 0));
      watchdog.handleEvent({ type: "respawned", timestamp: 0 });
      await vi.waitFor(() => expect(session.prompt).toHaveBeenCalledTimes(i + 1));
    }
    expect(deaths.list()).toHaveLength(2);
    expect(deaths.list()[0]).toMatchObject({ cause: "Alex was shot by Pillager", position: { x: 120, y: 58, z: -40 }, left: "5 pillagers still within 24 blocks", respawn: { x: 10.4, y: 64, z: -3.6 } });
    expect(session.prompt.mock.calls[0]?.[0]).not.toContain("deaths within");
    expect(session.prompt.mock.calls[1]?.[0]).toContain("That is 2 deaths within 32 blocks of that spot in the last 24 h.");
  });

  it("reports the armor worn while alive, not the bare body after respawning", async () => {
    let protection = { armor: 15, shield: true };
    const backend = {
      act: vi.fn(async () => ({ ok: true, action: "cancel" as const })),
      status: () => ({ connected: true, spawned: true, host: "", port: 0, username: "Alex", position: { x: 1, y: 64, z: 1 }, protection }),
    } as unknown as MinecraftBackend;
    const session = { isStreaming: false, abort: vi.fn(async () => {}), prompt: vi.fn(async () => {}) };
    const watchdog = new SurvivalWatchdog(backend, session as unknown as WatchdogSession, quietLogger, { respawnSettleMs: 5, deathHoldMs: 1_000 });
    watchdogs.push(watchdog);
    watchdog.handleEvent({ type: "health", timestamp: 0, health: 3, food: 12 });
    watchdog.handleEvent({ type: "death", timestamp: 0 });
    protection = { armor: 0, shield: false };
    // back to life: full health, nothing worn
    watchdog.handleEvent({ type: "health", timestamp: 0, health: 20, food: 20 });
    watchdog.handleEvent({ type: "respawned", timestamp: 0 });
    await vi.waitFor(() => expect(session.prompt).toHaveBeenCalledTimes(1));
    expect(session.prompt.mock.calls[0]?.[0]).toContain("You wore armor worth 15 of 20 points and held a shield.");
  });

  it("hands the death report to the inbox when it has one, so a turn starting at the same moment cannot drop it", async () => {
    const sent: Array<[string, string]> = [];
    const { watchdog, session } = setup(false, { enqueue: (text, kind) => sent.push([text, kind]) });
    watchdog.handleEvent({ type: "death", timestamp: 0 });
    watchdog.handleEvent({ type: "respawned", timestamp: 0 });
    await vi.waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]?.[0]).toMatch(/^\[survival\] You died/);
    expect(sent[0]?.[1]).toBe("survival_death_reported");
    expect(session.prompt).not.toHaveBeenCalled();
  });
});

describe("isDeathMessage", () => {
  it("recognizes vanilla death messages about the NPC only", () => {
    expect(isDeathMessage("Alex was shot by Skeleton", "Alex")).toBe(true);
    expect(isDeathMessage("Alex fell from a high place", "Alex")).toBe(true);
    expect(isDeathMessage("Alex drowned", "Alex")).toBe(true);
    expect(isDeathMessage("Alex blew up", "Alex")).toBe(true);
    expect(isDeathMessage("Alex joined the game", "Alex")).toBe(false);
    expect(isDeathMessage("Alex has made the advancement [Stone Age]", "Alex")).toBe(false);
    expect(isDeathMessage("Alexander was slain by Zombie", "Alex")).toBe(false);
    expect(isDeathMessage("Steve was slain by Zombie", "Alex")).toBe(false);
  });
});
