import fs from 'node:fs'
import path from 'node:path'
import { sourcePaths } from './source-paths.mjs'

const root = process.cwd()
const scanRoots = [
  'ai-admin-front/src',
  'ai-admin-front/scripts'
]
let failures = 0

const forbiddenRoutes = [
  {
    pattern: /(?<!@)\/api\/agent(?:\/|$|\?|#|['"`])/,
    target: '/api/runtime/**, /api/workflows/**',
  },
  {
    pattern: /(?<!@)\/api\/agent\/studio(?:\/|$|\?|#|['"`])/,
    target: '/api/workflows/studio'
  },
  {
    pattern: /(?<!@)\/api\/agent\/execute(?:\/|$|\?|#|['"`])/,
    target: '/api/runtime/agents/execute'
  },
  {
    pattern: /(?<!@)\/api\/agent\/evals(?:\/|$|\?|#|['"`])/,
    target: '/api/runtime/evals'
  },
  {
    pattern: /(?<!@)\/api\/agent\/interactions(?:\/|$|\?|#|['"`])/,
    target: '/api/runtime/interactions'
  },
  {
    pattern: /(?<!@)\/api\/agent\/workflow-credentials(?:\/|$|\?|#|['"`])/,
    target: '/api/workflows/credentials'
  },
  {
    pattern: /(?<!@)\/api\/(?:skill|capability)-mining(?:\/|$|\?|#|['"`])/,
    target: 'retired route; use the documented /api/flow-evolution/** operations'
  },
  {
    pattern: /(?<!@)\/api\/platform\/embed\/pages\/catalog(?:\/|$|\?|#|['"`])/,
    target: '/api/platform/embed/pages'
  },
  {
    pattern: /(?<![A-Za-z0-9_-])\/ai\/biz-index(?:\/|$|\?|#|['"`])/,
    target: '/api/knowledge/biz-index/** for the platform console or signed /api/knowledge-ingress/** for business systems'
  },
  {
    pattern: /(?<![A-Za-z0-9_-])\/ai\/(?:knowledge|file|retrieval)(?:\/|$|\?|#|['"`])/,
    target: '/api/knowledge/** through reachai-control-service'
  }
]

function report(file, lineNumber, text, target) {
  failures += 1
  console.error(`${file}:${lineNumber}: replace frontend route with ${target}`)
  console.error(`  ${text.trim()}`)
}

for (const scanRoot of scanRoots) {
  for (const file of sourcePaths(root, scanRoot, name => /\.(ts|vue|mjs)$/.test(name))) {
    const text = fs.readFileSync(path.join(root, file), 'utf8')
    const lines = text.split(/\r?\n/)
    for (const [index, line] of lines.entries()) {
      for (const { pattern, target } of forbiddenRoutes) {
        pattern.lastIndex = 0
        if (pattern.test(line)) {
          report(file, index + 1, line, target)
        }
      }
    }
  }
}

if (failures > 0) {
  console.error(`frontend public API route check failed: ${failures} issue(s)`)
  process.exit(1)
}

console.log('frontend public API route check passed')
