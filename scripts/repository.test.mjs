// Keep the existing "node --test scripts/*.test.mjs" entry point after grouping
// tools by topic. Projects with a package.json run their own suites and fixtures.
import { existsSync, readdirSync } from 'node:fs'

const root = new URL('./', import.meta.url)
for (const entry of readdirSync(root, { withFileTypes: true })) {
  if (!entry.isDirectory() || entry.name === 'fixtures') continue
  const dir = new URL(entry.name + '/', root)
  if (existsSync(new URL('package.json', dir))) continue
  for (const name of readdirSync(dir).sort()) {
    if (name.endsWith('.test.mjs')) await import(new URL(name, dir))
  }
}
