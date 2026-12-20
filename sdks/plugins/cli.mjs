#!/usr/bin/env node
import { readFile, writeFile } from 'node:fs/promises'
import { packPlugin } from './index.mjs'

async function main([command, input, ...args]) {
  if (command === 'market-keygen' && input && !args.length) {
    const { generatePublisherKey } = await import('./market.mjs')
    console.log('REACHAI_PLUGIN_MARKET_PUBLIC_KEY=' + await generatePublisherKey(input))
    return
  }
  if (command === 'market' && input && args.length >= 2) {
    const { buildMarket } = await import('./market.mjs')
    const count = await buildMarket(input, args[0], args.slice(1))
    console.log('Signed catalog:', count, 'packages in', args[0])
    return
  }
  const targets = new Map([['adapt-dsh', 'skill'], ['adapt-dsh-tool', 'tool'], ['adapt-dsh-extensions', 'extensions']])
  if (!input || !(command === 'pack' && args.length === 1 || targets.has(command) && args.length === 3)) {
    throw Error('Usage: reachai-plugin pack manifest.json output.json | adapt-dsh[-tool|-extensions] tool.ts publisher.name 1.0.0 output.json | market-keygen private.pem | market private.pem new-directory package.json ...')
  }
  const source = new TextDecoder('utf-8', { fatal: true }).decode(await readFile(input))
  let result
  if (targets.has(command)) {
    const { adaptDsh } = await import('./dsh.mjs')
    result = adaptDsh(source, args[0], args[1], targets.get(command))
  } else {
    const manifest = JSON.parse(source)
    if ((manifest.format && manifest.format !== 'reachai-plugin') || (manifest.apiVersion && manifest.apiVersion !== 1) ||
        Object.keys(manifest).some(k => !['format', 'apiVersion', 'id', 'version', 'name', 'description', 'contributes'].includes(k))) {
      throw Error('Only reachai-plugin v1 manifests are supported')
    }
    result = packPlugin(manifest)
  }
  const path = args.at(-1)
  await writeFile(path, result.json, { flag: 'wx' })
  console.log('SHA-256', result.sha256, path)
}
main(process.argv.slice(2)).catch(e => { console.error(e.message); process.exitCode = 1 })
