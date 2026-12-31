#!/usr/bin/env node
// Pi's own terminal on the NPC's profile (.pi/agent, or PI_MINECRAFT_AGENT_DIR): sign in with /login and pick a model with
// /model before the first `npm run npc:local`. Arguments go to Pi, e.g. npm run pi -- --list-models
import { spawnSync } from "node:child_process";
import { mkdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { root } from "./gradle.mjs";

const agentDir = path.resolve(process.env.PI_MINECRAFT_AGENT_DIR ?? path.join(root, ".pi", "agent"));
mkdirSync(agentDir, { recursive: true });
const pi = path.join(root, "node_modules", "@earendil-works", "pi-coding-agent");
const { bin } = JSON.parse(readFileSync(path.join(pi, "package.json"), "utf8"));
const script = path.join(pi, typeof bin === "string" ? bin : bin.pi);
const result = spawnSync(process.execPath, [script, ...process.argv.slice(2)], { stdio: "inherit", env: { ...process.env, PI_CODING_AGENT_DIR: agentDir } });
process.exit(result.status ?? 1);
