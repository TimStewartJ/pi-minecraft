import fs from "node:fs";
import path from "node:path";
import type { JsonValue } from "../protocol/types.js";

export interface NpcLogger {
  info(event: string, details?: JsonValue): void;
  error(event: string, details?: JsonValue): void;
}

/** echo: also print each line (off when the launcher draws its own console from the activity feed). */
export function createNpcLogger(agentDir: string, options: { echo?: boolean } = {}): NpcLogger {
  const echo = options.echo ?? true;
  // PI_MINECRAFT_LOG_FILE: a log of its own (the bench gives each run one, so they do not mix into a live NPC's log)
  const logFile = process.env.PI_MINECRAFT_LOG_FILE?.trim() || path.join(agentDir, "logs", "npc.jsonl");
  fs.mkdirSync(path.dirname(logFile), { recursive: true });

  function write(level: "info" | "error", event: string, details?: JsonValue): void {
    const entry = {
      timestamp: new Date().toISOString(),
      level,
      event,
      details,
    };
    fs.appendFileSync(logFile, `${JSON.stringify(entry)}\n`, "utf8");
    if (!echo) return;
    const suffix = details === undefined ? "" : ` ${JSON.stringify(details)}`;
    const line = `[pi-minecraft:${level}] ${event}${suffix}`;
    if (level === "error") {
      console.error(line);
      return;
    }
    console.log(line);
  }

  return {
    info: (event, details) => write("info", event, details),
    error: (event, details) => write("error", event, details),
  };
}
