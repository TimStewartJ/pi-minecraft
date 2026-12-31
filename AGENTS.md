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

## Generalization rules

The NPC is a showcase and benchmark of general agentic ability, so its skill must not be written in for particular goals.

- We provide facts from the game and player-level actions (motor skills); the model provides strategy. Goals and
  their steps belong to the agent.
- A new motor skill is one action a player would recognise, used by at least two unrelated goals.
- A fix for a failure must also help an unrelated scenario; its commit names both.
- What the model sees and the decision code do not name goal-specific things (portal, obsidian, stronghold, blaze,
  dragon, …). Scenarios (`tools/bench/**`, game test scenarios) may.

The last rule is enforced by `src/pi/goal-words.test.ts` (part of `npm run test:fast`). It builds the system prompt
for every personality and the real tool objects (names, descriptions, snippets, parameter schemas), and reads the
source of `src/` (runner notices, chat prompts, decision code) and the mod's `fabric-mod/src/client/java` and
`fabric-mod/src/main/java`, matching its word list as whole words, also inside identifiers (`BLAZE_ROD`,
`EnderPearl`). A hit that is a general fact or a neutral example serving many goals goes in
`src/pi/goal-words.allow.json` as `{file, word, reason}`; one still to be decided has a reason starting
`TODO(M6): review`. The test also fails when an allowlist entry no longer matches anything. The word list stays in the
test: never put it in the prompt.

A second guard, `src/pi/scenario-echo.test.ts`, keeps what the model is given from echoing the benchmark's requests:
it fails when the system prompt or a tool description shares a five-word run with any scenario's goal (held-out
included: the test reads them so nobody has to), or when one phrase shares three distinctive words with one goal (a
paraphrase: 2026-11-13, build's examples described dig-room's cellar). An overlap that is a fact about using an item
or a tool, not a plan for a scenario, goes in `src/pi/scenario-echo.allow.json` with its reason.

Held-out benchmark goals live in `bench-heldout/` at the repo root, where there are any: they are git-ignored and kept
in a repository of their own (in this one they would be public, and seen). An agent developing the NPC never reads, lists or
searches that folder, so its goals measure generalization rather than fitting.

## Validation

Run `npm run test:fast` for every change, `npm run test:login` for bot login changes (server-mod/, BotLogin), `npm run test:game` for mod changes and `npm run test:live` for changes that
cross the stack. In-game and live tests must check results on the server, not only the API's answer.

## Helper worktrees

Work in parallel goes in a git worktree beside this one (`..\pi-mc-<name>`). Before it can run game tests or benches
it needs junctions `.headless\mc\{assets,libraries,versions}` to this repository's (never `mc\fabric-26.3`, the live
NPC's game folder), a copy of `.headless\mc\fabric-26.3\options.txt`, and copies of `.pi\agent\{auth,models,settings}.json`.
Each one takes ~0.4 GB, so remove it once its branch is in master: `node tools/worktree-prune.mjs --apply <folder>`
(without a folder it lists every worktree that can go; without `--apply` it changes nothing). It keeps worktrees with
commits not in master, uncommitted or untracked files, or a running process, and never follows the junctions.
