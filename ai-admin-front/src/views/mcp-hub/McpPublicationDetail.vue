<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowLeft, CircleCheck, DocumentCopy, FolderOpened, MoreFilled, Plus, Promotion, Refresh, VideoPause, View } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import McpEmployeeAccessPanel from './McpEmployeeAccessPanel.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassDropdown, LiquidGlassEmptyState, LiquidGlassNotice, LiquidGlassTable, LiquidGlassTabs } from '@/components/common/liquid-glass'
import {
  addMcpPublicationItem,
  addMcpPublicationItemsBatch,
  archiveMcpPublication,
  createMcpClient,
  getMcpPublication,
  precheckMcpPublication,
  publishMcpPublication,
  removeMcpPublicationItem,
  resolveMcpPublicationPreview,
  resumeMcpPublication,
  revokeMcpClient,
  rollbackMcpPublication,
  rotateMcpClient,
  suspendMcpPublication,
  updateMcpClient,
  updateMcpPublication,
} from '@/api/mcp'
import { listAllTools } from '@/api/tool'
import { listHttpApis } from '@/api/httpApi'
import { getScanProjects } from '@/api/scanProject'
import { listToolAclRoles } from '@/api/toolAcl'
import { listWorkflows } from '@/api/workflow'
import type { HttpApiSummary } from '@/types/httpApi'
import type { ScanProject } from '@/types/scanProject'
import type { ToolInfo } from '@/types/tool'
import type { WorkflowWorkingCopy } from '@/types/workflow'
import type {
  McpClientView,
  McpItemKind,
  McpPrecheckReport,
  McpPublicationDetail,
  McpPublicationRevisionView,
  McpResolvePreviewRow,
  McpRiskLevel,
  McpRiskSummary,
} from '@/types/mcp'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_MCP_CREDENTIAL_MANAGE, PLATFORM_PERMISSION_MCP_PUBLICATION_MANAGE } from '@/auth/platformAccess'
const { can } = usePlatformCan()
const canManage = computed(() => can(PLATFORM_PERMISSION_MCP_PUBLICATION_MANAGE))
const canManageClients = computed(() => can(PLATFORM_PERMISSION_MCP_CREDENTIAL_MANAGE))

const route = useRoute()
const router = useRouter()
const publicationId = computed(() => Number(route.params.id))

const loading = ref(false)
const loadError = ref('')
const publishing = ref(false)
const detail = ref<McpPublicationDetail | null>(null)
const activeTab = ref('items')
const connectionMode = ref('employees')

watch(() => route.query.tab, (tab) => {
  if (tab === 'connect' || tab === 'employees') {
    activeTab.value = 'connect'
    connectionMode.value = 'employees'
  } else if (tab === 'clients') {
    activeTab.value = 'connect'
    connectionMode.value = 'clients'
  } else {
    activeTab.value = tab === 'revisions' ? 'revisions' : 'items'
  }
}, { immediate: true })
const currentRevision = computed(() => detail.value?.revisions.find(
  (revision) => revision.id === detail.value?.publication.currentRevisionId,
))

const stateLabels: Record<string, string> = {
  DRAFT: '草稿',
  VALIDATING: '校验中',
  READY: '预检通过',
  PUBLISHED: '已发布',
  SUSPENDED: '已暂停',
  ARCHIVED: '已归档',
}

const stateTones: Record<string, 'info' | 'success' | 'warning' | 'danger'> = {
  DRAFT: 'info',
  VALIDATING: 'warning',
  READY: 'success',
  PUBLISHED: 'success',
  SUSPENDED: 'warning',
  ARCHIVED: 'danger',
}

const clientStateLabels: Record<string, string> = {
  ACTIVE: '有效',
  ROTATED: '已轮换',
  REVOKED: '已吊销',
  EXPIRED: '已过期',
}

const riskLabels: Record<string, string> = {
  READ: '只读',
  WRITE: '写入',
  PAGE_ACTION: '页面操作',
  IRREVERSIBLE: '不可逆',
  UNKNOWN: '未知风险',
}

const riskTones: Record<string, 'info' | 'warning' | 'danger'> = {
  READ: 'info',
  WRITE: 'warning',
  PAGE_ACTION: 'warning',
  IRREVERSIBLE: 'danger',
  UNKNOWN: 'info',
}

function stateLabel(state?: string): string {
  return state ? (stateLabels[state] ?? state) : '-'
}

function stateTone(state?: string) {
  return state ? (stateTones[state] ?? 'info') : 'info'
}

function riskLabel(level?: string | null): string {
  return level ? (riskLabels[level] ?? level) : '未评估'
}

function riskTone(level?: string | null) {
  return level ? (riskTones[level] ?? 'info') : 'info'
}

function formatDateTime(value?: string | null): string {
  if (!value) return '-'
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString('zh-CN', { hour12: false })
}

function formatJson(value: unknown): string {
  if (value == null) return '-'
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

function parseRiskSummary(json?: string | null): McpRiskSummary {
  if (!json) return { read: 0, write: 0, page_action: 0, irreversible: 0, unknown: 0 }
  try {
    const parsed = JSON.parse(json) as Partial<McpRiskSummary>
    return {
      read: Number(parsed.read) || 0,
      write: Number(parsed.write) || 0,
      page_action: Number(parsed.page_action) || 0,
      irreversible: Number(parsed.irreversible) || 0,
      unknown: Number(parsed.unknown) || 0,
    }
  } catch {
    return { read: 0, write: 0, page_action: 0, irreversible: 0, unknown: 0 }
  }
}

function extractErrorMessage(error: unknown): string {
  const anyError = error as { response?: { data?: { message?: string; detail?: string } }; message?: string }
  return anyError?.response?.data?.message
    || anyError?.response?.data?.detail
    || anyError?.message
    || '请求失败'
}

async function reload() {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await getMcpPublication(publicationId.value)
    detail.value = data
    void loadResolvedToolNames()
  } catch (error) {
    loadError.value = extractErrorMessage(error)
  } finally {
    loading.value = false
  }
}

// ── 对外工具名：没有别名时，AI 看到的是来源工具的真实名称 ──
const resolvedToolNames = ref<Record<number, string>>({})

async function loadResolvedToolNames() {
  if (!detail.value?.items.some(item => !item.alias)) return
  try {
    const { data } = await resolveMcpPublicationPreview(publicationId.value, { quiet: true })
    resolvedToolNames.value = Object.fromEntries((data ?? [])
      .filter(row => row.resolvable && row.tool?.name)
      .map(row => [row.itemId, row.tool!.name]))
  } catch {
    // 拿不到解析结果时退回显示来源方法名，不打扰用户。
    resolvedToolNames.value = {}
  }
}

/** 列表里显示的对外工具名：别名 → 解析出的真实名称 → 来源引用里的方法名。 */
function exposedToolName(row: { id: number; alias?: string | null; sourceRef: string }) {
  if (row.alias) return row.alias
  return resolvedToolNames.value[row.id] ?? row.sourceRef.split(':').pop() ?? row.sourceRef
}

// ── 发布信息编辑 ──
const editVisible = ref(false)
const editSubmitting = ref(false)
const editForm = reactive({ name: '', description: '' })

function openEdit() {
  editForm.name = detail.value?.publication.name ?? ''
  editForm.description = detail.value?.publication.description ?? ''
  editVisible.value = true
}

async function submitEdit() {
  editSubmitting.value = true
  try {
    await updateMcpPublication(publicationId.value, {
      name: editForm.name.trim(),
      description: editForm.description.trim() || null,
    })
    ElMessage.success('发布信息已更新')
    editVisible.value = false
    await reload()
  } finally {
    editSubmitting.value = false
  }
}

// ── 状态操作 ──
async function publishFlow() {
  const source = detail.value
  const publication = source?.publication
  if (!publication || !canManage.value || publishing.value) return
  const active = () => canManage.value && detail.value === source && publicationId.value === publication.id
  try {
    await ElMessageBox.confirm(
      `确认发布「${publication.name}」？发布内容保存为新版本，后续调用立即使用该版本。`,
      '发布确认',
      { type: 'warning', confirmButtonText: '确认发布' },
    )
  } catch {
    return
  }
  if (!active()) return
  publishing.value = true
  try {
    const result = await publishMcpPublication(publication.id)
    if (!active()) return
    detail.value = result.data
    ElMessage.success('发布成功，请配置接入方式')
    activeTab.value = 'connect'
  } catch (error) {
    const message = extractErrorMessage(error)
    if (!active()) return
    const code = (error as { response?: { data?: { code?: string } } })?.response?.data?.code
    if (code === 'MCP_IRREVERSIBLE_ACKNOWLEDGEMENT_REQUIRED') {
      try {
        await ElMessageBox.confirm(
          `包含不可逆操作：${message}。确认后才会放行并发布。`,
          '不可逆操作确认',
          { type: 'error', confirmButtonText: '确认放行并发布' },
        )
      } catch {
        return
      }
      try {
        if (!active()) return
        const result = await publishMcpPublication(publication.id, { irreversibleAcknowledged: true })
        if (!active()) return
        detail.value = result.data
        ElMessage.success('发布成功，请配置接入方式')
        activeTab.value = 'connect'
      } catch (retryError) {
        ElMessage.error(`发布失败：${extractErrorMessage(retryError)}`)
      }
    } else {
      ElMessage.error(`发布失败：${message}`)
    }
  } finally {
    publishing.value = false
  }
}

async function runStateAction(kind: 'suspend' | 'resume' | 'archive') {
  const publication = detail.value?.publication
  if (!publication) return
  const prompts = {
    suspend: { title: '暂停发布', message: `确认暂停「${publication.name}」？暂停后不再接收新调用，进行中的调用按超时自然收敛。` },
    resume: { title: '恢复发布', message: `确认恢复「${publication.name}」？恢复后按当前修订继续对外服务。` },
    archive: { title: '归档发布', message: `确认归档「${publication.name}」？归档后外部客户端无法再调用该发布。` },
  } as const
  try {
    await ElMessageBox.confirm(prompts[kind].message, prompts[kind].title, { type: 'warning' })
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    throw error
  }
  const response = kind === 'suspend'
    ? await suspendMcpPublication(publicationId.value)
    : kind === 'resume'
      ? await resumeMcpPublication(publicationId.value)
      : await archiveMcpPublication(publicationId.value)
  detail.value = response.data
  ElMessage.success({ suspend: '已暂停', resume: '已恢复', archive: '已归档' }[kind])
}

// ── Tab 1：条目 ──
const tools = ref<ToolInfo[]>([])
const workflows = ref<WorkflowWorkingCopy[]>([])
const projects = ref<ScanProject[]>([])
const httpApis = ref<HttpApiSummary[]>([])
const httpApisLoading = ref(false)
const httpApiProjectId = ref<number | null>(null)
const httpApiKeyword = ref('')
const selectedHttpApiRefs = ref<string[]>([])
const assetsLoading = ref(false)

const itemDialogOpen = ref(false)
const itemSubmitting = ref(false)
const itemForm = reactive({
  sourceKind: 'CAPABILITY' as McpItemKind,
  sourceRef: '',
  alias: '',
  descriptionOverride: '',
  riskLevelOverride: '' as '' | Exclude<McpRiskLevel, 'UNKNOWN'>,
})

async function loadAssets() {
  assetsLoading.value = true
  try {
    const [toolResult, workflowResult, projectResult] = await Promise.all([
      listAllTools(),
      listWorkflows({ status: 'ACTIVE' }),
      getScanProjects({}, { errorFeedback: 'local' }).catch(() => ({ data: [] as ScanProject[] })),
    ])
    tools.value = toolResult.filter(tool => tool.assetType === 'BUSINESS_METHOD' && tool.enabled && tool.sourceAvailability === 'READY')
    workflows.value = workflowResult.data.filter(flow => flow.status === 'ACTIVE')
    projects.value = projectResult.data ?? []
    if (!httpApiProjectId.value && projects.value.length) {
      httpApiProjectId.value = projects.value[0].id
    }
  } finally {
    assetsLoading.value = false
  }
}

let httpSequence = 0
async function loadAcceptedHttpApis() {
  const turn = ++httpSequence
  const projectId = httpApiProjectId.value
  httpApis.value = []
  selectedHttpApiRefs.value = []
  httpApisLoading.value = !!projectId
  if (!projectId) return
  try {
    const { data } = await listHttpApis({
      projectId,
      sourceStatus: 'ACCEPTED',
      keyword: httpApiKeyword.value.trim() || undefined,
      current: 1,
      size: 200,
    })
    if (turn !== httpSequence || projectId !== httpApiProjectId.value) return
    httpApis.value = data.records.filter(item => item.projectId === projectId && item.sourceStatus === 'ACCEPTED'
      && item.sourceConfirmed === true && !!item.qualifiedName)
  } catch {
    if (turn === httpSequence) ElMessage.error('无法读取当前项目已接纳的 HTTP API')
  } finally {
    if (turn === httpSequence) httpApisLoading.value = false
  }
}

function handleSourceKindChange() {
  itemForm.sourceRef = ''
  selectedHttpApiRefs.value = []
  if (itemForm.sourceKind === 'HTTP_API') {
    if (!httpApiProjectId.value && projects.value.length) {
      httpApiProjectId.value = projects.value[0].id
    }
    void loadAcceptedHttpApis()
  }
}

function selectAllHttpApis(readOnlyGetOnly: boolean) {
  const existingRefs = new Set((detail.value?.items ?? []).filter(item => item.sourceKind === 'HTTP_API').map(item => item.sourceRef))
  selectedHttpApiRefs.value = httpApis.value
    .filter(api => !existingRefs.has(api.qualifiedName))
    .filter(api => !readOnlyGetOnly || api.httpMethod === 'GET' || api.httpMethod === 'HEAD')
    .map(api => api.qualifiedName)
}

function openItemDialog() {
  itemForm.sourceKind = 'CAPABILITY'
  itemForm.sourceRef = ''
  itemForm.alias = ''
  itemForm.descriptionOverride = ''
  itemForm.riskLevelOverride = ''
  selectedHttpApiRefs.value = []
  itemDialogOpen.value = true
  if (!tools.value.length && !workflows.value.length && !projects.value.length) {
    void loadAssets()
  }
}

async function submitItem() {
  if (!canManage.value || itemSubmitting.value) return
  if (itemForm.sourceKind === 'HTTP_API') {
    if (httpApisLoading.value || !selectedHttpApiRefs.value.length || selectedHttpApiRefs.value.some(ref =>
      !httpApis.value.some(api => api.projectId === httpApiProjectId.value && api.qualifiedName === ref))) {
      ElMessage.warning('请选择要发布的已接纳 HTTP API')
      return
    }
    itemSubmitting.value = true
    try {
      const riskLevelOverride = itemForm.riskLevelOverride || null
      if (selectedHttpApiRefs.value.length === 1) {
        await addMcpPublicationItem(publicationId.value, {
          sourceKind: 'HTTP_API',
          sourceRef: selectedHttpApiRefs.value[0],
          alias: itemForm.alias.trim() || null,
          descriptionOverride: itemForm.descriptionOverride.trim() || null,
          riskLevelOverride,
        })
        ElMessage.success('HTTP API 条目已添加')
      } else {
        const { data } = await addMcpPublicationItemsBatch(publicationId.value, {
          skipExisting: true,
          items: selectedHttpApiRefs.value.map(sourceRef => ({
            sourceKind: 'HTTP_API' as const,
            sourceRef,
            riskLevelOverride,
          })),
        })
        ElMessage.success(`已批量添加 ${data.addedCount} 个 HTTP API（跳过已存在 ${data.skippedCount} 个）`)
      }
      itemDialogOpen.value = false
      previewRows.value = null
      await reload()
    } finally {
      itemSubmitting.value = false
    }
    return
  }
  if (!itemForm.sourceRef || (itemForm.sourceKind === 'WORKFLOW' && !workflows.value.some(flow => flow.id === itemForm.sourceRef))
    || (itemForm.sourceKind === 'CAPABILITY' && !tools.value.some(tool => tool.name === itemForm.sourceRef))) {
    ElMessage.warning('请选择要发布的资产')
    return
  }
  if (itemForm.sourceKind === 'WORKFLOW' && !itemForm.riskLevelOverride) {
    ElMessage.warning('Workflow 对外发布前必须明确风险等级')
    return
  }
  itemSubmitting.value = true
  try {
    await addMcpPublicationItem(publicationId.value, {
      sourceKind: itemForm.sourceKind,
      sourceRef: itemForm.sourceRef,
      alias: itemForm.alias.trim() || null,
      descriptionOverride: itemForm.descriptionOverride.trim() || null,
      riskLevelOverride: itemForm.riskLevelOverride || null,
    })
    ElMessage.success('条目已添加')
    itemDialogOpen.value = false
    previewRows.value = null
    await reload()
  } finally {
    itemSubmitting.value = false
  }
}

async function removeItem(item: { id: number; sourceRef: string }) {
  await ElMessageBox.confirm(`确认移除条目「${item.sourceRef}」？下次发布将不再包含该工具。`, '移除条目', { type: 'warning' })
  await removeMcpPublicationItem(publicationId.value, item.id)
  ElMessage.success('条目已移除')
  previewRows.value = null
  await reload()
}

const previewRows = ref<McpResolvePreviewRow[] | null>(null)
const previewLoading = ref(false)

async function runResolvePreview() {
  const source = detail.value
  const id = publicationId.value
  previewRows.value = null
  previewLoading.value = true
  try {
    const { data } = await resolveMcpPublicationPreview(id)
    if (id === publicationId.value && source === detail.value) previewRows.value = data ?? []
  } finally {
    previewLoading.value = false
  }
}


const precheckReport = ref<McpPrecheckReport | null>(null)
const precheckLoading = ref(false)
let precheckSequence = 0
watch([publicationId, detail], () => {
  previewRows.value = precheckReport.value = null
  precheckSequence++
  precheckLoading.value = false
}, { flush: 'sync' })

async function runPrecheck() {
  const turn = ++precheckSequence
  precheckReport.value = null
  precheckLoading.value = true
  try {
    const { data } = await precheckMcpPublication(publicationId.value)
    if (turn !== precheckSequence) return
    precheckReport.value = data
    if (data?.ok) ElMessage.success('预检通过，可以发布')
  } finally {
    if (turn === precheckSequence) precheckLoading.value = false
  }
}

// ── Tab 2：修订 ──
function revisionRowClass({ row }: { row: McpPublicationRevisionView }): string {
  return row.id === detail.value?.publication.currentRevisionId ? 'is-current' : ''
}

async function rollbackRevision(revision: McpPublicationRevisionView) {
  await ElMessageBox.confirm(
    `确认回滚到修订 r${revision.revisionNo}？回滚后 tools/list 与 tools/call 立即按该修订执行。`,
    '回滚确认',
    { type: 'warning' },
  )
  detail.value = (await rollbackMcpPublication(publicationId.value, revision.id)).data
  ElMessage.success(`已回滚到 r${revision.revisionNo}`)
}

// ── Tab 3：凭证 ──
const clientDialogOpen = ref(false)
const clientSubmitting = ref(false)
const editingClient = ref<McpClientView | null>(null)
const clientForm = reactive({
  name: '',
  projectId: null as number | null,
  projectCode: '',
  environment: '',
  tenantId: '',
  roles: [] as string[],
  toolScope: [] as string[],
  enabled: true,
  expiresAt: null as string | null,
})
const availableToolNames = computed(() => detail.value?.availableToolNames ?? [])
const aclRoleOptions = ref<string[]>([])

async function ensureAclRoles() {
  if (aclRoleOptions.value.length) return
  try {
    const { data } = await listToolAclRoles()
    aclRoleOptions.value = data ?? []
  } catch {
    aclRoleOptions.value = []
  }
}

function openClientCreate() {
  editingClient.value = null
  clientForm.name = ''
  clientForm.projectId = null
  clientForm.projectCode = ''
  clientForm.environment = ''
  clientForm.tenantId = ''
  clientForm.roles = []
  clientForm.toolScope = []
  clientForm.enabled = true
  clientForm.expiresAt = null
  clientDialogOpen.value = true
  ensureAclRoles()
}

function openClientEdit(client: McpClientView) {
  editingClient.value = client
  clientForm.name = client.name
  clientForm.projectId = client.projectId
  clientForm.projectCode = client.projectCode
  clientForm.environment = client.environment
  clientForm.tenantId = client.tenantId
  clientForm.roles = [...client.roles]
  clientForm.toolScope = [...client.toolScope]
  clientForm.enabled = client.enabled
  clientForm.expiresAt = client.expiresAt
  clientDialogOpen.value = true
  ensureAclRoles()
}

const issuedKey = ref<{ plaintextApiKey: string; note: string } | null>(null)
const keyDialogOpen = ref(false)
watch(keyDialogOpen, (open) => {
  if (!open) issuedKey.value = null
})

async function submitClient() {
  if (!editingClient.value && !clientForm.name.trim()) {
    ElMessage.warning('请填写凭证名称')
    return
  }
  if (!editingClient.value
    && (!clientForm.projectCode.trim() || !clientForm.environment.trim() || !clientForm.tenantId.trim())) {
    ElMessage.warning('请完整填写项目编码、环境与租户')
    return
  }
  if (!clientForm.roles.length) {
    ElMessage.warning('请至少选择一个已由 Tool ACL 管理的角色')
    return
  }
  clientSubmitting.value = true
  try {
    if (editingClient.value) {
      await updateMcpClient(publicationId.value, editingClient.value.id, {
        roles: clientForm.roles,
        toolScope: clientForm.toolScope,
        enabled: clientForm.enabled,
        expiresAt: clientForm.expiresAt,
      })
      ElMessage.success('凭证已更新')
    } else {
      const { data } = await createMcpClient(publicationId.value, {
        name: clientForm.name.trim(),
        projectId: clientForm.projectId,
        projectCode: clientForm.projectCode.trim(),
        environment: clientForm.environment.trim(),
        tenantId: clientForm.tenantId.trim(),
        roles: clientForm.roles,
        toolScope: clientForm.toolScope,
        expiresAt: clientForm.expiresAt,
      })
      issuedKey.value = { plaintextApiKey: data.plaintextApiKey, note: data.note }
      keyDialogOpen.value = true
    }
    clientDialogOpen.value = false
    await reload()
  } finally {
    clientSubmitting.value = false
  }
}

async function rotateClient(client: McpClientView) {
  await ElMessageBox.confirm(
    `确认轮换「${client.name}」的凭证？旧凭证立即置为已轮换，新 Key 仅显示一次。`,
    '轮换凭证',
    { type: 'warning' },
  )
  const { data } = await rotateMcpClient(publicationId.value, client.id)
  issuedKey.value = { plaintextApiKey: data.plaintextApiKey, note: data.note }
  keyDialogOpen.value = true
  await reload()
}

async function revokeClient(client: McpClientView) {
  await ElMessageBox.confirm(
    `确认吊销「${client.name}」？吊销后该凭证立即失效且不可恢复，只能重新创建。`,
    '吊销凭证',
    { type: 'error', confirmButtonText: '确认吊销' },
  )
  await revokeMcpClient(publicationId.value, client.id)
  ElMessage.success('凭证已吊销')
  await reload()
}

async function copyText(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制')
  } catch {
    ElMessage.warning('无法写入剪贴板，请选中内容手动复制')
  }
}

// ── Tab 4：接入指引 ──
const jsonrpcEndpoint = `${window.location.origin}/mcp`
const manifestEndpoint = `${window.location.origin}/mcp/manifest`
// 客户端配置里的服务名只能用英文字母、数字、下划线和连字符；中文名称换成 reachai-<编号>
const publicationName = computed(() => {
  const name = detail.value?.publication.name ?? ''
  return /^[A-Za-z0-9_-]+$/.test(name) ? name : `reachai-${publicationId.value || 'mcp'}`
})
const sampleToolName = computed(() => {
  const fromPreview = previewRows.value?.find((row) => row.resolvable && row.tool)?.tool?.name
  return fromPreview ?? availableToolNames.value[0] ?? '<TOOL_NAME>'
})

const cursorSnippet = computed(() => `{
  "mcpServers": {
    "${publicationName.value}": {
      "url": "${jsonrpcEndpoint}",
      "headers": { "Authorization": "Bearer <API_KEY>" }
    }
  }
}`)

const claudeCliSnippet = computed(() => `claude mcp add \\
  --transport http ${publicationName.value} \\
  "${jsonrpcEndpoint}" \\
  --header "Authorization: Bearer <API_KEY>"`)

const claudeDesktopSnippet = computed(() => `{
  "mcpServers": {
    "${publicationName.value}": {
      "command": "mcp-proxy",
      "args": [
        "--header", "Authorization=Bearer <API_KEY>",
        "${jsonrpcEndpoint}"
      ]
    }
  }
}`)

const curlSnippet = computed(() => `# 2026-07-28：无 initialize，每个请求携带版本、方法和 request-scoped _meta
# 1) server/discover
curl -X POST "${jsonrpcEndpoint}" \\
  -H "Authorization: Bearer <API_KEY>" \\
  -H "Content-Type: application/json" \\
  -H "Accept: application/json" \\
  -H "MCP-Protocol-Version: 2026-07-28" \\
  -H "Mcp-Method: server/discover" \\
  -d '{"jsonrpc":"2.0","id":1,"method":"server/discover","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}'

# 2) tools/list
curl -X POST "${jsonrpcEndpoint}" \\
  -H "Authorization: Bearer <API_KEY>" \\
  -H "Content-Type: application/json" \\
  -H "Accept: application/json" \\
  -H "MCP-Protocol-Version: 2026-07-28" \\
  -H "Mcp-Method: tools/list" \\
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}'

# 3) tools/call
curl -X POST "${jsonrpcEndpoint}" \\
  -H "Authorization: Bearer <API_KEY>" \\
  -H "Content-Type: application/json" \\
  -H "Accept: application/json" \\
  -H "MCP-Protocol-Version: 2026-07-28" \\
  -H "Mcp-Method: tools/call" \\
  -H "Mcp-Name: ${sampleToolName.value}" \\
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"${sampleToolName.value}","arguments":{},"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}'

# 2025-11-25 legacy：先 initialize，再发送 initialized 通知
curl -X POST "${jsonrpcEndpoint}" \\
  -H "Authorization: Bearer <API_KEY>" \\
  -H "Content-Type: application/json" \\
  -H "Accept: application/json, text/event-stream" \\
  -d '{"jsonrpc":"2.0","id":10,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"curl-demo","version":"1.0.0"}}}'

curl -X POST "${jsonrpcEndpoint}" \\
  -H "Authorization: Bearer <API_KEY>" \\
  -H "Content-Type: application/json" \\
  -H "Accept: application/json, text/event-stream" \\
  -H "MCP-Protocol-Version: 2025-11-25" \\
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'`)

onMounted(reload)
</script>

<template>
  <section class="publication-detail">
    <LiquidGlassCard v-if="loading && !detail" source="wallpaper" class="detail-loading" aria-busy="true">
      <el-skeleton animated :rows="6" />
    </LiquidGlassCard>

    <LiquidGlassButton source="wallpaper" link :icon="ArrowLeft" class="detail-back" @click="router.push('/mcp-hub/publications')">
      返回 MCP 服务
    </LiquidGlassButton>

    <LiquidGlassNotice v-if="loadError" type="error" source="wallpaper" :title="`服务加载失败：${loadError}`">
      <template #actions><LiquidGlassButton @click="reload">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>

    <LiquidGlassCard v-if="detail" source="wallpaper" class="publication-workspace">
      <header class="detail-header">
        <div class="detail-title">
          <p class="detail-eyebrow">MCP 服务</p>
          <div class="detail-title-row">
            <h2>{{ detail.publication.name }}</h2>
            <el-tag :type="stateTone(detail.publication.state)" size="small" effect="light">{{ stateLabel(detail.publication.state) }}</el-tag>
          </div>
          <p v-if="detail.publication.description" class="detail-description">{{ detail.publication.description }}</p>
          <p class="detail-updated">更新于 {{ formatDateTime(detail.publication.updatedAt) }}</p>
        </div>
        <div class="detail-actions">
          <LiquidGlassButton link :icon="Refresh" :loading="loading" aria-label="刷新发布详情" title="刷新" @click="reload" />
          <LiquidGlassButton v-if="canManage" link @click="openEdit">编辑信息</LiquidGlassButton>
          <LiquidGlassDropdown v-if="canManage && detail.publication.state !== 'ARCHIVED'" trigger="click" title="发布管理">
            <LiquidGlassButton link :icon="MoreFilled" aria-label="更多发布操作">
              更多 <el-icon class="el-icon--right"><ArrowDown /></el-icon>
            </LiquidGlassButton>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="detail.publication.state === 'PUBLISHED'" :icon="VideoPause" @click="runStateAction('suspend')">暂停发布</el-dropdown-item>
                <el-dropdown-item :icon="FolderOpened" @click="runStateAction('archive')"><span class="archive-action">归档发布</span></el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </LiquidGlassDropdown>
          <AiHandoffButton v-if="canManage && detail.publication.state !== 'ARCHIVED'" scenario="mcp-publication" source="backdrop" />
          <LiquidGlassButton
            v-if="canManage && (detail.publication.state === 'DRAFT' || detail.publication.state === 'PUBLISHED')"
            type="primary"
            :icon="Promotion"
            :loading="publishing"
            :disabled="!detail.items.some(item => item.enabled)"
            @click="publishFlow"
          >
            {{ detail.publication.state === 'PUBLISHED' ? '发布新版本' : '发布' }}
          </LiquidGlassButton>
          <LiquidGlassButton v-if="canManage && detail.publication.state === 'SUSPENDED'" type="success" @click="runStateAction('resume')">恢复发布</LiquidGlassButton>
        </div>
      </header>

      <div class="detail-overview">
        <dl class="detail-facts">
          <div>
            <dt>当前版本</dt>
            <dd>{{ currentRevision ? `r${currentRevision.revisionNo}` : detail.publication.currentRevisionId ? `#${detail.publication.currentRevisionId}` : '未发布' }}</dd>
          </div>
          <div>
            <dt>配置工具</dt>
            <dd>{{ detail.items.length }}<span>个</span></dd>
          </div>
        </dl>
        <LiquidGlassButton v-if="detail.publication.state === 'PUBLISHED' && activeTab !== 'connect'" type="primary" @click="activeTab = 'connect'">配置接入</LiquidGlassButton>
      </div>

      <LiquidGlassTabs v-model="activeTab" source="backdrop" presentation="underline" class="detail-tabs">
        <!-- Tab 1 条目 -->
        <el-tab-pane label="开放工具" name="items">
          <div class="tab-body">
            <div class="tab-toolbar">
              <div class="tab-heading">
                <h3>配置工具 <span>{{ detail.items.length }}</span></h3>
                <p v-if="detail.items.length" class="tab-hint">选择要开放的业务方法、已接纳 HTTP API 或已发布 Workflow。</p>
              </div>
              <div v-if="detail.items.length" class="tab-actions">
                <LiquidGlassButton link :icon="View" :loading="previewLoading" @click="runResolvePreview">解析预览</LiquidGlassButton>
                <LiquidGlassButton link :icon="CircleCheck" :loading="precheckLoading" @click="runPrecheck">预检</LiquidGlassButton>
                <LiquidGlassButton v-if="canManage" :icon="Plus" @click="openItemDialog">添加工具</LiquidGlassButton>
              </div>
            </div>

            <LiquidGlassTable source="backdrop" presentation="collection" :show-pagination="false" class="items-table">
              <el-table :data="detail.items">
                <template #empty>
                  <LiquidGlassEmptyState compact title="选择要开放的工具" description="从业务方法、已接纳 HTTP API 或已发布 Workflow 中选择。">
                    <LiquidGlassButton v-if="canManage" type="primary" :icon="Plus" @click="openItemDialog">添加工具</LiquidGlassButton>
                  </LiquidGlassEmptyState>
                </template>
                <el-table-column label="对外工具 / 说明" min-width="280">
                  <template #default="{ row }">
                    <div class="item-identity">
                      <code>{{ exposedToolName(row) }}</code>
                      <small v-if="!row.alias" class="item-identity__hint">沿用来源名称</small>
                      <span v-if="row.descriptionOverride">{{ row.descriptionOverride }}</span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="来源资产" min-width="240">
                  <template #default="{ row }">
                    <div class="item-source">
                      <el-tag
                        :type="row.sourceKind === 'CAPABILITY' ? 'primary' : row.sourceKind === 'HTTP_API' ? 'warning' : 'success'"
                        size="small"
                        effect="plain"
                      >
                        {{ row.sourceKind === 'CAPABILITY' ? '业务能力' : row.sourceKind === 'HTTP_API' ? 'HTTP API' : 'Workflow' }}
                      </el-tag>
                      <code>{{ row.sourceRef }}</code>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="风险等级" width="120">
                  <template #default="{ row }">
                    <el-tag v-if="row.riskLevelOverride" :type="riskTone(row.riskLevelOverride)" size="small">
                      {{ riskLabel(row.riskLevelOverride) }}
                    </el-tag>
                    <span v-else class="inherited-risk">继承资产</span>
                  </template>
                </el-table-column>
                <el-table-column label="状态" width="90">
                  <template #default="{ row }">
                    <span class="item-status" :class="{ 'is-enabled': row.enabled }"><i aria-hidden="true" />{{ row.enabled ? '已启用' : '已停用' }}</span>
                  </template>
                </el-table-column>
                <el-table-column v-if="canManage" label="操作" width="80" fixed="right" align="right">
                  <template #default="{ row }">
                    <LiquidGlassButton link type="danger" size="small" @click="removeItem(row)">移除</LiquidGlassButton>
                  </template>
                </el-table-column>
              </el-table>
            </LiquidGlassTable>

            <p v-if="detail.items.length" class="publication-note"><el-icon aria-hidden="true"><CircleCheck /></el-icon>检查通过后发布；不可逆操作需要单独确认。</p>

            <div v-if="previewRows" class="preview-block">
              <h3>解析预览（tools/list 投影）</h3>
              <p class="tab-hint">员工 MCP 按调用权限标识校验。预览基于当前配置，授权前请核对项目和已发布版本。</p>
              <LiquidGlassTable source="backdrop" presentation="collection" :show-pagination="false" class="detail-table">
                <el-table :data="previewRows" size="small" stripe>
                  <el-table-column label="解析" width="90">
                    <template #default="{ row }">
                      <el-tag :type="row.resolvable ? 'success' : 'danger'" size="small">
                        {{ row.resolvable ? '成功' : '失败' }}
                      </el-tag>
                    </template>
                  </el-table-column>
                  <el-table-column label="工具 / 问题" min-width="180">
                    <template #default="{ row }">
                      <template v-if="row.resolvable && row.tool">
                        <div class="cell-stack">
                          <strong>{{ row.tool.name }}</strong>
                          <small>{{ row.tool.description || '暂无描述' }}</small>
                        </div>
                      </template>
                      <span v-else class="problem-text">{{ row.problem || '解析失败' }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="调用权限标识" min-width="225">
                    <template #default="{ row }">
                      <div v-if="row.resolvable && row.tool?.sourceRef" class="cell-stack">
                        <code>{{ row.tool.sourceRef }}</code>
                        <el-button link size="small" :icon="DocumentCopy" @click="copyText(row.tool.sourceRef)">复制权限标识</el-button>
                      </div>
                      <span v-else>无法解析</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="风险级" width="100">
                    <template #default="{ row }">
                      <el-tag v-if="row.resolvable && row.tool" :type="riskTone(row.tool.riskLevel)" size="small">
                        {{ riskLabel(row.tool.riskLevel) }}
                      </el-tag>
                      <span v-else>-</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="inputSchema" min-width="280">
                    <template #default="{ row }">
                      <el-collapse v-if="row.resolvable && row.tool">
                        <el-collapse-item :title="`查看 ${row.tool.name} 的 inputSchema`">
                          <pre class="schema-json">{{ formatJson(row.tool.inputSchema) }}</pre>
                        </el-collapse-item>
                      </el-collapse>
                      <span v-else>-</span>
                    </template>
                  </el-table-column>
                </el-table>
              </LiquidGlassTable>
            </div>

            <div v-if="precheckReport" class="preview-block">
              <h3>预检报告</h3>
              <LiquidGlassNotice
                :type="precheckReport.ok ? 'success' : 'error'"
                :title="precheckReport.ok ? '预检通过，可以发布' : '预检未通过，请先修正条目'"
                :description="`工具 ${precheckReport.toolCount} 个 · 不可逆 ${precheckReport.irreversibleToolCount} 个 · 风险摘要：只读 ${precheckReport.riskSummary.read} / 写入 ${precheckReport.riskSummary.write} / 页面操作 ${precheckReport.riskSummary.page_action} / 不可逆 ${precheckReport.riskSummary.irreversible} / 未知 ${precheckReport.riskSummary.unknown}`"
              />
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="接入与使用" name="connect">
          <div class="tab-body connection-workspace">
            <LiquidGlassTabs v-model="connectionMode" source="backdrop" presentation="underline" class="connection-tabs">
              <!-- 员工使用：员工在自己的 AI 工具里以本人身份调用 -->
              <el-tab-pane label="员工使用" name="employees" lazy>
                <div class="tab-body">
                  <McpEmployeeAccessPanel
                    :publication-id="publicationId"
                    :published="detail.publication.state === 'PUBLISHED' && Boolean(detail.publication.currentRevisionId)"
                  />
                </div>
              </el-tab-pane>

              <!-- Tab 3 凭证 -->
              <el-tab-pane label="客户端接入" name="clients">
                <div class="tab-body">
                  <div class="tab-toolbar">
                    <p class="tab-hint">为应用或共享客户端创建独立凭证，按授权范围调用。</p>
                    <div class="tab-actions">
                      <LiquidGlassButton
                        v-if="canManageClients"
                        type="primary"
                        :icon="Plus"
                        :disabled="detail.publication.state !== 'PUBLISHED'"
                        @click="openClientCreate"
                      >
                        创建凭证
                      </LiquidGlassButton>
                    </div>
                  </div>
                  <LiquidGlassTable source="backdrop" presentation="collection" :show-pagination="false" class="detail-table">
                    <el-table :data="detail.clients" size="small" stripe>
                      <el-table-column prop="name" label="名称" min-width="140" />
                      <el-table-column label="项目 / 环境 / 租户" min-width="210" show-overflow-tooltip>
                        <template #default="{ row }">{{ row.projectCode }} / {{ row.environment }} / {{ row.tenantId }}</template>
                      </el-table-column>
                      <el-table-column label="API Key" width="130">
                        <template #default="{ row }"><code>{{ row.apiKeyPrefix }}…</code></template>
                      </el-table-column>
                      <el-table-column label="状态" width="90">
                        <template #default="{ row }">
                          <el-tag
                            :type="row.state === 'ACTIVE' ? 'success' : row.state === 'EXPIRED' ? 'warning' : 'info'"
                            size="small"
                          >
                            {{ clientStateLabels[row.state] ?? row.state }}
                          </el-tag>
                        </template>
                      </el-table-column>
                      <el-table-column label="启用" width="70">
                        <template #default="{ row }">{{ row.enabled ? '是' : '否' }}</template>
                      </el-table-column>
                      <el-table-column label="角色" min-width="150" show-overflow-tooltip>
                        <template #default="{ row }">{{ row.roles.length ? row.roles.join(', ') : '-' }}</template>
                      </el-table-column>
                      <el-table-column label="工具范围" min-width="150" show-overflow-tooltip>
                        <template #default="{ row }">{{ row.toolScope.length ? row.toolScope.join(', ') : '未限制范围（不可逆工具除外）' }}</template>
                      </el-table-column>
                      <el-table-column prop="expiresAt" label="过期时间" width="170">
                        <template #default="{ row }">{{ formatDateTime(row.expiresAt) }}</template>
                      </el-table-column>
                      <el-table-column prop="lastUsedAt" label="最近调用" width="170">
                        <template #default="{ row }">{{ formatDateTime(row.lastUsedAt) }}</template>
                      </el-table-column>
                      <el-table-column v-if="canManageClients" label="操作" width="150" fixed="right">
                        <template #default="{ row }">
                          <el-button :disabled="row.state !== 'ACTIVE'" link type="primary" size="small" @click="openClientEdit(row)">编辑</el-button>
                          <el-button :disabled="row.state !== 'ACTIVE'" link type="warning" size="small" @click="rotateClient(row)">轮换</el-button>
                          <el-button :disabled="row.state !== 'ACTIVE'" link type="danger" size="small" @click="revokeClient(row)">吊销</el-button>
                        </template>
                      </el-table-column>
                    </el-table>
                  </LiquidGlassTable>
                  <el-collapse class="client-configuration">
                    <el-collapse-item title="接入配置与示例" name="configuration">

                      <LiquidGlassNotice title="将示例中的 <API_KEY> 替换为刚创建的客户端凭证。员工连接请使用「员工使用」入口。" />
                      <dl class="endpoint-list">
                        <div>
                          <dt>MCP 端点</dt>
                          <dd>
                            <code class="inline-code">{{ jsonrpcEndpoint }}</code>
                            <el-button link size="small" :icon="DocumentCopy" @click="copyText(jsonrpcEndpoint)">复制</el-button>
                          </dd>
                        </div>
                        <div>
                          <dt>Manifest</dt>
                          <dd>
                            <code class="inline-code">{{ manifestEndpoint }}</code>
                            <el-button link size="small" :icon="DocumentCopy" @click="copyText(manifestEndpoint)">复制</el-button>
                          </dd>
                        </div>
                        <div><dt>协议</dt><dd>MCP（JSON-RPC 2.0 over HTTP）</dd></div>
                        <div><dt>鉴权</dt><dd><code class="inline-code">Authorization: Bearer &lt;API_KEY&gt;</code></dd></div>
                      </dl>

                      <el-collapse class="onboarding-collapse">
                        <el-collapse-item title="Cursor 接入（~/.cursor/mcp.json）" name="cursor">
                          <CodeSnippetBlock title="~/.cursor/mcp.json" :code="cursorSnippet" @copy="copyText" />
                        </el-collapse-item>
                        <el-collapse-item title="Claude 接入（claude mcp add / Desktop 配置）" name="claude">
                          <CodeSnippetBlock title="claude mcp add" :code="claudeCliSnippet" @copy="copyText" />
                          <LiquidGlassNotice
                            class="snippet-alert"
                            type="warning"
                            title="Claude Desktop 目前仅支持 stdio MCP，可用 mcp-proxy 把 HTTP 端点桥接为 stdio。"
                            source="backdrop"
                          />
                          <CodeSnippetBlock title="claude_desktop_config.json" :code="claudeDesktopSnippet" @copy="copyText" />
                        </el-collapse-item>
                        <el-collapse-item title="curl 自检（modern discover / tools 与 legacy initialize）" name="curl">
                          <CodeSnippetBlock title="curl" :code="curlSnippet" @copy="copyText" />
                        </el-collapse-item>
                      </el-collapse>
                    </el-collapse-item>
                  </el-collapse>
                </div>
              </el-tab-pane>

            </LiquidGlassTabs>
          </div>
        </el-tab-pane>

        <!-- Tab 2 修订 -->
        <el-tab-pane label="版本" name="revisions">
          <div class="tab-body">
            <p class="tab-hint">每次发布保存一个版本。回滚后，新调用使用选定版本。</p>
            <LiquidGlassTable source="backdrop" presentation="collection" :show-pagination="false" class="detail-table">
              <el-table :data="detail.revisions" size="small" stripe :row-class-name="revisionRowClass">
                <el-table-column label="版本" width="100">
                  <template #default="{ row }">
                    <span class="revision-no">r{{ row.revisionNo }}</span>
                    <el-tag v-if="row.id === detail.publication.currentRevisionId" type="success" size="small" class="current-tag">当前</el-tag>
                  </template>
                </el-table-column>
                <el-table-column prop="toolCount" label="工具数" width="90" />
                <el-table-column label="风险摘要" min-width="260">
                  <template #default="{ row }">
                    <span class="risk-summary">
                      只读 {{ parseRiskSummary(row.riskSummaryJson).read }}
                      · 写入 {{ parseRiskSummary(row.riskSummaryJson).write }}
                      · 页面操作 {{ parseRiskSummary(row.riskSummaryJson).page_action }}
                      · 不可逆 {{ parseRiskSummary(row.riskSummaryJson).irreversible }}
                      · 未知 {{ parseRiskSummary(row.riskSummaryJson).unknown }}
                    </span>
                  </template>
                </el-table-column>
                <el-table-column prop="publishedAt" label="发布时间" width="170">
                  <template #default="{ row }">{{ formatDateTime(row.publishedAt) }}</template>
                </el-table-column>
                <el-table-column label="操作" width="100" fixed="right">
                  <template #default="{ row }">
                    <el-button
                      v-if="canManage && row.id !== detail.publication.currentRevisionId
                        && (detail.publication.state === 'PUBLISHED' || detail.publication.state === 'SUSPENDED')"
                      link
                      type="warning"
                      size="small"
                      @click="rollbackRevision(row)"
                    >
                      回滚到此
                    </el-button>
                    <span v-else-if="row.id === detail.publication.currentRevisionId" class="current-text">生效中</span>
                  </template>
                </el-table-column>
              </el-table>
            </LiquidGlassTable>
          </div>
        </el-tab-pane>

      </LiquidGlassTabs>
    </LiquidGlassCard>

    <!-- 添加条目对话框 -->
    <AppDialog
      v-model="itemDialogOpen"
      title="添加工具"
      description="选择来源，配置开放给 AI 工具的名称与说明。"
      width="min(600px, 94vw)"
      :close-on-click-modal="false"
    >
      <el-form label-position="top" v-loading="assetsLoading">
        <el-form-item label="来源类型">
          <el-radio-group v-model="itemForm.sourceKind" @change="handleSourceKindChange">
            <el-radio-button value="CAPABILITY">业务方法</el-radio-button>
            <el-radio-button value="HTTP_API">HTTP API</el-radio-button>
            <el-radio-button value="WORKFLOW">Workflow</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <template v-if="itemForm.sourceKind === 'HTTP_API'">
          <el-form-item required label="所属项目">
            <el-select
              v-model="httpApiProjectId"
              filterable
              placeholder="选择业务项目以读取已接纳的 HTTP API"
              @change="() => { selectedHttpApiRefs = []; void loadAcceptedHttpApis() }"
            >
              <el-option
                v-for="proj in projects"
                :key="proj.id"
                :label="`${proj.name}（${proj.projectCode}）`"
                :value="proj.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="筛选与批量选择">
            <div style="display: flex; width: 100%; gap: 8px; flex-wrap: wrap">
              <el-input
                v-model="httpApiKeyword"
                clearable
                placeholder="按路径、方法或标识搜索（回车刷新，单次最多读取 200 条）"
                style="flex: 1 1 240px"
                @keyup.enter="loadAcceptedHttpApis"
                @clear="loadAcceptedHttpApis"
              />
              <el-button :loading="httpApisLoading" @click="loadAcceptedHttpApis">查询</el-button>
              <el-button :disabled="!httpApis.length" @click="selectAllHttpApis(true)">全选当前 GET</el-button>
              <el-button :disabled="!httpApis.length" @click="selectAllHttpApis(false)">全选当前已接纳</el-button>
            </div>
          </el-form-item>
          <el-form-item required :label="`已接纳 HTTP API（已选 ${selectedHttpApiRefs.length} 项）`">
            <el-select
              v-model="selectedHttpApiRefs"
              multiple
              collapse-tags
              collapse-tags-tooltip
              filterable
              :loading="httpApisLoading"
              placeholder="搜索并勾选一个或多个已接纳且来源已确认的 HTTP API"
            >
              <el-option
                v-for="apiItem in httpApis"
                :key="apiItem.qualifiedName"
                :label="`${apiItem.httpMethod} ${apiItem.routeTemplate}（${apiItem.qualifiedName}）`"
                :value="apiItem.qualifiedName"
              />
            </el-select>
          </el-form-item>
        </template>
        <el-form-item v-else required label="资产">
          <el-select
            v-if="itemForm.sourceKind === 'CAPABILITY'"
            v-model="itemForm.sourceRef"
            filterable
            placeholder="搜索并选择业务方法"
          >
            <el-option
              v-for="tool in tools"
              :key="tool.name"
              :label="`${tool.name}（${tool.title || tool.name}）`"
              :value="tool.name"
            />
          </el-select>
          <el-select
            v-else
            v-model="itemForm.sourceRef"
            filterable
            placeholder="搜索并选择已发布 Workflow"
          >
            <el-option
              v-for="workflow in workflows"
              :key="workflow.id"
              :label="`${workflow.name}（${workflow.keySlug}）`"
              :value="workflow.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item v-if="itemForm.sourceKind !== 'HTTP_API' || selectedHttpApiRefs.length <= 1" label="对外别名（可选）">
          <el-input v-model="itemForm.alias" placeholder="留空使用解析出的默认工具名" />
        </el-form-item>
        <el-form-item v-if="itemForm.sourceKind !== 'HTTP_API' || selectedHttpApiRefs.length <= 1" label="说明覆盖（可选）">
          <el-input v-model="itemForm.descriptionOverride" type="textarea" :rows="2" placeholder="留空使用资产自身描述与业务语义摘要" />
        </el-form-item>
        <el-form-item :required="itemForm.sourceKind === 'WORKFLOW'" label="风险等级">
          <el-select v-model="itemForm.riskLevelOverride" clearable placeholder="业务方法与 HTTP API 可继承（仅允许上调）；Workflow 需选择">
            <el-option label="只读（READ）" value="READ" />
            <el-option label="写入（WRITE）" value="WRITE" />
            <el-option label="页面操作（PAGE_ACTION）" value="PAGE_ACTION" />
            <el-option label="不可逆（IRREVERSIBLE）" value="IRREVERSIBLE" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="itemDialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="itemSubmitting" @click="submitItem">添加</LiquidGlassButton>
      </template>
    </AppDialog>

    <!-- 创建 / 编辑凭证对话框 -->
    <AppDialog
      v-model="clientDialogOpen"
      :title="editingClient ? `编辑凭证：${editingClient.name}` : '创建凭证'"
      description="创建成功后明文 API Key 仅显示一次；留空时不含不可逆工具。使用不可逆工具必须明确选择其名称。"
      width="min(620px, 94vw)"
      :close-on-click-modal="false"
    >
      <el-form label-position="top">
        <el-form-item v-if="!editingClient" required label="名称">
          <el-input v-model="clientForm.name" placeholder="例如 Cursor（个人开发）/ Dify 生产" />
        </el-form-item>
        <template v-if="!editingClient">
          <el-form-item label="项目 ID（可选）">
            <el-input-number v-model="clientForm.projectId" :min="1" controls-position="right" style="width: 100%" />
          </el-form-item>
          <el-form-item required label="项目编码">
            <el-input v-model="clientForm.projectCode" placeholder="必须与 Tool ACL / Runtime 项目范围一致" />
          </el-form-item>
          <el-form-item required label="环境">
            <el-input v-model="clientForm.environment" placeholder="例如 dev / test / prod" />
          </el-form-item>
          <el-form-item required label="租户">
            <el-input v-model="clientForm.tenantId" placeholder="签入 Runtime 的可信 tenantId" />
          </el-form-item>
        </template>
        <LiquidGlassNotice
          v-else
          type="info"
          :title="`作用域不可变：${clientForm.projectCode} / ${clientForm.environment} / ${clientForm.tenantId}`"
          source="backdrop"
        />
        <el-form-item required label="Tool ACL 角色">
          <el-select v-model="clientForm.roles" multiple filterable placeholder="只能选择调用权限中已管理的角色">
            <el-option v-for="role in aclRoleOptions" :key="role" :label="role" :value="role" />
          </el-select>
        </el-form-item>
        <el-form-item label="工具范围">
          <el-select
            v-model="clientForm.toolScope"
            multiple
            filterable
            placeholder="留空不含不可逆工具，请按需明确选择"
          >
            <el-option v-for="name in availableToolNames" :key="name" :label="name" :value="name" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editingClient" label="启用">
          <el-switch v-model="clientForm.enabled" />
        </el-form-item>
        <el-form-item label="过期时间">
          <el-date-picker
            v-model="clientForm.expiresAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="留空表示永不过期"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="clientDialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="clientSubmitting" @click="submitClient">
          {{ editingClient ? '保存' : '创建' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>

    <!-- 一次性明文 API Key 对话框 -->
    <AppDialog
      v-model="keyDialogOpen"
      title="API Key 已生成"
      width="min(640px, 94vw)"
      :close-on-click-modal="false"
      :show-close="false"
    >
      <LiquidGlassNotice
        type="warning"
        title="请立即复制并妥善保存，关闭后将不再显示。"
        source="backdrop"
      />
      <div class="apikey-box">
        <code>{{ issuedKey?.plaintextApiKey }}</code>
        <el-button type="primary" :icon="DocumentCopy" @click="copyText(issuedKey?.plaintextApiKey ?? '')">复制</el-button>
      </div>
      <p v-if="issuedKey?.note" class="apikey-note">{{ issuedKey.note }}</p>
      <template #footer>
        <LiquidGlassButton type="primary" @click="keyDialogOpen = false">已保存</LiquidGlassButton>
      </template>
    </AppDialog>

    <!-- 编辑发布信息对话框 -->
    <AppDialog v-model="editVisible" title="编辑发布信息" width="min(560px, 94vw)" :close-on-click-modal="false">
      <el-form label-position="top">
        <el-form-item required label="名称">
          <el-input v-model="editForm.name" />
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="editForm.description" type="textarea" :rows="3" />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="editVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="editSubmitting" @click="submitEdit">保存</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>

<style scoped lang="scss">
.publication-detail {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 14px;
}

.detail-back {
  align-self: flex-start;
  min-height: 28px;
  margin-left: 2px;
  font-size: 12px;
}

.publication-workspace {
  padding: 0;
}

.detail-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
  padding: 26px 28px 22px;
}

.detail-title {
  flex: 1;
  min-width: 0;
}

.detail-loading {
  padding: 24px;
}

.detail-title h2 {
  margin: 0;
  color: var(--text-primary);
  font-size: 23px;
  font-weight: 650;
  letter-spacing: -0.035em;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.detail-eyebrow {
  margin: 0 0 8px;
  color: var(--brand-on-surface);
  font-size: 11px;
  font-weight: 650;
  letter-spacing: 0.08em;
}

.detail-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.detail-description {
  margin: 10px 0 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.detail-updated {
  margin: 10px 0 0;
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.detail-actions {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 20px;
  padding-top: 20px;
}

.archive-action {
  color: var(--status-danger);
}

.detail-overview {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 18px 28px;
  padding: 16px 28px;
  border-block: 1px solid var(--border-divider);
}

.detail-facts {
  display: flex;
  flex-wrap: wrap;
  gap: 14px 28px;
  margin: 0;

  > div {
    display: flex;
    align-items: baseline;
    gap: 10px;
  }

  dt {
    color: var(--text-muted);
    font-size: 12px;
  }

  dd {
    margin: 0;
    color: var(--text-primary);
    font-size: 14px;
    font-weight: 650;
    font-variant-numeric: tabular-nums;
  }

  dd span {
    margin-left: 4px;
    color: var(--text-muted);
    font-size: 11px;
    font-weight: 400;
  }
}

.detail-endpoint {
  display: flex;
  min-width: 0;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  color: var(--text-muted);
  font-size: 11px;

  code {
    color: var(--text-secondary);
    font-family: var(--font-family-mono);
    font-size: 11px;
    overflow-wrap: anywhere;
  }

  .liquid-glass-button {
    margin: 0;
    font-size: 12px;
  }
}

.detail-tabs {
  min-width: 0;
  margin-inline: 28px;
}

.tab-body {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 18px;
  padding-block: 24px;
}

.connection-workspace { padding-block: 12px 0; }
.connection-workspace .tab-body { padding-block: 16px 24px; }

.tab-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
}

.tab-heading h3 {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0 0 6px;
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 650;

  span {
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 500;
  }
}

.tab-hint {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.65;
}

.tab-actions {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  align-items: center;
  gap: 20px;
}

.items-table {
  --row-height: 84px;
}

.items-table,
.detail-table {
  flex: none;
}

.item-identity,
.item-source {
  display: flex;
  min-width: 0;
  flex-direction: column;
  align-items: flex-start;
  gap: 7px;
  padding-block: 8px;

  code {
    font-family: var(--font-family-mono);
    font-size: 12px;
    line-height: 1.6;
    overflow-wrap: anywhere;
  }
}

.item-identity {
  code,
  strong {
    color: var(--text-primary);
    font-weight: 600;
  }

  .item-identity__hint {
    color: var(--text-tertiary, var(--text-secondary));
    font-size: 11px;
  }

  span {
    color: var(--text-secondary);
    font-size: 12px;
    line-height: 1.6;
  }
}

.item-source code,
.inherited-risk {
  color: var(--text-muted);
  font-size: 11px;
}

.item-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  font-size: 12px;
  white-space: nowrap;

  i {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: currentColor;
  }

  &.is-enabled {
    color: var(--status-success);
  }
}

.publication-note {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  margin: 0;
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.7;

  .el-icon {
    flex-shrink: 0;
    margin-top: 3px;
    font-size: 13px;
  }
}

.cell-stack strong,
.cell-stack small {
  display: block;
}

.cell-stack small {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 12px;
}

.problem-text {
  color: var(--status-danger, var(--el-color-danger));
  font-size: 12px;
}

.preview-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 6px;
  border-top: 1px dashed var(--border-divider);
}

.preview-block h3 {
  margin: 0;
  color: var(--text-primary);
  font-size: 14px;
}

.schema-json {
  max-height: 240px;
  overflow: auto;
  margin: 0;
  padding: 10px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-md);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 12px;
}

.revision-no {
  margin-right: 6px;
  color: var(--text-primary);
  font-weight: 600;
}

.current-tag {
  margin-left: 4px;
}

.current-text {
  color: var(--text-muted);
  font-size: 12px;
}

.risk-summary {
  color: var(--text-secondary);
  font-size: 12px;
}

:deep(.el-table .is-current) {
  background: var(--surface-glass-selected);
}

.inline-code {
  overflow-wrap: anywhere;
  word-break: break-word;
}

.endpoint-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 18px;
  margin: 0;

  > div {
    display: grid;
    gap: 3px;
    min-width: 0;
    padding: 10px 12px;
    border: 1px solid var(--border-glass-edge);
    border-radius: var(--radius-md);
    background: var(--surface-glass-inset);
  }

  dt {
    color: var(--text-muted);
    font-size: 12px;
  }

  dd {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
    margin: 0;
    color: var(--text-primary);
    font-size: 13px;
  }
}

.onboarding-collapse {
  min-width: 0;
  --el-collapse-header-bg-color: transparent;
  --el-collapse-content-bg-color: transparent;
}

.snippet-alert {
  margin: 10px 0;
}

.apikey-box {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 14px 0;
  padding: 12px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
}

.apikey-box code {
  flex: 1;
  overflow-wrap: anywhere;
  word-break: break-all;
  user-select: all;
}

.apikey-note {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
}

@media (max-width: 900px) {
  .endpoint-list {
    grid-template-columns: minmax(0, 1fr);
  }

  .detail-header,
  .tab-toolbar {
    flex-direction: column;
    align-items: stretch;
  }

  .detail-actions,
  .tab-actions {
    justify-content: flex-start;
  }

  .detail-actions {
    padding-top: 0;
  }
}

@media (max-width: 600px) {
  .detail-header {
    gap: 18px;
    padding: 20px 18px;
  }

  .detail-title h2 {
    font-size: 20px;
  }

  .detail-overview {
    padding: 14px 18px;
  }

  .detail-facts {
    gap: 12px 18px;
  }

  .detail-tabs {
    margin-inline: 18px;
  }

  .detail-actions,
  .tab-actions {
    gap: 16px;
  }
}
</style>
