import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { javaHome } from "./gradle.mjs";

describe("finding JDK 25", () => {
  const exe = process.platform === "win32" ? "java.exe" : "java";
  let dir: string;
  const jdk = (name: string, version: string) => {
    const home = path.join(dir, name);
    mkdirSync(path.join(home, "bin"), { recursive: true });
    writeFileSync(path.join(home, "bin", exe), "");
    writeFileSync(path.join(home, "release"), `IMPLEMENTOR="x"\nJAVA_VERSION="${version}"\n`);
    return home;
  };
  beforeEach(() => void (dir = mkdtempSync(path.join(os.tmpdir(), "npc-jdk-"))));
  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  it("passes over other versions in ~/.jdks, JAVA_HOME and PATH", () => {
    jdk(path.join(".jdks", "corretto-21"), "21.0.4");
    const old = jdk("java17", "17.0.9");
    const right = jdk("java25", "25");
    const env = { JAVA_HOME: old, PATH: [path.join(old, "bin"), path.join(right, "bin")].join(path.delimiter) };
    expect(javaHome({ env, home: dir })).toBe(right);
    const downloaded = jdk(path.join(".jdks", "temurin-25.0.1"), "25.0.1");
    expect(javaHome({ env, home: dir })).toBe(downloaded);
  });

  it("takes PI_JAVA_HOME as it is, and says what to do when there is no JDK 25", () => {
    const early = jdk("java26", "26-ea");
    expect(javaHome({ env: { PI_JAVA_HOME: early }, home: dir })).toBe(early);
    expect(() => javaHome({ env: { JAVA_HOME: early, PATH: "" }, home: dir })).toThrow(/JDK 25 not found: install one/);
    expect(() => javaHome({ env: { PI_JAVA_HOME: path.join(dir, "gone") }, home: dir })).toThrow(/PI_JAVA_HOME has no bin/);
  });
});
