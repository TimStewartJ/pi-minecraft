import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftEvent, Observation, Vec3Like } from "../protocol/types.js";

/**
 * Patrols appear 24-48 blocks from a player on each axis, so up to 68 away: with a 48-block limit, two pillagers on Dobby's
 * castle 52 and 56 blocks off went unreported (2026-12-22).
 */
const HOSTILE_RADIUS_BLOCKS = 72;
/**
 * Mobs further below the NPC than this are left out: for a day the notices named one drowned 58 blocks down in a cave
 * (2026-12-21). Those above always count: they may be on the roof.
 */
const MAX_BLOCKS_BELOW = 32;
const LINGERING_AFTER_MS = 15 * 60_000;
const UNSEEN_MS = 3 * 60_000;
/** The existing observation API returns at most this many client-tracked entities, nearest first. */
const MAX_OBSERVED_ENTITIES = 128;

interface Sighting {
  kind: string;
  firstSeen: number;
  lastSeen: number;
  position: Vec3Like;
}

/** Tracks repeated sightings, not what a mob did between observations. Only a short fact reaches the model. */
export class LingeringHostiles {
  private readonly sightings = new Map<string | number, Sighting>();
  private pending: Promise<Observation> | undefined;
  private here: Vec3Like | undefined;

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
    this.here = position;
    const now = this.now();
    this.expire(now);
    for (const entity of entities) {
      if (entity.type !== "hostile" || !entity.position || !entity.name) continue;
      const id = entity.uuid ?? entity.id;
      const distance = Math.hypot(entity.position.x - position.x, entity.position.z - position.z);
      // The observation's radius limits blocks, not entities. Seeing a mob out of range breaks the streak.
      if (distance > HOSTILE_RADIUS_BLOCKS || position.y - entity.position.y > MAX_BLOCKS_BELOW) {
        this.sightings.delete(id);
        continue;
      }
      const kind = entity.name.replace(/^minecraft:/, "");
      const seen = this.sightings.get(id);
      if (seen?.kind === kind) Object.assign(seen, { lastSeen: now, position: entity.position });
      else this.sightings.set(id, { kind, firstSeen: now, lastSeen: now, position: entity.position });
    }
  }

  private expire(now: number): void {
    for (const [id, seen] of this.sightings) {
      if (now - seen.lastSeen >= UNSEEN_MS) this.sightings.delete(id);
    }
  }

  describe(): string | undefined {
    this.expire(this.now());
    const here = this.here;
    if (!here) return undefined;
    const groups = new Map<string, { count: number; shortestSpan: number; nearest: Vec3Like }>();
    for (const { kind, firstSeen, lastSeen, position } of this.sightings.values()) {
      const span = lastSeen - firstSeen;
      if (span < LINGERING_AFTER_MS) continue;
      const group = groups.get(kind);
      if (group) {
        group.count++;
        group.shortestSpan = Math.min(group.shortestSpan, span);
        if (away(position, here) < away(group.nearest, here)) group.nearest = position;
      } else {
        groups.set(kind, { count: 1, shortestSpan: span, nearest: position });
      }
    }
    if (groups.size === 0) return undefined;
    const described = [...groups].map(([kind, { count, shortestSpan, nearest }]) => `${count} ${kind} (sightings span at least ${duration(shortestSpan)}; ${count > 1 ? "nearest " : ""}last seen at ${place(nearest)}, ${height(nearest.y - here.y)})`);
    return `Hostile mobs repeatedly seen within ${HOSTILE_RADIUS_BLOCKS} blocks horizontally: ${described.join(", ")}.`;
  }
}

function away(a: Vec3Like, b: Vec3Like): number {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

function place({ x, y, z }: Vec3Like): string {
  return `${Math.floor(x)} ${Math.floor(y)} ${Math.floor(z)}`;
}

function height(dy: number): string {
  const blocks = Math.round(Math.abs(dy));
  return blocks === 0 ? "level with you" : `${blocks} ${blocks === 1 ? "block" : "blocks"} ${dy > 0 ? "above" : "below"} you`;
}

function duration(ms: number): string {
  const minutes = Math.floor(ms / 60_000);
  return minutes < 120 ? `${minutes} min` : `${Math.floor(minutes / 6) / 10} h`;
}
