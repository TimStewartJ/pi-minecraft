import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";

export const MAX_NOTES = 40;
export const MAX_KEY_LENGTH = 40;
export const MAX_NOTE_LENGTH = 500;

export interface MemoryNote {
  text: string;
  /** ISO time of the last change. */
  updated: string;
}

/**
 * The NPC's notes to itself, kept in a JSON file so they survive restarts: where home is, what is in which chest,
 * jobs in progress, what players like. The agent writes them with a tool; the runner puts them in the system prompt
 * of every new session. Small by design (a notebook, not a transcript).
 */
export class NpcMemory {
  private notes: Record<string, MemoryNote> = {};

  constructor(
    readonly file: string,
    private readonly now: () => Date = () => new Date(),
  ) {
    try {
      const raw = JSON.parse(readFileSync(file, "utf8")) as { notes?: Record<string, MemoryNote> };
      for (const [key, note] of Object.entries(raw.notes ?? {})) {
        if (typeof note?.text === "string") this.notes[key] = { text: note.text, updated: String(note.updated ?? "") };
      }
    } catch {
      // no notes yet (or an unreadable file: start afresh rather than refuse to run)
    }
  }

  list(): Array<{ key: string } & MemoryNote> {
    return Object.entries(this.notes)
      .map(([key, note]) => ({ key, ...note }))
      .sort((a, b) => a.key.localeCompare(b.key));
  }

  /** Notes that mention a position (three whole numbers, "x y z" or "x, y, z") within `radius` blocks of `at`. */
  near(at: { x: number; y: number; z: number }, radius = 1): Array<{ key: string } & MemoryNote> {
    return this.list().filter((note) => {
      for (const match of note.text.matchAll(/(-?\d+)[ ,]+(-?\d+)[ ,]+(-?\d+)/g)) {
        const [x, y, z] = [Number(match[1]), Number(match[2]), Number(match[3])];
        if (Math.abs(x - at.x) <= radius && Math.abs(y - at.y) <= radius && Math.abs(z - at.z) <= radius) return true;
      }
      return false;
    });
  }

  /** Sets a note (an empty text deletes it). Throws with a reason the agent can act on. */
  set(rawKey: string, rawText: string): "saved" | "deleted" | "unchanged" {
    const key = normalizeKey(rawKey);
    if (!key) throw new Error("the key must have letters or numbers, for example home or chest_kitchen");
    if (key.length > MAX_KEY_LENGTH) throw new Error(`keys are at most ${MAX_KEY_LENGTH} characters`);
    const text = rawText.replace(/\s+/g, " ").trim();
    if (!text) {
      if (!(key in this.notes)) return "unchanged";
      delete this.notes[key];
      this.save();
      return "deleted";
    }
    if (text.length > MAX_NOTE_LENGTH) throw new Error(`a note is at most ${MAX_NOTE_LENGTH} characters and this one has ${text.length}; split it or keep only what matters`);
    if (!(key in this.notes) && Object.keys(this.notes).length >= MAX_NOTES) {
      throw new Error(`the notebook is full (${MAX_NOTES} notes): delete or merge stale notes first`);
    }
    if (this.notes[key]?.text === text) return "unchanged";
    this.notes[key] = { text, updated: this.now().toISOString() };
    this.save();
    return "saved";
  }

  /** The notes as lines for a prompt, or a line saying there are none; the last line says how much room is left. */
  render(): string {
    return this.renderLines(() => true);
  }

  /** The notebook for a session's system prompt: as render(), and remembered as what the session was shown. */
  renderForPrompt(): string {
    this.shown = new Map(this.list().map((note) => [note.key, note.text]));
    return this.render();
  }

  /**
   * The notebook after a change: every note's key and length, the text only of notes that differ from what the
   * session's system prompt showed (the rest are there already). Without a prompt rendered, every note in full.
   */
  renderChanges(): string {
    const shown = this.shown;
    return this.renderLines((note) => shown?.get(note.key) !== note.text);
  }

  /** The notes as rendered into the current session's system prompt (renderForPrompt), by key. */
  private shown: Map<string, string> | undefined;

  private renderLines(full: (note: { key: string } & MemoryNote) => boolean): string {
    const notes = this.list();
    if (notes.length === 0) return `(no notes yet; room for ${MAX_NOTES} notes of up to ${MAX_NOTE_LENGTH} characters each)`;
    const lines = notes.map(
      (note) =>
        `- ${note.key} (${note.updated.slice(0, 16).replace("T", " ")}, ${note.text.length}/${MAX_NOTE_LENGTH} characters): ${full(note) ? note.text : "as in your instructions"}`,
    );
    lines.push(`(${notes.length} of ${MAX_NOTES} notes used; a note holds up to ${MAX_NOTE_LENGTH} characters)`);
    return lines.join("\n");
  }

  private save(): void {
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify({ notes: this.notes }, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

export function normalizeKey(key: string): string {
  return key
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "_")
    .replace(/^_+|_+$/g, "");
}
