// Shared pieces of the local NPC stack, used by the live test (tools/live/live-test.mjs) and the local launcher
// (tools/npc-local.mjs): the isolated HeadlessMC client in <repo>\.headless with the pi-agent mod and Baritone, vanilla
// 26.3 servers managed by HeadlessMC, and process helpers. Everything stays inside .headless; nothing touches
// %APPDATA%\.minecraft or HeadlessMC's per-user folders.
import { spawn, spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { copyFileSync, existsSync, mkdirSync, openSync, readdirSync, readFileSync, rmSync, statSync, symlinkSync, writeFileSync } from "node:fs";
import net from "node:net";
import path from "node:path";
import { javaExe, root, runGradle } from "../gradle.mjs";
import { accountlessDataHome } from "./accountless.mjs";

export { root };
export const headless = path.join(root, ".headless");
export const mcDir = path.join(headless, "mc");
export const gameDir = path.join(mcDir, "fabric-26.3");
export const modsDir = path.join(gameDir, "mods");
/** The client mod's config: API port and token. */
export const agentConfigFile = path.join(gameDir, "config", "pi-agent.json");
export const java = javaExe();
export const HMC_VERSION = "3.0.0-RC8";
export const MC_VERSION = "26.3";
/**
 * The NPC's offline player name everywhere (npc:local, test:live, bench): `--name=` or `PI_NPC_NAME` override it. An
 * offline name only works on offline-mode servers; it is never a real account.
 */
export const DEFAULT_NPC_NAME = process.env.PI_NPC_NAME?.trim() || "Alex";
/** Heap for the headless client; it uses well under 1 GB of it on a small world. */
export const CLIENT_HEAP = "2G";
/**
 * JVM options of the NPC's client (and of every client a person or a test plays). They come after the version's own
 * defaults (26.3: -Xms2G -Xmx4G -XX:+AlwaysPreTouch, G1 with 32 MB regions), so the whole 2 GB heap is committed and
 * touched at start: about 2.5 GB resident from the first minute.
 */
export const CLIENT_JVM = `-Xmx${CLIENT_HEAP} -XX:StackShadowPages=32`;
/**
 * JVM options of a scripted player's client (the bench's Steve), which only chats, walks and acts through the mod's API.
 * Same collector and pause goal as the NPC's, same mods, view distance and options; only the heap is smaller and grows
 * as it needs instead of being committed and touched up front (on a superflat bench world Steve keeps about 350 MB live,
 * with 700 MB committed). The server does not see a client's heap: what it loads and simulates around Steve, and so what
 * the NPC meets, is unchanged.
 */
export const SCRIPTED_PLAYER_JVM = [
  "-Xms256M",
  "-Xmx1G",
  "-XX:-AlwaysPreTouch",
  "-XX:StackShadowPages=32",
].join(" ");
/**
 * JVM options of the HeadlessMC launcher process itself (`--jvm` sets the game's): once the game runs, it only waits
 * for it and passes its output on (its heap peaks near 40 MB while launching). Without them Java sizes it for this
 * machine and it keeps about 200 MB resident beside each client; with them about 155 MB.
 */
export const LIGHT_LAUNCHER_JVM = ["-Xmx128M", "-Xss512K", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1"];

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

export function createLog(prefix) {
  const started = Date.now();
  return (message) => console.log(`[${prefix} ${((Date.now() - started) / 1000).toFixed(1).padStart(5)}s] ${message}`);
}

export async function waitFor(what, timeoutMs, check, intervalMs = 250) {
  const deadline = Date.now() + timeoutMs;
  let lastError;
  while (Date.now() < deadline) {
    try {
      const value = await check();
      if (value) return value;
    } catch (error) {
      lastError = error;
    }
    await sleep(intervalMs);
  }
  throw new Error(`timed out after ${timeoutMs} ms waiting for ${what}${lastError ? ` (${lastError.message})` : ""}`);
}

export function isAlive(pid) {
  if (!pid) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
}

export function killTree(pid) {
  if (!isAlive(pid)) return;
  if (process.platform === "win32") spawnSync("taskkill", ["/PID", String(pid), "/T", "/F"], { stdio: "ignore" });
  else process.kill(-pid, "SIGTERM");
}

/** Whether something already listens on a local TCP port. */
export function portInUse(port) {
  return new Promise((resolve) => {
    const socket = net.connect({ host: "127.0.0.1", port });
    socket.once("connect", () => {
      socket.destroy();
      resolve(true);
    });
    socket.once("error", () => resolve(false));
    socket.setTimeout(1_000, () => {
      socket.destroy();
      resolve(false);
    });
  });
}

function hmcEnv(dataHome = path.join(headless, "xdg", "data")) {
  return {
    ...process.env,
    XDG_DATA_HOME: dataHome,
    XDG_CONFIG_HOME: path.join(headless, "xdg", "config"),
    XDG_STATE_HOME: path.join(headless, "xdg", "state"),
    XDG_CACHE_HOME: path.join(headless, "xdg", "cache"),
  };
}

function hmcArgs(...rest) {
  return hmcArgsFor(mcDir, ...rest);
}

function hmcArgsFor(mcRoot, ...rest) {
  return hmcArgsWith([], mcRoot, ...rest);
}

function hmcArgsWith(launcherJvm, mcRoot, ...rest) {
  return [...launcherJvm, `-Dhmc.files.mc=${mcRoot}`, "-Dhmc.jline.enabled=false", "-Dhmc.assets.dummy=true", "-jar", path.join(headless, "bin", "headlessmc.jar"), ...rest];
}

function hmc(...rest) {
  const result = spawnSync(java, hmcArgs(...rest), { env: hmcEnv(), encoding: "utf8" });
  if (result.status !== 0) throw new Error(`headlessmc ${rest.join(" ")} failed:\n${result.stdout}\n${result.stderr}`);
  return result.stdout;
}

/** Downloads HeadlessMC if needed, builds the mod (incremental) and installs it, Baritone and Fabric API into the client. */
export async function prepareClient(log) {
  if (!existsSync(java)) throw new Error(`Java 25 not found at ${java}; set PI_JAVA_HOME`);
  const hmcJar = path.join(headless, "bin", "headlessmc.jar");
  if (!existsSync(hmcJar)) {
    log(`downloading HeadlessMC ${HMC_VERSION}`);
    mkdirSync(path.dirname(hmcJar), { recursive: true });
    const response = await fetch(`https://github.com/headlesshq/headlessmc/releases/download/${HMC_VERSION}/headlessmc.jar`);
    if (!response.ok) throw new Error(`HeadlessMC download failed: ${response.status}`);
    writeFileSync(hmcJar, Buffer.from(await response.arrayBuffer()));
  }

  // a bench pins the jar it built first (PI_MOD_JAR): the source may move on while it runs
  if (!process.env.PI_MOD_JAR) {
    log("building the pi-agent mod (incremental)");
    const gradle = runGradle(["jar", "fetchBaritone", "--console=plain", "-q"], { capture: true });
    if (gradle.status !== 0) throw new Error(`mod build failed:\n${gradle.stdout}\n${gradle.stderr}`);
  }

  if (!existsSync(modsDir) || !readdirSync(modsDir).some((name) => name.startsWith("fabric-api-"))) {
    log("installing Fabric API into the headless client");
    hmc("mod", "add", "mod", "fabric-api", "fabric", MC_VERSION);
  }
  try {
    installMods(modsDir);
  } catch (error) {
    // Windows locks the jars of a running client (npc:local): it keeps its mods until it restarts
    if (!["EBUSY", "EPERM"].includes(error.code)) throw error;
    log("the main client is running and keeps its current mod jars until it restarts");
  }
}

/** The mod jars every NPC client needs: the freshly built pi-agent mod, Baritone and Fabric API. */
function modJars() {
  const libs = path.join(root, "fabric-mod", "build", "libs");
  const modJar = process.env.PI_MOD_JAR || readdirSync(libs)
    .filter((name) => name.startsWith("pi-agent-fabric-") && name.endsWith(".jar") && !name.includes("sources"))
    .map((name) => path.join(libs, name))
    .sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)[0];
  if (!modJar) throw new Error("no pi-agent jar in fabric-mod/build/libs");
  const deps = path.join(root, "fabric-mod", "build", "deps");
  const baritone = readdirSync(deps).filter((name) => name.startsWith("baritone-api-fabric-")).map((name) => path.join(deps, name));
  const fabricApi = readdirSync(modsDir).filter((name) => name.startsWith("fabric-api-")).map((name) => path.join(modsDir, name));
  return [modJar, ...baritone, ...fabricApi];
}

/** Puts exactly {@link modJars} into a mods folder (other pi-agent versions are removed). */
function installMods(dir) {
  mkdirSync(dir, { recursive: true });
  const jars = modJars();
  const names = new Set(jars.map((jar) => path.basename(jar)));
  for (const name of readdirSync(dir)) {
    if (name.endsWith(".jar") && name.startsWith("pi-agent-fabric-") && !names.has(name)) rmSync(path.join(dir, name));
  }
  for (const jar of jars) {
    const target = path.join(dir, path.basename(jar));
    if (path.resolve(jar) !== path.resolve(target)) copyFileSync(jar, target);
  }
}

/** Directory of a HeadlessMC-managed vanilla server, installed on first use. */
export function installServer(name, log) {
  const dir = path.join(headless, "xdg", "data", "headlessmc", "server", name);
  if (!existsSync(path.join(dir, "server.jar"))) {
    log(`installing the vanilla ${MC_VERSION} server "${name}"`);
    hmc("server", "add", "-n", name, "vanilla", MC_VERSION);
  }
  writeFileSync(path.join(dir, "eula.txt"), "eula=true\n");
  return dir;
}

/** Writes server.properties from an object; `:` in values is escaped as the format requires. */
export function writeServerProperties(dir, properties) {
  const lines = Object.entries(properties).map(([key, value]) => `${key}=${String(value).replace(/:/g, "\\:")}`);
  writeFileSync(path.join(dir, "server.properties"), `${lines.join("\n")}\n`);
}

/** Starts a server in its own process group (Ctrl+C in this console does not reach it, so it can be stopped cleanly). */
export function startServer(dir, logFile, heap = "2G") {
  const out = openSync(logFile, "w");
  const server = spawn(java, [`-Xmx${heap}`, "-jar", "server.jar", "nogui"], { cwd: dir, stdio: ["ignore", out, out], detached: true, windowsHide: true });
  server.unref();
  return server;
}

/**
 * A second headless client with its own game directory (`.headless/<name>`) for a scripted extra player. It shares
 * the main client's versions, libraries and assets through directory junctions, gets a copy of its mods, and its mod
 * API listens on `port` (same token as the main client). Call after {@link prepareClient}.
 */
export function prepareExtraClient(name, port, { guardian = true } = {}) {
  const mcRoot = path.join(headless, name);
  const game = path.join(mcRoot, path.basename(gameDir));
  mkdirSync(path.join(game, "mods"), { recursive: true });
  mkdirSync(path.join(game, "config"), { recursive: true });
  for (const shared of ["assets", "libraries", "versions"]) {
    const link = path.join(mcRoot, shared);
    if (!existsSync(link)) symlinkSync(path.join(mcDir, shared), link, "junction");
  }
  for (const file of readdirSync(path.join(game, "mods"))) rmSync(path.join(game, "mods", file));
  installMods(path.join(game, "mods"));

  // the same token as the main client when it has one (any 16+ characters work)
  const token = existsSync(agentConfigFile) ? JSON.parse(readFileSync(agentConfigFile, "utf8")).token : randomBytes(32).toString("hex");
  const configFile = path.join(game, "config", "pi-agent.json");
  writeFileSync(configFile, JSON.stringify({ port, token, autoRespawn: true, autoReconnect: true, guardian }, null, 2));
  if (existsSync(path.join(gameDir, "options.txt"))) copyFileSync(path.join(gameDir, "options.txt"), path.join(game, "options.txt"));
  return { mcRoot, gameDir: game, configFile };
}

/**
 * Sets the client's master volume to 0 in its options.txt: the bots and test clients run on this desktop and should
 * not be heard. A client without options.txt is left alone (a missing file means first-launch screens instead of
 * joining the server; the first run writes one, muted from the next start on).
 */
export function muteClient(game) {
  const file = path.join(game, "options.txt");
  if (!existsSync(file)) return;
  const lines = readFileSync(file, "utf8").split(/\r?\n/).filter((line) => line.length > 0 && !line.startsWith("soundCategory_master:"));
  lines.push("soundCategory_master:0.0");
  writeFileSync(file, `${lines.join("\n")}\n`);
}

/**
 * Starts the headless client as an offline player that joins `address` (`mcRoot`: see {@link prepareExtraClient}).
 * `account: true` logs in with the Microsoft account HeadlessMC has signed in instead (`name` is then ignored).
 * `accountless: true` (the bench's clients, which only join offline-mode servers) hides HeadlessMC's signed-in accounts
 * from the launch, so no real access token is on the game's command line ({@link accountlessDataHome}).
 * `jvm`: the game's JVM options ({@link CLIENT_JVM} or {@link SCRIPTED_PLAYER_JVM}); `launcherJvm`: the launcher's
 * ({@link LIGHT_LAUNCHER_JVM}, or none: Java's defaults).
 */
export function startClient({ address, name, logFile, mcRoot = mcDir, account = false, accountless = false, jvm = CLIENT_JVM, launcherJvm = [] }) {
  if (account && accountless) throw new Error("startClient: account and accountless exclude each other");
  muteClient(path.join(mcRoot, path.basename(gameDir)));
  const out = openSync(logFile, "w");
  const login = account ? [] : ["--offline"];
  const game = account ? [] : ["--game", `--username ${name}`];
  const env = accountless ? hmcEnv(accountlessDataHome(mcRoot)) : hmcEnv();
  const client = spawn(
    java,
    hmcArgsWith(
      launcherJvm,
      mcRoot,
      "launch", "fabric", MC_VERSION, "--headless", ...login, "-eula", "--server", address,
      ...game, "--jvm", jvm,
    ),
    { env, stdio: ["ignore", out, out], detached: true, windowsHide: true },
  );
  client.unref();
  return client;
}

/** The mod's /status if a pi-agent client answers on the configured port, else undefined. */
export async function agentStatus(configFile = agentConfigFile) {
  try {
    const config = JSON.parse(readFileSync(configFile, "utf8"));
    const response = await fetch(`http://127.0.0.1:${config.port}/status`, {
      headers: { authorization: `Bearer ${config.token}` },
      signal: AbortSignal.timeout(2_000),
    });
    return response.ok ? await response.json() : undefined;
  } catch {
    return undefined;
  }
}

/** POST /observe on the mod (scripted players): what the client sees around it, entities with their ids. */
export async function agentObserve(request = {}, configFile = agentConfigFile) {
  const config = JSON.parse(readFileSync(configFile, "utf8"));
  const response = await fetch(`http://127.0.0.1:${config.port}/observe`, {
    method: "POST",
    headers: { authorization: `Bearer ${config.token}`, "content-type": "application/json" },
    body: JSON.stringify(request),
    signal: AbortSignal.timeout(5_000),
  });
  if (!response.ok) throw new Error(`observe: ${response.status} ${await response.text()}`);
  return await response.json();
}

/** POST /act on the mod (operator use, scripted players). Waits up to `timeoutMs` for the action to finish. */
export async function agentAct(body, configFile = agentConfigFile, timeoutMs = 10_000) {
  const config = JSON.parse(readFileSync(configFile, "utf8"));
  const response = await fetch(`http://127.0.0.1:${config.port}/act`, {
    method: "POST",
    headers: { authorization: `Bearer ${config.token}`, "content-type": "application/json" },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs),
  });
  return await response.json();
}
