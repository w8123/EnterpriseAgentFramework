import { effectScope } from 'vue'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useModelStream } from './useModelStream'

describe('useModelStream lifecycle and concurrency hardening', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('aborts the previous active stream on concurrent start() and prevents stale finally from resetting new stream state', async () => {
    const encoder = new TextEncoder()
    const signals: AbortSignal[] = []
    let releaseFirstCleanup!: () => void
    const firstCleanupGate = new Promise<void>((resolve) => {
      releaseFirstCleanup = resolve
    })
    let enqueueSecond!: (chunk: string) => void
    let closeSecond!: () => void

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((_url: string, init?: RequestInit) => {
        const signal = init!.signal!
        signals.push(signal)
        if (signals.length === 1) {
          const stream1 = new ReadableStream<Uint8Array>({
            start(controller) {
              controller.enqueue(encoder.encode('data: {"type":"content.delta","text":"OLD"}\n\n'))
              signal.addEventListener('abort', () => {
                void firstCleanupGate.then(() => {
                  try {
                    controller.error(new DOMException('The operation was aborted.', 'AbortError'))
                  } catch {
                    // already cancelled
                  }
                })
              })
            },
          })
          return Promise.resolve({ ok: true, status: 200, body: stream1 })
        }

        const stream2 = new ReadableStream<Uint8Array>({
          start(controller) {
            enqueueSecond = (chunk: string) => controller.enqueue(encoder.encode(chunk))
            closeSecond = () => controller.close()
          },
        })
        return Promise.resolve({ ok: true, status: 200, body: stream2 })
      }),
    )

    const stream = useModelStream()
    const firstTerminals: string[] = []
    const secondTerminals: string[] = []

    const firstRun = stream.start(
      { modelInstanceId: 'model-1', messages: [{ role: 'user', content: 'first' }] },
      { onTerminal: (s) => firstTerminals.push(s.terminal || '') },
    )

    await Promise.resolve()
    await Promise.resolve()
    expect(stream.isStreaming.value).toBe(true)
    expect(signals).toHaveLength(1)
    expect(signals[0].aborted).toBe(false)

    // Start second stream before first stream finishes
    const secondRun = stream.start(
      { modelInstanceId: 'model-1', messages: [{ role: 'user', content: 'second' }] },
      { onTerminal: (s) => secondTerminals.push(s.terminal || '') },
    )

    expect(signals[0].aborted).toBe(true)
    await Promise.resolve()
    await Promise.resolve()
    expect(signals).toHaveLength(2)
    expect(signals[1].aborted).toBe(false)

    // Let first stream settle its delayed abort cleanup; it must NOT reset isStreaming or overwrite content
    releaseFirstCleanup()
    await firstRun
    expect(firstTerminals).toEqual([])
    expect(stream.isStreaming.value).toBe(true)

    enqueueSecond('data: {"type":"content.delta","text":"NEW"}\n\n')
    enqueueSecond('data: {"type":"completed","finishReason":"stop"}\n\n')
    closeSecond()
    await secondRun

    expect(stream.isStreaming.value).toBe(false)
    expect(stream.state.value.content).toBe('NEW')
    expect(secondTerminals).toEqual(['completed'])
  })

  it('silently aborts in-flight stream on Vue EffectScope disposal without invoking onTerminal', async () => {
    let capturedSignal: AbortSignal | undefined
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((_url: string, init?: RequestInit) => {
        capturedSignal = init?.signal ?? undefined
        return new Promise((_resolve, reject) => {
          capturedSignal?.addEventListener('abort', () => {
            reject(new TypeError('network error during teardown'))
          })
        })
      }),
    )

    const onTerminal = vi.fn()
    const scope = effectScope()
    const stream = scope.run(() => useModelStream())!

    const pending = stream.start(
      { modelInstanceId: 'model-1', messages: [{ role: 'user', content: 'long reasoning' }] },
      { onTerminal },
    )
    await Promise.resolve()
    expect(capturedSignal?.aborted).toBe(false)

    // Simulate component unmount / route navigation disposing scope
    scope.stop()
    await pending

    expect(capturedSignal?.aborted).toBe(true)
    expect(stream.isStreaming.value).toBe(false)
    expect(stream.state.value.errorMessage).toBeFalsy()
    expect(onTerminal).not.toHaveBeenCalled()
  })
})
