import type { DocContent } from '../types'
import { readBlobBytes, utf8Decode } from './binary'
import { exportDocxBlob } from './docxExport'
import { importDocxBytes } from './docxImport'
import { detectAndValidateInputFormat } from './security'
import { importMarkdownDocument, importTextDocument } from './textImport'
import { hasReview, wordFile } from '../word/package'

export async function importDocument(file: File, native = false): Promise<DocContent> {
  const bytes = await readBlobBytes(file)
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
