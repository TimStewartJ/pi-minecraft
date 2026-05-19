import fs from "node:fs";
import path from "node:path";
import type { JsonValue } from "../protocol/types.js";

export interface NpcLogger {
  info(event: string, details?: JsonValue): void;
  error(event: string, details?: JsonValue): void;
}

export function createNpcLogger(agentDir: string): NpcLogger {
  const logDir = path.join(agentDir, "logs");
  const logFile = path.join(logDir, "npc.jsonl");
  fs.mkdirSync(logDir, { recursive: true });

  function write(level: "info" | "error", event: string, details?: JsonValue): void {
    const entry = {
      timestamp: new Date().toISOString(),
      level,
      event,
      details,
    };
    fs.appendFileSync(logFile, `${JSON.stringify(entry)}\n`, "utf8");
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
