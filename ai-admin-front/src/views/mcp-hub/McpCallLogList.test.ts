import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import McpCallLogList from './McpCallLogList.vue'

const mocks = vi.hoisted(() => ({
  getMcpCallLog: vi.fn(),
  listMcpCallLogs: vi.fn(),
  listMcpClients: vi.fn(),
  listMcpPublications: vi.fn(),
  push: vi.fn(),
  routeQuery: {} as Record<string, string>,
}))

vi.mock('@/api/mcp', () => ({
  getMcpCallLog: (...args: unknown[]) => mocks.getMcpCallLog(...args),
  listMcpCallLogs: (...args: unknown[]) => mocks.listMcpCallLogs(...args),
  listMcpClients: (...args: unknown[]) => mocks.listMcpClients(...args),
  listMcpPublications: (...args: unknown[]) => mocks.listMcpPublications(...args),
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: mocks.routeQuery }),
  useRouter: () => ({ push: mocks.push }),
}))

const wrappers: VueWrapper[] = []

function mountCallLogs() {
  const wrapper = mount(McpCallLogList, {
    global: {
      directives: {
        loading: {},
      },
      stubs: {
        MetricStrip: {
          props: ['items'],
          template: `
            <section class="metric-strip-stub">
              <article v-for="item in items" :key="item.key">
                <span>{{ item.label }}</span><strong>{{ item.value }}</strong><small>{{ item.hint }}</small>
              </article>
            </section>
          `,
        },
        AppDialog: {
          props: ['modelValue'],
          template: '<section v-if="modelValue" class="app-dialog-stub"><slot /></section>',
        },
        ElCard: {
          template: '<section class="el-card"><slot /></section>',
        },
        ElEmpty: true,
        ElInput: {
          props: ['modelValue', 'placeholder'],
          template: '<input :value="modelValue" :placeholder="placeholder" />',
        },
        ElSelect: {
          template: '<select><slot /></select>',
        },
        ElOption: {
          template: '<option />',
        },
        ElButton: {
          inheritAttrs: false,
          emits: ['click'],
          template: '<button v-bind="$attrs" @click="$emit(\'click\')"><slot /></button>',
        },
        ElTooltip: {
          template: '<span><slot /></span>',
        },
        ElCollapseTransition: {
          template: '<div><slot /></div>',
        },
        LiquidGlassNotice: {
          props: ['title'],
          template: '<div class="el-alert">{{ title }}</div>',
        },
        ElTable: {
          props: ['data'],
          template: '<div class="el-table-stub"><slot v-if="data.length" /><slot v-else name="empty" /></div>',
        },
        ElTableColumn: {
          template: '<div class="el-table-column-stub" />',
        },
        ElPagination: {
          template: '<div class="el-pagination-stub" />',
        },
        ElIcon: {
          template: '<i class="el-icon"><slot /></i>',
        },
        ElTag: {
          template: '<span class="el-tag"><slot /></span>',
        },
        ElDescriptions: {
          template: '<div class="el-descriptions"><slot /></div>',
        },
        ElDescriptionsItem: {
          template: '<div class="el-descriptions-item"><slot /></div>',
        },
      },
    },
  })
  wrappers.push(wrapper)
  return wrapper
}

describe('MCP 调用流水', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.listMcpPublications.mockResolvedValue({ data: { items: [], total: 0 } })
    mocks.listMcpClients.mockResolvedValue({ data: [] })
    mocks.routeQuery = {}
  })

  afterEach(() => {
    wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  })

  it('空数据时不展示零值指标，保留筛选和简洁空状态', async () => {
    mocks.listMcpCallLogs.mockResolvedValue({
      data: { items: [], total: 0, limit: 50, offset: 0 },
    })

    const wrapper = mountCallLogs()
    await flushPromises()

    expect(wrapper.find('.metric-strip-stub').exists()).toBe(false)
    expect(wrapper.get('.call-log-empty').text()).toContain('近 7 天暂无调用记录')
    expect(wrapper.find('.table-footer').exists()).toBe(false)
    expect(wrapper.find('.advanced-filters').exists()).toBe(false)
    expect(mocks.getMcpCallLog).not.toHaveBeenCalled()

    await wrapper.get('[aria-label="更多筛选"]').trigger('click')
    expect(wrapper.find('.advanced-filters').exists()).toBe(true)
  })

  it('根据当前页数据计算成功、失败和 P95，并在有结果时显示分页', async () => {
    mocks.listMcpCallLogs.mockResolvedValue({
      data: {
        total: 12,
        limit: 50,
        offset: 0,
        items: [
          { id: 1, success: true, latencyMs: 40 },
          { id: 2, success: false, latencyMs: 120 },
        ],
      },
    })

    const wrapper = mountCallLogs()
    await flushPromises()

    const metrics = wrapper.get('.metric-strip-stub').text()
    expect(metrics).toContain('匹配记录12')
    expect(metrics).toContain('当前页成功150%')
    expect(metrics).toContain('当前页失败1建议排查')
    expect(metrics).toContain('当前页 P95120 ms')
    expect(wrapper.get('.table-footer').text()).toContain('共 12 条')
  })

  it('从员工连接跳来时只看该连接的调用，可一键看全部', async () => {
    mocks.routeQuery = { connectionId: '5', days: '30' }
    mocks.listMcpCallLogs.mockResolvedValue({ data: { items: [], total: 0, limit: 50, offset: 0 } })

    const wrapper = mountCallLogs()
    await flushPromises()

    expect(mocks.listMcpCallLogs).toHaveBeenLastCalledWith(expect.objectContaining({ connectionId: 5, days: 30 }))
    expect(wrapper.text()).toContain('只看员工连接 #5 的调用')
  })

  it('从链接直接打开指定调用，正文已清理时仍能核对失败记录并跳转运行详情', async () => {
    mocks.routeQuery = { id: '27' }
    mocks.listMcpCallLogs.mockResolvedValue({ data: { items: [], total: 0, limit: 50, offset: 0 } })
    mocks.getMcpCallLog.mockResolvedValue({
      data: { id: 27, success: false, toolName: 'erp_query', traceId: 'trace-99', runId: 'run-99', requestBody: null, responseBody: null },
    })

    const wrapper = mountCallLogs()
    await flushPromises()

    expect(mocks.getMcpCallLog).toHaveBeenCalledExactlyOnceWith(27)
    const detail = wrapper.get('.app-dialog-stub').text()
    expect(detail).toContain('erp_query')
    expect(detail).toContain('失败')
    expect(detail).toContain('请求和响应正文未记录或已清理')

    const traceBtn = wrapper.findAll('.app-dialog-stub button').find((btn) => btn.text() === 'trace-99')
    expect(traceBtn).toBeDefined()
    await traceBtn!.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/runops/trace-99')
  })

  it('切换链接时忽略迟到的详情响应，返回列表时关闭详情', async () => {
    const routeQuery = reactive<Record<string, string>>({ id: '27' })
    mocks.routeQuery = routeQuery
    mocks.listMcpCallLogs.mockResolvedValue({ data: { items: [], total: 0, limit: 50, offset: 0 } })
    let finishFirstRequest: (result: { data: { id: number; toolName: string } }) => void = () => {}
    mocks.getMcpCallLog
      .mockReturnValueOnce(new Promise(resolve => { finishFirstRequest = resolve }))
      .mockResolvedValueOnce({ data: { id: 28, toolName: 'current_record' } })

    const wrapper = mountCallLogs()
    routeQuery.id = '28'
    await flushPromises()
    finishFirstRequest({ data: { id: 27, toolName: 'stale_record' } })
    await flushPromises()

    expect(wrapper.get('.app-dialog-stub').text()).toContain('current_record')
    expect(wrapper.text()).not.toContain('stale_record')

    delete routeQuery.id
    await flushPromises()
    expect(wrapper.find('.app-dialog-stub').exists()).toBe(false)
  })

  it.each([
    [403, '查看请求/响应正文需要 mcp-hub:payload:read 权限'],
    [404, '调用记录不存在'],
  ])('通过链接打开详情失败 %i 时显示对应原因', async (status, notice) => {
    mocks.routeQuery = { id: '27' }
    mocks.listMcpCallLogs.mockResolvedValue({ data: { items: [], total: 0, limit: 50, offset: 0 } })
    mocks.getMcpCallLog.mockRejectedValue({ response: { status } })

    const wrapper = mountCallLogs()
    await flushPromises()

    expect(wrapper.get('.app-dialog-stub').text()).toContain(notice)
  })
})
