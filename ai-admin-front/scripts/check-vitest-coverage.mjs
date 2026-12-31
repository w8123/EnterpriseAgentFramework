import { readFileSync, readdirSync } from 'node:fs'
import { join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createVitest, parseCLI } from 'vitest/node'
import { parse } from 'yaml'

const root = fileURLToPath(new URL('../', import.meta.url))
const { scripts } = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'))
const workflow = parse(readFileSync(join(root, '../.github/workflows/ci.yml'), 'utf8'))
const step = workflow.jobs.frontend.steps.find(step => step.run?.includes('"test:$suite"'))
const loop = step?.run.replace(/\\\r?\n/g, ' ').match(/^\s*for suite in ([\w\s-]+);\s*do\s*$/m)
if (!loop) throw new Error('无法识别 CI 管理端的 Vitest 分组循环，请同步检查脚本')
const ciSuites = new Set(loop[1].trim().split(/\s+/).map(name => `test:${name}`))

// 仅发现测试文件，不加载用例。由 Vitest 处理 include、exclude 和命令行文件过滤器。
async function discover(options, filters = []) {
  const ctx = await createVitest('test', { ...options, root, watch: false, cache: false })
  try {
    const specs = await ctx.globTestSpecifications(filters)
    return specs.map(spec => relative(root, spec.moduleId).replaceAll('\\', '/'))
  } finally {
    await ctx.close()
  }
}

// 使用 Vitest 默认文件规则独立枚举 src，避免从分组反推测试总数。
const tests = await discover({ config: false, dir: join(root, 'src') })
if (!tests.length) throw new Error('未在 src 下发现 Vitest 测试')
const configs = new Set(readdirSync(root).filter(name => /^vitest\..+\.config\.ts$/.test(name)))
const grouped = new Set()
const inCI = new Set()
const problems = []

for (const [name, command] of Object.entries(scripts)) {
  if (!name.startsWith('test:') || !command.startsWith('vitest run ')) continue
  const { options, filter } = parseCLI(command)
  const files = await discover(options, filter)
  if (!files.length) problems.push(`${name} 未匹配任何测试文件`)
  if (!filter.length) configs.delete(options.config)
  for (const file of files) grouped.add(file)
  if (ciSuites.delete(name)) {
    for (const file of files) inCI.add(file)
  } else if (!filter.length) {
    problems.push(`CI 未运行完整分组 ${name}`)
  }
}

for (const config of configs) problems.push(`${config} 未关联完整的 npm 测试分组`)
for (const name of ciSuites) problems.push(`CI 中的 ${name} 没有对应的 vitest run 命令`)
for (const file of tests.sort()) {
  if (!grouped.has(file)) problems.push(`未纳入 Vitest 分组：${file}`)
  else if (!inCI.has(file)) problems.push(`CI 未覆盖：${file}`)
}

console.log(`Vitest 测试文件 ${tests.length}，已入组 ${grouped.size}，CI 覆盖 ${inCI.size}`)
if (problems.length) {
  console.error(problems.join('\n'))
  process.exitCode = 1
}
