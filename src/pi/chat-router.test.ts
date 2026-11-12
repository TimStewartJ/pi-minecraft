import { describe, expect, it } from "vitest";
import type { ChatEvent, MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction } from "../protocol/types.js";
import { ChatRouter } from "./chat-router.js";
import type { TriageDecision } from "./chat-triage.js";

function setup(options: { busy?: boolean; decision?: TriageDecision | Error; endTurnDuringTriage?: boolean } = {}) {
  const acts: MinecraftAction[] = [];
  const enqueued: string[] = [];
  const steered: string[] = [];
  const logged: string[] = [];
  const session = { isStreaming: options.busy ?? true };
  const backend = {
    act: async (action: MinecraftAction) => {
      acts.push(action);
      return { ok: true, action: action.type, message: action.type === "cancel" ? "cancelled collect_block" : "said" };
    },
    observe: async () => ({ status: { connected: true, spawned: true, host: "", port: 0 }, inventory: [], players: [], entities: [], nearbyBlocks: [] }),
    status: () => ({ connected: true, spawned: true, host: "", port: 0, username: "Alex" }),
  } as unknown as MinecraftBackend;
  const router = new ChatRouter({
    backend,
    session: {
      get isStreaming() {
        return session.isStreaming;
      },
      prompt: async (text, opts) => {
        expect(opts?.streamingBehavior).toBe("steer");
        steered.push(text);
      },
    },
    queue: { enqueue: (prompt) => enqueued.push(prompt), status: () => ({ running: false }) },
    logger: { info: (event) => logged.push(event), error: (event) => logged.push(event) },
    triage: async () => {
      if (options.endTurnDuringTriage) session.isStreaming = false;
      if (options.decision instanceof Error) throw options.decision;
      return options.decision ?? { decision: "after" };
    },
    npcName: () => "Alex",
  });
  router.promptStarted("Minecraft public chat received.\nFrom: thimble\nMessage: get 32 logs\nRelevance: direct");
  return { router, acts, enqueued, steered, logged };
}

const chat = (message: string): ChatEvent => ({ type: "chat", timestamp: 1, kind: "public", username: "thimble", message, addressedToBot: /alex/i.test(message) });

describe("ChatRouter", () => {
  it("remembers the last request addressed to it, not ambient chat or server messages, including one that interrupted", async () => {
    const { router } = setup({ decision: { decision: "interrupt", reason: "new task" } });
    expect(router.lastRequest()).toMatchObject({ from: "thimble", text: "get 32 logs" });
    router.promptStarted("Minecraft public chat received.\nFrom: Steve\nMessage: nice weather\nRelevance: ambient global");
    router.promptStarted("Minecraft system chat received.\nFrom: server\nMessage: Respawn point set\nRelevance: direct");
    expect(router.lastRequest()).toMatchObject({ from: "thimble", text: "get 32 logs" });
    await router.handle(chat("Alex, continue the quarry"));
    expect(router.lastRequest()).toMatchObject({ from: "thimble", text: "Alex, continue the quarry" });
  });

  it("prompts the agent directly while it is idle, without triage", async () => {
    const { router, enqueued, acts, logged } = setup({ busy: false, decision: { decision: "ignore" } });
    await router.handle(chat("Alex, come here"));
    expect(enqueued).toHaveLength(1);
    expect(acts).toEqual([]);
    expect(logged).not.toContain("chat_triage");
  });

  it("stops at once for a short direct stop command and steers the message into the running turn", async () => {
    const { router, acts, steered, logged } = setup({ decision: new Error("triage must not be asked") });
    await router.handle(chat("Alex stop!"));
    expect(acts).toEqual([{ type: "cancel" }]);
    expect(steered[0]).toContain("INTERRUPTION while you were working on: get 32 logs");
    expect(steered[0]).toContain("thimble said: Alex stop!");
    expect(logged).toContain("chat_stop_command");
  });

  it("answers a side question at once and keeps working", async () => {
    const { router, acts, enqueued, steered } = setup({ decision: { decision: "reply", reply: "12 logs so far!" } });
    await router.handle(chat("Alex how many do you have?"));
    expect(acts).toEqual([{ type: "chat", message: "12 logs so far!" }]);
    expect(enqueued).toEqual([]);
    expect(steered).toEqual([]);
  });

  it("queues a new request for after the task, and ignores chatter", async () => {
    const later = setup({ decision: { decision: "after" } });
    await later.router.handle(chat("Alex, after that bring me some coal"));
    expect(later.enqueued).toHaveLength(1);
    expect(later.acts).toEqual([]);

    const chatter = setup({ decision: { decision: "ignore" } });
    await chatter.router.handle(chat("nice weather today"));
    expect(chatter.enqueued).toEqual([]);
    expect(chatter.acts).toEqual([]);
  });

  it("interrupts: cancels the action and steers the message in", async () => {
    const { router, acts, steered } = setup({ decision: { decision: "interrupt", reason: "new task" } });
    await router.handle(chat("Alex forget the wood, come here"));
    expect(acts).toEqual([{ type: "cancel" }]);
    expect(steered).toHaveLength(1);
  });

  it("cancels an action the agent starts after an interrupt it has not read yet (it was thinking when the message came)", async () => {
    const { router, acts, logged } = setup({ decision: { decision: "interrupt", reason: "new task" } });
    await router.handle(chat("Alex forget the wood, come here"));
    expect(acts).toEqual([{ type: "cancel" }]);
    // the agent goes on with what it planned before reading the message
    router.toolStarted("minecraft_say", {});
    router.toolEnded();
    router.toolStarted("minecraft_collect_block", { block: "oak_log" });
    await new Promise((resolve) => setTimeout(resolve, 600));
    expect(acts).toEqual([{ type: "cancel" }, { type: "cancel" }]);
    expect(logged).toContain("chat_interrupt_late_cancel");
    router.toolEnded();
    // once it has read the message, its actions are its answer to it
    router.steeringDelivered();
    router.toolStarted("minecraft_go_to_player", { username: "Steve" });
    await new Promise((resolve) => setTimeout(resolve, 600));
    expect(acts).toHaveLength(2);
  });
  it("waits (queues) when triage fails, and prompts normally if the turn ended while triaging", async () => {
    const failed = setup({ decision: new Error("model unavailable") });
    await failed.router.handle(chat("Alex what's up"));
    expect(failed.enqueued).toHaveLength(1);

    const ended = setup({ decision: { decision: "interrupt" }, endTurnDuringTriage: true });
    await ended.router.handle(chat("Alex come here"));
    expect(ended.steered).toEqual([]);
    expect(ended.enqueued).toHaveLength(1);
  });
});
