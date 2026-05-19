export interface TimeoutOptions {
  timeoutMs?: number | undefined;
  signal?: AbortSignal | undefined;
  onCancel?: (() => void) | undefined;
  label?: string | undefined;
}

export async function withTimeout<T>(
  operation: Promise<T> | T,
  { timeoutMs = 30_000, signal, onCancel, label = "operation" }: TimeoutOptions = {},
): Promise<T> {
  if (signal?.aborted) {
    onCancel?.();
    throw new Error(`${label} aborted`);
  }

  return await new Promise<T>((resolve, reject) => {
    let settled = false;

    const finish = (fn: () => void) => {
      if (settled) return;
      settled = true;
      clearTimeout(timeout);
      signal?.removeEventListener("abort", abort);
      fn();
    };

    const abort = () => {
      onCancel?.();
      finish(() => reject(new Error(`${label} aborted`)));
    };

    const timeout = setTimeout(() => {
      onCancel?.();
      finish(() => reject(new Error(`${label} timed out after ${timeoutMs}ms`)));
    }, timeoutMs);

    signal?.addEventListener("abort", abort, { once: true });

    Promise.resolve(operation).then(
      (value) => finish(() => resolve(value)),
      (error: unknown) => finish(() => reject(error)),
    );
  });
}
