#!/usr/bin/env node
// Runs the Fabric mod's Gradle wrapper on JDK 25 (Minecraft 26.3 needs it), whatever JAVA_HOME the shell has.
// Usage: node tools/gradle.mjs [--project=server-mod] <gradle args...>    e.g. node tools/gradle.mjs test
// (fabric-mod by default; server-mod is the pi-bot-login server mod). `--java` prints the java executable it uses.
import { spawnSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
export const modDir = path.join(root, "fabric-mod");
export const serverModDir = path.join(root, "server-mod");
const exe = process.platform === "win32" ? "java.exe" : "java";

/** Whether a folder is a JDK 25: it has java and says its version in its `release` file. */
export function isJdk25(dir) {
  if (!dir || !existsSync(path.join(dir, "bin", exe))) return false;
  try {
    return /^JAVA_VERSION="25[."+-]/m.test(readFileSync(path.join(dir, "release"), "utf8"));
  } catch {
    return false;
  }
}

/** JDK 25 home: PI_JAVA_HOME (taken as it is), then ~/.jdks (IntelliJ and Gradle put theirs there), JAVA_HOME, PATH. */
export function javaHome({ env = process.env, home = os.homedir() } = {}) {
  if (env.PI_JAVA_HOME) {
    if (existsSync(path.join(env.PI_JAVA_HOME, "bin", exe))) return env.PI_JAVA_HOME;
    throw new Error(`PI_JAVA_HOME has no bin/${exe}: ${env.PI_JAVA_HOME}`);
  }
  const jdks = path.join(home, ".jdks");
  const downloaded = existsSync(jdks) ? readdirSync(jdks).sort().reverse().map((name) => path.join(jdks, name)) : [];
  const onPath = (env.PATH ?? env.Path ?? "").split(path.delimiter).filter(Boolean).map((dir) => path.dirname(path.resolve(dir)));
  const found = [...downloaded, env.JAVA_HOME, ...onPath].find(isJdk25);
  if (!found) throw new Error("JDK 25 not found: install one (https://adoptium.net) and set JAVA_HOME or PI_JAVA_HOME to it");
  return found;
}

export const javaExe = () => path.join(javaHome(), "bin", exe);

/** Runs gradlew in fabric-mod (or `dir`); `capture` returns output instead of streaming it. */
export function runGradle(args, { capture = false, dir = modDir } = {}) {
  const options = { cwd: dir, env: { ...process.env, JAVA_HOME: javaHome() }, encoding: "utf8", stdio: capture ? "pipe" : "inherit" };
  return process.platform === "win32"
    ? spawnSync(process.env.ComSpec ?? "cmd.exe", ["/d", "/c", path.join(dir, "gradlew.bat"), ...args], options)
    : spawnSync(path.join(dir, "gradlew"), args, options);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  let args = process.argv.slice(2);
  if (args[0] === "--java") {
    console.log(javaExe());
    process.exit(0);
  }
  const project = args.find((arg) => arg.startsWith("--project="));
  args = args.filter((arg) => arg !== project);
  const dir = project ? path.join(root, project.slice("--project=".length)) : modDir;
  const result = runGradle(args.length ? args : ["tasks"], { dir });
  process.exit(result.status ?? 1);
}
