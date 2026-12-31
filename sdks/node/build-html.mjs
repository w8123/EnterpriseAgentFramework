// Keep the SDK usable from CommonJS on all Node 20 releases. The parser is ESM.
import { copyFile } from 'node:fs/promises'
import { build } from 'esbuild'

await build({
  entryPoints: ['src/html-text.ts'],
  outfile: 'dist/html-text.js',
  bundle: true,
  platform: 'node',
  target: 'node20',
  format: 'cjs',
})
for (const dependency of ['parse5', 'entities']) {
  await copyFile(`node_modules/${dependency}/LICENSE`, `dist/LICENSE.${dependency}`)
}
