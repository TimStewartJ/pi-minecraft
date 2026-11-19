import { existsSync, mkdirSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it } from "vitest";
import { accountlessDataHome } from "./accountless.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
const headless = path.join(here, "..", "..", ".headless");
// scratch space inside the repository's ignored .headless folder
const scratch = path.join(headless, `vitest-accountless-${process.pid}`);

afterEach(() => rmSync(scratch, { recursive: true, force: true }));

describe("accountlessDataHome", () => {
  it("gives a client a HeadlessMC data directory of its own with no accounts in it", () => {
    const mcRoot = path.join(scratch, "bench-npc-1");
    const auth = path.join(mcRoot, "hmc-data", "headlessmc", ".auth");
    mkdirSync(path.join(auth, "default"), { recursive: true });
    writeFileSync(path.join(auth, "default", ".accounts.json"), "{}");

    const dataHome = accountlessDataHome(mcRoot);

    expect(path.relative(mcRoot, dataHome).startsWith("..")).toBe(false);
    expect(path.resolve(dataHome)).not.toBe(path.resolve(headless, "xdg", "data"));
    expect(existsSync(auth)).toBe(false);
    expect(readdirSync(path.join(dataHome, "headlessmc"))).toEqual([]);
  });
});
