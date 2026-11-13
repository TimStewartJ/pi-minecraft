import type { NpcStatus } from "../protocol/types.js";

/** The open job and how far it is toward its plan, from the status, compactly (the dashboard and the console). */
export type JobBrief = { name: string; done: number | null; total: number | null; left: number | null; lowestY: number | null };

export function jobBrief(changes: NpcStatus["changes"]): JobBrief | null {
  if (!changes?.job) return null;
  const progress = changes.progress;
  return {
    name: changes.job,
    done: progress?.done ?? null,
    total: progress?.total ?? null,
    left: progress?.left ?? null,
    lowestY: progress?.leftLowestY ?? null,
  };
}

/** "Your open job: cellar, 182 of 500 positions as planned (318 left, lowest layer left y54)." for a notice. */
export function openJobLine(changes: NpcStatus["changes"]): string | undefined {
  const job = jobBrief(changes);
  if (!job) return undefined;
  if (job.done === null || job.total === null) return `Your open job: ${job.name}.`;
  const left = job.left ?? job.total - job.done;
  const details =
    left > 0
      ? `${left} left${job.lowestY !== null ? `, lowest layer left y${job.lowestY}` : ""}`
      : job.done < job.total
        ? `${job.total - job.done} in chunks not loaded`
        : "all done";
  return `Your open job: ${job.name}, ${job.done} of ${job.total} positions as planned (${details}).`;
}
