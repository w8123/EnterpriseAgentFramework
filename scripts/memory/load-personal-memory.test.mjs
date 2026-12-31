import assert from 'node:assert/strict'
import test from 'node:test'

import {
  EXECUTE_ACK,
  percentile,
  runPersonalMemoryLoad,
  validateTarget,
} from './load-personal-memory.mjs'

function jsonResponse(status, value) {
  return {
    status,
    ok: status >= 200 && status < 300,
    async text() {
      return value == null ? '' : JSON.stringify(value)
    },
  }
}

const actors = [
  { sessionToken: 'test-a', sessionId: 'csrf-a' },
  { sessionToken: 'test-b', sessionId: 'csrf-b' },
]

function safeMemoryApi({ wrapped = false, leak = false, rejectRemoval = false, replay = false, removedStillVisible = false } = {}) {
  let nextId = 1
  const records = new Map()
  return async (url, options) => {
    const actor = actors.find(candidate => options.headers.Cookie === 'reachai_platform_session=' + candidate.sessionToken)
    if (!actor || options.redirect !== 'error'
        || (options.method !== 'GET' && options.headers['X-ReachAI-CSRF'] !== actor.sessionId)) return jsonResponse(403)
    const root = '/api/me/memories'
    if (url.pathname === root && options.method === 'POST') {
      const body = JSON.parse(options.body)
      const id = nextId++
      const memory = { id, content: body.content, revision: 'v/' + id }
      records.set(id, { memory, actor })
      const result = { memory, created: !replay, idempotentReplay: replay }
      return jsonResponse(201, wrapped ? { code: 200, data: result } : result)
    }
    if (url.pathname === root && options.method === 'GET' && url.searchParams.has('keyword')) {
      const items = [...records.values()].filter(row => (leak || row.actor === actor)
        && row.memory.content.includes(url.searchParams.get('keyword'))).map(row => row.memory)
      return jsonResponse(200, { items, total: items.length })
    }
    if (options.method === 'DELETE' && /^\/api\/me\/memories\/\d+$/.test(url.pathname)) {
      const id = Number(url.pathname.split('/').at(-1))
      const row = records.get(id)
      if (row?.actor !== actor || rejectRemoval || row.memory.revision !== url.searchParams.get('expectedRevision')) {
        return jsonResponse(409)
      }
      if (!removedStillVisible) records.delete(id)
      return jsonResponse(200, { id, deletedAt: '2026-12-30T00:00:00' })
    }
    return jsonResponse(404)
  }
}

test('remote targets require both explicit opt-in and HTTPS', () => {
  assert.throws(() => validateTarget('https://memory.example.com', false), /ALLOW_REMOTE/)
  assert.throws(() => validateTarget('http://memory.example.com', true), /HTTPS/)
  assert.equal(validateTarget('https://memory.example.com', true).loopback, false)
  assert.equal(validateTarget('http://127.0.0.1:18603', false).loopback, true)
})

test('dry run performs no requests and reports the bounded plan', async () => {
  let requests = 0
  const result = await runPersonalMemoryLoad({
    fetchImpl: async () => {
      requests++
      throw new Error('must not be called')
    },
    samplesPerActor: 3,
  })
  assert.equal(requests, 0)
  assert.equal(result.executed, false)
  assert.equal(result.expectedRequests, 30)
  assert.deepEqual(result.issues, ['EXECUTION_NOT_CONFIRMED'])
})

test('two-owner load verifies management visibility, isolation, deletion, and cleanup', async () => {
  const result = await runPersonalMemoryLoad({
    executeAck: EXECUTE_ACK,
    actors,
    samplesPerActor: 3,
    concurrency: 2,
    fetchImpl: safeMemoryApi(),
    runId: 'unit-run',
  })
  assert.equal(result.executed, true)
  assert.equal(result.passed, true)
  assert.equal(result.agentRetrievalVerified, false)
  assert.equal(result.actorCount, 2)
  assert.equal(result.requestCount, 30)
  assert.equal(result.errorRatio, 0)
  assert.equal(result.createdCount, 6)
  assert.equal(result.ownVisibilityMisses, 0)
  assert.equal(result.crossOwnerLeaks, 0)
  assert.equal(result.deletedItemLeaks, 0)
  assert.equal(result.cleanupFailures, 0)
})

test('percentile uses nearest-rank semantics', () => {
  assert.equal(percentile([1, 4, 2, 3], 0.5), 2)
  assert.equal(percentile([1, 4, 2, 3], 0.95), 4)
  assert.equal(percentile([], 0.95), null)
})

test('management load fails closed on missing routes, leaks, replay and deletion conflicts', async () => {
  for (const [fetchImpl, issue] of [
    [async () => jsonResponse(404), 'CREATE_COUNT_MISMATCH'],
    [safeMemoryApi({ leak: true }), 'CROSS_OWNER_LEAKS'],
    [safeMemoryApi({ replay: true }), 'CREATE_COUNT_MISMATCH'],
    [safeMemoryApi({ wrapped: true }), 'CREATE_COUNT_MISMATCH'],
    [safeMemoryApi({ rejectRemoval: true }), 'CLEANUP_FAILURES'],
    [safeMemoryApi({ removedStillVisible: true }), 'DELETED_ITEM_LEAKS'],
  ]) {
    const result = await runPersonalMemoryLoad({ executeAck: EXECUTE_ACK, actors, samplesPerActor: 1, fetchImpl })
    assert.equal(result.passed, false)
    assert.ok(result.issues.includes(issue), issue)
  }
})
