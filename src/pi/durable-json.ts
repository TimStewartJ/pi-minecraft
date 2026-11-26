import { closeSync, existsSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, writeSync } from "node:fs";
import path from "node:path";

/**
 * JSON files that survive a hard crash of the PC. A plain write-then-rename can leave the file empty or garbage after
 * an OS crash (2026-11-26: a bluescreen emptied the live NPC's goals), so each write is flushed to disk before the
 * rename, and the previous good version is kept as `<file>.bak` for the reader to fall back on.
 */

const backup = (file: string) => `${file}.bak`;

function writeFlushed(file: string, text: string): void {
  const fd = openSync(file, "w");
  try {
    const bytes = Buffer.from(text, "utf8");
    let written = 0;
    while (written < bytes.length) written += writeSync(fd, bytes, written, bytes.length - written);
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
}

function parsed(file: string): { ok: true; text: string; value: unknown } | { ok: false } {
  try {
    const text = readFileSync(file, "utf8");
    return { ok: true, text, value: JSON.parse(text) };
  } catch {
    return { ok: false };
  }
}

/** Writes `data` as pretty JSON, flushed to disk, keeping the file's current version (if readable) as `<file>.bak`. */
export function writeJsonDurable(file: string, data: unknown): void {
  mkdirSync(path.dirname(file), { recursive: true });
  const temp = `${file}.tmp`;
  writeFlushed(temp, `${JSON.stringify(data, null, 2)}\n`);
  // Windows cannot fsync a directory, so the rename itself is left to the file system's journal.
  const current = existsSync(file) ? parsed(file) : { ok: false as const };
  if (current.ok) writeFlushed(backup(file), current.text);
  renameSync(temp, file);
}

/**
 * Reads a JSON file written by writeJsonDurable. When the file is missing or unreadable (empty, cut short, NUL bytes)
 * it falls back to `<file>.bak` and says so through `onFallback` (by default the runner log). Undefined when neither
 * can be read; never throws.
 */
export function readJsonDurable<T = unknown>(file: string, onFallback: (message: string) => void = (message) => console.warn(message)): T | undefined {
  const exists = existsSync(file);
  if (exists) {
    const main = parsed(file);
    if (main.ok) return main.value as T;
  }
  const bak = existsSync(backup(file)) ? parsed(backup(file)) : { ok: false as const };
  const why = exists ? "was unreadable (empty or corrupt)" : "was missing";
  if (bak.ok) {
    onFallback(`[durable-json] ${file} ${why}; loaded the previous save from ${backup(file)}`);
    return bak.value as T;
  }
  if (exists) onFallback(`[durable-json] ${file} ${why} and no readable ${backup(file)}; starting empty`);
  return undefined;
}
