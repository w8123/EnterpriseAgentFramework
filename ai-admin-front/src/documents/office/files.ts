import type { DocContent } from '../types'
import { bytesToBase64, base64ToBytes, toArrayBuffer, readBlobBytes, utf8Decode } from './binary'
import { exportDocxBlob } from './docxExport'
import { importDocxBytes } from './docxImport'
import { detectAndValidateInputFormat } from './security'
import { importMarkdownDocument, importTextDocument } from './textImport'
import { hasReview, wordFile } from '../word/package'

export async function importDocument(file: File, native = false): Promise<DocContent> {
  const pdf = /\.pdf$/i.test(file.name)
  if (pdf && file.size > 8 * 1024 * 1024) throw Error('PDF 文件超过 8 MiB，请拆分后导入')
  const bytes = await readBlobBytes(file)
  if (pdf) {
    if (String.fromCharCode(...bytes.subarray(0, 5)) !== '%PDF-') throw Error('请选择有效的 PDF 文件')
    // CREATE derives the authoritative physical page blocks from the binary.
    return { format: 'pdf-v1', originalPdf: bytesToBase64(bytes),
      blocks: [{ id: 'pdf-1', kind: 'paragraph', text: '' }], comments: [], suggestions: [] }
  }
  const format = detectAndValidateInputFormat(file, bytes)
  if (format === 'docx') {
    if (native) return (await import('../word/engine')).importWord(bytes)
    return importDocxBytes(bytes)
  }
  const text = utf8Decode(bytes, true)
  if (format === 'md') {
    return importMarkdownDocument(text)
  }
  return importTextDocument(text)
}

export function exportDocument(content: DocContent, reviewed = false): Blob {
  if (content.format === 'pdf-v1') {
    if (reviewed) throw Error('PDF 暂不支持审阅版导出，批注和建议仅保存在工作台')
    if (!content.originalPdf) throw Error('PDF 原件数据缺失')
    return new Blob([toArrayBuffer(base64ToBytes(content.originalPdf))], { type: 'application/pdf' })
  }
  if (content.format === 'word-v1') {
    if (reviewed && hasReview(content)) throw Error('Word 审阅导出请使用 exportFileAsync')
    return wordFile(content)
  }
  return exportDocxBlob(content, reviewed)
}

export async function exportCurrent(content: DocContent, reviewed = false) {
  if (content.format === 'word-v1' && reviewed && hasReview(content))
    return (await import('../word/review')).reviewedWord(content)
  return exportDocument(content, reviewed)
}
