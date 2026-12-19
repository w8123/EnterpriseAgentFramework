import { strict as assert } from 'node:assert'
import { mkdtemp, mkdir, rmdir, unlink, writeFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { documentDevMiddleware, embedChatDevMiddleware } from './embed-chat-dev-middleware.mjs'
import { browserBundleVersion } from './embed-chat-browser-bundle.mjs'

test('document SDK only serves built distribution files', async () => {
  const root = await mkdtemp(join(tmpdir(), 'reachai-doc-route-'))
  const files = ['index.mjs', 'reachai-documents.umd.js', 'style.css', 'private.js']
  const middleware = documentDevMiddleware(root)
  const server = createServer((req, res) => middleware(req, res, () => { res.statusCode = 418; res.end() }))
  try {
    for (const name of files) await writeFile(join(root, name), 'fixture')
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
    const base = 'http://127.0.0.1:' + server.address().port + '/sdk/documents/'
    for (const name of files.slice(0, 3)) {
      const res = await fetch(base + name)
      assert.equal(await res.text(), 'fixture')
      assert.match(res.headers.get('content-type'), name.endsWith('css') ? /css/ : /javascript/)
    }
    for (const path of ['private.js', 'versions/abc/index.mjs', '..%2Findex.mjs', 'manifest.json']) {
      assert.equal((await fetch(base + path)).status, 404)
    }
    assert.equal((await fetch(base + 'index.mjs', { method: 'POST' })).status, 405)
  } finally {
    server.close()
    for (const name of files) await unlink(join(root, name))
    await rmdir(root)
  }
})

test('development SDK route serves browser assets and rejects missing or unsafe paths', async () => {
  const root = await mkdtemp(join(tmpdir(), 'reachai-sdk-route-'))
  await mkdir(join(root, 'assets'))
  await writeFile(join(root, 'reachai-chat-embed.umd.js'), 'window.testSdk = true')
  await writeFile(join(root, 'style.css'), 'body { color: red }')
  await writeFile(join(root, 'assets', 'picture.webp'), 'image')
  const middleware = embedChatDevMiddleware(root)
  const server = createServer((req, res) => middleware(req, res, () => { res.statusCode = 418; res.end('other route') }))
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
  const base = `http://127.0.0.1:${server.address().port}`
  try {
    const script = await fetch(`${base}/sdk/embed-chat/reachai-chat-embed.umd.js`)
    assert.equal(script.status, 200)
    assert.match(script.headers.get('content-type'), /javascript/)
    assert.match(await script.text(), /testSdk/)
    const style = await fetch(`${base}/sdk/embed-chat/style.css`, { method: 'HEAD' })
    assert.equal(style.status, 200)
    assert.match(style.headers.get('content-type'), /text\/css/)
    assert.equal((await fetch(`${base}/sdk/embed-chat/assets/picture.webp`)).status, 200)
    const version = browserBundleVersion(root)
    const manifest = await fetch(`${base}/sdk/embed-chat/manifest.json`)
    assert.deepEqual(await manifest.json(), { version })
    assert.equal(manifest.headers.get('access-control-allow-origin'), '*')
    assert.equal((await fetch(`${base}/sdk/embed-chat/versions/${version}/style.css`)).status, 200)
    assert.equal((await fetch(`${base}/sdk/embed-chat/versions/${version}/reachai-chat-embed.umd.js`)).status, 200)
    assert.equal((await fetch(`${base}/sdk/embed-chat/versions/${version}/assets/picture.webp`)).status, 200)
    assert.equal((await fetch(`${base}/sdk/embed-chat/versions/${'0'.repeat(64)}/style.css`)).status, 404)
    await writeFile(join(root, 'assets', 'picture.webp'), 'updated image')
    assert.notEqual(browserBundleVersion(root), version)
    assert.equal((await fetch(`${base}/sdk/embed-chat/versions/${version}/style.css`)).status, 404)
    assert.equal((await fetch(`${base}/sdk/embed-chat/missing.js`)).status, 404)
    assert.equal((await fetch(`${base}/sdk/embed-chat/%2e%2e%2fsecret.webp`)).status, 404)
    assert.equal((await fetch(`${base}/sdk/embed-chat/style.css`, { method: 'POST' })).status, 405)
    assert.equal((await fetch(`${base}/other`)).status, 418)
  } finally {
    await new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()))
    await Promise.all([
      unlink(join(root, 'reachai-chat-embed.umd.js')),
      unlink(join(root, 'style.css')),
      unlink(join(root, 'assets', 'picture.webp')),
    ])
    await rmdir(join(root, 'assets'))
    await rmdir(root)
  }
})
