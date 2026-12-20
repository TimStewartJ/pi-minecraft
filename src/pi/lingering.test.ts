import { describe, expect, it, vi } from "vitest";
import type { MinecraftEvent, Observation, SerializedEntity } from "../protocol/types.js";
import { LingeringHostiles } from "./lingering.js";

const MINUTE = 60_000;
const here = { x: 100, y: 64, z: -100 };
const roamer: SerializedEntity = { id: 1, uuid: "roamer-1", name: "minecraft:test_roamer", type: "hostile", position: here };
const oneRoamer = (span: string) => `Hostile mobs repeatedly seen within 48 blocks horizontally: 1 test_roamer (sightings span at least ${span}).`;

function setup() {
  let now = 1_000_000;
  const snapshot: Observation = {
    status: { connected: true, spawned: true, host: "", port: 0, health: 20, position: here },
    inventory: [],
    players: [],
    entities: [],
    nearbyBlocks: [],
  };
  const observe = vi.fn(async () => snapshot);
  const tracker = new LingeringHostiles({ observe }, () => now);
  const advance = (minutes: number) => (now += minutes * MINUTE);
  const sample = async (minutes: number, entities: SerializedEntity[]) => {
    advance(minutes);
    snapshot.entities = entities;
    await tracker.observe();
  };
  const keepSeeing = async (minutes: number, entities: SerializedEntity[]) => {
    for (let i = 0; i < minutes; i++) await sample(1, entities);
  };
  return { tracker, observe, snapshot, advance, sample, keepSeeing };
}

describe("LingeringHostiles", () => {
  it("uses the existing observation and says nothing on arrival or before 15 min of sightings", async () => {
    const { tracker, observe, sample, keepSeeing } = setup();
    await sample(0, [roamer]);
    expect(observe).toHaveBeenCalledExactlyOnceWith({ maxBlocks: 0, maxEntities: 128, maxPlayers: 0 });
    expect(tracker.describe()).toBeUndefined();
    await keepSeeing(14, [roamer]);
    expect(tracker.describe()).toBeUndefined();
    await sample(1, [roamer]);
    expect(tracker.describe()).toBe(oneRoamer("15 min"));
  });

  it("groups the same kind and reports only a span supported for every mob counted", async () => {
    const { tracker, sample, keepSeeing } = setup();
    const others: SerializedEntity[] = Array.from({ length: 5 }, (_, i) => ({
      ...roamer, id: i + 2, uuid: undefined,
    }));
    const sentry = { ...roamer, id: 7, uuid: "sentry-1", name: "minecraft:test_sentry" };
    const group = [roamer, ...others];
    await sample(0, [roamer]);
    await keepSeeing(4, [roamer]);
    await sample(1, group);
    await keepSeeing(331, group);
    await sample(1, [...group, sentry]);
    await keepSeeing(40, [...group, sentry]);
    expect(tracker.describe()).toBe(
      "Hostile mobs repeatedly seen within 48 blocks horizontally: 6 test_roamer (sightings span at least 6.2 h), 1 test_sentry (sightings span at least 40 min).",
    );
  });

  it("keeps history through brief occlusion, but expires it after three minutes unseen", async () => {
    const { tracker, sample, keepSeeing, advance } = setup();
    await sample(0, [roamer]);
    await keepSeeing(14, [roamer]);
    await sample(1, []);
    expect(tracker.describe()).toBeUndefined(); // time unseen does not turn 14 minutes of sightings into 15
    await sample(1, [{ ...roamer, id: 9 }]); // UUID is stable even if the numeric id changes
    expect(tracker.describe()).toBe(oneRoamer("16 min"));
    await sample(1, []);
    expect(tracker.describe()).toBe(oneRoamer("16 min"));
    advance(2); // even if no fresh observation was available
    expect(tracker.describe()).toBeUndefined();
    await sample(0, [roamer]);
    expect(tracker.describe()).toBeUndefined();
  });

  it("starts a new history if the same mob returns after the unseen window", async () => {
    const { tracker, sample, keepSeeing } = setup();
    await sample(0, [roamer]);
    await keepSeeing(15, [roamer]);
    await sample(3, [roamer]);
    expect(tracker.describe()).toBeUndefined();
  });

  it("uses horizontal distance from the NPC, ignoring non-hostile mobs", async () => {
    const { tracker, sample, keepSeeing } = setup();
    const high = { ...roamer, position: { ...here, x: here.x + 48, y: here.y + 80 }, distance: 93 };
    const outside = { ...roamer, id: 2, uuid: "other-2", position: { ...here, x: here.x + 40, z: here.z + 40 } };
    const passive = { ...roamer, id: 3, uuid: "other-3", type: "passive" };
    await sample(0, [high, outside, passive]);
    await keepSeeing(15, [high, outside, passive]);
    expect(tracker.describe()).toBe(oneRoamer("15 min"));
    await sample(1, [{ ...outside, uuid: high.uuid }]); // positively seen leaving the radius, not just absent
    expect(tracker.describe()).toBeUndefined();
  });

  it.each([
    { type: "death", timestamp: 0 },
    { type: "respawned", timestamp: 0 },
    { type: "dimension", timestamp: 0, from: "minecraft:overworld", to: "test:other_dimension" },
    { type: "disconnected", timestamp: 0 },
  ] satisfies MinecraftEvent[])("resets the sightings on $type", async (event) => {
    const { tracker, sample, keepSeeing } = setup();
    await sample(0, [roamer]);
    await keepSeeing(15, [roamer]);
    expect(tracker.describe()).toBe(oneRoamer("15 min"));
    tracker.handleEvent(event);
    expect(tracker.describe()).toBeUndefined();
    await sample(1, [roamer]);
    expect(tracker.describe()).toBeUndefined();
  });

  it("does not seed new history with an observation still in flight across respawn", async () => {
    const { tracker, observe, snapshot, sample, keepSeeing } = setup();
    const old = Promise.withResolvers<Observation>();
    observe.mockReturnValueOnce(old.promise);
    const inFlight = tracker.observe();
    expect(tracker.observe()).toBe(inFlight);
    tracker.handleEvent({ type: "respawned", timestamp: 0 });
    old.resolve({ ...snapshot, entities: [roamer] });
    await inFlight;
    await sample(1, [roamer]);
    await keepSeeing(14, [roamer]);
    expect(tracker.describe()).toBeUndefined(); // only 14 minutes in the new life
    await sample(1, [roamer]);
    expect(tracker.describe()).toBe(oneRoamer("15 min"));
  });
});
