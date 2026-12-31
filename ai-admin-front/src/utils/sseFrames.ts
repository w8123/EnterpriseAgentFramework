export interface ParsedSseFrame {
  event: string
  data: unknown
  rawData: string
  id?: string
}

/**
 * 将已完整的 SSE frame 文本解析为事件。
 * 支持多行 data:、event:、id:。
 */
export function decodeSseFrame(block: string, decode: (data: string) => unknown): ParsedSseFrame | null {
  const normalized = block.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  const lines = normalized.split('\n')
  let event = 'message'
  let id: string | undefined
  const dataLines: string[] = []

  for (const line of lines) {
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) {
      event = line.slice(6).trim()
      continue
    }
    if (line.startsWith('id:')) {
      id = line.slice(3).trim()
      continue
    }
    if (line.startsWith('data:')) {
      dataLines.push(line.slice(5).replace(/^ /, ''))
    }
  }

  if (!dataLines.length && event === 'message') return null
  const rawData = dataLines.join('\n')
  return {
    event,
    rawData,
    data: decode(rawData),
    id,
  }
}

/** Incremental buffer parse supporting \\n\\n and \\r\\n\\r\\n boundaries. */
export function splitSseBuffer(buffer: string, decode: (data: string) => unknown): { frames: ParsedSseFrame[]; rest: string } {
  const frames: ParsedSseFrame[] = []
  // Hold a trailing lone CR until the next chunk arrives so "\r" + "\n" is not
  // prematurely turned into a blank-line boundary between multi-line data fields.
  const holdTrailingCr = buffer.endsWith('\r')
  let rest = holdTrailingCr ? buffer.slice(0, -1) : buffer
  rest = rest.replace(/\r\n/g, '\n').replace(/\r/g, '\n')

  let boundary = rest.indexOf('\n\n')
  while (boundary >= 0) {
    const block = rest.slice(0, boundary)
    rest = rest.slice(boundary + 2)
    const frame = decodeSseFrame(block, decode)
    if (frame) frames.push(frame)
    boundary = rest.indexOf('\n\n')
  }
  if (holdTrailingCr) {
    rest += '\r'
  }
  return { frames, rest }
}
