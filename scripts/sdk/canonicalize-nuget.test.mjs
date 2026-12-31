import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { readFile } from 'node:fs/promises'
import { canonicalizeNuget } from './canonicalize-nuget.mjs'

const resources = new URL('../../services/reachai-control-service/src/main/resources/ai-assist/', import.meta.url)
const { csharp } = JSON.parse(await readFile(new URL('sdk-releases.json', resources), 'utf8'))
const packagePath = new URL(`artifacts/dotnet-sdk/ReachAI.AspNetCore.${csharp[0].version}.nupkg`, resources)

test('published NuGet archive is already deterministic and valid on reinspection', async () => {
  const bytes = await readFile(packagePath)
  assert.deepEqual(canonicalizeNuget(bytes), bytes)
})

test('canonicalization rejects damaged ZIP content instead of recomputing its integrity', async () => {
  const bytes = await readFile(packagePath)
  const damaged = Buffer.from(bytes)
  const firstData = 30 + damaged.readUInt16LE(26) + damaged.readUInt16LE(28)
  damaged[firstData] ^= 1
  assert.throws(() => canonicalizeNuget(damaged), /checksum mismatch/)
  assert.throws(() => canonicalizeNuget(bytes.subarray(0, bytes.length - 1)), /Invalid/)
})
