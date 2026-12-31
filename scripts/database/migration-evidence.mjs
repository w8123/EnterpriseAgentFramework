import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import path from 'node:path'

export const MYSQL_BASELINE = 'sql/initV2.sql'
export const DM_BASELINE = 'sql/dm/init.sql'
export const BASELINE_SCRIPTS = Object.freeze([MYSQL_BASELINE, DM_BASELINE])
export const SCHEMA_MANIFEST = 'sql/database/upgrade.schema'

// The ledger bootstrap creates only control_schema_history. Its receipt alone
// cannot establish that the full application schema was installed.
export function baselineChecksums(files) {
  const latest = [...files[SCHEMA_MANIFEST].matchAll(/^-- @version (\d{8}\.\d{2})$/gm)].at(-1)?.[1]
  if (!latest) throw new Error('Missing current database version')
  const digests = {}
  for (const script of BASELINE_SCRIPTS) {
    const sql = files[script]
    const receipts = [...sql.matchAll(/'(\d{8}\.\d{2})'\s*,\s*'([a-f0-9]{64})'\s*,\s*'BASELINE'/g)]
      .filter(match => match[1] === latest)
    if (receipts.length !== 1) throw new Error(`Expected one ${latest} receipt in ${script}`)
    digests[script] = createHash('sha256').update(sql).digest('hex')
  }
  return digests
}

export async function repositoryMigrationChecksums(repoRoot = process.cwd()) {
  const files = await Promise.all([...BASELINE_SCRIPTS, SCHEMA_MANIFEST].map(async script => [
    script, await readFile(path.join(repoRoot, script), 'utf8'),
  ]))
  return baselineChecksums(Object.fromEntries(files))
}
