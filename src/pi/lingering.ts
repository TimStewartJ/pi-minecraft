import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftEvent, Observation } from "../protocol/types.js";

const HOSTILE_RADIUS_BLOCKS = 48;
const LINGERING_AFTER_MS = 15 * 60_000;
const UNSEEN_MS = 3 * 60_000;
/** The existing observation API returns at most this many client-tracked entities, nearest first. */
const MAX_OBSERVED_ENTITIES = 128;

interface Sighting {
  kind: string;
  firstSeen: number;
  lastSeen: number;
}

/** Tracks repeated sightings, not what a mob did between observations. Only a short fact reaches the model. */
export class LingeringHostiles {
  private readonly sightings = new Map<string | number, Sighting>();
  private pending: Promise<Observation> | undefined;

  constructor(private readonly backend: Pick<MinecraftBackend, "observe">, private readonly now: () => number = Date.now) {}

  /** Reuses the runner's periodic inventory observation; no separate poll or new endpoint. */
  observe(): Promise<Observation> {
    if (this.pending) return this.pending;
    const pending = this.backend
      .observe({ maxBlocks: 0, maxEntities: MAX_OBSERVED_ENTITIES, maxPlayers: 0 })
      .then((observation) => {
        // A snapshot still in flight across a death or crossing must not seed the new history.
        if (this.pending === pending) this.record(observation);
        return observation;
      })
      .finally(() => {
        if (this.pending === pending) this.pending = undefined;
      });
    this.pending = pending;
    return pending;
  }

  handleEvent(event: MinecraftEvent): void {
    if (event.type === "death" || event.type === "respawned" || event.type === "dimension" || event.type === "disconnected") {
      this.sightings.clear();
      this.pending = undefined;
    }
  }

  private record({ status, entities }: Observation): void {
    if (!status.spawned || (status.health ?? 1) <= 0) {
      this.sightings.clear();
      return;
    }
    const position = status.position;
    if (!position) return;
    const now = this.now();
    this.expire(now);
    for (const entity of entities) {
      if (entity.type !== "hostile" || !entity.position || !entity.name) continue;
      const id = entity.uuid ?? entity.id;
      const distance = Math.hypot(entity.position.x - position.x, entity.position.z - position.z);
      // The observation's radius limits blocks, not entities. Seeing a mob outside the radius breaks the streak.
      if (distance > HOSTILE_RADIUS_BLOCKS) {
        this.sightings.delete(id);
        continue;
      }
      const kind = entity.name.replace(/^minecraft:/, "");
      const seen = this.sightings.get(id);
      if (seen?.kind === kind) seen.lastSeen = now;
      else this.sightings.set(id, { kind, firstSeen: now, lastSeen: now });
    }
  }

  private expire(now: number): void {
    for (const [id, seen] of this.sightings) {
      if (now - seen.lastSeen >= UNSEEN_MS) this.sightings.delete(id);
    }
  }

  describe(): string | undefined {
    this.expire(this.now());
    const groups = new Map<string, { count: number; shortestSpan: number }>();
    for (const { kind, firstSeen, lastSeen } of this.sightings.values()) {
      const span = lastSeen - firstSeen;
      if (span < LINGERING_AFTER_MS) continue;
      const group = groups.get(kind);
      if (group) {
        group.count++;
        group.shortestSpan = Math.min(group.shortestSpan, span);
      } else {
        groups.set(kind, { count: 1, shortestSpan: span });
      }
    }
    if (groups.size === 0) return undefined;
    const described = [...groups].map(([kind, { count, shortestSpan }]) => `${count} ${kind} (sightings span at least ${duration(shortestSpan)})`);
    return `Hostile mobs repeatedly seen within ${HOSTILE_RADIUS_BLOCKS} blocks horizontally: ${described.join(", ")}.`;
  }
}

function duration(ms: number): string {
  const minutes = Math.floor(ms / 60_000);
  return minutes < 120 ? `${minutes} min` : `${Math.floor(minutes / 6) / 10} h`;
}
