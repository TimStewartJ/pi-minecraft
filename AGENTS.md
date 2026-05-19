# Agent guidance

This repo is a Pi-native Minecraft bridge, not a standalone agent runtime.

## Boundaries

- Pi owns the agent loop, model calls, memory/session context, reasoning, and tool selection.
- Mineflayer owns Minecraft protocol behavior and low-level client interaction.
- This repo owns the bridge contract: event normalization, typed actions, observation snapshots, action results, lifecycle, safety policy, and Pi integration.
- Do not add a custom Minecraft mod unless a feature cannot be supported through Mineflayer/RCON/server logs.
- Do not stream raw tick-level world state directly into an LLM. Summarize and wake the agent only for meaningful events.

## Design principles

- Keep the bridge protocol generic enough for Pi first, MCP/Copilot SDK later.
- Prefer small typed tools over broad string-command APIs.
- Treat safety as part of the action gateway, not only prompt instructions.
- Keep long-running daemon behavior resilient: reconnect, recover from death, surface errors, and preserve useful state.
- Make Minecraft version/loader details server-target configuration, not agent-loop logic.

## Planned validation

Once implementation starts, add tests around protocol mapping, action validation, safety policy, and Pi tool registration before adding complex skills.
