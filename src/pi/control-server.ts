import http, { type IncomingMessage, type ServerResponse } from "node:http";
import type { GoalStore } from "./goals.js";
import type { AgentSession } from "@earendil-works/pi-coding-agent";
import type { MinecraftBackend } from "../backend/types.js";
import type { JsonValue } from "../protocol/types.js";
import { createExternalPrompt } from "./chat-prompts.js";
import type { ControlServerOptions } from "./config.js";
import type { Dashboard } from "./dashboard.js";
import type { NpcLogger } from "./logger.js";

export interface ControlPromptQueue {
  enqueue(prompt: string): void;
  clear(): string[];
  status(): {
    queued: number;
    running: boolean;
    suspended: boolean;
  };
}

export interface ControlServerDependencies {
  backend: MinecraftBackend;
  session: AgentSession;
  queue: ControlPromptQueue;
  logger: NpcLogger;
  /** The status page at / (and its /api/state and /api/map), if any. */
  dashboard?: Dashboard | undefined;
  /** The agent's goals, for a player's spending limit. */
  goals?: GoalStore | undefined;
}

interface ControlPromptRequest {
  text: string;
  mode: "queue" | "steer";
}

const MAX_BODY_BYTES = 64 * 1024;

function asJsonValue(value: unknown): JsonValue {
  return value as JsonValue;
}

function sendJson(response: ServerResponse, statusCode: number, body: unknown): void {
  response.writeHead(statusCode, {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
  });
  response.end(`${JSON.stringify(body)}\n`);
}

function normalizePath(request: IncomingMessage): string {
  return new URL(request.url ?? "/", "http://localhost").pathname.replace(/\/+$/, "") || "/";
}

const TOKEN_COOKIE = "pi_minecraft_token";

function cookie(request: IncomingMessage, name: string): string | undefined {
  for (const part of (request.headers.cookie ?? "").split(";")) {
    const [key, ...value] = part.trim().split("=");
    if (key === name) return decodeURIComponent(value.join("="));
  }
  return undefined;
}

function isAuthorized(request: IncomingMessage, token: string | undefined): boolean {
  if (!token) return true;
  const authorization = request.headers.authorization;
  return authorization === `Bearer ${token}` || request.headers["x-pi-minecraft-token"] === token || cookie(request, TOKEN_COOKIE) === token;
}

const LOCAL_HOSTS = new Set(["127.0.0.1", "localhost", "[::1]"]);

/**
 * Whether a request may come from where it says. A web page on another site can make the browser send requests here
 * (the browser then says so in Origin), and DNS rebinding can give such a page this address under its own name (then
 * Host is that name): both are refused. Tools such as curl send no Origin.
 */
export function isSameSite(headers: IncomingMessage["headers"], options: Pick<ControlServerOptions, "host">): boolean {
  const host = headers.host ?? "";
  const hostname = host.replace(/:\d+$/, "").toLowerCase();
  if (LOCAL_HOSTS.has(options.host) && !LOCAL_HOSTS.has(hostname)) return false;
  const origin = headers.origin;
  return origin === undefined || origin === `http://${host}`;
}

async function readJsonBody(request: IncomingMessage): Promise<unknown> {
  const chunks: Buffer[] = [];
  let length = 0;
  for await (const chunk of request) {
    const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    length += buffer.length;
    if (length > MAX_BODY_BYTES) throw new Error("Request body is too large");
    chunks.push(buffer);
  }

  const raw = Buffer.concat(chunks).toString("utf8").trim();
  if (!raw) return {};
  return JSON.parse(raw);
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

export function parseControlPromptRequest(body: unknown): ControlPromptRequest {
  if (!isRecord(body)) throw new Error("Expected JSON object body");
  const text = typeof body.text === "string" ? body.text : typeof body.prompt === "string" ? body.prompt : "";
  if (!text.trim()) throw new Error("Expected non-empty text or prompt");

  const rawMode = typeof body.mode === "string" ? body.mode : "queue";
  const mode = rawMode === "steer" ? "steer" : "queue";
  return { text: text.trim(), mode };
}

function controlStatus(deps: ControlServerDependencies) {
  return {
    ok: true,
    minecraft: deps.backend.status(),
    session: {
      isStreaming: deps.session.isStreaming,
      pendingMessageCount: deps.session.pendingMessageCount,
      steering: deps.session.getSteeringMessages().length,
      followUp: deps.session.getFollowUpMessages().length,
      id: deps.session.sessionId,
      file: deps.session.sessionFile,
    },
    queue: deps.queue.status(),
  };
}

async function handlePrompt(deps: ControlServerDependencies, body: unknown): Promise<unknown> {
  const request = parseControlPromptRequest(body);
  const text = request.text.slice(0, 2_000);
  if (request.mode === "steer") {
    // an interruption: what it is doing now stops (a long wait or walk would otherwise hold the message back), then it reads this
    const busy = deps.session.isStreaming;
    const cancelled = busy ? await deps.backend.act({ type: "cancel" }).catch(() => undefined) : undefined;
    const stopped = cancelled?.ok && cancelled.message && !/^nothing was running/.test(cancelled.message) ? cancelled.message : undefined;
    deps.logger.info("control_prompt_sent", { mode: "steer", text, cancelled: stopped ?? null });
    const prompt = createExternalPrompt(text, stopped ? `Your current action was stopped so you could read this (${stopped}).` : undefined);
    // into the running turn; an idle agent starts a turn with it, which is not waited for (it can take minutes)
    if (deps.session.isStreaming) {
      await deps.session.prompt(prompt, { expandPromptTemplates: false, streamingBehavior: "steer" });
    } else {
      void deps.session
        .prompt(prompt, { expandPromptTemplates: false })
        .catch((error: unknown) => deps.logger.error("control_prompt_failed", { message: error instanceof Error ? error.message : String(error) }));
    }
    return { ok: true, mode: "steer", cancelled: stopped ?? null, session: { isStreaming: deps.session.isStreaming } };
  }

  deps.queue.enqueue(createExternalPrompt(text));
  deps.logger.info("control_prompt_queued", { mode: "queue", text, queue: deps.queue.status().queued });
  return { ok: true, mode: "queue", queue: deps.queue.status() };
}

async function handleCommand(deps: ControlServerDependencies, body: unknown): Promise<unknown> {
  if (!isRecord(body) || typeof body.command !== "string") throw new Error("Expected command string");

  switch (body.command) {
    case "status":
      return controlStatus(deps);
    case "cancel": {
      const result = await deps.backend.act({ type: "cancel" });
      deps.logger.info("control_command_cancel");
      return { ok: true, result };
    }
    case "disconnect": {
      const result = await deps.backend.act({ type: "disconnect" });
      deps.logger.info("control_command_disconnect", { ok: result.ok });
      return { ok: result.ok, result };
    }
    case "connect": {
      if (typeof body.server !== "string" || body.server.trim() === "") throw new Error("Expected server string (host or host:port)");
      const result = await deps.backend.act({ type: "connect", server: body.server.trim() });
      deps.logger.info("control_command_connect", { ok: result.ok, server: body.server });
      return { ok: result.ok, result };
    }
    case "abort": {
      const cleared = deps.queue.clear();
      try {
        await deps.backend.act({ type: "cancel" });
      } finally {
        if (deps.session.isStreaming) await deps.session.abort();
      }
      deps.logger.info("control_command_abort", { cleared: cleared.length });
      return { ok: true, cleared: cleared.length };
    }
    case "clearQueue": {
      const local = deps.queue.clear();
      const pi = deps.session.clearQueue();
      deps.logger.info("control_command_clear_queue", { local: local.length, steering: pi.steering.length, followUp: pi.followUp.length });
      return { ok: true, local, pi };
    }
    case "goal_limit": {
      // a player's spending limit for one of the agent's goals (USD; 0 removes it)
      if (!deps.goals) throw new Error("no goals are kept");
      const name = typeof body.goal === "string" ? body.goal : "";
      const usd = Number(body.usd);
      if (!name || !Number.isFinite(usd)) throw new Error("goal_limit needs goal (a name) and usd (a number)");
      const goal = deps.goals.setLimit(name, usd);
      deps.logger.info("goal_limit_set", { goal: goal.name, limit: goal.limit ?? null, spent: goal.spent });
      return { ok: true, goal: goal.name, limit: goal.limit ?? null, spent: goal.spent };
    }
    default:
      throw new Error(`Unknown command: ${body.command}`);
  }
}

/** The page and what it reads; false for any other path. */
async function serveDashboard(dashboard: Dashboard, path: string, url: URL, response: ServerResponse): Promise<boolean> {
  if (path === "/") {
    response.writeHead(200, {
      "content-type": "text/html; charset=utf-8",
      "cache-control": "no-store",
      "content-security-policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data: blob:; connect-src 'self'; form-action 'none'; frame-ancestors 'none'",
    });
    response.end(await dashboard.page());
    return true;
  }
  if (path === "/api/state") {
    sendJson(response, 200, await dashboard.state());
    return true;
  }
  if (path === "/api/map") {
    const png = await dashboard.map(Number(url.searchParams.get("radius") ?? 32), url.searchParams.get("mode") ?? "surface");
    if (!png) {
      sendJson(response, 503, { ok: false, error: "No map: the NPC is not in the world" });
      return true;
    }
    response.writeHead(200, { "content-type": "image/png", "cache-control": "no-store" });
    response.end(png);
    return true;
  }
  if (path === "/api/view") {
    const towards = url.searchParams.get("towards") ?? undefined;
    if (towards !== undefined && !["north", "east", "south", "west", "up", "down"].includes(towards)) {
      sendJson(response, 400, { ok: false, error: "towards: north, east, south, west, up or down" });
      return true;
    }
    const number = (name: string) => {
      const value = Number(url.searchParams.get(name) ?? NaN);
      return Number.isFinite(value) ? value : undefined;
    };
    const size: { width?: number; height?: number; steady?: boolean } = {};
    const w = number("w");
    const h = number("h");
    if (w !== undefined) size.width = w;
    if (h !== undefined) size.height = h;
    if (url.searchParams.get("steady") === "1") size.steady = true;
    const view = await dashboard.view(towards, size);
    if (!view) {
      sendJson(response, 503, { ok: false, error: "No view: the NPC is not in the world" });
      return true;
    }
    response.writeHead(200, {
      "content-type": "image/png",
      "cache-control": "no-store",
      "x-caption": encodeURIComponent(view.caption),
      ...(view.renderMs !== undefined ? { "x-render-ms": String(view.renderMs) } : {}),
    });
    response.end(view.png);
    return true;
  }
  return false;
}

export function createControlServer(options: ControlServerOptions, deps: ControlServerDependencies): http.Server | undefined {
  if (!options.enabled) {
    deps.logger.info("control_server_disabled");
    return undefined;
  }

  if (options.host !== "127.0.0.1" && options.host !== "localhost" && !options.token) {
    throw new Error("PI_MINECRAFT_CONTROL_TOKEN is required when binding the control server outside localhost");
  }

  const server = http.createServer(async (request, response) => {
    try {
      if (!isSameSite(request.headers, options)) {
        sendJson(response, 403, { ok: false, error: "Requests from other sites are not accepted" });
        return;
      }
      const url = new URL(request.url ?? "/", "http://localhost");
      // the dashboard's link carries the token once; the browser keeps it as a cookie
      if (options.token && request.method === "GET" && url.searchParams.get("token") === options.token) {
        response.writeHead(303, {
          location: url.pathname,
          "set-cookie": `${TOKEN_COOKIE}=${encodeURIComponent(options.token)}; HttpOnly; SameSite=Strict; Path=/`,
        });
        response.end();
        return;
      }
      if (!isAuthorized(request, options.token)) {
        sendJson(response, 401, { ok: false, error: "Unauthorized" });
        return;
      }

      const path = normalizePath(request);
      if (request.method === "GET" && path === "/status") {
        sendJson(response, 200, controlStatus(deps));
        return;
      }
      if (request.method === "GET" && deps.dashboard && (await serveDashboard(deps.dashboard, path, url, response))) return;

      if (request.method !== "POST") {
        sendJson(response, 405, { ok: false, error: "Method not allowed" });
        return;
      }

      const body = await readJsonBody(request);
      if (path === "/prompt" || path === "/steer") {
        const promptBody = path === "/steer" && isRecord(body) ? { ...body, mode: "steer" } : body;
        sendJson(response, 200, await handlePrompt(deps, promptBody));
        return;
      }
      if (path === "/command") {
        sendJson(response, 200, await handleCommand(deps, body));
        return;
      }
      if (path === "/cancel") {
        sendJson(response, 200, await handleCommand(deps, { command: "cancel" }));
        return;
      }
      if (path === "/abort") {
        sendJson(response, 200, await handleCommand(deps, { command: "abort" }));
        return;
      }

      sendJson(response, 404, { ok: false, error: "Not found" });
    } catch (error) {
      deps.logger.error("control_request_failed", asJsonValue({ message: error instanceof Error ? error.message : String(error) }));
      sendJson(response, 400, { ok: false, error: error instanceof Error ? error.message : String(error) });
    }
  });

  server.listen(options.port, options.host, () => {
    const address = server.address();
    deps.logger.info("control_server_listening", asJsonValue({ host: options.host, port: options.port, address: String(address) }));
  });

  return server;
}
