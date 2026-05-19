const BLOCKED_SEGMENTS = new Set([
  "__defineGetter__",
  "__defineSetter__",
  "__lookupGetter__",
  "__lookupSetter__",
  "__proto__",
  "constructor",
  "prototype",
  "_client",
  "client",
  "creative",
  "socket",
  "connect",
  "end",
  "quit",
  "loadPlugin",
  "loadPlugins",
  "setCommandBlock",
]);

const BLOCKED_EXACT_PATHS = new Set(["registry"]);

const PATH_PATTERN = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)*$/;

export interface ApiPolicy {
  unsafeAllowPrivatePaths?: boolean | undefined;
  allowDangerousMethods?: boolean | undefined;
  allowChatCommands?: boolean | undefined;
  allowCreativeMethods?: boolean | undefined;
}

export function validateApiPath(path: string, policy: ApiPolicy = {}): string[] {
  const trimmed = path.trim();
  if (!PATH_PATTERN.test(trimmed)) {
    throw new Error(`Invalid Mineflayer API path: ${path}`);
  }
  if (!policy.allowDangerousMethods && BLOCKED_EXACT_PATHS.has(trimmed)) {
    throw new Error(`Mineflayer API path is too broad and is blocked: ${trimmed}`);
  }

  const segments = trimmed.split(".");
  for (const segment of segments) {
    if (!policy.unsafeAllowPrivatePaths && segment.startsWith("_")) {
      throw new Error(`Private Mineflayer API path segment is blocked: ${segment}`);
    }
    if (segment === "creative" && policy.allowCreativeMethods) continue;
    if (!policy.allowDangerousMethods && BLOCKED_SEGMENTS.has(segment)) {
      throw new Error(`Mineflayer API path segment is blocked: ${segment}`);
    }
  }
  return segments;
}

export function validateChatMessage(message: string, policy: ApiPolicy = {}): void {
  if (!policy.allowChatCommands && message.trimStart().startsWith("/")) {
    throw new Error("Slash commands are blocked by default. Use normal Minecraft actions instead.");
  }
}
