import { effectScope, ref, type Ref } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { platformSessionId } from '@/auth/platformSession'
import type { ScanProject, ScanProjectBlockers, ScanProjectUpsertRequest } from '@/types/scanProject'
import { useRegistryProjectDetailActions, type UseRegistryProjectDetailActionsDeps } from './useRegistryProjectDetailActions'

const mocks = vi.hoisted(() => ({ blockers: vi.fn(), delete: vi.fn(), confirm: vi.fn(), alert: vi.fn(),
  success: vi.fn(), error: vi.fn(), warning: vi.fn(), update: vi.fn(), push: vi.fn(), clear: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: mocks.success, error: mocks.error, warning: mocks.warning },
  ElMessageBox: { confirm: mocks.confirm, alert: mocks.alert } }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push, replace: mocks.push }) }))
vi.mock('@/store/project', () => ({ useProjectStore: () => ({ clearCurrentProject: mocks.clear }) }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session-a') }))
vi.mock('@/api/scanProject', () => ({ getScanProjectOperationBlockers: mocks.blockers, deleteScanProject: mocks.delete,
  updateScanProject: mocks.update, updateScanProjectRegistryCredential: vi.fn() }))
vi.mock('@/api/registry', () => ({ purgeRegistryProjectOfflineInstances: vi.fn(), updateRegistryProjectInstanceStatus: vi.fn() }))

const scopes: ReturnType<typeof effectScope>[] = []
const project = (id = 7): ScanProject => ({ id, projectCode: id === 7 ? 'orders' : 'other', name: '订单项目' } as ScanProject)
const empty: ScanProjectBlockers = { blocked: false, tools: [], agents: [], assets: [] }
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done }); return { promise, resolve } }
function setup(canWrite = ref(true)) {
  const deps: UseRegistryProjectDetailActionsDeps = { project: ref(project()), projectCode: ref('orders'),
    canWriteProject: canWrite,
    offlineInstanceCount: ref(0), refresh: vi.fn(), loadInstances: vi.fn(), editDialogVisible: ref(false),
    editSaving: ref(false), deleteLoading: ref(false), purgingOffline: ref(false), editAccessLockedToSdk: ref(false),
    editForm: {} as ScanProjectUpsertRequest, editCredentialForm: { appKey: '', appSecret: '' }, isEditingSdkProject: ref(true) }
  const scope = effectScope(); scopes.push(scope)
  const actions = scope.run(() => useRegistryProjectDetailActions(deps))!
  return { deps, actions, scope, canWrite }
}
beforeEach(() => {
  vi.clearAllMocks(); (platformSessionId as Ref<string>).value = 'session-a'
  mocks.blockers.mockResolvedValue({ data: empty }); mocks.confirm.mockResolvedValue(undefined)
  mocks.delete.mockResolvedValue(undefined); mocks.alert.mockResolvedValue(undefined)
})
afterEach(() => { for (const scope of scopes.splice(0)) scope.stop() })

it('shows an owner blocker and stops before asking to delete', async () => {
  mocks.blockers.mockResolvedValue({ data: { ...empty, blocked: true, assets: [
    { assetType: 'BUSINESS_METHOD', assetId: 21, qualifiedName: 'orders:read', title: '查询订单' },
  ] } })
  await setup().actions.handleDeleteProject()
  expect(mocks.blockers).toHaveBeenCalledWith(7, 'DELETE')
  expect(mocks.alert.mock.calls[0][0]).toContain('查询订单')
  expect(mocks.confirm).not.toHaveBeenCalled(); expect(mocks.delete).not.toHaveBeenCalled()
})

it('allows confirmed deletion of an empty project using its captured identity', async () => {
  const { actions, deps } = setup(); await actions.handleDeleteProject()
  expect(mocks.delete).toHaveBeenCalledWith(7); expect(mocks.clear).toHaveBeenCalledWith(7)
  expect(mocks.push).toHaveBeenCalledWith('/registry/projects'); expect(deps.deleteLoading.value).toBe(false)
})

it('discards a late preflight after switching away and back to the same project', async () => {
  const pending = deferred<{ data: ScanProjectBlockers }>(); mocks.blockers.mockReturnValue(pending.promise)
  const { actions, deps } = setup(); const work = actions.handleDeleteProject()
  deps.project.value = project(8); deps.project.value = project(7)
  pending.resolve({ data: empty }); await work
  expect(mocks.confirm).not.toHaveBeenCalled(); expect(mocks.delete).not.toHaveBeenCalled()
})

it('discards confirmation from a replaced session before issuing deletion', async () => {
  const approval = deferred<void>(); mocks.confirm.mockReturnValue(approval.promise)
  const { actions } = setup(); const work = actions.handleDeleteProject()
  await Promise.resolve(); await Promise.resolve()
  expect(mocks.confirm).toHaveBeenCalledOnce()
  ;(platformSessionId as Ref<string>).value = 'session-b'
  approval.resolve(undefined); await work
  expect(mocks.delete).not.toHaveBeenCalled()
})

it('does not apply completion of a prior deletion to the newly selected project', async () => {
  const pending = deferred<void>(); mocks.delete.mockReturnValue(pending.promise)
  const { actions, deps } = setup(); const work = actions.handleDeleteProject()
  await Promise.resolve(); await Promise.resolve(); await Promise.resolve()
  expect(mocks.delete).toHaveBeenCalledWith(7)
  deps.project.value = project(8); pending.resolve(undefined); await work
  expect(mocks.success).not.toHaveBeenCalled(); expect(mocks.clear).not.toHaveBeenCalled(); expect(mocks.push).not.toHaveBeenCalled()
})

it('does not continue a preflight after the project page is disposed', async () => {
  const pending = deferred<{ data: ScanProjectBlockers }>(); mocks.blockers.mockReturnValue(pending.promise)
  const { actions, scope } = setup(); const work = actions.handleDeleteProject(); scope.stop()
  pending.resolve({ data: empty }); await work
  expect(mocks.confirm).not.toHaveBeenCalled(); expect(mocks.delete).not.toHaveBeenCalled()
})

it('refuses deletion when the blocker check fails', async () => {
  mocks.blockers.mockRejectedValue(new Error('unavailable')); await setup().actions.handleDeleteProject()
  expect(mocks.error).toHaveBeenCalledWith('检查引用关系失败'); expect(mocks.delete).not.toHaveBeenCalled()
})

it('preserves project kind and environment while saving the page address', async () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), projectKind: 'REGISTERED', environment: 'prod', baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  mocks.update.mockResolvedValue({ data: { projectCode: 'orders' } })
  actions.openEditDialog()
  deps.editForm.businessPageUrl = ' https://erp.example.com/#/home '
  await actions.saveEditProject()
  expect(mocks.update).toHaveBeenCalledWith(7, expect.objectContaining({
    projectKind: 'REGISTERED', environment: 'prod', businessPageUrl: 'https://erp.example.com/#/home',
  }))
})

it('allows a pending project to edit the background without issuing credentials and skips unchanged text', async () => {
  const { deps, actions } = setup()
  deps.project.value = { ...project(), projectKind: 'REGISTERED', baseUrl: 'https://api.example.com',
    sdkRegistrationStatus: 'PENDING', registryCredentialConfigured: false, contextPath: '/erp', projectBackground: '现有说明' }
  mocks.update.mockResolvedValue({ data: deps.project.value })
  actions.openEditDialog()
  await actions.saveEditProject()
  expect(mocks.update.mock.calls[0][1]).not.toHaveProperty('projectBackground')
  actions.openEditDialog()
  deps.editForm.projectBackground = '  采购到付款  '
  await actions.saveEditProject()
  expect(mocks.update).toHaveBeenLastCalledWith(7, expect.objectContaining({ projectBackground: '采购到付款', contextPath: '/erp' }))
  expect(mocks.update.mock.calls[1][1]).not.toHaveProperty('sdkRegistrationStatus')
})

it('rejects a page address that is not a safe browser URL', async () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  actions.openEditDialog()
  deps.editForm.businessPageUrl = 'javascript:alert(1)'
  await actions.saveEditProject()
  expect(mocks.warning).toHaveBeenCalledWith(expect.stringContaining('业务系统页面地址'))
  expect(mocks.update).not.toHaveBeenCalled()
})

it('omits projectBackground when untouched and unloaded so existing server background is preserved', async () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), projectKind: 'REGISTERED', baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  mocks.update.mockResolvedValue({ data: { projectCode: 'orders' } })
  actions.openEditDialog()
  expect(deps.editForm.projectBackground).toBeUndefined()
  await actions.saveEditProject()
  expect(mocks.update).toHaveBeenCalledTimes(1)
  expect('projectBackground' in mocks.update.mock.calls[0][1]).toBe(false)
})

it('sends explicit empty string when an existing projectBackground is cleared to blank', async () => {
  const { actions, deps } = setup()
  deps.project.value = {
    ...project(),
    projectKind: 'REGISTERED',
    baseUrl: 'https://api.example.com',
    registryCredentialConfigured: true,
    projectBackground: '原有订单履约系统背景',
  }
  mocks.update.mockResolvedValue({ data: { projectCode: 'orders' } })
  actions.openEditDialog()
  expect(deps.editForm.projectBackground).toBe('原有订单履约系统背景')
  deps.editForm.projectBackground = '   \n  '
  await actions.saveEditProject()
  expect(mocks.update).toHaveBeenCalledWith(7, expect.objectContaining({
    projectBackground: '',
  }))
})

it('saves 3000 UTF-16 code units and rejects 3001 UTF-16 code units', async () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), projectKind: 'REGISTERED', baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  mocks.update.mockResolvedValue({ data: { projectCode: 'orders' } })
  actions.openEditDialog()

  // 🚀 is 2 UTF-16 code units; 1499 * '中' + '🚀' + 'A' = 1499 + 2 + 1 = 1502; test exact 3000 boundary with surrogate pair
  const exactMax = `${'业'.repeat(2998)}🚀`
  expect(exactMax.length).toBe(3000)
  deps.editForm.projectBackground = exactMax
  await actions.saveEditProject()
  expect(mocks.update).toHaveBeenCalledWith(7, expect.objectContaining({
    projectBackground: exactMax,
  }))

  mocks.update.mockClear()
  actions.openEditDialog()
  deps.editForm.projectBackground = `${exactMax}超`
  await actions.saveEditProject()
  expect(mocks.warning).toHaveBeenCalledWith('项目背景不能超过 3000 个字符')
  expect(mocks.update).not.toHaveBeenCalled()
})

it('blocks opening or completing project edits without write permission or after switching projects', async () => {
  const canWrite = ref(false)
  const denied = setup(canWrite)
  denied.deps.project.value = { ...project(), baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  denied.actions.openEditDialog()
  expect(denied.deps.editDialogVisible.value).toBe(false)
  await denied.actions.saveEditProject()
  expect(mocks.update).not.toHaveBeenCalled()

  // Start a valid edit, then switch to another project while save request is in flight
  const pendingSave = deferred<{ data: { projectCode: string } }>()
  mocks.update.mockReturnValueOnce(pendingSave.promise)
  const active = setup(ref(true))
  active.deps.project.value = { ...project(7), baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  active.actions.openEditDialog()
  active.deps.editForm.projectBackground = '订单中心业务背景'
  const savingWork = active.actions.saveEditProject()
  expect(mocks.update).toHaveBeenCalledWith(7, expect.objectContaining({ projectBackground: '订单中心业务背景' }))

  // Switch project before response returns
  active.deps.project.value = { ...project(8), baseUrl: 'https://other.example.com', registryCredentialConfigured: true }
  expect(active.deps.editDialogVisible.value).toBe(false)
  pendingSave.resolve({ data: { projectCode: 'orders' } })
  await savingWork
  expect(mocks.success).not.toHaveBeenCalled()
  expect(active.deps.refresh).not.toHaveBeenCalled()
})
