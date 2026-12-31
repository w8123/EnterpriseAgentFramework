/** Build the standalone declaration from the same entry point as vite.sdk.config.ts. */
import { deepStrictEqual } from 'node:assert'
import { mkdir, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import ts from 'typescript'

const root = fileURLToPath(new URL('../', import.meta.url))
const entry = resolve(root, 'src/sdk/index.ts')
const outPath = resolve(root, 'dist-sdk/embed-chat/index.d.ts')
const options = {
  strict: true,
  target: ts.ScriptTarget.ES2020,
  module: ts.ModuleKind.ESNext,
  moduleResolution: ts.ModuleResolutionKind.Bundler,
  newLine: ts.NewLineKind.LineFeed,
  types: [],
}

function publicSurface(program, path) {
  const checker = program.getTypeChecker()
  const module = checker.getSymbolAtLocation(program.getSourceFile(path))
  const files = new Map()
  const values = []
  const types = []
  for (const symbol of checker.getExportsOfModule(module)) {
    const target = symbol.flags & ts.SymbolFlags.Alias ? checker.getAliasedSymbol(symbol) : symbol
    if (!target.declarations?.length || target.name !== symbol.name) {
      throw new Error(`Cannot flatten SDK export: ${symbol.name}`)
    }
    if (target.flags & ts.SymbolFlags.Type) types.push(symbol.name)
    if (target.flags & ts.SymbolFlags.Value && !checker.getTypeOnlyAliasDeclaration(symbol)) values.push(symbol.name)
    for (const decl of target.declarations) {
      const source = decl.getSourceFile()
      if (!files.has(source)) files.set(source, new Set())
      files.get(source).add(target.name)
    }
  }
  return { files, values: values.sort(), types: types.sort() }
}

// TypeScript emits overloads, default arguments, inferred returns and readonly literals.
// Only retain declarations reachable from the entry, including private type dependencies.
function declarationsFor(program, source, names) {
  let emitted
  const result = program.emit(source, (path, text) => {
    emitted = ts.createSourceFile(path, text, ts.ScriptTarget.Latest, true)
  }, undefined, true)
  if (!emitted || result.diagnostics.length) {
    throw new Error(`Cannot emit ${source.fileName}: ${result.diagnostics.map(d => d.messageText).join(', ')}`)
  }
  const declarations = new Map()
  for (const statement of emitted.statements) {
    const node = ts.isVariableStatement(statement) ? statement.declarationList.declarations[0] : statement
    if (!node.name || !ts.isIdentifier(node.name)) continue
    const name = node.name.text
    if (!declarations.has(name)) declarations.set(name, [])
    declarations.get(name).push(statement)
  }

  const selected = new Set()
  function visit(node) {
    const ref = ts.isTypeReferenceNode(node) ? node.typeName : ts.isTypeQueryNode(node) ? node.exprName : null
    if (ref && ts.isIdentifier(ref)) include(ref.text)
    ts.forEachChild(node, visit)
  }
  function include(name) {
    for (const statement of declarations.get(name) ?? []) {
      if (selected.has(statement)) continue
      selected.add(statement)
      visit(statement)
    }
  }
  for (const name of names) include(name)
  return emitted.statements.filter(stmt => selected.has(stmt)).map(stmt => stmt.getFullText(emitted).trim())
}

function checkStandalone(body, expected) {
  if (ts.preProcessFile(body).importedFiles.length) throw new Error('SDK types must be self-contained')
  const host = ts.createCompilerHost(options)
  const read = host.readFile
  host.readFile = path => resolve(path) === outPath ? body : read(path)
  const program = ts.createProgram([outPath], options, host)
  const file = program.getSourceFile(outPath)
  const errors = [...program.getSyntacticDiagnostics(file), ...program.getSemanticDiagnostics(file)]
  if (errors.length) throw new Error(ts.formatDiagnostics(errors, host))
  const actual = publicSurface(program, outPath)
  deepStrictEqual(actual.values, expected.values, 'SDK value exports differ from src/sdk/index.ts')
  deepStrictEqual(actual.types, expected.types, 'SDK type exports differ from src/sdk/index.ts')
}

export function generateEmbedChatTypes() {
  const program = ts.createProgram([entry, resolve(root, 'env.d.ts')], {
    ...options, declaration: true, emitDeclarationOnly: true, skipLibCheck: true,
  })
  const surface = publicSurface(program, entry)
  const parts = ['/** Generated from src/sdk/index.ts by scripts/generate-embed-chat-dts.mjs. */']
  for (const [source, names] of surface.files) parts.push(...declarationsFor(program, source, names))
  // Without an explicit export list, ambient helpers would also be implicitly exported.
  parts.push('export {};')
  const body = parts.join('\n\n').replace(/\r\n/g, '\n') + '\n'
  checkStandalone(body, surface)
  checkBridgeContract(body)
  return { body, values: surface.values, types: surface.types }
}

function checkBridgeContract(body) {
  // Guardrails: refuse obsolete bridge APIs and require current ones.
  const required = [
    'readonly pageInstanceId',
    'readonly route',
    'readonly registeredActions',
    'readonly actionDefinitions',
    'registerAction(',
    'handleEvent(',
    'onResult(',
    'onActionDefinitionsChange(',
    'buildEafChatSessionPayload(bridge: EafPageBridge, page?: EafPageDescriptor)',
    'resolveEafChatEmbedApiRoot',
    'resolveEafChatPlatformBase',
    'createEafChat(',
    'EafChatTokenProviderContext',
    'EafChatAuthState',
    'tokenTimeoutMs?: number',
    'retry(): Promise<void>',
    'EafChatThemePreset',
    'resolveEafChatThemePrimary',
    "preset?: EafChatThemePreset",
    'EAF_CHAT_THEME_PRESETS',
    'EAF_PAGE_NAVIGATE_ACTION',
    'launcher?: boolean',
    'onOpenChange?: (open: boolean) => void',
    'isOpen(): boolean',
  ]
  for (const token of required) {
    if (!body.includes(token)) {
      throw new Error(`[generate-embed-chat-dts] missing required public surface: ${token}`)
    }
  }
  // Forbid obsolete members on EafPageBridge only (EafChatClient.destroy is valid).
  const bridgeMatch = body.match(/export interface EafPageBridge \{([\s\S]*?)\n\}/)
  if (!bridgeMatch) {
    throw new Error('[generate-embed-chat-dts] EafPageBridge interface missing')
  }
  const bridgeBody = bridgeMatch[1]
  for (const token of ['unregister(', 'destroy(', 'list(', 'execute(']) {
    if (bridgeBody.includes(token)) {
      throw new Error(`[generate-embed-chat-dts] forbidden obsolete Bridge API: ${token}`)
    }
  }
  if (/\bregister\s*\(/.test(bridgeBody.replace(/registerAction\s*\(/g, ''))) {
    throw new Error('[generate-embed-chat-dts] forbidden obsolete Bridge register() leaked into d.ts')
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const { body, values, types } = generateEmbedChatTypes()
  if (!process.argv.includes('--check')) {
    await mkdir(dirname(outPath), { recursive: true })
    await writeFile(outPath, body, 'utf8')
  }
  console.log(`[generate-embed-chat-dts] ${values.length} values, ${types.length} types, ${Buffer.byteLength(body)} bytes`)
}
