import { afterEach, describe, expect, it, vi } from 'vitest'
import { streamManagedAiCodingExecution } from '@/api/aiCodingTasks'

vi.mock('@/api/request', () => ({ controlRequest: vi.fn() }))
vi.mock('@/auth/platformSession', () => ({ handlePlatformSessionFailure: vi.fn() }))

const sample = { schema: 'reachai.ai-coding.managed-progress.v1', taskId: 't1', executionId: 'e1',
  status: 'RUNNING', lastEventSequence: 1 }
function listen(body: string, onSnapshot = vi.fn()) {
  const encoder = new TextEncoder()
  const stream = new ReadableStream({
    start(controller) {
      controller.enqueue(encoder.encode('event: managed.snapshot\r'))
      controller.enqueue(encoder.encode('\ndata: ' + body + '\r\n\r\n'))
      controller.close()
    },
  })
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({
    ok: true, headers: new Headers({ 'content-type': 'text/event-stream' }), body: stream,
  }))
  return streamManagedAiCodingExecution('t1', onSnapshot, new AbortController().signal)
}

describe('managed progress SSE', () => {
  afterEach(() => vi.unstubAllGlobals())
  it('keeps the task identity and size checks when CRLF crosses a read', async () => {
    const receive = vi.fn()
    await listen(JSON.stringify(sample), receive)
    expect(receive).toHaveBeenCalledExactlyOnceWith(sample)
    await expect(listen(JSON.stringify({ ...sample, taskId: 'other' }))).rejects.toThrow('契约无效')
    await expect(listen('x'.repeat(65537))).rejects.toThrow('事件超过安全上限')
    await expect(listen('x'.repeat(131073))).rejects.toThrow('缓冲超过安全上限')
  })
})
