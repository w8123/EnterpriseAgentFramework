import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AiCodingTask, ManagedExecutionProgressEvent } from '@/types/aiCodingTask'
import Panel from './AiCodingManagedExecutionPanel.vue'

const api = vi.hoisted(() => ({
  download: vi.fn(), session: { value: 'first' },
  read: vi.fn(), start: vi.fn(), decide: vi.fn(), stream: vi.fn(), confirm: vi.fn(),
  messages: { info: vi.fn(), success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  api.session = ref('first')
  return { platformSessionId: api.session }
})
vi.mock('@/api/aiCodingTasks', () => ({
  getManagedAiCodingExecution: api.read, startManagedAiCodingExecution: api.start,
  resolveManagedAiCodingApproval: api.decide, streamManagedAiCodingExecution: api.stream,
  downloadManagedAiCodingArtifact: api.download,
}))
vi.mock('element-plus', () => ({ ElMessageBox: { confirm: api.confirm }, ElMessage: api.messages }))
vi.mock('@/components/common/liquid-glass', () => ({ LiquidGlassNotice: { template: '<aside />' } }))

enableAutoUnmount(afterEach)
const task = { taskId: 't1', executionMode: 'MANAGED_SANDBOX', managedExecutionId: 'run1' } as AiCodingTask
function detail(status = 'WAITING_USER', id = 'one', seq = 1) {
  return { data: {
    task,
    execution: {
      executionId: 'run1', status: 'WAITING_APPROVAL', lastEventSequence: seq, maxWallTimeSeconds: 95,
      approvalTimeoutSeconds: 120, pendingInteractionId: id, pendingApprovalRequestId: 'request-' + id,
    },
    approval: {
      executionId: 'run1', interactionId: id, approvalRequestId: 'request-' + id, status,
      expiresAt: '2028-03-03T16:10:20.12345', uiRequest: { approvalKind: 'COMMAND', command: ['check', id] },
    },
  } }
}
let notify: (snapshot: Partial<ManagedExecutionProgressEvent>) => void
beforeEach(() => {
  vi.resetAllMocks()
  api.stream.mockImplementation((_taskId, callback) => {
    notify = callback
    return new Promise(() => {})
  })
  api.read.mockResolvedValue(detail())
  api.confirm.mockResolvedValue('confirm')
})

async function panel(readOnly = false) {
  const wrapper = mount(Panel, {
    props: { task, readOnly },
    global: {
      directives: { loading: () => {} },
      stubs: {
        'el-button': { template: '<button><slot /></button>' },
        'el-tag': { template: '<span><slot /></span>' },
        'el-icon': true,
      },
    },
  })
  await flushPromises()
  return wrapper
}

describe('托管执行器证据隔离', () => {
  const record = { artifactId: 'same-id', artifactType: 'LOG', sha256: 'abc', sizeBytes: 12 }
  beforeEach(() => {
    const current = detail()
    api.read.mockResolvedValue({ data: { ...current.data, artifacts: [record] } })
  })

  it('切换会话后丢弃旧会话已经下载但尚未解码的预览', async () => {
    let finish!: (text: string) => void
    const text = vi.fn(() => new Promise<string>(resolve => { finish = resolve }))
    api.download.mockResolvedValueOnce({ data: { size: 12, text } })
    const wrapper = await panel()
    await wrapper.get('.managed-artifacts button').trigger('click')
    await flushPromises()
    expect(text).toHaveBeenCalledOnce()
    api.session.value = 'next'
    await flushPromises()
    finish('上个会话的内容')
    await flushPromises()
    expect(wrapper.find('.managed-artifact-preview').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('上个会话的内容')
  })

  it('切换任务后迟到的 Blob 不再下载，也不释放当前任务的忙状态', async () => {
    let finish!: (value: { data: Blob }) => void
    api.download.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
      .mockReturnValueOnce(new Promise(() => {}))
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    try {
      const wrapper = await panel()
      await wrapper.findAll('.managed-artifacts button')[1].trigger('click')
      const next = { ...task, taskId: 'next' }
      api.read.mockResolvedValueOnce({ data: { ...detail().data, task: next, artifacts: [record] } })
      await wrapper.setProps({ task: next })
      await flushPromises()
      await wrapper.get('.managed-artifacts button').trigger('click')
      expect(api.download).toHaveBeenCalledTimes(2)
      finish({ data: new Blob(['old']) })
      await flushPromises()
      expect(click).not.toHaveBeenCalled()
      expect(api.messages.error).not.toHaveBeenCalled()
      expect(wrapper.get('.managed-artifacts button').attributes('disabled')).toBeDefined()
    } finally {
      click.mockRestore()
    }
  })
})

describe('托管执行器人工审批', () => {
  it('展示原任务的执行时限和显式单次审批时限，签收决定后由原任务继续', async () => {
    const wrapper = await panel()
    expect(wrapper.text()).toContain('执行时限1 分 35 秒')
    expect(wrapper.text()).toContain('单次审批最长 2 分钟')
    expect(wrapper.text()).toContain('本次截止时间 2028-03-03 16:10:20')
    expect(wrapper.text()).toContain('等待审批不占用执行时长')
    await wrapper.setProps({ task: { ...task } })
    expect(api.read).toHaveBeenCalledTimes(1)
    api.decide.mockResolvedValue(detail('RESUMING'))
    await wrapper.get('.managed-approval button:last-child').trigger('click')
    await flushPromises()
    expect(api.decide).toHaveBeenCalledWith('t1', 'one', { decision: 'APPROVE', idempotencyKey: 'one:approve' })
    expect(wrapper.text()).toContain('已提交决定，等待执行器接收')
    expect(wrapper.find('.managed-approval footer').exists()).toBe(false)
    const running = detail('RESUMING', 'one', 2)
    running.data.execution.status = 'RUNNING'
    api.read.mockResolvedValue(running)
    notify({ executionId: 'run1', status: 'RUNNING', lastEventSequence: 2 })
    await flushPromises()
    expect(wrapper.text()).toContain('执行中')
    expect(wrapper.find('.managed-approval').exists()).toBe(false)
    expect(api.start).not.toHaveBeenCalled()
  })

  it('确认期间收到下一条申请时不会把决定提交给新申请', async () => {
    const wrapper = await panel()
    let confirm!: (result: string) => void
    api.confirm.mockReturnValueOnce(new Promise<string>((resolve) => { confirm = resolve }))
    await wrapper.get('.managed-approval button:last-child').trigger('click')
    api.read.mockResolvedValue(detail('WAITING_USER', 'two', 2))
    notify({ executionId: 'run1', status: 'WAITING_APPROVAL', pendingInteractionId: 'two', lastEventSequence: 2 })
    await flushPromises()
    expect(wrapper.text()).toContain('check two')
    confirm('confirm')
    await flushPromises()
    expect(api.decide).not.toHaveBeenCalled()
    expect(api.messages.warning).toHaveBeenCalled()
  })

  it('服务端在批准时回读到已过期，界面不再提供提交也不误报批准', async () => {
    const wrapper = await panel()
    api.decide.mockResolvedValue(detail('EXPIRED'))
    await wrapper.get('.managed-approval button:last-child').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('审批已过期')
    expect(wrapper.find('.managed-approval footer').exists()).toBe(false)
    expect(api.messages.success).not.toHaveBeenCalled()
    expect(api.messages.warning).toHaveBeenCalledWith(expect.stringContaining('已过期'))
  })

  it('从后台回来自动刷新原审批状态，已提交的申请不可重复决定', async () => {
    const wrapper = await panel()
    api.read.mockResolvedValue(detail('RESUMING'))
    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()
    expect(api.read).toHaveBeenCalledTimes(2)
    expect(wrapper.find('.managed-approval footer').exists()).toBe(false)
    expect(api.start).not.toHaveBeenCalled()
  })

  it('只读用户只能核对当前申请', async () => {
    const wrapper = await panel(true)
    expect(wrapper.text()).toContain('check one')
    expect(wrapper.find('.managed-approval footer').exists()).toBe(false)
  })
})
