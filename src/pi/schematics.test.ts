import { mkdirSync, mkdtempSync, rmSync, writeFileSync, readFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction } from "../protocol/types.js";
import { SchematicLibrary } from "./schematics.js";
import { createMinecraftTools } from "./tools.js";

const GZIP = Buffer.from([0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 3]);
const dirs: string[] = [];

function folder(files: Record<string, Buffer | string> = {}): string {
  const dir = mkdtempSync(path.join(os.tmpdir(), "schem-"));
  dirs.push(dir);
  for (const [name, content] of Object.entries(files)) {
    mkdirSync(path.dirname(path.join(dir, name)), { recursive: true });
    writeFileSync(path.join(dir, name), content);
  }
  return dir;
}

afterEach(() => {
  for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true });
});

function backend(sent: MinecraftAction[]): MinecraftBackend {
  return {
    connect: async () => {},
    shutdown: async () => {},
    act: async (action) => (sent.push(action), { ok: true, action: action.type, message: "read", data: null }),
    observe: async () => ({ inventory: [], players: [], entities: [], nearbyBlocks: [], status: { connected: false, spawned: false, host: "", port: 0 } }),
    status: () => ({ connected: false, spawned: false, host: "", port: 0 }),
    events: () => ({ [Symbol.asyncIterator]: () => ({ next: async () => ({ value: undefined, done: true }) }) }),
    shouldForwardChat: () => false,
  };
}

describe("SchematicLibrary", () => {
  it("lists schematic files in the folder and its subfolders, and nothing else", () => {
    const dir = folder({ "house.schem": GZIP, "ships/boat.litematic": GZIP, "tower.nbt": GZIP, "notes.txt": "x" });
    const names = new SchematicLibrary(dir).list().map((file) => file.name).sort();
    expect(names).toEqual(["house.schem", "ships/boat.litematic", "tower.nbt"]);
  });

  it("resolves a name with or without its extension or folder, in any case, and says what the folder holds when it cannot", () => {
    const dir = folder({ "House.schem": GZIP, "ships/boat.litematic": GZIP });
    const library = new SchematicLibrary(dir);
    expect(library.resolve("house")).toBe(path.join(dir, "House.schem"));
    expect(library.resolve("HOUSE.SCHEM")).toBe(path.join(dir, "House.schem"));
    expect(library.resolve("boat")).toBe(path.join(dir, "ships", "boat.litematic"));
    expect(library.resolve("ships/boat.litematic")).toBe(path.join(dir, "ships", "boat.litematic"));
    expect(() => library.resolve("castle")).toThrow(/House\.schem/);
    expect(() => library.resolve(path.join(dir, "missing.schem"))).toThrow(/No file/);
    expect(() => library.resolve(path.join(dir, "notes.txt"))).toThrow(/not a schematic/);
  });

  it("downloads a link into the folder, keeping its name and not overwriting, and refuses what is not NBT", async () => {
    const dir = folder({ "hut.schem": GZIP });
    const bodies: Record<string, Buffer> = { "https://example.test/files/hut.schem": GZIP, "https://example.test/page": Buffer.from("<html>") };
    const library = new SchematicLibrary(dir, async (url) => ({
      ok: url in bodies,
      status: url in bodies ? 200 : 404,
      headers: { get: () => null },
      arrayBuffer: async () => new Uint8Array(bodies[url]!).buffer,
    }));
    expect(await library.download("https://example.test/files/hut.schem")).toBe("hut-2.schem");
    expect(readFileSync(path.join(dir, "hut-2.schem"))).toEqual(GZIP);
    await expect(library.download("https://example.test/page")).rejects.toThrow(/no NBT/);
    await expect(library.download("https://example.test/none.schem")).rejects.toThrow(/404/);
    await expect(library.download("file:///etc/passwd")).rejects.toThrow(/http/);
  });
});

describe("schematic tools", () => {
  it("minecraft_schematic lists the folder without a file, and reads a file through the mod with the path resolved", async () => {
    const dir = folder({ "hut.schem": GZIP });
    const sent: MinecraftAction[] = [];
    const tools = createMinecraftTools(backend(sent), { schematics: new SchematicLibrary(dir) });
    const tool = tools.find((t) => t.name === "minecraft_schematic")!;
    const listed = await tool.execute("c", {}, undefined, undefined, undefined as never);
    expect(listed.content[0]).toMatchObject({ type: "text" });
    expect((listed.content[0] as { text: string }).text).toContain("hut.schem");
    expect(sent).toEqual([]);
    await tool.execute("c", { file: "hut", rotate: -90, mirror: "x", at: { x: 10.5, y: 64, z: -3.2 }, layer: 2 }, undefined, undefined, undefined as never);
    expect(sent).toEqual([{ type: "schematic", schematic: path.join(dir, "hut.schem"), rotate: 270, mirror: "x", air: undefined, at: { x: 10.5, y: 64, z: -3.2 }, layer: 2 }]);
    await expect(tool.execute("c", { file: "hut", rotate: 45 }, undefined, undefined, undefined as never)).rejects.toThrow(/rotate/);
  });

  it("minecraft_build sets a schematic down as the first plan part, boxes after it, worked as a plan", async () => {
    const dir = folder({ "hut.schem": GZIP });
    const sent: MinecraftAction[] = [];
    const tools = createMinecraftTools(backend(sent), { schematics: new SchematicLibrary(dir) });
    const build = tools.find((t) => t.name === "minecraft_build")!;
    await build.execute(
      "c",
      { schematic: { file: "hut.schem", x: 1.7, y: 64, z: -2.5, rotate: 180, air: "leave" }, blocks: [{ x: 2, y: 65, z: -3, block: "air" }], limit: 100 },
      undefined,
      undefined,
      undefined as never,
    );
    expect(sent).toEqual([
      {
        type: "build",
        parts: [{ schematic: path.join(dir, "hut.schem"), x: 1, y: 64, z: -3, rotate: 180, air: "leave" }, { x: 2, y: 65, z: -3, block: "air" }],
        limit: 100,
        timeoutMs: undefined,
        preview: undefined,
      },
      // blocks after it: the whole schematic's progress is measured too
      { type: "build", parts: [{ schematic: path.join(dir, "hut.schem"), x: 1, y: 64, z: -3, rotate: 180, air: "leave" }], preview: true },
    ]);
    await expect(build.execute("c", { schematic: { file: "hut", x: 0, y: 0, z: 0 }, job: true }, undefined, undefined, undefined as never)).rejects.toThrow(/job/);
    await expect(build.execute("c", { schematic: { file: "hut", x: 0, y: 0, z: 0 }, onlyEmpty: true }, undefined, undefined, undefined as never)).rejects.toThrow(/air,water/);
    await expect(build.execute("c", { schematic: { file: "castle", x: 0, y: 0, z: 0 } }, undefined, undefined, undefined as never)).rejects.toThrow(/hut\.schem/);
    // models fill every optional field: mirror none is no mirror (a bench run mirrored the cabin when only x and z were offered)
    sent.length = 0;
    await build.execute("c", { schematic: { file: "hut", x: 0, y: 0, z: 0, mirror: "none", rotate: 0 } }, undefined, undefined, undefined as never);
    expect((sent[0] as { parts: unknown[] }).parts[0]).toEqual({ schematic: path.join(dir, "hut.schem"), x: 0, y: 0, z: 0 });
    // and a schematic filled in with no file is no schematic: a plain build goes on as before
    sent.length = 0;
    await build.execute(
      "c",
      { boxes: [{ from: { x: 0, y: 0, z: 0 }, to: { x: 1, y: 0, z: 0 }, block: "stone" }], schematic: { file: "", x: 0, y: 0, z: 0, mirror: "none", only: "" } },
      undefined,
      undefined,
      undefined as never,
    );
    expect(sent[0]).toMatchObject({ type: "build", blocks: [{ x: 0, y: 0, z: 0, block: "stone" }, { x: 1, y: 0, z: 0, block: "stone" }] });
    const job = tools.find((t) => t.name === "minecraft_job")!;
    sent.length = 0;
    await job.execute("c", { mode: "review", plan: { boxes: [], blocks: [], schematic: { file: "", x: 0, y: 0, z: 0 } } }, undefined, undefined, undefined as never);
    expect(sent[0]).toMatchObject({ type: "job", mode: "review" });
    expect((sent[0] as { plan?: unknown }).plan).toBeUndefined();
  });

  it("minecraft_job begins with a schematic as its plan", async () => {
    const dir = folder({ "hut.schem": GZIP });
    const sent: MinecraftAction[] = [];
    const tools = createMinecraftTools(backend(sent), { schematics: new SchematicLibrary(dir) });
    const job = tools.find((t) => t.name === "minecraft_job")!;
    await job.execute("c", { mode: "begin", name: "hut", plan: { schematic: { file: "hut", x: 0, y: 70, z: 0, mirror: "z" } } }, undefined, undefined, undefined as never);
    expect(sent[0]).toMatchObject({ type: "job", mode: "begin", name: "hut", plan: [{ schematic: path.join(dir, "hut.schem"), x: 0, y: 70, z: 0, mirror: "z" }] });
  });
});
