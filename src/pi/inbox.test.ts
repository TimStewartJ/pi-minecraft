import { describe, expect, it } from "vitest";
import { Inbox, type InboxSession } from "./inbox.js";

/** A stand-in for Pi's session: a turn runs until finished; while it runs, steering and follow-ups queue up. */
function fakeSession() {
  let finishTurn: (() => void) | undefined;
  const session = {
    isStreaming: false,
    steering: [] as string[],
    followUp: [] as string[],
    turns: [] as string[],
    refuseNext: 0,
    async prompt(text: string, options?: { streamingBehavior?: "steer" | "followUp" }) {
      if (session.refuseNext > 0) {
        session.refuseNext--;
        throw new Error("Agent is already processing");
      }
      if (session.isStreaming) {
        (options?.streamingBehavior === "followUp" ? session.followUp : session.steering).push(text);
        return;
      }
      session.turns.push(text);
      session.isStreaming = true;
      await new Promise<void>((resolve) => {
        finishTurn = resolve;
      });
      session.isStreaming = false;
    },
    getSteeringMessages: () => session.steering,
    getFollowUpMessages: () => session.followUp,
    clearQueue() {
      const taken = { steering: session.steering, followUp: session.followUp };
      session.steering = [];
      session.followUp = [];
      return taken;
    },
    /** Pi reads the steering after the current round of tool calls. */
    readSteering: () => session.steering.splice(0),
    endTurn: async () => {
      finishTurn?.();
      await new Promise((resolve) => setTimeout(resolve, 0));
    },
  };
  return session;
}

const logger = { info: () => {}, error: () => {} };
const tick = () => new Promise((resolve) => setTimeout(resolve, 0));

describe("Inbox", () => {
  it("starts a turn when idle, and while that turn runs hands later messages over after the current action, not at the turn's end", async () => {
    const session = fakeSession();
    const sent: Array<[string, boolean]> = [];
    const inbox = new Inbox(session as unknown as InboxSession, logger, (prompt, notice) => sent.push([prompt, notice]));
    inbox.enqueue("dig the quarry");
    expect(session.turns).toEqual(["dig the quarry"]);
    expect(inbox.status()).toMatchObject({ queued: 0, running: true });

    // a console question while it works: steered at once (Pi reads it after the action running now)
    inbox.enqueue("any andesite in there?");
    expect(session.steering).toEqual(["any andesite in there?"]);
    expect(session.followUp).toEqual([]);
    expect(sent).toEqual([
      ["dig the quarry", false],
      ["any andesite in there?", false],
    ]);
    await session.endTurn();
    expect(inbox.status()).toMatchObject({ queued: 0, running: false });
  });

  it("tells its listeners when a message is steered into the running turn (not when it starts a turn)", async () => {
    const session = fakeSession();
    const inbox = new Inbox(session as unknown as InboxSession, logger);
    let told = 0;
    const stop = inbox.onWaiting(() => told++);
    inbox.enqueue("dig the quarry");
    expect(told).toBe(0);
    inbox.enqueue("how is it going?");
    expect(told).toBe(1);
    stop();
    inbox.enqueue("and now?");
    expect(told).toBe(1);
    await session.endTurn();
  });

  it("a newer notice of the same kind replaces one not read yet, held or already with Pi, keeping the others in order", async () => {
    const session = fakeSession();
    const inbox = new Inbox(session as unknown as InboxSession, logger);
    inbox.enqueue("quarry");
    inbox.enqueue("[morning] day 1", { notice: true, key: "night:morning" });
    inbox.enqueue("how is it going?");
    inbox.enqueue("[morning] day 2", { notice: true, key: "night:morning" });
    expect(session.steering).toEqual(["how is it going?", "[morning] day 2"]);

    // once read, a notice is history: the next one of its kind is simply new
    session.readSteering();
    inbox.flush();
    inbox.enqueue("[morning] day 3", { notice: true, key: "night:morning" });
    expect(session.steering).toEqual(["[morning] day 3"]);
    await session.endTurn();
  });

  it("holds everything while the survival reflex has the body, then hands it over", async () => {
    const session = fakeSession();
    const inbox = new Inbox(session as unknown as InboxSession, logger);
    inbox.suspend("survival_watchdog");
    inbox.enqueue("[idle] reminder", { notice: true, key: "idle" });
    inbox.enqueue("[idle] reminder again", { notice: true, key: "idle" });
    expect(session.turns).toEqual([]);
    expect(inbox.status().queued).toBe(1);
    inbox.resume("survival_watchdog");
    expect(session.turns).toEqual(["[idle] reminder again"]);
    await session.endTurn();
  });

  it("sends what waited as the next turn when a turn ends, and retries a message Pi refused while a turn was starting", async () => {
    const session = fakeSession();
    const inbox = new Inbox(session as unknown as InboxSession, logger);
    session.refuseNext = 1;
    inbox.enqueue("come here");
    await tick();
    await tick();
    // refused once, then taken
    expect(session.turns).toEqual(["come here"]);
    await session.endTurn();

    // a turn somebody else started (an interruption) ends with something still held: the inbox starts the next one
    inbox.suspend("fight");
    inbox.enqueue("after the fight");
    inbox.resume("fight");
    expect(session.turns).toEqual(["come here", "after the fight"]);
    await session.endTurn();
  });
});
