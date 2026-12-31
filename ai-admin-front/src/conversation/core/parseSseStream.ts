import { decodeSseFrame, splitSseBuffer, type ParsedSseFrame } from '@/utils/sseFrames'
export type { ParsedSseFrame } from '@/utils/sseFrames'

export interface ParseSseOptions {
  signal?: AbortSignal
}

function parseDataPayload(rawData: string): unknown {
  if (!rawData) return ''
  const trimmed = rawData.trim()
  if (!trimmed) return rawData
  try {
    return JSON.parse(trimmed)
  } catch {
    return rawData
  }
}

export function parseSseFrame(block: string) {
  return decodeSseFrame(block, parseDataPayload)
}

export function parseSseBuffer(buffer: string) {
  return splitSseBuffer(buffer, parseDataPayload)
}

/**
 * 从 ReadableStream 解析 SSE，产出 { event, data }。
 * 支持跨 chunk 不完整 frame、Abort、纯文本/JSON data。
 */
export async function* parseSseStream(
  stream: ReadableStream<Uint8Array>,
  options: ParseSseOptions = {},
): AsyncGenerator<ParsedSseFrame, void, undefined> {
  const reader = stream.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let streamDone = false
  const signal = options.signal

  const throwIfAborted = () => {
    if (signal?.aborted) {
      const err = new DOMException('The operation was aborted.', 'AbortError')
      throw err
    }
  }

  try {
    while (true) {
      throwIfAborted()
      const { done, value } = await reader.read()
      if (done) {
        streamDone = true
        break
      }
      throwIfAborted()
      buffer += decoder.decode(value, { stream: true })
      const parsed = parseSseBuffer(buffer)
      buffer = parsed.rest
      for (const frame of parsed.frames) {
        yield frame
      }
    }
    buffer += decoder.decode()
    if (buffer.trim()) {
      const frame = parseSseFrame(buffer.trim())
      if (frame) yield frame
    }
  } finally {
    if (!streamDone) {
      await reader.cancel().catch(() => {})
    }
    try {
      reader.releaseLock()
    } catch {
      // ignore
    }
  }
}

export function isAbortError(error: unknown): boolean {
  if (!error || typeof error !== 'object') return false
  const name = (error as { name?: string }).name
  return name === 'AbortError'
}
