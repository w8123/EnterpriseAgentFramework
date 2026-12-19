import { computed, getCurrentScope, onScopeDispose, reactive, ref, watch, type ComputedRef, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createPlatformAiConnection,
  deletePlatformAiConnection,
  enablePlatformAiConnection,
  listPlatformAiCalls,
  listPlatformAiCapabilities,
  listPlatformAiConnections,
  revokePlatformAiConnection,
  syncPlatformAiConnectionPermissions,
  updatePlatformAiConnection,
  type CreatedPlatformAiConnection,
  type PlatformAiCall,
  type PlatformAiCapability,
  type PlatformAiConnection,
} from '@/api/platformAiConnections'
import { listPlatformAiApprovals } from '@/api/platformAiApprovals'
import { platformSessionUser } from '@/auth/platformSession'
import type { SidebarWorkspaceKey } from '@/components/common/sidebarWorkspaces'
import { platformAiSetup } from '@/views/me/platformAiSetup'
import {
  aiToolLabel,
  buildInstallPrompt,
  isToday,
  PLATFORM_AI_TOOL_OPTIONS,
  type AiCallRecord,
  type AiCapabilityGroup,
  type AiClientId,
  type AiCredentialRow,
  type AiToolKind,
} from './aiAccess'

export interface UsePlatformAiAccessOptions {
  includeTelemetry?: boolean
  autoLoad?: boolean
  onChanged?: () => void
  workspaceKey?: Ref<SidebarWorkspaceKey> | ComputedRef<SidebarWorkspaceKey>
}

export interface AiAccessStatusItem {
  label: string
  value: string | number
  tone?: 'ok' | 'warn' | 'danger'
  dot?: boolean
}

const EXAMPLE_OPTIONS = {
  developer: [
    { tool: 'reachai_project_onboarding_start', phrase: '帮我接入 ReachAI' },
    { tool: 'reachai_doctor', phrase: '查看我的项目接入情况' },
    { tool: 'reachai_onboarding_resources', phrase: '查看接入业务系统需要的资源' },
    { tool: 'reachai_workflow_create_draft', phrase: '帮我创建一个 Workflow 草稿' },
  ],
  manager: [
    { tool: 'reachai_mcp_usage', phrase: '查看 AI 使用情况' },
    { tool: 'reachai_mcp_employee_write_approvals', phrase: '查看员工 AI 写操作审批' },
    { tool: 'reachai_agents_list', phrase: '查看智能体列表' },
  ],
  project: [
    { tool: 'reachai_projects_list', phrase: '查看我能访问的项目' },
    { tool: 'reachai_agents_list', phrase: '列出项目内的智能体' },
    { tool: 'reachai_workflow_create_draft', phrase: '在当前项目创建一个 Workflow 草稿' },
  ],
  admin: [
    { tool: 'reachai_doctor', phrase: '帮我检查一个项目的接入配置' },
    { tool: 'reachai_models_list', phrase: '查看可用的模型资源' },
    { tool: 'reachai_projects_list', phrase: '查看我能访问的项目' },
  ],
  my: [
    { tool: 'reachai_projects_list', phrase: '查看我能访问的项目' },
    { tool: 'reachai_agents_list', phrase: '查看我能访问的智能体' },
    { tool: 'reachai_platform_approvals_list', phrase: '查看这个连接的审批记录' },
  ],
} as const

/**
 * Shared state and API orchestration for managing ReachAI platform AI connections.
 * Reused by the full 「AI 工具接入」 page and the inline PlatformAiAccessDialog.
 */
export function usePlatformAiAccess(options: UsePlatformAiAccessOptions = {}) {
  const includeTelemetry = options.includeTelemetry ?? true
  const autoLoad = options.autoLoad ?? true

  const ownerId = computed(() => platformSessionUser.value?.userId ?? null)
  const resolvedWorkspaceKey = ref<SidebarWorkspaceKey>('my')
  let unmounted = false
  let stopWorkspaceWatch: (() => void) | null = null
  if (getCurrentScope()) {
    onScopeDispose(() => {
      unmounted = true
      stopWorkspaceWatch?.()
      stopWorkspaceWatch = null
    })
  }
  if (!options.workspaceKey) {
    void import('@/composables/useSidebarWorkspace')
      .then(({ useSidebarWorkspace }) => {
        if (unmounted) return
        const { currentWorkspace } = useSidebarWorkspace()
        stopWorkspaceWatch = watch(() => currentWorkspace.value.key, (key) => {
          resolvedWorkspaceKey.value = key
        }, { immediate: true })
      })
      .catch(() => {
        // Fallback to 'my' if workspace sidebar metadata is unavailable in isolated test mocks.
      })
  }
  const activeWorkspaceKey = computed<SidebarWorkspaceKey>(() => options.workspaceKey?.value ?? resolvedWorkspaceKey.value)

  const connections = ref<PlatformAiConnection[]>([])
  const loading = ref(false)
  const error = ref('')
  const createError = ref('')
  const creating = ref(false)
  const revokingId = ref<number | null>(null)
  const busyAction = ref<'revoke' | 'enable' | 'delete' | 'sync' | null>(null)
  const editingRow = ref<AiCredentialRow | null>(null)
  const editForm = reactive<{ label: string; ttlDays: number }>({ label: '', ttlDays: 180 })
  const savingEdit = ref(false)
  const editError = ref('')
  const created = ref<CreatedPlatformAiConnection | null>(null)
  const toolKind = ref<AiToolKind>('OTHER')
  const clientId = ref<AiClientId | null>(null)
  const selectedClient = computed(() => (
    clientId.value ? PLATFORM_AI_TOOL_OPTIONS.find(tool => tool.value === clientId.value) ?? null : null
  ))
  const createdClientId = ref<AiClientId>('CLAUDE_CODE')
  const form = reactive<{ label: string; ttlDays: number }>({ label: '', ttlDays: 180 })

  const capabilities = ref<PlatformAiCapability[]>([])
  const capabilitiesLoading = ref(false)
  const capabilitiesError = ref('')
  const calls = ref<PlatformAiCall[]>([])
  const callsLoading = ref(false)
  const callsError = ref('')
  const pendingApprovals = ref(0)

  let requestGeneration = 0
  let ownerGeneration = 0
  let createGeneration = 0
  let callsReqSeq = 0

  watch(clientId, (value, previous) => {
    const previousLabel = previous ? PLATFORM_AI_TOOL_OPTIONS.find(tool => tool.value === previous)?.label : undefined
    if (!value || !selectedClient.value) {
      if (previousLabel && form.label === `我的 ${previousLabel}`) {
        form.label = ''
      }
      createError.value = ''
      return
    }
    if (!form.label.trim() || (previousLabel && form.label === `我的 ${previousLabel}`)) {
      form.label = `我的 ${selectedClient.value.label}`
    }
    createError.value = ''
  }, { immediate: true })

  /** Shown once: built from the one-time token, kept only in memory while open. */
  const installPrompt = computed(() => {
    const value = created.value
    if (!value) return null
    const client = PLATFORM_AI_TOOL_OPTIONS.find(tool => tool.value === createdClientId.value)!
    const setup = platformAiSetup(value.connection.toolKind, window.location.origin, value.connection.id, client.label)
    return buildInstallPrompt({
      toolKind: value.connection.toolKind,
      toolLabel: client.label,
      manual: client.manual,
      target: 'ReachAI 平台',
      configHint: setup.title,
      configContent: setup.content,
      secretVariable: setup.variable,
      secret: value.token,
      platformGuides: true,
    })
  })

  const GATEWAY_TOOL_LABELS: Record<string, string> = {
    reachai_context: '查看平台连接身份与环境上下文',
    reachai_guide: '读取平台场景引导与操作规范',
    reachai_catalog: '浏览与检索平台工具目录',
    reachai_tool_schema: '查看平台工具最新参数契约',
    reachai_read: '执行平台只读查询工具',
    reachai_trial: '试运行与探测，可能产生真实请求和费用',
    reachai_write_draft: '保存草稿或直接变更平台状态',
    reachai_approval: '提交或执行平台本人审核操作',
  }

  const toolDescriptions = computed(() => {
    const map = new Map<string, string>(Object.entries(GATEWAY_TOOL_LABELS))
    for (const item of capabilities.value) {
      map.set(item.name, item.description)
    }
    return map
  })

  const capabilityGroups = computed<AiCapabilityGroup[]>(() => capabilities.value.length ? [{
    key: 'platform',
    title: 'ReachAI 平台',
    subtitle: '按当前账号的权限展示。新建凭据将按这些权限授权。',
    items: capabilities.value.map(item => ({
      name: item.name,
      description: item.description,
      mode: item.executionMode === 'READ_ONLY_TRIAL' ? 'trial'
        : item.approvalRequired ? 'approval' : item.readOnly ? 'read' : 'write',
    })),
  }] : [])

  const credentialRows = computed<AiCredentialRow[]>(() => connections.value.map(connection => ({
    id: connection.id,
    name: connection.label,
    toolKind: connection.toolKind,
    keyHint: `${connection.tokenHint}******`,
    scope: 'ReachAI 平台',
    status: connection.status,
    createdAt: connection.createdAt,
    expiresAt: connection.expiresAt,
    lastUsedAt: connection.lastUsedAt,
    permissionsOutdated: Boolean(connection.permissionsOutdated),
  })))

  const callRecords = computed<AiCallRecord[]>(() => calls.value.map(call => ({
    id: call.id,
    createdAt: call.createdAt,
    credential: call.connectionLabel || (call.connectionId ? `凭据 #${call.connectionId}` : '-'),
    action: (call.toolName && toolDescriptions.value.get(call.toolName)) || call.toolName || '-',
    success: call.success,
    latencyMs: call.latencyMs,
    error: call.errorCode,
  })))

  const activeConnections = computed(() => connections.value.filter(item => item.status === 'ACTIVE'))
  const activeToolNames = computed(() => [
    ...new Set(activeConnections.value.map(item => item.label?.trim() || aiToolLabel(item.toolKind))),
  ].join('、'))

  const statusItems = computed<AiAccessStatusItem[]>(() => {
    const items: AiAccessStatusItem[] = [
      {
        label: '使用中的凭据',
        value: loading.value ? '加载中' : error.value ? '加载失败' : activeConnections.value.length,
        tone: error.value ? 'danger' : undefined,
      },
    ]
    if (includeTelemetry) {
      items.push(
        { label: '今日调用', value: `${calls.value.filter(call => isToday(call.createdAt)).length} 次` },
        { label: '待我审核', value: pendingApprovals.value, tone: pendingApprovals.value ? 'warn' : undefined },
      )
    }
    return items
  })

  const tryPhrases = computed(() => {
    const names = new Set(capabilities.value.map(capability => capability.name))
    const key = activeWorkspaceKey.value === 'all' ? 'my' : activeWorkspaceKey.value
    return EXAMPLE_OPTIONS[key].filter(example => names.has(example.tool)).map(example => example.phrase)
  })

  function clearCreated() {
    createGeneration += 1
    created.value = null
    createError.value = ''
    creating.value = false
  }

  /** Loads a list for the current owner and drops the answer if the signed-in user changed meanwhile. */
  async function forOwner<T>(load: () => Promise<{ data: T }>, apply: (data: T) => void, fail: () => void) {
    const generation = ownerGeneration
    try {
      const { data } = await load()
      if (generation === ownerGeneration) apply(data)
    } catch {
      if (generation === ownerGeneration) fail()
    }
  }

  async function loadConnections() {
    const owner = ownerId.value
    if (owner === null) return
    const generation = ++requestGeneration
    loading.value = true
    error.value = ''
    try {
      const { data } = await listPlatformAiConnections()
      if (generation === requestGeneration && owner === ownerId.value) connections.value = data
    } catch {
      if (generation === requestGeneration && owner === ownerId.value) error.value = '凭据列表加载失败，请刷新重试。'
    } finally {
      if (generation === requestGeneration && owner === ownerId.value) loading.value = false
    }
  }

  async function loadCapabilities() {
    if (ownerId.value === null) return
    const generation = ownerGeneration
    capabilitiesLoading.value = true
    capabilitiesError.value = ''
    await forOwner(listPlatformAiCapabilities, (data) => { capabilities.value = data },
      () => { capabilitiesError.value = '能力列表加载失败，请刷新重试。' })
    if (generation === ownerGeneration) capabilitiesLoading.value = false
  }

  async function loadCalls() {
    if (!includeTelemetry || ownerId.value === null) return
    const generation = ownerGeneration
    const seq = ++callsReqSeq
    callsLoading.value = true
    callsError.value = ''
    try {
      const { data } = await listPlatformAiCalls()
      if (generation === ownerGeneration && seq === callsReqSeq) {
        calls.value = data
      }
    } catch {
      if (generation === ownerGeneration && seq === callsReqSeq) {
        callsError.value = '任务记录加载失败，请刷新重试。'
      }
    } finally {
      if (generation === ownerGeneration && seq === callsReqSeq) {
        callsLoading.value = false
      }
    }
  }

  async function loadPendingApprovals() {
    if (!includeTelemetry || ownerId.value === null) return
    await forOwner(listPlatformAiApprovals, (data) => {
      pendingApprovals.value = data.filter(item => item.status === 'PENDING').length
    }, () => { pendingApprovals.value = 0 })
  }

  async function loadAll() {
    if (ownerId.value === null) return
    const tasks: Promise<void>[] = [loadConnections(), loadCapabilities()]
    if (includeTelemetry) {
      tasks.push(loadCalls(), loadPendingApprovals())
    }
    await Promise.all(tasks)
  }

  async function createConnection() {
    if (creating.value) return
    const selectedClientId = clientId.value
    if (!selectedClientId || !selectedClient.value) return
    const label = form.label.trim()
    if (!label) {
      createError.value = '请输入凭据名称。'
      return
    }
    const owner = ownerId.value
    if (owner === null) return
    const generation = ownerGeneration
    const currentCreateGeneration = ++createGeneration
    creating.value = true
    createError.value = ''
    try {
      const { data } = await createPlatformAiConnection({ label, toolKind: toolKind.value, ttlDays: form.ttlDays })
      if (owner !== ownerId.value || generation !== ownerGeneration || currentCreateGeneration !== createGeneration) return
      createdClientId.value = selectedClientId
      created.value = data
      await loadConnections()
      if (owner === ownerId.value && generation === ownerGeneration) options.onChanged?.()
    } catch {
      if (owner === ownerId.value && generation === ownerGeneration && currentCreateGeneration === createGeneration) {
        createError.value = '凭据创建失败，请检查网络后重试。'
      }
    } finally {
      if (owner === ownerId.value && generation === ownerGeneration && currentCreateGeneration === createGeneration) {
        creating.value = false
      }
    }
  }

  async function disconnect(row: AiCredentialRow) {
    if (revokingId.value !== null) return
    const owner = ownerId.value
    if (owner === null) return
    const generation = ownerGeneration
    try {
      await ElMessageBox.confirm(`停用“${row.name}”后，该 AI 工具将不能继续使用这条凭据。`, '停用凭据', {
        confirmButtonText: '停用', cancelButtonText: '取消', type: 'warning',
      })
    } catch { return }
    if (owner !== ownerId.value || generation !== ownerGeneration) return
    revokingId.value = row.id
    busyAction.value = 'revoke'
    try {
      await revokePlatformAiConnection(row.id)
      if (owner !== ownerId.value || generation !== ownerGeneration) return
      ElMessage.success('凭据已停用')
      await loadConnections()
      if (owner === ownerId.value && generation === ownerGeneration) {
        options.onChanged?.()
      }
    } catch {
      if (owner === ownerId.value && generation === ownerGeneration) ElMessage.error('停用凭据失败，请重试。')
    } finally {
      if (owner === ownerId.value && generation === ownerGeneration) {
        revokingId.value = null
        busyAction.value = null
      }
    }
  }

  async function syncPermissions(row: AiCredentialRow) {
    if (revokingId.value !== null) return
    const owner = ownerId.value
    if (owner === null) return
    const generation = ownerGeneration
    try {
      await ElMessageBox.confirm(
        `将把你账号当前最新的角色与平台权限同步到“${row.name}”。原连接密钥（Token）保持不变，无需修改客户端配置。`,
        '同步最新权限',
        { confirmButtonText: '同步权限', cancelButtonText: '取消', type: 'info' },
      )
    } catch { return }
    if (owner !== ownerId.value || generation !== ownerGeneration) return
    revokingId.value = row.id
    busyAction.value = 'sync'
    try {
      await syncPlatformAiConnectionPermissions(row.id)
      if (owner !== ownerId.value || generation !== ownerGeneration) return
      ElMessage.success('已同步最新权限，原密钥无需更换')
      await loadConnections()
      if (owner === ownerId.value && generation === ownerGeneration) {
        options.onChanged?.()
      }
    } catch {
      if (owner === ownerId.value && generation === ownerGeneration) {
        ElMessage.error('同步权限失败，请重试。')
      }
    } finally {
      if (owner === ownerId.value && generation === ownerGeneration) {
        revokingId.value = null
        busyAction.value = null
      }
    }
  }

  async function enable(row: AiCredentialRow) {
    if (revokingId.value !== null) return
    const owner = ownerId.value
    if (owner === null) return
    const generation = ownerGeneration
    try {
      await ElMessageBox.confirm(`启用“${row.name}”后，该 AI 工具将可以继续使用这条凭据。`, '启用凭据', {
        confirmButtonText: '启用', cancelButtonText: '取消', type: 'info',
      })
    } catch { return }
    if (owner !== ownerId.value || generation !== ownerGeneration) return
    revokingId.value = row.id
    busyAction.value = 'enable'
    try {
      const { data } = await enablePlatformAiConnection(row.id)
      if (owner !== ownerId.value || generation !== ownerGeneration) return
      if (data?.status === 'EXPIRED') {
        ElMessage.warning('凭据已恢复，但已超过有效期，请点击“编辑”延长有效期。')
      } else {
        ElMessage.success('凭据已启用')
      }
      await loadConnections()
      if (owner === ownerId.value && generation === ownerGeneration) {
        options.onChanged?.()
      }
    } catch {
      if (owner === ownerId.value && generation === ownerGeneration) ElMessage.error('启用凭据失败，请重试。')
    } finally {
      if (owner === ownerId.value && generation === ownerGeneration) {
        revokingId.value = null
        busyAction.value = null
      }
    }
  }

  async function remove(row: AiCredentialRow) {
    if (revokingId.value !== null) return
    const owner = ownerId.value
    if (owner === null) return
    const generation = ownerGeneration
    try {
      await ElMessageBox.confirm(`删除“${row.name}”后将无法恢复，确定要删除这条凭据吗？`, '删除凭据', {
        confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
      })
    } catch { return }
    if (owner !== ownerId.value || generation !== ownerGeneration) return
    revokingId.value = row.id
    busyAction.value = 'delete'
    try {
      await deletePlatformAiConnection(row.id)
      if (owner !== ownerId.value || generation !== ownerGeneration) return
      if (editingRow.value?.id === row.id) closeEdit()
      ElMessage.success('凭据已删除')
      await loadConnections()
      if (owner === ownerId.value && generation === ownerGeneration) {
        options.onChanged?.()
      }
    } catch {
      if (owner === ownerId.value && generation === ownerGeneration) ElMessage.error('删除凭据失败，请重试。')
    } finally {
      if (owner === ownerId.value && generation === ownerGeneration) {
        revokingId.value = null
        busyAction.value = null
      }
    }
  }

  function openEdit(row: AiCredentialRow) {
    editingRow.value = row
    editForm.label = row.name
    editForm.ttlDays = 180
    editError.value = ''
  }

  function closeEdit() {
    editingRow.value = null
    editError.value = ''
    savingEdit.value = false
  }

  async function saveEdit() {
    const target = editingRow.value
    if (!target || savingEdit.value) return
    const label = editForm.label.trim()
    if (!label) {
      editError.value = '请输入凭据名称。'
      return
    }
    const owner = ownerId.value
    if (owner === null) return
    const generation = ownerGeneration
    savingEdit.value = true
    editError.value = ''
    try {
      await updatePlatformAiConnection(target.id, { label, ttlDays: editForm.ttlDays })
      if (owner !== ownerId.value || generation !== ownerGeneration) return
      closeEdit()
      ElMessage.success('凭据已更新并恢复使用')
      await loadConnections()
      if (owner === ownerId.value && generation === ownerGeneration) {
        options.onChanged?.()
      }
    } catch {
      if (owner === ownerId.value && generation === ownerGeneration) {
        editError.value = '保存凭据失败，请检查网络后重试。'
      }
    } finally {
      if (owner === ownerId.value && generation === ownerGeneration) {
        savingEdit.value = false
      }
    }
  }

  watch(ownerId, (owner) => {
    requestGeneration += 1
    ownerGeneration += 1
    createGeneration += 1
    callsReqSeq += 1
    connections.value = []
    created.value = null
    clientId.value = null
    creating.value = false
    loading.value = false
    revokingId.value = null
    busyAction.value = null
    editingRow.value = null
    savingEdit.value = false
    editError.value = ''
    error.value = ''
    createError.value = ''
    capabilities.value = []
    capabilitiesLoading.value = false
    capabilitiesError.value = ''
    calls.value = []
    callsLoading.value = false
    callsError.value = ''
    pendingApprovals.value = 0
    if (owner !== null && autoLoad) {
      void loadAll()
    }
  }, { immediate: true })

  return {
    ownerId,
    connections,
    loading,
    error,
    createError,
    creating,
    revokingId,
    busyAction,
    editingRow,
    editForm,
    savingEdit,
    editError,
    created,
    toolKind,
    clientId,
    selectedClient,
    createdClientId,
    form,
    capabilities,
    capabilitiesLoading,
    capabilitiesError,
    calls,
    callsLoading,
    callsError,
    pendingApprovals,
    installPrompt,
    toolDescriptions,
    capabilityGroups,
    credentialRows,
    activeConnections,
    activeToolNames,
    callRecords,
    statusItems,
    tryPhrases,
    loadConnections,
    loadCapabilities,
    loadCalls,
    loadPendingApprovals,
    loadAll,
    createConnection,
    disconnect,
    syncPermissions,
    enable,
    remove,
    openEdit,
    closeEdit,
    saveEdit,
    clearCreated,
  }
}

export type UsePlatformAiAccessReturn = ReturnType<typeof usePlatformAiAccess>
