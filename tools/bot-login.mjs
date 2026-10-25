#!/usr/bin/env node
// Sets up the bot login for an online-mode server that runs the pi-bot-login server mod (server-mod/): the NPC then
// joins under its offline name without a Mojang account, after proving a shared secret. See server-mod/README.md.
//
//   npm run bot-login -- --server=mc.example.org --name=Dobby
//   npm run bot-login -- --server=mc.example.org --name=Dobby --allow=100.64.0.5   accept the bot only from this IP
//   npm run bot-login -- --server=mc.example.org --name=Dobby --new-secret          replace the secret
//
// It writes the secret into the NPC client's config/pi-agent-login.json (the client answers only that server) and
// puts what the server needs in .headless\bot-login\<server>\: mods\pi-bot-login-*.jar, config\pi-bot-login.json and
// INSTALL.txt. Both copies of the secret stay out of git (.headless is ignored).
import { createHash, randomBytes } from "node:crypto";
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { root, runGradle, serverModDir } from "./gradle.mjs";

const headless = path.join(root, ".headless");
/** The main NPC client's game directory (see tools/live/stack.mjs). */
const clientGameDir = path.join(headless, "mc", "fabric-26.3");
const DEFAULT_PORT = 25565;

/** host:port in lower case with Minecraft's default port; the same rule as the client mod's BotLogin.normalize. */
export function normalizeAddress(address) {
  const value = address.trim().toLowerCase();
  const colon = value.lastIndexOf(":");
  const hasPort = colon > 0 && colon < value.length - 1 && /^\d+$/.test(value.slice(colon + 1)) && (value.indexOf(":") === colon || value.startsWith("["));
  return hasPort ? value : `${value}:${DEFAULT_PORT}`;
}

export const loginConfigFile = (gameDir = clientGameDir) => path.join(gameDir, "config", "pi-agent-login.json");

function readLoginConfig(gameDir) {
  const file = loginConfigFile(gameDir);
  return existsSync(file) ? JSON.parse(readFileSync(file, "utf8")) : {};
}

/** The bot login secret a client has for `server`, if any. */
export function clientSecret(server, gameDir = clientGameDir) {
  const servers = readLoginConfig(gameDir).servers ?? {};
  const wanted = normalizeAddress(server);
  return Object.entries(servers).find(([address]) => normalizeAddress(address) === wanted)?.[1];
}

/** Stores (or with `secret` undefined removes) a client's bot login secret for `server`. */
export function setClientSecret(server, secret, gameDir = clientGameDir) {
  const config = readLoginConfig(gameDir);
  const wanted = normalizeAddress(server);
  const servers = Object.fromEntries(Object.entries(config.servers ?? {}).filter(([address]) => normalizeAddress(address) !== wanted));
  if (secret !== undefined) servers[server] = secret;
  mkdirSync(path.dirname(loginConfigFile(gameDir)), { recursive: true });
  writeFileSync(loginConfigFile(gameDir), `${JSON.stringify({ ...config, servers }, null, 2)}\n`);
}

export const newSecret = () => randomBytes(32).toString("hex");

/** Builds the server mod and returns its jar. */
export function buildServerMod() {
  const gradle = runGradle(["jar", "--console=plain", "-q"], { capture: true, dir: serverModDir });
  if (gradle.status !== 0) throw new Error(`server mod build failed:\n${gradle.stdout}\n${gradle.stderr}`);
  const libs = path.join(serverModDir, "build", "libs");
  const jar = readdirSync(libs)
    .filter((name) => name.startsWith("pi-bot-login-") && name.endsWith(".jar") && !name.includes("sources"))
    .map((name) => path.join(libs, name))
    .sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)[0];
  if (!jar) throw new Error("no pi-bot-login jar in server-mod/build/libs");
  return jar;
}

/** The server's config/pi-bot-login.json contents. */
export function serverConfig({ name, secret, allow = [], bypassPlayerLimit = true }) {
  return `${JSON.stringify({ botName: name, secret, allowedAddresses: allow, bypassPlayerLimit }, null, 2)}\n`;
}

/** Offline-mode UUID of a name (what the server gives the bot): UUID v3 of "OfflinePlayer:<name>". */
export function offlineUuid(name) {
  const bytes = createHash("md5").update(`OfflinePlayer:${name}`).digest();
  bytes[6] = (bytes[6] & 0x0f) | 0x30;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = bytes.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

async function main() {
  const option = (name) => process.argv.find((arg) => arg.startsWith(`--${name}=`))?.slice(name.length + 3);
  const server = option("server");
  const name = option("name");
  if (!server || !name) throw new Error("usage: npm run bot-login -- --server=<host[:port]> --name=<bot name> [--allow=<ip,...>] [--new-secret] [--no-limit-bypass]");
  if (!/^[A-Za-z0-9_]{3,16}$/.test(name)) throw new Error(`invalid name: ${name}`);
  const allow = (option("allow") ?? "").split(",").map((value) => value.trim()).filter(Boolean);

  const existing = clientSecret(server);
  const secret = existing && !process.argv.includes("--new-secret") ? existing : newSecret();
  setClientSecret(server, secret);

  const jar = buildServerMod();
  const bundle = path.join(headless, "bot-login", normalizeAddress(server).replace(/[^a-z0-9.-]+/g, "_"));
  rmSync(bundle, { recursive: true, force: true });
  mkdirSync(path.join(bundle, "mods"), { recursive: true });
  mkdirSync(path.join(bundle, "config"), { recursive: true });
  copyFileSync(jar, path.join(bundle, "mods", path.basename(jar)));
  writeFileSync(path.join(bundle, "config", "pi-bot-login.json"), serverConfig({ name, secret, allow, bypassPlayerLimit: !process.argv.includes("--no-limit-bypass") }));
  const uuid = offlineUuid(name);
  writeFileSync(
    path.join(bundle, "INSTALL.txt"),
    [
      `Bot login for ${name} on ${server}`,
      "",
      "On the server (a Fabric 26.3 server with Fabric API, online-mode=true):",
      `  1. Copy mods\\${path.basename(jar)} into the server's mods folder.`,
      "  2. Copy config\\pi-bot-login.json into the server's config folder. It holds the secret: keep it private.",
      "  3. Restart the server. Its log says: Bot login enabled for " + name,
      `  4. In the server console: botlogin whitelist add   (adds ${name} with its offline UUID ${uuid})`,
      "     (The vanilla /whitelist add looks the name up with Mojang and would whitelist a different account.)",
      "  5. Check with: botlogin status",
      "",
      "Players need nothing new. Other names still log in with Mojang; the whitelist, bans and ops work as before.",
      `To revoke: botlogin whitelist remove, or delete the config file and run botlogin reload.`,
      "",
    ].join("\r\n"),
  );

  console.log(`[bot-login] ${existing && secret === existing ? "kept the existing" : "new"} secret for ${server}; the NPC client answers only that server`);
  console.log(`[bot-login] server files: ${bundle}`);
  console.log(`[bot-login] ${name}'s offline UUID: ${uuid}`);
  console.log(`[bot-login] then: npm run npc:local -- --server=${server} --name=${name}`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((error) => {
    console.error(`[bot-login] ${error.message}`);
    process.exit(1);
  });
}
