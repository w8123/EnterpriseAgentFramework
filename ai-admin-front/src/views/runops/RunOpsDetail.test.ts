import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElDropdown, ElTooltip } from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import AiHandoffDialog from '@/components/ai-access/AiHandoffDialog.vue'
import RunOpsDetail from './RunOpsDetail.vue'
import type { RunDetail, RunSummary } from '@/types/runops'

const api = vi.hoisted(() => ({
  getRunOpsDetail: vi.fn(),
  compareRunOpsTrace: vi.fn(),
  createTraceWorkflowCandidateTask: vi.fn(),
  getTraceWorkflowCandidateEligibility: vi.fn(),
  replayRunOpsTrace: vi.fn(),
  issueAiCodingHandoff: vi.fn(),
}))

vi.mock('@/api/runops', () => api)
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { traceId: 'owned-completed-run' }, query: {} }),
  useRouter: () => ({ push: vi.fn() }),
}))
vi.mock('@/api/aiCodingTasks', () => ({ issueAiCodingHandoff: api.issueAiCodingHandoff }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionUser: ref({ permissionGrants: [{ permissionCode: 'runops:operate', scopeType: 'PROJECT', scopeValue: 'replay-project' }] }) }
})
vi.mock('@/composables/useAiCodingTask', async () => {
  const { ref } = await import('vue')
  return { useAiCodingTask: () => ({ selectedTaskDetail: ref(null), reset: vi.fn() }) }
})

function mountDetail(extraStubs: Record<string, unknown> = {}) {
  return mount(RunOpsDetail, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        WorkbenchPage: { template: '<main><slot /></main>' },
        PageHeader: { template: '<header><slot name="actions" /></header>' },
        AppDialog: true,
        AppDrawer: true,
        AiCodingTaskDetailPanel: true,
        RunOpsInvestigationWorkbench: true,
        ...extraStubs,
      },
    },
  })
}

describe('RunOps read-only refresh keyboard behavior', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    api.getRunOpsDetail.mockResolvedValue({ data: { summary: null, spans: [], toolCalls: [] } })
  })

  it('重放要求新输入，只提交输入和可选会话，不提交原用户或自定义角色', async () => {
    const summary = { traceId: 'owned-completed-run', runType: 'AGENT', entryType: 'EMBED',
      projectCode: 'replay-project', agentId: 'app', agentConfigVersionId: 10, status: 'COMPLETED', userId: 'old-user' }
    api.getRunOpsDetail.mockResolvedValue({ data: { summary, guardDecisions: [], repairHints: [], toolCalls: [], spans: [] } })
    api.replayRunOpsTrace.mockResolvedValue({ data: { replayTraceId: 'new-run' } })
    const wrapper = mountDetail()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as {
        replayForm: Record<string, unknown>; openReplayDialog(): void; replayTrace(): Promise<void>
      }
      vm.openReplayDialog()
      expect(vm.replayForm).not.toHaveProperty('userId')
      Object.assign(vm.replayForm, { userId: 'old-user', roles: ['admin'], messageOverride: ' ' })
      await vm.replayTrace()
      expect(api.replayRunOpsTrace).not.toHaveBeenCalled()
      Object.assign(vm.replayForm, { messageOverride: ' 新输入 ', sessionId: ' test-session ' })
      await vm.replayTrace()
      expect(api.replayRunOpsTrace).toHaveBeenCalledWith('owned-completed-run', { messageOverride: '新输入', sessionId: 'test-session' })
    } finally { wrapper.unmount() }
  })

  it('按流程显示执行与调整，不重复首条，不输出决策参数或不可信原因', async () => {
    const run = { mode: 'SMART', routing: 'REQUIRED', workflowVersionId: 8, toolName: 'orders', extraCalls: 1,
      decisions: [
        { nodeId: 'find', action: 'ADJUST', accepted: true, reason: 'APPLIED', arguments: { token: 'private' } },
        { nodeId: 'find', action: 'SKIP', accepted: false, reason: 'DENIED' },
        { nodeId: 'check', action: 'RETRY', accepted: false, reason: 'do-not-display' },
      ], suggestions: ['核对检索条件'] }
    const summary: RunSummary = { traceId: 'owned-completed-run', runType: 'AGENT', entryType: 'EMBED',
      runtimeType: 'AGENT', status: 'COMPLETED', metadata: { sop: run, sopRuns: [run, null, {
        mode: 'SUPERVISED', workflowId: 'audit', issues: ['未查到订单'],
      }] } }
    api.getRunOpsDetail.mockResolvedValue({ data: { summary, guardDecisions: [], repairHints: [], toolCalls: [], spans: [] } })
    const wrapper = mountDetail()
    await flushPromises()
    const section = wrapper.get('.sop-runs')
    expect(section.findAll('details')).toHaveLength(2)
    expect(section.text()).toContain('智能执行')
    expect(section.text()).toContain('必须使用')
    expect(section.text()).toContain('调整输入')
    expect(section.text()).toContain('未采纳 · 超出允许范围')
    expect(section.text()).toContain('核对检索条件')
    expect(section.text()).toContain('未查到订单')
    expect(section.html()).not.toContain('private')
    expect(section.html()).not.toContain('do-not-display')
    wrapper.unmount()
  })

  it('摘要尚未生成时从流程复核事件显示补查结果和计量，不读取普通节点元数据', async () => {
    const metadata = { mode: 'SMART', workflowId: 'stock', toolName: 'check_stock', usage: { inputTokens: 1234 },
      decisions: [{ nodeId: 'stock', action: 'READ', accepted: true, reason: 'READ_COMPLETED' },
        { nodeId: 'stock', action: 'RETRY', accepted: true, reason: 'OBSERVED' }] }
    api.getRunOpsDetail.mockResolvedValue({ data: {
      summary: { traceId: 'owned-completed-run', runType: 'AGENT', entryType: 'EMBED', status: 'RUNNING' },
      guardDecisions: [], repairHints: [], toolCalls: [], spans: [
        { id: 1, spanType: 'WORKFLOW_NODE', metadata: { ...metadata, toolName: 'untrusted' } },
        { id: 2, spanType: 'SOP_REVIEW', metadata },
      ],
    } })
    const wrapper = mountDetail()
    await flushPromises()
    const section = wrapper.get('.sop-runs')
    expect(section.text()).toContain('输入 Token 1,234')
    expect(section.text()).toContain('查询已完成')
    expect(section.text()).toContain('流程实际发生')
    expect(section.text()).not.toContain('untrusted')
    wrapper.unmount()
  })

  it('leaves activation to the actual button while retaining its tooltip and read-only refresh', async () => {
    const wrapper = mountDetail()
    try {
      await flushPromises()
      const tooltip = wrapper.findAllComponents(ElTooltip)
        .find(item => item.props('content') === '刷新运行详情')!
      expect(tooltip.props('triggerKeys')).toEqual([])
      const button = wrapper.get('button[aria-label="刷新运行详情"]')
      expect(button.attributes('disabled')).toBeUndefined()
      await button.trigger('click')
      await flushPromises()
      expect(api.getRunOpsDetail).toHaveBeenCalledTimes(2)
      expect(api.getRunOpsDetail).toHaveBeenLastCalledWith('owned-completed-run')
      expect(api.replayRunOpsTrace).not.toHaveBeenCalled()
      expect(api.createTraceWorkflowCandidateTask).not.toHaveBeenCalled()
    } finally {
      wrapper.unmount()
    }
  })

  it.each([['Enter', 'Enter'], [' ', 'Space']])('does not cancel the button default for %s', async (key, code) => {
    const wrapper = mountDetail()
    try {
      await flushPromises()
      const button = wrapper.get('button[aria-label="刷新运行详情"]')
      const event = new KeyboardEvent('keydown', { key, code, bubbles: true, cancelable: true })
      button.element.dispatchEvent(event)
      expect(event.defaultPrevented).toBe(false)
      // Happy DOM does not synthesize native button clicks. The real browser
      // acceptance separately proves keyboard activation issues one GET.
      expect(api.replayRunOpsTrace).not.toHaveBeenCalled()
      expect(api.createTraceWorkflowCandidateTask).not.toHaveBeenCalled()
    } finally {
      wrapper.unmount()
    }
  })

  it('enriches the generic Console root conclusion with safe TLS facts without changing UNKNOWN or issuing a call', async () => {
    const summary: RunSummary = { traceId: 'owned-completed-run', runType: 'CONSOLE_HTTP_API', entryType: 'CONSOLE',
      runtimeType: 'HTTP_API', status: 'FAILED', errorCode: 'HTTP_API_DISPATCH_UNKNOWN', toolCallCount: 1,
      errorMessage: '[rejected:HTTP_API_DISPATCH_UNKNOWN] [transport:code=RUNTIME_HTTP_TLS_FAILED;exceptionClass=SSLHandshakeException;elapsedMs=5008]' }
    const detail: RunDetail = { summary, guardDecisions: [], repairHints: [], toolCalls: [],
      spans: [{ id: 1, spanId: 'console-root', spanType: 'CONSOLE_CAPABILITY', runtimeType: 'HTTP_API',
        status: 'ERROR', errorCode: 'HTTP_API_DISPATCH_UNKNOWN', errorMessage: '[rejected:HTTP_API_DISPATCH_UNKNOWN]' }] }
    api.getRunOpsDetail.mockResolvedValue({ data: detail })
    const wrapper = mountDetail()
    try {
      await flushPromises()
      expect(wrapper.find('.run-conclusion-copy p').text()).toContain('TLS 握手失败')
      expect(wrapper.find('.run-conclusion-copy p').text()).toContain('结果仍未确认（UNKNOWN）')
      expect(wrapper.find('.run-conclusion-copy p').text()).toContain('不能证明请求未送达')
      expect(api.getRunOpsDetail).toHaveBeenCalledTimes(1)
      expect(api.replayRunOpsTrace).not.toHaveBeenCalled()
      expect(api.createTraceWorkflowCandidateTask).not.toHaveBeenCalled()
    } finally { wrapper.unmount() }
  })

  it.each([false, true])('keeps old or unsafe Console root diagnostics generic: unsafe=%s', async unsafe => {
    const summary: RunSummary = { traceId: 'owned-completed-run', runType: 'CONSOLE_HTTP_API', entryType: 'CONSOLE',
      runtimeType: 'HTTP_API', status: 'FAILED', errorCode: 'HTTP_API_DISPATCH_UNKNOWN',
      errorMessage: unsafe ? '[rejected:HTTP_API_DISPATCH_UNKNOWN] transport https://secret.invalid/?token=value'
        : '[rejected:HTTP_API_DISPATCH_UNKNOWN]' }
    api.getRunOpsDetail.mockResolvedValue({ data: { summary, guardDecisions: [], repairHints: [], toolCalls: [],
      spans: [{ id: 1, spanType: 'CONSOLE_CAPABILITY', runtimeType: 'HTTP_API', status: 'ERROR',
        errorCode: 'HTTP_API_DISPATCH_UNKNOWN', errorMessage: '[rejected:HTTP_API_DISPATCH_UNKNOWN]' }] } })
    const wrapper = mountDetail()
    try {
      await flushPromises()
      const message = wrapper.find('.run-conclusion-copy p').text()
      expect(message).toBe('[rejected:HTTP_API_DISPATCH_UNKNOWN]')
      expect(message).not.toContain('secret.invalid')
      expect(message).not.toContain('TLS')
    } finally { wrapper.unmount() }
  })

  it('preserves the more specific deepest child failure ahead of the safe Console root', async () => {
    const summary: RunSummary = { traceId: 'owned-completed-run', runType: 'CONSOLE_HTTP_API', entryType: 'CONSOLE',
      runtimeType: 'HTTP_API', status: 'FAILED', errorCode: 'HTTP_API_DISPATCH_UNKNOWN',
      errorMessage: '[rejected:HTTP_API_DISPATCH_UNKNOWN] [transport:code=RUNTIME_HTTP_TLS_FAILED;exceptionClass=SSLHandshakeException;elapsedMs=5008]' }
    api.getRunOpsDetail.mockResolvedValue({ data: { summary, guardDecisions: [], repairHints: [], toolCalls: [],
      spans: [
        { id: 1, spanId: 'root', spanType: 'CONSOLE_CAPABILITY', runtimeType: 'HTTP_API', status: 'ERROR',
          errorCode: 'HTTP_API_DISPATCH_UNKNOWN', errorMessage: '[rejected:HTTP_API_DISPATCH_UNKNOWN]' },
        { id: 2, spanId: 'child', parentSpanId: 'root', spanType: 'WORKFLOW_NODE', runtimeType: 'TOOL',
          status: 'ERROR', errorCode: 'SPECIFIC_CHILD', errorMessage: '具体子节点失败' },
      ] } })
    const wrapper = mountDetail()
    try {
      await flushPromises()
      expect(wrapper.find('.run-conclusion-copy p').text()).toBe('具体子节点失败')
      expect(wrapper.find('.run-conclusion-copy p').text()).not.toContain('TLS')
    } finally { wrapper.unmount() }
  })

  it('includes run-diagnose AiHandoffButton in header and opens AiHandoffDialog directly for candidate tasks without nested AiHandoffButton', async () => {
    const summary: RunSummary = {
      traceId: 'owned-completed-run',
      projectCode: 'orders',
      runType: 'AGENT',
      entryType: 'DEBUG',
      status: 'COMPLETED',
    }
    api.getRunOpsDetail.mockResolvedValue({ data: { summary, guardDecisions: [], repairHints: [], toolCalls: [], spans: [] } })
    api.getTraceWorkflowCandidateEligibility.mockResolvedValue({
      data: {
        eligible: true,
        traceId: 'owned-completed-run',
        sourceWorkflowId: 'wf-1',
        sourceWorkflowVersion: 'v1',
        evidence: ['trace completed'],
        blockers: [],
      },
    })
    api.createTraceWorkflowCandidateTask.mockResolvedValue({
      data: { created: true, task: { taskId: 'task-42' } },
    })
    api.issueAiCodingHandoff.mockResolvedValue({
      data: { taskId: 'task-42', activationCode: 'claim-99' },
    })

    const wrapper = mountDetail({
      AppDialog: {
        props: ['modelValue', 'title'],
        template: '<div v-if="modelValue" class="app-dialog-stub" :data-title="title"><slot /><slot name="footer" /></div>',
      },
      AiHandoffPanel: {
        props: ['active', 'scenario', 'context'],
        template: '<div class="ai-handoff-panel-stub"><slot name="notice" /><slot name="fallback" /></div>',
      },
    })
    try {
      await flushPromises()
      const headerHandoff = wrapper.getComponent(AiHandoffButton)
      expect(headerHandoff.props('scenario')).toBe('run-diagnose')
      expect(headerHandoff.props('context')).toEqual({
        projectCode: 'orders',
        traceId: 'owned-completed-run',
      })

      wrapper.findComponent(ElDropdown).vm.$emit('command', 'candidate')
      await flushPromises()
      const createButton = wrapper.findAll('.app-dialog-stub button')
        .find(button => button.text().trim() === '创建 AI Coding 任务')
      expect(createButton).toBeDefined()
      await createButton!.trigger('click')
      await flushPromises()

      expect(api.createTraceWorkflowCandidateTask).toHaveBeenCalledWith('owned-completed-run', { executorProvider: 'CODEX' })
      expect(api.issueAiCodingHandoff).toHaveBeenCalledWith('task-42')

      const handoffDialog = wrapper.findAllComponents(AiHandoffDialog)
        .find(dialog => dialog.props('scenario') === 'ai-coding-task')
      expect(handoffDialog).toBeDefined()
      expect(handoffDialog!.props('modelValue')).toBe(true)
      expect(handoffDialog!.props('context')).toEqual({
        taskId: 'task-42',
        claimCode: 'claim-99',
      })
      expect(handoffDialog!.findAllComponents(AiHandoffButton)).toHaveLength(0)
      expect(handoffDialog!.text()).toContain('使用平台 AI 连接领取候选任务')
      expect(handoffDialog!.text()).toContain('关闭')
      expect(handoffDialog!.text()).toContain('查看任务闭环')
    } finally {
      wrapper.unmount()
    }
  })
})
