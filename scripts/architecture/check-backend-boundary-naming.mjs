import fs from 'node:fs'
import path from 'node:path'
import { execFileSync } from 'node:child_process'

const root = process.cwd()
let failures = 0

function read(rel) {
  const target = path.join(root, rel)
  if (!fs.existsSync(target)) {
    console.error(`[missing] ${rel}`)
    failures += 1
    return ''
  }
  return fs.readFileSync(target, 'utf8')
}

function existsRel(rel) {
  return fs.existsSync(path.join(root, rel))
}

function defaultMavenModules() {
  const text = read('pom.xml')
  const match = text.match(/<modules>([\s\S]*?)<\/modules>/)
  if (!match) {
    return []
  }
  return Array.from(match[1].matchAll(/<module>([^<]+)<\/module>/g), (moduleMatch) => moduleMatch[1].trim())
}

function assertDefaultMavenModuleAbsent(moduleName) {
  const modules = defaultMavenModules()
  if (modules.some((dir) => path.posix.basename(dir) === moduleName)) {
    console.error(`[stale default maven module] ${moduleName}`)
    failures += 1
  }
}

function assertFile(rel) {
  if (!fs.existsSync(path.join(root, rel))) {
    console.error(`[missing] ${rel}`)
    failures += 1
  }
}

function assertPathAbsent(rel) {
  if (fs.existsSync(path.join(root, rel))) {
    console.error(`[stale path] ${rel}`)
    failures += 1
  }
}

function assertNoFilesUnder(rel, suffix) {
  const base = path.join(root, rel)
  if (!fs.existsSync(base)) {
    return
  }
  const matches = []
  const stack = [base]
  while (stack.length > 0) {
    const current = stack.pop()
    for (const entry of fs.readdirSync(current, { withFileTypes: true })) {
      const target = path.join(current, entry.name)
      if (entry.isDirectory()) {
        stack.push(target)
      } else if (!suffix || entry.name.endsWith(suffix)) {
        matches.push(path.relative(root, target).replace(/\\/g, '/'))
      }
    }
  }
  if (matches.length > 0) {
    console.error(`[unexpected files] ${rel}`)
    for (const match of matches) {
      console.error(`  ${match}`)
    }
    failures += matches.length
  }
}

function assertPackagePrefixUnder(rel, packagePrefix) {
  const base = path.join(root, rel)
  if (!fs.existsSync(base)) {
    console.error(`[missing] ${rel}`)
    failures += 1
    return
  }
  const mismatches = []
  const stack = [base]
  while (stack.length > 0) {
    const current = stack.pop()
    for (const entry of fs.readdirSync(current, { withFileTypes: true })) {
      const target = path.join(current, entry.name)
      if (entry.isDirectory()) {
        stack.push(target)
        continue
      }
      if (!entry.name.endsWith('.java')) {
        continue
      }
      const text = fs.readFileSync(target, 'utf8')
      const match = text.match(/^package\s+([^;]+);/m)
      const actual = match ? match[1] : '(missing package)'
      if (actual !== packagePrefix && !actual.startsWith(`${packagePrefix}.`)) {
        mismatches.push(`${path.relative(root, target).replace(/\\/g, '/')}: ${actual}`)
      }
    }
  }
  if (mismatches.length > 0) {
    console.error(`[package prefix mismatch] ${rel}: expected ${packagePrefix}`)
    for (const mismatch of mismatches) {
      console.error(`  ${mismatch}`)
    }
    failures += mismatches.length
  }
}

function assertIncludes(rel, needle) {
  const text = read(rel)
  if (!text.includes(needle)) {
    console.error(`[missing text] ${rel}: ${needle}`)
    failures += 1
  }
}

function assertMatches(rel, pattern, description) {
  const text = read(rel)
  if (!pattern.test(text)) {
    console.error(`[missing pattern] ${rel}: ${description}`)
    failures += 1
  }
}

function assertNotMatches(rel, pattern, description) {
  const text = read(rel)
  if (pattern.test(text)) {
    console.error(`[stale pattern] ${rel}: ${description}`)
    failures += 1
  }
}

function assertNotIncludes(rel, needle) {
  const text = read(rel)
  if (text.includes(needle)) {
    console.error(`[stale text] ${rel}: ${needle}`)
    failures += 1
  }
}

function addedDiffLines() {
  let output = ''
  try {
    output = execFileSync('git', ['diff', '--no-ext-diff', '--unified=0', '--', '.'], {
      cwd: root,
      encoding: 'utf8',
      maxBuffer: 64 * 1024 * 1024
    })
  } catch (error) {
    console.error(`[git diff failed] ${error.message}`)
    failures += 1
    return []
  }

  const lines = []
  let currentFile = ''
  for (const line of output.split(/\r?\n/)) {
    if (line.startsWith('+++ ')) {
      currentFile = line.startsWith('+++ b/') ? line.slice(6) : ''
      continue
    }
    if (line.startsWith('+') && !line.startsWith('+++')) {
      lines.push({ file: currentFile, text: line.slice(1) })
    }
  }

  try {
    const untracked = execFileSync('git', ['ls-files', '--others', '--exclude-standard', '--', '.'], {
      cwd: root,
      encoding: 'utf8'
    }).split(/\r?\n/).filter(Boolean)
    for (const file of untracked) {
      const abs = path.join(root, file)
      if (!fs.existsSync(abs) || fs.statSync(abs).isDirectory()) {
        continue
      }
      const text = fs.readFileSync(abs, 'utf8')
      for (const addedLine of text.split(/\r?\n/)) {
        lines.push({ file, text: addedLine })
      }
    }
  } catch (error) {
    console.error(`[git ls-files failed] ${error.message}`)
    failures += 1
  }
  return lines
}

function assertNoAddedText(pattern, description, allowedFiles = new Set()) {
  const matches = addedDiffLines().filter(({ file, text }) => {
    if (!file || allowedFiles.has(file)) {
      return false
    }
    return pattern.test(text)
  })
  if (matches.length > 0) {
    console.error(`[stale added text] ${description}`)
    for (const match of matches.slice(0, 10)) {
      console.error(`  ${match.file}: ${match.text}`)
    }
    failures += matches.length
  }
}

function assertNoStandaloneTextUnder(rel, pattern, description) {
  const base = path.join(root, rel)
  if (!fs.existsSync(base)) {
    console.error(`[missing] ${rel}`)
    failures += 1
    return
  }
  const matches = []
  const stack = [base]
  while (stack.length > 0) {
    const current = stack.pop()
    for (const entry of fs.readdirSync(current, { withFileTypes: true })) {
      const target = path.join(current, entry.name)
      if (entry.isDirectory()) {
        stack.push(target)
        continue
      }
      const text = fs.readFileSync(target, 'utf8')
      pattern.lastIndex = 0
      if (pattern.test(text)) {
        matches.push(path.relative(root, target).replace(/\\/g, '/'))
      }
    }
  }
  if (matches.length > 0) {
    console.error(`[stale text under ${rel}] ${description}`)
    for (const match of matches) {
      console.error(`  ${match}`)
    }
    failures += matches.length
  }
}

const architectureOverviewDoc = 'docs/architecture.md'
const knowledgeAssetDoc = 'docs/data.md'
const embedSupportDoc = 'docs/integration.md'
const aiMemoryDocs = [
  'docs/README.md',
  'docs/architecture.md',
  'AGENTS.md',
  'docs/development.md'
]
const readableEntryDocs = [
  'CONTRIBUTING.md',
  'docs/README.md',
  'sql/README.md'
]
const readableServiceDocs = [
  'ai-admin-front/README.md',
  'services/reachai-control-service/README.md',
  'services/reachai-runtime-service/README.md',
  'services/reachai-capability-service/README.md',
  'services/reachai-knowledge-service/README.md',
  'services/reachai-model-service/README.md',
  'services/reachai-document-service/README.md'
]
const readableAuthorityDocs = [
  architectureOverviewDoc,
  knowledgeAssetDoc,
  embedSupportDoc
]
const mojibakeSignatures = [
  '鈥',
  '鍩',
  '涓',
  '鐭',
  '閺',
  '閸',
  '鐎',
  '娑',
  '鏈枃',
  '褰撳墠',
  '鍚庣',
  '鐗╃悊',
  '绂佺敤',
  '瑜版挸',
  '銆乣',
  '圥',
  '圧',
  '圕',
  '圞',
  '圡'
]

for (const rel of aiMemoryDocs) {
  assertFile(rel)
  assertNotIncludes(rel, '鏈洰')
  assertNotIncludes(rel, '褰撳墠')
  assertNotIncludes(rel, '鐗╃悊')
  assertNotIncludes(rel, '鍚庣')
  assertNotIncludes(rel, '绂佺敤鍝嶅簲')
}
for (const rel of readableEntryDocs) {
  assertFile(rel)
  assertNotIncludes(rel, '鐫挎睜')
  assertNotIncludes(rel, '鏈洰')
  assertNotIncludes(rel, '褰撳墠')
  assertNotIncludes(rel, '鍚庣')
  assertNotIncludes(rel, '鍚姩')
  assertNotIncludes(rel, '绂佺敤鍝嶅簲')
}

for (const rel of readableServiceDocs) {
  assertFile(rel)
  assertNotIncludes(rel, 'disabled response')
  assertNotIncludes(rel, 'disabled route')
  assertNotIncludes(rel, 'Platform Control route is no longer proxied to ai-agent-service')
  assertNotIncludes(rel, 'Capability route is no longer proxied to ai-agent-service')
  for (const signature of mojibakeSignatures) {
    assertNotIncludes(rel, signature)
  }
}
for (const rel of readableAuthorityDocs) {
  assertFile(rel)
  assertNotIncludes(rel, 'AI Skills Service')
  assertNotIncludes(rel, 'ai-skills-service')
  assertNotIncludes(rel, 'disabled response')
  assertNotIncludes(rel, 'disabled route')
  for (const signature of mojibakeSignatures) {
    assertNotIncludes(rel, signature)
  }
}

assertFile(architectureOverviewDoc)
assertNotIncludes(architectureOverviewDoc, '鍚庣')
assertNotIncludes(architectureOverviewDoc, '褰撳墠')
assertNotIncludes(architectureOverviewDoc, '绂佺敤鍝嶅簲')
assertNotIncludes(architectureOverviewDoc, '杩斿洖鏄庣‘ disabled')
assertNoFilesUnder('docs/superpowers', '.md')
for (const rel of [
  'docs/09-AI长任务代码审计提示词.md',
  'docs/10-只读代码审计报告-20260528.md',
  'docs/12-ReachAI嵌入式对话微服务接入问题与方案讨论.md',
  'docs/13-ai-spring-boot-starter与ai-skill-sdk正式退役计划.md',
  'docs/15-创建页面助手轻闭环.md'
]) {
  assertPathAbsent(rel)
}
assertFile('docs/contracts/public-routes.md')
assertFile('docs/product.md')
assertFile('docs/contracts/tables.md')
assertFile('docs/contracts/internal-apis.md')
assertFile('scripts/architecture/check-service-table-ownership.mjs')
assertFile('scripts/architecture/check-service-table-ownership.test.mjs')
assertFile('scripts/architecture/check-internal-api-contracts.mjs')
assertFile('scripts/architecture/check-internal-api-contracts.test.mjs')
assertFile('scripts/architecture/check-frontend-public-api-routes.mjs')
assertFile('scripts/architecture/check-frontend-public-api-routes.test.mjs')
assertIncludes('README.md', 'Knowledge / Retrieval')
assertIncludes('README.md', 'Capability Catalog')
assertIncludes('README.md', 'Runtime Host')
assertIncludes('README.md', 'Control / Embed Gateway')
assertIncludes('AGENTS.md', 'ReachAI Agent Rules')
assertIncludes('AGENTS.md', '](docs/architecture.md)')
assertNotIncludes('AGENTS.md', '鏈枃')
assertNotIncludes('AGENTS.md', '褰撳墠')
assertNotIncludes('AGENTS.md', '鐗╃悊')
assertNotIncludes('AGENTS.md', '绂佺敤鍝嶅簲')
assertNotIncludes('README.md', '鐫挎睜')
assertNotIncludes('README.md', '绯荤粺鎴')
assertNotIncludes('README.md', '鍚姩')
assertNotIncludes('README.md', '绂佺敤鍝嶅簲')
assertIncludes(architectureOverviewDoc, 'Knowledge / Retrieval')
assertIncludes(architectureOverviewDoc, 'Model Gateway')
assertIncludes('docs/contracts/public-routes.md', 'Control 是浏览器')
assertIncludes('docs/contracts/public-routes.md', '## 路由规则')
assertIncludes('docs/contracts/public-routes.md', '| 业务入口 | 公共路径 | Owner | 凭证 |')
assertIncludes('docs/contracts/public-routes.md', '`/api/runtime/agents/execute/**`')
assertIncludes('docs/contracts/public-routes.md', '`/api/runtime/evals/**`')
assertIncludes('docs/contracts/public-routes.md', '`/api/runtime/interactions/**`')
assertNotIncludes('docs/contracts/public-routes.md', '`/api/agent/execute/**`')
assertIncludes('docs/contracts/public-routes.md', '`/internal/runtime/**`')
assertIncludes('docs/README.md', 'contracts/public-routes.md')
assertIncludes('docs/contracts/tables.md', '`runtime_interaction_session`')
assertIncludes('docs/contracts/tables.md', '同库不允许跨服务直接访问')
assertIncludes('docs/contracts/internal-apis.md', '`GET /internal/control/page-actions/lookup`')
assertNotIncludes('docs/contracts/internal-apis.md', '`GET /internal/control/page-actions/{projectCode}/{pageKey}/{actionKey}`')
assertIncludes('docs/contracts/internal-apis.md', '浏览器只调用 Control 公开入口')
assertDefaultMavenModuleAbsent('ai-agent-service')
assertDefaultMavenModuleAbsent('ai-model-service')
assertDefaultMavenModuleAbsent('ai-skills-service')
assertNotIncludes('pom.xml', '<id>legacy-agent-service</id>')
assertFile('deploy/Dockerfile.reachai-knowledge-service')
assertFile('deploy/Dockerfile.reachai-document-service')
assertFile('deploy/k8s/reachai-document-service.yml')
assertIncludes('deploy/Dockerfile.reachai-document-service', 'EXPOSE 18609')
assertIncludes('services/reachai-document-service/src/main/resources/application.yml', 'REACHAI_DOCUMENT_PORT:')
assertIncludes('services/reachai-document-service/README.md', '# ReachAI Document Service')
for (const table of ['document_internal_auth_nonce', 'document_workspace_doc', 'document_workspace_version']) {
  assertIncludes('sql/initV2.sql', 'CREATE TABLE IF NOT EXISTS `' + table + '`')
  assertIncludes('docs/contracts/tables.md', '| `' + table + '` | `reachai-document-service` |')
}
assertFile('deploy/Dockerfile.reachai-model-service')
assertFile('deploy/Dockerfile.reachai-control-service')
assertFile('deploy/Dockerfile.reachai-runtime-service')
assertFile('deploy/Dockerfile.reachai-capability-service')
assertIncludes('deploy/Dockerfile.reachai-control-service', 'COPY services/reachai-control-service/target/reachai-control-service-${JAR_VERSION}.jar app.jar')
assertIncludes('deploy/Dockerfile.reachai-control-service', 'EXPOSE 18603')
assertIncludes('deploy/Dockerfile.reachai-runtime-service', 'COPY services/reachai-runtime-service/target/reachai-runtime-service-*.jar app.jar')
assertIncludes('deploy/Dockerfile.reachai-runtime-service', 'EXPOSE 18604')
assertIncludes('deploy/Dockerfile.reachai-capability-service', 'COPY services/reachai-capability-service/target/reachai-capability-service-${JAR_VERSION}.jar app.jar')
assertIncludes('deploy/Dockerfile.reachai-capability-service', 'EXPOSE 18605')
assertIncludes('deploy/Dockerfile.reachai-knowledge-service', 'COPY services/reachai-knowledge-service/target/reachai-knowledge-service-*.jar app.jar')
assertIncludes('deploy/Dockerfile.reachai-knowledge-service', 'EXPOSE 18602')
assertIncludes('deploy/Dockerfile.reachai-model-service', 'COPY services/reachai-model-service/target/reachai-model-service-*.jar app.jar')
assertIncludes('deploy/Dockerfile.reachai-model-service', 'EXPOSE 18601')
assertFile('deploy/k8s/reachai-control-service.yml')
assertFile('deploy/k8s/reachai-runtime-service.yml')
assertFile('deploy/k8s/reachai-capability-service.yml')
assertFile('deploy/k8s/reachai-knowledge-service.yml')
assertFile('deploy/k8s/reachai-model-service.yml')
assertNoStandaloneTextUnder('deploy', /(^|[^a-z-])ai-agent-service([^a-z-]|$)/, 'standalone ai-agent-service')
assertNoStandaloneTextUnder('deploy', /(^|[^a-z-])ai-skills-service([^a-z-]|$)/, 'standalone ai-skills-service')
assertNoStandaloneTextUnder('deploy', /(^|[^a-z-])ai-model-service([^a-z-]|$)/, 'standalone ai-model-service')
assertNoStandaloneTextUnder('deploy', /Dockerfile\.(agent|skills|model)-service/, 'old Dockerfile service names')
assertNoStandaloneTextUnder('deploy', /(^|[^0-9])18606([^0-9]|$)/, 'old ai-agent-service port 18606')
if (existsRel('ai-agent-service')) {
  console.error('[retired module still exists] ai-agent-service')
  failures += 1
}
assertFile('services/reachai-model-service/pom.xml')
assertFile('services/reachai-knowledge-service/pom.xml')
assertIncludes('pom.xml', '<artifactId>spring-boot-maven-plugin</artifactId>')
assertIncludes('pom.xml', '<goal>repackage</goal>')
assertNotIncludes('pom.xml', '閻')
assertNotIncludes('pom.xml', '閸')
assertNotIncludes('pom.xml', '閺')
assertNotIncludes('pom.xml', '鐎')
assertNotIncludes('pom.xml', '鏁')
assertNotIncludes('pom.xml', '鏂')
assertNotIncludes('pom.xml', '鍐')
assertNotIncludes('pom.xml', '鎵')
for (const rel of [
  'services/reachai-model-service/pom.xml',
  'services/reachai-knowledge-service/pom.xml',
  'services/reachai-capability-service/pom.xml',
  'services/reachai-runtime-service/pom.xml',
  'services/reachai-control-service/pom.xml',
  'services/reachai-document-service/pom.xml'
]) {
  assertIncludes(rel, '<artifactId>spring-boot-maven-plugin</artifactId>')
}
assertNotIncludes('sql/README.md', 'ai-skills-service')
assertNotMatches('sql/README.md', /(^|[^a-z-])ai-model-service([^a-z-]|$)/, 'standalone ai-model-service')
assertIncludes('sql/initV2.sql', '当前归属 reachai-knowledge-service')
assertIncludes('sql/initV2.sql', '当前归属 reachai-model-service')
assertNotIncludes('sql/initV2.sql', '对应 ai-skills-service')
assertNotIncludes('sql/initV2.sql', '对应 ai-model-service')
assertIncludes('ai-admin-front/README.md', '# ReachAI 管理端')
assertIncludes('ai-admin-front/README.md', 'Vite 默认端口 5200')
assertIncludes('ai-admin-front/README.md', '所有管理请求经 Control')
assertIncludes('services/reachai-control-service/README.md', '# ReachAI Control Service')
assertIncludes('services/reachai-runtime-service/README.md', '# ReachAI Runtime Service')
assertIncludes('services/reachai-capability-service/README.md', '# ReachAI Capability Service')
assertIncludes('services/reachai-knowledge-service/README.md', '# ReachAI Knowledge Service')
assertIncludes('services/reachai-model-service/README.md', '# ReachAI Model Service')
assertIncludes('services/reachai-knowledge-service/README.md', '`reachai-knowledge-service`')
assertIncludes('docs/architecture.md', 'Knowledge 的 context path 为 `/ai`')
assertNotIncludes('services/reachai-knowledge-service/README.md', 'artifactId 暂时保留')
assertNotIncludes('services/reachai-knowledge-service/README.md', 'artifactId 鏆')
assertNotIncludes('docs/architecture.md', '历史 artifactId')
assertNotIncludes('docs/architecture.md', '鍘嗗彶 artifactId')
assertPathAbsent('docs/architecture/backend-boundaries-and-naming.md')
assertPathAbsent('docs/architecture/physical-services-and-startup.md')
assertPathAbsent('docs/architecture/legacy-retirement.md')
assertIncludes(
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/aiassist/ControlAiAssistSkillController.java',
  '@RequestMapping("/api/ai-assist")')
assertIncludes(
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/aicoding/application/AiCodingHandoffApplicationService.java',
  'package com.enterprise.ai.control.aicoding.application;')
assertIncludes('services/reachai-model-service/pom.xml', '<name>ReachAI Model Gateway Service</name>')
assertNotIncludes('services/reachai-model-service/pom.xml', '<name>AI Model Service</name>')
assertIncludes('services/reachai-knowledge-service/pom.xml', '<name>ReachAI Knowledge Retrieval Service</name>')
assertNotIncludes('services/reachai-knowledge-service/pom.xml', '<name>AI Skills Service</name>')
assertNotIncludes('services/reachai-knowledge-service/README.md', '# AI Skills Service')
assertIncludes('services/reachai-knowledge-service/README.md', '# ReachAI Knowledge Service')
assertIncludes('ai-admin-front/src/api/request.ts', 'Platform Control public API/BFF')
assertIncludes('ai-admin-front/src/api/request.ts', '请求失败')
assertNotIncludes('ai-admin-front/src/api/request.ts', '鈥')
assertNotIncludes('ai-admin-front/src/api/request.ts', '锛')
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '智能体运营中心')
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '服务健康')
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '部分数据暂不可用')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '姝ｅ父')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '寮傚父')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '姒傝')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '鏈嶅姟鎷撴墤')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '鏌ョ湅')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '妯″瀷')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '绯荤粺')
assertNotIncludes('services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/scan/openapi/OpenApiHttpApiInventoryExtractor.java', 'ai-agent-service')
assertIncludes('services/reachai-knowledge-service/src/main/java/com/enterprise/ai/client/ModelServiceClient.java', 'ReachAI Model Gateway deployment unit')
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', "['runtime', 'Runtime']")
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', "['capability', 'Capability']")
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', "['knowledge', 'Knowledge']")
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', "['model', 'Model']")
assertIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '/api/internal-services/health')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', 'checkHttpService')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '/model/providers')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', '/ai/actuator/health')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', 'http://localhost:18604')
assertNotIncludes('ai-admin-front/src/views/dashboard/Dashboard.vue', 'http://localhost:18605')
assertIncludes('services/reachai-knowledge-service/src/main/resources/application.yml', 'port: 18602')
assertIncludes('services/reachai-model-service/src/main/resources/application.yml', 'port: 18601')
assertIncludes('services/reachai-control-service/pom.xml', '<name>ReachAI Control Service</name>')
assertIncludes('services/reachai-runtime-service/pom.xml', '<name>ReachAI Runtime Service</name>')
assertIncludes('services/reachai-capability-service/pom.xml', '<name>ReachAI Capability Service</name>')
assertNotIncludes('services/reachai-control-service/pom.xml', '<name>AI Agent Service</name>')
assertNotIncludes('services/reachai-runtime-service/pom.xml', '<name>AI Agent Service</name>')
assertNotIncludes('services/reachai-capability-service/pom.xml', '<name>AI Agent Service</name>')
assertIncludes('services/reachai-control-service/src/main/resources/application.yml', 'port: ${SERVER_PORT:18603}')
assertIncludes('services/reachai-runtime-service/src/main/resources/application.yml', 'port: ${SERVER_PORT:18604}')
assertIncludes('services/reachai-capability-service/src/main/resources/application.yml', 'port: ${SERVER_PORT:18605}')

const ideaRunConfigurations = [
  ['.run/01-reachai-model-service.run.xml', '01 ReachAI Model Service', 'reachai-model-service', 'com.enterprise.ai.model.ReachAiModelServiceApplication'],
  ['.run/02-reachai-knowledge-service.run.xml', '02 ReachAI Knowledge Service', 'reachai-knowledge-service', 'com.enterprise.ai.ReachAiKnowledgeServiceApplication'],
  ['.run/03-reachai-capability-service.run.xml', '03 ReachAI Capability Service', 'reachai-capability-service', 'com.enterprise.ai.capability.ReachAiCapabilityServiceApplication'],
  ['.run/04-reachai-runtime-service.run.xml', '04 ReachAI Runtime Service', 'reachai-runtime-service', 'com.enterprise.ai.runtime.ReachAiRuntimeServiceApplication'],
  ['.run/05-reachai-control-service.run.xml', '05 ReachAI Control Service', 'reachai-control-service', 'com.enterprise.ai.control.ReachAiControlServiceApplication']
]
for (const [rel, displayName, moduleName, mainClass] of ideaRunConfigurations) {
  assertFile(rel)
  assertIncludes(rel, '<component name="ProjectRunConfigurationManager">')
  assertIncludes(rel, `name="${displayName}"`)
  assertIncludes(rel, 'type="SpringBootApplicationConfigurationType"')
  assertIncludes(rel, `module name="${moduleName}"`)
  assertIncludes(rel, `value="${mainClass}"`)
  assertNotMatches(rel, /(^|[^a-z-])ai-agent-service([^a-z-]|$)/, 'standalone ai-agent-service')
  assertNotMatches(rel, /(^|[^a-z-])ai-skills-service([^a-z-]|$)/, 'standalone ai-skills-service')
  assertNotMatches(rel, /(^|[^a-z-])ai-model-service([^a-z-]|$)/, 'standalone ai-model-service')
}
assertFile('.run/00-reachai-five-services.run.xml')
assertIncludes('.run/00-reachai-five-services.run.xml', '<component name="ProjectRunConfigurationManager">')
assertIncludes('.run/00-reachai-five-services.run.xml', 'name="00 ReachAI Five Services"')
assertIncludes('.run/00-reachai-five-services.run.xml', 'type="CompoundRunConfigurationType"')
for (const [, displayName] of ideaRunConfigurations) {
  assertIncludes('.run/00-reachai-five-services.run.xml', `name="${displayName}"`)
  assertIncludes('.run/00-reachai-five-services.run.xml', 'type="SpringBootApplicationConfigurationType"')
}
assertNotMatches('.run/00-reachai-five-services.run.xml', /(^|[^a-z-])ai-agent-service([^a-z-]|$)/, 'standalone ai-agent-service')
assertNotMatches('.run/00-reachai-five-services.run.xml', /(^|[^a-z-])ai-skills-service([^a-z-]|$)/, 'standalone ai-skills-service')
assertNotMatches('.run/00-reachai-five-services.run.xml', /(^|[^a-z-])ai-model-service([^a-z-]|$)/, 'standalone ai-model-service')
// Knowledge (/api/knowledge/**) and model (/model/**) console routes are guarded by Control (platform session + permission), never exposed directly.
assertMatches('ai-admin-front/vite.config.ts', /['"]\/api['"]:\s*\{[\s\S]*?target:\s*(?:process\.env\.VITE_CONTROL_API_TARGET\s*\|\|\s*)?['"]http:\/\/localhost:18603['"]/, '/api proxy -> 18603')
assertMatches('ai-admin-front/vite.config.ts', /\^\/model\/\(templates\|instances\|chat\|catalog\)[\s\S]*?target:\s*(?:process\.env\.VITE_CONTROL_API_TARGET\s*\|\|\s*)?['"]http:\/\/localhost:18603['"]/, '/model proxy -> Control 18603')
assertPackagePrefixUnder('services/reachai-control-service/src/main/java/com/enterprise/ai/control', 'com.enterprise.ai.control')
assertPackagePrefixUnder('services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime', 'com.enterprise.ai.runtime')
assertPackagePrefixUnder('services/reachai-capability-service/src/main/java/com/enterprise/ai/capability', 'com.enterprise.ai.capability')

const keyApiPaths = [
  ['services/reachai-model-service/src/main/java/com/enterprise/ai/model/controller/ModelController.java', '@RequestMapping("/model")'],
  ['services/reachai-model-service/src/main/java/com/enterprise/ai/model/template/ModelTemplateController.java', '@RequestMapping("/model/templates")'],
  ['services/reachai-model-service/src/main/java/com/enterprise/ai/model/instance/ModelInstanceController.java', '@RequestMapping("/model/instances")'],
  ['services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/KnowledgeConsoleCatalogController.java', '@RequestMapping(KnowledgeInternalAuthFilter.CATALOG_PREFIX)'],
  ['services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/KnowledgeConsoleMutationController.java', '@RequestMapping(KnowledgeInternalAuthFilter.CONSOLE_PREFIX)'],
  ['services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/KnowledgeSettingsInternalController.java', '@RequestMapping(value = KnowledgeInternalAuthFilter.CATALOG_PREFIX + "/settings"'],
  ['services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/DocumentImportJobController.java', '@RequestMapping(KnowledgeInternalAuthFilter.DOCUMENT_IMPORT_PREFIX)'],
  ['services/reachai-knowledge-service/src/main/java/com/enterprise/ai/bizindex/controller/BizIndexController.java', '@RequestMapping("/internal/knowledge/console/biz-index")'],
  ['services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/registry/CapabilityRegistryOperationsCompatibilityController.java', '@RequestMapping("/api/registry")'],
  ['services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/registry/CapabilityRegistryCompatibilityController.java', '@RequestMapping("/api/registry/projects")'],
  ['services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/businessmethod/BusinessMethodCatalogInternalController.java', '@RequestMapping("/internal/capability/business-methods")'],
  ['services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/scan/CapabilityScanProjectCatalogController.java', '@RequestMapping("/api/scan-projects")'],
  ['services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/tool/CapabilityToolCatalogController.java', '@RequestMapping("/api/tools")'],
  ['services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/api/RuntimePublicController.java', '@PostMapping("/api/runtime/agents/execute")'],
  ['services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/api/RuntimeWorkflowPublicController.java', '@GetMapping("/api/workflows")'],
  ['services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/api/RuntimeWorkflowCredentialPublicController.java', '@GetMapping("/api/workflows/credentials")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/knowledge/KnowledgeDocumentImportController.java', '@RequestMapping("/api/knowledge")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/platform/PlatformEmbedPublicController.java', '@RequestMapping("/api/embed")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/aiassist/ControlAiAssistSkillController.java', '@RequestMapping("/api/ai-assist")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/aiassist/ControlAiCodingProjectController.java', '@RequestMapping("/api/ai-coding/projects/{projectId}")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/api/management/McpPublicationController.java', '@RequestMapping("/api/mcp/publications")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/api/management/McpCallLogController.java', '@RequestMapping("/api/mcp/call-logs")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/api/protocol/McpEndpointController.java', '@PostMapping("/mcp")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/governance/ControlToolAclController.java', '@RequestMapping("/api/tool-acl")'],
  ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/internal/InternalPageActionCatalogController.java', '@RequestMapping("/internal/control/page-actions")']
]

for (const [rel, apiPath] of keyApiPaths) {
  assertIncludes(rel, apiPath)
}
assertNotIncludes('services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/api/protocol/McpEndpointController.java', '"/mcp/jsonrpc"')
const pageActionsController = 'services/reachai-control-service/src/main/java/com/enterprise/ai/control/internal/InternalPageActionCatalogController.java'
assertIncludes(pageActionsController, '@GetMapping("/lookup")')
assertNotIncludes(pageActionsController, '"/{projectCode}/{pageKey}/{actionKey}"')

for (const retiredController of [
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/PipelineController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/KnowledgeController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/FileController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/RagController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/RetrievalController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/ExternalKnowledgeController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/ScannerController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/DedupController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/controller/EmbeddingController.java',
  'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/bizindex/controller/BizIndexDataController.java',
  'services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/enrichment/CapabilityCatalogEnrichmentController.java',
  'services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/mining/CapabilityMiningController.java',
  'services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/catalog/composition/CapabilityCompositionCatalogController.java',
  'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/internal/RuntimeToolCallLogInternalController.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/governance/ControlMcpAdminController.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/api/management/McpHubOverviewController.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/market/ControlMarketController.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/identity/RuntimeUserMappingController.java'
]) {
  assertPathAbsent(retiredController)
}

const allowedDiffScanFiles = new Set(['scripts/architecture/check-backend-boundary-naming.mjs'])
assertNoAddedText(/\bAI Skills Service\b/, 'do not add new mainline "AI Skills Service" wording', allowedDiffScanFiles)
assertNoAddedText(/\bAgent Studio\b/, 'do not add new wording that reverts Workflow Studio back to Agent Studio', allowedDiffScanFiles)

if (failures > 0) {
  console.error(`backend boundary naming check failed: ${failures} issue(s)`)
  process.exit(1)
}

console.log('backend boundary naming check passed')
