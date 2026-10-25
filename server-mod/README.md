# pi-bot-login (server mod)

A Fabric 26.3 server mod that lets one bot (the pi-minecraft NPC, which has no Mojang account) join an **online-mode**
server under an offline name, without weakening anything for real players. The client half is built into the
pi-agent mod (`fabric-mod/`, `BotLogin` and `BotLoginResponder`); players need nothing new.

## How the login works

1. A player connects. If the name is not the configured `botName` (or the address is not in `allowedAddresses`),
   vanilla takes over: Mojang authentication, then whitelist, bans and the player limit.
2. For the bot name, Mojang authentication is skipped and the connection gets the name's offline profile. The server
   sends a fresh 32-byte random challenge over the login query channel `pi_bot_login:proof`.
3. The client answers with `HMAC-SHA256(secret, "pi-bot-login-v1" 0 lowercase(name) 0 challenge)`, but only if its
   `config/pi-agent-login.json` has a secret for the address it is connecting to. Another server cannot collect
   answers to relay.
4. A missing or wrong answer disconnects the client ("Bot login proof missing/invalid") before the whitelist check and
   before a player exists. With the right answer the login continues as vanilla: whitelist, bans, then the player
   limit (which the bot skips if `bypassPlayerLimit` is on).

Once in, the bot is an ordinary survival player. Its client has no Mojang chat key, so with `enforce-secure-profile`
its chat, `/msg` and `/me` are relayed as server-originated chat: players see `<Dobby> text`, the server log marks it
`[Not Secure]`. Everyone else's chat stays signed.

What it does not give you: the bot's connection is not encrypted (Minecraft only encrypts after Mojang
authentication), so its traffic, not the secret, is readable on the network path. Use `allowedAddresses` with a
private network such as Tailscale if that matters.

## Install

On the NPC's PC: `npm run bot-login -- --server=<host[:port]> --name=<bot name> [--allow=<ip,...>]`. It stores the
secret for the NPC client and writes `.headless\bot-login\<server>\` with:

- `mods\pi-bot-login-26.3-<version>.jar`: into the server's `mods` folder (the server needs Fabric API);
- `config\pi-bot-login.json`: into the server's `config` folder (it holds the secret);
- `INSTALL.txt`: these steps for the server's admin.

Restart the server (its log says `Bot login enabled for <name>`), then in the console: `botlogin whitelist add`. The
vanilla `/whitelist add <name>` would look the name up with Mojang and whitelist a different (real) account.

## Config (`config/pi-bot-login.json`)

```json
{
  "botName": "Dobby",
  "secret": "<64 hex characters>",
  "allowedAddresses": ["100.64.0.5"],
  "bypassPlayerLimit": true
}
```

`allowedAddresses` empty or missing: any address. A missing file, an invalid name or a secret shorter than 32
characters disables the bypass (the server then behaves as vanilla).

## Commands (admins, level 3)

- `botlogin` / `botlogin status`: bot name, offline UUID, whitelisted or not, allowed addresses
- `botlogin whitelist add` / `botlogin whitelist remove` (remove also kicks the bot)
- `botlogin reload`: reread the config (rotate the secret without a restart)

## Build and test

`node tools/gradle.mjs --project=server-mod build` (jar in `build/libs`, unit tests included; also part of
`npm run test:fast`). `npm run test:login` runs the whole thing against a local online-mode server.
