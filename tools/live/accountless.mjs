import { mkdirSync, rmSync } from "node:fs";
import path from "node:path";

/**
 * A HeadlessMC data directory of the client's own (`<mcRoot>\hmc-data`) that holds no accounts. HeadlessMC keeps its
 * signed-in accounts in the shared one (`.headless\xdg\data\headlessmc\.auth`), and `--offline` still launches with the
 * last one used, its Microsoft access token on the game's command line where any local process can read it. With no
 * account HeadlessMC uses its built-in offline account (fixed UUID, empty access token) and `--username` names the player.
 */
export function accountlessDataHome(mcRoot) {
  const dataHome = path.join(mcRoot, "hmc-data");
  rmSync(path.join(dataHome, "headlessmc", ".auth"), { recursive: true, force: true });
  mkdirSync(path.join(dataHome, "headlessmc"), { recursive: true });
  return dataHome;
}
