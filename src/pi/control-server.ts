import http, { type IncomingMessage, type ServerResponse } from "node:http";
import type { AgentSession } from "@earendil-works/pi-coding-agent";
import type { MinecraftBackend } from "../backend/types.js";
import type { JsonValue } from "../protocol/types.js";
import type { ControlServerOptions } from "./config.js";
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

function isAuthorized(request: IncomingMessage, token: string | undefined): boolean {
  if (!token) return true;
  const authorization = request.headers.authorization;
  return authorization === `Bearer ${token}` || request.headers["x-pi-minecraft-token"] === token;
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

function externalPrompt(text: string): string {
  return `External control prompt received outside Minecraft chat.\n\n${text}`;
}

function controlStatus(deps: ControlServerDependencies) {
  return {
    ok: true,
    minecraft: deps.backend.status(),
    backend: deps.backend.kind,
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
  const prompt = externalPrompt(request.text);
  if (request.mode === "steer") {
    await deps.session.prompt(
      prompt,
      deps.session.isStreaming ? { expandPromptTemplates: false, streamingBehavior: "steer" } : { expandPromptTemplates: false },
    );
    deps.logger.info("control_prompt_sent", { mode: "steer" });
    return { ok: true, mode: "steer", session: { isStreaming: deps.session.isStreaming } };
  }

  deps.queue.enqueue(prompt);
  deps.logger.info("control_prompt_queued", { mode: "queue", queue: deps.queue.status().queued });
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
    default:
      throw new Error(`Unknown command: ${body.command}`);
  }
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
      if (!isAuthorized(request, options.token)) {
        sendJson(response, 401, { ok: false, error: "Unauthorized" });
        return;
      }

      const path = normalizePath(request);
      if (request.method === "GET" && path === "/status") {
        sendJson(response, 200, controlStatus(deps));
        return;
      }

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
