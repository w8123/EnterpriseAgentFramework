import { spawnSync } from 'node:child_process'

const checks = [
  'scripts/architecture/check-backend-domain-dependencies.mjs',
  'scripts/architecture/check-internal-module-boundaries.mjs',
  'scripts/architecture/check-runtime-kernel-structure.mjs',
  'scripts/architecture/check-backend-core-structure.mjs',
  'scripts/architecture/check-service-table-ownership.mjs',
  'scripts/architecture/check-internal-api-contracts.mjs',
  'scripts/architecture/check-physical-service-route-contracts.mjs',
  'scripts/architecture/check-frontend-public-api-routes.mjs',
  'scripts/architecture/check-workflow-studio-structure.mjs',
  'scripts/architecture/check-backend-boundary-naming.mjs',
  'scripts/docs/check-documentation.mjs',
  'scripts/architecture/check-legacy-skill-contract.mjs',
  'scripts/architecture/check-retired-paths.mjs',
  'scripts/architecture/check-ai-coding-secret-hygiene.mjs',
  'scripts/docs/check-mojibake.mjs'
]

for (const check of checks) {
  console.log(`\n[architecture] ${check}`)
  const result = spawnSync(process.execPath, [check], {
    cwd: process.cwd(),
    stdio: 'inherit'
  })
  if (result.status !== 0) {
    console.error(`\narchitecture verification failed at ${check}`)
    process.exit(result.status || 1)
  }
}

console.log(`\narchitecture verification passed (${checks.length} checks)`)
