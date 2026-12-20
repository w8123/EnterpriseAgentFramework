import { generateKeyPairSync, createPrivateKey, sign, createHash } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { packPlugin } from './index.mjs'

export async function generatePublisherKey(path) {
  const { privateKey, publicKey } = generateKeyPairSync('ed25519')
  await writeFile(path, privateKey.export({ type: 'pkcs8', format: 'pem' }), { flag: 'wx', mode: 0o600 })
  return publicKey.export({ type: 'spki', format: 'der' }).toString('base64')
}

// Prepare a new static directory. Never upload files, copy the private key, or rewrite package bytes.
export async function buildMarket(keyPath, directory, files) {
  if (!files.length || files.length > 256) throw Error('Expected 1–256 package files')
  const key = createPrivateKey(await readFile(keyPath))
  if (key.asymmetricKeyType !== 'ed25519') throw Error('Expected an Ed25519 private key')
  const ids = new Set()
  const items = []
  await mkdir(directory)
  for (const file of files) {
    const bytes = await readFile(file)
    if (bytes.length > 1024 * 1024) throw Error('Package exceeds 1 MiB')
    const manifest = JSON.parse(new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes))
    const { id, name, description, version } = manifest
    if (manifest.format !== 'reachai-plugin' || manifest.apiVersion !== 1 || Object.keys(manifest).length !== 7) {
      throw Error('Expected a reachai-plugin v1 package')
    }
    packPlugin(manifest)
    if (ids.has(id)) throw Error('Duplicate plugin ID: ' + id)
    ids.add(id)
    const sha256 = createHash('sha256').update(bytes).digest('hex')
    await writeFile(join(directory, sha256 + '.json'), bytes, { flag: 'wx' })
    items.push({ id, name, description, version, sha256 })
  }
  const expiresAt = new Date(Date.now() + 30 * 86400000).toISOString()
  const payload = Buffer.from(JSON.stringify({ format: 'reachai-market-v1', expiresAt, items }))
  const signature = sign(null, payload, key).toString('base64')
  const catalog = JSON.stringify({ payload: payload.toString('base64'), signature }) + '\n'
  if (Buffer.byteLength(catalog) > 512 * 1024) throw Error('Catalog exceeds 512 KiB')
  await writeFile(join(directory, 'catalog.json'), catalog, { flag: 'wx' })
  return items.length
}
