import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction, NpcStatus } from "../protocol/types.js";
import { NightWatch } from "./night.js";

function setup(options: { streaming?: boolean; status?: Partial<NpcStatus> } = {}) {
  let now = 1_000_000;
  const steered: string[] = [];
  const queued: string[] = [];
  const acts: MinecraftAction[] = [];
  const status: NpcStatus = {
    connected: true,
    spawned: true,
    host: "",
    port: 0,
    username: "Dobby",
    health: 20,
    position: { x: -1150.4, y: 67, z: -140.2 },
    light: { block: 0, sky: 15, now: 4 },
    time: { day: 12_600, dark: true },
    sleeping: false,
    ...options.status,
  };
  const backend = {
    status: () => status,
    observe: async () => ({
      status,
      inventory: [{ name: "minecraft:white_bed", type: 0, count: 1 }],
      players: [{ username: "Dobby" }, { username: "thimble", distance: 24.4, sleeping: true }, { username: "OtherPlayer" }],
      entities: [],
      nearbyBlocks: [],
    }),
    act: async (action: MinecraftAction) => {
      acts.push(action);
      return {
        ok: true,
        action: action.type,
        data: [
          { name: "minecraft:red_bed", position: { x: -1155, y: 67, z: -137 }, distance: 6.2 },
          { name: "minecraft:red_bed", position: { x: -1155, y: 67, z: -136 }, distance: 6.9 },
          { name: "minecraft:blue_bed", position: { x: -1130, y: 64, z: -150 }, distance: 22.1 },
        ],
      };
    },
  } as unknown as MinecraftBackend;
  const watch = new NightWatch({
    backend,
    session: {
      isStreaming: options.streaming ?? false,
      prompt: async (text, opts) => {
        expect(opts?.streamingBehavior).toBe("steer");
        steered.push(text);
      },
    },
    queue: { enqueue: (prompt) => queued.push(prompt) },
    logger: { info: () => {}, error: () => {} },
    now: () => now,
  });
  return { watch, steered, queued, acts, advance: (ms: number) => (now += ms), status };
}

describe("NightWatch", () => {
  it("tells an idle NPC the facts at nightfall: beds near (one per bed), a bed carried, who is online and asleep", async () => {
    const { watch, queued, acts } = setup();
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(acts).toEqual([{ type: "find_block", block: "#beds", radius: 48, count: 8 }]);
    expect(queued).toHaveLength(1);
    const text = queued[0] ?? "";
    expect(text).toContain("[nightfall] It is getting dark (time 12600 of 24000");
    expect(text).toContain("You are at -1151 67 -141, out under the sky, block light 0.");
    expect(text).toContain("Beds within 48 blocks: red bed at -1155 67 -137, 6 blocks away; blue bed at -1130 64 -150, 22 blocks away.");
    expect(text).toContain("You carry 1 white bed.");
    expect(text).toContain("Other players online: thimble (24 blocks away, asleep), OtherPlayer (out of sight).");
    // facts only: no instruction to sleep
    expect(text).not.toMatch(/you should|go to bed|sleep now/i);
  });

  it("hands it to a busy NPC after its current action, says a daytime darkness is a storm, and does not repeat itself", async () => {
    const { watch, steered, queued, advance } = setup({ streaming: true, status: { time: { day: 6_000, dark: true } } });
    await watch.handle({ type: "dusk", timestamp: 0, day: 6_000 });
    await watch.handle({ type: "dusk", timestamp: 0, day: 6_010 });
    expect(queued).toEqual([]);
    expect(steered).toHaveLength(1);
    expect(steered[0]).toContain("[dark] A thunderstorm has made it dark");
    advance(200_000);
    await watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(steered).toHaveLength(2);
  });

  it("says nothing at nightfall when already asleep or dead, and reports getting up only when idle", async () => {
    const asleep = setup({ status: { sleeping: true } });
    await asleep.watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(asleep.queued).toEqual([]);
    const dead = setup({ status: { health: 0 } });
    await dead.watch.handle({ type: "dusk", timestamp: 0, day: 12_600 });
    expect(dead.queued).toEqual([]);

    const idle = setup();
    await idle.watch.handle({ type: "woke", timestamp: 0, day: 30, dark: false });
    expect(idle.queued).toEqual(["[morning] You got out of bed: it is light again (time 30 of 24000)."]);
    await idle.watch.handle({ type: "woke", timestamp: 0, day: 18_000, dark: true });
    expect(idle.queued[1]).toContain("[night] You are out of bed and it is still dark");

    const busy = setup({ streaming: true });
    await busy.watch.handle({ type: "woke", timestamp: 0, day: 30, dark: false });
    expect(busy.steered).toEqual([]);
  });
});
