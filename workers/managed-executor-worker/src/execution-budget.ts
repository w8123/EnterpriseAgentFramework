export const APPROVAL_TIMEOUT_MS = 30 * 60_000;
export const APPROVAL_WAIT_BUDGET_MS = 2 * 60 * 60_000;

export interface ExecutionClock {
  now(): number;
  schedule(delayMs: number, action: () => void): () => void;
}

export const monotonicClock: ExecutionClock = {
  now: () => performance.now(),
  schedule(delayMs, action) {
    const timer = setTimeout(action, Math.ceil(delayMs));
    return () => clearTimeout(timer);
  },
};

/** A single turn can exclude only the time actually spent waiting on acknowledged approvals. */
export class ExecutionBudget {
  private deadline: number;
  private remainingWaitMs: number;
  private readonly pauseEnabled: boolean;
  private cancelTimer?: () => void;
  private stopped = false;

  constructor(
    activeMs: number,
    waitBudgetMs: number,
    private readonly clock: ExecutionClock,
    private readonly onTimeout: () => void,
  ) {
    if (!Number.isSafeInteger(waitBudgetMs) || waitBudgetMs < 0 || waitBudgetMs > APPROVAL_WAIT_BUDGET_MS) {
      throw new Error('Invalid approvalWaitBudgetMs');
    }
    this.deadline = this.clock.now() + activeMs;
    this.remainingWaitMs = waitBudgetMs;
    this.pauseEnabled = waitBudgetMs > 0;
    this.arm();
  }

  get exhausted(): boolean {
    return this.pauseEnabled && this.remainingWaitMs <= 0;
  }

  /** Timer callbacks can lag behind I/O. Check again before applying approval or reporting success. */
  check(): void {
    if (!this.stopped && this.clock.now() >= this.deadline) this.onTimeout();
  }

  // The runner allows at most one open request. Even if its broker ignores cancellation or the
  // event loop stalls, the deadline can move by no more than the agreed window for this request.
  async wait<T>(maximumMs: number, poll: (durationMs: number) => Promise<T>): Promise<T> {
    if (!this.pauseEnabled) return poll(maximumMs);
    const duration = Math.min(maximumMs, this.remainingWaitMs);
    const start = this.clock.now();
    this.deadline += duration;
    this.arm();
    try {
      return await poll(duration);
    } finally {
      const elapsed = Math.min(duration, this.clock.now() - start);
      this.remainingWaitMs -= elapsed;
      this.deadline -= duration - elapsed;
      this.arm();
    }
  }

  stop(): void {
    this.stopped = true;
    this.cancelTimer?.();
  }

  private arm(): void {
    this.cancelTimer?.();
    if (this.stopped) return;
    const remaining = this.deadline - this.clock.now();
    if (remaining <= 0) this.onTimeout();
    else this.cancelTimer = this.clock.schedule(remaining, this.onTimeout);
  }
}
