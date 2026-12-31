import fs from 'node:fs'
import path from 'node:path'

const root = process.cwd()
const docPath = 'docs/contracts/internal-apis.md'
const internalPathPattern = /(?:\/ai)?\/internal\/(?:runtime|capability|control|knowledge|model|document)(?:\/[^"`'\s),}]*)?/g
const internalPrefixPattern = /^\/internal\/(?:runtime|capability|control|knowledge|model|document)(?:\/|$)/
const mappingAnnotationPattern = /@(Get|Post|Put|Patch|Delete|Request)Mapping\b(?:\s*\(((?:[^)"]|"(?:\\.|[^"\\])*")*)\))?/g
const requestMappingPattern = /@RequestMapping\b(?:\s*\(((?:[^)"]|"(?:\\.|[^"\\])*")*)\))?/g

let failures = 0

const serviceRoots = [
  'services/reachai-control-service/src/main/java',
  'services/reachai-runtime-service/src/main/java',
  'services/reachai-capability-service/src/main/java',
  'services/reachai-knowledge-service/src/main/java',
  'services/reachai-model-service/src/main/java',
  'services/reachai-document-service/src/main/java'
]

const frontendRoots = [
  'ai-admin-front/src',
  'ai-admin-front/.env.development',
  'ai-admin-front/env.d.ts',
  'ai-admin-front/README.md'
]

function exists(rel) {
  return fs.existsSync(path.join(root, rel))
}

function read(rel) {
  return fs.readFileSync(path.join(root, rel), 'utf8')
}

function walkFiles(rel, predicate = () => true) {
  const base = path.join(root, rel)
  if (!fs.existsSync(base)) {
    return []
  }
  if (fs.statSync(base).isFile()) {
    return predicate(base) ? [base] : []
  }
  const files = []
  const stack = [base]
  while (stack.length > 0) {
    const current = stack.pop()
    for (const entry of fs.readdirSync(current, { withFileTypes: true })) {
      const target = path.join(current, entry.name)
      if (entry.isDirectory()) {
        stack.push(target)
      } else if (predicate(target)) {
        files.push(target)
      }
    }
  }
  return files
}

function relPath(abs) {
  return path.relative(root, abs).replace(/\\/g, '/')
}

function stripJavaComments(source) {
  let result = ''
  for (let i = 0; i < source.length; ) {
    const ch = source[i]
    if (ch === '"' || ch === "'") {
      const quote = ch
      result += ch
      i += 1
      while (i < source.length) {
        const c = source[i]
        result += c
        i += 1
        if (c === '\\' && i < source.length) {
          result += source[i]
          i += 1
        } else if (c === quote) {
          break
        }
      }
    } else if (source.startsWith('/*', i)) {
      const end = source.indexOf('*/', i + 2)
      result += ' '
      i = end >= 0 ? end + 2 : source.length
    } else if (source.startsWith('//', i)) {
      const end = source.indexOf('\n', i + 2)
      i = end >= 0 ? end : source.length
    } else {
      result += ch
      i += 1
    }
  }
  return result
}

function ownerForInternalPath(internalPath) {
  if (internalPath === '/internal/document' || internalPath.startsWith('/internal/document/')) {
    return 'reachai-document-service'
  }
  if (internalPath === '/internal/runtime' || internalPath.startsWith('/internal/runtime/')) {
    return 'reachai-runtime-service'
  }
  if (internalPath === '/internal/capability' || internalPath.startsWith('/internal/capability/')) {
    return 'reachai-capability-service'
  }
  if (internalPath === '/internal/control' || internalPath.startsWith('/internal/control/')) {
    return 'reachai-control-service'
  }
  if (internalPath === '/internal/knowledge' || internalPath.startsWith('/internal/knowledge/')) {
    return 'reachai-knowledge-service'
  }
  if (internalPath === '/internal/model' || internalPath.startsWith('/internal/model/')) {
    return 'reachai-model-service'
  }
  return 'unknown-service'
}

function httpMethod(annotationName, args = '') {
  if (annotationName !== 'Request') {
    return annotationName.toUpperCase()
  }
  const requestMethodMatch = args.match(/RequestMethod\.(GET|POST|PUT|PATCH|DELETE)/)
  return requestMethodMatch ? requestMethodMatch[1] : 'REQUEST'
}

function normalizePath(value) {
  return value.replace(/\s+/g, '')
}

export function joinPaths(base, child) {
  const cleanBase = normalizePath(base || '')
  const cleanChild = normalizePath(child || '')
  if (!cleanBase) {
    return cleanChild
  }
  if (!cleanChild || cleanChild === '/') {
    return cleanBase
  }
  return `${cleanBase.replace(/\/+$/, '')}/${cleanChild.replace(/^\/+/, '')}`
}

function evalStringExpr(expr, consts) {
  const parts = expr.split('+')
  let acc = ''
  for (const rawPart of parts) {
    const token = rawPart.trim()
    if (!token) {
      return null
    }
    const literalMatch = token.match(/^"((?:\\.|[^"\\])*)"$/)
    if (literalMatch) {
      acc += literalMatch[1].replace(/\\"/g, '"')
    } else if (/^[A-Za-z_][\w.]*$/.test(token) && consts.has(token)) {
      acc += consts.get(token)
    } else {
      return null
    }
  }
  return acc
}

function extractPathsFromAnnotationArgs(args, consts) {
  if (!args || !args.trim()) {
    return ['']
  }
  const cleaned = args
    .replace(/\b(?:consumes|produces|params|headers|name)\s*=\s*(?:\{[^}]*\}|"(?:\\.|[^"\\])*"|[A-Za-z0-9_.]+)/g, '')
    .replace(/\bmethod\s*=\s*(?:\{[^}]*\}|[A-Za-z0-9_.]+)/g, '')
    .replace(/\b(?:value|path)\s*=\s*/g, '')
    .trim()

  let body = cleaned.replace(/^,+|,+$/g, '').trim()
  if (body.startsWith('{') && body.endsWith('}')) {
    body = body.slice(1, -1).trim()
  }
  if (!body) {
    return ['']
  }

  const items = body.split(',').map((item) => item.trim()).filter(Boolean)
  const paths = []
  for (const item of items) {
    const evaluated = evalStringExpr(item, consts)
    if (evaluated !== null) {
      paths.push(evaluated)
    }
  }
  return paths.length > 0 ? paths : ['']
}

function collectJavaSourceFiles() {
  const globalConsts = new Map()
  const parsedFiles = []

  // Service controllers may reference request paths declared by a shared Java contract.
  for (const sourceRoot of [...serviceRoots, 'shared/ai-common/src/main/java']) {
    for (const abs of walkFiles(sourceRoot, (target) => target.endsWith('.java'))) {
      const rel = relPath(abs)
      const cleanText = stripJavaComments(fs.readFileSync(abs, 'utf8'))
      const clsMatch = cleanText.match(/\b(?:class|interface)\s+(\w+)/)
      const clsName = clsMatch ? clsMatch[1] : path.basename(abs, '.java')
      const localConsts = new Map()
      for (const match of cleanText.matchAll(/\bstatic\s+final\s+String\s+(\w+)\s*=\s*"((?:\\.|[^"\\])*)"/g)) {
        const val = match[2].replace(/\\"/g, '"')
        localConsts.set(match[1], val)
        globalConsts.set(`${clsName}.${match[1]}`, val)
      }
      parsedFiles.push({ rel, cleanText, clsName, localConsts })
    }
  }

  return { globalConsts, parsedFiles }
}

function buildFileConsts(fileEntry, globalConsts) {
  const consts = new Map(globalConsts)
  for (const [k, v] of fileEntry.localConsts.entries()) {
    consts.set(k, v)
  }
  for (const match of fileEntry.cleanText.matchAll(/\bimport\s+static\s+[\w.]+\.(\w+)\.(\w+|\*)\s*;/g)) {
    const targetClass = match[1]
    const member = match[2]
    if (member === '*') {
      for (const [gk, gv] of globalConsts.entries()) {
        if (gk.startsWith(`${targetClass}.`)) {
          consts.set(gk.slice(targetClass.length + 1), gv)
        }
      }
    } else {
      const key = `${targetClass}.${member}`
      if (globalConsts.has(key)) {
        consts.set(member, globalConsts.get(key))
      }
    }
  }
  return consts
}

function discoverInternalContracts() {
  const contracts = new Map()
  const { globalConsts, parsedFiles } = collectJavaSourceFiles()

  for (const fileEntry of parsedFiles) {
    const { rel, cleanText } = fileEntry
    const classIndex = cleanText.search(/\b(?:class|interface)\s+\w+/)
    if (classIndex < 0) {
      continue
    }
    const prefix = cleanText.slice(0, classIndex)
    if (!/@(?:Rest)?Controller\b/.test(prefix)) {
      continue
    }

    const consts = buildFileConsts(fileEntry, globalConsts)
    let bases = ['']
    requestMappingPattern.lastIndex = 0
    for (const mapping of prefix.matchAll(requestMappingPattern)) {
      const extracted = extractPathsFromAnnotationArgs(mapping[1] || '', consts)
      if (extracted.length > 0) {
        bases = extracted
      }
    }

    const methodText = cleanText.slice(classIndex)
    mappingAnnotationPattern.lastIndex = 0
    for (const mapping of methodText.matchAll(mappingAnnotationPattern)) {
      const method = httpMethod(mapping[1], mapping[2] || '')
      const subPaths = extractPathsFromAnnotationArgs(mapping[2] || '', consts)
      for (const base of bases) {
        for (const rawPath of subPaths) {
          const fullPath = joinPaths(base, rawPath)
          if (!internalPrefixPattern.test(fullPath)) {
            continue
          }
          const contract = `${method} ${fullPath}`
          if (!contracts.has(contract)) {
            contracts.set(contract, {
              contract,
              method,
              path: fullPath,
              owner: ownerForInternalPath(fullPath),
              files: new Set()
            })
          }
          contracts.get(contract).files.add(rel)
        }
      }
    }
  }

  return Array.from(contracts.values()).sort((left, right) => left.contract.localeCompare(right.contract))
}

function expandCommaBraces(pattern) {
  const match = pattern.match(/\{([^{}]*,[^{}]*)\}/)
  if (!match) {
    return [pattern]
  }
  const choices = match[1].split(',').map((item) => item.trim()).filter(Boolean)
  const expanded = []
  for (const choice of choices) {
    const next = pattern.slice(0, match.index) + choice + pattern.slice(match.index + match[0].length)
    expanded.push(...expandCommaBraces(next))
  }
  return expanded
}

function parseDocumentedContracts(docText) {
  const patterns = []
  const groups = []

  for (const rawLine of docText.split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line.startsWith('|')) {
      continue
    }
    const cells = line.split('|').map((cell) => cell.trim())
    if (cells.length < 3) {
      continue
    }
    const contractCell = cells[1]
    const snippets = Array.from(contractCell.matchAll(/`([^`]+)`/g), (match) => match[1].trim())
    let lastMethods = null
    let lastServicePrefix = null

    for (const snippet of snippets) {
      const methodPathMatch = snippet.match(/^((?:GET|POST|PUT|PATCH|DELETE|REQUEST)(?:\/(?:GET|POST|PUT|PATCH|DELETE|REQUEST))*)\s+(\/\S+)$/)
      if (methodPathMatch) {
        const methods = methodPathMatch[1].split('/')
        const rawPath = normalizePath(methodPathMatch[2])
        lastMethods = methods
        const prefixMatch = rawPath.match(/^(\/internal\/[^/]+\/[^/]+)\//)
        lastServicePrefix = prefixMatch ? prefixMatch[1] : null

        const group = {
          raw: snippet,
          isWildcard: rawPath.includes('**') || methods.length > 1,
          patterns: []
        }
        for (const method of methods) {
          for (const pathPattern of expandCommaBraces(rawPath)) {
            const entry = { method, pathPattern, raw: snippet }
            patterns.push(entry)
            group.patterns.push(entry)
          }
        }
        groups.push(group)
      } else if (snippet.startsWith('/') && lastMethods && lastServicePrefix) {
        const combinedPath = normalizePath(`${lastServicePrefix}${snippet}`)
        const group = {
          raw: snippet,
          isWildcard: combinedPath.includes('**') || lastMethods.length > 1,
          patterns: []
        }
        for (const method of lastMethods) {
          for (const pathPattern of expandCommaBraces(combinedPath)) {
            const entry = { method, pathPattern, raw: snippet }
            patterns.push(entry)
            group.patterns.push(entry)
          }
        }
        groups.push(group)
      }
    }
  }

  return { patterns, groups }
}

function matchesDocPattern(method, actualPath, docEntry) {
  if (method !== 'REQUEST' && docEntry.method !== 'REQUEST' && docEntry.method !== method) {
    return false
  }
  if (docEntry.pathPattern === actualPath) {
    return true
  }
  let rxStr = '^'
  const pattern = docEntry.pathPattern
  for (let i = 0; i < pattern.length; ) {
    if (pattern.startsWith('/**', i)) {
      rxStr += '(?:/.*)?'
      i += 3
    } else if (pattern.startsWith('**', i)) {
      rxStr += '.*'
      i += 2
    } else if (pattern[i] === '{') {
      const end = pattern.indexOf('}', i)
      if (end > i) {
        rxStr += '[^/]+'
        i = end + 1
        continue
      }
      rxStr += '\\{'
      i += 1
    } else {
      const ch = pattern[i]
      rxStr += /[.+?^$()|[\]\\*]/.test(ch) ? `\\${ch}` : ch
      i += 1
    }
  }
  rxStr += '$'
  return new RegExp(rxStr).test(actualPath)
}

function checkDocumentation(contracts) {
  if (!exists(docPath)) {
    console.error(`[missing internal API contract doc] ${docPath}`)
    failures += 1
    return
  }
  const doc = read(docPath)
  const { patterns, groups } = parseDocumentedContracts(doc)

  for (const contract of contracts) {
    const matched = patterns.some((docEntry) => matchesDocPattern(contract.method, contract.path, docEntry))
    if (matched) {
      continue
    }
    console.error(`[undocumented internal API] ${contract.contract}`)
    console.error(`  owner: ${contract.owner}`)
    for (const file of contract.files) {
      console.error(`  source: ${file}`)
    }
    failures += 1
  }

  for (const group of groups) {
    const internalEntries = group.patterns.filter((entry) => internalPrefixPattern.test(entry.pathPattern))
    if (internalEntries.length === 0) {
      continue
    }
    if (group.isWildcard) {
      const anyLive = internalEntries.some((docEntry) =>
        contracts.some((contract) => matchesDocPattern(contract.method, contract.path, docEntry))
      )
      if (!anyLive) {
        console.error(`[stale internal API contract] ${group.raw}`)
        failures += 1
      }
    } else {
      for (const docEntry of internalEntries) {
        const isLive = contracts.some((contract) => matchesDocPattern(contract.method, contract.path, docEntry))
        if (!isLive) {
          console.error(`[stale internal API contract] ${docEntry.method} ${docEntry.pathPattern}`)
          failures += 1
        }
      }
    }
  }
}

function checkFrontendDoesNotCallInternalApi() {
  const matches = []
  for (const frontendRoot of frontendRoots) {
    for (const abs of walkFiles(frontendRoot, (target) => {
      return /\.(ts|tsx|js|jsx|vue|md|env)$/.test(target) || path.basename(target).startsWith('.env')
    })) {
      const text = fs.readFileSync(abs, 'utf8')
      const found = text.match(internalPathPattern)
      internalPathPattern.lastIndex = 0
      if (found && found.length > 0) {
        matches.push(`${relPath(abs)}: ${Array.from(new Set(found)).join(', ')}`)
      }
    }
  }
  if (matches.length > 0) {
    console.error('[frontend must not call internal service API]')
    for (const match of matches) {
      console.error(`  ${match}`)
    }
    failures += matches.length
  }
}

const contracts = discoverInternalContracts()
checkDocumentation(contracts)
checkFrontendDoesNotCallInternalApi()

if (failures > 0) {
  process.exit(1)
}

console.log('internal API contract check passed')
