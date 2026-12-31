import assert from 'node:assert/strict'
import { test } from 'node:test'
import { collectRequestSites, collectStorageSites, collectVueEventSites } from './inventory-human-api-operations.mjs'

test('finds management requests and expands constants, helpers, aliases and path parameters', () => {
  const sites = collectRequestSites('ai-admin-front/src/api/example.ts', `
import knowledge, { controlRequest as control, modelRequest } from './request'
const ROOT = '/api/registry/projects'
const project = (projectCode: string) => \`\${ROOT}/\${encodeURIComponent(projectCode)}\`
function root(projectCode: string) { return \`\${project(projectCode)}/page-workbench\` }
export function updatePage(projectCode: string, id: number, data: unknown) {
  return control.patch(\`\${root(projectCode)}/pages/\${id}\`, data)
}
export function getKnowledge(code: string) { return knowledge.get(\`/knowledge/base/\${code}\`) }
export function listModels() { return modelRequest.get('/instances') }
`)

  assert.deepEqual(sites.map(({ method, path, pathResolved }) => ({ method, path, pathResolved })), [
    { method: 'PATCH', path: '/api/registry/projects/{projectCode}/page-workbench/pages/{id}', pathResolved: true },
    { method: 'GET', path: '/ai/knowledge/base/{code}', pathResolved: true },
    { method: 'GET', path: '/model/instances', pathResolved: true },
  ])
  assert.deepEqual(sites.map((site) => site.function), ['updatePage', 'getKnowledge', 'listModels'])
})

test('resolves exported literal roots and whole id segments without guessing dynamic URLs', () => {
  const files = new Map([['src/directory.ts', "export const base = '/api/platform/personnel'; export const remote = makeUrl()"]])
  const sites = collectRequestSites('src/page.ts', `
    import { controlRequest } from './request'
    import { base as root, remote } from './directory'
    const id = props.account.id
    controlRequest.put(root + '/' + id, {})
    controlRequest.post(root + '/' + user?.id + '/associate', {})
    controlRequest.get(remote + '/' + user.id)
    controlRequest.get(root + '/' + props.path)
  `, files)
  assert.deepEqual(sites.map(site => site.pathResolved), [true, true, false, false])
  assert.equal(sites[0].path, '/api/platform/personnel/{id}')
  assert.equal(sites[1].path, '/api/platform/personnel/{id}/associate')
})

test('resolves local URLs across blocks only with complete encoded project segments and a known root', () => {
  const sites = collectRequestSites('src/policy.ts', `
    import { controlRequest } from './request'
    async function load(save: boolean) {
      const { projectCode } = props
      const project = '/api/projects/' + encodeURIComponent(projectCode)
      const url = project + '/input-default-policy'
      try {
        return save ? await controlRequest.put(url, {}) : await controlRequest.get(url)
      } finally {}
    }
    controlRequest.get('/api/projects/prefix-' + encodeURIComponent(props.projectCode))
    controlRequest.get(remote + '/' + encodeURIComponent(props.projectCode))
    controlRequest.get('/api/projects/' + encodeURIComponent(props.path))
  `)
  assert.deepEqual(sites.map(site => site.pathResolved), [true, true, false, false, false])
  assert.deepEqual(sites.slice(0, 2).map(site => [site.method, site.path]), [
    ['PUT', '/api/projects/{projectCode}/input-default-policy'],
    ['GET', '/api/projects/{projectCode}/input-default-policy'],
  ])
})

test('local shadowing cannot misattribute a request to an unrelated outer URL', () => {
  const sites = collectRequestSites('src/urls.ts', `
    import { controlRequest } from './request'
    const url = '/api/outer'
    function run() {
      { const url = '/api/inner'; controlRequest.get(url) }
      { let url = '/api/mutable'; controlRequest.get(url) }
      { controlRequest.get(url); const url = '/api/later' }
      for (const url of urls) controlRequest.get(url)
      try {} catch (url) { controlRequest.get(url) }
      controlRequest.get(url)
    }
    function use({ url }) { controlRequest.get(url) }
  `)
  assert.deepEqual(sites.map(site => site.pathResolved), [true, false, false, false, false, true, false])
  assert.deepEqual(sites.filter(site => site.pathResolved).map(site => site.path), ['/api/inner', '/api/outer'])
})

test('retains unknown paths and methods instead of presenting guesses as facts', () => {
  const sites = collectRequestSites('ai-admin-front/src/api/example.ts', `
import { controlRequest } from './request'
export function call(path: string, init: RequestInit) {
  fetch(chooseUrl(path), init)
  fetch('/api/one', { method: 'POST', ...init })
  fetch('/api/two', { ...init, method: 'POST' })
  controlRequest.get(someUrl)
}
`)
  assert.deepEqual(sites.map(({ method, pathResolved, methodResolved }) => ({ method, pathResolved, methodResolved })), [
    { method: 'UNKNOWN', pathResolved: false, methodResolved: false },
    { method: 'UNKNOWN', pathResolved: true, methodResolved: false },
    { method: 'POST', pathResolved: true, methodResolved: true },
    { method: 'GET', pathResolved: false, methodResolved: true },
  ])
  assert.match(sites[0].path, /^\{\?chooseUrl/)
  assert.equal(sites[3].path, '{?someUrl}')
})

test('scans Vue scripts with accurate source lines and ignores markup', () => {
  const sites = collectRequestSites('ai-admin-front/src/views/Example.vue', `
<template>
  <div>fetch('/not-real')</div>
</template>
<script setup lang="ts">
async function load(id: string) {
  return fetch(\`/api/things/\${id}\`)
}
</script>
`)
  assert.equal(sites.length, 1)
  assert.equal(sites[0].line, 7)
  assert.equal(sites[0].function, 'load')
  assert.equal(sites[0].path, '/api/things/{id}')
  assert.equal(sites[0].method, 'GET')
})

test('does not mistake unrelated client methods for a platform request', () => {
  const sites = collectRequestSites('ai-admin-front/src/api/example.ts', `
import { request } from 'some-other-library'
function demo() { request.get('/not-a-platform-api') }
`)
  assert.deepEqual(sites, [])
})

test('does not recurse forever when a path constant refers to itself', () => {
  const sites = collectRequestSites('ai-admin-front/src/api/example.ts', `
import { controlRequest } from './request'
const ROOT = ROOT
export function load() { return controlRequest.get(ROOT) }
`)
  assert.equal(sites[0].path, '{?ROOT}')
  assert.equal(sites[0].pathResolved, false)
})

test('does not resolve a mutable variable to its initial value', () => {
  const sites = collectRequestSites('ai-admin-front/src/api/example.ts', `
import { controlRequest } from './request'
let currentId = ''
export async function load() {
  const response = await controlRequest.get(\`/api/items/\${currentId}\`)
  return response
}
`)
  assert.equal(sites[0].path, '/api/items/{?currentId}')
  assert.equal(sites[0].pathResolved, false)
  assert.equal(sites[0].function, 'load')
})

test('finds browser-local state without reading values or pretending dynamic keys are known', () => {
  const sites = collectStorageSites('ai-admin-front/src/views/example.ts', `
const LAYOUT_KEY = 'dashboard.layout'
function save(value: string, key: string) {
  window.localStorage.setItem(LAYOUT_KEY, value)
  sessionStorage.removeItem(key)
  globalThis.localStorage.getItem(variableKey)
}
`)
  assert.deepEqual(sites.map(({ storage, method, key, keyResolved }) => ({ storage, method, key, keyResolved })), [
    { storage: 'localStorage', method: 'setItem', key: 'dashboard.layout', keyResolved: true },
    { storage: 'sessionStorage', method: 'removeItem', key: '{key}', keyResolved: true },
    { storage: 'localStorage', method: 'getItem', key: '{?variableKey}', keyResolved: false },
  ])
})

test('finds Vue event bindings through nested templates without treating comments as actions', () => {
  const sites = collectVueEventSites('ai-admin-front/src/views/Example.vue', `
<template>
  <!-- <button @click="notReal"> -->
  <div>
    <template #actions><button @click.stop="open">Open</button></template>
    <input @change="save" />
  </div>
</template>
<script setup lang="ts">const open = () => {}</script>
`)
  assert.deepEqual(sites.map(({ event, expression, line }) => ({ event, expression, line })), [
    { event: 'click', expression: 'open', line: 5 },
    { event: 'change', expression: 'save', line: 6 },
  ])
})

test('conditional targets are counted separately without hiding an unresolved branch', () => {
  const sites = collectRequestSites('ai-admin-front/src/example.ts', `
    fetch(selected ? '/api/first' : (other ? '/api/second' : computePath()), { method: 'POST' })
    fetch(selected ? '/api/same' : '/api/same')
  `)
  assert.deepEqual(sites.map(site => site.pathResolved), [true, true, false, true])
  assert.deepEqual(sites.slice(0, 2).map(site => site.path), ['/api/first', '/api/second'])
})

test('only the embedded document adapter belongs to the SDK surface', () => {
  const sites = collectRequestSites('ai-admin-front/src/documents/client.ts', `
    export function createEmbedClient() {
      function request() { return fetch(host + '/api/embed/chat/sessions') }
    }
    function personal() { return fetch('/api/me/documents/commands') }
  `)
  assert.deepEqual(sites.map(site => site.surface), ['embedded-sdk', 'admin-frontend'])
  assert.equal(sites[0].pathResolved, false)
})

test('resolves encoded ID and version segments only under a known API prefix', () => {
  const sites = collectRequestSites('src/release.ts', [
    "import { controlRequest } from './request'",
    "function release(item) { return '/api/releases/' + encodeURIComponent(item.id) + '/' + encodeURIComponent(item.version) }",
    "function scan() {",
    "  const id = props.instance.id",
    "  controlRequest.get('/api/refs/' + encodeURIComponent(id))",
    "  controlRequest.post(release(row) + '/review', {})",
    "  controlRequest.get(encodeURIComponent(id) + '/api/refs')",
    "  controlRequest.get('/api/refs/prefix-' + encodeURIComponent(id))",
    "  controlRequest.get('/api/refs/' + encodeURIComponent(item.path))",
    "  controlRequest.get('/api/refs/' + item.version)",
    "}",
  ].join('\n'))
  assert.deepEqual(sites.map(site => site.pathResolved), [true, true, false, false, false, false])
  assert.equal(sites[0].path, '/api/refs/{id}')
  assert.equal(sites[1].path, '/api/releases/{id}/{version}/review')
})

test('uses the known client root for complete encoded ID segments only', () => {
  const sites = collectRequestSites('src/catalog.ts', [
    "import { modelRequest, controlRequest } from './request'",
    "modelRequest.post('/instances/' + encodeURIComponent(row.id) + '/check', {})",
    "modelRequest.get('/instances/prefix-' + encodeURIComponent(row.id))",
    "controlRequest.get('/instances/' + encodeURIComponent(row.id))",
  ].join('\n'))
  assert.deepEqual(sites.map(site => site.pathResolved), [true, false, false])
  assert.equal(sites[0].path, '/model/instances/{id}/check')
})

test('request config verbs respect spreads and explicit overrides', () => {
  const sites = collectRequestSites('src/example.ts', `
    import { controlRequest } from './request'
    controlRequest.request({ ...base, method: 'get', url: '/api/known' })
    controlRequest.request({ method: 'post', url: '/api/unknown', ...base })
    controlRequest.request({ url: '/api/dynamic', method: chooseMethod() })
  `)
  assert.deepEqual(sites.map(site => [site.method, site.pathResolved]), [
    ['GET', true], ['UNKNOWN', false], ['UNKNOWN', true],
  ])
  assert.equal(sites[0].path, '/api/known')
})

test('employee portal transport stays separate from management memory', () => {
  const sites = collectRequestSites('ai-admin-front/src/api/memory.ts', `
    import { controlRequest } from './request'
    function portalMemoryTransport() { return controlRequest.get('/api/portal') }
    function management() { return controlRequest.get('/api/me/memories') }
  `)
  assert.deepEqual(sites.map(site => site.surface), ['employee-portal', 'admin-frontend'])
})
