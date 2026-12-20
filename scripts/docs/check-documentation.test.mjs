import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import test from 'node:test'

const script = path.join(path.dirname(fileURLToPath(import.meta.url)), 'check-documentation.mjs')
function write(root, name, text) {
  const target = path.join(root, name)
  fs.mkdirSync(path.dirname(target), { recursive: true })
  fs.writeFileSync(target, text, 'utf8')
}
function runFixture(change = () => {}) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-documentation-'))
  try {
    write(root, 'scripts/docs/check-documentation.mjs', fs.readFileSync(script, 'utf8'))
    write(root, 'pom.xml', '<project><modules></modules></project>')
    write(root, 'README.md', '# ReachAI\n[English](README.en.md)\n')
    write(root, 'README.en.md', '# ReachAI\n[中文](README.md)\n')
    write(root, 'docs/README.md', '# 文档\n\n[当前契约](current.md)\n')
    write(root, 'docs/current.md', '# 当前契约\n')
    change(root)
    const result = spawnSync(process.execPath, ['scripts/docs/check-documentation.mjs'], { cwd: root, encoding: 'utf8' })
    if (result.error) throw result.error
    return { status: result.status, output: result.stdout + result.stderr }
  } finally {
    const target = path.resolve(root)
    const relative = path.relative(path.resolve(os.tmpdir()), target)
    assert.ok(relative && relative !== '..' && !relative.startsWith(`..${path.sep}`) && !path.isAbsolute(relative))
    assert.ok(path.basename(target).startsWith('reachai-documentation-'))
    fs.rmSync(target, { recursive: true, force: true })
  }
}
test('单一入口可以读取当前核心文档', () => {
  const result = runFixture()
  assert.equal(result.status, 0, result.output)
})
test('英文 README 的本地失效链接会被拒绝', () => {
  const result = runFixture(root => write(root, 'README.en.md', '# ReachAI\n[Example](missing.md)\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /README\.en\.md.*本地链接不存在/)
})
test('跨层阅读链接无需每个目录重复索引', () => {
  const result = runFixture(root => {
    write(root, 'docs/current.md', '# 当前契约\n\n[详细接口](contracts/api.md)\n')
    write(root, 'docs/contracts/api.md', '# API\n')
  })
  assert.equal(result.status, 0, result.output)
})
test('当前契约拒绝退役源码符号', () => {
  const result = runFixture(root => write(root, 'docs/current.md', '# 当前\n\n`WorkflowReleaseValidationService`\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /稳定文档仍引用已重命名或不存在的源码符号/)
})
test('删除文档后的残留引用被拒绝', () => {
  const result = runFixture(root => write(root, 'docs/current.md', '# 当前\n\n[不存在](removed.md)\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /本地链接不存在: removed.md/)
})
test('文件名或其他目录同名链接不构成阅读入口', () => {
  const result = runFixture(root => {
    write(root, 'docs/README.md', '# 文档\n\ncurrent.md\n\n[其他](other/current.md)\n')
    write(root, 'docs/other/current.md', '# 其他\n')
  })
  assert.equal(result.status, 1)
  assert.match(result.output, /未从文档入口可达: docs\/current.md/)
})
test('核心文档不再引用本机历史执行日志', () => {
  const result = runFixture(root => write(root, 'docs/current.md', '# 当前\n\n[旧日志](../output/tasks/old/log.txt)\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /核心文档不得链接本机历史执行产物/)
})
test('当前契约拒绝退役或无前缀表名', () => {
  const result = runFixture(root => write(root, 'docs/current.md', '# 当前\n\n`tool_definition`\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /稳定入口仍引用退役\/无前缀表名/)
})
test('贡献指南和分发 Skill 的本地引用继续检查', () => {
  const result = runFixture(root => {
    write(root, 'CONTRIBUTING.md', '# 贡献\n\n[缺失](missing.md)\n')
    write(root, 'services/reachai-control-service/src/main/resources/ai-assist/skills/example/SKILL.md', '# Skill\n\n[缺失](missing.md)\n')
  })
  assert.equal(result.status, 1)
  assert.match(result.output, /CONTRIBUTING.md.*本地链接不存在/)
  assert.match(result.output, /SKILL.md.*本地链接不存在/)
})
test('维护文档不得绑定个人机器路径', () => {
  const result = runFixture(root => write(root, 'CONTRIBUTING.md', '# 贡献\n\nC:\\Users\\example\\maven\\bin\\mvn.cmd\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /维护文档不得包含个人机器用户目录/)
})
test('新增服务在架构说明中登记，根规则无需复制模块清单', () => {
  function serviceFixture(root, description) {
    write(root, 'pom.xml', '<project><modules><module>sample-service</module></modules></project>')
    write(root, 'sample-service/README.md', '# 示例服务\n')
    write(root, 'docs/README.md', '# 文档\n[架构](architecture.md) [契约](current.md)\n')
    write(root, 'docs/architecture.md', '# 架构\n' + description + '\n')
    write(root, 'AGENTS.md', '参见[架构](docs/architecture.md)\n')
  }
  const missing = runFixture(root => serviceFixture(root, 'legacy-sample-service 与 sample-service-v2'))
  assert.equal(missing.status, 1)
  assert.match(missing.output, /架构说明缺少 Maven 服务模块 sample-service/)
  const covered = runFixture(root => serviceFixture(root, 'sample-service 处理示例。'))
  assert.equal(covered.status, 0, covered.output)
})
test('检查沙箱说明与示例 Skill，允许开源库没有官网', () => {
  const result = runFixture(root => {
    write(root, 'workers/sandbox-worker/README.md', '# Sandbox\n[失效](missing.md)\n')
    write(root, 'examples/skills/sample/SKILL.md', '# 示例\n[失效](missing.md)\n')
  })
  assert.equal(result.status, 1)
  assert.match(result.output, /sandbox-worker\/README.md.*本地链接不存在/)
  assert.match(result.output, /examples\/skills\/sample\/SKILL.md.*本地链接不存在/)
})

test('检查手册中同一条命令列出的每个脚本路径', () => {
  const result = runFixture(root => write(root, 'docs/current.md',
    '# 当前契约\n\nnode --test scripts/docs/check-documentation.mjs scripts/removed.test.mjs\n'))
  assert.equal(result.status, 1)
  assert.match(result.output, /脚本不存在 scripts\/removed\.test\.mjs/)
  assert.doesNotMatch(result.output, /脚本不存在 scripts\/docs\/check-documentation\.mjs/)
})
