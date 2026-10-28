# Agent guidance

This repo is a Pi-native Minecraft NPC: Pi is the brain, a real Minecraft client running the pi-agent Fabric mod is
the body. It is not a standalone agent runtime.

## Boundaries

- Pi owns the agent loop, model calls, memory/session context, reasoning, and tool selection.
- The pi-agent mod (`fabric-mod/`) owns turning an action into real player input in the client: keys, clicks, the
  game mode's block code, Baritone, and the tick-level combat reflex (the guardian: fights, escapes, eats after). It
  never uses commands, block setting, item giving or teleporting.
- The TypeScript side (`src/`) owns the contract: typed tools, event normalization, observations, action results,
  the survival watchdog (keeps Pi informed about fights and deaths), the control API, and Pi integration.
- `server-mod/` (pi-bot-login) is the only server-side code: it lets the NPC's offline name join an online-mode
  server after a secret proof. It must never weaken authentication, the whitelist or bans for anyone else.
- Do not stream raw tick-level world state into an LLM. Summarize and wake the agent only for meaningful events.

## Design principles

- Tools are a survival player's primitives. Do not add single-purpose task tools (build a dock, build a house); goals
  are plans Pi makes from the primitives.
- Prefer small typed tools over broad string-command or raw-API escape hatches.
- Treat safety as part of the action path (validation in the mod), not only prompt instructions. Exception, by the
  user's choice: what may be broken, gathered or burned is not hardcoded by kind. The agent judges (minecraft_survey
  gives it the facts) and records its decisions as areas; the mod enforces the agent's areas on every break.
- Leave no mess: whatever the bot puts down only for itself (pillars, footholds, scaffolding, a crafting table for one
  craft) goes on the litter list and is taken away; every block it changes goes in the change ledger, which jobs,
  `minecraft_changes`, `minecraft_undo` and the bench's mess metric read. Give the agent facts about its changes and the
  land; do not add rules that make it more cautious.
- A failed action must reach Pi with its reason.
- Keep the NPC resilient: respawn, rejoin, surface errors, preserve useful state.

## Validation

Run `npm run test:fast` for every change, `npm run test:login` for bot login changes (server-mod/, BotLogin), `npm run test:game` for mod changes and `npm run test:live` for changes that
cross the stack. In-game and live tests must check results on the server, not only the API's answer.
