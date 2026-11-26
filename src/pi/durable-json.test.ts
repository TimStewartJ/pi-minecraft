import { existsSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { readJsonDurable, writeJsonDurable } from "./durable-json.js";

const file = () => path.join(mkdtempSync(path.join(tmpdir(), "durable-")), "nested", "Alex.goals.json");

function read(target: string) {
  const reports: string[] = [];
  return { value: readJsonDurable(target, (message) => reports.push(message)), reports };
}

describe("durable JSON files", () => {
  it("reads back what it wrote, keeps the previous version as .bak after a second write, and leaves no temp file", () => {
    const target = file();
    writeJsonDurable(target, { goals: [{ name: "castle" }] });
    expect(read(target)).toEqual({ value: { goals: [{ name: "castle" }] }, reports: [] });
    expect(existsSync(`${target}.bak`)).toBe(false);

    writeJsonDurable(target, { goals: [] });
    expect(read(target).value).toEqual({ goals: [] });
    expect(JSON.parse(readFileSync(`${target}.bak`, "utf8"))).toEqual({ goals: [{ name: "castle" }] });
    expect(existsSync(`${target}.tmp`)).toBe(false);
  });

  it.each([
    ["empty", ""],
    ["cut short", '{"goals": [{"name": "cas'],
    ["NUL bytes", "\0".repeat(64)],
  ])("falls back to the .bak and says so when the file is %s", (_, text) => {
    const target = file();
    writeJsonDurable(target, { goals: ["old"] });
    writeJsonDurable(target, { goals: ["new"] });
    writeFileSync(target, text);
    const { value, reports } = read(target);
    expect(value).toEqual({ goals: ["old"] });
    expect(reports).toHaveLength(1);
    expect(reports[0]).toContain(target);
  });

  it("loads the .bak when the file is missing, and nothing (without throwing) when neither can be read", () => {
    const target = file();
    writeJsonDurable(target, { n: 1 });
    writeJsonDurable(target, { n: 2 });
    writeFileSync(target, "");
    writeFileSync(`${target}.bak`, "{");
    expect(read(target).value).toBeUndefined();

    writeFileSync(`${target}.bak`, '{"n": 1}');
    const missing = `${target}.gone`;
    writeFileSync(`${missing}.bak`, '{"n": 1}');
    expect(read(missing).value).toEqual({ n: 1 });
    // a file that never existed is not worth a report
    expect(read(`${target}.never`)).toEqual({ value: undefined, reports: [] });
  });

  it("writes over a corrupt file without making it the .bak", () => {
    const target = file();
    writeJsonDurable(target, { n: 1 });
    writeJsonDurable(target, { n: 2 });
    writeFileSync(target, "\0\0");
    writeJsonDurable(target, { n: 3 });
    expect(JSON.parse(readFileSync(`${target}.bak`, "utf8"))).toEqual({ n: 1 });
    expect(read(target).value).toEqual({ n: 3 });
  });
});
