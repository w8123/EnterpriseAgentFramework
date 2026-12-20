import fs from 'node:fs'
import path from 'node:path'

export function sourcePaths(root, rel, include) {
  const abs = path.join(root, rel)
  if (!fs.existsSync(abs)) {
    return []
  }
  return fs.readdirSync(abs, { withFileTypes: true }).flatMap((entry) => {
    const child = path.join(rel, entry.name).replaceAll('\\', '/')
    if (entry.isDirectory()) {
      return sourcePaths(root, child, include)
    }
    return entry.isFile() && include(entry.name) ? [child] : []
  })
}
