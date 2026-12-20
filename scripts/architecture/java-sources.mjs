import fs from 'node:fs'
import path from 'node:path'

export function javaFiles(base) {
  const files = []
  const stack = [base]
  while (stack.length > 0) {
    const current = stack.pop()
    for (const entry of fs.readdirSync(current, { withFileTypes: true })) {
      const target = path.join(current, entry.name)
      if (entry.isDirectory()) {
        stack.push(target)
      } else if (entry.isFile() && entry.name.endsWith('.java')) {
        files.push(target)
      }
    }
  }
  return files
}

export function parsePackage(text) {
  return text.match(/^package\s+([^;]+);/m)?.[1] ?? ''
}

export function parseImports(text) {
  return Array.from(text.matchAll(/^import\s+(?:static\s+)?([^;]+);/gm), (match) => match[1])
}
