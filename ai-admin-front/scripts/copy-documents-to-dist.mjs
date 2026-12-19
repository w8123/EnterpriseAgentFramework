import { copyFileSync, mkdirSync } from 'node:fs'
const target = new URL('../dist/sdk/documents/', import.meta.url)
mkdirSync(target, { recursive: true })
for (const file of ['reachai-documents.umd.js', 'index.mjs', 'style.css', 'word-notices.txt']) {
  copyFileSync(new URL('../dist-sdk/documents/' + file, import.meta.url), new URL(file, target))
}
