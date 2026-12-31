import { Injectable, OnDestroy } from '@angular/core';
import {
  ReachAiPageActionHandler,
  ReachAiPageActionRegistration,
  ReachAiPageActionResult,
  ReachAiPageBridge,
} from './reachai-page-action.types';

@Injectable({ providedIn: 'root' })
export class ReachAiPageActionService implements ReachAiPageBridge, OnDestroy {
  private readonly handlers = new Map<string, ReachAiPageActionHandler>();
  private readonly metadata = new Map<string, Record<string, unknown>>();

  constructor() {
    window.__REACHAI_PAGE_BRIDGE__ = this;
  }

  register<TArgs = unknown, TResult = unknown>(
    pageKey: string,
    actionKey: string,
    handler: ReachAiPageActionHandler<TArgs, TResult>,
    metadata: Record<string, unknown> = {},
  ): void {
    const key = this.keyOf(pageKey, actionKey);
    this.handlers.set(key, handler as ReachAiPageActionHandler);
    this.metadata.set(key, { ...metadata, pageKey, actionKey });
  }

  unregisterPage(pageKey: string): void {
    for (const key of Array.from(this.handlers.keys())) {
      if (key.startsWith(`${pageKey}::`)) {
        this.handlers.delete(key);
        this.metadata.delete(key);
      }
    }
  }

  async execute<TArgs = unknown, TResult = unknown>(
    pageKey: string,
    actionKey: string,
    args?: TArgs,
    options: { confirmed?: boolean; requestId?: string } = {},
  ): Promise<ReachAiPageActionResult<TResult>> {
    const handler = this.handlers.get(this.keyOf(pageKey, actionKey));
    if (!handler) {
      return {
        status: 'ACTION_NOT_FOUND',
        error: { code: 'HANDLER_NOT_FOUND', message: 'Page action handler not found' },
      };
    }
    try {
      return await handler(args, {
        pageKey,
        actionKey,
        confirmed: options.confirmed,
        requestId: options.requestId,
      }) as ReachAiPageActionResult<TResult>;
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      return {
        status: 'FAILED',
        message,
        error: { code: 'HANDLER_ERROR', message },
      };
    }
  }

  list(pageKey?: string): ReachAiPageActionRegistration[] {
    return Array.from(this.metadata.values())
      .filter((item) => !pageKey || item.pageKey === pageKey)
      .map((item) => ({
        pageKey: String(item.pageKey),
        actionKey: String(item.actionKey),
        metadata: item,
      }));
  }

  ngOnDestroy(): void {
    if (window.__REACHAI_PAGE_BRIDGE__ === this) {
      delete window.__REACHAI_PAGE_BRIDGE__;
    }
  }

  private keyOf(pageKey: string, actionKey: string): string {
    return `${pageKey}::${actionKey}`;
  }
}
