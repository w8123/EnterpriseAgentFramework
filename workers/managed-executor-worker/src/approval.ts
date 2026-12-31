import type { JsonRpcRequest } from './protocol.js';
import type { RuntimeWorkerCommandBatchV1 } from './runtime-client.js';

export type ManagedApprovalDecision = 'accept' | 'decline' | 'cancel';

export interface ApprovalBroker {
  decide(request: JsonRpcRequest, signal: AbortSignal): Promise<ManagedApprovalDecision>;
}

export class FailClosedApprovalBroker implements ApprovalBroker {
  async decide(_request: JsonRpcRequest, _signal: AbortSignal): Promise<ManagedApprovalDecision> {
    return 'cancel';
  }
}

export interface RuntimeApprovalCommandPort {
  commands(afterSequence: number): Promise<RuntimeWorkerCommandBatchV1>;
}

/** Polls one-shot Runtime decisions; malformed, mismatched and failed responses stay fail closed. */
export class RuntimeApprovalBroker implements ApprovalBroker {
  private cursor = 0;

  constructor(
    private readonly runtime: RuntimeApprovalCommandPort,
    private readonly pollIntervalMs = 1_000,
  ) {
    if (!Number.isSafeInteger(pollIntervalMs) || pollIntervalMs < 50 || pollIntervalMs > 30_000) {
      throw new Error('Runtime approval poll interval is invalid');
    }
  }

  async decide(request: JsonRpcRequest, signal: AbortSignal): Promise<ManagedApprovalDecision> {
    while (!signal.aborted) {
      const decision = await this.poll(request, signal);
      if (decision) return decision;
      await abortableDelay(this.pollIntervalMs, signal);
    }
    return 'cancel';
  }

  /** One final read can recover a Runtime decision committed before expiry between two polls. */
  async finalDecision(request: JsonRpcRequest, signal: AbortSignal): Promise<ManagedApprovalDecision> {
    return (await this.poll(request, signal)) ?? 'cancel';
  }

  private async poll(request: JsonRpcRequest, signal: AbortSignal): Promise<ManagedApprovalDecision | undefined> {
    if (signal.aborted) return 'cancel';
    let batch: RuntimeWorkerCommandBatchV1;
    try {
      batch = await this.runtime.commands(this.cursor);
    } catch {
      return 'cancel';
    }
    // A late reply to the cancelled poll must not consume a subsequent request's command.
    if (signal.aborted || !Number.isSafeInteger(batch?.cursor) || batch.cursor < this.cursor
        || !Array.isArray(batch.commands)) return 'cancel';
    let result: ManagedApprovalDecision | undefined;
    let previous = this.cursor;
    for (const command of batch.commands) {
      if (!Number.isSafeInteger(command?.sequence) || command.sequence <= previous
          || command.sequence > batch.cursor || command.type !== 'APPROVAL_DECISION') return 'cancel';
      previous = command.sequence;
      if (command.data?.approvalRequestId !== String(request.id)) continue;
      if (result || command.data?.expired === true) return 'cancel';
      result = normalizeApprovalDecision(command.data?.decision);
    }
    this.cursor = batch.cursor;
    return result;
  }
}

export function normalizeApprovalDecision(value: unknown): ManagedApprovalDecision {
  if (value === 'accept' || value === 'decline' || value === 'cancel') return value;
  return 'cancel';
}

function abortableDelay(milliseconds: number, signal: AbortSignal): Promise<void> {
  if (signal.aborted) return Promise.resolve();
  return new Promise((resolve) => {
    const timer = setTimeout(done, milliseconds);
    const onAbort = () => done();
    function done() {
      clearTimeout(timer);
      signal.removeEventListener('abort', onAbort);
      resolve();
    }
    signal.addEventListener('abort', onAbort, { once: true });
  });
}
