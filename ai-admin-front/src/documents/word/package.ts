import type { DocContent } from '../types'
import { base64ToBytes, toArrayBuffer } from '../office/binary'
import { DOCX_MIME } from '../office/constants'
import { unzipDocxSafely, validateOoxmlPackageSecurity } from '../office/security'

export function validatePackage(bytes: Uint8Array) {
  validateOoxmlPackageSecurity(unzipDocxSafely(bytes))
  return bytes
}

export function wordPackage(content: DocContent) {
  if (content.format !== 'word-v1' || !content.originalDocx) throw Error('缺少 Word 原始文件，请重新导入')
  const bytes = base64ToBytes(content.originalDocx)
  const archive = unzipDocxSafely(bytes)
  const { mainDocPath } = validateOoxmlPackageSecurity(archive)
  return { bytes, archive, mainDocPath }
}

export function wordBytes(content: DocContent) {
  return wordPackage(content).bytes
}

export function wordFile(content: DocContent) {
  return new Blob([toArrayBuffer(wordBytes(content))], { type: DOCX_MIME })
}

export function hasReview(c: DocContent) {
  return c.comments.length > 0 || c.suggestions.some((s) => s.status === 'pending')
}
