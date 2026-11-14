import type { AgentSession } from "@earendil-works/pi-coding-agent";
import type { MinecraftBackend } from "../backend/types.js";
import type { DeathInfo, GuardianEvent, MinecraftEvent } from "../protocol/types.js";
import type { NpcLogger } from "./logger.js";
import { type DeathLog, leftAround, SAME_PLACE_BLOCKS } from "./deaths.js";
import { OVERWORLD, spokenName } from "./dimensions.js";

/** The parts of a Pi session the watchdog uses. */
export type WatchdogSession = Pick<AgentSession, "isStreaming" | "abort" | "prompt">;

export interface SurvivalWatchdogOptions {
  suspendPrompts?: (() => void) | undefined;
  resumePrompts?: (() => void) | undefined;
  clearPrompts?: (() => void) | undefined;
  /** How long after respawning Pi hears about its death (the client settles first). */
  respawnSettleMs?: number | undefined;
  /** Releases the death hold even if no respawn is seen (auto-respawn off, or the event was missed). */
  deathHoldMs?: number | undefined;
  /** At most one fight report per this many ms: a long chase is several short escapes in a row. */
  reportIntervalMs?: number | undefined;
  abortTimeoutMs?: number | undefined;
  /** Where its deaths are kept (across restarts); each death is recorded and the death notice says how many were near. */
  deaths?: DeathLog | undefined;
  /** Hands a report to the agent's inbox (a notice); without it, reports go to the session directly. */
  enqueue?: ((text: string, kind: string) => void) | undefined;
}

/**
 * Keeps Pi informed about the body's survival. The fighting is done by the mod's combat reflex (the guardian), which
 * reacts every game tick; this layer works at Pi's pace:
 * - while the guardian has the body, chat prompts wait (Pi's actions already wait in the backend);
 * - when a fight ends in a way Pi should know about (it ran or pillared up, or is badly hurt) and no interrupted tool
 *   result told Pi already, Pi gets a short report;
 * - on death: stop, drop stale prompts, and once respawned tell Pi what happened (the death message is held back from
 *   chat so Pi hears it once).
 */
export class SurvivalWatchdog {
  private readonly holds = new Set<string>();
  private dead = false;
  private deathMessage: string | undefined;
  /** Armor points and shield while last alive. */
  private worn: { armor: number; shield: boolean } | undefined;
  private deathTimer: NodeJS.Timeout | undefined;
  private lastReportAt = 0;
  /** The current engagement interrupted one of Pi's actions: the tool result carries the report. */
  private interruptedTool = false;
  private reason: string | undefined;
  /** When it died, and what the combat reflex said at the end (recorded once it is back). */
  private diedAt: number | undefined;
  private diedSummary: string | undefined;

  constructor(
    private readonly backend: MinecraftBackend,
    private readonly session: WatchdogSession,
    private readonly logger: NpcLogger,
    private readonly options: SurvivalWatchdogOptions = {},
  ) {}

  stop(): void {
    if (this.deathTimer) clearTimeout(this.deathTimer);
    this.deathTimer = undefined;
    this.holds.clear();
    this.options.resumePrompts?.();
  }

  /** Whether a chat event is the NPC's own death message, which the watchdog reports itself (not forwarded to Pi). */
  isOwnDeathMessage(event: MinecraftEvent): boolean {
    if (event.type !== "chat" || event.kind !== "system") return false;
    const name = this.backend.status().username;
    return name !== undefined && isDeathMessage(event.message, name);
  }

  handleEvent(event: MinecraftEvent): void {
    switch (event.type) {
      case "guardian_started":
        this.logger.info("guardian_started", { kind: event.kind, reason: event.reason, interrupted: event.interrupted ?? null });
        this.interruptedTool = event.interrupted !== undefined && event.interrupted !== "follow_player";
        this.reason = event.reason;
        this.hold("guardian");
        return;
      case "guardian_ended":
        this.logger.info("guardian_ended", { kind: event.kind, outcome: event.outcome, summary: event.summary, seconds: event.seconds ?? null });
        this.release("guardian");
        if (event.outcome === "died") this.diedSummary = event.summary;
        if (!this.dead && event.outcome !== "died" && this.shouldReport(event)) void this.report(event);
        this.interruptedTool = false;
        return;
      case "chat":
        if (this.isOwnDeathMessage(event)) this.deathMessage = event.message;
        return;
      case "health":
        // what it wore while alive (at death the armor is already on the ground; after respawning, before the report,
        // the body is bare: Dobby 11-13 died in iron armor 15/20 and was told 0)
        if (event.health > 0 && !this.dead) this.worn = this.backend.status().protection;
        return;
      case "death":
        this.onDeath();
        return;
      case "respawned":
        if (this.dead) this.scheduleRespawnReport(this.options.respawnSettleMs ?? 2_000);
        return;
      default:
    }
  }

  private shouldReport(event: Extract<GuardianEvent, { type: "guardian_ended" }>): boolean {
    if (event.kind !== "fight") return false;
    const notable = !["won", "clear"].includes(event.outcome) || (event.health ?? 20) <= 10;
    if (!notable) return false;
    // Pi is waiting on a tool the fight interrupted: that result says how it went
    if (this.interruptedTool && this.session.isStreaming) return false;
    return Date.now() - this.lastReportAt >= (this.options.reportIntervalMs ?? 30_000);
  }

  private async report(event: Extract<GuardianEvent, { type: "guardian_ended" }>): Promise<void> {
    this.lastReportAt = Date.now();
    const reason = event.reason ?? this.reason;
    const why = reason ? ` (${reason})` : "";
    await this.prompt(`[survival] Your combat reflex handled a fight${why}: ${event.summary}.`, "survival_report_sent");
  }

  private onDeath(): void {
    if (this.dead) return;
    this.dead = true;
    this.diedAt = Date.now();
    this.logger.info("survival_death");
    this.hold("death");
    this.options.clearPrompts?.();
    void this.stopPi();
    // if no respawn is seen, still let Pi carry on eventually
    this.scheduleRespawnReport(this.options.deathHoldMs ?? 30_000);
  }

  private scheduleRespawnReport(ms: number): void {
    if (this.deathTimer) clearTimeout(this.deathTimer);
    this.deathTimer = setTimeout(() => {
      this.deathTimer = undefined;
      if (!this.dead) return;
      this.dead = false;
      const message = this.deathMessage;
      const cause = message ? ` (${message})` : "";
      this.deathMessage = undefined;
      this.release("death");
      const status = this.backend.status();
      const position = status.position;
      // the dimension when it is not the obvious one (died elsewhere, or came back to life outside the overworld)
      const dimension = status.dimension && (status.dimension !== OVERWORLD || (status.lastDeath && status.lastDeath.dimension !== status.dimension)) ? ` in ${spokenName(status.dimension)}` : "";
      const where = position ? ` at ${Math.round(position.x)} ${Math.round(position.y)} ${Math.round(position.z)}${dimension}` : "";
      const worn = this.worn ? ` You wore armor worth ${this.worn.armor} of 20 points${this.worn.shield ? " and held a shield" : ""}.` : "";
      const deaths = this.options.deaths;
      let again = "";
      if (deaths) {
        const spot = status.lastDeath;
        deaths.add({
          at: this.diedAt ?? Date.now(),
          cause: message,
          position: spot?.position,
          dimension: spot?.dimension,
          left: leftAround(this.diedSummary),
          respawn: position,
          respawnDimension: status.dimension,
        });
        const near = deaths.countNear(spot?.position, spot?.dimension);
        if (near >= 2) again = ` That is ${near} deaths within ${SAME_PLACE_BLOCKS} blocks of that spot in the last 24 h.`;
      }
      this.diedAt = undefined;
      this.diedSummary = undefined;
      void this.prompt(`[survival] You died${cause} and respawned${where}.${worn} ${describeDeathSpot(status.lastDeath)}${again}`, "survival_death_reported");
    }, ms);
    this.deathTimer.unref?.();
  }

  /** Stops the body's current action and Pi's turn (both are out of date after a death). */
  private async stopPi(): Promise<void> {
    try {
      await this.backend.act({ type: "cancel" });
    } catch (error) {
      this.logger.error("survival_cancel_failed", { message: errorMessage(error) });
    }
    if (!this.session.isStreaming) return;
    const result = await Promise.race([
      this.session.abort().then(
        () => "aborted" as const,
        (error: unknown) => errorMessage(error),
      ),
      new Promise<"timeout">((resolve) => setTimeout(() => resolve("timeout"), this.options.abortTimeoutMs ?? 5_000)),
    ]);
    if (result === "aborted") this.logger.info("survival_aborted_pi_turn");
    else this.logger.error("survival_abort_failed", { message: result });
  }

  private async prompt(text: string, logEvent: string): Promise<void> {
    // through the inbox when there is one: a turn it starts at the same moment (Pi refusing a second prompt) cannot drop
    // it (2026-11-13 nether-from-scratch-2: the death report was lost to a chat line that started a turn first)
    if (this.options.enqueue) {
      this.options.enqueue(text, logEvent);
      this.logger.info(logEvent, { text });
      return;
    }
    try {
      const options = this.session.isStreaming ? { expandPromptTemplates: false, streamingBehavior: "steer" as const } : { expandPromptTemplates: false };
      await this.session.prompt(text, options);
      this.logger.info(logEvent, { text });
    } catch (error) {
      this.logger.error("survival_prompt_failed", { message: errorMessage(error) });
    }
  }

  private hold(reason: string): void {
    const wasHeld = this.holds.size > 0;
    this.holds.add(reason);
    if (!wasHeld) this.options.suspendPrompts?.();
  }

  private release(reason: string): void {
    if (!this.holds.delete(reason)) return;
    if (this.holds.size === 0) this.options.resumePrompts?.();
  }
}

/** Where the NPC died and how long its things last there, for the death report. */
export function describeDeathSpot(death: DeathInfo | undefined): string {
  const lifetime = "dropped items vanish about 5 minutes after the death (while someone is near enough to keep the spot loaded)";
  if (!death) return `What you carried was dropped where you died; ${lifetime}.`;
  const { x, y, z } = death.position;
  const dimension = death.dimension === "minecraft:overworld" ? "" : ` in ${death.dimension.replace("minecraft:", "")}`;
  const away = death.distance !== undefined ? `, ${death.distance} blocks from here` : "";
  const left = death.itemsLastAtLeastSeconds !== undefined ? ` (at least ${Math.floor(death.itemsLastAtLeastSeconds / 60)} min ${death.itemsLastAtLeastSeconds % 60} s left)` : "";
  return `What you carried was dropped where you died: ${x} ${y} ${z}${dimension}${away}; ${lifetime}${left}. minecraft_pick_up_items with that spot collects them.`;
}

const DEATH_PHRASES = [
  "was ",
  "were ",
  "died",
  "drowned",
  "blew up",
  "burned",
  "fell ",
  "hit the ground",
  "went up in flames",
  "went off with a bang",
  "walked into",
  "tried to swim",
  "froze to death",
  "starved",
  "suffocated",
  "withered away",
  "experienced kinetic energy",
  "discovered the floor",
  "didn't want to live",
  "left the confines",
];

/** Vanilla death messages start with the player's name and one of a few phrases ("Alex was slain by Zombie"). */
export function isDeathMessage(message: string, name: string): boolean {
  if (!message.startsWith(`${name} `)) return false;
  const rest = message.slice(name.length + 1);
  if (/^(joined|left) the game|^has (made|completed|reached)/.test(rest)) return false;
  return DEATH_PHRASES.some((phrase) => rest.startsWith(phrase));
}

function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
