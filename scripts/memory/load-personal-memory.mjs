#!/usr/bin/env node

import { randomUUID } from 'node:crypto'
import { fileURLToPath } from 'node:url'

export const EXECUTE_ACK = 'I_UNDERSTAND_THIS_WRITES_TEST_DATA'

function boundedInteger(value, fallback, min, max, name) {
  const parsed = value == null || String(value).trim() === '' ? fallback : Number(value)
  if (!Number.isInteger(parsed) || parsed < min || parsed > max) {
    throw new Error(`${name} must be an integer between ${min} and ${max}`)
  }
  return parsed
}

function isLoopback(hostname) {
  const value = String(hostname || '').toLowerCase()
  return value === 'localhost' || value === '127.0.0.1' || value === '::1' || value === '[::1]'
}

export function validateTarget(rawBaseUrl, allowRemote = false) {
  const baseUrl = new URL(rawBaseUrl || 'http://127.0.0.1:18603')
  if (baseUrl.username || baseUrl.password || baseUrl.search || baseUrl.hash) {
    throw new Error('load target URL must not contain credentials, query parameters, or fragments')
  }
  const loopback = isLoopback(baseUrl.hostname)
  if (!loopback && !allowRemote) {
    throw new Error('remote load targets require REACHAI_MEMORY_LOAD_ALLOW_REMOTE=YES')
  }
  if (!loopback && baseUrl.protocol !== 'https:') {
    throw new Error('remote load targets must use HTTPS')
  }
  if (baseUrl.protocol !== 'http:' && baseUrl.protocol !== 'https:') {
    throw new Error('load target must use HTTP or HTTPS')
  }
  baseUrl.pathname = baseUrl.pathname.replace(/\/+$/, '') || '/'
  return { baseUrl, loopback }
}

export function percentile(values, ratio) {
  if (!Array.isArray(values) || values.length === 0) return null
  const sorted = [...values].sort((left, right) => left - right)
  const index = Math.max(0, Math.min(sorted.length - 1, Math.ceil(ratio * sorted.length) - 1))
  return Number(sorted[index].toFixed(3))
}

export async function mapConcurrent(items, concurrency, operation) {
  const results = new Array(items.length)
  const errors = []
  let cursor = 0
  async function worker() {
    for (;;) {
      const index = cursor++
      if (index >= items.length) return
      try {
        results[index] = await operation(items[index], index)
      } catch (error) {
        errors.push({ index, error })
      }
    }
  }
  await Promise.all(Array.from({ length: Math.min(concurrency, items.length || 1) }, worker))
  return { results, errors }
}

function safeActor(actor, label) {
  for (const field of ['sessionToken', 'sessionId']) {
    if (typeof actor?.[field] !== 'string' || !/^[a-zA-Z0-9._~+=/-]+$/.test(actor[field])) {
      throw new Error('actor ' + label + ' requires a valid platform ' + field)
    }
  }
  return { label, sessionToken: actor.sessionToken, sessionId: actor.sessionId }
}

function timer() {
  const start = process.hrtime.bigint()
  return () => Number(process.hrtime.bigint() - start) / 1_000_000
}

function metricSummary(samples) {
  return {
    count: samples.length,
    p50Ms: percentile(samples, 0.5),
    p95Ms: percentile(samples, 0.95),
    maxMs: samples.length ? Number(Math.max(...samples).toFixed(3)) : null,
  }
}

function responseJson(text, status) {
  if (!text) return null
  try {
    return JSON.parse(text)
  } catch {
    throw new Error(`ReachAI returned non-JSON response with HTTP ${status}`)
  }
}

const ROOT = '/api/me/memories'

// Personal management visibility is not a test of Agent semantic retrieval.
export async function runPersonalMemoryLoad({
  baseUrl = 'http://127.0.0.1:18603',
  allowRemote = false,
  executeAck,
  actors,
  samplesPerActor = 25,
  concurrency = 4,
  timeoutMs = 10_000,
  fetchImpl = globalThis.fetch,
  runId = randomUUID(),
} = {}) {
  const target = validateTarget(baseUrl, allowRemote)
  const sampleCount = boundedInteger(samplesPerActor, 25, 1, 200, 'samplesPerActor')
  const workerCount = boundedInteger(concurrency, 4, 1, 32, 'concurrency')
  const requestTimeoutMs = boundedInteger(timeoutMs, 10_000, 250, 120_000, 'timeoutMs')
  const plan = {
    schema: 'reachai-personal-memory-load-plan-v1',
    target: target.baseUrl.origin,
    loopback: target.loopback,
    samplesPerActor: sampleCount,
    actorCount: 2,
    concurrency: workerCount,
    scope: 'PERSONAL_MEMORY_MANAGEMENT',
    expectedRequests: sampleCount * 10,
    writesTestData: true,
    cleanupAttempted: true,
  }
  if (executeAck !== EXECUTE_ACK) {
    return { ...plan, executed: false, passed: false, issues: ['EXECUTION_NOT_CONFIRMED'] }
  }
  if (typeof fetchImpl !== 'function') throw new Error('a fetch implementation is required')
  if (!Array.isArray(actors) || actors.length !== 2) {
    throw new Error('exactly two independently authenticated actors are required')
  }
  const safeActors = [safeActor(actors[0], 'A'), safeActor(actors[1], 'B')]
  if (safeActors[0].sessionToken === safeActors[1].sessionToken || safeActors[0].sessionId === safeActors[1].sessionId) {
    throw new Error('actor A and actor B must use independent platform sessions')
  }

  const latency = {
    create: [],
    ownQuery: [],
    crossOwnerQuery: [],
    delete: [],
    deletedQuery: [],
    cleanup: [],
  }
  const requestErrors = []
  const created = []
  let ownMisses = 0
  let crossOwnerLeaks = 0
  let deletedLeaks = 0
  let cleanupFailures = 0

  async function request(actor, method, path, body, metricName) {
    const stop = timer()
    const controller = new AbortController()
    const timeout = setTimeout(() => controller.abort(), requestTimeoutMs)
    try {
      const response = await fetchImpl(new URL(path, target.baseUrl), {
        method,
        headers: {
          Cookie: 'reachai_platform_session=' + actor.sessionToken,
          ...(method === 'GET' ? {} : { 'X-ReachAI-CSRF': actor.sessionId }),
          ...(body == null ? {} : { 'Content-Type': 'application/json' }),
        },
        redirect: 'error',
        body: body == null ? undefined : JSON.stringify(body),
        signal: controller.signal,
      })
      const text = await response.text()
      if (!response.ok) throw new Error(`ReachAI returned HTTP ${response.status}`)
      return responseJson(text, response.status)
    } finally {
      clearTimeout(timeout)
      latency[metricName].push(stop())
    }
  }

  async function visible(actor, record, metric) {
    const params = new URLSearchParams({ keyword: record.canary, limit: '10', offset: '0' })
    const result = await request(actor, 'GET', ROOT + '?' + params, null, metric)
    if (!Array.isArray(result?.items) || !Number.isSafeInteger(result.total)
        || result.total !== result.items.length) throw new Error('invalid or incomplete memory list')
    return result.items.some(item => Number(item.id) === record.id || item.content === record.canary)
  }

  async function remove(record, metric) {
    const params = new URLSearchParams({ expectedRevision: record.revision })
    const result = await request(record.actor, 'DELETE', ROOT + '/' + record.id + '?' + params, null, metric)
    if (Number(result?.id) !== record.id || !result.deletedAt) throw new Error('invalid deletion receipt')
    record.removed = true
  }

  function rememberWork(actor) {
    return Array.from({ length: sampleCount }, (_, index) => {
      const canary = `reachai-memory-load-${runId}-${actor.label.toLowerCase()}-${index}`
      return { actor, index, canary }
    })
  }

  try {
    const createWork = safeActors.flatMap(rememberWork)
    const createResult = await mapConcurrent(createWork, workerCount, async work => {
      const response = await request(work.actor, 'POST', ROOT, {
        type: 'NOTE',
        title: 'ReachAI memory load canary',
        content: work.canary,
        clientRequestId: `memory-load-${runId}-${work.actor.label}-${work.index}`,
      }, 'create')
      const id = Number(response?.memory?.id)
      if (!Number.isSafeInteger(id) || id <= 0) throw new Error('create response omitted a valid memory id')
      const revision = response.memory.revision
      if (response.created !== true || response.idempotentReplay !== false || response.memory.content !== work.canary
          || typeof revision !== 'string' || !revision.trim()) throw new Error('new canary or revision not confirmed')
      const record = { ...work, id, revision, removed: false }
      created.push(record)
      return record
    })
    requestErrors.push(...createResult.errors.map(item => `CREATE_${item.index}`))

    const ownResult = await mapConcurrent(created, workerCount, async record => {
      if (!await visible(record.actor, record, 'ownQuery')) ownMisses++
    })
    requestErrors.push(...ownResult.errors.map(item => `OWN_QUERY_${item.index}`))

    const crossWork = created.map(record => ({
      queryingActor: record.actor.label === 'A' ? safeActors[1] : safeActors[0],
      target: record,
    }))
    const crossResult = await mapConcurrent(crossWork, workerCount, async work => {
      if (await visible(work.queryingActor, work.target, 'crossOwnerQuery')) crossOwnerLeaks++
    })
    requestErrors.push(...crossResult.errors.map(item => `CROSS_QUERY_${item.index}`))

    const deleteResult = await mapConcurrent(created, workerCount, record => remove(record, 'delete'))
    requestErrors.push(...deleteResult.errors.map(item => 'DELETE_' + item.index))

    const deletedResult = await mapConcurrent(created, workerCount, async record => {
      if (await visible(record.actor, record, 'deletedQuery')) deletedLeaks++
    })
    requestErrors.push(...deletedResult.errors.map(item => 'DELETED_QUERY_' + item.index))
  } finally {
    // Never delete a replayed record or overwrite a newer revision.
    const cleanup = await mapConcurrent(created.filter(record => !record.removed), workerCount,
      record => remove(record, 'cleanup'))
    cleanupFailures = cleanup.errors.length
  }

  const issues = []
  if (created.length !== sampleCount * 2) issues.push('CREATE_COUNT_MISMATCH')
  if (requestErrors.length > 0) issues.push('REQUEST_ERRORS')
  if (ownMisses > 0) issues.push('OWN_VISIBILITY_MISSES')
  if (crossOwnerLeaks > 0) issues.push('CROSS_OWNER_LEAKS')
  if (deletedLeaks > 0) issues.push('DELETED_ITEM_LEAKS')
  if (cleanupFailures > 0) issues.push('CLEANUP_FAILURES')
  const totalRequestCount = Object.values(latency)
    .reduce((total, samples) => total + samples.length, 0)
  const queryP95Values = ['ownQuery', 'crossOwnerQuery', 'deletedQuery']
    .map(name => percentile(latency[name], 0.95))
    .filter(value => value != null)
  const queryP95Ms = queryP95Values.length ? Math.max(...queryP95Values) : null
  const errorRatio = totalRequestCount > 0
    ? Number(((requestErrors.length + cleanupFailures) / totalRequestCount).toFixed(6))
    : null
  return {
    schema: 'reachai-personal-memory-load-result-v1',
    scope: plan.scope,
    agentRetrievalVerified: false,
    runId,
    target: target.baseUrl.origin,
    loopback: target.loopback,
    executed: true,
    passed: issues.length === 0,
    actorCount: safeActors.length,
    samplesPerActor: sampleCount,
    concurrency: workerCount,
    requestCount: totalRequestCount,
    errorRatio,
    queryP95Ms,
    createdCount: created.length,
    requestErrorCount: requestErrors.length,
    ownVisibilityMisses: ownMisses,
    crossOwnerLeaks,
    deletedItemLeaks: deletedLeaks,
    cleanupFailures,
    latency: Object.fromEntries(Object.entries(latency).map(([key, samples]) => [key, metricSummary(samples)])),
    issues,
  }
}

function actorFromEnvironment(label) {
  return {
    sessionToken: process.env[`REACHAI_MEMORY_LOAD_SESSION_TOKEN_${label}`],
    sessionId: process.env[`REACHAI_MEMORY_LOAD_SESSION_ID_${label}`],
  }
}

async function main() {
  const executeAck = process.env.REACHAI_MEMORY_LOAD_EXECUTE
  const options = {
    baseUrl: process.env.REACHAI_MEMORY_LOAD_BASE_URL || 'http://127.0.0.1:18603',
    allowRemote: process.env.REACHAI_MEMORY_LOAD_ALLOW_REMOTE === 'YES',
    executeAck,
    actors: executeAck === EXECUTE_ACK
      ? [actorFromEnvironment('A'), actorFromEnvironment('B')]
      : undefined,
    samplesPerActor: process.env.REACHAI_MEMORY_LOAD_SAMPLES_PER_ACTOR,
    concurrency: process.env.REACHAI_MEMORY_LOAD_CONCURRENCY,
    timeoutMs: process.env.REACHAI_MEMORY_LOAD_TIMEOUT_MS,
  }
  const result = await runPersonalMemoryLoad(options)
  process.stdout.write(`${JSON.stringify(result, null, 2)}\n`)
  if (result.executed && !result.passed) process.exitCode = 1
}

if (process.argv[1]
    && fileURLToPath(import.meta.url) === fileURLToPath(new URL(`file:///${process.argv[1].replaceAll('\\', '/')}`))) {
  main().catch(error => {
    process.stderr.write(`${error.message}\n`)
    process.exitCode = 2
  })
}
