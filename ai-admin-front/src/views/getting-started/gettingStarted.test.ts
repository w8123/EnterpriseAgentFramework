import { describe, expect, it, vi } from 'vitest'
import { buildGettingStartedProgress, loadGettingStartedFacts, type GettingStartedFacts } from './gettingStarted'
import type { ModelInstance } from '@/types/model'
import type { ScanProject } from '@/types/scanProject'
const { get, modelGet } = vi.hoisted(() => ({ get: vi.fn(), modelGet: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: { get }, modelRequest: { get: modelGet } }))

const model = (overrides: Partial<ModelInstance>) => ({ id: '1', name: 'DeepSeek', status: 'ACTIVE', modelType: 'LLM', ...overrides }) as ModelInstance
const shop = { id: 1, name: '芋道 ERP', projectCode: 'shop', projectKind: 'REGISTERED', sdkRegistrationStatus: 'REGISTERED' } as ScanProject
const publication = {
  publicationId: 7, publicationState: 'PUBLISHED', found: true, enabled: true, writeApprovalRequired: true,
  projectCode: 'shop', projectId: 1, toolCount: 3, hiddenToolCount: 1, displayName: '员工工具',
} as const

const empty: GettingStartedFacts = { models: [], projects: [], project: null, accepted: 0, publication: null, activeEmployeeConnections: 0 }
const ready: GettingStartedFacts = {
  models: [model({})], projects: [shop], project: shop, accepted: 1, publication, activeEmployeeConnections: 2,
}

describe('buildGettingStartedProgress', () => {
  it('points a fresh installation at connecting a model first', () => {
    const progress = buildGettingStartedProgress(empty)
    expect(progress.steps.map((step) => step.state)).toEqual(['next', 'todo', 'todo', 'todo', 'todo'])
    expect(progress.nextStep?.key).toBe('model')
    expect(progress.doneCount).toBe(0)
  })

  it('only counts active chat models, not embeddings or disabled ones', () => {
    const progress = buildGettingStartedProgress({
      ...empty,
      models: [model({ modelType: 'EMBEDDING' }), model({ status: 'DISABLED' }), model({ capabilityMode: 'DECISION' })],
    })
    expect(progress.steps[0].state).toBe('next')
  })

  it('moves the next step forward and summarises finished ones', () => {
    const progress = buildGettingStartedProgress({
      ...empty,
      models: [model({ name: 'DeepSeek V4' })],
      projects: [shop], project: shop, accepted: 3, publication: { ...publication, publicationState: 'DRAFT' },
    })
    expect(progress.steps.map((step) => step.state)).toEqual(['done', 'done', 'done', 'next', 'todo'])
    expect(progress.steps[0].summary).toBe('已有 1 个可用模型：DeepSeek V4')
    expect(progress.steps[1].summary).toBe('芋道 ERP 的 SDK 已注册')
    expect(progress.steps[2].summary).toBe('芋道 ERP 已接纳 3 项能力')
    expect(progress.nextStep?.actionPath).toBe('/mcp-hub/publications')
  })

  it('marks steps it cannot read as unknown without blocking the others', () => {
    const progress = buildGettingStartedProgress({ ...empty, models: null })
    expect(progress.steps[0].state).toBe('unknown')
    expect(progress.nextStep?.key).toBe('system')
  })

  it.each(['REGISTERED', 'HYBRID'] as const)('does not infer SDK registration from %s', projectKind => {
    const project = { ...shop, projectKind, sdkRegistrationStatus: null, registryStatusSummary: projectKind }
    const progress = buildGettingStartedProgress({ ...ready, projects: [project], project })
    expect(progress.steps[1].state).toBe('unknown')
    expect(progress.allDone).toBe(false)
  })

  it('is all done once an employee is connected', () => {
    const progress = buildGettingStartedProgress(ready)
    expect(progress.allDone).toBe(true)
    expect(progress.nextStep).toBeNull()
    expect(progress.steps[4].summary).toBe('2 个有效员工连接')
  })

  it('does not stitch unrelated publications or hidden, disabled tools into a completed route', () => {
    for (const changes of [{ projectCode: 'other' }, { projectId: 2 }, { enabled: false }, { hiddenToolCount: 3 }, { hiddenToolCount: -1 }, { hiddenToolCount: 4 }]) {
      expect(buildGettingStartedProgress({ ...ready, publication: { ...publication, ...changes } }).allDone).toBe(false)
    }
    expect(buildGettingStartedProgress({ ...ready, accepted: null, publication: null }).nextStep).toBeNull()
    expect(buildGettingStartedProgress({ ...ready, activeEmployeeConnections: 0 }).nextStep?.actionLabel).toBe('查看员工连接')
  })

  it('uses the chosen system for both MCP reads and accepts a pure HTTP project without a model', async () => {
    const httpProject = { ...shop, projectKind: 'SCAN', sdkRegistrationStatus: null }
    const data: Record<string, unknown> = {
      '/api/scan-projects': [{ ...shop, id: 2, projectCode: 'other' }, httpProject],
      '/api/registry/projects/shop/business-resources': { projectId: 1, projectCode: 'shop',
        resources: [{ subjectType: 'HTTP_API', status: 'ACCEPTED' }] },
      '/api/mcp/employee-access/by-project': publication,
      '/api/mcp/employee-connections': { total: 1, items: [{ state: 'ACTIVE', systems: [{ projectCode: 'shop' }] }] },
    }
    get.mockImplementation(async (url: string) => ({ data: data[url] }))
    const setup = async () => buildGettingStartedProgress(await loadGettingStartedFacts('shop', 'tools'), 'tools')
    expect((await setup()).allDone).toBe(true)
    expect((await setup()).steps[0].summary).toContain('已建立 HTTP 项目')
    expect(modelGet).not.toHaveBeenCalled()
    for (const [url, config] of get.mock.calls.filter(([url]) => url.includes('/mcp/'))) {
      expect(config.params.projectCode, url).toBe('shop')
    }
    data['/api/mcp/employee-connections'] = { total: 1, items: [{ state: 'ACTIVE', systems: [{ projectCode: 'else' }] }] }
    expect((await setup()).allDone).toBe(false)
    data['/api/scan-projects'] = [{ ...shop, sdkRegistrationStatus: 'PENDING' }]
    data['/api/registry/projects/shop/business-resources'] = { projectId: 1, projectCode: 'shop', resources: [] }
    expect((await setup()).nextStep?.key).toBe('system')
    data['/api/scan-projects'] = { items: [shop] }
    expect((await loadGettingStartedFacts('shop', 'tools')).projects).toBeNull()
  })

  it('lets a registered project move to resource setup without any accepted method or HTTP API', () => {
    const facts = { ...ready, accepted: 0, publication: null, activeEmployeeConnections: 0 }
    const progress = buildGettingStartedProgress(facts, 'tools')
    expect(progress.steps.map(item => item.key)).toEqual(['system', 'resources', 'publish', 'employee'])
    expect(progress.steps[0]).toMatchObject({ state: 'done', actionPath: '/registry/projects/shop/sdk-access' })
    expect(progress.nextStep).toMatchObject({ key: 'resources', actionPath: '/registry/projects/shop/resources' })
    expect(buildGettingStartedProgress({ ...facts, accepted: null }).steps[1].state).toBe('done')
    const pending = { ...shop, sdkRegistrationStatus: 'PENDING' as const }
    expect(buildGettingStartedProgress({ ...ready, project: pending, projects: [pending] }).nextStep?.key).toBe('system')
    const http = { ...shop, projectKind: 'SCAN' as const, sdkRegistrationStatus: null }
    expect(buildGettingStartedProgress({ ...ready, project: http, projects: [http] }, 'embed').nextStep?.key).toBe('system')
  })

  it('keeps host verification explicit and skips employee keys on an embedded assistant route', async () => {
    get.mockClear()
    modelGet.mockResolvedValue({ data: [model({})] })
    get.mockResolvedValue({ data: [shop] })
    const facts = await loadGettingStartedFacts('shop', 'embed')
    expect(get.mock.calls.map(([url]) => url)).toEqual(['/api/scan-projects'])
    const steps = buildGettingStartedProgress(facts, 'embed')
    expect(steps.nextStep?.actionPath).toBe('/agent')
    expect(steps.steps.map(s => s.key)).toEqual(['model', 'system', 'employee'])
  })
})
