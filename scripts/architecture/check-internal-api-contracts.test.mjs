import assert from 'node:assert'
import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'

const scriptPath = path.resolve('scripts/architecture/check-internal-api-contracts.mjs')

function write(root, rel, text) {
  const target = path.join(root, rel)
  fs.mkdirSync(path.dirname(target), { recursive: true })
  fs.writeFileSync(target, text, 'utf8')
}

function run(root) {
  return spawnSync(process.execPath, [scriptPath], {
    cwd: root,
    encoding: 'utf8'
  })
}

const missingDocRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-internal-contract-missing-doc-'))
write(missingDocRoot, 'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/internal/RuntimeHealthController.java', `
package com.enterprise.ai.runtime.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RuntimeHealthController {
    @GetMapping("/internal/runtime/health")
    Object health() { return null; }
}
`)

const missingDocResult = run(missingDocRoot)
assert.notStrictEqual(missingDocResult.status, 0, missingDocResult.stderr || missingDocResult.stdout)
assert.match(missingDocResult.stderr, /missing internal API contract doc/)

const undocumentedEndpointRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-internal-contract-undocumented-'))
write(undocumentedEndpointRoot, 'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/internal/RuntimeHealthController.java', `
package com.enterprise.ai.runtime.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RuntimeHealthController {
    @GetMapping("/internal/runtime/health")
    Object health() { return null; }
}
`)
write(undocumentedEndpointRoot, 'docs/contracts/internal-apis.md', `
# Internal API Contracts

| Contract | Owner service | Consumers | Purpose | Frontend callable |
| --- | --- | --- | --- | --- |
`)

const undocumentedEndpointResult = run(undocumentedEndpointRoot)
assert.notStrictEqual(undocumentedEndpointResult.status, 0, undocumentedEndpointResult.stderr || undocumentedEndpointResult.stdout)
assert.match(undocumentedEndpointResult.stderr, /undocumented internal API/)
assert.match(undocumentedEndpointResult.stderr, /GET \/internal\/runtime\/health/)

// Verify class-level @RequestMapping("/internal/...") + leading-slash @GetMapping("/foo") AND bare @GetMapping without Feign duplication,
// as well as knowledge/model service internal prefixes and constant-concatenation paths.
const prefixJoinUndocRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-internal-contract-prefix-join-'))
write(prefixJoinUndocRoot, 'services/reachai-capability-service/src/main/java/com/enterprise/ai/capability/internal/HttpApiCatalogInternalController.java', `
package com.enterprise.ai.capability.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/capability/http-apis")
class HttpApiCatalogInternalController {
    @GetMapping
    Object list() { return null; }

    @GetMapping("/{id}")
    Object detail() { return null; }
}
`)
write(prefixJoinUndocRoot, 'services/reachai-knowledge-service/src/main/java/com/enterprise/ai/internal/KnowledgeConsoleInternalController.java', `
package com.enterprise.ai.internal;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/knowledge/console")
class KnowledgeConsoleInternalController {
    public static final String SUB_PATH = "/read";

    @PostMapping("/catalog" + SUB_PATH)
    Object read() { return null; }
}
`)
write(prefixJoinUndocRoot, 'docs/contracts/internal-apis.md', `
# Internal API Contracts

| Contract | Owner service | Consumers | Purpose |
| --- | --- | --- | --- |
`)

const prefixJoinUndocResult = run(prefixJoinUndocRoot)
assert.notStrictEqual(prefixJoinUndocResult.status, 0, prefixJoinUndocResult.stderr || prefixJoinUndocResult.stdout)
assert.match(prefixJoinUndocResult.stderr, /GET \/internal\/capability\/http-apis\b/)
assert.match(prefixJoinUndocResult.stderr, /GET \/internal\/capability\/http-apis\/\{id\}/)
assert.match(prefixJoinUndocResult.stderr, /POST \/internal\/knowledge\/console\/catalog\/read/)

// Verify stale/retired documented routes are rejected.
const staleContractRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-internal-contract-stale-'))
write(staleContractRoot, 'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/internal/RuntimeHealthController.java', `
package com.enterprise.ai.runtime.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RuntimeHealthController {
    @GetMapping("/internal/runtime/health")
    Object health() { return null; }
}
`)
write(staleContractRoot, 'docs/contracts/internal-apis.md', `
# Internal API Contracts

| Contract | Owner service | Consumers | Purpose |
| --- | --- | --- | --- |
| \`GET /internal/runtime/health\` | \`reachai-runtime-service\` | \`reachai-control-service\` | Live route |
| \`GET /internal/capability/business-methods/summary\` | \`reachai-capability-service\` | \`reachai-control-service\` | Retired route |
| \`POST /internal/document/commands\` | \`reachai-document-service\` | \`reachai-control-service\` | Unimplemented in this fixture |
`)

const staleContractResult = run(staleContractRoot)
assert.notStrictEqual(staleContractResult.status, 0, staleContractResult.stderr || staleContractResult.stdout)
assert.match(staleContractResult.stderr, /stale internal API contract/)
assert.match(staleContractResult.stderr, /GET \/internal\/capability\/business-methods\/summary/)

assert.match(staleContractResult.stderr, /POST \/internal\/document\/commands/)

const frontendLeakRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-internal-contract-frontend-leak-'))
write(frontendLeakRoot, 'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/internal/RuntimeHealthController.java', `
package com.enterprise.ai.runtime.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RuntimeHealthController {
    @GetMapping("/internal/runtime/health")
    Object health() { return null; }
}
`)
write(frontendLeakRoot, 'docs/contracts/internal-apis.md', `
# Internal API Contracts

| Contract | Owner service | Consumers | Purpose | Frontend callable |
| --- | --- | --- | --- | --- |
| \`GET /internal/runtime/health\` | \`reachai-runtime-service\` | \`reachai-control-service\` | Runtime health probe for Control aggregation. | No |
`)
write(frontendLeakRoot, 'ai-admin-front/src/api/runtime.ts', `
export function health() {
  return fetch('/internal/runtime/health')
}
`)

write(frontendLeakRoot, 'ai-admin-front/src/api/document.ts', "fetch('/internal/document/commands')")
const frontendLeakResult = run(frontendLeakRoot)
assert.notStrictEqual(frontendLeakResult.status, 0, frontendLeakResult.stderr || frontendLeakResult.stdout)
assert.match(frontendLeakResult.stderr, /frontend must not call internal service API/)
assert.match(frontendLeakResult.stderr, /ai-admin-front\/src\/api\/runtime\.ts/)

assert.match(frontendLeakResult.stderr, /\/internal\/document\/commands/)

const allowedRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'reachai-internal-contract-allowed-'))
const documentController = 'services/reachai-document-service/src/main/java/com/enterprise/ai/document/DocumentCommandController.java'
const documentSource = `
package com.enterprise.ai.document;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DocumentCommandController {
    @PostMapping(path = "/internal/document/commands", consumes = "application/json")
    Object execute() { return null; }
}
`
write(allowedRoot, documentController, documentSource)
write(undocumentedEndpointRoot, documentController, documentSource)
assert.match(run(undocumentedEndpointRoot).stderr, /undocumented internal API] POST \/internal\/document\/commands/)
write(allowedRoot, 'services/reachai-model-service/src/main/java/com/enterprise/ai/model/internal/ModelInstanceInternalController.java', `
package com.enterprise.ai.model.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/model/instances")
class ModelInstanceInternalController {
    @GetMapping
    Object list() { return null; }

    @GetMapping("/{id}")
    Object detail() { return null; }
}
`)
write(allowedRoot, 'shared/ai-common/src/main/java/example/WorkContract.java', `
public final class WorkContract {
    public static final String ITEMS = "/internal/runtime/work/items";
}
`)
write(allowedRoot, 'services/reachai-runtime-service/src/main/java/example/WorkController.java', `
@RestController
class WorkController {
    @GetMapping(WorkContract.ITEMS)
    Object items() { return null; }
}
`)
write(allowedRoot, 'docs/contracts/internal-apis.md', `
# Internal API Contracts

| Contract | Owner service | Consumers | Purpose | Frontend callable |
| --- | --- | --- | --- | --- |
| \`POST /internal/document/commands\` | \`reachai-document-service\` | \`reachai-control-service\` | Document commands. | No |
| \`GET /internal/runtime/work/items\` | \`reachai-runtime-service\` | \`reachai-control-service\` | Personal work. | No |
| \`GET /internal/model/instances\`, \`GET /internal/model/instances/{id}\` | \`reachai-model-service\` | \`reachai-control-service\` | Model instances internal read. | No |
`)
write(allowedRoot, 'ai-admin-front/src/api/control.ts', `
export function publicHealth() {
  return fetch('/api/internal-services/health')
}
`)

const allowedResult = run(allowedRoot)
assert.strictEqual(allowedResult.status, 0, allowedResult.stderr || allowedResult.stdout)
console.log('internal API contract checker tests passed')
