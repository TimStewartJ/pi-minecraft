import { spawn } from "node:child_process";
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it } from "vitest";
import { decide, parseWorktrees, removeFolder, usersOf } from "./worktree-prune.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
// scratch space inside the repository's ignored .headless folder
const scratch = path.join(here, "..", ".headless", `vitest-worktree-prune-${process.pid}`);

afterEach(() => rmSync(scratch, { recursive: true, force: true }));

describe("parseWorktrees", () => {
  it("reads git's porcelain list, the main worktree first", () => {
    const list = parseWorktrees(
      [
        "worktree E:/pi-minecraft",
        "HEAD 062d323aaaa",
        "branch refs/heads/master",
        "",
        "worktree E:/pi-mc-s8-suite",
        "HEAD 30ac002bbbb",
        "detached",
        "",
        "worktree E:/pi-mc-held",
        "HEAD 1111111cccc",
        "branch refs/heads/held",
        "locked reason here",
        "",
        "worktree E:/pi-mc-gone",
        "HEAD 2222222dddd",
        "branch refs/heads/gone",
        "prunable gitdir file points to non-existent location",
        "",
      ].join("\n"),
    );
    expect(list.map((worktree) => worktree.path)).toEqual(["E:/pi-minecraft", "E:/pi-mc-s8-suite", "E:/pi-mc-held", "E:/pi-mc-gone"].map((p) => path.resolve(p)));
    expect(list[0]).toMatchObject({ head: "062d323aaaa", branch: "master", detached: false });
    expect(list[1]).toMatchObject({ branch: null, detached: true });
    expect(list[2]).toMatchObject({ branch: "held", locked: true });
    expect(list[3]).toMatchObject({ prunable: true });
  });
});

describe("decide", () => {
  const worktree = { path: "E:/pi-mc-x", head: "abc", branch: "x", detached: false, bare: false, locked: false, prunable: false };
  const facts = { main: false, kept: false, ahead: 0, changes: [] as string[], users: [] as number[], base: "master" };

  it("removes a worktree whose HEAD is in the base branch and that has no changes", () => {
    expect(decide(worktree, facts)).toEqual({ remove: true, reason: "in master, clean" });
  });

  it("keeps commits not in the base branch, uncommitted or untracked files, and worktrees in use", () => {
    expect(decide(worktree, { ...facts, ahead: 3 })).toEqual({ remove: false, reason: "3 commits not in master" });
    expect(decide(worktree, { ...facts, changes: ["?? .scratch/"] })).toEqual({ remove: false, reason: "1 uncommitted change (git status)" });
    expect(decide(worktree, { ...facts, users: [31816] })).toEqual({ remove: false, reason: "in use by pid 31816" });
    expect(decide(worktree, { ...facts, ahead: NaN }).remove).toBe(false);
  });

  it("keeps the main worktree, locked ones and those named in --keep", () => {
    expect(decide(worktree, { ...facts, main: true }).remove).toBe(false);
    expect(decide({ ...worktree, locked: true }, facts).remove).toBe(false);
    expect(decide(worktree, { ...facts, kept: true }).remove).toBe(false);
  });
});

describe("usersOf", () => {
  it("finds processes naming the folder, not ones naming a longer folder that starts the same", () => {
    const running = [
      { pid: 1, command: "java -Dhmc.files.mc=E:\\pi-mc-s8\\.headless\\mc -jar x.jar" },
      { pid: 2, command: "java -Dhmc.files.mc=E:\\pi-mc-s8-suite\\.headless\\mc -jar x.jar" },
      { pid: 3, command: 'pwsh -Command "Set-Location E:/PI-MC-S8; npm test"' },
      { pid: 4, command: "node E:\\pi-minecraft\\dist\\pi\\npc-runner.js" },
    ];
    expect(usersOf("E:\\pi-mc-s8", running)).toEqual([1, 3]);
    expect(usersOf("E:\\pi-mc-s8-suite", running)).toEqual([2]);
  });
});

describe("removeFolder", () => {
  function setUp() {
    const shared = path.join(scratch, "main", "assets");
    mkdirSync(shared, { recursive: true });
    writeFileSync(path.join(shared, "index.json"), "shared game file");
    const worktree = path.join(scratch, "pi-mc-x");
    mkdirSync(path.join(worktree, ".headless", "mc"), { recursive: true });
    mkdirSync(path.join(worktree, "node_modules", "pkg"), { recursive: true });
    writeFileSync(path.join(worktree, "node_modules", "pkg", "index.js"), "12345");
    symlinkSync(shared, path.join(worktree, ".headless", "mc", "assets"), "junction");
    return { shared, worktree };
  }

  it("deletes the folder and unlinks its junctions without touching what they point to", () => {
    const { shared, worktree } = setUp();

    expect(removeFolder(worktree)).toEqual({ bytes: 5, links: 1 });

    expect(existsSync(worktree)).toBe(false);
    expect(existsSync(`${worktree}.pruning`)).toBe(false);
    expect(readFileSync(path.join(shared, "index.json"), "utf8")).toBe("shared game file");
  });

  it.runIf(process.platform === "win32")("leaves a folder whole while a process works in it", async () => {
    const { shared, worktree } = setUp();
    const child = spawn(process.execPath, ["-e", "process.stdout.write('ready'); setTimeout(() => {}, 20000)"], {
      cwd: path.join(worktree, "node_modules"),
      stdio: ["ignore", "pipe", "ignore"],
    });
    // "spawn" comes before the child has opened its current directory; its first output comes after
    await new Promise((resolve) => child.stdout.once("data", resolve));
    try {
      expect(() => removeFolder(worktree)).toThrow(expect.objectContaining({ code: expect.stringMatching(/^(EBUSY|EPERM|EACCES)$/) }));
      expect(existsSync(path.join(worktree, "node_modules", "pkg", "index.js"))).toBe(true);
      expect(existsSync(path.join(worktree, ".headless", "mc", "assets", "index.json"))).toBe(true);
      expect(existsSync(path.join(shared, "index.json"))).toBe(true);
    } finally {
      child.kill();
      await new Promise((resolve) => child.once("exit", resolve));
    }
  });

  it("finishes a removal that was interrupted after the rename", () => {
    const { shared, worktree } = setUp();
    const aside = `${worktree}.pruning`;
    renameSync(worktree, aside); // a run stopped right after renaming it aside

    expect(removeFolder(worktree)).toEqual({ bytes: 5, links: 1 });
    expect(existsSync(aside)).toBe(false);
    expect(existsSync(path.join(shared, "index.json"))).toBe(true);
  });
});
