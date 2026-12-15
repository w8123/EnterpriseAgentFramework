import { computed, getCurrentScope, onScopeDispose, ref } from 'vue'
import type { ModelChatRequest, ModelStreamState } from '@/types/model'
import { platformCsrfHeaders } from '@/utils/platformAuth'
import {
  createEmptyModelStreamState,
  decodeModelStreamEvent,
  markStreamAborted,
  markStreamInterrupted,
  parseSseBuffer,
  reduceModelStreamEvent,
} from './modelStream'

export interface ModelStreamOptions {
  onEvent?: (state: ModelStreamState) => void
  onTerminal?: (state: ModelStreamState) => void
  onError?: (error: Error, state: ModelStreamState) => void
}

const STREAM_EVENTS_URL = '/model/chat/stream/events'

/**
 * Structured model stream consumer for POST /model/chat/stream/events.
 * No fallback to text stream or sync chat.
 */
export function useModelStream() {
  const state = ref<ModelStreamState>(createEmptyModelStreamState())
  const isStreaming = ref(false)
  const error = ref<Error | null>(null)
  let abortController: AbortController | null = null
  let scopeDisposed = false

  const content = computed(() => state.value.content)
  const reasoningContent = computed(() => state.value.reasoningContent)
  const toolCalls = computed(() => state.value.toolCalls)
  const usage = computed(() => state.value.usage)

  async function start(body: ModelChatRequest, options?: ModelStreamOptions) {
    // Abort any unfinished previous stream before starting a new one.
    abortController?.abort()

    const localController = new AbortController()
    abortController = localController
    let localTerminalNotified = false

    const isCurrent = () => abortController === localController
    const notifyLocalTerminal = (next: ModelStreamState) => {
      if (localTerminalNotified || scopeDisposed || !isCurrent()) return
      localTerminalNotified = true
      options?.onTerminal?.(next)
    }
    const handleAbortedExit = () => {
      if (scopeDisposed || !isCurrent()) return
      const next = markStreamAborted(state.value)
      state.value = next
      notifyLocalTerminal(next)
    }

    // Clear previous round (including usage) before any network I/O.
    state.value = createEmptyModelStreamState()
    error.value = null
    isStreaming.value = true

    let reader: ReadableStreamDefaultReader<Uint8Array> | null = null

    try {
      const response = await fetch(STREAM_EVENTS_URL, {
        method: 'POST',
        headers: platformCsrfHeaders({ 'Content-Type': 'application/json', Accept: 'text/event-stream' }),
        body: JSON.stringify(body),
        signal: localController.signal,
      })

      if (localController.signal.aborted) {
        handleAbortedExit()
        return
      }
      if (scopeDisposed || !isCurrent()) return

      if (!response.ok) {
        const message = `HTTP ${response.status}: ${response.statusText || '模型流请求失败'}`
        const next = reduceModelStreamEvent(state.value, {
          type: 'error',
          code: `HTTP_${response.status}`,
          message,
        })
        state.value = next
        const err = new Error(message)
        error.value = err
        options?.onError?.(err, next)
        notifyLocalTerminal(next)
        return
      }

      if (!response.body) {
        const next = markStreamInterrupted(state.value)
        state.value = next
        const err = new Error(next.errorMessage || '模型流中断')
        error.value = err
        options?.onError?.(err, next)
        notifyLocalTerminal(next)
        return
      }

      reader = response.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''

      while (true) {
        if (localController.signal.aborted) {
          handleAbortedExit()
          return
        }
        const { done, value } = await reader.read()
        if (localController.signal.aborted) {
          handleAbortedExit()
          return
        }
        if (scopeDisposed || !isCurrent()) return
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const parsed = parseSseBuffer(buffer)
        buffer = parsed.rest
        for (const frame of parsed.frames) {
          if (localController.signal.aborted) {
            handleAbortedExit()
            return
          }
          if (scopeDisposed || !isCurrent()) return
          applyFrame(frame.data, options, () => !scopeDisposed && isCurrent())
          if (state.value.terminal) {
            notifyLocalTerminal(state.value)
            return
          }
        }
      }

      if (localController.signal.aborted) {
        handleAbortedExit()
        return
      }
      if (scopeDisposed || !isCurrent()) return

      if (buffer.trim()) {
        const parsed = parseSseBuffer(`${buffer}\n\n`)
        for (const frame of parsed.frames) {
          if (localController.signal.aborted) {
            handleAbortedExit()
            return
          }
          if (scopeDisposed || !isCurrent()) return
          applyFrame(frame.data, options, () => !scopeDisposed && isCurrent())
          if (state.value.terminal) {
            notifyLocalTerminal(state.value)
            return
          }
        }
      }

      if (!state.value.terminal) {
        if (localController.signal.aborted) {
          handleAbortedExit()
          return
        }
        if (scopeDisposed || !isCurrent()) return
        const next = markStreamInterrupted(state.value)
        state.value = next
        const err = new Error(next.errorMessage || '模型流中断')
        error.value = err
        options?.onError?.(err, next)
        notifyLocalTerminal(next)
      }
    } catch (e) {
      if (localController.signal.aborted || (e as Error)?.name === 'AbortError') {
        handleAbortedExit()
        return
      }
      if (scopeDisposed || !isCurrent()) return
      const err = e instanceof Error ? e : new Error(String(e))
      error.value = err
      const next = reduceModelStreamEvent(state.value, {
        type: 'error',
        code: 'MODEL_STREAM_NETWORK_ERROR',
        message: err.message,
      })
      state.value = next
      options?.onError?.(err, next)
      notifyLocalTerminal(next)
    } finally {
      await releaseReader(reader)
      if (abortController === localController) {
        isStreaming.value = false
        abortController = null
      }
    }
  }

  async function releaseReader(reader: ReadableStreamDefaultReader<Uint8Array> | null) {
    if (!reader) return
    try {
      await reader.cancel()
    } catch {
      // Reader may already be closed after terminal/abort.
    }
    try {
      reader.releaseLock()
    } catch {
      // ignore
    }
  }

  function applyFrame(data: unknown, options: ModelStreamOptions | undefined, canEmit: () => boolean) {
    if (!canEmit() || state.value.terminal) return
    const event = decodeModelStreamEvent(data)
    if (!event) return
    state.value = reduceModelStreamEvent(state.value, event)
    if (canEmit()) {
      options?.onEvent?.(state.value)
    }
  }

  function stop() {
    abortController?.abort()
  }

  if (getCurrentScope()) {
    onScopeDispose(() => {
      scopeDisposed = true
      stop()
    })
  }

  return {
    state,
    content,
    reasoningContent,
    toolCalls,
    usage,
    isStreaming,
    error,
    start,
    stop,
  }
}
