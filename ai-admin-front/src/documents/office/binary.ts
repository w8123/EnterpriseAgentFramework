import { ALLOWED_IMAGE_MIME_TO_EXT, MAX_SINGLE_ENTRY_BYTES } from './constants'

const textEncoder = new TextEncoder()

export function utf8Encode(text: string): Uint8Array {
  return textEncoder.encode(text)
}

export function utf8Decode(bytes: Uint8Array, fatal = false): string {
  const decoder = new TextDecoder('utf-8', { fatal })
  return decoder.decode(bytes)
}

export function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.byteLength)
  copy.set(bytes)
  return copy.buffer
}

export async function readBlobBytes(blob: Blob): Promise<Uint8Array> {
  if (typeof blob.arrayBuffer === 'function') {
    const buffer = await blob.arrayBuffer()
    return new Uint8Array(buffer)
  }
  return await new Promise<Uint8Array>((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      if (reader.result instanceof ArrayBuffer) {
        resolve(new Uint8Array(reader.result))
      } else {
        reject(new Error('无法读取文件二进制内容'))
      }
    }
    reader.onerror = () => reject(new Error('读取文件失败'))
    reader.readAsArrayBuffer(blob)
  })
}

export function bytesToBase64(bytes: Uint8Array): string {
  const chunkSize = 0x8000
  const chunks: string[] = []
  for (let offset = 0; offset < bytes.length; offset += chunkSize) {
    const slice = bytes.subarray(offset, Math.min(offset + chunkSize, bytes.length))
    let binary = ''
    for (let i = 0; i < slice.length; i += 1) {
      binary += String.fromCharCode(slice[i])
    }
    chunks.push(binary)
  }
  return btoa(chunks.join(''))
}

const PURE_BASE64_RE = /^[A-Za-z0-9+/]*={0,2}$/

export function isPureBase64(input: string): boolean {
  if (input.length === 0 || input.length % 4 !== 0) {
    return false
  }
  return PURE_BASE64_RE.test(input)
}

export function base64ToBytes(base64: string): Uint8Array {
  const trimmed = base64.trim()
  if (!isPureBase64(trimmed)) {
    throw new Error('非法的纯 Base64 编码内容')
  }
  let binary: string
  try {
    binary = atob(trimmed)
  } catch {
    throw new Error('Base64 解码失败')
  }
  const out = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i += 1) {
    out[i] = binary.charCodeAt(i)
  }
  return out
}

export interface ParsedImageData {
  mime: string
  ext: string
  bytes: Uint8Array
}

export function parseDataUrlImage(imageSource: string): ParsedImageData {
  const trimmed = imageSource.trim()
  if (!trimmed.startsWith('data:')) {
    throw new Error('仅允许内嵌光栅图片 Data URL，禁止外部图片源')
  }
  const commaIdx = trimmed.indexOf(',')
  if (commaIdx < 0) {
    throw new Error('图片 Data URL 格式无效')
  }
  const meta = trimmed.slice(5, commaIdx).toLowerCase()
  const payload = trimmed.slice(commaIdx + 1).replace(/\s+/g, '')
  const parts = meta.split(';')
  const rawMime = parts[0] || ''
  const isBase64 = parts.includes('base64')
  const ext = ALLOWED_IMAGE_MIME_TO_EXT[rawMime]
  if (!ext || !isBase64) {
    throw new Error(`不支持或不安全的图片类型: ${rawMime || 'unknown'}`)
  }
  const normalizedMime = rawMime === 'image/jpg' ? 'image/jpeg' : rawMime
  const bytes = base64ToBytes(payload)
  if (bytes.byteLength === 0 || bytes.byteLength > MAX_SINGLE_ENTRY_BYTES) {
    throw new Error('内嵌图片体积无效或超出上限')
  }
  return { mime: normalizedMime, ext, bytes }
}

const EMU_PER_PIXEL = 9525
const MAX_INLINE_IMAGE_WIDTH_EMU = 5_400_000
const DEFAULT_IMAGE_WIDTH_EMU = 3_600_000
const DEFAULT_IMAGE_HEIGHT_EMU = 2_400_000

function readPixelDimensions(
  bytes: Uint8Array,
  mime: string,
): { width: number; height: number } | null {
  if (
    mime === 'image/png' &&
    bytes.length >= 24 &&
    bytes[0] === 0x89 &&
    bytes[1] === 0x50 &&
    bytes[2] === 0x4e &&
    bytes[3] === 0x47
  ) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    const width = view.getUint32(16, false)
    const height = view.getUint32(20, false)
    if (width > 0 && height > 0) {
      return { width, height }
    }
  }
  if (mime === 'image/gif' && bytes.length >= 10 && bytes[0] === 0x47 && bytes[1] === 0x49) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    const width = view.getUint16(6, true)
    const height = view.getUint16(8, true)
    if (width > 0 && height > 0) {
      return { width, height }
    }
  }
  if (mime === 'image/bmp' && bytes.length >= 26 && bytes[0] === 0x42 && bytes[1] === 0x4d) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    const width = Math.abs(view.getInt32(18, true))
    const height = Math.abs(view.getInt32(22, true))
    if (width > 0 && height > 0) {
      return { width, height }
    }
  }
  if (mime === 'image/jpeg' && bytes.length >= 4 && bytes[0] === 0xff && bytes[1] === 0xd8) {
    let offset = 2
    while (offset + 9 < bytes.length) {
      if (bytes[offset] !== 0xff) {
        offset += 1
        continue
      }
      const marker = bytes[offset + 1]
      if (marker === 0xff) {
        offset += 1
        continue
      }
      if (marker === 0xd8 || marker === 0xd9) {
        offset += 2
        continue
      }
      const segLen = (bytes[offset + 2] << 8) | bytes[offset + 3]
      if (segLen < 2 || offset + 2 + segLen > bytes.length) {
        break
      }
      const isSof =
        (marker >= 0xc0 && marker <= 0xc3) ||
        (marker >= 0xc5 && marker <= 0xc7) ||
        (marker >= 0xc9 && marker <= 0xcb) ||
        (marker >= 0xcd && marker <= 0xcf)
      if (isSof && offset + 8 < bytes.length) {
        const height = (bytes[offset + 5] << 8) | bytes[offset + 6]
        const width = (bytes[offset + 7] << 8) | bytes[offset + 8]
        if (width > 0 && height > 0) {
          return { width, height }
        }
      }
      offset += 2 + segLen
    }
  }
  return null
}

export function readImageDimensionsEmu(
  bytes: Uint8Array,
  mime: string,
): { cx: number; cy: number } {
  const dims = readPixelDimensions(bytes, mime)
  if (!dims) {
    return { cx: DEFAULT_IMAGE_WIDTH_EMU, cy: DEFAULT_IMAGE_HEIGHT_EMU }
  }
  let cx = Math.max(EMU_PER_PIXEL, Math.round(dims.width * EMU_PER_PIXEL))
  let cy = Math.max(EMU_PER_PIXEL, Math.round(dims.height * EMU_PER_PIXEL))
  if (cx > MAX_INLINE_IMAGE_WIDTH_EMU) {
    const scale = MAX_INLINE_IMAGE_WIDTH_EMU / cx
    cx = MAX_INLINE_IMAGE_WIDTH_EMU
    cy = Math.max(EMU_PER_PIXEL, Math.round(cy * scale))
  }
  return { cx, cy }
}
