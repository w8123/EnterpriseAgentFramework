// Compile the same Apache-2.0 sources twice, varying only the ReachAI patch.
// The checkout, build products and test fonts must not enter product bundles.
import { build } from 'esbuild'
import { execFileSync } from 'node:child_process'
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { tmpdir } from 'node:os'
import { createHash } from 'node:crypto'
const commit = '3a030e91585a4de9cba891157142639e8ec3667d'
const home = import.meta.dirname
const out = join(home, '.work')
mkdirSync(out, { recursive: true })
const args = process.argv.slice(2)
const wps = args.includes('--wps')
const [checkout] = args.filter((s) => s !== '--wps')
const path = checkout ? resolve(checkout) : join(out, 'eigenpal-src')
const git = (cwd, ...args) => execFileSync('git', args, { cwd, encoding: 'utf8', windowsHide: true }).trim()
if (!checkout && !existsSync(path)) {
  git(
    out,
    'clone',
    '--filter=blob:none',
    '--depth',
    '1',
    '--branch',
    'v2.45.1',
    '--sparse',
    'https://github.com/eigenpal/docx-editor.git',
    path,
  )
  git(path, 'sparse-checkout', 'set', 'packages/core')
}
if (
  git(path, 'rev-parse', 'HEAD') !== commit ||
  git(path, 'status', '--porcelain', '--untracked-files=all', '--', 'packages/core')
) {
  throw Error('Use a clean EigenPal v2.45.1 checkout with packages/core')
}
const tree = mkdtempSync(join(tmpdir(), 'reachai-core-'))
const pkg = join(tree, 'packages/core')
const src = join(pkg, 'src')
const deps = join(home, 'node_modules')
const patch = join(home, 'windows-cjk.patch')
const opticalPatch = join(home, 'wps-cjk-optical.patch')
const textboxPatch = join(home, 'textbox-selection.patch')
const sha = (f) => createHash('sha256').update(readFileSync(f)).digest('hex')
const actual = join(path, 'packages/core/src')
const file = 'layout/cjk-line-metrics.ts'
const optical = 'layout/cjk-optical-fit.ts'
const navigation = 'editor/docx-editor-story-navigation.ts'
mkdirSync(join(src, 'editor'), { recursive: true })
cpSync(join(actual, navigation), join(src, navigation))
mkdirSync(join(src, 'layout'), { recursive: true })
cpSync(join(actual, file), join(src, file))
const wpsFiles = [optical, 'layout/body-flow-helpers.ts', 'layout/paragraph-flow.ts']
if (wps) for (const part of wpsFiles) cpSync(join(actual, part), join(src, part))
const alias = {
  module: join(actual, 'layout/node-module-shim.ts'),
  '@docx-editor.dev/core': join(actual, 'index.ts'),
}
for (const part of [
  'layout',
  'output',
  'store',
  'automation',
  'binding',
  'collaboration',
  'editor',
  'export',
]) {
  alias['@docx-editor.dev/core/' + part] = join(actual, part, 'index.ts')
}
alias['@docx-editor.dev/core/collaboration/replication'] = join(actual, 'collaboration/replication.ts')
for (const part of ['editor', 'document', 'interaction', 'modules', 'types']) {
  alias['@docx-editor.dev/core/contracts/' + part] = join(
    actual,
    'contracts',
    part === 'types' ? 'types-barrel.ts' : part + '.ts',
  )
}
const meta = { commit, patch: sha(patch), node: process.version, profile: wps ? 'wps' : 'windows' }
meta.textboxPatch = sha(textboxPatch)
if (wps) meta.opticalPatch = sha(opticalPatch)
for (const name of ['upstream', 'patched']) {
  if (name === 'patched')
    git(tree, 'apply', '--whitespace=error', patch, textboxPatch, ...(wps ? [opticalPatch] : []))
  const outfile = join(out, name + '.js')
  const result = await build({
    absWorkingDir: home,
    metafile: true,
    stdin: {
      contents:
        "import {createDocxEditor} from './index.ts';import {completeProgressiveOpen} from './editor/surface-progressive-open.ts'; window.finish=completeProgressiveOpen;window.make=createDocxEditor",
      resolveDir: actual,
    },
    nodePaths: [deps],
    bundle: true,
    platform: 'browser',
    format: 'esm',
    outfile,
    tsconfigRaw: {},
    alias,
    plugins: [
      {
        name: 'compare-cjk',
        setup(b) {
          b.onLoad({ filter: /docx-editor-story-navigation\.ts$/ }, () => ({
            contents: readFileSync(join(src, navigation), 'utf8'),
            loader: 'ts',
            resolveDir: join(actual, 'editor'),
          }))
          b.onLoad(
            { filter: /[/\\](cjk-line-metrics|cjk-optical-fit|body-flow-helpers|paragraph-flow)\.ts$/ },
            ({ path }) => {
              const target = [file, ...wpsFiles].find((f) => path.replaceAll('\\', '/').endsWith('/' + f))
              if (!target || (target !== file && !wps)) return
              return {
                contents: readFileSync(join(src, target), 'utf8'),
                loader: 'ts',
                resolveDir: join(actual, 'layout'),
              }
            },
          )
        },
      },
    ],
    define: { __DOCX_HARFBUZZ_WASM_URL_SUPPORTED__: 'false' },
    logLimit: 4,
  })
  if (Object.keys(result.metafile.inputs).some((f) => f.includes('node_modules/@docx-editor.dev/core/'))) {
    throw Error('Mixed published and source modules')
  }
  meta[name] = sha(outfile)
}
if (meta.upstream === meta.patched) throw Error('Patch did not reach the browser bundle')
writeFileSync(join(out, 'build.json'), JSON.stringify(meta, null, 2))
console.log(meta)
