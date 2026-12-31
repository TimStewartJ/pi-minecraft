#!/usr/bin/env node
import path from "node:path";
import { createAgentSession, DefaultResourceLoader, SessionManager } from "@earendil-works/pi-coding-agent";
import { createBackendFromEnv } from "../backend/create.js";
import type { JsonValue, MinecraftEvent } from "../protocol/types.js";
import { ChatRouter, type Triage } from "./chat-router.js";
import { buildTriagePrompt, parseTriageDecision, TRIAGE_SYSTEM_PROMPT } from "./chat-triage.js";
import { summarizePrompt } from "./chat-prompts.js";
import { loadControlServerOptionsFromEnv, loadPiRuntimeOptionsFromEnv } from "./config.js";
import { createControlServer } from "./control-server.js";
import { createNpcLogger, type NpcLogger } from "./logger.js";
import { ActivityFeed, tapLogger } from "./activity.js";
import { Dashboard } from "./dashboard.js";
import { NpcMemory } from "./memory.js";
import { InventoryPolicyStore } from "./inventory-policy.js";
import { AreaStore, areasIn, describeAreas } from "./areas.js";
import { CrossingStore, DimensionWatch } from "./dimensions.js";
import { ReflexStore, describeReflexes } from "./reflexes.js";
import { buildNpcSystemPrompt } from "./npc-prompt.js";
import { personalityVoice, resolvePersonality } from "./personalities.js";
import { SurvivalWatchdog } from "./survival-watchdog.js";
import { IdleWatch } from "./idle.js";
import { LingeringHostiles } from "./lingering.js";
import { RequestLog, restartNotice } from "./requests.js";
import { type GoalFacts, GoalStore, limitNotice, StepWatch } from "./goals.js";
import { Inbox } from "./inbox.js";
import { NightWatch, players } from "./night.js";
import { DeathLog, spawnBedNotice } from "./deaths.js";
import { SleepRuleStore } from "./sleep-rule.js";
import { BlankRunaway, StallWatch, stallMsFromEnv } from "./stall-watch.js";
import { createMinecraftTools, goalFacts } from "./tools.js";
import { wikiFromEnv } from "./wiki.js";
import { schematicLibraryFromEnv } from "./schematics.js";

/** PI_MINECRAFT_CONSOLE=quiet: the launcher draws its own console from the activity feed, so nothing is printed here. */
const quietConsole = process.env.PI_MINECRAFT_CONSOLE?.trim().toLowerCase() === "quiet";

function logEvent(event: MinecraftEvent): void {
  if (quietConsole) return;
  if (event.type === "chat") {
    console.log(`[minecraft:${event.kind}] ${event.username ?? "server"}: ${event.message}`);
    return;
  }
  console.log(`[minecraft:${event.type}] ${JSON.stringify(event)}`);
}

type PiSession = Awaited<ReturnType<typeof createAgentSession>>["session"];
type PiModel = NonNullable<PiSession["model"]>;

/** A model id (`gpt-6-luna`) or `provider/model`, among the models the profile can use. */
async function findModel(session: PiSession, wanted: string, variable: string): Promise<PiModel> {
  const slash = wanted.indexOf("/");
  const provider = slash > 0 ? wanted.slice(0, slash) : undefined;
  const id = slash > 0 ? wanted.slice(slash + 1) : wanted;
  const available = await session.modelRuntime.getAvailable(provider);
  const model = available.find((candidate) => candidate.id === id);
  if (!model) {
    throw new Error(`${variable}=${wanted} is not available; available: ${available.map((m) => `${m.provider}/${m.id}`).join(", ")}`);
  }
  return model;
}

/** Context the agent works in before older turns are summarised (PI_MINECRAFT_CONTEXT_TOKENS; "off" keeps Pi's own setting). */
const DEFAULT_CONTEXT_TOKENS = 150_000;

/**
 * Every turn re-sends the whole conversation, so a session that grows to the model's full window (a million tokens)
 * costs more and more per step. Compacting once the context reaches a working budget keeps each step cheap; a
 * per-model compaction override in Pi's settings still wins.
 */
function applyContextBudget(session: PiSession, logger: NpcLogger): number | undefined {
  const raw = process.env.PI_MINECRAFT_CONTEXT_TOKENS?.trim().toLowerCase();
  if (raw === "off" || raw === "0") return undefined;
  const budget = raw ? Number(raw) : DEFAULT_CONTEXT_TOKENS;
  const model = session.model;
  if (!model || !Number.isFinite(budget) || budget <= 0) return undefined;
  const settings = session.settingsManager.getSettings().compaction;
  if (settings?.modelOverrides?.[`${model.provider}/${model.id}`]?.reserveTokens !== undefined) return undefined;
  if (model.contextWindow <= budget + 20_000) return undefined;
  const reserveTokens = Math.floor(model.contextWindow - budget);
  const keepRecentTokens = Math.max(session.settingsManager.getCompactionKeepRecentTokens(model), 30_000);
  session.settingsManager.applyOverrides({ compaction: { reserveTokens, keepRecentTokens } });
  logger.info("context_budget", { model: model.id, contextWindow: model.contextWindow, budget, reserveTokens, keepRecentTokens });
  return budget;
}

/**
 * Background triage of chat that arrives while the agent is busy: one short model call with no tools
 * (`PI_MINECRAFT_TRIAGE_MODEL`, default the agent's own model, minimal reasoning).
 */
function createTriage(session: PiSession, triageModel: PiModel | undefined, voice: string): Triage {
  const systemPrompt = `${TRIAGE_SYSTEM_PROMPT}\n\nThe NPC's voice for replies: ${voice}.`;
  return async (context, event) => {
    const model = triageModel ?? session.model;
    if (!model) throw new Error("no model selected");
    const answer = await session.modelRuntime.completeSimple(
      model,
      { systemPrompt, messages: [{ role: "user", content: buildTriagePrompt(context, event), timestamp: Date.now() }] },
      { reasoning: "minimal" },
    );
    if (answer.stopReason === "error" || answer.stopReason === "aborted") throw new Error(answer.errorMessage ?? answer.stopReason);
    const text = answer.content.map((part) => (part.type === "text" ? part.text : "")).join("");
    return parseTriageDecision(text);
  };
}

function toolErrorText(result: unknown): string {
  if (result instanceof Error) return result.message;
  const content = (result as { content?: Array<{ type?: string; text?: string }> } | undefined)?.content;
  if (Array.isArray(content)) return content.map((part) => part.text ?? "").join(" ");
  return typeof result === "string" ? result : JSON.stringify(result ?? null);
}

async function main(): Promise<void> {
  const piRuntime = loadPiRuntimeOptionsFromEnv();
  const backend = createBackendFromEnv(process.env);
  // everything logged also feeds what the dashboard and the launcher's console show
  const feed = new ActivityFeed(() => backend.status().username ?? "npc");
  const logger = tapLogger(createNpcLogger(piRuntime.agentDir, { echo: !quietConsole }), feed);
  // connect first: the system prompt names the NPC
  logger.info("minecraft_connecting");
  await backend.connect();
  const name = backend.status().username ?? "npc";
  logger.info("minecraft_connected", { username: name });

  const personality = resolvePersonality(process.env.PI_MINECRAFT_PERSONALITY);
  const memoryOff = ["off", "none", "0", "false"].includes(process.env.PI_MINECRAFT_MEMORY_FILE?.trim().toLowerCase() ?? "");
  const memory = memoryOff
    ? undefined
    : new NpcMemory(process.env.PI_MINECRAFT_MEMORY_FILE?.trim() || path.join(piRuntime.agentDir, "memory", `${name}.json`));
  // the NPC's own inventory rules: next to its notebook (or PI_MINECRAFT_INVENTORY_FILE), sent to the mod now and after it rejoins
  const inventoryFile = process.env.PI_MINECRAFT_INVENTORY_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".inventory.json" : undefined);
  const inventory = new InventoryPolicyStore(inventoryFile);
  const applyInventory = async () => {
    const applied = await inventory.apply(backend).catch((error: unknown) => ({ ok: false, message: error instanceof Error ? error.message : String(error) }));
    logger.info("inventory_rules_applied", { file: inventoryFile ?? null, rules: inventory.get().rules.length, ok: applied.ok, message: applied.ok ? null : (applied.message ?? null) });
  };
  await applyInventory();
  // the NPC's areas (what it protects, where it may mine): beside the notebook too, re-sent after a rejoin
  const areasFile = process.env.PI_MINECRAFT_AREAS_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".areas.json" : undefined);
  const areas = new AreaStore(areasFile);
  const applyAreas = async () => {
    const applied = await areas.apply(backend).catch((error: unknown) => ({ ok: false, message: error instanceof Error ? error.message : String(error) }));
    const dimension = backend.status().dimension;
    logger.info("areas_applied", { file: areasFile ?? null, areas: areas.get().areas.length, dimension: dimension ?? null, here: areasIn(areas.get(), dimension).length, ok: applied.ok, message: applied.ok ? null : (applied.message ?? null) });
  };
  await applyAreas();
  // when the combat reflex gets away instead of fighting: the NPC's own settings, re-sent after a rejoin too
  const reflexesFile = process.env.PI_MINECRAFT_REFLEXES_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".reflexes.json" : undefined);
  const reflexes = new ReflexStore(reflexesFile);
  const applyReflexes = async () => {
    const applied = await reflexes.apply(backend).catch((error: unknown) => ({ ok: false, message: error instanceof Error ? error.message : String(error) }));
    logger.info("reflexes_applied", { file: reflexesFile ?? null, ok: applied.ok, message: applied.ok ? null : (applied.message ?? null) });
  };
  await applyReflexes();
  // the crossings it has made between dimensions: beside the notebook, kept across restarts
  const crossingsFile = process.env.PI_MINECRAFT_CROSSINGS_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".crossings.json" : undefined);
  const crossings = new CrossingStore(crossingsFile);
  // its goals and their steps: beside the notebook, kept across restarts
  const goalsFile = process.env.PI_MINECRAFT_GOALS_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".goals.json" : undefined);
  const goals = new GoalStore(goalsFile);
  // its deaths (where, how, what was still there): beside the notebook, kept across restarts
  const deaths = new DeathLog(process.env.PI_MINECRAFT_DEATHS_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".deaths.json" : undefined));
  logger.info("npc_identity", { name, personality: personality.id, memoryFile: memory?.file ?? null, notes: memory?.list().length ?? 0, areas: areas.get().areas.length });
  // the NPC's own standing instructions, not a coding agent's, and none of the repository's developer files
  const resourceLoader = new DefaultResourceLoader({
    cwd: process.cwd(),
    agentDir: piRuntime.agentDir,
    systemPrompt: buildNpcSystemPrompt({
      name,
      personality,
      memory,
      reflexes: describeReflexes(reflexes.get()),
      areas: areas.get().areas.length > 0 ? describeAreas(areas.get()) : undefined,
      goals: goals.list().length > 0 ? goals.render() : undefined,
    }),
    noContextFiles: true,
    noSkills: true,
    noPromptTemplates: true,
  });
  await resourceLoader.reload();
  let sessionRef: PiSession | undefined;
  const usage = () => {
    if (!sessionRef) return undefined;
    const stats = sessionRef.getSessionStats();
    return { toolCalls: stats.toolCalls, tokens: stats.tokens.total, cost: stats.cost };
  };
  // PI_MINECRAFT_DISABLE_TOOLS=map,undo leaves tools out (comparisons such as the map on and off)
  const disabled = (process.env.PI_MINECRAFT_DISABLE_TOOLS ?? "").split(",").map((name) => name.trim()).filter(Boolean);
  // PI_MINECRAFT_WIKI=1 adds minecraft_wiki (open-book; off by default); PI_MINECRAFT_WIKI_SNAPSHOT=<dir> reads only that copy
  const wiki = wikiFromEnv(process.env);
  if (wiki) logger.info("wiki_enabled", { snapshot: wiki.snapshotId ?? null, snapshotDir: wiki.snapshotDir ?? null, cacheDir: wiki.snapshotDir ? null : wiki.cacheDir });
  const schematics = schematicLibraryFromEnv(process.env, piRuntime.agentDir);
  const { session } = await createAgentSession({
    agentDir: piRuntime.agentDir,
    noTools: "builtin",
    customTools: createMinecraftTools(backend, { memory, inventory, areas, reflexes, crossings, goals, usage, disabled, wiki, schematics, onMessageWaiting: (listener) => inbox?.onWaiting(listener) ?? (() => {}) }),
    resourceLoader,
    sessionManager: SessionManager.create(process.cwd(), piRuntime.sessionDir),
  });

  sessionRef = session;
  session.agent.followUpMode = "one-at-a-time";
  session.agent.steeringMode = "one-at-a-time";
  const wantedModel = process.env.PI_MINECRAFT_MODEL?.trim();
  if (wantedModel) await session.setModel(await findModel(session, wantedModel, "PI_MINECRAFT_MODEL"));
  // reasoning effort of the agent's turns (off, minimal, low, medium, high, xhigh; clamped to what the model offers)
  const wantedThinking = process.env.PI_MINECRAFT_THINKING?.trim().toLowerCase();
  if (wantedThinking) session.setThinkingLevel(wantedThinking as Parameters<PiSession["setThinkingLevel"]>[0]);
  logger.info("npc_model", { model: session.model?.id ?? null, thinking: session.thinkingLevel, available: session.getAvailableThinkingLevels() });
  // a first start before signing in: every request would fail one by one, so say it once, with what to do (the console shows stderr)
  if ((await session.modelRuntime.getAvailable()).length === 0) {
    console.error("No model is signed in, so the NPC cannot think yet. Stop this, run: npm run pi   then use /login and /model, quit Pi and start again.");
  }
  const contextBudget = applyContextBudget(session, logger);
  const triageSpec = process.env.PI_MINECRAFT_TRIAGE_MODEL?.trim();
  const triageModel = triageSpec ? await findModel(session, triageSpec, "PI_MINECRAFT_TRIAGE_MODEL") : undefined;
  let router: ChatRouter | undefined;

  let streamedText = false;
  // what it last said or wrote, and the reminder for when it stops with work behind it (set up below)
  let lastWords: string | undefined;
  let idle: IdleWatch | undefined;
  // messages waiting for the current action to end (set up below)
  let inbox: Inbox | undefined;
  // a model request that never answers would leave the NPC standing there for good: notice it and carry on (set up below)
  let stall: StallWatch | undefined;
  // what the model has streamed into its current message (for a held-off stall: what was it doing for so long?)
  let streaming: { kinds: Record<string, number>; tail: string } = { kinds: {}, tail: "" };
  // a tool call streamed as endless blank space never ends by itself: cancel it and say so (set up below)
  const runaway = new BlankRunaway();
  let onRunaway: ((blank: number) => void) | undefined;
  session.subscribe((event) => {
    stall?.event(event.type);
    if (event.type === "message_start") {
      streaming = { kinds: {}, tail: "" };
      runaway.reset();
    }
    if (event.type === "message_update") {
      const part = event.assistantMessageEvent as { type: string; delta?: string };
      streaming.kinds[part.type] = (streaming.kinds[part.type] ?? 0) + (typeof part.delta === "string" ? part.delta.length : 1);
      if (typeof part.delta === "string") streaming.tail = (streaming.tail + part.delta).slice(-400);
      if (part.type === "toolcall_delta" && typeof part.delta === "string" && runaway.feed(part.delta)) onRunaway?.(runaway.blankRun);
    }
    // a turn starting or ending, an action starting or ending: whatever waits can go now (once the session's state has moved on)
    if (event.type === "agent_start" || event.type === "agent_end" || event.type === "tool_execution_start" || event.type === "tool_execution_end") {
      setImmediate(() => inbox?.flush());
    }
    if (event.type === "message_update" && event.assistantMessageEvent.type === "text_delta" && !quietConsole) {
      process.stdout.write(event.assistantMessageEvent.delta);
      streamedText = true;
    }
    if (event.type === "message_end" && streamedText) {
      process.stdout.write("\n");
      streamedText = false;
    }
    // a message reaching the model: the moment it is read, which for a message that waited can be long after it was queued
    if (event.type === "message_end" && event.message.role === "user") {
      const content = event.message.content;
      const text = typeof content === "string" ? content : content.map((part) => (part.type === "text" ? part.text : "")).join("");
      const read = summarizePrompt(text);
      logger.info("prompt_read", { from: read.from ?? null, text: read.text.slice(0, 200) });
    }
    // what the agent wrote as text, not said in the game: an answer to a message typed outside it, shown there
    if (event.type === "message_end" && event.message.role === "assistant" && Array.isArray(event.message.content)) {
      const text = event.message.content
        .map((part) => (part.type === "text" ? part.text : ""))
        .join("")
        .trim();
      if (text) {
        logger.info("agent_text", { text: text.slice(0, 2_000) });
        lastWords = text;
      }
    }
    if (event.type === "tool_execution_start") {
      logger.info("tool_start", { name: event.toolName, id: event.toolCallId, args: event.args });
      router?.toolStarted(event.toolName, event.args);
      idle?.toolStarted(event.toolName);
      const said = event.toolName === "minecraft_say" && typeof (event.args as { message?: unknown })?.message === "string" ? (event.args as { message: string }).message : undefined;
      if (said) lastWords = said;
    }
    if (event.type === "tool_execution_end") {
      const details: Record<string, JsonValue> = { name: event.toolName, id: event.toolCallId, isError: event.isError };
      if (event.durationMs !== undefined) details.durationMs = Math.round(event.durationMs);
      if (event.isError) details.error = toolErrorText(event.result).slice(0, 300);
      logger.info("tool_end", details);
      router?.toolEnded();
    }
    if (event.type === "queue_update") {
      logger.info("pi_queue_update", { steering: event.steering.length, followUp: event.followUp.length });
      if (event.steering.length === 0) router?.steeringDelivered();
    }
    if (event.type === "agent_end") {
      logger.info("agent_end");
      idle?.turnEnded();
      const stats = session.getSessionStats();
      logger.info("session_stats", {
        model: session.model?.id ?? null,
        thinking: session.thinkingLevel,
        toolCalls: stats.toolCalls,
        assistantMessages: stats.assistantMessages,
        tokens: { ...stats.tokens },
        cost: stats.cost,
      });
    }
  });

  logger.info("runner_start", { agentDir: piRuntime.agentDir, sessionDir: piRuntime.sessionDir });
  // a notice (nightfall, morning, a stalled model) is not a request: the request being worked on stays what it was
  const queue = new Inbox(session, logger, (prompt, notice) => {
    if (!notice) router?.promptStarted(prompt);
    // a turn of its own for a notice (not one steered into work under way): one about the night is no sign of work
    if (notice && !session.isStreaming) idle?.noticeTurnStarted(prompt);
  });
  inbox = queue;
  // what it was asked lately, kept beside the notebook: a restart does not forget it
  const requestLog = new RequestLog(process.env.PI_MINECRAFT_REQUESTS_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".requests.json" : undefined));
  const requestsBefore = requestLog.list();
  router = new ChatRouter({
    backend,
    session,
    queue,
    logger,
    initialRequests: requestsBefore,
    onRequests: (requests) => requestLog.save(requests),
    triage: createTriage(session, triageModel, personalityVoice(personality, name)),
    npcName: () => backend.status().username ?? "npc",
  });
  const chat = router;
  stall = new StallWatch({
    session,
    stallMs: stallMsFromEnv(process.env),
    onStall: (quietSec) => {
      logger.info("model_stalled", { quietSec });
      void session
        .abort()
        .then(() => queue.enqueue("(Your last request to the model got no answer and was cancelled. Nothing else changed: carry on from where you were.)", { notice: true, key: "stall" }))
        .catch((error: unknown) => logger.error("stall_abort_failed", { message: error instanceof Error ? error.message : String(error) }));
    },
    onHeldOff: (info) => logger.info("model_quiet_held_off", { ...info, streamed: streaming.kinds, streamedTail: streaming.tail }),
  });
  onRunaway = (blank) => {
    logger.info("model_runaway", { blank, streamed: streaming.kinds });
    void session
      .abort()
      .then(() => queue.enqueue(`(Your last request to the model was cancelled: it was writing a tool call that had become ${blank} blank characters in a row. Nothing else changed: carry on from where you were.)`, { notice: true, key: "stall" }))
      .catch((error: unknown) => logger.error("runaway_abort_failed", { message: error instanceof Error ? error.message : String(error) }));
  };
  const stallTimer = setInterval(() => stall?.check(), 5_000);
  stallTimer.unref();
  const controlServer = createControlServer(loadControlServerOptionsFromEnv(), {
    backend,
    session,
    queue,
    logger,
    goals,
    dashboard: new Dashboard({ backend, session, queue, feed, router, areas, crossings, goals, memory, personality: personality.id, contextBudget }),
  });
  const watchdog = new SurvivalWatchdog(backend, session, logger, {
    suspendPrompts: () => queue.suspend("survival_watchdog"),
    resumePrompts: () => queue.resume("survival_watchdog"),
    clearPrompts: () => {
      queue.clear();
    },
    deaths,
    enqueue: (text, kind) => queue.enqueue(text, kind === "survival_death_reported" ? { notice: true } : { notice: true, key: "survival" }),
  });
  // what the server's sleeping messages taught about it: beside the notebook, kept across restarts
  const sleepFile = process.env.PI_MINECRAFT_SLEEP_FILE?.trim() || (memory ? memory.file.replace(/\.json$/i, "") + ".sleep.json" : undefined);
  // what the goal checks last measured (refreshed in the background: notices are written without waiting for the world)
  let lastFacts: GoalFacts = {};
  const lingering = new LingeringHostiles(backend);
  const lingeringLine = () => lingering.describe();
  // Use the same observation for inventory checks and nearby entities (at startup and every 30 seconds).
  const readFacts = () => goalFacts(backend, goals, schematics, () => lingering.observe());
  // an open step's check newly met by the world is told once (marking it done stays the agent's word)
  const steps = new StepWatch(goals);
  const refreshFacts = () =>
    void readFacts().then(
      (facts) => {
        lastFacts = facts;
        const met = steps.update(facts);
        if (met) {
          logger.info("goal_step_met_notice", { text: met });
          queue.enqueue(met, { notice: true, key: "goal-step-met" });
        }
      },
      () => undefined,
    );
  const factsTimer = setInterval(refreshFacts, 30_000);
  factsTimer.unref();
  refreshFacts();
  const goalLine = () => goals.summary(lastFacts);
  // model spend goes to the goal being worked on; a player's limit reached is told once
  let spentSoFar = session.getSessionStats().cost;
  const countSpend = () => {
    const cost = session.getSessionStats().cost;
    const over = goals.addSpend(cost - spentSoFar);
    spentSoFar = cost;
    if (over) {
      logger.info("goal_limit_reached", { goal: over.name, spent: over.spent, limit: over.limit ?? null });
      queue.enqueue(limitNotice(over), { notice: true, key: `goal-limit:${over.name}` });
    }
  };
  session.subscribe((event) => {
    if (event.type === "tool_execution_end" || event.type === "agent_end") countSpend();
  });
  const deathLine = () => deaths.describe();
  const whoIsOnline = async () => players(await backend.observe({ maxBlocks: 0, maxEntities: 0, maxPlayers: 16 }), backend.status().username);
  idle = new IdleWatch({ backend, session, queue, logger, requests: () => chat.recentRequests(), lastWords: () => lastWords, goal: goalLine, deaths: deathLine, lingering: lingeringLine, players: whoIsOnline });
  const idleTimer = setInterval(() => idle?.check(), 5_000);
  idleTimer.unref();
  const night = new NightWatch({ backend, session, queue, logger, sleepRule: new SleepRuleStore(sleepFile), requests: () => chat.recentRequests(), goal: goalLine, deaths: deathLine, lingering: lingeringLine });
  let toldRestart = false;
  const dimensions = new DimensionWatch({ backend, queue, logger, crossings, areas: () => areas.get() });
  for await (const event of backend.events()) {
    logEvent(event);
    logger.info("minecraft_event", event as unknown as JsonValue);
    lingering.handleEvent(event);
    watchdog.handleEvent(event);
    if (event.type === "dusk" || event.type === "dawn" || event.type === "slept" || event.type === "woke" || event.type === "sleep_status") {
      void night.handle(event).catch((error: unknown) => logger.error("night_notice_failed", { message: error instanceof Error ? error.message : String(error) }));
    }
    // another dimension: its own areas apply there, and the agent hears where it went
    if (event.type === "dimension") {
      void applyAreas();
      dimensions.handle(event);
    }
    // its respawn point gone without an action of its own saying so: a short fact, read after what it is doing
    if (event.type === "spawn_bed_gone") {
      const notice = spawnBedNotice(event);
      logger.info("spawn_bed_notice", { text: notice });
      queue.enqueue(notice, { notice: true, key: "spawn-bed" });
    }
    // a restarted client starts with the built-in rules: give it the NPC's own again
    if (event.type === "spawned") {
      void applyInventory();
      void applyAreas();
      void applyReflexes();
      // the first time in the world this session: if anything was going on before, the new session hears what
      if (!toldRestart) {
        toldRestart = true;
        void readFacts().then((facts) => {
          lastFacts = facts;
          const status = backend.status();
          const notice = restartNotice({
            requests: requestsBefore, job: status.changes?.job, goal: goals.summary(facts), deaths: deathLine(),
            lingering: lingeringLine(), litter: status.litter, now: Date.now(),
          });
          if (!notice) return;
          logger.info("restart_notice", { requests: requestsBefore.length });
          queue.enqueue(notice, { notice: true, key: "restart" });
        });
      }
    }
    if (event.type !== "chat" || !backend.shouldForwardChat(event) || watchdog.isOwnDeathMessage(event)) continue;
    // not awaited: triage takes a moment, and events (and other chat) keep flowing meanwhile
    void chat.handle(event).catch((error: unknown) => logger.error("chat_route_failed", { message: error instanceof Error ? error.message : String(error) }));
  }
  watchdog.stop();
  clearInterval(stallTimer);
  clearInterval(factsTimer);
  clearInterval(idleTimer);
  controlServer?.close();
}

process.on("SIGINT", () => {
  console.log("\n[pi-minecraft] shutting down");
  process.exit(0);
});

process.on("unhandledRejection", (reason: unknown) => {
  console.error("[pi-minecraft] unhandled rejection:", reason);
  process.exitCode = 1;
});

main().catch((error: unknown) => {
  console.error("[pi-minecraft] fatal:", error);
  process.exit(1);
});
