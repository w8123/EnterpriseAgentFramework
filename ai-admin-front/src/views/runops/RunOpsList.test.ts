import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import RunOpsList from './RunOpsList.vue'

const api = vi.hoisted(() => ({ recent: vi.fn(), diagnostics: vi.fn() }))
vi.mock('@/api/runops', () => ({ getRecentRunOps: api.recent, getRunOpsDiagnostics: api.diagnostics }))
vi.mock('@/store/project', () => ({ useProjectStore: () => ({ projects: [{ projectCode: 'crm' }] }) }))
vi.mock('@/auth/platformSession', () => ({
  platformSessionUser: { value: { permissionGrants: [
    { permissionCode: 'runops:read', scopeType: 'PROJECT', scopeValue: 'crm' },
  ] } },
}))
vi.mock('vue-router', () => ({
  useRoute: () => ({ path: '/runops', query: { projectCode: 'crm', days: '14', keyword: '库存' } }),
  useRouter: () => ({}),
}))
vi.mock('@/components/ai-access/AiHandoffButton.vue', () => ({ default: {} }))

function mountPage() {
  return shallowMount(RunOpsList, {
    global: {
      stubs: {
        LiquidGlassPage: { template: '<div><slot/></div>' },
        LiquidGlassTable: { template: '<div><slot name="toolbar"/></div>' },
        PageHeader: { template: '<div><slot name="meta"/></div>' },
        MetricStrip: { props: ['items'], template: '<div><span class="metric" v-for="item in items" :key="item.key">{{ item.label }} {{ item.value }}</span></div>' },
        ElTable: true, ElTableColumn: true, ElOption: true, ElEmpty: true, ElTag: true, ElTooltip: true,
      },
      directives: { loading: {} },
    },
  })
}

describe('run center totals', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    api.recent.mockResolvedValue({ data: Array.from({ length: 100 }, () => ({ status: 'SUSPENDED', latencyMs: 3 })) })
  })

  it('uses the full filtered totals independently of the latest records and version samples', async () => {
    api.diagnostics.mockResolvedValue({ data: {
      failureClusters: [], versionComparisons: [{ runCount: 5, avgLatencyMs: 240 }],
      totals: { runs: 348, failed: 164, waitingApproval: 7, averageLatencyMs: 410 },
    } })
    const page = mountPage()
    await flushPromises()
    expect(api.recent).toHaveBeenCalledWith(expect.objectContaining({ projectCode: 'crm', days: 14, keyword: '库存', limit: 100 }))
    expect(api.diagnostics).toHaveBeenCalledWith(api.recent.mock.calls[0][0])
    expect(page.text()).toContain('共 348 条 · 列表展示最近 100 条')
    expect(page.findAll('.metric').map(node => node.text())).toEqual(['运行数 348', '失败数 164', '等待审批 7', '平均耗时 410ms'])
    page.unmount()
  })

  it('does not turn the sample into totals when an older service returns no aggregates', async () => {
    api.diagnostics.mockResolvedValue({ data: { failureClusters: [], versionComparisons: [] } })
    const page = mountPage()
    await flushPromises()
    expect(page.text()).toContain('列表展示 100 条 · 最多 100 条')
    expect(page.findAll('.metric').map(node => node.text())).toEqual(['运行数 —', '失败数 —', '等待审批 —', '平均耗时 —'])
    page.unmount()
  })
})
