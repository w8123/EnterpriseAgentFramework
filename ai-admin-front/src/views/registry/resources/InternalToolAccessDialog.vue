<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ArrowRight, CircleCheck, InfoFilled, Search, SwitchButton, WarningFilled } from '@element-plus/icons-vue'
import {
  getInternalTools,
  listInternalApplications,
  listMarketConditionOptions,
  previewInternalTools,
  previewInternalWrite,
  saveInternalTools,
  type InternalApplication,
  type InternalTool,
  type InternalToolAccess,
  type InternalToolChange,
  type InternalToolReview,
  type InternalWriteGrant,
  type MarketConditionOption,
  type ResourceWorkspace,
} from '@/api/projectBusinessResources'
import { ElMessage } from 'element-plus'
import { conditionKey, describeCondition, newCondition, readCondition } from './writeCondition'
import { isCurrentResource, moduleLabels, UNASSIGNED } from './resourceModel'
import { channelLabels, policyLabel, policyLabels, type WriteChannel, type WritePolicy } from '@/utils/businessWritePolicy'
import InternalWriteVersionPicker from './InternalWriteVersionPicker.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'

const props = defineProps<{ workspace: ResourceWorkspace; writable: boolean; scope?: string }>()
const emit = defineEmits<{ close: []; saved: [] }>()

type Selected = Pick<InternalTool, 'sourceKind' | 'sourceRef'>
type Row = Selected & {
  name: string
  riskLevel?: string
  module?: string
  ready?: boolean
  saved?: InternalTool
  reviewed?: InternalTool
}
type BatchAction =
  | { kind: 'select'; readIds: string[]; writeIds: string[] }
  | { kind: 'deselect'; ids: string[] }

const key = (row: Selected) => row.sourceKind + ':' + row.sourceRef
const appKey = (item: InternalApplication) => item.kind + ':' + item.id

const loaded = ref<InternalToolAccess>()
const enabled = ref(false)
const pages = ref(false)
const allowProject = ref(false)
const candidateError = ref(false)
const recipients = ref<string[]>([])
const applications = ref(new Map<string, InternalApplication & { name: string }>())
const appLabel = (id: string) => [applications.value.get(id)?.name, applications.value.get(id)?.projectCode, id].filter(Boolean).join(' · ')
const missing = computed(() => recipients.value.filter(id => !applications.value.has(id)))
const removed = computed(() => loaded.value?.applications.map(appKey).filter(id => !recipients.value.includes(id)) ?? [])

const selected = ref<string[]>([])
const selectedKeys = computed(() => new Set(selected.value))
const batches = shallowRef<BatchAction[]>([])
const lastBatch = computed(() => batches.value[batches.value.length - 1])
const batchReads = computed(() => new Set(batches.value.flatMap(b => (b.kind === 'select' ? b.readIds : []))))
const batchWrites = computed(() => new Set(batches.value.flatMap(b => (b.kind === 'select' ? b.writeIds : []))))

const confirmedWrites = ref(false)
const reviewFilter = ref<'changes' | 'all' | 'batch'>('changes')
const showFingerprints = ref(false)
const otherGrantsOpen = ref(false)
const writeBuilderOpen = ref(false)

const moduleFilter = ref('')
const operationFilter = ref('')
const names = computed(() => moduleLabels(props.workspace))
const modules = computed(() => props.workspace.modules.filter(m => m.status !== 'ARCHIVED'))
const maxOperations = 5000
const page = ref(1)
const pageSize = 50
const keyword = ref('')
const error = ref('')
const issues = shallowRef(new Map<string, string>())
const blocked = computed(() => Array.from(issues.value.keys()).filter(id => selectedKeys.value.has(id)))
const blockedAdditions = computed(() => blocked.value.filter(id => !catalog.value.get(id)?.saved))

function showBlocked() {
  keyword.value = ''
  moduleFilter.value = ''
  operationFilter.value = 'blocked'
  page.value = 1
}

function excludeBlockedAdditions() {
  if (busy.value || review.value || !props.writable) return
  const skip = new Set(blockedAdditions.value)
  selected.value = selected.value.filter(id => !skip.has(id))
}

function resetFilters() {
  moduleFilter.value = ''
  operationFilter.value = ''
  keyword.value = ''
  page.value = 1
}

const hasActiveFilter = computed(() => Boolean(moduleFilter.value || operationFilter.value || keyword.value.trim()))

const busy = ref(false)
const review = ref(false)
const reviewed = ref<InternalToolReview>()
const clearMissing = ref(false)

const catalog = computed(() => {
  const rows = new Map<string, Row>()
  for (const item of props.workspace.resources) {
    if (!isCurrentResource(item) || item.subjectType === 'PAGE') continue
    const row: Row = {
      sourceKind: item.subjectType === 'BUSINESS_METHOD' ? 'CAPABILITY' : 'HTTP_API',
      sourceRef: item.qualifiedName,
      name: item.title,
      riskLevel: item.riskLevel,
      module: item.primaryModuleKey || UNASSIGNED,
      ready: item.status === 'ACCEPTED' && (item.subjectType === 'HTTP_API'
        || (item.methodEnabled === true && item.sourceAvailability === 'READY')),
    }
    rows.set(key(row), row)
  }
  for (const saved of loaded.value?.operations || []) {
    const row = rows.get(key(saved))
    if (row) row.saved = saved
  }
  return rows
})

// Old releases can contain grants which no longer have a catalog owner.
// Never re-create a catalog row from an authorization snapshot.
const inCatalog = (op: Selected) => catalog.value.has(key(op))
const missingGrants = computed(() => loaded.value && (
  !loaded.value.operations.every(inCatalog) || !loaded.value.writeGrants.every(inCatalog)))

const writes = ref<InternalWriteGrant[]>([])
const agent = ref('')
const operation = ref('')
const writeError = ref('')
const candidateVersion = ref('')
const policy = ref<WritePolicy>('CONFIRM_APPROVAL_RESUME')
const channels = ref<WriteChannel[]>(['PERSONAL'])
const conditionForm = ref(newCondition())
const condition = computed(() => readCondition(conditionForm.value))
const marketChoices = ref<MarketConditionOption[]>([])
const marketBusy = ref(false)
const marketError = ref('')
let marketRequest = 0

watch([agent, operation, candidateVersion], () => {
  marketRequest++
  marketBusy.value = false
  marketChoices.value = []
  marketError.value = ''
  for (const read of conditionForm.value.reads) if (read.sourceKind === 'MARKET_API') read.sourceRef = ''
})

async function openMarket(open: boolean) {
  if (!open || marketBusy.value || busy.value) return
  const op = catalog.value.get(operation.value)
  if (!agent.value || !op || !/^[1-9][0-9]{0,18}$/.test(candidateVersion.value)) {
    marketError.value = '请先选定目标助手、修改操作并填入草稿版本号。'
    return
  }
  const request = ++marketRequest
  marketBusy.value = true
  marketError.value = ''
  try {
    const { data } = await listMarketConditionOptions(props.workspace.projectCode, {
      agentId: agent.value,
      candidateVersion: candidateVersion.value,
      sourceKind: op.sourceKind,
      sourceRef: op.sourceRef,
    })
    if (request !== marketRequest) return
    if (!Array.isArray(data) || !data.every(opt => [opt.connectionId, opt.operationId, opt.revision]
      .every(id => typeof id === 'string' && /^[1-9][0-9]{0,18}$/.test(id)))) throw new Error()
    marketChoices.value = data
    if (!data.length) marketError.value = '该草稿版本未绑定 API 市场连接。'
  } catch {
    if (request === marketRequest) {
      marketChoices.value = []
      marketError.value = '无法读取该版本的市场绑定，请核对草稿版本和写操作声明。'
    }
  } finally {
    if (request === marketRequest) marketBusy.value = false
  }
}

const matchingChannels = (items: WriteChannel[]) => JSON.stringify([...items].sort())
const channelText = (items: WriteChannel[]) => items.map(c => channelLabels[c]).join('、')
const canPreview = computed(() => (conditionForm.value.mode === 'none' || (!!condition.value && policy.value !== 'BLOCK'))
  && (!condition.value || (!marketBusy.value && [condition.value.primary, condition.value.subtract]
    .every(read => read?.sourceKind !== 'MARKET_API' || marketChoices.value.some(item => item.connectionId === read.sourceRef))))
  && !!agent.value && !!operation.value && !!channels.value.length
  && /^[1-9][0-9]{0,18}$/.test(candidateVersion.value))

const agents = computed(() => Array.from(applications.value.values()).filter(app => app.kind === 'AGENT'))
const writeOperations = computed(() => Array.from(catalog.value.values()).filter(op => op.riskLevel === 'WRITE'))
const writeKey = (grant: InternalWriteGrant) => JSON.stringify([
  grant.agentId, grant.agentVersion, key(grant), grant.version, grant.name,
  grant.candidateDigest, grant.policy, matchingChannels(grant.channels), conditionKey(grant.condition),
])
const revoked = computed(() => loaded.value?.writeGrants.filter(
  old => inCatalog(old) && (!enabled.value || !writes.value.some(w => writeKey(old) === writeKey(w))),
) ?? [])

const visible = computed<Row[]>(() => {
  if (review.value && reviewed.value) {
    return reviewed.value.operations.map(op => ({
      ...op,
      name: catalog.value.get(key(op))?.name || op.name,
      module: catalog.value.get(key(op))?.module,
      saved: catalog.value.get(key(op))?.saved,
      reviewed: op,
    }))
  }
  const term = keyword.value.trim().toLowerCase()
  return Array.from(catalog.value.values()).filter(item => {
    if (review.value || !props.writable) return selectedKeys.value.has(key(item))
    if (moduleFilter.value && item.module !== moduleFilter.value) return false
    switch (operationFilter.value) {
      case 'READ':
      case 'WRITE':
      case 'IRREVERSIBLE':
        if (item.riskLevel !== operationFilter.value) return false
        break
      case 'blocked':
        if (!issues.value.has(key(item)) || !selectedKeys.value.has(key(item))) return false
        break
      case 'selected':
        if (!selectedKeys.value.has(key(item))) return false
        break
      case 'unselected':
        if (selectedKeys.value.has(key(item))) return false
        break
      case 'batch':
        if (!batchWrites.value.has(key(item))) return false
        break
    }
    return (item.name + ' ' + item.sourceRef).toLowerCase().includes(term)
  })
})

const reviewChanges = computed(() => visible.value.filter(({ reviewed: op, saved }) => op && (
  !saved || op.version !== saved.version || op.riskLevel !== saved.riskLevel || op.riskLevel === 'WRITE'
  || op.inputDefaults?.revision !== saved.inputDefaults?.revision
  || op.inputDefaults?.contractHash !== saved.inputDefaults?.contractHash
)))

const addedCount = computed(() => selected.value.filter(id => !catalog.value.get(id)?.saved).length)
const dropped = computed(() => loaded.value?.operations.filter(op => inCatalog(op) && !selectedKeys.value.has(key(op))) ?? [])

const filtered = computed(() => {
  if (!review.value) return visible.value
  if (reviewFilter.value === 'batch') return visible.value.filter(item => batchWrites.value.has(key(item)))
  if (reviewFilter.value === 'changes') return reviewChanges.value
  return visible.value
})
const currentRows = computed(() => filtered.value.slice((page.value - 1) * pageSize, page.value * pageSize))

const filterSelection = computed(() => {
  const eligible: Row[] = []
  const unselectedReads: string[] = []
  const unselectedWrites: string[] = []
  const selectedIds: string[] = []
  let skipped = 0
  let restricted = 0

  for (const row of visible.value) {
    const id = key(row)
    const isChosen = selectedKeys.value.has(id)
    if (row.riskLevel === 'IRREVERSIBLE') {
      if (!isChosen) restricted++
      continue
    }
    const isEligible = Boolean(row.ready) && !issues.value.has(id)
      && (row.riskLevel === 'READ' || (allowProject.value && row.riskLevel === 'WRITE'))
    if (!isEligible) {
      if (!isChosen && (row.riskLevel !== 'WRITE' || allowProject.value)) skipped++
      continue
    }
    eligible.push(row)
    if (isChosen) {
      selectedIds.push(id)
    } else if (row.riskLevel === 'READ') {
      unselectedReads.push(id)
    } else if (row.riskLevel === 'WRITE') {
      unselectedWrites.push(id)
    }
  }

  const unselectedCount = unselectedReads.length + unselectedWrites.length
  const allSelected = eligible.length > 0 && unselectedCount === 0
  const someSelected = selectedIds.length > 0 && unselectedCount > 0
  const exceedsLimit = !allSelected && selected.value.length + unselectedCount > maxOperations

  return {
    eligible,
    unselectedReads,
    unselectedWrites,
    unselectedCount,
    selectedIds,
    allSelected,
    someSelected,
    exceedsLimit,
    skipped,
    restricted,
  }
})

const canToggleSelectAll = computed(() => props.writable && enabled.value && !busy.value && !review.value
  && filterSelection.value.eligible.length > 0
  && !filterSelection.value.exceedsLimit)

function toggleSelectAllFiltered() {
  if (!canToggleSelectAll.value) return
  const meta = filterSelection.value
  if (meta.allSelected) {
    const remove = new Set(meta.selectedIds)
    selected.value = selected.value.filter(id => !remove.has(id))
    batches.value = [...batches.value, { kind: 'deselect', ids: meta.selectedIds }]
    return
  }
  // Capture exact keys, never a module rule. Later searches or newly synced rows cannot expand the grant.
  const readIds = meta.unselectedReads
  const writeIds = meta.unselectedWrites
  if (!readIds.length && !writeIds.length) return
  selected.value = [...selected.value, ...readIds, ...writeIds]
  batches.value = [...batches.value, { kind: 'select', readIds, writeIds }]
}

function undoBatch() {
  if (!props.writable || !enabled.value || busy.value || review.value || !lastBatch.value) return
  const action = lastBatch.value
  batches.value = batches.value.slice(0, -1)
  if (action.kind === 'select') {
    const undo = new Set([...action.readIds, ...action.writeIds])
    selected.value = selected.value.filter(id => !undo.has(id))
  } else {
    const restore = action.ids.filter(id => !selectedKeys.value.has(id) && catalog.value.has(id))
    if (selected.value.length + restore.length <= maxOperations) {
      selected.value = [...selected.value, ...restore]
    }
  }
}

watch(selectedKeys, keys => {
  // A manually deselected and reselected row no longer belongs to the original batch.
  if (batches.value.length) {
    batches.value = batches.value.map(b => (
      b.kind === 'select'
        ? { kind: 'select' as const, readIds: b.readIds.filter(id => keys.has(id)), writeIds: b.writeIds.filter(id => keys.has(id)) }
        : { kind: 'deselect' as const, ids: b.ids.filter(id => !keys.has(id)) }
    )).filter(b => (b.kind === 'select' ? (b.readIds.length + b.writeIds.length) > 0 : b.ids.length > 0))
  }
  if (!batchWrites.value.size && operationFilter.value === 'batch') operationFilter.value = ''
  if (!blocked.value.length && operationFilter.value === 'blocked') operationFilter.value = ''
}, { flush: 'sync' })

watch([keyword, moduleFilter, operationFilter, review, reviewFilter], () => { page.value = 1 })
watch(review, next => {
  confirmedWrites.value = false
  showFingerprints.value = false
  if (next) {
    reviewFilter.value = reviewChanges.value.length > 0 ? 'changes' : 'all'
  }
})
watch(() => Boolean(candidateError.value || missing.value.length || (review.value && (recipients.value.length || writes.value.length || revoked.value.length || removed.value.length))), shouldOpen => {
  if (shouldOpen) otherGrantsOpen.value = true
}, { immediate: true })

const chosen = computed(() => selected.value.map(id => catalog.value.get(id)))
const readCount = computed(() => reviewed.value
  ? reviewed.value.operations.filter(op => op.riskLevel === 'READ').length
  : chosen.value.filter(row => row?.riskLevel === 'READ').length)
const writeCount = computed(() => (reviewed.value?.operations ?? chosen.value).filter(row => row?.riskLevel === 'WRITE').length)
const progressPercent = computed(() => (selected.value.length ? Math.max(3, Math.min(100, Math.round((selected.value.length / maxOperations) * 100))) : 0))

const batchSummary = computed(() => {
  const counts = new Map<string, number>()
  for (const id of batchWrites.value) {
    const module = catalog.value.get(id)?.module || UNASSIGNED
    counts.set(module, (counts.get(module) ?? 0) + 1)
  }
  return Array.from(counts, ([id, count]) => (names.value.get(id) || '未归类') + ' ' + count + ' 项').join('、')
})

const conflict = computed(() => {
  if (!enabled.value) return ''
  if (!allowProject.value && !recipients.value.length && !writes.value.length) {
    return revoked.value.length ? '如需撤销全部开放，请直接关闭「开启能力开放」。' : '请至少开启本系统 AI 助手，或在「跨系统共享（高级）」中选择目标助手/流程。'
  }
  if (!allowProject.value && !recipients.value.length && selected.value.length) {
    return '已勾选查询类功能，请开启本系统 AI 助手，或在「跨系统共享（高级）」中指定接收助手/流程。'
  }
  if (writes.value.length > 200 || writes.value.some(item => !applications.value.has('AGENT:' + item.agentId))) {
    return '请先核对跨系统修改特批，最多保留 200 项。'
  }
  if (recipients.value.length > 200 || missing.value.length) {
    return '请先核对共享接收的助手/流程，最多选择 200 个当前可用的对象。'
  }
  if (recipients.value.length && !readCount.value) {
    return '共享给其他助手/流程时，至少需要勾选一项仅查询功能。'
  }
  if (!allowProject.value && (pages.value || selected.value.length !== readCount.value)) {
    return '未开启本系统 AI 助手时，请取消「同时允许操作页面」和可修改类功能。'
  }
  if (!pages.value && !selected.value.length && !writes.value.length) {
    return '请至少勾选一项业务功能、开启允许操作页面，或添加跨系统修改特批。'
  }
  if (selected.value.length > maxOperations || !chosen.value.every(Boolean)) {
    return '请重新核对所选业务功能与来源。'
  }
  return ''
})

const valid = computed(() => !!loaded.value && props.writable && !busy.value && !error.value && !conflict.value
  && (!review.value || !enabled.value || !batchWrites.value.size || confirmedWrites.value)
  && (!enabled.value || !missingGrants.value || clearMissing.value))

let generation = 0
onBeforeUnmount(() => { ++generation; ++marketRequest })

function check(data: InternalToolAccess) {
  if (data.projectId !== props.workspace.projectId || data.projectCode !== props.workspace.projectCode
    || !Number.isSafeInteger(data.revision) || !Array.isArray(data.operations) || !Array.isArray(data.applications)
    || !Array.isArray(data.writeGrants) || !data.writeGrants.every(validGrant)
    || typeof data.allowProject !== 'boolean' || typeof data.enabled !== 'boolean' || typeof data.pagesEnabled !== 'boolean') {
    throw new Error()
  }
}

function validGrant(item: InternalWriteGrant) {
  return !!item?.agentId && /^[1-9][0-9]{0,18}$/.test(item.agentVersion) && !!item.sourceRef && !!item.name
    && (!item.condition || [item.condition.primary, item.condition.subtract]
      .filter(Boolean).every(read => !!read?.version && /^[a-f0-9]{64}$/.test(read.version)))
    && /^[a-f0-9]{64}$/.test(item.candidateDigest) && Object.prototype.hasOwnProperty.call(policyLabels, item.policy)
    && Array.isArray(item.channels) && !!item.channels.length && item.channels.every(c => Object.prototype.hasOwnProperty.call(channelLabels, c))
    && (item.sourceKind === 'HTTP_API' || item.sourceKind === 'CAPABILITY') && /^[a-f0-9]{64}$/.test(item.version)
}

async function addWrite() {
  const row = catalog.value.get(operation.value)
  const app = applications.value.get('AGENT:' + agent.value)
  if (busy.value || !canPreview.value || review.value || !enabled.value || !props.writable || !app || row?.riskLevel !== 'WRITE') return
  const request = ++generation
  busy.value = true
  writeError.value = ''
  try {
    const candidate = candidateVersion.value
    const { data } = await previewInternalWrite(props.workspace.projectCode, {
      agentId: app.id,
      sourceKind: row.sourceKind,
      sourceRef: row.sourceRef,
      candidateVersion: candidate,
      policy: policy.value,
      channels: [...channels.value],
      ...(condition.value ? { condition: condition.value } : {}),
    })
    if (request !== generation) return
    if (!validGrant(data) || data.agentId !== app.id || key(data) !== key(row)
      || data.agentVersion !== candidate || data.policy !== policy.value
      || conditionKey(data.condition, false) !== conditionKey(condition.value, false)
      || matchingChannels(data.channels) !== matchingChannels(channels.value)) throw new Error()
    const remaining = writes.value.filter(item => item.agentId !== app.id || key(item) !== key(row)
      || item.agentVersion !== data.agentVersion)
    writes.value = [...remaining, data]
    conditionForm.value = newCondition()
    operation.value = ''
    policy.value = 'CONFIRM_APPROVAL_RESUME'
    channels.value = ['PERSONAL']
    writeBuilderOpen.value = false
  } catch (cause) {
    if (request === generation) {
      writeError.value = (cause as { response?: { data?: { message?: string } } }).response?.data?.message
        || '无法校验草稿版本、入口或写操作声明。项目助手请选择所属项目助手入口，独立助手请选择个人工作台或已获授权的宿主入口。'
    }
  } finally {
    if (request === generation) busy.value = false
  }
}

async function load() {
  const request = ++generation
  busy.value = true
  error.value = ''
  page.value = 1
  keyword.value = ''
  moduleFilter.value = props.scope || ''
  operationFilter.value = ''
  batches.value = []
  issues.value = new Map()
  edit()
  loaded.value = undefined
  try {
    const [{ data }, candidates] = await Promise.all([
      getInternalTools(props.workspace.projectCode),
      props.writable ? listInternalApplications(props.workspace.projectCode).catch(() => null) : null,
    ])
    if (generation !== request) return
    check(data)
    candidateError.value = props.writable && !Array.isArray(candidates?.data)
    applications.value = new Map(((!candidateError.value && candidates?.data) || []).map(item => [appKey(item), item]))
    recipients.value = data.applications.map(appKey)
    clearMissing.value = false
    writes.value = data.writeGrants.filter(inCatalog)
    conditionForm.value = newCondition()
    agent.value = ''
    candidateVersion.value = ''
    policy.value = 'CONFIRM_APPROVAL_RESUME'
    channels.value = ['PERSONAL']
    operation.value = ''
    writeError.value = ''
    allowProject.value = data.allowProject
    enabled.value = data.enabled
    pages.value = data.pagesEnabled
    selected.value = data.operations.filter(inCatalog).map(key)
    loaded.value = data
  } catch {
    if (generation === request) error.value = '无法读取当前系统的能力开放配置，请重新读取。'
  } finally {
    if (generation === request) busy.value = false
  }
}

function edit() {
  review.value = false
  reviewed.value = undefined
}

function selection(revision: number): InternalToolChange {
  return {
    revision,
    enabled: enabled.value,
    pagesEnabled: enabled.value && pages.value,
    allowProject: enabled.value && allowProject.value,
    writeGrants: enabled.value ? writes.value : [],
    applications: enabled.value ? recipients.value.map(id => {
      const { kind, id: appId } = applications.value.get(id)!
      return { kind, id: appId }
    }) : [],
    operations: enabled.value ? selected.value.map(id => {
      const { sourceKind, sourceRef } = catalog.value.get(id)!
      return { sourceKind, sourceRef }
    }) : [],
  }
}

function validDefaults(op: InternalTool) {
  const defaults = op.inputDefaults
  return defaults == null || (allowProject.value && op.riskLevel === 'READ'
    && Number.isSafeInteger(defaults.revision) && defaults.revision >= 0
    && /^[a-f0-9]{64}$/.test(defaults.contractHash)
    && Array.isArray(defaults.fields) && defaults.fields.length > 0
    && defaults.fields.every(field => typeof field?.key === 'string' && field.key.trim()))
}

function validReview(data: InternalToolReview) {
  return data.projectId === props.workspace.projectId && data.projectCode === props.workspace.projectCode
    && data.revision === loaded.value?.revision && /^[a-f0-9]{64}$/.test(data.reviewDigest)
    && Array.isArray(data.operations) && data.operations.length === selected.value.length
    && data.operations.every((op, i) => op?.available === true && key(op) === selected.value[i]
      && typeof op.name === 'string' && op.name.trim() && ['READ', 'WRITE'].includes(op.riskLevel)
      && /^[a-f0-9]{64}$/.test(op.version) && validDefaults(op))
}

// Never use a failed preview as authorization. Only attach diagnostics to exact submitted keys.
function showReviewIssues(cause: unknown) {
  const response = (cause as {
    response?: {
      status?: number
      data?: {
        code?: string
        selectedCount?: number
        blockedCount?: number
        issues?: Array<Selected & { message: string }>
      }
    }
  })?.response
  const data = response?.data
  if (response?.status !== 422 || data?.code !== 'INTERNAL_TOOL_REVIEW_BLOCKED'
    || data.selectedCount !== selected.value.length || !Array.isArray(data.issues)
    || !data.issues.length || data.issues.length !== data.blockedCount) return false
  const next = new Map<string, string>()
  for (const row of data.issues) {
    if (!row || !['CAPABILITY', 'HTTP_API'].includes(row.sourceKind) || typeof row.sourceRef !== 'string'
      || !selectedKeys.value.has(key(row)) || next.has(key(row))
      || typeof row.message !== 'string' || !row.message.trim()) return false
    next.set(key(row), row.message)
  }
  issues.value = next
  showBlocked()
  return true
}

async function beginReview() {
  if (!valid.value || review.value || !loaded.value) return
  if (!enabled.value || !selected.value.length) {
    review.value = true
    return
  }
  const request = ++generation
  busy.value = true
  try {
    const { data } = await previewInternalTools(props.workspace.projectCode, selection(loaded.value.revision))
    if (request !== generation) return
    if (!validReview(data)) throw new Error()
    const changed = data.operations.find(op => batchReads.value.has(key(op)) && op.riskLevel !== 'READ')
    if (changed) {
      error.value = '批量勾选的“' + changed.name + '”已不是仅查询功能，请重新读取并逐项核对。'
      return
    }
    const reclassified = data.operations.find(op => batchWrites.value.has(key(op)) && op.riskLevel !== 'WRITE')
    if (reclassified) {
      error.value = '批量勾选的“' + reclassified.name + '”已不是可修改功能，请重新读取并核对共享查询范围。'
      return
    }
    issues.value = new Map()
    if (operationFilter.value === 'blocked') operationFilter.value = ''
    reviewed.value = data
    review.value = true
  } catch (cause) {
    if (request === generation && !showReviewIssues(cause)) {
      error.value = (cause as { response?: { data?: { message?: string } } }).response?.data?.message
        || '无法核对当前操作版本和开放范围，请重新读取。'
    }
  } finally {
    if (request === generation) busy.value = false
  }
}

async function save() {
  if (!valid.value || !review.value || !loaded.value) return
  const request = ++generation
  const revision = loaded.value.revision
  const scope = reviewed.value
  busy.value = true
  try {
    if (enabled.value && selected.value.length && (!scope || !validReview(scope))) throw new Error()
    const { data } = await saveInternalTools(props.workspace.projectCode, {
      ...selection(revision),
      ...(scope ? { reviewDigest: scope.reviewDigest } : {}),
    })
    if (generation !== request) return
    check(data)
    if (data.revision !== revision + 1 || data.enabled !== enabled.value || (!enabled.value && data.writeGrants.length) || (enabled.value && (
      data.allowProject !== allowProject.value || data.applications.length !== recipients.value.length
      || !data.applications.every(item => recipients.value.includes(appKey(item)))
      || data.writeGrants.length !== writes.value.length || !writes.value.every(w => data.writeGrants.some(row => writeKey(row) === writeKey(w)))
      || data.pagesEnabled !== pages.value || data.operations.length !== selected.value.length
      || !data.operations.every((item, i) => {
        const expected = scope?.operations[i]
        return expected && item.available && key(item) === key(expected) && item.name === expected.name
          && item.version === expected.version && item.riskLevel === expected.riskLevel
          && item.inputDefaults?.revision === expected.inputDefaults?.revision
          && item.inputDefaults?.contractHash === expected.inputDefaults?.contractHash
      })
    ))) throw new Error()
    ElMessage.success('已更新能力开放配置')
    emit('saved')
    emit('close')
  } catch (cause) {
    if (generation === request) {
      error.value = (cause as { response?: { data?: { message?: string } } }).response?.data?.message
        || '无法确认保存结果，请重新读取当前版本并核对开放范围。'
    }
  } finally {
    if (generation === request) busy.value = false
  }
}

function toggleEnabled() {
  if (!props.writable || busy.value || review.value) return
  enabled.value = !enabled.value
}

function toggleAllowProject() {
  if (!enabled.value || !props.writable || busy.value || review.value) return
  allowProject.value = !allowProject.value
}

function togglePages() {
  if (!enabled.value || !props.writable || busy.value || review.value || (!allowProject.value && !pages.value)) return
  pages.value = !pages.value
}

function rowDisabled(item: Row) {
  return !enabled.value || !props.writable || busy.value || review.value
    || (!selectedKeys.value.has(key(item))
      && (selected.value.length >= maxOperations
        || item.riskLevel === 'IRREVERSIBLE'
        || (!allowProject.value && item.riskLevel !== 'READ')))
}

function rowStatusTag(item: Row): { label: string; type: 'primary' | 'warning' | 'info' } | null {
  const isChosen = selectedKeys.value.has(key(item))
  if (review.value) {
    if (!item.saved) return { label: '本次新增', type: 'primary' }
    if (item.reviewed && item.saved.version !== item.reviewed.version) return { label: '定义已更新', type: 'warning' }
    return null
  }
  if (isChosen && !item.saved) return { label: '本次新增', type: 'primary' }
  if (!isChosen && item.saved) return { label: '将关闭', type: 'warning' }
  if (isChosen && item.saved) return { label: '已开放', type: 'info' }
  return null
}

function rowRiskTag(item: Row): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  if (item.riskLevel === 'READ') return { label: '仅查询', type: 'success' }
  if (item.riskLevel === 'WRITE') return { label: '可修改 · 需审批', type: 'warning' }
  if (item.riskLevel === 'IRREVERSIBLE') return { label: '高危 · 禁止开放', type: 'danger' }
  return { label: '风险待核实', type: 'info' }
}

watch(() => [props.workspace.projectId, props.workspace.projectCode, props.writable], () => {
  ++marketRequest
  void load()
}, { immediate: true })
</script>

<template>
  <AppDrawer
    :model-value="true"
    :title="writable ? '配置能力开放' : '查看能力开放'"
    size="min(1160px, 96vw)"
    class="tool-access-drawer"
    :show-close="!busy"
    :close-on-click-modal="false"
    :close-on-press-escape="!busy"
    @update:model-value="!$event && !busy && emit('close')"
  >
    <template #header="{ titleId, titleClass }">
      <div class="drawer-head">
        <div class="drawer-head__title-group">
          <div class="drawer-head__title-row">
            <h2 :id="titleId" :class="['drawer-head__title', titleClass]">{{ writable ? '配置能力开放' : '查看能力开放' }}</h2>
            <el-tag size="small" type="primary" class="drawer-head__project">{{ workspace.projectName }}</el-tag>
          </div>
          <p class="drawer-head__sub">选择本系统要开放给 AI 助手和流程的业务功能，保存后按员工本人权限安全调用。</p>
        </div>
        <ol v-if="writable" class="drawer-steps" aria-label="配置步骤">
          <li :class="{ 'is-active': !review, 'is-done': review }">
            <span class="drawer-steps__num">{{ review ? '✓' : '1' }}</span>
            <span>选定能力</span>
          </li>
          <li class="drawer-steps__sep" aria-hidden="true">›</li>
          <li :class="{ 'is-active': review }">
            <span class="drawer-steps__num">2</span>
            <span>确认变更</span>
          </li>
        </ol>
      </div>
    </template>

    <div class="tool-access-body">
      <div v-if="error" class="top-banner top-banner--danger" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ error }}</span>
        <el-button link type="primary" @click="load">重新读取</el-button>
      </div>
      <div v-if="busy" class="top-banner top-banner--info" role="status">
        <span>正在核对开放配置…</span>
      </div>

      <div v-if="loaded" class="split-layout">
        <!-- Left Rail: Audience, Scope Summary, Cross-System Sharing -->
        <aside class="rail-column">
          <!-- Card 1: Audience & Switches -->
          <section class="app-overlay-section rail-card">
            <div class="rail-card__eyebrow">开放给谁使用</div>

            <div class="policy-row policy-row--master">
              <div class="policy-row__copy" :class="{ 'is-clickable': writable && !busy && !review }" @click="toggleEnabled">
                <strong class="policy-row__title">开启能力开放</strong>
                <small class="policy-row__hint">关闭后，所有 AI 助手和流程都将暂停调用本系统</small>
              </div>
              <el-switch v-model="enabled" class="policy-row__switch" aria-label="开启能力开放" :disabled="!writable || busy || review" />
            </div>

            <div class="policy-group">
              <div class="policy-row">
                <div class="policy-row__copy" :class="{ 'is-clickable': enabled && writable && !busy && !review }" @click="toggleAllowProject">
                  <strong class="policy-row__title" :class="{ 'is-muted': !enabled }">本系统 AI 助手</strong>
                  <small class="policy-row__hint">嵌入在本系统页面里的 AI 助手可用右侧勾选的能力</small>
                </div>
                <el-checkbox v-model="allowProject" class="policy-row__check" aria-label="本系统 AI 助手" :disabled="!enabled || !writable || busy || review" />
              </div>

              <div class="nested-option" :class="{ 'is-active': enabled && allowProject }">
                <div class="policy-row">
                  <div class="policy-row__copy" :class="{ 'is-clickable': enabled && writable && !busy && !review && (allowProject || pages) }" @click="togglePages">
                    <span class="policy-row__sub-title">同时允许操作页面</span>
                    <small class="policy-row__hint">允许助手执行已审核的页面动作（如填表、筛选、打开详情）</small>
                  </div>
                  <el-checkbox v-model="pages" class="policy-row__check" aria-label="同时允许操作页面"
                    :disabled="!enabled || !writable || busy || review || (!allowProject && !pages)" />
                </div>
              </div>
            </div>

            <div v-if="missingGrants && writable && enabled" class="inline-alert" role="alert">
              <span v-if="review">保存时将清理无法匹配当前目录的旧授权。</span>
              <el-checkbox v-else v-model="clearMissing" :disabled="busy">确认清理无法匹配当前目录的旧授权</el-checkbox>
            </div>
            <p v-if="enabled && review && loaded.allowProject && !allowProject" class="inline-alert" role="alert">保存后将撤销本系统 AI 助手的开放权限。</p>
            <p v-if="writable && conflict" class="inline-alert" role="alert">{{ conflict }}</p>
          </section>

          <!-- Card 2: Selected Scope Summary -->
          <section v-if="enabled" class="app-overlay-section rail-card scope-summary" role="status">
            <div class="scope-summary__head">
              <span class="rail-card__eyebrow">已勾选开放</span>
              <span class="scope-summary__cap">最多 {{ maxOperations.toLocaleString() }} 项</span>
            </div>
            <div class="scope-summary__total">
              <strong>{{ selected.length.toLocaleString() }}</strong>
              <span>/ {{ maxOperations }} 项业务功能</span>
            </div>
            <div class="scope-summary__bar" aria-hidden="true">
              <span :style="{ width: progressPercent + '%' }" />
            </div>
            <div class="scope-summary__metrics">
              <div class="metric-box">
                <small>仅查询（只读）</small>
                <strong class="metric-box__read">{{ readCount }}</strong>
              </div>
              <div class="metric-box">
                <small>可修改（需审批）</small>
                <strong class="metric-box__write">{{ writeCount }}</strong>
              </div>
            </div>
            <small v-if="selected.length > readCount + writeCount" class="scope-summary__extra">
              另有 {{ selected.length - readCount - writeCount }} 项风险待核实
            </small>
          </section>

          <!-- Card 3: Collapsible Cross-System Sharing -->
          <section class="app-overlay-section rail-card">
            <button
              type="button"
              class="collapse-trigger"
              :aria-expanded="otherGrantsOpen"
              @click="otherGrantsOpen = !otherGrantsOpen"
            >
              <el-icon class="collapse-trigger__icon" :class="{ 'is-open': otherGrantsOpen }"><ArrowRight /></el-icon>
              <span class="collapse-trigger__copy">
                <strong>跨系统共享（高级）</strong>
                <small>给其他项目的助手或自动化流程用</small>
              </span>
              <span class="collapse-trigger__tags">
                <el-tag v-if="recipients.length" size="small" type="primary">共享 {{ recipients.length }}</el-tag>
                <el-tag v-if="writes.length" size="small" type="warning">特批 {{ writes.length }}</el-tag>
                <el-tag v-if="!recipients.length && !writes.length" size="small" type="info">未开启</el-tag>
              </span>
            </button>

            <div v-show="otherGrantsOpen" class="grant-settings">
              <div class="grant-block">
                <div class="grant-block__head">
                  <strong>共享查询给其他助手/流程</strong>
                  <small>{{ recipients.length }} / 200</small>
                </div>
                <template v-if="writable && !review">
                  <p v-if="candidateError" class="inline-alert" role="alert">
                    未能读取应用目录，已保留原共享范围。<el-button link type="primary" @click="load">重新读取</el-button>
                  </p>
                  <el-select
                    v-model="recipients"
                    aria-label="共享查询给其他助手或流程"
                    placeholder="按名称或 ID 搜索助手 / 流程"
                    multiple
                    filterable
                    :disabled="!enabled || busy || candidateError"
                    :multiple-limit="200"
                  >
                    <el-option v-for="[id] in applications" :key="id" :label="appLabel(id)" :value="id" />
                  </el-select>
                  <p v-for="id in missing" :key="id" class="inline-alert" role="alert">
                    {{ id }} 当前不在可授权目录
                    <el-button v-if="!candidateError && enabled" link type="danger" :disabled="busy"
                      @click="recipients = recipients.filter(value => value !== id)">移除</el-button>
                  </p>
                </template>
                <p v-else class="grant-text">{{ recipients.map(appLabel).join('、') || '暂未共享给其他助手或流程' }}</p>
                <small v-if="enabled && recipients.length">选中的助手/流程将获准使用右侧所选的 {{ readCount }} 项仅查询功能，且需在各自应用内再次发布。</small>
                <p v-if="enabled && review && removed.length" class="inline-alert" role="alert">本次将撤销共享：{{ removed.map(appLabel).join('、') }}</p>
              </div>

              <div class="grant-block grant-block--write">
                <div class="grant-block__head">
                  <strong>跨系统修改特批（{{ writes.length }} / 200）</strong>
                  <el-button
                    v-if="enabled && writable && !review"
                    link
                    type="primary"
                    size="small"
                    @click="writeBuilderOpen = !writeBuilderOpen"
                  >
                    {{ writeBuilderOpen ? '收起' : '+ 添加特批' }}
                  </el-button>
                </div>
                <small>如需允许外部某个 AI 助手修改本系统数据，须绑定其草稿版本号单独核准。</small>
                <small v-if="enabled && writable && !review">项目助手仅选「所属项目助手」，独立助手可选「个人工作台」或「已获写授权的宿主」。</small>

                <div v-if="enabled && writable && !review && writeBuilderOpen" class="write-form">
                  <label>授权给哪个 AI 助手
                    <el-select v-model="agent" aria-label="授权给哪个 AI 助手" placeholder="选择 AI 助手" filterable
                      :disabled="busy || candidateError" @change="candidateVersion = ''">
                      <el-option v-for="app in agents" :key="app.id" :label="appLabel(appKey(app))" :value="app.id" />
                    </el-select>
                  </label>
                  <label>允许执行哪项修改操作
                    <el-select v-model="operation" aria-label="允许执行哪项修改操作" placeholder="选择本系统修改类功能" filterable :disabled="busy">
                      <el-option v-for="op in writeOperations" :key="key(op)" :label="op.name + ' · ' + op.sourceRef" :value="key(op)" />
                    </el-select>
                  </label>
                  <InternalWriteVersionPicker v-model="candidateVersion" :agent-id="agent" :disabled="busy || candidateError" />
                  <label>审批与确认方式
                    <el-select v-model="policy" aria-label="审批与确认方式" :disabled="busy">
                      <el-option v-for="(label, value) in policyLabels" :key="value" :label="label" :value="value" />
                    </el-select>
                  </label>
                  <label>允许办理的入口
                    <el-select v-model="channels" aria-label="允许办理的入口" multiple :disabled="busy">
                      <el-option v-for="(label, value) in channelLabels" :key="value" :label="label" :value="value" />
                    </el-select>
                  </label>
                  <label>数值校验条件（可选）
                    <el-select v-model="conditionForm.mode" aria-label="数值校验条件" :disabled="busy">
                      <el-option label="不附加数值条件" value="none" />
                      <el-option label="等于只读结果且为正" value="single" />
                      <el-option label="等于两次查询的差额且为正" value="difference" />
                    </el-select>
                  </label>

                  <template v-if="conditionForm.mode !== 'none'">
                    <small class="whole">先为草稿版本授权并选择对应只读操作。审批和派发前会自动复查数值与固定字段，差额不大于零时不执行。</small>
                    <label class="whole">写入数值字段
                      <el-input v-model.trim="conditionForm.writePath" aria-label="写入数值字段" placeholder="例如 body.quantity" :disabled="busy" />
                    </label>
                    <template v-for="(row, n) in conditionForm.reads.slice(0, conditionForm.mode === 'single' ? 1 : 2)" :key="n">
                      <strong class="whole sub-divider">{{ n ? '减去第二个查询结果' : '第一个查询结果' }}</strong>
                      <label>查询来源
                        <el-select v-model="row.sourceKind" :aria-label="'只读来源 ' + (n + 1)" :disabled="busy"
                          @change="Object.assign(row, { sourceRef: '', projectCode: '', bindings: '', unchanged: '', resultPath: '' })">
                          <el-option label="业务方法" value="CAPABILITY" />
                          <el-option label="HTTP 接口" value="HTTP_API" />
                          <el-option label="API 市场 · 固定请求" value="MARKET_API" />
                        </el-select>
                      </label>
                      <template v-if="row.sourceKind === 'MARKET_API'">
                        <label>已绑定市场连接
                          <el-select v-model="row.sourceRef" :aria-label="'已绑定市场连接 ' + (n + 1)" :loading="marketBusy"
                            placeholder="从该版本的绑定中选择" :disabled="busy" @visible-change="openMarket">
                            <el-option v-for="opt in marketChoices" :key="opt.connectionId" :value="opt.connectionId"
                              :label="'连接 ' + opt.connectionId + ' · 操作 ' + opt.operationId + ' · 修订 ' + opt.revision" />
                          </el-select>
                        </label>
                      </template>
                      <template v-else>
                        <label>查询项目
                          <el-input v-model.trim="row.projectCode" :aria-label="'查询项目 ' + (n + 1)" placeholder="已关联项目编码" :disabled="busy" />
                        </label>
                        <label>只读操作
                          <el-input v-model.trim="row.sourceRef" :aria-label="'只读操作 ' + (n + 1)" placeholder="只读操作标识" :disabled="busy" />
                        </label>
                      </template>
                      <label>数值结果字段
                        <el-input v-model.trim="row.resultPath" :aria-label="'数值结果 ' + (n + 1)" placeholder="例如 data.quantity" :disabled="busy" />
                      </label>
                      <template v-if="row.sourceKind === 'MARKET_API'">
                        <small class="whole">只接受固定请求和已声明的数值结果，不外发办理参数；连接失效或结果变化时会暂停办理。</small>
                        <p v-if="marketError" class="whole inline-alert" role="alert">{{ marketError }}</p>
                      </template>
                      <template v-else>
                        <label>参数映射
                          <el-input v-model.trim="row.bindings" :aria-label="'参数映射 ' + (n + 1)" placeholder="如 sku=body.sku" :disabled="busy" />
                        </label>
                        <label>固定字段
                          <el-input v-model.trim="row.unchanged" :aria-label="'固定字段 ' + (n + 1)" placeholder="如 data.revision" :disabled="busy" />
                        </label>
                      </template>
                    </template>
                    <small class="whole">字段层级用点号分隔，多项用逗号分隔，禁止传递身份与凭据。</small>
                  </template>

                  <div class="whole write-form__actions">
                    <LiquidGlassButton size="small" :disabled="busy || !canPreview" @click="addWrite">校验并添加特批</LiquidGlassButton>
                  </div>
                </div>

                <p v-if="writeError" class="inline-alert" role="alert">{{ writeError }}</p>

                <div v-for="grant in writes" :key="writeKey(grant)" class="grant-item">
                  <div class="grant-item__head">
                    <strong>{{ appLabel('AGENT:' + grant.agentId) }} · 版本 {{ grant.agentVersion }}</strong>
                    <el-button v-if="enabled && writable && !review" link type="danger" size="small" :disabled="busy"
                      @click="writes = writes.filter(row => row !== grant)">移除</el-button>
                  </div>
                  <div class="grant-item__name">{{ grant.name }}</div>
                  <small>{{ policyLabel(grant.policy) }} · {{ channelText(grant.channels) }}</small>
                  <small v-if="grant.condition">{{ describeCondition(grant.condition) }}</small>
                  <small class="mono">{{ grant.sourceKind === 'CAPABILITY' ? '业务方法' : 'HTTP 接口' }} · {{ grant.sourceRef }}</small>
                  <details class="grant-digest">
                    <summary>查看技术指纹（SHA-256）</summary>
                    <small class="mono">候选摘要 {{ grant.candidateDigest }}</small>
                    <small class="mono">操作契约 {{ grant.version }}</small>
                  </details>
                </div>

                <p v-if="!writes.length && !writeBuilderOpen" class="grant-empty">一般无需配置。本系统 AI 助手直接在右侧勾选可修改类功能即可。</p>

                <template v-if="review">
                  <p v-for="old in revoked" :key="writeKey(old)" class="inline-alert" role="alert">
                    本次将撤销特批 · {{ old.agentId }} · 版本 {{ old.agentVersion }} · {{ old.sourceRef }}
                  </p>
                </template>
              </div>
            </div>
          </section>

          <!-- Quiet Safety & Activation Reminder -->
          <div class="rail-tips">
            <div class="rail-tips__item">
              <el-icon class="rail-tips__ok"><CircleCheck /></el-icon>
              <span><strong>不会越权：</strong>AI 每次调用都会检查员工本人的系统权限，修改类操作必须审批。</span>
            </div>
            <div v-if="writable" class="rail-tips__item">
              <el-icon class="rail-tips__info"><InfoFilled /></el-icon>
              <span><strong>如何生效：</strong>保存后，请去 AI 助手的「项目能力」更新范围并重新发布。</span>
            </div>
          </div>
        </aside>

        <!-- Right Main Area: Capability Workspace -->
        <section class="main-column">
          <div v-if="!enabled" class="app-overlay-section paused-state">
            <div class="paused-state__icon"><el-icon><SwitchButton /></el-icon></div>
            <strong>已暂停能力开放</strong>
            <p>保存后，所有 AI 助手和流程都会暂停调用本系统。原有勾选清单会保留以便日后恢复，但跨系统修改特批会全部撤销。</p>
          </div>

          <div v-else class="app-overlay-section capability-panel">
            <!-- Edit Mode Header & Filters -->
            <template v-if="writable && !review">
              <div class="panel-header">
                <div class="panel-header__top">
                  <div class="panel-header__title">
                    <strong>选择要开放的业务功能</strong>
                    <span class="count-pill">共 {{ filtered.length.toLocaleString() }} 项</span>
                  </div>
                  <el-button v-if="hasActiveFilter" link type="primary" size="small" :disabled="busy" @click="resetFilters">重置筛选</el-button>
                </div>

                <div v-if="blocked.length" class="blocked-banner" role="alert">
                  <span>有 {{ blocked.length }} 项暂时不能开放，请修正或取消勾选后再继续。</span>
                  <div class="blocked-banner__actions">
                    <el-button link type="danger" size="small" :disabled="busy" @click="showBlocked">只看异常项</el-button>
                    <el-button v-if="blockedAdditions.length" link type="primary" size="small" :disabled="busy" @click="excludeBlockedAdditions">
                      一键剔除异常新增（{{ blockedAdditions.length }}）
                    </el-button>
                  </div>
                </div>

                <div class="scope-filters">
                  <LiquidGlassSelect v-model="moduleFilter" clearable aria-label="按业务模块筛选" placeholder="全部模块" :disabled="busy">
                    <el-option v-for="m in modules" :key="m.moduleKey" :value="m.moduleKey" :label="names.get(m.moduleKey)" />
                    <el-option :value="UNASSIGNED" label="未归类" />
                  </LiquidGlassSelect>
                  <LiquidGlassSelect v-model="operationFilter" clearable aria-label="按操作类型筛选" placeholder="全部类型" :disabled="busy">
                    <el-option value="READ" label="仅查询（只读）" />
                    <el-option value="WRITE" label="可修改（需审批）" />
                    <el-option value="IRREVERSIBLE" label="高危不可开放" />
                    <el-option v-if="blocked.length" value="blocked" label="检查未通过" />
                    <el-option value="selected" label="已勾选" />
                    <el-option value="unselected" label="未勾选" />
                    <el-option v-if="batchWrites.size" value="batch" label="本次批量修改" />
                  </LiquidGlassSelect>
                  <LiquidGlassInput v-model="keyword" clearable :prefix-icon="Search" aria-label="搜索业务功能" placeholder="搜索功能名称或接口标识" :disabled="busy" />
                </div>
              </div>

              <!-- Unified Select-All Strip -->
              <div class="select-all-strip">
                <div class="select-all-strip__left">
                  <button
                    type="button"
                    class="select-all-btn"
                    :class="{ 'is-all-selected': filterSelection.allSelected }"
                    :disabled="!canToggleSelectAll"
                    @click="toggleSelectAllFiltered"
                  >
                    <span
                      class="select-all-btn__box"
                      :class="{
                        'is-checked': filterSelection.allSelected,
                        'is-indeterminate': filterSelection.someSelected,
                      }"
                      aria-hidden="true"
                    >
                      <span v-if="filterSelection.allSelected">✓</span>
                      <span v-else-if="filterSelection.someSelected">−</span>
                    </span>
                    <span>{{ filterSelection.allSelected ? '取消全选当前结果' : '全选当前结果' }}</span>
                    <span class="select-all-btn__count">
                      {{ filterSelection.allSelected ? `· 已选 ${filterSelection.selectedIds.length} 项` : `· 新增 ${filterSelection.unselectedCount} 项` }}
                    </span>
                  </button>

                  <el-tag v-if="!filterSelection.allSelected && filterSelection.unselectedWrites.length" size="small" type="warning">
                    含 {{ filterSelection.unselectedWrites.length }} 项可修改（需审批）
                  </el-tag>

                  <el-button v-if="lastBatch" link type="primary" size="small" :disabled="busy" @click="undoBatch">
                    撤销刚才操作
                  </el-button>
                </div>

                <small class="select-all-strip__hint">
                  全选覆盖所有分页
                  <template v-if="filterSelection.restricted"> · 自动跳过 {{ filterSelection.restricted }} 项高危不可开放</template>
                  <template v-if="filterSelection.skipped"> · 已跳过 {{ filterSelection.skipped }} 项状态异常或风险待核实</template>
                  <template v-if="!allowProject"> · 未开本系统助手时仅可选查询类</template>
                </small>
              </div>

              <div v-if="filterSelection.exceedsLimit" class="inline-banner-alert" role="alert">
                当前全选将超出 {{ maxOperations }} 项上限，请先缩小模块或关键词筛选范围。
              </div>
              <div v-if="recipients.length" class="inline-banner-note">
                所选仅查询功能也会同步共享给 {{ recipients.length }} 个外部助手/流程；可修改类功能仅对本系统助手生效。
              </div>
            </template>

            <!-- Read-only Mode Header -->
            <div v-else-if="!writable" class="panel-header">
              <div class="panel-header__top">
                <div class="panel-header__title">
                  <strong>当前已开放的业务功能</strong>
                  <span class="count-pill">共 {{ filtered.length.toLocaleString() }} 项</span>
                </div>
              </div>
            </div>

            <!-- Step 2: Change-Focused Confirmation Header -->
            <div v-else class="panel-header review-header">
              <div class="panel-header__top">
                <div class="review-header__copy">
                  <strong>确认本次开放变更</strong>
                  <small>请核对以下新增、关闭或修改类功能，确认后点击「确认并生效」替换全部开放配置。</small>
                </div>
                <el-checkbox v-model="showFingerprints" class="fingerprint-toggle" size="small">显示技术版本指纹</el-checkbox>
              </div>

              <div class="review-metrics">
                <div class="review-metric">
                  <span>本次新增</span>
                  <strong class="is-brand">+{{ addedCount }}</strong>
                </div>
                <div class="review-metric">
                  <span>将关闭</span>
                  <strong :class="{ 'is-warn': dropped.length }">{{ dropped.length }}</strong>
                </div>
                <div class="review-metric">
                  <span>可修改（需审批）</span>
                  <strong :class="{ 'is-warn': writeCount }">{{ writeCount }}</strong>
                </div>
              </div>

              <div v-if="reviewed && batchWrites.size" class="write-confirm">
                <div class="write-confirm__copy">
                  <strong>本次批量新选了 {{ batchWrites.size }} 项修改类功能</strong>
                  <small>{{ batchSummary }} · 修改类操作执行前都会生成审批单由人工批准。</small>
                </div>
                <el-checkbox v-model="confirmedWrites" :disabled="busy">
                  我已确认开放这 {{ batchWrites.size }} 项修改类功能及审批要求
                </el-checkbox>
              </div>

              <details v-if="dropped.length" class="removed-operations">
                <summary>本次将关闭 {{ dropped.length }} 项原有能力</summary>
                <p v-for="op in dropped" :key="key(op)">{{ op.name }} · <span class="mono">{{ op.sourceRef }}</span></p>
              </details>

              <div v-if="reviewed" class="review-tabs" role="tablist" aria-label="确认视图筛选">
                <button type="button" role="tab" :aria-selected="reviewFilter === 'changes'" :class="{ 'is-active': reviewFilter === 'changes' }"
                  @click="reviewFilter = 'changes'">
                  只看本次变更与修改类（{{ reviewChanges.length }}）
                </button>
                <button type="button" role="tab" :aria-selected="reviewFilter === 'all'" :class="{ 'is-active': reviewFilter === 'all' }"
                  @click="reviewFilter = 'all'">
                  全部已开放（{{ visible.length }}）
                </button>
                <button v-if="batchWrites.size" type="button" role="tab" :aria-selected="reviewFilter === 'batch'" :class="{ 'is-active': reviewFilter === 'batch' }"
                  @click="reviewFilter = 'batch'">
                  本次批量修改（{{ batchWrites.size }}）
                </button>
              </div>
            </div>

            <!-- Scrollable Capability Rows -->
            <div class="operations-scroll">
              <div v-if="!filtered.length" class="operations-empty">
                <p>{{ review ? '本次没有新增、定义更新或修改类能力。' : '没有找到匹配的业务功能。' }}</p>
                <el-button v-if="!review && hasActiveFilter" link type="primary" @click="resetFilters">重置筛选条件</el-button>
                <el-button v-if="review && reviewFilter !== 'all'" link type="primary" @click="reviewFilter = 'all'">查看全部已开放功能</el-button>
              </div>

              <el-checkbox-group v-else v-model="selected" :disabled="!enabled || !writable || busy || review" class="operations">
                <div
                  v-for="item in currentRows"
                  :key="key(item)"
                  class="op-row"
                  :class="{
                    'is-selected': selectedKeys.has(key(item)),
                    'is-blocked': !review && issues.has(key(item)),
                    'is-restricted': item.riskLevel === 'IRREVERSIBLE',
                  }"
                >
                  <div class="op-row__head">
                    <el-checkbox :value="key(item)" :disabled="rowDisabled(item)">
                      <span class="op-row__name">{{ item.name }}</span>
                    </el-checkbox>
                    <div class="op-row__tags">
                      <el-tag v-if="rowStatusTag(item)" size="small" :type="rowStatusTag(item)!.type">{{ rowStatusTag(item)!.label }}</el-tag>
                      <el-tag v-if="batchWrites.has(key(item))" size="small" type="warning">本次全选</el-tag>
                      <el-tag size="small" :type="rowRiskTag(item).type">{{ rowRiskTag(item).label }}</el-tag>
                    </div>
                  </div>

                  <div class="op-row__meta">
                    <span>{{ names.get(item.module || '') || '未归类' }}</span>
                    <span aria-hidden="true">·</span>
                    <span>{{ item.sourceKind === 'CAPABILITY' ? '业务方法' : 'HTTP 接口' }}</span>
                    <span aria-hidden="true">·</span>
                    <span class="mono">{{ item.sourceRef }}</span>
                  </div>

                  <small v-if="!review && issues.has(key(item))" class="op-row__alert" role="alert">{{ issues.get(key(item)) }}</small>
                  <small v-if="!review && item.saved && !item.saved.available" class="op-row__alert" role="alert">
                    原版本不可用，保留此项将按当前最新接口重新开放。
                  </small>

                  <template v-if="review">
                    <small v-if="item.reviewed && item.name !== item.reviewed.name">接口原名：{{ item.reviewed.name }}</small>
                    <small v-if="item.reviewed && item.saved && item.saved.version !== item.reviewed.version" class="op-row__warn" role="alert">
                      这项功能的接口定义已更新（原为{{ item.saved.riskLevel === 'READ' ? '仅查询' : '可修改' }}），请确认新版本及风险。
                    </small>
                    <small v-if="item.reviewed?.inputDefaults">
                      自动带入员工默认条件（修订 {{ item.reviewed.inputDefaults.revision }}）：{{ item.reviewed.inputDefaults.fields.map(f => f.label || f.key).join('、') }}
                    </small>
                    <template v-if="showFingerprints">
                      <small v-if="item.reviewed" class="mono op-row__hash">技术版本指纹（SHA-256）：{{ item.reviewed.version }}</small>
                      <small v-if="item.saved && item.saved.version !== item.reviewed?.version" class="mono op-row__hash">原版本指纹：{{ item.saved.version }}</small>
                    </template>
                  </template>
                </div>
              </el-checkbox-group>
            </div>

            <!-- Bottom Pagination -->
            <div class="panel-footer">
              <small class="panel-footer__range">
                <template v-if="filtered.length">
                  第 {{ (page - 1) * pageSize + 1 }}–{{ Math.min(page * pageSize, filtered.length) }} 项，共 {{ filtered.length.toLocaleString() }} 项
                </template>
                <template v-else>共 0 项</template>
              </small>
              <el-pagination
                v-if="filtered.length > pageSize"
                v-model:current-page="page"
                :total="filtered.length"
                :page-size="pageSize"
                :pager-count="5"
                layout="prev, pager, next"
                size="small"
              />
            </div>
          </div>
        </section>
      </div>
    </div>

    <template #footer>
      <div class="drawer-footer">
        <div v-if="loaded && writable" class="drawer-footer__diff">
          <template v-if="addedCount || dropped.length">
            <span>本次改动：</span>
            <el-tag v-if="addedCount" size="small" type="primary">+{{ addedCount }} 新增</el-tag>
            <el-tag v-if="dropped.length" size="small" type="warning">-{{ dropped.length }} 关闭</el-tag>
          </template>
          <span v-else-if="!enabled && loaded.enabled" class="drawer-footer__warn">将暂停本系统全部能力开放</span>
          <span v-else class="drawer-footer__clean">当前与线上配置一致</span>
        </div>
        <div class="drawer-footer__actions">
          <LiquidGlassButton :disabled="busy" @click="review ? edit() : emit('close')">
            {{ review ? '返回修改' : (writable ? '取消' : '关闭') }}
          </LiquidGlassButton>
          <LiquidGlassButton v-if="writable" type="primary" :disabled="!valid" @click="review ? save() : beginReview()">
            {{ review ? '确认并生效' : '下一步：确认变更' }}
          </LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDrawer>
</template>

<style scoped lang="scss">
:global(.tool-access-drawer.el-drawer .el-drawer__body) {
  padding: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-width: 0;
  flex: 1;
  margin-inline-end: 12px;
}

.drawer-head__title-group {
  min-width: 0;
  display: grid;
  gap: 4px;
}

.drawer-head__title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.drawer-head__title {
  margin: 0;
  font-size: 17px;
  line-height: 1.3;
  color: var(--text-primary);
  font-weight: 750;
}

.drawer-head__sub {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--text-muted);
}

.drawer-steps {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  padding: 5px 12px;
  list-style: none;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  font-size: 12px;
  font-weight: 600;
  color: var(--text-muted);
  flex-shrink: 0;

  li {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    white-space: nowrap;
  }

  li.is-active {
    color: var(--brand-on-surface);
  }
}

.drawer-steps__num {
  width: 18px;
  height: 18px;
  border-radius: 50%;
  display: inline-grid;
  place-items: center;
  font-size: 11px;
  background: var(--surface-hover);
  color: var(--text-muted);
}

.drawer-steps li.is-active .drawer-steps__num {
  background: var(--brand-primary-gradient);
  color: var(--text-on-brand);
}

.drawer-steps li.is-done .drawer-steps__num {
  background: var(--status-success-soft);
  color: var(--status-success);
}

.drawer-steps__sep {
  color: var(--text-disabled);
}

.tool-access-body {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.top-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 20px;
  font-size: 13px;
  border-bottom: 1px solid var(--border-divider);
}

.top-banner--danger {
  background: var(--status-danger-soft);
  color: var(--status-danger);
}

.top-banner--info {
  background: var(--status-info-soft);
  color: var(--status-info);
}

.split-layout {
  flex: 1 1 auto;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(290px, 340px) minmax(0, 1fr);
  overflow: hidden;
}

.rail-column {
  min-height: 0;
  padding: 16px;
  border-inline-end: 1px solid var(--border-divider);
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow-y: auto;
}

.rail-card {
  display: grid;
  gap: 12px;
  padding: 14px 16px;
}

.rail-card__eyebrow {
  font-size: 12px;
  font-weight: 650;
  color: var(--text-muted);
}

.policy-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.policy-row__copy {
  display: grid;
  gap: 2px;
  min-width: 0;

  &.is-clickable {
    cursor: pointer;
    user-select: none;
  }
}

.policy-row__switch {
  flex-shrink: 0;
  margin-top: 2px;
}

.policy-row__title {
  font-size: 13.5px;
  font-weight: 650;
  color: var(--text-primary);

  &.is-muted {
    color: var(--text-disabled);
  }
}

.policy-row__sub-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--text-primary);
}

.policy-row__hint {
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-muted);
}

.policy-row__check {
  height: auto;
  margin: 2px 0 0;
}

.policy-group {
  display: grid;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.nested-option {
  margin-inline-start: 6px;
  padding-inline-start: 12px;
  border-inline-start: 2px solid var(--border-divider);
  opacity: 0.62;
  transition: border-color var(--motion-duration-fast) ease, opacity var(--motion-duration-fast) ease;

  &.is-active {
    border-inline-start-color: var(--border-focus);
    opacity: 1;
  }
}

.scope-summary {
  gap: 10px;
}

.scope-summary__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.scope-summary__cap {
  font-size: 12px;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.scope-summary__total {
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-variant-numeric: tabular-nums;

  strong {
    font-size: 24px;
    line-height: 1.1;
    color: var(--text-primary);
  }

  span {
    font-size: 12.5px;
    color: var(--text-muted);
  }
}

.scope-summary__bar {
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--surface-hover);
  overflow: hidden;

  > span {
    display: block;
    height: 100%;
    border-radius: inherit;
    background: var(--brand-primary-gradient);
    transition: width var(--motion-duration-normal) ease;
  }
}

.scope-summary__metrics {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.metric-box {
  display: grid;
  gap: 2px;
  padding: 8px 10px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-control);

  small {
    font-size: 12px;
    color: var(--text-muted);
  }

  strong {
    font-size: 16px;
    font-variant-numeric: tabular-nums;
  }
}

.metric-box__read { color: var(--status-success); }
.metric-box__write { color: var(--status-warning); }
.scope-summary__extra { font-size: 12px; color: var(--status-warning); }

.collapse-trigger {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--text-primary);
  text-align: start;
  cursor: pointer;
}

.collapse-trigger__icon {
  color: var(--text-muted);
  transition: transform var(--motion-duration-fast) ease;

  &.is-open {
    transform: rotate(90deg);
  }
}

.collapse-trigger__copy {
  flex: 1 1 auto;
  min-width: 0;
  display: grid;
  gap: 2px;

  strong { font-size: 13px; color: var(--text-primary); }
  small { font-size: 12px; color: var(--text-muted); }
}

.collapse-trigger__tags {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.grant-settings {
  display: grid;
  gap: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.grant-block {
  display: grid;
  gap: 8px;
  min-width: 0;

  small {
    font-size: 12px;
    line-height: 1.5;
    color: var(--text-muted);
  }
}

.grant-block--write {
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.grant-block__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong { font-size: 12.5px; color: var(--text-primary); }
  small { font-size: 12px; color: var(--text-muted); }
}

.grant-text,
.grant-empty {
  margin: 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--text-muted);
}

.write-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  padding: 10px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-control);

  label {
    display: grid;
    gap: 4px;
    font-size: 12px;
    color: var(--text-secondary);
    min-width: 0;
  }
}

.write-form__actions {
  display: flex;
  justify-content: flex-end;
  padding-top: 4px;
}

.whole { grid-column: 1 / -1; }
.sub-divider { font-size: 12px; color: var(--text-primary); padding-top: 4px; }

.grant-item {
  display: grid;
  gap: 4px;
  padding: 10px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-control);
  overflow-wrap: anywhere;
}

.grant-item__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong { font-size: 12.5px; color: var(--text-primary); }
}

.grant-item__name {
  font-size: 12.5px;
  color: var(--text-secondary);
}

.grant-digest {
  font-size: 12px;

  summary {
    cursor: pointer;
    color: var(--brand-on-surface);
  }

  small {
    display: block;
    margin-top: 4px;
  }
}

.rail-tips {
  display: grid;
  gap: 8px;
  padding: 4px 6px;
}

.rail-tips__item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 12px;
  line-height: 1.55;
  color: var(--text-muted);

  strong { color: var(--text-secondary); }
  .el-icon { flex-shrink: 0; margin-top: 3px; font-size: 14px; }
}

.rail-tips__ok { color: var(--status-success); }
.rail-tips__info { color: var(--brand-on-surface); }

.inline-alert {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--status-warning);
}

.main-column {
  min-width: 0;
  min-height: 0;
  padding: 16px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.paused-state {
  flex: 1 1 auto;
  display: grid;
  place-content: center;
  justify-items: center;
  text-align: center;
  gap: 8px;
  padding: 36px 24px;

  strong { font-size: 15px; color: var(--text-primary); }
  p { margin: 0; max-width: 440px; font-size: 13px; line-height: 1.65; color: var(--text-secondary); }
}

.paused-state__icon {
  width: 44px;
  height: 44px;
  border-radius: var(--radius-lg);
  display: grid;
  place-items: center;
  background: var(--status-warning-soft);
  color: var(--status-warning);
  font-size: 20px;
}

.capability-panel {
  flex: 1 1 auto;
  min-height: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.panel-header {
  flex: 0 0 auto;
  display: grid;
  gap: 10px;
  padding: 14px 16px 12px;
  border-bottom: 1px solid var(--border-divider);
}

.panel-header__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.panel-header__title {
  display: flex;
  align-items: center;
  gap: 8px;

  strong { font-size: 14px; color: var(--text-primary); }
}

.count-pill {
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  background: var(--surface-hover);
  color: var(--text-secondary);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.blocked-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 8px 12px;
  border-radius: var(--radius-md);
  background: var(--status-danger-soft);
  color: var(--status-danger);
  font-size: 12.5px;
}

.blocked-banner__actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.scope-filters {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) minmax(0, 1.55fr);
  gap: 8px;
}

.select-all-strip {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 8px 16px;
  border-bottom: 1px solid var(--border-divider);
  background: var(--surface-reading-header);
}

.select-all-strip__left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.select-all-strip__hint {
  font-size: 12px;
  color: var(--text-muted);
}

.select-all-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 30px;
  padding: 0 12px 0 9px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-readable);
  background: var(--surface-glass-control);
  box-shadow: var(--inner-highlight);
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color var(--motion-duration-fast) ease, background var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;

  &:hover:not(:disabled) {
    border-color: var(--border-focus);
    background: var(--surface-reading-hover);
    color: var(--brand-on-surface);
  }

  &.is-all-selected {
    border-color: var(--border-focus);
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }

  &:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }
}

.select-all-btn__box {
  width: 15px;
  height: 15px;
  border-radius: 4px;
  border: 1.5px solid var(--border-readable);
  background: var(--surface-solid-opaque);
  display: inline-grid;
  place-items: center;
  font-size: 11px;
  line-height: 1;
  color: var(--text-on-brand);

  &.is-checked,
  &.is-indeterminate {
    border-color: transparent;
    background: var(--brand-primary-gradient);
  }
}

.select-all-btn__count {
  opacity: 0.78;
  font-variant-numeric: tabular-nums;
}

.inline-banner-alert {
  padding: 8px 16px;
  border-bottom: 1px solid var(--border-divider);
  background: var(--status-warning-soft);
  color: var(--status-warning);
  font-size: 12px;
}

.inline-banner-note {
  padding: 7px 16px;
  border-bottom: 1px solid var(--border-divider);
  background: var(--status-info-soft);
  color: var(--text-secondary);
  font-size: 12px;
}

.review-header__copy {
  display: grid;
  gap: 2px;

  strong { font-size: 14.5px; color: var(--text-primary); }
  small { font-size: 12px; color: var(--text-muted); }
}

.fingerprint-toggle {
  height: auto;
  margin: 0;
}

.review-metrics {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.review-metric {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-control);
  font-size: 12px;
  color: var(--text-muted);

  strong {
    font-size: 14px;
    font-variant-numeric: tabular-nums;
    color: var(--text-secondary);
  }

  strong.is-brand { color: var(--brand-on-surface); }
  strong.is-warn { color: var(--status-warning); }
}

.write-confirm {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 14px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border-inline-start: 3px solid var(--status-warning);
  background: var(--status-warning-soft);
  overflow-wrap: anywhere;

  :deep(.el-checkbox) {
    height: auto;
    margin: 0;
    white-space: normal;
  }
}

.write-confirm__copy {
  display: grid;
  gap: 2px;

  strong { font-size: 12.5px; color: var(--status-warning); }
  small { font-size: 12px; color: var(--text-secondary); }
}

.removed-operations {
  max-height: 18vh;
  overflow-y: auto;
  padding: 8px 12px;
  border-radius: var(--radius-md);
  background: var(--status-warning-soft);
  font-size: 12px;
  color: var(--text-secondary);
  overflow-wrap: anywhere;

  summary {
    cursor: pointer;
    font-weight: 600;
    color: var(--status-warning);
  }

  p {
    margin: 6px 0 0;
  }
}

.review-tabs {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  padding: 3px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-hover);
  justify-self: start;

  button {
    border: 0;
    padding: 5px 12px;
    border-radius: var(--radius-pill);
    background: transparent;
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;
    transition: background var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;

    &.is-active {
      background: var(--surface-glass-control);
      color: var(--brand-on-surface);
      box-shadow: var(--inner-highlight);
    }
  }
}

.operations-scroll {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}

.operations-empty {
  padding: 48px 20px;
  text-align: center;
  display: grid;
  justify-items: center;
  gap: 6px;

  p {
    margin: 0;
    font-size: 13px;
    color: var(--text-muted);
  }
}

.operations {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
}

.op-row {
  position: relative;
  display: grid;
  gap: 4px;
  padding: 11px 16px;
  border-bottom: 1px solid var(--border-divider);
  overflow-wrap: anywhere;
  transition: background var(--motion-duration-fast) ease;

  &:last-child { border-bottom: 0; }
  &:hover { background: var(--surface-hover); }

  &.is-selected {
    background: var(--surface-reading-hover);

    &::before {
      content: '';
      position: absolute;
      inset-block: 6px;
      inset-inline-start: 0;
      width: 3px;
      border-radius: 0 3px 3px 0;
      background: var(--brand-primary-gradient);
    }
  }

  &.is-blocked {
    background: var(--status-danger-soft);
  }

  &.is-restricted {
    opacity: 0.7;
  }

  small {
    font-size: 12px;
    line-height: 1.5;
    color: var(--text-secondary);
  }
}

.op-row__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 12px;

  :deep(.el-checkbox) {
    flex: 1 1 240px;
    height: auto;
    margin: 0;
    white-space: normal;
    line-height: 1.45;
    align-items: flex-start;
  }

  :deep(.el-checkbox__input) {
    margin-top: 3px;
  }

  :deep(.el-checkbox.is-disabled .el-checkbox__label) {
    color: var(--text-secondary);
  }
}

.op-row__name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--text-primary);
}

.op-row.is-restricted .op-row__name {
  color: var(--text-muted);
}

.op-row__tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  flex-shrink: 0;
}

.op-row__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  padding-inline-start: 24px;
  font-size: 12px;
  color: var(--text-muted);

  > span:first-child {
    color: var(--text-secondary);
    font-weight: 500;
  }
}

.op-row__alert {
  padding: 5px 10px;
  margin-inline-start: 24px;
  border-radius: var(--radius-sm);
  background: var(--status-danger-soft);
  color: var(--status-danger) !important;
  font-weight: 500;
}

.op-row__warn {
  padding: 5px 10px;
  margin-inline-start: 24px;
  border-radius: var(--radius-sm);
  background: var(--status-warning-soft);
  color: var(--status-warning) !important;
  font-weight: 500;
}

.op-row__hash {
  padding-inline-start: 24px;
  color: var(--text-muted) !important;
}

.mono {
  font-family: var(--font-family-mono);
}

.panel-footer {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 10px 16px;
  border-top: 1px solid var(--border-divider);
  background: var(--surface-glass-inset);
}

.panel-footer__range {
  font-size: 12px;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.drawer-footer {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.drawer-footer__diff {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12.5px;
  color: var(--text-muted);
}

.drawer-footer__warn {
  color: var(--status-warning);
  font-weight: 600;
}

.drawer-footer__clean {
  color: var(--text-secondary);
}

.drawer-footer__actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-inline-start: auto;
}

@media (max-width: 860px) {
  :global(.tool-access-drawer.el-drawer .el-drawer__body) {
    overflow: auto;
  }

  .split-layout {
    grid-template-columns: minmax(0, 1fr);
    overflow: visible;
  }

  .rail-column {
    border-inline-end: 0;
    border-bottom: 1px solid var(--border-divider);
    overflow: visible;
  }

  .main-column {
    overflow: visible;
  }

  .operations-scroll {
    max-height: 55vh;
  }

  .drawer-steps {
    display: none;
  }
}

@media (max-width: 640px) {
  .scope-filters {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .scope-filters > :last-child {
    grid-column: 1 / -1;
  }

  .review-metrics {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
