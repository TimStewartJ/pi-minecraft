#!/usr/bin/env node
// Runs the Fabric mod's Gradle wrapper on JDK 25 (Minecraft 26.3 needs it), whatever JAVA_HOME the shell has.
// Usage: node tools/gradle.mjs [--project=server-mod] <gradle args...>    e.g. node tools/gradle.mjs test
// (fabric-mod by default; server-mod is the pi-bot-login server mod)
import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
export const modDir = path.join(root, "fabric-mod");
export const serverModDir = path.join(root, "server-mod");
const exe = process.platform === "win32" ? "java.exe" : "java";

/** JDK 25 home: PI_JAVA_HOME, then the IntelliJ/Gradle-downloaded JDK in ~/.jdks, then JAVA_HOME. */
export function javaHome() {
  const candidates = [process.env.PI_JAVA_HOME, path.join(os.homedir(), ".jdks", "jdk-25.0.3+9"), process.env.JAVA_HOME];
  const home = candidates.find((dir) => dir && existsSync(path.join(dir, "bin", exe)));
  if (!home) throw new Error("JDK 25 not found: set PI_JAVA_HOME to a JDK 25 install");
  return home;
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
  const project = args.find((arg) => arg.startsWith("--project="));
  args = args.filter((arg) => arg !== project);
  const dir = project ? path.join(root, project.slice("--project=".length)) : modDir;
  const result = runGradle(args.length ? args : ["tasks"], { dir });
  process.exit(result.status ?? 1);
}
