import { beforeEach, afterEach, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import McpEmployeeAccessPanel from './McpEmployeeAccessPanel.vue'
import McpPublicationDetail from './McpPublicationDetail.vue'

const api = vi.hoisted(() => ({
  binding: vi.fn(), save: vi.fn(), projects: vi.fn(), detail: vi.fn(), publish: vi.fn(), check: vi.fn(),
  workflows: vi.fn(), http: vi.fn(),
}))
vi.mock('@/api/mcp', () => ({
  getMcpEmployeeAccess: api.binding, saveMcpEmployeeAccess: api.save,
  getMcpPublication: api.detail, publishMcpPublication: api.publish, precheckMcpPublication: api.check,
}))
vi.mock('@/api/scanProject', () => ({ getScanProjects: api.projects }))
vi.mock('@/api/workflow', () => ({ listWorkflows: api.workflows }))
vi.mock('@/api/tool', () => ({ listAllTools: async () => [] }))
vi.mock('@/api/httpApi', () => ({ listHttpApis: api.http }))
vi.mock('@/auth/usePlatformCan', () => ({ usePlatformCan: () => ({ can: () => true }) }))
vi.mock('vue-router', () => ({ useRouter: () => ({}), useRoute: () => ({ params: { id: '1' }, query: {} }) }))

const saved = { publicationId: 1, projectCode: 'shop', projectId: 7, writeApprovalRequired: true, enabled: true }
const detail = { publication: { id: 1, state: 'DRAFT', name: '服务' }, items: [{ enabled: true, alias: 'read' }],
  revisions: [], clients: [], availableToolNames: [] }
const global = {
  plugins: [ElementPlus], renderStubDefaultSlot: true,
  stubs: {
    LiquidGlassButton: { template: '<button><slot/></button>' },
    AppDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /></section>' },
    ElOption: { props: ['label'], template: '<span class="option">{{ label }}</span>' },
    ElTable: { template: '<div />' },
    LiquidGlassTable: { template: '<div />' },
  },
}
beforeEach(() => {
  vi.resetAllMocks()
  api.binding.mockResolvedValue({ data: saved })
  api.save.mockResolvedValue({ data: saved })
  api.projects.mockResolvedValue({ data: [{ id: 7, projectCode: 'shop' }, { id: 9, projectCode: 'mall' }] })
  api.detail.mockImplementation(async () => ({ data: { ...detail } }))
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
  vi.spyOn(ElMessage, 'error').mockImplementation(() => ({ close: vi.fn() }))
  vi.spyOn(ElMessage, 'success').mockImplementation(() => ({ close: vi.fn() }))
})
afterEach(() => vi.restoreAllMocks())

it('keeps the verified project ID when the directory is unavailable', async () => {
  api.projects.mockRejectedValueOnce(new Error('unavailable'))
  const view = shallowMount(McpEmployeeAccessPanel, { props: { publicationId: 1, published: true }, global })
  await flushPromises()
  await view.get('.employee-access__actions button').trigger('click')
  expect(api.save).toHaveBeenCalledWith(1, expect.objectContaining({ projectCode: 'shop', projectId: 7 }))
  view.unmount()
})

it('blocks a conflicting project ID for the existing code', async () => {
  api.projects.mockResolvedValueOnce({ data: [{ id: 10, projectCode: 'shop' }] })
  const view = shallowMount(McpEmployeeAccessPanel, { props: { publicationId: 1, published: true }, global })
  await flushPromises()
  expect(view.get('.employee-access__actions button').attributes('disabled')).toBeDefined()
  expect(api.save).not.toHaveBeenCalled()
  view.unmount()
})

async function publication() {
  const view = shallowMount(McpPublicationDetail, { global })
  await flushPromises()
  return { view, click: (label: string) => view.findAll('button').find(button => button.text() === label)!.trigger('click') }
}

it.each(['MCP_IRREVERSIBLE_ACKNOWLEDGEMENT_REQUIRED', 'FORBIDDEN'])('uses only the explicit acknowledgment code %s', async code => {
  api.publish.mockRejectedValueOnce({ response: { data: { code, detail: '不可逆操作' } } }).mockResolvedValueOnce({ data: detail })
  const { view, click } = await publication()
  await click('发布')
  await flushPromises()
  const count = code === 'FORBIDDEN' ? 1 : 2
  expect(ElMessageBox.confirm).toHaveBeenCalledTimes(count)
  expect(api.publish).toHaveBeenCalledTimes(count)
  if (count === 2) expect(api.publish).toHaveBeenLastCalledWith(1, { irreversibleAcknowledged: true })
  view.unmount()
})

it('ignores a delayed precheck result after refreshing the draft', async () => {
  let finish!: () => void
  api.check.mockImplementationOnce(() => new Promise(resolve => { finish = () => resolve({ data: { ok: true, riskSummary: {} } }) }))
  const { view, click } = await publication()
  await click('预检')
  await view.get('[aria-label="刷新发布详情"]').trigger('click')
  await flushPromises()
  finish()
  await flushPromises()
  expect(api.detail).toHaveBeenCalledTimes(2)
  expect(ElMessage.success).not.toHaveBeenCalled()
  expect(view.text()).not.toContain('预检报告')
  view.unmount()
})

it('limits the selector to active released workflows and drops HTTP APIs from a previous project', async () => {
  api.workflows.mockResolvedValue({ data: [
    { id: '1', name: '可发布', status: 'ACTIVE' },
    { id: '2', name: '草稿', status: 'DRAFT' },
    { id: '3', name: '已停用', status: 'DISABLED' },
  ] })
  const { view, click } = await publication()
  await click('添加工具')
  await flushPromises()
  expect(api.workflows).toHaveBeenCalledWith({ status: 'ACTIVE' })
  const kind = view.getComponent({ name: 'ElRadioGroup' })
  kind.vm.$emit('update:modelValue', 'WORKFLOW')
  kind.vm.$emit('change', 'WORKFLOW')
  await flushPromises()
  const options = () => view.findAll('.option').map(option => option.text()).join(' ')
  expect(options()).toContain('可发布')
  expect(options()).not.toMatch(/草稿|已停用/)
  let finish!: () => void
  const response = (projectId: number) => ({ data: { records: [
    { projectId, sourceStatus: 'ACCEPTED', sourceConfirmed: true, qualifiedName: 'http-' + projectId },
  ] } })
  api.http.mockImplementationOnce(() => new Promise(resolve => { finish = () => resolve(response(7)) }))
    .mockResolvedValueOnce(response(9))
  kind.vm.$emit('update:modelValue', 'HTTP_API')
  kind.vm.$emit('change', 'HTTP_API')
  await flushPromises()
  const project = view.findAllComponents({ name: 'ElSelect' }).find(sel => sel.props('modelValue') === 7)!
  project.vm.$emit('update:modelValue', 9)
  project.vm.$emit('change', 9)
  await flushPromises()
  finish()
  await flushPromises()
  expect(options()).toContain('http-9')
  expect(options()).not.toContain('http-7')
  view.unmount()
})
