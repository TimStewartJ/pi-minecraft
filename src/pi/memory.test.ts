import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { MAX_NOTES, NpcMemory } from "./memory.js";
import { buildNpcSystemPrompt } from "./npc-prompt.js";
import { PERSONALITIES, resolvePersonality } from "./personalities.js";
import { createMinecraftTools } from "./tools.js";
import type { MinecraftBackend } from "../backend/types.js";

const fixedNow = () => new Date("2026-10-24T05:00:00Z");
const tempFile = () => path.join(mkdtempSync(path.join(tmpdir(), "npc-memory-")), "nested", "Alex.json");

describe("NpcMemory", () => {
  it("keeps notes across instances (restarts), replaces by key and deletes with an empty note", () => {
    const file = tempFile();
    const memory = new NpcMemory(file, fixedNow);
    expect(memory.render()).toBe("(no notes yet; room for 40 notes of up to 500 characters each)");
    expect(memory.set("Home", "house at -42 70 81, bed inside")).toBe("saved");
    expect(memory.set("chest kitchen", "18 cobblestone, 14 planks")).toBe("saved");
    expect(memory.set("home", "house at -42 70 81, bed inside")).toBe("unchanged");

    const reloaded = new NpcMemory(file, fixedNow);
    expect(reloaded.list().map((note) => note.key)).toEqual(["chest_kitchen", "home"]);
    expect(reloaded.render()).toBe(
      "- chest_kitchen (2026-10-24 05:00, 25/500 characters): 18 cobblestone, 14 planks\n- home (2026-10-24 05:00, 30/500 characters): house at -42 70 81, bed inside\n(2 of 40 notes used; a note holds up to 500 characters)",
    );
    expect(reloaded.set("chest_kitchen", "  ")).toBe("deleted");
    expect(new NpcMemory(file).list().map((note) => note.key)).toEqual(["home"]);
  });

  it("refuses bad keys, long notes and a full notebook with a reason", () => {
    const memory = new NpcMemory(tempFile(), fixedNow);
    expect(() => memory.set("!!", "x")).toThrow(/key/);
    expect(() => memory.set("job", "x".repeat(501))).toThrow(/at most 500/);
    for (let i = 0; i < MAX_NOTES; i++) memory.set(`n${i}`, "fact");
    expect(() => memory.set("one_more", "fact")).toThrow(/full/);
    expect(memory.set("n0", "changed")).toBe("saved");
  });

  it("starts afresh from an unreadable file", () => {
    const file = tempFile();
    new NpcMemory(file).set("a", "b");
    writeFileSync(file, "not json");
    expect(new NpcMemory(file).list()).toEqual([]);
  });
});

describe("personalities and the system prompt", () => {
  it("resolves presets, falls back to the default, and takes free text", () => {
    expect(resolvePersonality(undefined).id).toBe("companion");
    expect(resolvePersonality("House Elf").id).toBe("house-elf");
    expect(resolvePersonality("a pirate who says arr").prompt).toBe("a pirate who says arr");
    for (const personality of Object.values(PERSONALITIES)) expect(personality.prompt).toContain("{name}");
  });

  it("names the NPC, carries the personality and the notes, and says personality does not change caution", () => {
    const memory = new NpcMemory(tempFile(), fixedNow);
    memory.set("home", "house at -42 70 81");
    const prompt = buildNpcSystemPrompt({ name: "Alex", personality: resolvePersonality("house-elf"), memory });
    expect(prompt).toContain("You are Alex");
    expect(prompt).toContain("Alex will fetch the logs at once!");
    expect(prompt).not.toContain("{name}");
    expect(prompt).toContain("- home (2026-10-24 05:00, 18/500 characters): house at -42 70 81");
    expect(prompt).toContain("does not change what you agree to do");
    expect(buildNpcSystemPrompt({ name: "Alex", personality: resolvePersonality(undefined) })).not.toContain("<notes>");
  });

  it("offers minecraft_remember only with a notebook, and it writes the file", async () => {
    const backend = {} as MinecraftBackend;
    expect(createMinecraftTools(backend).some((tool) => tool.name === "minecraft_remember")).toBe(false);
    const file = tempFile();
    const remember = createMinecraftTools(backend, { memory: new NpcMemory(file, fixedNow) }).find((tool) => tool.name === "minecraft_remember");
    const result = await remember?.execute("call", { key: "home", note: "bed at 1 64 2" }, undefined, undefined, undefined as never);
    expect(result?.content[0]).toMatchObject({ type: "text", text: "Note home saved. Notebook:\n- home (2026-10-24 05:00, 13/500 characters): bed at 1 64 2\n(1 of 40 notes used; a note holds up to 500 characters)" });
    expect(JSON.parse(readFileSync(file, "utf8")).notes.home.text).toBe("bed at 1 64 2");
  });

  it("after a change, repeats only the notes the session's system prompt does not already show", async () => {
    const memory = new NpcMemory(tempFile(), fixedNow);
    memory.set("chest", "a long list of what is in the storage chest at 3 64 9: ".repeat(6).trim());
    memory.set("home", "bed at 1 64 2");
    buildNpcSystemPrompt({ name: "Alex", personality: resolvePersonality(undefined), memory });
    const remember = createMinecraftTools({} as MinecraftBackend, { memory }).find((tool) => tool.name === "minecraft_remember");
    const result = await remember?.execute("call", { key: "home", note: "bed at 5 64 2" }, undefined, undefined, undefined as never);
    const text = (result?.content[0] as { text: string }).text;
    expect(text).toContain("- home (2026-10-24 05:00, 13/500 characters): bed at 5 64 2");
    expect(text).toContain("- chest (2026-10-24 05:00, 329/500 characters): as in your instructions");
    expect(text).not.toContain("storage chest");
    expect(text).toContain("(2 of 40 notes used; a note holds up to 500 characters)");
  });
});

describe("the notebook beside the world", () => {
  it("finds notes mentioning a spot and shows them with an action's result there", async () => {
    const memory = new NpcMemory(path.join(mkdtempSync(path.join(tmpdir(), "notes-")), "npc.json"), fixedNow);
    memory.set("chest_storage", "storage chest at 12005 -60 2: 6 bread");
    memory.set("home", "house at 100, 64, -5");
    expect(memory.near({ x: 12005, y: -60, z: 2 }).map((note) => note.key)).toEqual(["chest_storage"]);
    expect(memory.near({ x: 101, y: 64, z: -5 }).map((note) => note.key)).toEqual(["home"]);
    expect(memory.near({ x: 0, y: 0, z: 0 })).toEqual([]);
    const backend = {
      act: async () => ({ ok: true, action: "deposit_item", message: "deposited 24 minecraft:cobblestone" }),
    } as unknown as MinecraftBackend;
    const deposit = createMinecraftTools(backend, { memory }).find((tool) => tool.name === "minecraft_deposit_item");
    const result = await deposit!.execute("1", { x: 12005, y: -60, z: 2, item: "cobblestone", count: 24 } as never, undefined, undefined, undefined as never);
    const text = JSON.stringify(result.content);
    expect(text).toContain("deposited 24");
    expect(text).toContain("your notebook about this spot: chest_storage");
  });
});