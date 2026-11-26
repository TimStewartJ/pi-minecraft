// Removes helper worktrees whose work is already in the base branch. Each one costs ~0.4 GB (node_modules, Gradle
// caches, builds, game folders) and every helper leaves one behind, so E: fills up (39 of them were 18 GB on 2026-11-26).
//
//   node tools/worktree-prune.mjs                        what would go, and why the others stay (changes nothing)
//   node tools/worktree-prune.mjs --apply                remove them
//   node tools/worktree-prune.mjs --apply E:\pi-mc-x     only this one (after merging its branch)
//   --base=<branch>   the branch the work must be in (default master)
//   --keep=<path>[,<path>]   keep these even if they could go (a ready spare)
//
// A worktree goes only when its HEAD is in the base branch, `git status` shows nothing (untracked files count; ignored
// ones such as node_modules and .headless don't) and no running process names its folder. Branches stay.
// Worktrees hold junctions into the main repository's game files and Baritone cache (.headless\mc\{assets,libraries,
// versions}, .headless\baritone, .headless\bench-npc-*\…). Each folder is first renamed aside (Windows refuses while a
// process has a file or its current directory in it, so a busy worktree stays whole), then every link in it is unlinked
// without following it, then the folder is deleted; the run stops with an error if a link target is gone afterwards.
// A run that was interrupted leaves `<folder>.pruning`; the next --apply run finishes it.

import { execFileSync } from "node:child_process";
import { existsSync, lstatSync, readdirSync, readlinkSync, renameSync, rmdirSync, rmSync, unlinkSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.join(here, "..");

/** Parses `git worktree list --porcelain`: one record per worktree, the main one first. */
export function parseWorktrees(text) {
  const worktrees = [];
  for (const block of text.split(/\r?\n\r?\n/)) {
    const worktree = { path: "", head: "", branch: null, detached: false, bare: false, locked: false, prunable: false };
    for (const line of block.split(/\r?\n/)) {
      const space = line.indexOf(" ");
      const key = space < 0 ? line : line.slice(0, space);
      const value = space < 0 ? "" : line.slice(space + 1);
      if (key === "worktree") worktree.path = path.resolve(value);
      else if (key === "HEAD") worktree.head = value;
      else if (key === "branch") worktree.branch = value.replace(/^refs\/heads\//, "");
      else if (key in worktree && typeof worktree[key] === "boolean") worktree[key] = true;
    }
    if (worktree.path) worktrees.push(worktree);
  }
  return worktrees;
}

/**
 * Whether a worktree may go. `main`: the repository's own worktree; `kept`: named in --keep; `ahead`: commits of its
 * HEAD not in the base branch (NaN when unknown); `changes`: lines of its `git status --porcelain`; `users`: pids of
 * processes that name its folder.
 */
export function decide(worktree, { main, kept, ahead, changes, users, base }) {
  if (main || worktree.bare) return { remove: false, reason: "the main worktree" };
  if (worktree.locked) return { remove: false, reason: "locked (git worktree lock)" };
  if (kept) return { remove: false, reason: "kept (--keep)" };
  if (users.length) return { remove: false, reason: `in use by pid ${users.join(", ")}` };
  if (!Number.isFinite(ahead)) return { remove: false, reason: `can't tell whether its HEAD is in ${base}` };
  if (ahead > 0) return { remove: false, reason: `${ahead} commit${ahead === 1 ? "" : "s"} not in ${base}` };
  if (changes.length) return { remove: false, reason: `${changes.length} uncommitted change${changes.length === 1 ? "" : "s"} (git status)` };
  return { remove: true, reason: `in ${base}, clean` };
}

/** Pids of `processes` ({pid, command}) whose command line names `dir` (as the folder itself, not a longer name). */
export function usersOf(dir, processes) {
  const needle = dir.toLowerCase().replace(/\\/g, "/").replace(/\/+$/, "");
  return processes
    .filter(({ command }) => {
      const line = command.toLowerCase().replace(/\\/g, "/");
      for (let at = line.indexOf(needle); at >= 0; at = line.indexOf(needle, at + 1)) {
        const next = line[at + needle.length];
        if (next === undefined || /[/\s"';:,=]/.test(next)) return true;
      }
      return false;
    })
    .map(({ pid }) => pid);
}

/** Bytes of a folder's own files and the links (junctions, symlinks) in it; links are listed, never followed. */
export function survey(dir) {
  const links = [];
  let bytes = 0;
  const stack = [dir];
  while (stack.length) {
    const current = stack.pop();
    let entries;
    try {
      entries = readdirSync(current, { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of entries) {
      const full = path.join(current, entry.name);
      if (entry.isSymbolicLink()) links.push(full);
      else if (entry.isDirectory()) stack.push(full);
      else {
        try {
          bytes += lstatSync(full).size;
        } catch {
          // gone meanwhile
        }
      }
    }
  }
  return { bytes, links };
}

function unlinkLink(link) {
  try {
    unlinkSync(link);
  } catch (error) {
    if (error.code !== "EPERM" && error.code !== "EISDIR") throw error;
    rmdirSync(link); // a directory junction or symlink: removes the link, not what it points to
  }
}

function linkTarget(link) {
  try {
    return path.resolve(path.dirname(link), readlinkSync(link));
  } catch {
    return null;
  }
}

/**
 * Deletes a worktree folder as described at the top of this file. Throws (EBUSY/EPERM) with the folder untouched when
 * it can't be renamed aside because it is in use. Returns the bytes freed and the number of links unlinked.
 */
export function removeFolder(dir) {
  const aside = `${dir}.pruning`;
  if (existsSync(dir)) renameSync(dir, aside);
  const { bytes, links } = survey(aside);
  const targets = links.map(linkTarget).filter((target) => target && existsSync(target));
  for (const link of links) unlinkLink(link);
  const left = survey(aside).links;
  if (left.length) throw new Error(`links still in ${aside}: ${left.join(", ")}`);
  rmSync(aside, { recursive: true, force: true, maxRetries: 3 });
  const lost = targets.filter((target) => !existsSync(target));
  if (lost.length) throw new Error(`link targets gone after deleting ${dir}: ${lost.join(", ")}`);
  return { bytes, links: links.length };
}

/** Running processes as {pid, parent, command}. */
function processes() {
  const text =
    process.platform === "win32"
      ? execFileSync(
          "powershell.exe",
          ["-NoProfile", "-NonInteractive", "-Command", "Get-CimInstance Win32_Process | ForEach-Object { \"$($_.ProcessId) $($_.ParentProcessId) $($_.CommandLine)\" }"],
          { encoding: "utf8", maxBuffer: 64 << 20, windowsHide: true },
        )
      : execFileSync("ps", ["-eo", "pid=,ppid=,args="], { encoding: "utf8", maxBuffer: 64 << 20 });
  return text
    .split(/\r?\n/)
    .map((line) => line.trim().match(/^(\d+)\s+(\d+)\s*(.*)$/))
    .filter(Boolean)
    .map(([, pid, parent, command]) => ({ pid: Number(pid), parent: Number(parent), command }));
}

/** This process and its ancestors: their command lines name the folders being pruned. */
function selfAndAncestors(list) {
  const parents = new Map(list.map(({ pid, parent }) => [pid, parent]));
  const own = new Set();
  for (let pid = process.pid; pid && !own.has(pid); pid = parents.get(pid)) own.add(pid);
  return own;
}

function git(args, cwd = repo) {
  return execFileSync("git", args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
}

const key = (dir) => path.resolve(dir).toLowerCase();
const gb = (bytes) => `${(bytes / 1e9).toFixed(2)} GB`;

/** True when deleting `dir` would delete the main worktree or a drive root. */
function unsafe(dir, mainDir) {
  const inside = path.relative(dir, mainDir);
  return path.parse(dir).root === dir || !inside || (!inside.startsWith("..") && !path.isAbsolute(inside));
}

function main(argv) {
  const options = { apply: false, base: "master", keep: [], only: [] };
  for (const arg of argv) {
    if (arg === "--apply") options.apply = true;
    else if (arg.startsWith("--base=")) options.base = arg.slice("--base=".length);
    else if (arg.startsWith("--keep=")) options.keep.push(...arg.slice("--keep=".length).split(",").filter(Boolean).map(key));
    else if (arg === "--help" || arg === "-h") {
      console.log(
        "usage: node tools/worktree-prune.mjs [--apply] [--base=master] [--keep=<path>[,<path>]] [<worktree path> ...]\n" +
          "Without --apply it only lists what would be removed. See the top of tools/worktree-prune.mjs.",
      );
      return;
    } else if (arg.startsWith("--")) throw new Error(`unknown option ${arg}`);
    else options.only.push(key(arg));
  }

  const worktrees = parseWorktrees(git(["worktree", "list", "--porcelain"]));
  const mainDir = worktrees[0].path;
  for (const only of options.only) {
    if (!worktrees.some((worktree) => key(worktree.path) === only)) throw new Error(`not a worktree of this repository: ${only}`);
  }
  const running = processes();
  const own = selfAndAncestors(running);
  const others = running.filter(({ pid }) => !own.has(pid));

  let total = 0;
  let count = 0;
  for (const [index, worktree] of worktrees.entries()) {
    if (options.only.length && !options.only.includes(key(worktree.path))) continue;
    const present = existsSync(worktree.path);
    const interrupted = !present && existsSync(`${worktree.path}.pruning`);
    if (!present && !interrupted) {
      console.log(`gone     ${worktree.path} (its git record is ${options.apply ? "pruned" : "pruned with --apply"})`);
      continue;
    }
    let decision;
    if (interrupted) decision = { remove: true, reason: "finishing an interrupted removal" };
    else {
      let ahead = NaN;
      try {
        ahead = Number(git(["rev-list", "--count", `${options.base}..${worktree.head}`]));
      } catch {
        // unknown commit or base: decide() keeps it
      }
      const changes = git(["status", "--porcelain"], worktree.path).split(/\r?\n/).filter(Boolean);
      decision = decide(worktree, {
        main: index === 0,
        kept: options.keep.includes(key(worktree.path)),
        ahead,
        changes,
        users: usersOf(worktree.path, others),
        base: options.base,
      });
    }
    if (decision.remove && unsafe(worktree.path, mainDir)) decision = { remove: false, reason: "its folder holds the main worktree" };
    if (!decision.remove) {
      console.log(`keep     ${worktree.path} (${decision.reason})`);
      continue;
    }
    if (!options.apply) {
      const { bytes } = survey(worktree.path);
      console.log(`remove   ${worktree.path} (${decision.reason}) ${gb(bytes)}`);
      total += bytes;
      count += 1;
      continue;
    }
    try {
      const { bytes, links } = removeFolder(worktree.path);
      console.log(`removed  ${worktree.path} (${decision.reason}) ${gb(bytes)}, ${links} link${links === 1 ? "" : "s"} unlinked`);
      total += bytes;
      count += 1;
    } catch (error) {
      if (["EBUSY", "EPERM", "EACCES"].includes(error.code) && existsSync(worktree.path)) {
        console.log(`keep     ${worktree.path} (in use: ${error.code} renaming it aside)`);
      } else {
        console.error(`failed   ${worktree.path}: ${error.message}`);
        process.exitCode = 1;
      }
    }
  }
  if (options.apply) git(["worktree", "prune"]);
  console.log(`${options.apply ? "removed" : "would remove"} ${count} worktree${count === 1 ? "" : "s"}, ${gb(total)}${options.apply ? "" : " (run with --apply)"}`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    main(process.argv.slice(2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
