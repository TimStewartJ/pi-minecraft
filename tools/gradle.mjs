#!/usr/bin/env node
// Runs the Fabric mod's Gradle wrapper on JDK 25 (Minecraft 26.3 needs it), whatever JAVA_HOME the shell has.
// Usage: node tools/gradle.mjs <gradle args...>    e.g. node tools/gradle.mjs test
import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
export const modDir = path.join(root, "fabric-mod");
const exe = process.platform === "win32" ? "java.exe" : "java";

/** JDK 25 home: PI_JAVA_HOME, then the IntelliJ/Gradle-downloaded JDK in ~/.jdks, then JAVA_HOME. */
export function javaHome() {
  const candidates = [process.env.PI_JAVA_HOME, path.join(os.homedir(), ".jdks", "jdk-25.0.3+9"), process.env.JAVA_HOME];
  const home = candidates.find((dir) => dir && existsSync(path.join(dir, "bin", exe)));
  if (!home) throw new Error("JDK 25 not found: set PI_JAVA_HOME to a JDK 25 install");
  return home;
}

export const javaExe = () => path.join(javaHome(), "bin", exe);

/** Runs gradlew in fabric-mod; `capture` returns output instead of streaming it. */
export function runGradle(args, { capture = false } = {}) {
  const options = { cwd: modDir, env: { ...process.env, JAVA_HOME: javaHome() }, encoding: "utf8", stdio: capture ? "pipe" : "inherit" };
  return process.platform === "win32"
    ? spawnSync(process.env.ComSpec ?? "cmd.exe", ["/d", "/c", path.join(modDir, "gradlew.bat"), ...args], options)
    : spawnSync(path.join(modDir, "gradlew"), args, options);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const result = runGradle(process.argv.slice(2).length ? process.argv.slice(2) : ["tasks"]);
  process.exit(result.status ?? 1);
}
