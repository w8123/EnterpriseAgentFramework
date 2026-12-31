import fs from 'node:fs'
import path from 'node:path'
import { createRequire } from 'node:module'
import { pathToFileURL } from 'node:url'

// Use the frontend's declared TypeScript dependency, including when this
// script is invoked from a different working directory.
const frontendRequire = createRequire(new URL('../../ai-admin-front/package.json', import.meta.url))
const ts = frontendRequire('typescript')
const { parse: parseSfc } = frontendRequire('@vue/compiler-sfc')
const { parse: parseTemplate, NodeTypes } = frontendRequire('@vue/compiler-dom')

const HTTP_METHODS = new Set(['get', 'post', 'put', 'patch', 'delete', 'head', 'options'])

function stripVueMarkup(text) {
  const blank = (value) => value.replace(/[^\r\n]/g, ' ')
  let result = ''
  let cursor = 0
  const scripts = /<script\b[^>]*>([\s\S]*?)<\/script\s*>/gi
  for (const match of text.matchAll(scripts)) {
    const bodyOffset = match[0].indexOf('>') + 1
    result += blank(text.slice(cursor, match.index + bodyOffset))
    result += match[1]
    result += blank(match[0].slice(bodyOffset + match[1].length))
    cursor = match.index + match[0].length
  }
  return result + blank(text.slice(cursor))
}

function imports(source) {
  const clients = new Map()
  for (const statement of source.statements) {
    if (!ts.isImportDeclaration(statement) || !ts.isStringLiteral(statement.moduleSpecifier)) continue
    const name = statement.moduleSpecifier.text
    if (!/(?:^|\/)request$/.test(name) || !statement.importClause) continue
    const clause = statement.importClause
    if (clause.name) clients.set(clause.name.text, { name: 'knowledge', base: '/ai' })
    const bindings = clause.namedBindings
    if (!bindings || !ts.isNamedImports(bindings)) continue
    for (const item of bindings.elements) {
      const imported = item.propertyName?.text ?? item.name.text
      if (imported === 'controlRequest') clients.set(item.name.text, { name: 'control', base: '' })
      if (imported === 'modelRequest') clients.set(item.name.text, { name: 'model', base: '/model' })
    }
  }
  return clients
}

function topLevelBindings(source) {
  const constants = new Map()
  const helpers = new Map()
  for (const statement of source.statements) {
    if (ts.isVariableStatement(statement)) {
      if (!(statement.declarationList.flags & ts.NodeFlags.Const)) continue
      for (const declaration of statement.declarationList.declarations) {
        if (ts.isIdentifier(declaration.name) && declaration.initializer) {
          if (ts.isArrowFunction(declaration.initializer)) {
            const helper = declaration.initializer
            if (!ts.isBlock(helper.body)
                || (helper.body.statements.length === 1 && ts.isReturnStatement(helper.body.statements[0])
                    && helper.body.statements[0].expression)) {
              helpers.set(declaration.name.text, helper)
            }
          } else {
            constants.set(declaration.name.text, declaration.initializer)
          }
        }
      }
    } else if (ts.isFunctionDeclaration(statement) && statement.name && statement.body) {
      const returns = statement.body.statements.filter(ts.isReturnStatement)
      if (statement.body.statements.length === 1 && returns.length === 1 && returns[0].expression) {
        helpers.set(statement.name.text, statement)
      }
    }
  }
  return { constants, helpers }
}

function functionParameters(node) {
  const parameters = new Set()
  for (let current = node.parent; current; current = current.parent) {
    if (!ts.isFunctionLike(current)) continue
    for (const parameter of current.parameters) {
      if (ts.isIdentifier(parameter.name)) parameters.add(parameter.name.text)
    }
  }
  return parameters
}

function bindsName(binding, name) {
  if (ts.isIdentifier(binding)) return binding.text === name
  return binding.elements.some(element => ts.isBindingElement(element) && bindsName(element.name, name))
}

// Follow earlier local constants across nested blocks (e.g. a URL reused in a try block).
// An unknown local still shadows any same-named outer constant.
function localInitializer(identifier) {
  for (let scope = identifier.parent; scope; scope = scope.parent) {
    if (ts.isFunctionLike(scope)) {
      const parameter = scope.parameters.find(p => bindsName(p.name, identifier.text))
      if (parameter) return ts.isIdentifier(parameter.name) ? undefined : null
    }
    if (ts.isCatchClause(scope) && scope.variableDeclaration
        && bindsName(scope.variableDeclaration.name, identifier.text)) return null
    if ((ts.isForOfStatement(scope) || ts.isForInStatement(scope) || ts.isForStatement(scope))
        && scope.initializer && ts.isVariableDeclarationList(scope.initializer)
        && scope.initializer.declarations.some(d => bindsName(d.name, identifier.text))) return null
    if (!ts.isBlock(scope)) continue
    for (const statement of scope.statements) {
      if (!ts.isVariableStatement(statement)) continue
      const list = statement.declarationList
      for (const declaration of list.declarations) {
        if (!bindsName(declaration.name, identifier.text)) continue
        if (!(list.flags & ts.NodeFlags.Const) || !ts.isIdentifier(declaration.name)
            || declaration.end > identifier.pos) return null
        return declaration.initializer ?? null
      }
    }
  }
}

function renderExpression(node, bindings, parameters, values = new Map(), seen = new Set()) {
  if (!node) return { value: '{?missing}', unresolved: true }
  if (ts.isParenthesizedExpression(node) || ts.isAsExpression(node) || ts.isNonNullExpression(node)) {
    return renderExpression(node.expression, bindings, parameters, values, seen)
  }
  if (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)) {
    return { value: node.text, unresolved: false }
  }
  if (ts.isIdentifier(node)) {
    if (values.has(node.text)) return values.get(node.text)
    const local = localInitializer(node)
    if (local === null) return { value: `{?${node.text}}`, unresolved: true }
    if (local) return renderExpression(local, bindings, parameters, values, seen)
    if (parameters.has(node.text)) return { value: `{${node.text}}`, unresolved: false }
    if (bindings.constants.has(node.text) && !seen.has(node.text)) {
      const next = new Set(seen).add(node.text)
      return renderExpression(bindings.constants.get(node.text), bindings, parameters, values, next)
    }
    return { value: `{?${node.text}}`, unresolved: true }
  }
  if (ts.isTemplateExpression(node)) {
    let value = node.head.text
    let unresolved = false
    for (const span of node.templateSpans) {
      const part = renderExpression(span.expression, bindings, parameters, values, seen)
      value += part.value + span.literal.text
      unresolved ||= part.unresolved
    }
    return { value, unresolved }
  }
  if (ts.isBinaryExpression(node) && node.operatorToken.kind === ts.SyntaxKind.PlusToken) {
    const left = renderExpression(node.left, bindings, parameters, values, seen)
    const right = renderExpression(node.right, bindings, parameters, values, seen)
    return { value: left.value + right.value, unresolved: left.unresolved || right.unresolved }
  }
  if (ts.isCallExpression(node) && ts.isIdentifier(node.expression)) {
    if (node.expression.text === 'encodeURIComponent' && node.arguments.length === 1) {
      const part = renderExpression(node.arguments[0], bindings, parameters, values, seen)
      // Resolve these fields only when they occupy a complete segment below a known API root.
      const field = part.unresolved && part.value.match(/^\{\?(?:\w+\.)*(id|version|projectCode)\}$/)
      return field ? { value: '{?encoded:' + field[1] + '}', unresolved: true } : part
    }
    const helperName = node.expression.text
    const helper = bindings.helpers.get(helperName)
    if (helper && !seen.has(`helper:${helperName}`)) {
      const nextValues = new Map(values)
      for (const [index, parameter] of helper.parameters.entries()) {
        if (ts.isIdentifier(parameter.name)) {
          nextValues.set(parameter.name.text,
            renderExpression(node.arguments[index], bindings, parameters, values, seen))
        }
      }
      const expression = ts.isBlock(helper.body) ? helper.body.statements[0].expression : helper.body
      return renderExpression(expression, bindings, parameters, nextValues, new Set(seen).add(`helper:${helperName}`))
    }
  }
  return { value: `{?${node.getText().replace(/\s+/g, ' ').slice(0, 80)}}`, unresolved: true }
}

function fetchMethod(call) {
  if (call.arguments.length < 2) return 'GET'
  const options = call.arguments[1]
  if (!ts.isObjectLiteralExpression(options)) return 'UNKNOWN'
  let method = 'GET'
  for (const property of options.properties) {
    // A spread can replace a previously supplied method. A following explicit
    // method can still make the final request unambiguous.
    if (ts.isSpreadAssignment(property)) method = 'UNKNOWN'
    if (ts.isPropertyAssignment(property) && property.name.getText() === 'method') {
      method = ts.isStringLiteral(property.initializer) ? property.initializer.text.toUpperCase() : 'UNKNOWN'
    }
  }
  return method
}

function functionName(node) {
  for (let current = node.parent; current; current = current.parent) {
    if ((ts.isFunctionDeclaration(current) || ts.isMethodDeclaration(current)) && current.name) {
      return current.name.getText()
    }
    if (ts.isVariableDeclaration(current) && ts.isIdentifier(current.name)
        && current.initializer && (ts.isArrowFunction(current.initializer)
          || ts.isFunctionExpression(current.initializer))) return current.name.text
  }
  return null
}

function surface(file, node) {
  // Only calls in the embedded client use a business-page session. Other document clients stay in scope.
  if (file === 'ai-admin-front/src/documents/client.ts') {
    for (let parent = node?.parent; parent; parent = parent.parent) {
      if (ts.isFunctionDeclaration(parent) && parent.name?.text === 'createEmbedClient') return 'embedded-sdk'
    }
  }
  if (file.startsWith('ai-admin-front/src/sdk/')) return 'embedded-sdk'
  if (file === 'ai-admin-front/src/views/EmployeePortal.vue'
      || file === 'ai-admin-front/src/api/employeePortal.ts') return 'employee-portal'
  if (file === 'ai-admin-front/src/api/memory.ts') {
    for (let parent = node?.parent; parent; parent = parent.parent) {
      if (ts.isFunctionDeclaration(parent) && parent.name?.text === 'portalMemoryTransport') return 'employee-portal'
    }
  }
  return 'admin-frontend'
}

function pathBranches(expression) {
  if (expression && ts.isParenthesizedExpression(expression)) return pathBranches(expression.expression)
  if (expression && ts.isConditionalExpression(expression)) {
    return [...pathBranches(expression.whenTrue), ...pathBranches(expression.whenFalse)]
  }
  return [expression]
}

// Resolve only literal named exports from local files already included in the inventory.
// Dynamic exports and untrusted paths stay unresolved. No frontend module gets executed.
function addImportedRoots(source, bindings, sources) {
  for (const statement of source.statements) {
    if (!ts.isImportDeclaration(statement) || !ts.isStringLiteral(statement.moduleSpecifier)) continue
    const spec = statement.moduleSpecifier.text
    const named = statement.importClause?.namedBindings
    if (!named || !ts.isNamedImports(named) || !spec.startsWith('.')) continue
    const file = path.posix.join(path.posix.dirname(source.fileName), spec.replace(/\.ts$/, '') + '.ts')
    const text = sources.get(file)
    if (!text || !text.includes('/api/')) continue
    const module = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, false, ts.ScriptKind.TS)
    for (const stmt of module.statements) {
      if (!ts.isVariableStatement(stmt) || !(stmt.declarationList.flags & ts.NodeFlags.Const)
          || !stmt.modifiers?.some(mod => mod.kind === ts.SyntaxKind.ExportKeyword)) continue
      for (const decl of stmt.declarationList.declarations) {
        if (!ts.isIdentifier(decl.name) || !decl.initializer || !ts.isStringLiteralLike(decl.initializer)
            || !decl.initializer.text.startsWith('/api/')) continue
        const ref = named.elements.find(el => (el.propertyName ?? el.name).text === decl.name.text)
        if (ref) bindings.constants.set(ref.name.text, decl.initializer)
      }
    }
  }
}

function requestOption(options, key) {
  if (!options || !ts.isObjectLiteralExpression(options)) return
  let value
  for (const option of options.properties) {
    if (ts.isSpreadAssignment(option) || ts.isComputedPropertyName(option.name)) value = undefined
    else if (option.name.text === key) value = ts.isPropertyAssignment(option) ? option.initializer
      : ts.isShorthandPropertyAssignment(option) ? option.name : undefined
  }
  return value
}

function httpMethod(node) {
  return node && ts.isStringLiteralLike(node) && HTTP_METHODS.has(node.text.toLowerCase())
    ? node.text.toUpperCase() : 'UNKNOWN'
}

// Expand a typed request adapter only when its path and method are forwarded unchanged.
// An unrecognised adapter stays visible as an unresolved request.
function memoryControlRequests(call, url, method, sources) {
  if (!sources || !url || !ts.isBinaryExpression(url) || url.operatorToken.kind !== ts.SyntaxKind.PlusToken
      || !ts.isIdentifier(url.right) || !method || !ts.isIdentifier(method)) return []
  const adapter = ts.findAncestor(call, ts.isArrowFunction)
  const factory = adapter?.parent
  if (!factory || !ts.isCallExpression(factory) || !ts.isIdentifier(factory.expression)
      || factory.expression.text !== 'memoryControls' || factory.arguments[0] !== adapter
      || adapter.parameters[0]?.name.getText() !== url.right.text
      || adapter.parameters[1]?.name.getText() !== method.text) return []
  const file = 'ai-admin-front/src/components/memory/memoryControls.ts'
  const text = sources.get(file)
  if (!text || !call.getSourceFile().statements.some(stmt => ts.isImportDeclaration(stmt)
      && stmt.moduleSpecifier.text === '@/components/memory/memoryControls')) return []
  const source = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
  const definition = source.statements.find(stmt => ts.isFunctionDeclaration(stmt) && stmt.name?.text === 'memoryControls')
  if (!definition?.body) return []
  const send = definition.parameters[0]?.name.getText()
  const requests = []
  function visit(node) {
    if (ts.isCallExpression(node) && ts.isIdentifier(node.expression) && node.expression.text === send) {
      const suffix = renderExpression(node.arguments[0], topLevelBindings(source), functionParameters(node))
      requests.push({ method: httpMethod(node.arguments[1]), values: new Map([[url.right.text, suffix]]) })
    }
    ts.forEachChild(node, visit)
  }
  visit(definition.body)
  return requests
}

/** Count distinct paths at one call independently; keep unresolved branches visible. */
export function collectRequestSites(file, text, sources) {
  const sourceText = file.endsWith('.vue') ? stripVueMarkup(text) : text
  const source = ts.createSourceFile(file, sourceText, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
  const clients = imports(source)
  const bindings = topLevelBindings(source)
  if (sources && clients.size) addImportedRoots(source, bindings, sources)
  const sites = []

  function visit(node) {
    if (ts.isCallExpression(node)) {
      let client
      let method
      let url = node.arguments[0]
      let forwarded = []
      if (ts.isPropertyAccessExpression(node.expression)
          && ts.isIdentifier(node.expression.expression)
          && clients.has(node.expression.expression.text)
          && (HTTP_METHODS.has(node.expression.name.text) || node.expression.name.text === 'request')) {
        client = clients.get(node.expression.expression.text)
        if (node.expression.name.text === 'request') {
          const options = node.arguments[0]
          url = requestOption(options, 'url')
          const verb = requestOption(options, 'method')
          method = httpMethod(verb)
          forwarded = memoryControlRequests(node, url, verb, sources)
        } else method = node.expression.name.text.toUpperCase()
      } else if (ts.isIdentifier(node.expression) && node.expression.text === 'fetch') {
        client = { name: 'fetch', base: '' }
        method = fetchMethod(node)
      }
      if (client) {
        const parameters = functionParameters(node)
        const line = source.getLineAndCharacterOfPosition(node.getStart(source)).line + 1
        const paths = new Set()
        const requests = forwarded.length ? forwarded : [{ method }]
        for (const request of requests) for (const branch of pathBranches(url)) {
          const rendered = renderExpression(branch, bindings, parameters, request.values)
          // Keep unknown prefixes, partial segments and arbitrary expressions unresolved.
          const knownRoot = rendered.value.startsWith('/api/') || (client.base && rendered.value.startsWith('/'))
          if (rendered.unresolved && knownRoot) {
            rendered.value = rendered.value
              .replace(/\/\{\?\w+(?:\??\.\w+)*\??\.id\}(?=\/|$)/g, '/{id}')
              .replace(/\/\{\?encoded:(id|version|projectCode)\}(?=\/|$)/g, '/{$1}')
            rendered.unresolved = rendered.value.includes('{?')
          }
          const key = request.method + ' ' + rendered.value
          if (paths.has(key)) continue
          paths.add(key)
          sites.push({
            file, line, function: functionName(node), surface: surface(file, node), client: client.name,
            method: request.method, path: client.base + rendered.value,
            pathResolved: !rendered.unresolved, methodResolved: request.method !== 'UNKNOWN',
          })
        }
      }
    }
    ts.forEachChild(node, visit)
  }
  visit(source)
  return sites
}

/** Browser-local state is a separate collaboration surface from server APIs. */
export function collectStorageSites(file, text) {
  const sourceText = file.endsWith('.vue') ? stripVueMarkup(text) : text
  const source = ts.createSourceFile(file, sourceText, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
  const bindings = topLevelBindings(source)
  const sites = []
  function visit(node) {
    if (ts.isCallExpression(node) && ts.isPropertyAccessExpression(node.expression)) {
      const method = node.expression.name.text
      const target = node.expression.expression
      const storage = ts.isIdentifier(target) ? target.text
        : ts.isPropertyAccessExpression(target) ? target.name.text : ''
      if (['localStorage', 'sessionStorage'].includes(storage)
          && ['getItem', 'setItem', 'removeItem', 'clear'].includes(method)) {
        const key = method === 'clear' ? { value: null, unresolved: false }
          : renderExpression(node.arguments[0], bindings, functionParameters(node))
        sites.push({ file, line: source.getLineAndCharacterOfPosition(node.getStart(source)).line + 1,
          function: functionName(node), surface: surface(file), storage, method,
          key: key.value, keyResolved: !key.unresolved })
      }
    }
    ts.forEachChild(node, visit)
  }
  visit(source)
  return sites
}

/** Vue event bindings are leads for a task inventory, not proof of user-facing functionality. */
export function collectVueEventSites(file, text) {
  if (!file.endsWith('.vue')) return []
  const { descriptor } = parseSfc(text, { filename: file })
  if (!descriptor.template) return []
  const template = descriptor.template
  const ast = parseTemplate(template.content)
  const sites = []
  function visit(node) {
    if (node.type === NodeTypes.ELEMENT) {
      for (const property of node.props) {
        if (property.type !== NodeTypes.DIRECTIVE || property.name !== 'on') continue
        sites.push({ file, line: template.loc.start.line + property.loc.start.line - 1,
          surface: surface(file), element: node.tag,
          event: property.arg?.isStatic ? property.arg.content : '[dynamic]',
          expression: property.exp?.content ?? null })
      }
    }
    if (node.children) node.children.forEach(visit)
  }
  visit(ast)
  return sites
}

function walk(root, relative) {
  const folder = path.join(root, relative)
  if (!fs.existsSync(folder)) return []
  return fs.readdirSync(folder, { withFileTypes: true }).flatMap((entry) => {
    const child = path.posix.join(relative, entry.name)
    if (entry.isDirectory()) return walk(root, child)
    if (!entry.isFile() || !/\.(?:ts|vue)$/.test(entry.name)
        || /(?:\.test|\.spec|\.d)\.ts$/.test(entry.name)) return []
    return [child]
  })
}

export function buildInventory(root) {
  const files = walk(root, 'ai-admin-front/src')
  const sources = files.map((file) => ({ file, text: fs.readFileSync(path.join(root, file), 'utf8') }))
  const localFiles = new Map(sources.map(({ file, text }) => [file, text]))
  const sites = sources.flatMap(({ file, text }) => collectRequestSites(file, text, localFiles))
  const storageSites = sources.flatMap(({ file, text }) => collectStorageSites(file, text))
  const vueEventSites = sources.flatMap(({ file, text }) => collectVueEventSites(file, text))
  const counts = (key) => Object.fromEntries(
    [...sites.reduce((map, site) => map.set(site[key], (map.get(site[key]) ?? 0) + 1), new Map()).entries()]
      .sort(([a], [b]) => String(a).localeCompare(String(b))),
  )
  return {
    scope: 'Static frontend request, browser storage and Vue event sites; not a complete task list or proof of runtime/AI access.',
    filesScanned: files.length,
    requestSites: sites.length,
    unresolvedPaths: sites.filter((site) => !site.pathResolved).length,
    unresolvedMethods: sites.filter((site) => !site.methodResolved).length,
    browserStorageSites: storageSites.length,
    vueEventSites: vueEventSites.length,
    bySurface: counts('surface'),
    byMethod: counts('method'),
    sites,
    storageSites,
    events: vueEventSites,
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  const inventory = buildInventory(process.cwd())
  if (process.argv.includes('--json')) {
    console.log(JSON.stringify(inventory, null, 2))
  } else {
    const { sites, storageSites, events, ...summary } = inventory
    console.log(JSON.stringify(summary, null, 2))
    console.log('Use --json to inspect each request site and unresolved expression.')
  }
}
