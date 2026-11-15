import { mkdirSync, readdirSync, statSync, writeFileSync, existsSync } from "node:fs";
import path from "node:path";

/** File types the mod reads as schematics. */
export const SCHEMATIC_EXTENSIONS = [".schem", ".schematic", ".nbt", ".litematic"] as const;
/** Largest schematic downloaded. */
export const MAX_SCHEMATIC_BYTES = 16 * 1024 * 1024;

export type SchematicFile = { name: string; bytes: number; modified: string };

type Fetch = (url: string, init?: { signal?: AbortSignal }) => Promise<{ ok: boolean; status: number; arrayBuffer(): Promise<ArrayBuffer>; headers: { get(name: string): string | null } }>;

function isSchematic(file: string): boolean {
  const lower = file.toLowerCase();
  return SCHEMATIC_EXTENSIONS.some((ext) => lower.endsWith(ext));
}

/**
 * The schematic files the NPC can read: a folder (by default `<agent dir>/schematics`) where a player puts them, and
 * links a player gives, downloaded into it. Names resolve to absolute paths for the mod, which reads the files itself.
 */
export class SchematicLibrary {
  constructor(
    readonly dir: string,
    private readonly fetcher: Fetch = globalThis.fetch as unknown as Fetch,
  ) {}

  /** Schematic files in the folder and its subfolders (names relative to it), newest first. */
  list(): SchematicFile[] {
    const found: SchematicFile[] = [];
    const walk = (dir: string, depth: number) => {
      let entries: string[];
      try {
        entries = readdirSync(dir);
      } catch {
        return;
      }
      for (const entry of entries) {
        const full = path.join(dir, entry);
        let stat;
        try {
          stat = statSync(full);
        } catch {
          continue;
        }
        if (stat.isDirectory() && depth < 3) walk(full, depth + 1);
        else if (stat.isFile() && isSchematic(entry)) {
          found.push({ name: path.relative(this.dir, full).split(path.sep).join("/"), bytes: stat.size, modified: stat.mtime.toISOString().slice(0, 16).replace("T", " ") });
        }
        if (found.length >= 500) return;
      }
    };
    walk(this.dir, 0);
    return found.sort((a, b) => b.modified.localeCompare(a.modified));
  }

  /**
   * The absolute path of a schematic: a name in the folder (with or without its extension, any case), or a path to a
   * schematic file elsewhere. Throws saying what the folder holds when there is no such file.
   */
  resolve(name: string): string {
    const given = name.trim();
    if (!given) throw new Error("Name a schematic file.");
    if (path.isAbsolute(given)) {
      if (!isSchematic(given)) throw new Error(`${given} is not a schematic file (${SCHEMATIC_EXTENSIONS.join(", ")}).`);
      if (!existsSync(given)) throw new Error(`No file ${given}.`);
      return given;
    }
    const files = this.list();
    const wanted = given.replace(/\\/g, "/").toLowerCase();
    const match =
      files.find((file) => file.name.toLowerCase() === wanted) ??
      files.find((file) => file.name.toLowerCase().replace(/\.[^.]+$/, "") === wanted) ??
      files.find((file) => path.posix.basename(file.name).toLowerCase() === path.posix.basename(wanted)) ??
      files.find((file) => path.posix.basename(file.name).toLowerCase().replace(/\.[^.]+$/, "") === path.posix.basename(wanted));
    if (!match) {
      const names = files.slice(0, 20).map((file) => file.name);
      throw new Error(`No schematic ${given} in ${this.dir}. ${names.length ? `It holds: ${names.join(", ")}.` : "It holds no schematic files."}`);
    }
    return path.join(this.dir, ...match.name.split("/"));
  }

  /** Downloads a schematic from an http(s) link into the folder; returns its name there. */
  async download(url: string, signal?: AbortSignal): Promise<string> {
    let parsed: URL;
    try {
      parsed = new URL(url);
    } catch {
      throw new Error(`Not a link: ${url}`);
    }
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") throw new Error("Only http and https links are downloaded.");
    const response = await this.fetcher(parsed.toString(), signal ? { signal } : {});
    if (!response.ok) throw new Error(`The link answered ${response.status}.`);
    const length = Number(response.headers.get("content-length") ?? 0);
    if (length > MAX_SCHEMATIC_BYTES) throw new Error(`The file is ${length} bytes; at most ${MAX_SCHEMATIC_BYTES}.`);
    const bytes = Buffer.from(await response.arrayBuffer());
    if (bytes.length > MAX_SCHEMATIC_BYTES) throw new Error(`The file is ${bytes.length} bytes; at most ${MAX_SCHEMATIC_BYTES}.`);
    // gzip (how schematics are saved) or a bare NBT compound
    if (!(bytes[0] === 0x1f && bytes[1] === 0x8b) && bytes[0] !== 0x0a) throw new Error("The link does not hold a schematic (no NBT data).");
    const disposition = response.headers.get("content-disposition") ?? "";
    const fromHeader = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition)?.[1];
    let file = decodeURIComponent(fromHeader ?? path.posix.basename(parsed.pathname) ?? "").replace(/[^A-Za-z0-9._ -]/g, "_").trim();
    if (!isSchematic(file)) file = `${file.replace(/\.[^.]*$/, "") || "download"}.schem`;
    mkdirSync(this.dir, { recursive: true });
    let name = file;
    for (let n = 2; existsSync(path.join(this.dir, name)); n++) name = file.replace(/(\.[^.]+)$/, `-${n}$1`);
    writeFileSync(path.join(this.dir, name), bytes);
    return name;
  }
}

/** The library for a runtime: PI_MINECRAFT_SCHEMATICS_DIR, else `<agent dir>/schematics`. */
export function schematicLibraryFromEnv(env: NodeJS.ProcessEnv, agentDir: string): SchematicLibrary {
  return new SchematicLibrary(env.PI_MINECRAFT_SCHEMATICS_DIR?.trim() || path.join(agentDir, "schematics"));
}
