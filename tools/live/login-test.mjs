#!/usr/bin/env node
// End-to-end test of the bot login (server-mod/, the pi-bot-login server mod, and the client half in the pi-agent mod):
// a local Fabric 26.3 server in online mode with the whitelist and secure chat enforced and max-players 0, the way a
// real server like the live one is set up, and the NPC client joining under an offline name. Checks on the server's log:
//   - with the right secret the bot joins (despite the player limit), and its chat reaches the server
//   - a wrong secret, a secret for another server, another offline name, or a bot taken off the whitelist are refused
//
//   npm run test:login
//   npm run test:login -- --with-account   also join with the Microsoft account HeadlessMC has signed in (a plain
//                                          client: Fabric API and content mods only) and check it sees the bot's chat
//
// Everything stays on 127.0.0.1 in .headless\login-test; content mods in the NPC client (e.g. mightyarchitect) are put
// on the server too, as a server that requires them would have them.
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import path from "node:path";
import { buildServerMod, newSecret, offlineUuid, serverConfig, setClientSecret } from "../bot-login.mjs";
import { Rcon } from "./rcon.mjs";
import {
  agentAct,
  agentStatus,
  createLog,
  headless,
  isAlive,
  killTree,
  mcDir,
  modsDir,
  portInUse,
  prepareClient,
  prepareExtraClient,
  root,
  sleep,
  startClient,
  startServer,
  waitFor,
  writeServerProperties,
} from "./stack.mjs";

const work = path.join(headless, "login-test");
const serverDir = path.join(work, "server");
const serverLog = path.join(work, "server.log");
const SERVER_PORT = 25597;
const RCON_PORT = 25598;
const CLIENT_API_PORT = 3346;
const ADDRESS = `127.0.0.1:${SERVER_PORT}`;
const BOT = "LoginTestBot";
const FABRIC_INSTALLER = "1.1.2";
const withAccount = process.argv.includes("--with-account");
const log = createLog("login");
const failures = [];
let server;
let rcon;
let player;

function loaderVersion() {
  const properties = readFileSync(path.join(root, "fabric-mod", "gradle.properties"), "utf8");
  return /^loader_version=(.+)$/m.exec(properties)[1].trim();
}

/** Jars in the NPC client that add content (blocks, items): a server that has them makes every client need them. */
function contentMods() {
  return readdirSync(modsDir)
    .filter((name) => name.endsWith(".jar") && !/^(pi-agent-fabric-|baritone-|fabric-api-)/.test(name))
    .map((name) => path.join(modsDir, name));
}

async function prepareServer(secret) {
  mkdirSync(path.join(serverDir, "mods"), { recursive: true });
  mkdirSync(path.join(serverDir, "config"), { recursive: true });
  const launcher = path.join(serverDir, "server.jar");
  if (!existsSync(launcher)) {
    log("downloading the Fabric server launcher");
    const url = `https://meta.fabricmc.net/v2/versions/loader/26.3/${loaderVersion()}/${FABRIC_INSTALLER}/server/jar`;
    const response = await fetch(url);
    if (!response.ok) throw new Error(`Fabric server launcher download failed: ${response.status}`);
    writeFileSync(launcher, Buffer.from(await response.arrayBuffer()));
  }
  for (const name of readdirSync(path.join(serverDir, "mods"))) rmSync(path.join(serverDir, "mods", name));
  const fabricApi = readdirSync(modsDir).filter((name) => name.startsWith("fabric-api-")).map((name) => path.join(modsDir, name));
  for (const jar of [buildServerMod(), ...fabricApi, ...contentMods()]) copyFileSync(jar, path.join(serverDir, "mods", path.basename(jar)));
  writeFileSync(path.join(serverDir, "config", "pi-bot-login.json"), serverConfig({ name: BOT, secret }));
  writeFileSync(path.join(serverDir, "eula.txt"), "eula=true\n");
  writeFileSync(path.join(serverDir, "whitelist.json"), "[]\n");
  rmSync(path.join(serverDir, "world"), { recursive: true, force: true });
  const rconPassword = newSecret();
  writeServerProperties(serverDir, {
    "online-mode": true,
    "white-list": true,
    "enforce-whitelist": true,
    "enforce-secure-profile": true,
    "server-ip": "127.0.0.1",
    "server-port": SERVER_PORT,
    // nobody fits: only the bot's player-limit bypass lets it in (one slot for the real account with --with-account)
    "max-players": withAccount ? 1 : 0,
    "level-type": "minecraft:flat",
    difficulty: "peaceful",
    "spawn-protection": 0,
    "view-distance": 4,
    "simulation-distance": 4,
    "enable-rcon": true,
    "rcon.port": RCON_PORT,
    "rcon.password": rconPassword,
    "broadcast-rcon-to-ops": false,
  });
  return rconPassword;
}

const serverText = () => (existsSync(serverLog) ? readFileSync(serverLog, "utf8") : "");

/** Server log lines written after `mark` (a length of the log). */
const serverSince = (mark) => serverText().slice(mark);

function check(condition, what) {
  log(`${condition ? "PASS" : "FAIL"} ${what}`);
  if (!condition) failures.push(what);
}

/** The plain client for --with-account: own game directory with Fabric API and content mods only, no pi-agent. */
function preparePlayer() {
  const mcRoot = path.join(headless, "login-test-player");
  const mods = path.join(mcRoot, "fabric-26.3", "mods");
  mkdirSync(mods, { recursive: true });
  for (const shared of ["assets", "libraries", "versions"]) {
    const link = path.join(mcRoot, shared);
    if (!existsSync(link)) symlinkSync(path.join(mcDir, shared), link, "junction");
  }
  for (const name of readdirSync(mods)) rmSync(path.join(mods, name));
  const fabricApi = readdirSync(modsDir).filter((name) => name.startsWith("fabric-api-")).map((name) => path.join(modsDir, name));
  for (const jar of [...fabricApi, ...contentMods()]) copyFileSync(jar, path.join(mods, path.basename(jar)));
  // without options.txt a fresh client opens its first-launch screens and never joins the --server
  const options = path.join(mcDir, "fabric-26.3", "options.txt");
  if (existsSync(options)) copyFileSync(options, path.join(mcRoot, "fabric-26.3", "options.txt"));
  return mcRoot;
}

/**
 * Starts the bot client under `name` and waits until it is in the world or the server ended its login. Returns
 * { joined, lines (server log of this attempt), clientLog }; the client is still running when it joined.
 */
async function attempt(label, name, bot) {
  const mark = serverText().length;
  const clientLog = path.join(work, `client-${label}.log`);
  log(`${label}: starting the client as ${name}`);
  const client = startClient({ address: ADDRESS, name, logFile: clientLog, mcRoot: bot.mcRoot });
  const ended = new RegExp(`${name} \\(/127\\.0\\.0\\.1:\\d+\\) lost connection|Disconnecting ${name} \\(`);
  const outcome = await waitFor(`${label} to join or be refused`, 180_000, async () => {
    if (!isAlive(client.pid)) throw new Error(`the client exited; see ${clientLog}`);
    if ((await agentStatus(bot.configFile))?.spawned) return { joined: true };
    return ended.test(serverSince(mark)) ? { joined: false } : undefined;
  }, 1_000);
  await sleep(1_000);
  return { ...outcome, client, clientLog, lines: () => serverSince(mark), stop: () => stopClient(client, bot) };
}

async function stopClient(client, bot) {
  try {
    await agentAct({ type: "disconnect" }, bot.configFile);
    await sleep(1_000);
  } catch {
    // not in a world
  }
  killTree(client.pid);
  await sleep(1_000);
}

async function run() {
  for (const port of [SERVER_PORT, RCON_PORT, CLIENT_API_PORT]) {
    if (await portInUse(port)) throw new Error(`port ${port} is in use (another login test?)`);
  }
  mkdirSync(work, { recursive: true });
  await prepareClient(log);
  const secret = newSecret();
  const rconPassword = await prepareServer(secret);

  const bot = prepareExtraClient("login-test-client", CLIENT_API_PORT, { guardian: false });
  // one attempt per launch: rejoining after a refusal would blur which attempt the server log belongs to
  const config = JSON.parse(readFileSync(bot.configFile, "utf8"));
  writeFileSync(bot.configFile, JSON.stringify({ ...config, autoReconnect: false }, null, 2));
  for (const jar of contentMods()) copyFileSync(jar, path.join(bot.gameDir, "mods", path.basename(jar)));
  rmSync(path.join(bot.gameDir, "config", "pi-agent-login.json"), { force: true });

  log(`starting the online-mode test server on ${ADDRESS}`);
  server = startServer(serverDir, serverLog);
  rcon = await waitFor("the server to start", 600_000, async () => {
    if (!isAlive(server.pid)) throw new Error(`the server exited; see ${serverLog}`);
    return await Rcon.connect({ port: RCON_PORT, password: rconPassword, timeoutMs: 1_000 });
  }, 1_000);
  check(serverText().includes(`Bot login enabled for ${BOT}`), "the server mod loaded its config");
  const added = await rcon.command("botlogin whitelist add");
  check(added.includes(offlineUuid(BOT)), `botlogin whitelist add uses the offline UUID (${added.trim()})`);

  if (withAccount) {
    // the test doesn't know the account's name: the first join is refused by the whitelist and names it
    log("joining with the signed-in Microsoft account (plain client: no pi-agent, no bot login mod)");
    const playerRoot = preparePlayer();
    const playerLog = path.join(work, "client-account.log");
    let mark = serverText().length;
    player = startClient({ address: ADDRESS, name: "", logFile: playerLog, mcRoot: playerRoot, account: true });
    const refused = await waitFor("the account's first join", 180_000, async () => {
      if (!isAlive(player.pid)) throw new Error("the account client exited; see client-account.log");
      return /UUID of player (\w+) is [0-9a-f-]+[\s\S]*not white-listed/.exec(serverSince(mark));
    }, 1_000);
    killTree(player.pid);
    log(`whitelisting ${refused[1]}: ${(await rcon.command(`whitelist add ${refused[1]}`)).trim()}`);
    mark = serverText().length;
    player = startClient({ address: ADDRESS, name: "", logFile: playerLog, mcRoot: playerRoot, account: true });
    await waitFor("the account to join", 180_000, async () => {
      if (!isAlive(player.pid)) throw new Error("the account client exited; see client-account.log");
      return serverSince(mark).includes(`${refused[1]}[/127.0.0.1`);
    }, 1_000);
    check(true, `${refused[1]} joined through Mojang authentication with a plain client`);
  }

  // 1. the right secret: joins although no slot is free, and can chat with secure chat enforced
  setClientSecret(ADDRESS, secret, bot.gameDir);
  const good = await attempt("right-secret", BOT, bot);
  check(good.joined, "the bot joins with the right secret");
  check(good.lines().includes(`${BOT} (/127.0.0.1`) && good.lines().includes("proved the bot login secret"), "the server logged the proof");
  if (good.joined) {
    const result = await agentAct({ type: "chat", message: "hello from the login test" }, bot.configFile);
    check(result.ok === true, `the chat action succeeded (${result.message ?? ""})`);
    await waitFor("the chat line on the server", 15_000, () => good.lines().includes(`<${BOT}> hello from the login test`)).then(
      () => check(true, "the bot's chat reached the server"),
      () => check(false, "the bot's chat reached the server"),
    );
    if (withAccount) {
      await sleep(2_000);
      const seen = readFileSync(path.join(work, "client-account.log"), "utf8").includes(`<${BOT}> hello from the login test`);
      check(seen, "the plain client shows the bot's chat");
    }
  }
  await good.stop();

  // 2. a wrong secret
  setClientSecret(ADDRESS, newSecret(), bot.gameDir);
  const wrong = await attempt("wrong-secret", BOT, bot);
  check(!wrong.joined && wrong.lines().includes("Bot login proof invalid"), "a wrong secret is refused");
  check(readFileSync(wrong.clientLog, "utf8").includes("the server refused the login: Bot login proof invalid"), "the client logs why it was refused");
  await wrong.stop();

  // 3. a secret for another server only: the client does not answer
  setClientSecret(ADDRESS, undefined, bot.gameDir);
  setClientSecret("other.example.org", secret, bot.gameDir);
  const other = await attempt("other-server-secret", BOT, bot);
  check(!other.joined && other.lines().includes("Bot login proof missing"), "a client without this server's secret is refused");
  check(readFileSync(other.clientLog, "utf8").includes("has no secret for it; declining"), "the client declined to answer another server's challenge");
  await other.stop();

  // 4. another offline name goes through Mojang authentication and fails there
  setClientSecret(ADDRESS, secret, bot.gameDir);
  const stranger = await attempt("other-name", "LoginTestOther", bot);
  check(!stranger.joined && !stranger.lines().includes("bot login for"), "another offline name gets no bypass");
  await stranger.stop();

  // 5. the whitelist still applies to the bot
  const removed = await rcon.command("botlogin whitelist remove");
  check(removed.includes("Removed from the whitelist"), `botlogin whitelist remove (${removed.trim()})`);
  const unlisted = await attempt("not-whitelisted", BOT, bot);
  check(!unlisted.joined && /not white-listed/i.test(unlisted.lines()), "a bot taken off the whitelist is refused");
  await unlisted.stop();
}

async function shutdown() {
  if (player) killTree(player.pid);
  try {
    await rcon?.command("stop");
    await waitFor("the server to stop", 60_000, () => !isAlive(server.pid), 500);
  } catch {
    if (server) killTree(server.pid);
  }
  rcon?.close();
}

try {
  await run();
} catch (error) {
  failures.push(error.message);
  log(`error: ${error.message}`);
} finally {
  await shutdown();
}
log(failures.length ? `${failures.length} failed:\n  ${failures.join("\n  ")}` : "all passed");
process.exit(failures.length ? 1 : 0);
