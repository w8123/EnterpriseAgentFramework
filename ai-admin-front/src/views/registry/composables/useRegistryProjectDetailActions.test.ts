import { effectScope, ref, type Ref } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { platformSessionId } from '@/auth/platformSession'
import type { ProjectInstance } from '@/types/registry'
import type { ScanProject, ScanProjectBlockers, ScanProjectUpsertRequest } from '@/types/scanProject'
import { useRegistryProjectDetailActions, type UseRegistryProjectDetailActionsDeps } from './useRegistryProjectDetailActions'

const mocks = vi.hoisted(() => ({ blockers: vi.fn(), delete: vi.fn(), confirm: vi.fn(), alert: vi.fn(),
  purge: vi.fn(), status: vi.fn(), credential: vi.fn(),
  success: vi.fn(), error: vi.fn(), warning: vi.fn(), update: vi.fn(), push: vi.fn(), clear: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: mocks.success, error: mocks.error, warning: mocks.warning },
  ElMessageBox: { confirm: mocks.confirm, alert: mocks.alert } }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push, replace: mocks.push }) }))
vi.mock('@/store/project', () => ({ useProjectStore: () => ({ clearCurrentProject: mocks.clear }) }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session-a') }))
vi.mock('@/api/scanProject', () => ({ getScanProjectOperationBlockers: mocks.blockers, deleteScanProject: mocks.delete,
  updateScanProject: mocks.update, updateScanProjectRegistryCredential: mocks.credential }))
vi.mock('@/api/registry', () => ({ purgeRegistryProjectOfflineInstances: mocks.purge, updateRegistryProjectInstanceStatus: mocks.status }))

const scopes: ReturnType<typeof effectScope>[] = []
const project = (id = 7): ScanProject => ({ id, projectCode: id === 7 ? 'orders' : 'other', name: '订单项目', projectKind: 'REGISTERED' } as ScanProject)
const empty: ScanProjectBlockers = { blocked: false, counts: {}, tools: [], agents: [], assets: [] }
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
  mocks.purge.mockResolvedValue({ data: { removed: 1 } }); mocks.status.mockResolvedValue(undefined)
})
afterEach(() => { for (const scope of scopes.splice(0)) scope.stop() })

const instance: ProjectInstance = { id: 1, projectId: 7, projectCode: 'orders', instanceId: 'orders-1', status: 'OFFLINE' }

it('checks instance ownership, write permission and the current route before governance', async () => {
  const { actions, deps, canWrite } = setup(ref(false))
  ;(deps.offlineInstanceCount as Ref<number>).value = 1
  await actions.purgeOfflineInstances()
  await actions.setInstanceStatus(instance, 'DISABLED')
  canWrite.value = true
  await actions.setInstanceStatus({ ...instance, projectCode: 'other' }, 'DISABLED')
  await actions.setInstanceStatus({ ...instance, projectId: 8 }, 'DISABLED')
  deps.projectCode.value = 'other'
  await actions.purgeOfflineInstances()
  await actions.setInstanceStatus(instance, 'DISABLED')
  expect(mocks.confirm).not.toHaveBeenCalled()
  expect(mocks.status).not.toHaveBeenCalled()
  expect(mocks.purge).not.toHaveBeenCalled()
})

it('rejects duplicate cleanup and rechecks the context and offline count after confirmation', async () => {
  const { actions, deps, canWrite } = setup()
  const count = deps.offlineInstanceCount as Ref<number>
  count.value = 1
  const approval = deferred<void>()
  mocks.confirm.mockReturnValueOnce(approval.promise)
  const pending = actions.purgeOfflineInstances()
  await actions.purgeOfflineInstances()
  await actions.setInstanceStatus(instance, 'DISABLED')
  expect(mocks.confirm).toHaveBeenCalledOnce()
  expect(mocks.status).not.toHaveBeenCalled()
  canWrite.value = false
  canWrite.value = true
  approval.resolve()
  await pending
  expect(deps.purgingOffline.value).toBe(false)
  const changed = actions.purgeOfflineInstances()
  count.value = 2
  await changed
  expect(mocks.purge).not.toHaveBeenCalled()
  await actions.purgeOfflineInstances()
  expect(mocks.purge).toHaveBeenCalledWith('orders', 0)
  expect(deps.loadInstances).toHaveBeenCalledOnce()
})

it('ignores a cleanup approval if the user changed routes and came back', async () => {
  const { actions, deps } = setup()
  ;(deps.offlineInstanceCount as Ref<number>).value = 1
  const approval = deferred<void>()
  mocks.confirm.mockReturnValueOnce(approval.promise)
  const pending = actions.purgeOfflineInstances()
  deps.projectCode.value = 'other'
  deps.projectCode.value = 'orders'
  approval.resolve()
  await pending
  expect(mocks.purge).not.toHaveBeenCalled()
  expect(deps.purgingOffline.value).toBe(false)
})

it('serializes updates per instance and drops stale results after a session switch', async () => {
  const { actions, deps } = setup()
  ;(deps.offlineInstanceCount as Ref<number>).value = 1
  const pending = deferred<void>()
  mocks.status.mockReturnValueOnce(pending.promise)
  const first = actions.setInstanceStatus(instance, 'DISABLED')
  await actions.setInstanceStatus(instance, 'DISABLED')
  await actions.purgeOfflineInstances()
  expect(mocks.status).toHaveBeenCalledOnce()
  expect(mocks.status).toHaveBeenCalledWith('orders', { instanceId: instance.instanceId, status: 'DISABLED' })
  expect(actions.changingInstances.has(instance.instanceId)).toBe(true)
  expect(mocks.confirm).not.toHaveBeenCalled()
  ;(platformSessionId as Ref<string>).value = 'session-b'
  pending.resolve()
  await first
  expect(mocks.success).not.toHaveBeenCalled()
  expect(deps.loadInstances).not.toHaveBeenCalled()
  expect(actions.changingInstances.size).toBe(0)
  await actions.setInstanceStatus(instance, 'DISABLED')
  expect(deps.loadInstances).toHaveBeenCalledOnce()
})

it('does not import a document opened by a previous edit after closing and reopening', async () => {
  const { actions, deps } = setup()
  ;(deps.isEditingSdkProject as Ref<boolean>).value = false
  deps.project.value = { ...project(), projectKind: 'SCAN', baseUrl: 'https://api.example.com' }
  actions.openEditDialog()
  const pending = deferred<string>()
  const event = (text: Promise<string>) => ({
    target: { files: [{ name: 'orders.yml', size: 20, text: () => text }], value: 'orders.yml' },
  }) as unknown as Event
  const work = actions.handleEditOpenApiFile(event(pending.promise))
  deps.editDialogVisible.value = false
  actions.openEditDialog()
  pending.resolve('openapi: 3.0.0')
  await work
  expect(deps.editForm.specContent).toBe('')
  await actions.handleEditOpenApiFile(event(Promise.resolve('openapi: 3.1.0')))
  expect(deps.editForm).toMatchObject({ specFile: 'orders.yml', specContent: 'openapi: 3.1.0' })
})

it('reports the invalid edit section, preserves blank credentials and clears secrets after an explicit change', async () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  mocks.update.mockResolvedValue({ data: deps.project.value })
  actions.openEditDialog()
  deps.editForm.name = ''
  expect(await actions.saveEditProject()).toBe('basic')
  deps.editForm.name = 'Order management'
  await actions.saveEditProject()
  expect(mocks.credential).not.toHaveBeenCalled()
  actions.openEditDialog()
  deps.editCredentialForm.appKey = 'new-key'
  expect(await actions.saveEditProject()).toBe('connect')
  deps.editCredentialForm.appSecret = 'new-secret'
  await actions.saveEditProject()
  expect(mocks.credential).toHaveBeenCalledWith(7, { appKey: 'new-key', appSecret: 'new-secret' })
  expect(deps.editCredentialForm).toEqual({ appKey: '', appSecret: '' })
})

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
  expect(mocks.error).toHaveBeenCalledWith(expect.stringContaining('已阻止删除')); expect(mocks.delete).not.toHaveBeenCalled()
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

it('refuses deletion when counts are missing, incomplete, inconsistent, or unknown', async () => {
  for (const counts of [undefined, [], { AGENT_DRAFT: -1 }, { HOST_GRANT: '0' }, { NEW_REFERENCE: 2 }]) {
    mocks.blockers.mockResolvedValueOnce({ data: { ...empty, counts } })
    await setup().actions.handleDeleteProject()
  }
  expect(mocks.error).toHaveBeenCalledTimes(4)
  expect(mocks.alert.mock.calls[0][0]).toContain('其他受保护的关联 2 项')
  expect(mocks.confirm).not.toHaveBeenCalled()
  expect(mocks.delete).not.toHaveBeenCalled()
})

it('shows new references on delete conflicts and keeps the active project', async () => {
  mocks.delete.mockRejectedValueOnce({ response: { status: 409,
    data: { ...empty, blocked: true, counts: { BUSINESS_WRITE: 1, AGENT_HISTORY: 3, AUTHORIZATION: 0 } } } })
  await setup().actions.handleDeleteProject()
  expect(mocks.alert.mock.calls[0][0]).toContain('业务写入 1 项')
  expect(mocks.alert.mock.calls[0][0]).toContain('智能体历史版本 3 项')
  expect(mocks.alert.mock.calls[0][0]).not.toContain('权限关联')
  expect(mocks.clear).not.toHaveBeenCalled()
  expect(mocks.push).not.toHaveBeenCalled()
})

it('blocks repeated delete and refuses stale confirmation after loss and restoration of permission', async () => {
  const approval = deferred<void>()
  mocks.confirm.mockReturnValue(approval.promise)
  const { actions, canWrite, deps } = setup()
  const first = actions.handleDeleteProject()
  await actions.handleDeleteProject()
  await Promise.resolve()
  expect(mocks.confirm).toHaveBeenCalledOnce()
  canWrite.value = false
  await actions.handleDeleteProject()
  canWrite.value = true
  approval.resolve()
  await first
  expect(mocks.blockers).toHaveBeenCalledOnce()
  expect(mocks.delete).not.toHaveBeenCalled()
  expect(deps.deleteLoading.value).toBe(false)
})

it('refuses to update project identity after creation', async () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), projectKind: 'REGISTERED', baseUrl: 'https://api.example.com', registryCredentialConfigured: true }
  actions.openEditDialog()
  deps.editForm.projectCode = 'other'
  await actions.saveEditProject()
  expect(mocks.warning).toHaveBeenCalledWith(expect.stringContaining('不可变更'))
  expect(mocks.update).not.toHaveBeenCalled()
})

it('rejects numeric id aliases and permits an exact numeric project code', async () => {
  const { actions, deps } = setup()
  deps.projectCode.value = '8'
  await actions.handleDeleteProject()
  expect(mocks.blockers).not.toHaveBeenCalled()
  deps.projectCode.value = '7'
  await actions.handleDeleteProject()
  expect(mocks.blockers).not.toHaveBeenCalled()
  expect(mocks.delete).not.toHaveBeenCalled()
  deps.project.value = { ...project(8), projectCode: '7' }
  await actions.handleDeleteProject()
  expect(mocks.blockers).toHaveBeenCalledWith(8, 'DELETE')
  expect(mocks.delete).toHaveBeenCalledWith(8)
})

it('does not invent an SDK kind for incomplete projects', () => {
  const { actions, deps } = setup()
  deps.project.value = { ...project(), projectKind: undefined }
  actions.openEditDialog()
  expect(deps.editDialogVisible.value).toBe(false)
  expect(mocks.update).not.toHaveBeenCalled()
})
