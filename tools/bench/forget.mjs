/**
 * Each run starts with the NPC's client remembering nothing of earlier runs on the same stack: the mod's forget action
 * clears its last fight, sightings, respawn bed, change ledger, job, litter list and the land it has seen (biomes and
 * blocks, for find_block's "last seen") (its settings are the runner's to send). The client refuses while the combat
 * reflex has the body, so a fight still going is waited out.
 *
 * `act` sends one action to the NPC's mod and resolves with its answer. Throws when the client does not forget (an
 * older mod without the action, or a fight that does not end): a run must not start with an earlier run's memories.
 */
export async function forgetClientMemory(act, { sleep, waitMs = 60_000, retryMs = 1_000, now = Date.now } = {}) {
  const until = now() + waitMs;
  for (;;) {
    const answer = await act({ type: "forget" });
    if (answer?.ok) return answer;
    if (answer?.data?.busy !== "guardian" || now() >= until) {
      throw new Error(`the NPC's client did not forget the earlier runs: ${answer?.message ?? "no answer"}`);
    }
    await sleep(retryMs);
  }
}
