import { cpSync, existsSync, mkdirSync, readFileSync, rmSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, describe, expect, it } from "vitest";
import { describeCall } from "../../src/pi/describe-call.js";
import { createRecorder, parseFramesOption } from "./record.mjs";
import { readRunFolder } from "./replay-data.mjs";
import { buildReplays, renderReplay } from "./replay.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
const fixtures = path.join(here, "fixtures", "replay");
// scratch space inside the repository's ignored .headless folder
const scratch = path.join(here, "..", "..", ".headless", `vitest-replay-${process.pid}`);
afterAll(() => rmSync(scratch, { recursive: true, force: true }));

const brief = (items: { t: number; kind: string; label?: string; text?: string; dur?: number; error?: string }[]) =>
  items.map(({ t, kind, label, text, dur, error }) => [t, kind, label ?? "", text ?? "", dur ?? null, error ?? null]);

describe("replay data", () => {
  it("times an older run from pi.log and its Pi session", () => {
    const data = readRunFolder(path.join(fixtures, "older"), { describe: describeCall });
    expect(data.source).toBe("pi.log");
    // the request: the first message queued for the agent, between the chat (its own time) and the first tool call
    expect(data.startedAt).toBe(1794550001000);
    expect(brief(data.items)).toEqual([
      [0.5, "read", "Steve", "Alex, bring me 4 logs from those trees", null, null],
      [1, "say", "", "Sure!", 0, null],
      [3, "tool", "collect", "4 oak log", 9, "no oak log within 32 blocks"],
      [7, "fall", "", "fell 4 blocks (-2), health 18", null, null],
      [12, "text", "", "I could not find any logs.", null, null],
      [12, "turn", "", "turn ended", null, null],
    ]);
    expect(data.spend).toEqual([{ t: 1, cost: 0.001, steps: 1 }, { t: 3, cost: 0.0025, steps: 2 }, { t: 14, cost: 0.004, steps: 3 }]);
    expect(data.frames).toEqual({ view: [], map: [] });
    expect(data.duration).toBe(20);
    expect(data.run).toMatchObject({ scenario: "fetch-logs", run: 2, pass: false, reason: "timed out" });
    expect(data.goals).toEqual([]);
  });

  it("reads a recorded run from its timeline: frames, states, spend across a restart, goals", () => {
    const data = readRunFolder(path.join(fixtures, "recorded"), { describe: describeCall });
    expect(data.source).toBe("timeline");
    expect(data.startedAt).toBe(1794550000000);
    expect(brief(data.items)).toEqual([
      [1, "read", "Steve", "Alex, bring me 4 logs from those trees", null, null],
      [3.5, "say", "", "Sure, on my way!", 0.1, null],
      [4, "tool", "collect", "4 oak log", 10, null],
      [8, "fall", "", "fell 4 blocks (-2), health 18", null, null],
      [15, "tool", "give", "4 oak log to Steve", 1, "Steve is too far away (9 blocks)"],
      [19, "guardian", "fighting", "zombie coming at it 5 blocks away", null, null],
      [21, "guardian", "won", "killed a zombie in 2 s", null, null],
      [21.5, "error", "", "the model stopped answering; carried on", null, null],
      [22, "turn", "", "turn ended", null, null],
    ]);
    // frame 0003 is in the timeline but not on disk
    expect(data.frames).toEqual({ view: [{ t: 1.2, src: "frames/0001-view.png" }, { t: 11, src: "frames/0002-view.png" }], map: [{ t: 1.3, src: "frames/0001-map.png" }] });
    expect(data.samples.map((s: { t: number; x: number; action: string | null; health: number }) => [s.t, s.x, s.action, s.health])).toEqual([
      [3, 3000.5, null, 20],
      [6, 3004.2, "collect 4 oak log", 20],
      // the fall's health, between two states
      [8, 3004.2, "collect 4 oak log", 18],
      [18, 3001, null, 18],
    ]);
    // the restarted Pi counts from zero again; the replay keeps a running total
    expect(data.spend.map((s: { steps: number }) => s.steps)).toEqual([1, 2, 3]);
    expect(data.spend[2].cost).toBeCloseTo(0.0025);
    expect(data.goals).toEqual([{ t: 23, goals: [{ title: "bring Steve 4 logs", status: "done", children: [{ title: "collect 4 oak logs", status: "done" }] }] }]);
    expect(data.duration).toBe(24);
  });
});

describe("replay pages", () => {
  it("builds a self-contained replay per run and an index for the session", async () => {
    const session = path.join(scratch, "session");
    cpSync(fixtures, session, { recursive: true });
    const written = await buildReplays(session, { describe: describeCall });
    expect(written.map((file) => path.relative(session, file).replace(/\\/g, "/")).sort()).toEqual(["index.html", "older/replay.html", "recorded/replay.html"]);

    const html = readFileSync(path.join(session, "recorded", "replay.html"), "utf8");
    const embedded = /<script type="application\/json" id="replay-data">([\s\S]*?)<\/script>/.exec(html)?.[1];
    expect(JSON.parse(embedded ?? "null")).toEqual(readRunFolder(path.join(session, "recorded"), { describe: describeCall }));
    // works offline from file://: nothing fetched from elsewhere
    expect(html).not.toMatch(/<(script|img|link)[^>]+(src|href)=["']?https?:/i);
    expect(html).not.toMatch(/<link\b/i);

    const index = readFileSync(path.join(session, "index.html"), "utf8");
    expect(index).toMatch(/<b>PASS<\/b><\/td><td><a href="recorded\/replay.html">fetch-logs #1<\/a>/);
    expect(index).toMatch(/<b>FAIL<\/b><\/td><td><a href="older\/replay.html">fetch-logs #2<\/a>/);

    const one = await buildReplays(path.join(session, "older"), { describe: describeCall });
    expect(one).toEqual([path.join(session, "older", "replay.html")]);
  });

  it("keeps what the agent said from breaking out of the page's data", () => {
    const data = readRunFolder(path.join(fixtures, "older"));
    const html = renderReplay({ ...data, npcChat: ["</script><img src=x onerror=alert(1)>"] });
    expect(html).not.toContain("</script><img");
    expect(html).toContain("\\u003c/script>");
  });
});

describe("run record", () => {
  it("reads --frames", () => {
    expect(parseFramesOption(undefined)).toMatchObject({ viewSec: 10, mapSec: 30, width: 192, height: 108, radius: 24 });
    expect(parseFramesOption("off")).toBeNull();
    expect(parseFramesOption("5")).toMatchObject({ viewSec: 5, mapSec: 15 });
    expect(() => parseFramesOption("soon")).toThrow(/--frames=soon/);
  });

  it("records states, events and frames, and skips a frame it cannot fetch", async () => {
    const runDir = path.join(scratch, "record");
    mkdirSync(runDir, { recursive: true });
    const asked: string[] = [];
    const fetchImpl = async (url: string) => {
      asked.push(url);
      if (url.includes("/api/map")) throw new Error("the NPC is not in the world");
      return new Response(new Uint8Array([137, 80, 78, 71]), { headers: { "x-render-ms": "7" } });
    };
    let clock = 1_000;
    const recorder = createRecorder({ runDir, controlUrl: "http://127.0.0.1:3370", fetchImpl, now: () => clock });
    recorder.event(900, "tool_start", { name: "minecraft_say", id: "call_x|long-signature", args: { message: "hi" } });
    recorder.start({ scenario: "fetch-logs", run: 1 });
    clock = 4_000;
    recorder.state({ body: { position: { x: 1.25, y: 2, z: 3 }, health: 20, food: 18 }, mind: { steps: 2, cost: 0.01, waiting: 0 }, now: { action: { label: "walk", brief: "to 1 2 3" }, task: null } });
    await recorder.end({ pass: true, reason: "passed", seconds: 3 });

    expect(asked).toEqual(["http://127.0.0.1:3370/api/view?w=192&h=108&steady=1", "http://127.0.0.1:3370/api/map?radius=24"]);
    const lines = readFileSync(path.join(runDir, "timeline.jsonl"), "utf8").trim().split("\n").map((line) => JSON.parse(line));
    expect(lines.map((line) => line.type)).toEqual(["event", "start", "state", "frame", "end"]);
    expect(lines[0].details.id).toBe("call_x");
    expect(lines[2]).toMatchObject({ t: 4_000, x: 1.3, y: 2, z: 3, health: 20, food: 18, steps: 2, cost: 0.01, action: "walk to 1 2 3" });
    expect(lines[3]).toEqual({ t: 1_000, type: "frame", kind: "view", file: "frames/0001-view.png", renderMs: 7 });
    expect(existsSync(path.join(runDir, "frames", "0001-view.png"))).toBe(true);
    expect(existsSync(path.join(runDir, "frames", "0001-map.png"))).toBe(false);
  });
});
