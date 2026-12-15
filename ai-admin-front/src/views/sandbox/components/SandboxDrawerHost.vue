<script setup lang="ts">
import { parseSandboxTaskOrigin } from '@/utils/sandboxConsumer'
import { computed, ref, watch } from 'vue'
import {
  CircleCheck,
  Close,
  CopyDocument,
  Delete,
  Download,
  Edit,
  Plus,
  Refresh,
  Search,
  WarningFilled,
} from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { probeSandboxImage } from '@/api/sandbox'
import SandboxImageImport from './SandboxImageImport.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import type {
  SandboxBuildManifest,
  SandboxComponent,
  SandboxEnvironment,
  SandboxOverview,
  SandboxTask,
  SandboxWorker,
} from '@/types/sandbox'
import {
  buildSandboxManifest,
  computeEnvironmentDiff,
  dedupeLowerIds,
  dedupeSkillRefs,
  environmentWorker,
  evaluateEnvironmentDependencies,
  evaluatePublishedEnvironmentStatus,
  formatDurationMs,
  formatEpochTime,
  formatSandboxImageRef,
  formatTaskStateLabel,
  isEphemeralProbeCacheCheck,
  normalizeComponentId,
  SANDBOX_COMPONENT_GROUPS,
  SANDBOX_KIND_LABELS,
  SANDBOX_LANGUAGE_LABELS,
  SANDBOX_LANGUAGES,
  SANDBOX_OUTPUT_LIMIT_OPTIONS,
  taskStateTone,
  validateOpenSandboxCustomImage,
  type SandboxComponentFilterKind,
} from '../sandboxModel'

export type SandboxDrawerPanel =
  | ''
  | 'check'
  | 'env'
  | 'envEdit'
  | 'task'

export interface SandboxPresetSkillOption {
  value: string
  label: string
  displayName?: string
  description?: string
  publisher?: string
  visibility?: string
  /** true=含脚本, false=纯说明型, undefined=未上报元信息 */
  hasScripts?: boolean
  requiredRuntimes?: string[]
  requiredComponents?: string[]
  boundEnvId?: string
  boundEnvName?: string
}

const props = defineProps<{
  panel: SandboxDrawerPanel
  overview: SandboxOverview | null
  selectedEnvId: string
  editingEnvId: string | null
  selectedTask: SandboxTask | null
  skillOptions: SandboxPresetSkillOption[]
  checking: boolean
  checkError: string
  lastCheckedAt: string
  submitting: boolean
  submitError: string
}>()

const emit = defineEmits<{
  'update:panel': [panel: SandboxDrawerPanel]
  'run-check': []
  'reload-overview': []
  'inspections': [items: SandboxOverview['imageInspections']]
  'inspect-env': [env: SandboxEnvironment]
  'edit-env': [envId: string | null]
  'publish-env': [environment: SandboxEnvironment]
  'delete-env': [env: SandboxEnvironment]
  'manifest-downloaded': [manifest: SandboxBuildManifest]
}>()

const componentFilterKind = ref<SandboxComponentFilterKind>('all')
const componentModalVisible = ref(false)
const componentModalFilterKind = ref<SandboxComponentFilterKind>('all')
const componentQuery = ref('')
const onlyReadyComponents = ref(false)
const picks = ref<string[]>([])

const skillPickerVisible = ref(false)
const skillPickerQuery = ref('')
const skillFilterMode = ref<'script' | 'all'>('script')
const skillPicks = ref<string[]>([])
const syncSkillDepsOnConfirm = ref(true)

const reviewDialogVisible = ref(false)
const discardConfirmVisible = ref(false)
const templateEnvId = ref('')
const localError = ref('')

const draftEnv = ref<SandboxEnvironment>({
  id: '',
  name: '',
  worker: 'default',
  version: 1,
  max: 2,
  timeout: 30,
  out: 256,
  lang: ['python'],
  skills: [],
  required: [],
  image: '',
})

const environments = computed(() => props.overview?.environments ?? [])
const workers = computed(() => props.overview?.workers ?? [])
const tasks = computed(() => props.overview?.tasks ?? [])
const checks = computed(() => props.overview?.checks ?? [])

const inspectedEnv = computed<SandboxEnvironment | null>(() => (
  environments.value.find((e) => e.id === props.selectedEnvId) ?? null
))

const originalEditingEnv = computed<SandboxEnvironment | null>(() => {
  if (!props.editingEnvId) return null
  return environments.value.find((e) => e.id === props.editingEnvId) ?? null
})

const isCreateMode = computed(() => draftEnv.value.id === '')
const isDefaultEnv = computed(() => draftEnv.value.id === 'default')
const isOpenSandboxMode = computed(() => props.overview?.backend === 'opensandbox')
const allowedImagePrefixes = computed(() => props.overview?.allowedImagePrefixes ?? [])
const baseConceptLabel = computed(() => (isOpenSandboxMode.value ? '运行底座' : '执行节点'))

function workerLabel(worker: SandboxWorker) {
  const status = worker.status === 'UP'
    ? isOpenSandboxMode.value
      ? environmentWorker(props.overview, { worker: worker.id })?.imageVerified ? '已检测' : '控制面在线'
      : '在线'
    : worker.status === 'DOWN' ? '不可用' : '待验证'
  const title = isOpenSandboxMode.value
    ? ({ default: '默认底座', office: '办公底座', lite: '轻量底座', full: '全量底座' } as Record<string, string>)[worker.id] || `底座 ${worker.id}`
    : `节点 ${worker.id}`
  const capacity = worker.maxConcurrency == null ? '' : ` · 总并发 ${worker.maxConcurrency}`
  return `${title}（${status}${capacity}）`
}

const presetWorkers = computed<SandboxWorker[]>(() => {
  const list = [...workers.value]
  if (!list.some((w) => w.id === 'default')) {
    list.unshift({ id: 'default', status: 'UNKNOWN' })
  }
  if (draftEnv.value.worker && !list.some((w) => w.id === draftEnv.value.worker)) {
    list.push({ id: draftEnv.value.worker, status: 'UNKNOWN' })
  }
  return list
})

const selectedDraftWorker = computed(() => environmentWorker(props.overview, draftEnv.value))
const inspectedEnvWorker = computed(() => (
  inspectedEnv.value ? environmentWorker(props.overview, inspectedEnv.value) : undefined
))

const sourceMode = ref<'preset' | 'custom' | 'archive'>('preset')
const probing = ref(false)
const probeMessage = ref('')
const sourceOptions = [
  { id: 'preset', label: '底座预置镜像' },
  { id: 'custom', label: '指定仓库镜像' },
  { id: 'archive', label: '离线导入镜像包' },
] as const

function selectSource(mode: typeof sourceMode.value) {
  if (mode === sourceMode.value || probing.value) return
  sourceMode.value = mode
  draftEnv.value.image = ''
  localError.value = ''
  probeMessage.value = ''
}

function useImportedImage(image: string) {
  draftEnv.value.image = image
  sourceMode.value = 'custom'
  probeMessage.value = '镜像包已推送至仓库，请点击「检测镜像」核对语言与组件。'
}

function sourceError() {
  if (sourceMode.value === 'archive' && !draftEnv.value.image?.trim()) {
    return '请先上传并导入离线 .tar 镜像包，或切换其他镜像来源。'
  }
  if (sourceMode.value === 'custom' && !draftEnv.value.image?.trim()) {
    return '请填写镜像仓库地址。'
  }
  return validateOpenSandboxCustomImage(draftEnv.value.image, allowedImagePrefixes.value)
}

async function testImage() {
  if (probing.value) return
  localError.value = sourceError()
  if (localError.value) return
  const worker = draftEnv.value.worker
  const target = draftEffectiveImage.value
  const override = draftEnv.value.image?.trim() || ''
  const sameTarget = () => worker === draftEnv.value.worker && target === draftEffectiveImage.value
  probing.value = true
  probeMessage.value = ''
  emit('inspections', props.overview?.imageInspections?.filter(t => t.worker !== worker || t.image !== target))
  try {
    const { data } = await probeSandboxImage(worker, override)
    if (!sameTarget()) return
    emit('inspections', data.imageInspections ?? [])
    if (!data.imageInspections?.some(t => t.worker === worker && t.image === target)) {
      localError.value = '未取得当前镜像的检测结果，请重新检测。'
    }
  } catch (error) {
    if (sameTarget()) localError.value = error instanceof Error ? error.message : '镜像检测失败，请重试。'
  } finally {
    probing.value = false
  }
}

async function copyImageText(rawImage: string) {
  const clean = rawImage.trim()
  if (!clean) return
  try {
    await navigator.clipboard?.writeText(clean)
    ElMessage.success('已复制完整镜像地址')
  } catch {
    ElMessage.info(clean)
  }
}

const matchingWorkers = computed(() => {
  if (isDefaultEnv.value || draftReadiness.value.canEnable) return []
  return workers.value.filter(w => {
    if (w.id === draftEnv.value.worker && !draftEnv.value.image) return false
    const worker = environmentWorker(props.overview, { worker: w.id })
    return evaluateEnvironmentDependencies({
      worker, lang: draftEnv.value.lang, required: draftEnv.value.required, backend: props.overview?.backend,
    }).canEnable
  })
})

function useMatchingWorker(worker: SandboxWorker) {
  draftEnv.value.worker = worker.id
  draftEnv.value.image = ''
  sourceMode.value = 'preset'
  localError.value = ''
}

function runningCountForEnv(envId: string): number {
  return tasks.value.filter((t) => t.state === 'RUNNING' && t.envId === envId).length
}

function activeOrQueuedCountForEnv(envId: string): number {
  return tasks.value.filter((t) => (t.state === 'RUNNING' || t.state === 'QUEUED') && t.envId === envId).length
}

function workerSharedEnvNames(workerId: string, excludeEnvId?: string): string[] {
  return environments.value
    .filter((e) => e.worker === workerId && e.id !== excludeEnvId)
    .map((e) => e.name)
}

function initDraftForEdit(envId: string | null) {
  sourceMode.value = envId && environments.value.find(env => env.id === envId)?.image ? 'custom' : 'preset'
  probeMessage.value = ''
  localError.value = ''
  picks.value = []
  componentModalVisible.value = false
  skillPickerVisible.value = false
  reviewDialogVisible.value = false

  if (envId === null) {
    const base = environments.value.find((e) => e.id === 'default') ?? environments.value[0] ?? null
    templateEnvId.value = base?.id ?? ''
    const defaultWorker = workers.value[0]?.id ?? 'default'
    draftEnv.value = {
      id: '',
      name: '',
      worker: base?.worker ?? defaultWorker,
      version: 1,
      max: base ? Math.min(128, Math.max(1, base.max)) : 2,
      timeout: base ? Math.min(300, Math.max(1, base.timeout)) : 30,
      out: base?.out ?? 256,
      lang: base?.lang?.length ? dedupeLowerIds(base.lang) : ['python'],
      skills: [],
      required: base ? dedupeLowerIds(base.required) : [],
      image: '',
    }
    return
  }

  const target = environments.value.find((e) => e.id === envId)
  if (!target) return
  templateEnvId.value = ''
  draftEnv.value = {
    id: target.id,
    name: target.name,
    worker: target.id === 'default' ? 'default' : target.worker,
    version: target.version,
    max: target.max,
    timeout: target.timeout,
    out: target.out,
    lang: dedupeLowerIds(target.lang),
    skills: target.id === 'default' ? [] : dedupeSkillRefs(target.skills),
    required: dedupeLowerIds(target.required),
    image: target.id === 'default' ? '' : (target.image ?? '').trim(),
  }
}

function applyTemplate(envId: string) {
  const tpl = environments.value.find((e) => e.id === envId)
  if (!tpl) return
  templateEnvId.value = envId
  draftEnv.value = {
    ...draftEnv.value,
    worker: tpl.worker,
    max: tpl.max,
    timeout: tpl.timeout,
    out: tpl.out,
    lang: dedupeLowerIds(tpl.lang),
    required: dedupeLowerIds(tpl.required),
    image: (tpl.image ?? '').trim(),
  }
  sourceMode.value = draftEnv.value.image ? 'custom' : 'preset'
  localError.value = ''
}

watch(
  () => [props.panel, props.editingEnvId] as const,
  ([nextPanel, nextEditId]) => {
    localError.value = ''
    if (nextPanel === 'envEdit') {
      initDraftForEdit(nextEditId)
    }
    if (nextPanel === 'env') {
      componentFilterKind.value = 'all'
    }
  },
  { immediate: true },
)

const drawerTitle = computed(() => {
  switch (props.panel) {
    case 'check':
      return '运行自检'
    case 'env':
      return '环境详情'
    case 'envEdit':
      return isCreateMode.value ? '新建运行环境' : '编辑环境配置'
    case 'task':
      return '任务详情'
    default:
      return '沙箱管理'
  }
})

const envDiffs = computed(() => (
  computeEnvironmentDiff(draftEnv.value, originalEditingEnv.value, props.overview?.backend)
))

const isDirty = computed(() => {
  if (props.panel === 'envEdit') {
    if (isCreateMode.value) {
      return Boolean(draftEnv.value.name.trim()) || draftEnv.value.skills.length > 0 || Boolean(draftEnv.value.image?.trim())
    }
    return envDiffs.value.length > 0
  }
  return false
})

function requestClose() {
  if (props.submitting) return
  if (isDirty.value) {
    discardConfirmVisible.value = true
    return
  }
  forceClose()
}

function forceClose() {
  discardConfirmVisible.value = false
  componentModalVisible.value = false
  skillPickerVisible.value = false
  reviewDialogVisible.value = false
  picks.value = []
  localError.value = ''
  emit('update:panel', '')
}

const inspectedPublishedStatus = computed(() => {
  if (!inspectedEnv.value) return null
  return evaluatePublishedEnvironmentStatus(props.overview, inspectedEnv.value)
})

const inspectedReadiness = computed(() => {
  if (!inspectedEnv.value) return null
  return evaluateEnvironmentDependencies({
    worker: inspectedEnvWorker.value,
    lang: inspectedEnv.value.lang,
    required: inspectedEnv.value.required,
    backend: props.overview?.backend,
    image: inspectedEnv.value.image,
  })
})

const draftReadiness = computed(() => (
  evaluateEnvironmentDependencies({
    worker: selectedDraftWorker.value,
    lang: draftEnv.value.lang,
    required: draftEnv.value.required,
    backend: props.overview?.backend,
    image: draftEnv.value.image,
  })
))

const addModalReadiness = computed(() => (
  evaluateEnvironmentDependencies({
    worker: selectedDraftWorker.value,
    lang: draftEnv.value.lang,
    required: draftEnv.value.required,
    pendingPicks: picks.value,
    backend: props.overview?.backend,
    image: draftEnv.value.image,
  })
))

const effectiveDraftComponents = computed<SandboxComponent[]>(() => selectedDraftWorker.value?.components ?? [])

const inspectedEffectiveImage = computed(() => {
  if (!inspectedEnv.value) return ''
  return (inspectedEnv.value.image ?? '').trim() || (inspectedEnvWorker.value?.image ?? '').trim()
})

const inspectedFormattedImage = computed(() => formatSandboxImageRef(inspectedEffectiveImage.value))

const draftEffectiveImage = computed(() => {
  if (sourceMode.value === 'archive' && !(draftEnv.value.image ?? '').trim()) return ''
  if (sourceMode.value === 'custom') return (draftEnv.value.image ?? '').trim()
  return (draftEnv.value.image ?? '').trim() || (selectedDraftWorker.value?.image ?? '').trim()
})

const draftFormattedImage = computed(() => formatSandboxImageRef(draftEffectiveImage.value))

function workerRequirements(worker?: SandboxWorker): string[] {
  if (!worker) return []
  return dedupeLowerIds([
    ...environments.value.filter((env) => env.worker === worker.id).flatMap((env) => [...env.lang, ...env.required]),
    ...(worker.components ?? []).filter((item) => item.available).map((item) => item.id),
  ])
}

const manifestForInspected = computed<SandboxBuildManifest>(() => (
  buildSandboxManifest({
    lang: inspectedEnv.value?.lang ?? [],
    existingRequired: workerRequirements(inspectedEnvWorker.value),
    draftRequired: inspectedEnv.value?.required ?? [],
  })
))

const manifestForDraft = computed<SandboxBuildManifest>(() => (
  buildSandboxManifest({
    lang: draftEnv.value.lang,
    existingRequired: workerRequirements(selectedDraftWorker.value),
    draftRequired: draftEnv.value.required,
    addedPicks: picks.value,
  })
))

function downloadManifest(manifest: SandboxBuildManifest, envName: string) {
  const json = `${JSON.stringify(manifest, null, 2)}\n`
  const blob = new Blob([json], { type: 'application/json;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const cleanSlug = envName.trim().replace(/[^a-zA-Z0-9\u4e00-\u9fa5_-]+/g, '-') || 'sandbox'
  const link = document.createElement('a')
  link.href = url
  link.download = `reachai-sandbox-${cleanSlug}-manifest.json`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
  emit('manifest-downloaded', manifest)
}

interface DisplayComponentRow {
  id: string
  name: string
  kind: SandboxComponent['kind']
  kindLabel: string
  version: string
  description: string
  status: 'available' | 'pending' | 'unverified'
}

const inspectedComponents = computed<DisplayComponentRow[]>(() => {
  const env = inspectedEnv.value
  if (!env) return []
  const worker = inspectedEnvWorker.value
  const resolvedCatalog = worker?.components ?? []
  const workerHasCatalog = worker?.status === 'UP' && Array.isArray(worker.components)
  const catalogMap = new Map<string, SandboxComponent>()
  for (const c of resolvedCatalog) {
    if (c?.id) catalogMap.set(normalizeComponentId(c.id), c)
  }

  const ids = dedupeLowerIds([
    ...env.lang, ...env.required,
    ...(workerHasCatalog ? resolvedCatalog.filter((c) => c.available).map((c) => c.id) : []),
  ])
  return ids
    .map((id): DisplayComponentRow => {
      const found = catalogMap.get(id)
      const fallbackKind: SandboxComponent['kind'] =
        id === 'python' || id === 'node' || id === 'shell' ? 'language' : 'python'
      const kind = found?.kind ?? fallbackKind
      const status: DisplayComponentRow['status'] = !workerHasCatalog
        ? 'unverified'
        : found?.available
          ? 'available'
          : 'pending'
      return {
        id,
        name: found?.name || SANDBOX_LANGUAGE_LABELS[id] || id,
        kind,
        kindLabel: SANDBOX_KIND_LABELS[kind],
        version: found?.version || (workerHasCatalog ? '未安装' : isOpenSandboxMode.value ? '按需复检' : '待验证'),
        description: found?.description || (kind === 'language' ? '脚本运行时' : '最低依赖要求'),
        status,
      }
    })
    .filter((item) => componentFilterKind.value === 'all' || item.kind === componentFilterKind.value)
})

const candidateStats = computed(() => {
  const catalog = effectiveDraftComponents.value
  let ready = 0
  let pending = 0
  for (const c of catalog) {
    if (c.available) ready += 1
    else pending += 1
  }
  return { ready, pending }
})

const candidateComponents = computed<SandboxComponent[]>(() => {
  const catalog = effectiveDraftComponents.value
  const kw = componentQuery.value.trim().toLowerCase()
  const existingSet = new Set(draftEnv.value.required.map(normalizeComponentId))

  return [...catalog]
    .filter((comp) => {
      if (onlyReadyComponents.value && !comp.available) {
        return false
      }
      if (componentModalFilterKind.value !== 'all' && comp.kind !== componentModalFilterKind.value) {
        return false
      }
      if (!kw) return true
      const haystack = [
        comp.id,
        comp.name,
        comp.description,
        comp.version,
        SANDBOX_KIND_LABELS[comp.kind],
      ]
        .join(' ')
        .toLowerCase()
      return haystack.includes(kw)
    })
    .sort((a, b) => {
      const aInc = existingSet.has(normalizeComponentId(a.id)) ? 1 : 0
      const bInc = existingSet.has(normalizeComponentId(b.id)) ? 1 : 0
      if (aInc !== bInc) return aInc - bInc
      const aReady = a.available ? 0 : 1
      const bReady = b.available ? 0 : 1
      return aReady - bReady
    })
})

function isComponentInDraft(id: string): boolean {
  const norm = normalizeComponentId(id)
  return draftEnv.value.required.includes(norm)
}

function isDraftComponentAvailable(id: string): 'available' | 'pending' | 'unverified' {
  const worker = selectedDraftWorker.value
  if (!worker || worker.status !== 'UP' || !Array.isArray(worker.components)) {
    return 'unverified'
  }
  const found = effectiveDraftComponents.value.find((c) => normalizeComponentId(c.id) === normalizeComponentId(id))
  return found?.available ? 'available' : 'pending'
}

function stripPendingDraftDependencies() {
  const missingSet = new Set(draftReadiness.value.missingComponentIds.map(normalizeComponentId))
  if (missingSet.size > 0) {
    draftEnv.value.required = draftEnv.value.required.filter(
      (id) => !missingSet.has(normalizeComponentId(id)),
    )
  }
  const unsupportedLangSet = new Set(draftReadiness.value.unsupportedLanguages.map(normalizeComponentId))
  if (unsupportedLangSet.size > 0) {
    const remainingLangs = draftEnv.value.lang.filter(
      (id) => !unsupportedLangSet.has(normalizeComponentId(id)),
    )
    if (remainingLangs.length > 0) {
      draftEnv.value.lang = remainingLangs
    }
  }
  localError.value = ''
}

function isLanguageAvailableOnWorker(langId: string): 'available' | 'pending' | 'unverified' {
  const worker = selectedDraftWorker.value
  if (!worker || worker.status !== 'UP') return 'unverified'
  if (Array.isArray(worker.allowedRuntimes) && worker.allowedRuntimes.length > 0) {
    const allowed = worker.allowedRuntimes.map(normalizeComponentId)
    if (!allowed.includes(langId)) return 'pending'
  }
  if (Array.isArray(worker.components)) {
    const comp = worker.components.find((c) => normalizeComponentId(c.id) === langId)
    if (comp && !comp.available) return 'pending'
    return 'available'
  }
  return 'unverified'
}

function openComponentModal() {
  picks.value = []
  componentQuery.value = ''
  componentModalFilterKind.value = 'all'
  onlyReadyComponents.value = false
  localError.value = ''
  componentModalVisible.value = true
}

function confirmAddPicks() {
  if (picks.value.length === 0) return
  draftEnv.value.required = dedupeLowerIds([...draftEnv.value.required, ...picks.value])
  for (const picked of picks.value) {
    const norm = normalizeComponentId(picked)
    if ((norm === 'python' || norm === 'node' || norm === 'shell') && !draftEnv.value.lang.includes(norm)) {
      draftEnv.value.lang = dedupeLowerIds([...draftEnv.value.lang, norm])
    }
  }
  picks.value = []
  localError.value = ''
  componentModalVisible.value = false
}

function removeDraftComponent(compId: string) {
  const norm = normalizeComponentId(compId)
  draftEnv.value.required = draftEnv.value.required.filter((id) => id !== norm)
}

function toggleDraftLanguage(langId: string) {
  const norm = normalizeComponentId(langId)
  if (draftEnv.value.lang.includes(norm)) {
    draftEnv.value.lang = draftEnv.value.lang.filter((id) => id !== norm)
  } else {
    draftEnv.value.lang = dedupeLowerIds([...draftEnv.value.lang, norm])
  }
}

function toggleComponentPick(compId: string) {
  const norm = normalizeComponentId(compId)
  if (isComponentInDraft(norm)) return
  if (picks.value.includes(norm)) {
    picks.value = picks.value.filter((id) => id !== norm)
  } else {
    picks.value = dedupeLowerIds([...picks.value, norm])
  }
}

const timeoutLimit = computed(() => Math.floor((selectedDraftWorker.value?.maxTimeoutMs ?? 300000) / 1000))
const outputLimit = computed(() => Math.floor((selectedDraftWorker.value?.maxOutputBytes ?? 1048576) / 1024))
const outputLimitChoices = computed(() =>
  [...new Set([...SANDBOX_OUTPUT_LIMIT_OPTIONS, outputLimit.value, draftEnv.value.out])]
    .filter((value) => value > 0 && value <= outputLimit.value)
    .sort((a, b) => a - b)
)

const resolvedSkillChoices = computed<SandboxPresetSkillOption[]>(() => {
  const byValue = new Map<string, SandboxPresetSkillOption>()
  for (const option of props.skillOptions) {
    byValue.set(option.value, { ...option, boundEnvId: undefined, boundEnvName: undefined })
  }
  for (const env of environments.value) {
    for (const skill of env.skills ?? []) {
      if (!byValue.has(skill)) {
        byValue.set(skill, { value: skill, label: skill, displayName: skill })
      }
      if (env.id !== draftEnv.value.id) {
        const current = byValue.get(skill)!
        current.boundEnvId = env.id
        current.boundEnvName = env.name
      }
    }
  }
  for (const skill of draftEnv.value.skills) {
    if (!byValue.has(skill)) {
      byValue.set(skill, { value: skill, label: skill, displayName: skill })
    }
  }
  return [...byValue.values()]
})

const skillCatalogMap = computed(() => {
  const map = new Map<string, SandboxPresetSkillOption>()
  for (const item of resolvedSkillChoices.value) {
    map.set(item.value, item)
  }
  return map
})

const hasExplicitScriptMetadata = computed(() => (
  resolvedSkillChoices.value.some((sk) => typeof sk.hasScripts === 'boolean')
))

const filteredSkillChoices = computed(() => {
  const kw = skillPickerQuery.value.trim().toLowerCase()
  return resolvedSkillChoices.value.filter((sk) => {
    const alreadyPicked = skillPicks.value.includes(sk.value)
    if (
      skillFilterMode.value === 'script'
      && hasExplicitScriptMetadata.value
      && sk.hasScripts === false
      && !alreadyPicked
    ) {
      return false
    }
    if (!kw) return true
    const haystack = [
      sk.value,
      sk.displayName ?? '',
      sk.label,
      sk.description ?? '',
      ...(sk.requiredRuntimes ?? []),
      ...(sk.requiredComponents ?? []),
    ]
      .join(' ')
      .toLowerCase()
    return haystack.includes(kw)
  })
})

function openSkillPickerModal() {
  skillPicks.value = [...draftEnv.value.skills]
  skillPickerQuery.value = ''
  skillFilterMode.value = hasExplicitScriptMetadata.value ? 'script' : 'all'
  syncSkillDepsOnConfirm.value = true
  skillPickerVisible.value = true
}

function isSkillOptionDisabled(sk: SandboxPresetSkillOption): boolean {
  if (sk.boundEnvId) return true
  if (sk.hasScripts === false && !skillPicks.value.includes(sk.value)) return true
  return false
}

function toggleSkillPick(skillRef: string) {
  const option = skillCatalogMap.value.get(skillRef)
  if (option && isSkillOptionDisabled(option)) return
  if (skillPicks.value.includes(skillRef)) {
    skillPicks.value = skillPicks.value.filter((s) => s !== skillRef)
  } else {
    skillPicks.value = dedupeSkillRefs([...skillPicks.value, skillRef])
  }
}

function syncDependenciesFromSkills(skillRefs: readonly string[]) {
  const nextLangs = [...draftEnv.value.lang]
  const nextReqs = [...draftEnv.value.required]
  for (const refId of skillRefs) {
    const meta = skillCatalogMap.value.get(refId)
    if (!meta) continue
    for (const rt of meta.requiredRuntimes ?? []) {
      const norm = normalizeComponentId(rt)
      if ((norm === 'python' || norm === 'node' || norm === 'shell') && !nextLangs.includes(norm)) {
        nextLangs.push(norm)
      }
    }
    for (const comp of meta.requiredComponents ?? []) {
      const norm = normalizeComponentId(comp)
      if (norm && norm !== 'python' && norm !== 'node' && norm !== 'shell' && !nextReqs.includes(norm)) {
        nextReqs.push(norm)
      }
    }
  }
  draftEnv.value.lang = dedupeLowerIds(nextLangs)
  draftEnv.value.required = dedupeLowerIds(nextReqs)
}

function confirmSkillPicks() {
  draftEnv.value.skills = dedupeSkillRefs(skillPicks.value)
  if (syncSkillDepsOnConfirm.value) {
    syncDependenciesFromSkills(draftEnv.value.skills)
  }
  localError.value = ''
  skillPickerVisible.value = false
}

function removeBoundSkill(skillRef: string) {
  draftEnv.value.skills = draftEnv.value.skills.filter((s) => s !== skillRef)
}

const unsyncedSkillDependencies = computed(() => {
  const missingLangs = new Set<string>()
  const missingComps = new Set<string>()
  for (const refId of draftEnv.value.skills) {
    const meta = skillCatalogMap.value.get(refId)
    if (!meta) continue
    for (const rt of meta.requiredRuntimes ?? []) {
      const norm = normalizeComponentId(rt)
      if ((norm === 'python' || norm === 'node' || norm === 'shell') && !draftEnv.value.lang.includes(norm)) {
        missingLangs.add(norm)
      }
    }
    for (const comp of meta.requiredComponents ?? []) {
      const norm = normalizeComponentId(comp)
      if (norm && norm !== 'python' && norm !== 'node' && norm !== 'shell' && !draftEnv.value.required.includes(norm)) {
        missingComps.add(norm)
      }
    }
  }
  return [...missingLangs, ...missingComps]
})

function formatSkillDependencyHint(sk: SandboxPresetSkillOption): string {
  const items = [
    ...(sk.requiredRuntimes ?? []).map((r) => SANDBOX_LANGUAGE_LABELS[r] || r),
    ...(sk.requiredComponents ?? []),
  ]
  return [...new Set(items)].join(' · ')
}

function isValidInt(value: unknown, min: number, max: number): boolean {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max
}

function validateDraftBasics(): boolean {
  localError.value = ''
  const trimmedName = draftEnv.value.name.trim()
  draftEnv.value.name = trimmedName

  if (!trimmedName) {
    localError.value = '请填写环境名称'
    return false
  }
  if (environments.value.some((e) => e.id !== draftEnv.value.id && e.name.trim() === trimmedName)) {
    localError.value = '环境名称不能与已有环境重复'
    return false
  }
  if (!draftEnv.value.worker || !presetWorkers.value.some((w) => w.id === draftEnv.value.worker)) {
    localError.value = `请选择部署预置的${baseConceptLabel.value}`
    return false
  }
  if (isDefaultEnv.value && draftEnv.value.worker !== 'default') {
    localError.value = `默认环境固定使用 default ${baseConceptLabel.value}`
    return false
  }
  if (!isValidInt(draftEnv.value.max, 1, 128)) {
    localError.value = '并发上限请输入 1–128 之间的整数'
    return false
  }
  if (!isValidInt(draftEnv.value.timeout, 1, timeoutLimit.value)) {
    localError.value = `单次超时请输入 1–${timeoutLimit.value} 之间的整数`
    return false
  }
  if (!isValidInt(draftEnv.value.out, 1, outputLimit.value)) {
    localError.value = `当前${baseConceptLabel.value}的输出上限为 ${outputLimit.value} KB，请重新选择`
    return false
  }
  if (!isCreateMode.value && runningCountForEnv(draftEnv.value.id) > draftEnv.value.max) {
    localError.value = '并发上限不能低于该环境当前运行中的任务数'
    return false
  }
  if (draftEnv.value.lang.length === 0) {
    localError.value = '请至少勾选一种允许执行的脚本语言'
    return false
  }
  if (isOpenSandboxMode.value && !isDefaultEnv.value) {
    const trimmedImage = (draftEnv.value.image ?? '').trim()
    draftEnv.value.image = trimmedImage
    const imageError = sourceError()
    if (imageError) {
      localError.value = imageError
      return false
    }
  } else {
    draftEnv.value.image = ''
  }
  if (!isDefaultEnv.value) {
    const conflictSkill = draftEnv.value.skills.find((skill) =>
      environments.value.some((e) => e.id !== draftEnv.value.id && (e.skills ?? []).includes(skill)),
    )
    if (conflictSkill) {
      localError.value = `Skill「${conflictSkill}」已关联到其他环境，不能重复关联`
      return false
    }
  }
  if (isOpenSandboxMode.value && !environmentWorker(props.overview, draftEnv.value)?.imageVerified) {
    localError.value = '请先点击「检测镜像」，确认运行语言和最低依赖要求均可用。'
    return false
  }
  return true
}

function handlePrimarySubmitClick() {
  if (!validateDraftBasics()) return
  if (isCreateMode.value) {
    if (!draftReadiness.value.canEnable) {
      localError.value = draftReadiness.value.reason || '当前存在未满足的最低依赖要求，请处理后再发布'
      return
    }
    handlePublishEnv()
    return
  }
  if (envDiffs.value.length === 0) {
    localError.value = '尚未修改任何环境配置'
    return
  }
  reviewDialogVisible.value = true
}

function handlePublishEnv() {
  localError.value = ''
  if (isOpenSandboxMode.value && !environmentWorker(props.overview, draftEnv.value)?.imageVerified) {
    localError.value = '镜像检测结果已过期，请重新点击「检测镜像」。'
    return
  }
  if (!draftReadiness.value.canEnable) {
    localError.value = draftReadiness.value.reason || '依赖尚未就绪，阻止发布该环境'
    return
  }
  const trimmedImage = isOpenSandboxMode.value && !isDefaultEnv.value
    ? (draftEnv.value.image ?? '').trim()
    : ''
  const payload: SandboxEnvironment = {
    id: isCreateMode.value ? '' : draftEnv.value.id,
    name: draftEnv.value.name.trim(),
    worker: isDefaultEnv.value ? 'default' : draftEnv.value.worker,
    version: isCreateMode.value ? 1 : draftEnv.value.version,
    max: draftEnv.value.max,
    timeout: draftEnv.value.timeout,
    out: draftEnv.value.out,
    lang: dedupeLowerIds(draftEnv.value.lang),
    skills: isDefaultEnv.value ? [] : dedupeSkillRefs(draftEnv.value.skills),
    required: dedupeLowerIds(draftEnv.value.required),
    ...(trimmedImage ? { image: trimmedImage } : {}),
  }
  reviewDialogVisible.value = false
  emit('publish-env', payload)
}

const taskOrigin = computed(() => parseSandboxTaskOrigin(props.selectedTask))
const taskDestination = computed(() => {
  const { kind, identifier } = taskOrigin.value
  const id = encodeURIComponent(identifier)
  if (kind === 'AGENT_CODE') return identifier === 'code' ? '/agent' : { path: '/agent', query: { agent: identifier } }
  if (kind === 'WORKFLOW_CODE') return identifier === 'code' ? '/workflows' : `/workflows/${id}/studio`
  return { path: '/skills', query: { skill: identifier } }
})

const taskLinkedEnv = computed<SandboxEnvironment | null>(() => {
  if (!props.selectedTask) return null
  return environments.value.find((e) => e.id === props.selectedTask!.envId) ?? null
})

function resolveEnvName(envId: string): string {
  return environments.value.find((e) => e.id === envId)?.name || envId || '未知环境'
}

const checkSummary = computed(() => {
  if (props.checking) {
    return { type: 'info' as const, text: '正在执行沙箱连通性、签名与环境依赖自检…' }
  }
  if (props.checkError) {
    return { type: 'error' as const, text: props.checkError }
  }
  if (checks.value.length === 0) {
    return { type: 'warning' as const, text: '尚未返回自检明细项，可点击下方「重新自检」触发实时检查。' }
  }
  const realFailed = checks.value.filter((c) => !c.ok && !isEphemeralProbeCacheCheck(c, props.overview?.backend)).length
  const cachePending = checks.value.filter((c) => isEphemeralProbeCacheCheck(c, props.overview?.backend)).length
  if (realFailed > 0) {
    return {
      type: 'error' as const,
      text: `自检发现 ${realFailed} 项异常${props.lastCheckedAt ? ` · ${props.lastCheckedAt}` : ''}`,
    }
  }
  if (cachePending > 0) {
    return {
      type: 'info' as const,
      text: `控制面连通正常；${cachePending} 个环境镜像将在首次执行任务时按需自动复检${props.lastCheckedAt ? ` · ${props.lastCheckedAt}` : ''}`,
    }
  }
  return {
    type: 'success' as const,
    text: `自检通过（${checks.value.length}/${checks.value.length}）${props.lastCheckedAt ? ` · ${props.lastCheckedAt}` : ''}`,
  }
})

const combinedError = computed(() => localError.value || props.submitError)
</script>

<template>
  <AppDrawer
    :model-value="Boolean(props.panel)"
    :title="drawerTitle"
    size="560px"
    :before-close="requestClose"
    @update:model-value="(val) => { if (!val) requestClose() }"
  >
    <!-- 1. 运行自检 -->
    <div v-if="props.panel === 'check'" class="sandbox-drawer-body" data-testid="sandbox-drawer-check">
      <LiquidGlassNotice :type="checkSummary.type" :description="checkSummary.text">
        <template v-if="props.checkError" #actions>
          <LiquidGlassButton size="small" :loading="props.checking" @click="emit('run-check')">
            重试自检
          </LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <section v-if="checks.length > 0" class="sandbox-drawer-section">
        <h3>自检项目 · {{ checks.length }}</h3>
        <div
          v-for="(item, idx) in checks"
          :key="`${item.name}-${idx}`"
          class="sandbox-list-row"
          data-testid="sandbox-check-item"
        >
          <div class="sandbox-list-row__main">
            <b>{{ item.name }}</b>
            <small>{{ item.message || '—' }}</small>
          </div>
          <span
            v-if="isEphemeralProbeCacheCheck(item, props.overview?.backend)"
            class="sandbox-pill is-neutral"
          >
            按需复检
          </span>
          <span v-else class="sandbox-pill" :class="item.ok ? 'is-success' : 'is-danger'">
            {{ item.ok ? '通过' : '异常' }}
          </span>
        </div>
      </section>

      <section class="sandbox-drawer-section">
        <h3>{{ baseConceptLabel }}状态 · {{ workers.length }}</h3>
        <div v-if="workers.length === 0" class="sandbox-inline-empty">
          尚未发现预置{{ baseConceptLabel }}（待验证）
        </div>
        <div v-for="w in workers" :key="w.id" class="sandbox-list-row">
          <div class="sandbox-list-row__main">
            <b>{{ isOpenSandboxMode ? `运行底座 ${w.id}` : `执行节点 ${w.id}` }}</b>
            <small>
              <template v-if="w.image">
                默认镜像：{{ formatSandboxImageRef(w.image).compact }} ·
              </template>
              {{ w.profile ? `规格：${w.profile} · ` : '' }}
              {{ typeof w.maxConcurrency === 'number' ? `总并发 ${w.activeExecutions ?? 0}/${w.maxConcurrency}` : '总并发待同步' }}
              {{ w.message ? ` · ${w.message}` : '' }}
            </small>
          </div>
          <span
            class="sandbox-pill"
            :class="w.status === 'UP' ? 'is-success' : w.status === 'DOWN' ? 'is-danger' : 'is-neutral'"
          >
            {{ w.status === 'UP' ? isOpenSandboxMode ? '已连接' : '在线' : w.status === 'DOWN' ? '不可用' : '待验证' }}
          </span>
        </div>
      </section>
    </div>

    <!-- 2. 环境详情 -->
    <div v-else-if="props.panel === 'env' && inspectedEnv" class="sandbox-drawer-body" data-testid="sandbox-drawer-env">
      <div class="sandbox-env-hero">
        <div class="sandbox-env-hero__main">
          <div class="sandbox-env-hero__title">
            <h3>{{ inspectedEnv.name }}</h3>
            <span class="sandbox-ver-pill">v{{ inspectedEnv.version }}</span>
            <span v-if="inspectedEnv.id === 'default'" class="sandbox-pill is-purple">默认兜底</span>
            <span
              v-if="inspectedPublishedStatus"
              class="sandbox-pill"
              :class="`is-${inspectedPublishedStatus.tone}`"
            >
              {{ inspectedPublishedStatus.label }}
            </span>
          </div>
          <small>
            {{ baseConceptLabel }}: {{ inspectedEnv.worker }}
            · 并发 {{ runningCountForEnv(inspectedEnv.id) }} / {{ inspectedEnv.max }}
            · 超时 {{ inspectedEnv.timeout }}s
            · 输出上限 {{ inspectedEnv.out }} KB
          </small>
          <div v-if="inspectedFormattedImage.full" class="sandbox-image-bar">
            <span class="sandbox-image-bar__label">运行镜像</span>
            <code class="sandbox-image-bar__repo" :title="inspectedFormattedImage.full">
              {{ inspectedFormattedImage.baseRef }}
            </code>
            <code
              v-if="inspectedFormattedImage.shortDigest"
              class="sandbox-digest-pill"
              :title="inspectedFormattedImage.full"
            >
              {{ inspectedFormattedImage.shortDigest }}
            </code>
            <button
              type="button"
              class="sandbox-copy-btn"
              title="复制完整镜像地址"
              aria-label="复制完整镜像地址"
              @click="copyImageText(inspectedFormattedImage.full)"
            >
              <el-icon aria-hidden="true"><CopyDocument /></el-icon>
            </button>
          </div>
        </div>
      </div>

      <div class="sandbox-info-grid">
        <div class="sandbox-skill-box">
          <small>关联专属 Skill</small>
          <p v-if="inspectedEnv.id === 'default'">
            默认沙箱环境：自动承接所有未指定专属环境的已授权脚本任务。
          </p>
          <div v-else-if="inspectedEnv.skills.length > 0" class="sandbox-chips is-wrap">
            <span v-for="sk in inspectedEnv.skills" :key="sk" class="sandbox-chip">
              <strong>{{ skillCatalogMap.get(sk)?.displayName || sk }}</strong>
              <code v-if="skillCatalogMap.get(sk)?.displayName && skillCatalogMap.get(sk)?.displayName !== sk">{{ sk }}</code>
            </span>
          </div>
          <p v-else>
            未关联专属 Skill（可供 Agent / Workflow 显式指定，或在默认环境缺依赖时按兼容度匹配）。
          </p>
        </div>

        <div class="sandbox-skill-box">
          <small>最低依赖要求 · {{ inspectedEnv.required.length }}</small>
          <div v-if="inspectedEnv.required.length > 0" class="sandbox-chips is-wrap">
            <span v-for="reqId in inspectedEnv.required" :key="reqId" class="sandbox-chip">
              <code>{{ reqId }}</code>
            </span>
          </div>
          <p v-else>
            未声明额外依赖要求，仅校验允许执行的脚本语言（{{ inspectedEnv.lang.map((l) => SANDBOX_LANGUAGE_LABELS[l] || l).join(' / ') }}）。
          </p>
        </div>
      </div>

      <LiquidGlassNotice
        v-if="inspectedPublishedStatus && !inspectedPublishedStatus.canEnable && inspectedPublishedStatus.label !== '按需复检'"
        :type="inspectedPublishedStatus.state === 'worker_down' ? 'error' : 'warning'"
        :title="inspectedPublishedStatus.state === 'missing_deps' ? '缺少最低依赖要求组件' : '环境状态待确认'"
        :description="inspectedPublishedStatus.reason"
      >
        <template #actions>
          <LiquidGlassButton
            v-if="inspectedReadiness?.state === 'missing_deps'"
            size="small"
            data-testid="sandbox-download-manifest-inspect"
            @click="downloadManifest(manifestForInspected, inspectedEnv.name)"
          >
            <el-icon aria-hidden="true"><Download /></el-icon>
            <span>下载依赖清单</span>
          </LiquidGlassButton>
          <LiquidGlassButton size="small" :loading="props.checking" @click="emit('run-check')">
            运行自检
          </LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <div class="sandbox-drawer-section">
        <div class="sandbox-section-split">
          <h3>已安装组件与语言 · {{ inspectedComponents.length }}</h3>
        </div>
        <div class="sandbox-filter-pills" role="group" aria-label="组件分类筛选">
          <button
            v-for="g in SANDBOX_COMPONENT_GROUPS"
            :key="g.key"
            type="button"
            :class="{ 'is-selected': componentFilterKind === g.key }"
            @click="componentFilterKind = g.key"
          >
            {{ g.label }}
          </button>
        </div>

        <div v-if="inspectedComponents.length === 0" class="sandbox-inline-empty">
          该分类下暂无检出或声明的组件
        </div>
        <div v-for="comp in inspectedComponents" :key="comp.id" class="sandbox-list-row">
          <div class="sandbox-list-row__main">
            <b>{{ comp.name }} <code v-if="comp.name.toLowerCase() !== comp.id">{{ comp.id }}</code></b>
            <small>{{ comp.kindLabel }} · {{ comp.description }}</small>
          </div>
          <div class="sandbox-list-row__end">
            <code>{{ comp.version }}</code>
            <span
              class="sandbox-pill"
              :class="comp.status === 'available' ? 'is-success' : comp.status === 'pending' ? 'is-warning' : 'is-neutral'"
            >
              {{ comp.status === 'available' ? '已安装' : comp.status === 'pending' ? '缺失' : isOpenSandboxMode ? '按需复检' : '待验证' }}
            </span>
          </div>
        </div>
      </div>
    </div>

    <!-- 3. 新建 / 编辑运行环境 -->
    <div v-else-if="props.panel === 'envEdit'" class="sandbox-drawer-body" data-testid="sandbox-drawer-env-edit">
      <LiquidGlassNotice
        type="info"
        description="发布后仅新提交的任务使用此配置，运行中的任务沿用原版本。"
      />

      <!-- 分组 1：基本信息与运行镜像 -->
      <section class="sandbox-form-group" aria-label="基本信息与运行镜像">
        <header class="sandbox-form-group__head">
          <h4>基本信息与{{ isOpenSandboxMode ? '运行镜像' : '执行节点' }}</h4>
          <el-dropdown
            v-if="isCreateMode && environments.length > 0"
            trigger="click"
            @command="(envId: string) => applyTemplate(envId)"
          >
            <LiquidGlassButton
              link
              source="backdrop"
              type="primary"
              size="small"
              data-testid="sandbox-template-select"
            >
              从已有环境复制…
            </LiquidGlassButton>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="e in environments"
                  :key="e.id"
                  :command="e.id"
                >
                  {{ e.name }}（v{{ e.version }} · {{ baseConceptLabel }} {{ e.worker }}）
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </header>

        <div class="sandbox-field">
          <label for="sandbox-env-name">环境名称</label>
          <LiquidGlassInput
            id="sandbox-env-name"
            v-model="draftEnv.name"
            maxlength="32"
            placeholder="例如 财务报表环境"
            aria-label="环境名称"
            data-testid="sandbox-env-name-input"
          />
        </div>

        <div class="sandbox-field">
          <label>{{ isOpenSandboxMode ? '运行底座（资源规格）' : '执行节点' }}</label>
          <LiquidGlassSelect
            v-model="draftEnv.worker"
            :disabled="isDefaultEnv || probing"
            :dropdown-title="isOpenSandboxMode ? '选择运行底座规格' : '选择部署执行节点'"
            :aria-label="baseConceptLabel"
            data-testid="sandbox-worker-select"
          >
            <el-option
              v-for="w in presetWorkers"
              :key="w.id"
              :value="w.id"
              :label="workerLabel(w)"
            />
          </LiquidGlassSelect>
          <small v-if="isDefaultEnv">
            默认沙箱环境固定使用预置 default {{ baseConceptLabel }}。
          </small>
          <small v-else>
            {{ isOpenSandboxMode ? '运行底座决定容器资源规格与最大并发池；下方可沿用底座默认镜像或替换为自定义镜像。' : '使用部署时预置的执行节点运行隔离脚本；如需按环境切换不同容器镜像，请在部署中启用 OpenSandbox。' }}
            <template v-if="workerSharedEnvNames(draftEnv.worker, draftEnv.id).length > 0">
              当前与「{{ workerSharedEnvNames(draftEnv.worker, draftEnv.id).join('、') }}」共享该{{ baseConceptLabel }}总并发。
            </template>
          </small>
        </div>

        <!-- OpenSandbox 闭合运行镜像与检测卡片 -->
        <div v-if="isOpenSandboxMode" class="sandbox-image-card">
          <div class="sandbox-image-card__top">
            <span class="sandbox-field__label">运行镜像</span>
            <div v-if="!isDefaultEnv" class="sandbox-segmented" role="group" aria-label="运行镜像来源">
              <button
                v-for="item in sourceOptions"
                :key="item.id"
                type="button"
                class="sandbox-segmented__btn"
                :class="{ 'is-active': sourceMode === item.id }"
                :disabled="probing"
                :aria-pressed="sourceMode === item.id"
                :data-testid="`sandbox-source-${item.id}`"
                @click="selectSource(item.id)"
              >
                {{ item.label }}
              </button>
            </div>
          </div>

          <template v-if="!isDefaultEnv && sourceMode === 'custom'">
            <div class="sandbox-field">
              <LiquidGlassInput
                id="sandbox-env-image"
                v-model="draftEnv.image"
                maxlength="270"
                :disabled="probing"
                placeholder="例如 registry.example.com/team/sandbox:v1"
                aria-label="镜像仓库地址"
                data-testid="sandbox-env-image-input"
                @input="localError = ''; probeMessage = ''"
              />
              <small v-if="allowedImagePrefixes.length > 0">
                支持镜像标签或 <code>@sha256</code> 摘要；允许仓库前缀：{{ allowedImagePrefixes.join('、') }}
              </small>
            </div>
          </template>

          <SandboxImageImport
            v-else-if="!isDefaultEnv && sourceMode === 'archive'"
            @imported="useImportedImage"
          />

          <div class="sandbox-probe-bar">
            <div class="sandbox-probe-bar__target">
              <template v-if="draftFormattedImage.full">
                <div class="sandbox-image-bar">
                  <code class="sandbox-image-bar__repo" :title="draftFormattedImage.full">
                    {{ draftFormattedImage.baseRef }}
                  </code>
                  <code
                    v-if="draftFormattedImage.shortDigest"
                    class="sandbox-digest-pill"
                    :title="draftFormattedImage.full"
                  >
                    {{ draftFormattedImage.shortDigest }}
                  </code>
                  <button
                    type="button"
                    class="sandbox-copy-btn"
                    title="复制完整镜像地址"
                    aria-label="复制完整镜像地址"
                    @click="copyImageText(draftFormattedImage.full)"
                  >
                    <el-icon aria-hidden="true"><CopyDocument /></el-icon>
                  </button>
                </div>
              </template>
              <span v-else class="sandbox-probe-bar__placeholder">
                {{ sourceMode === 'archive' ? '导入镜像包后将自动填入带摘要的仓库地址' : '尚未填写有效镜像地址' }}
              </span>

              <div class="sandbox-probe-bar__meta">
                <span v-if="selectedDraftWorker?.imageVerified && draftFormattedImage.full" class="sandbox-pill is-success">
                  已检测 · {{ effectiveDraftComponents.filter(c => c.available).length }} 项可用
                </span>
                <span v-else class="sandbox-pill is-neutral">
                  {{ probing ? '正在拉起临时沙箱检测…' : '待检测镜像' }}
                </span>
                <small v-if="probeMessage">{{ probeMessage }}</small>
                <small v-else>拉起一次性隔离沙箱核验工作目录、语言与已装组件（结果缓存 15 分钟）。</small>
              </div>
            </div>

            <LiquidGlassButton
              size="small"
              :type="selectedDraftWorker?.imageVerified ? undefined : 'primary'"
              :loading="probing"
              :disabled="!draftFormattedImage.full"
              data-testid="sandbox-probe-image"
              @click="testImage"
            >
              <el-icon v-if="!probing" aria-hidden="true"><CircleCheck /></el-icon>
              <span>{{ probing ? '检测中…' : selectedDraftWorker?.imageVerified ? '重新检测' : '检测镜像' }}</span>
            </LiquidGlassButton>
          </div>

          <details v-if="selectedDraftWorker?.imageVerified" class="sandbox-inventory">
            <summary>查看镜像内检出的组件与版本</summary>
            <div class="sandbox-chips is-wrap">
              <span v-for="c in effectiveDraftComponents" :key="c.id" class="sandbox-chip">
                {{ c.name }} · {{ c.available ? c.version || '已安装' : '未安装' }}
              </span>
            </div>
          </details>
        </div>
      </section>

      <!-- 分组 2：资源配额与允许语言 -->
      <section class="sandbox-form-group" aria-label="资源配额与允许语言">
        <header class="sandbox-form-group__head">
          <h4>资源配额与允许语言</h4>
        </header>

        <div class="sandbox-quota-grid">
          <div class="sandbox-field">
            <label for="sandbox-env-max">并发上限</label>
            <LiquidGlassInput
              id="sandbox-env-max"
              v-model.number="draftEnv.max"
              type="number"
              min="1"
              max="128"
              aria-label="并发上限"
              data-testid="sandbox-env-max-input"
            />
            <small>
              1–128
              <template v-if="typeof selectedDraftWorker?.maxConcurrency === 'number'">
                （{{ baseConceptLabel }}总容量 {{ selectedDraftWorker.maxConcurrency }}）
              </template>
            </small>
          </div>

          <div class="sandbox-field">
            <label for="sandbox-env-timeout">单次超时（秒）</label>
            <LiquidGlassInput
              id="sandbox-env-timeout"
              v-model.number="draftEnv.timeout"
              type="number"
              min="1"
              :max="timeoutLimit"
              aria-label="单次超时（秒）"
              data-testid="sandbox-env-timeout-input"
            />
            <small>1–{{ timeoutLimit }} 秒</small>
          </div>

          <div class="sandbox-field">
            <label>输出上限</label>
            <LiquidGlassSelect
              v-model="draftEnv.out"
              dropdown-title="脚本输出上限"
              aria-label="脚本输出上限（KB）"
              data-testid="sandbox-env-out-select"
            >
              <el-option v-for="kb in outputLimitChoices" :key="kb" :value="kb" :label="`${kb} KB`" />
            </LiquidGlassSelect>
            <small>单次标准输出上限</small>
          </div>
        </div>

        <div class="sandbox-field">
          <span class="sandbox-field__label">允许执行的脚本语言</span>
          <div class="sandbox-lang-pills" role="group" aria-label="允许执行的脚本语言">
            <label
              v-for="lang in SANDBOX_LANGUAGES"
              :key="lang.id"
              class="sandbox-lang-pill"
              :class="{ 'is-checked': draftEnv.lang.includes(lang.id) }"
            >
              <input
                type="checkbox"
                class="sr-only-check"
                :value="lang.id"
                :checked="draftEnv.lang.includes(lang.id)"
                :data-testid="`sandbox-lang-${lang.id}`"
                @change="toggleDraftLanguage(lang.id)"
              >
              <span>{{ lang.label }}</span>
              <span
                v-if="draftEnv.lang.includes(lang.id) && isLanguageAvailableOnWorker(lang.id) === 'pending'"
                class="sandbox-pill is-warning"
              >
                缺失
              </span>
            </label>
          </div>
        </div>
      </section>

      <!-- 分组 3：最低依赖要求与关联专属 Skill -->
      <section class="sandbox-form-group" aria-label="依赖要求与关联 Skill">
        <header class="sandbox-form-group__head">
          <h4>依赖准入与关联 Skill</h4>
        </header>

        <!-- 最低依赖要求 -->
        <div class="sandbox-field">
          <div class="sandbox-section-split">
            <div>
              <span class="sandbox-field__label">最低依赖要求 · {{ draftEnv.required.length }}</span>
              <small class="sandbox-block-hint">声明此环境必须具备的软件库（用于发布与运行前准入校验，不会在线安装软件）。</small>
            </div>
            <LiquidGlassButton
              size="small"
              data-testid="sandbox-open-add-components"
              @click="openComponentModal"
            >
              <el-icon aria-hidden="true"><Plus /></el-icon>
              <span>选择依赖组件</span>
            </LiquidGlassButton>
          </div>

          <div v-if="draftEnv.required.length > 0" class="sandbox-chips is-wrap">
            <span
              v-for="compId in draftEnv.required"
              :key="compId"
              class="sandbox-chip"
              :class="{ 'is-pending': isDraftComponentAvailable(compId) === 'pending' }"
            >
              <span>{{ compId }}</span>
              <em v-if="isDraftComponentAvailable(compId) === 'pending'">缺失</em>
              <button
                type="button"
                class="sandbox-chip__remove"
                :aria-label="`移除依赖 ${compId}`"
                :data-testid="`sandbox-remove-comp-${compId}`"
                @click="removeDraftComponent(compId)"
              >
                <el-icon aria-hidden="true"><Close /></el-icon>
              </button>
            </span>
          </div>
          <div v-else class="sandbox-readonly-note">
            未额外设置最低依赖要求，仅校验上方勾选的脚本语言运行时。
          </div>
        </div>

        <div
          v-if="draftReadiness.state === 'missing_deps'"
          class="sandbox-manifest-box"
          data-testid="sandbox-manifest-notice"
        >
          <div class="sandbox-manifest-box__head">
            <el-icon aria-hidden="true"><WarningFilled /></el-icon>
            <strong>当前镜像/节点缺少依赖：{{ draftReadiness.pendingBuildIds.join('、') }}</strong>
          </div>
          <p>请切换满足依赖的{{ isOpenSandboxMode ? '运行镜像或底座' : '执行节点' }}，或下载构建清单交由运维准备新镜像后再检测。</p>
          <div v-if="matchingWorkers.length" class="sandbox-manifest-box__actions">
            <LiquidGlassButton
              v-for="w in matchingWorkers"
              :key="w.id"
              type="primary"
              size="small"
              :data-testid="`sandbox-match-${w.id}`"
              @click="useMatchingWorker(w)"
            >
              切换至已满足依赖的{{ baseConceptLabel }} {{ w.id }}
            </LiquidGlassButton>
          </div>
          <code class="sandbox-manifest-box__preview">
            {{ JSON.stringify(manifestForDraft) }}
          </code>
          <div class="sandbox-manifest-box__actions">
            <LiquidGlassButton
              size="small"
              data-testid="sandbox-strip-pending-btn"
              @click="stripPendingDraftDependencies"
            >
              <span>移除缺失项</span>
            </LiquidGlassButton>
            <LiquidGlassButton
              size="small"
              type="primary"
              data-testid="sandbox-download-manifest"
              @click="downloadManifest(manifestForDraft, draftEnv.name || draftEnv.id || 'new-env')"
            >
              <el-icon aria-hidden="true"><Download /></el-icon>
              <span>下载依赖清单 JSON</span>
            </LiquidGlassButton>
            <LiquidGlassButton
              size="small"
              :loading="props.checking || probing"
              data-testid="sandbox-check-from-edit"
              @click="isOpenSandboxMode ? testImage() : emit('run-check')"
            >
              <el-icon aria-hidden="true"><CircleCheck /></el-icon>
              <span>重新检测</span>
            </LiquidGlassButton>
          </div>
        </div>

        <!-- 关联专属 Skill（弹窗选择） -->
        <div class="sandbox-field">
          <div class="sandbox-section-split">
            <div>
              <span class="sandbox-field__label">关联专属 Skill · {{ draftEnv.skills.length }}</span>
              <small v-if="!isDefaultEnv" class="sandbox-block-hint">
                指定哪些含脚本的 Skill 默认分流到此环境执行；未指定的 Skill 默认走「默认沙箱环境」。
              </small>
            </div>
            <LiquidGlassButton
              v-if="!isDefaultEnv"
              size="small"
              data-testid="sandbox-open-skill-picker"
              @click="openSkillPickerModal"
            >
              <el-icon aria-hidden="true"><Plus /></el-icon>
              <span>选择 Skill</span>
            </LiquidGlassButton>
          </div>

          <div v-if="isDefaultEnv" class="sandbox-readonly-note" data-testid="sandbox-default-skill-note">
            默认环境无需关联特定 Skill，自动承接所有未指定专属环境的任务。
          </div>
          <template v-else>
            <div v-if="draftEnv.skills.length > 0" class="sandbox-bound-skills">
              <div
                v-for="skillRef in draftEnv.skills"
                :key="skillRef"
                class="sandbox-bound-skill"
                data-testid="sandbox-bound-skill-item"
              >
                <div class="sandbox-bound-skill__main">
                  <div class="sandbox-bound-skill__title">
                    <strong>{{ skillCatalogMap.get(skillRef)?.displayName || skillRef }}</strong>
                    <code>{{ skillRef }}</code>
                  </div>
                  <small v-if="skillCatalogMap.get(skillRef) && formatSkillDependencyHint(skillCatalogMap.get(skillRef)!)">
                    声明依赖：{{ formatSkillDependencyHint(skillCatalogMap.get(skillRef)!) }}
                  </small>
                </div>
                <button
                  type="button"
                  class="sandbox-chip__remove"
                  :aria-label="`取消关联 ${skillRef}`"
                  :data-testid="`sandbox-remove-skill-${skillRef}`"
                  @click="removeBoundSkill(skillRef)"
                >
                  <el-icon aria-hidden="true"><Close /></el-icon>
                </button>
              </div>

              <div v-if="unsyncedSkillDependencies.length > 0" class="sandbox-sync-deps-bar">
                <span>已关联的 Skill 声明了 <code>{{ unsyncedSkillDependencies.join('、') }}</code>，尚未加入当前环境的最低依赖要求</span>
                <LiquidGlassButton
                  link
                  source="backdrop"
                  type="primary"
                  size="small"
                  data-testid="sandbox-sync-skill-deps"
                  @click="syncDependenciesFromSkills(draftEnv.skills)"
                >
                  一键带入依赖要求
                </LiquidGlassButton>
              </div>
            </div>
            <div v-else class="sandbox-readonly-note">
              暂未关联专属 Skill。留空时不会自动拦截默认流量，但仍可供 Agent 或 Workflow 节点显式指定使用。
            </div>
          </template>
        </div>
      </section>
    </div>

    <!-- 4. 任务详情 -->
    <div v-else-if="props.panel === 'task' && props.selectedTask" class="sandbox-drawer-body" data-testid="sandbox-drawer-task">
      <div class="sandbox-env-hero">
        <div>
          <h3>{{ props.selectedTask.name }}</h3>
          <small>任务 ID：{{ props.selectedTask.id }}</small>
        </div>
        <span class="sandbox-pill" :class="`is-${taskStateTone(props.selectedTask.state)}`">
          {{ formatTaskStateLabel(props.selectedTask.state) }}
        </span>
      </div>

      <dl class="sandbox-dl">
        <dt>发起人</dt>
        <dd>{{ props.selectedTask.user || '未知用户' }}</dd>
        <dt>运行环境</dt>
        <dd>{{ resolveEnvName(props.selectedTask.envId) }} · v{{ props.selectedTask.version }}</dd>
        <dt>任务来源</dt>
        <dd>
          {{ props.selectedTask.source || '未知来源' }}
          <router-link v-if="taskOrigin.canNavigate" :to="taskDestination">
            {{ taskOrigin.kind === 'SKILL' ? '查找对应 Skill' : taskOrigin.actionLabel }}
          </router-link>
        </dd>
        <dt>执行脚本</dt>
        <dd><code>{{ props.selectedTask.file || '—' }}</code></dd>
        <dt>开始时间</dt>
        <dd>{{ formatEpochTime(props.selectedTask.startedAt, true) }}</dd>
        <dt>执行耗时</dt>
        <dd>{{ formatDurationMs(props.selectedTask.durationMs) }}</dd>
        <template v-if="props.selectedTask.errorCode">
          <dt>错误码</dt>
          <dd><code class="is-error">{{ props.selectedTask.errorCode }}</code></dd>
        </template>
        <dt>资源状态</dt>
        <dd>
          <template v-if="props.selectedTask.state === 'RUNNING'">
            占用 1 个并发名额与独立临时工作区
          </template>
          <template v-else-if="props.selectedTask.state === 'QUEUED'">
            正在队列中等待空闲并发名额
          </template>
          <template v-else>
            已释放并发名额 · 临时工作区已清理
          </template>
        </dd>
      </dl>

      <LiquidGlassNotice
        v-if="props.selectedTask.errorCode || props.selectedTask.state === 'FAILED' || props.selectedTask.state === 'TIMEOUT'"
        type="warning"
        :title="props.selectedTask.state === 'TIMEOUT' ? '执行超时已终止并回收工作区' : '任务执行异常结束'"
        :description="props.selectedTask.errorCode
          ? `服务端返回错误码：${props.selectedTask.errorCode}。可检查对应环境超时阈值与依赖组件是否已安装。`
          : '任务未成功完成，计算资源与临时文件已自动清理。'"
      />
      <LiquidGlassNotice
        v-else
        type="info"
        description="任务结束后立即释放计算资源，仅保留执行审计记录和明确交付至原对话的成果文件。"
      />
    </div>

    <template #footer>
      <div class="sandbox-drawer-footer">
        <div v-if="combinedError" role="alert" class="sandbox-drawer-error" data-testid="sandbox-drawer-error">
          <span>{{ combinedError }}</span>
          <LiquidGlassButton
            v-if="props.submitError"
            link
            source="backdrop"
            type="primary"
            size="small"
            @click="emit('reload-overview')"
          >
            <el-icon aria-hidden="true"><Refresh /></el-icon>
            <span>刷新最新状态</span>
          </LiquidGlassButton>
        </div>

        <div class="sandbox-drawer-actions" :class="{ 'is-split': props.panel === 'env' && inspectedEnv && inspectedEnv.id !== 'default' }">
          <template v-if="props.panel === 'check'">
            <LiquidGlassButton @click="forceClose">关闭</LiquidGlassButton>
            <LiquidGlassButton type="primary" :loading="props.checking" @click="emit('run-check')">
              <el-icon v-if="!props.checking" aria-hidden="true"><CircleCheck /></el-icon>
              <span>重新自检</span>
            </LiquidGlassButton>
          </template>

          <template v-else-if="props.panel === 'env'">
            <LiquidGlassButton
              v-if="inspectedEnv && inspectedEnv.id !== 'default'"
              link
              source="backdrop"
              type="danger"
              :disabled="activeOrQueuedCountForEnv(inspectedEnv.id) > 0 || props.submitting"
              :title="activeOrQueuedCountForEnv(inspectedEnv.id) > 0 ? '当前环境有运行中或排队的任务，暂不可删除' : '删除此自定义环境'"
              data-testid="sandbox-inspect-delete-btn"
              @click="emit('delete-env', inspectedEnv)"
            >
              <el-icon aria-hidden="true"><Delete /></el-icon>
              <span>删除环境</span>
            </LiquidGlassButton>
            <div class="sandbox-drawer-actions__end">
              <LiquidGlassButton @click="forceClose">关闭</LiquidGlassButton>
              <LiquidGlassButton
                v-if="inspectedEnv"
                type="primary"
                data-testid="sandbox-inspect-edit-btn"
                @click="emit('edit-env', inspectedEnv.id)"
              >
                <el-icon aria-hidden="true"><Edit /></el-icon>
                <span>编辑配置</span>
              </LiquidGlassButton>
            </div>
          </template>

          <template v-else-if="props.panel === 'envEdit'">
            <LiquidGlassButton :disabled="props.submitting" @click="requestClose">取消</LiquidGlassButton>
            <LiquidGlassButton
              v-if="isCreateMode"
              type="primary"
              :loading="props.submitting"
              :disabled="props.submitting"
              data-testid="sandbox-publish-btn"
              @click="handlePrimarySubmitClick"
            >
              {{ props.submitting ? '创建中…' : '创建并发布' }}
            </LiquidGlassButton>
            <LiquidGlassButton
              v-else
              type="primary"
              :disabled="props.submitting"
              data-testid="sandbox-preview-btn"
              @click="handlePrimarySubmitClick"
            >
              核对变更并发布
            </LiquidGlassButton>
          </template>

          <template v-else-if="props.panel === 'task'">
            <LiquidGlassButton @click="forceClose">关闭</LiquidGlassButton>
            <LiquidGlassButton
              v-if="taskLinkedEnv"
              type="primary"
              @click="emit('inspect-env', taskLinkedEnv)"
            >
              查看环境
            </LiquidGlassButton>
          </template>

          <template v-else>
            <LiquidGlassButton @click="forceClose">关闭</LiquidGlassButton>
          </template>
        </div>
      </div>
    </template>
  </AppDrawer>

  <!-- 弹窗 1：关联专属 Skill 选择器 -->
  <AppDialog
    v-model="skillPickerVisible"
    title="选择关联专属 Skill"
    description="将需要特定运行镜像、软件库或更高超时配额的 Skill 分流到当前环境执行；每个 Skill 最多关联一个专属环境。"
    width="760px"
    append-to-body
    destroy-on-close
  >
    <div class="sandbox-modal-body" data-testid="sandbox-skill-picker-dialog">
      <div class="sandbox-modal-toolbar">
        <LiquidGlassInput
          v-model="skillPickerQuery"
          clearable
          class="sandbox-modal-toolbar__search"
          placeholder="搜索 Skill 名称、发布者/标识或用途"
          aria-label="搜索 Skill"
          data-testid="sandbox-skill-picker-search"
        >
          <template #prefix>
            <el-icon aria-hidden="true"><Search /></el-icon>
          </template>
        </LiquidGlassInput>

        <div v-if="hasExplicitScriptMetadata" class="sandbox-filter-pills" role="group" aria-label="Skill 脚本过滤">
          <button
            type="button"
            :class="{ 'is-selected': skillFilterMode === 'script' }"
            data-testid="sandbox-skill-filter-script"
            @click="skillFilterMode = 'script'"
          >
            含可执行脚本
          </button>
          <button
            type="button"
            :class="{ 'is-selected': skillFilterMode === 'all' }"
            data-testid="sandbox-skill-filter-all"
            @click="skillFilterMode = 'all'"
          >
            全部 Skill
          </button>
        </div>
      </div>

      <div v-if="filteredSkillChoices.length === 0" class="sandbox-inline-empty">
        {{ resolvedSkillChoices.length === 0 ? '平台暂无可关联的已注册 Skill' : '没有匹配当前筛选条件的 Skill' }}
      </div>
      <div v-else class="sandbox-modal-list">
        <label
          v-for="sk in filteredSkillChoices"
          :key="sk.value"
          class="sandbox-list-row is-selectable"
          :class="{ 'is-disabled': isSkillOptionDisabled(sk) }"
          :data-testid="`sandbox-skill-option-${sk.value}`"
        >
          <div class="sandbox-list-row__check">
            <input
              type="checkbox"
              :value="sk.value"
              :checked="skillPicks.includes(sk.value)"
              :disabled="isSkillOptionDisabled(sk)"
              :data-testid="`sandbox-skill-check-${sk.value}`"
              @change="toggleSkillPick(sk.value)"
            >
            <div class="sandbox-list-row__main">
              <b>
                <span>{{ sk.displayName || sk.value }}</span>
                <code>{{ sk.value }}</code>
                <span v-if="sk.publisher === 'reachai'" class="sandbox-pill is-neutral">官方内置</span>
              </b>
              <small v-if="sk.description">{{ sk.description }}</small>
              <small v-if="formatSkillDependencyHint(sk)" class="sandbox-skill-dep-line">
                运行要求：{{ formatSkillDependencyHint(sk) }}
              </small>
            </div>
          </div>

          <div class="sandbox-list-row__end">
            <span v-if="sk.boundEnvName" class="sandbox-pill is-warning">
              已关联：{{ sk.boundEnvName }}
            </span>
            <span v-else-if="sk.hasScripts === false" class="sandbox-pill is-neutral">
              纯说明 · 无需沙箱
            </span>
            <span v-else-if="skillPicks.includes(sk.value)" class="sandbox-pill is-purple">
              已选择
            </span>
            <span v-else-if="sk.hasScripts === true" class="sandbox-pill is-success">
              含脚本
            </span>
          </div>
        </label>
      </div>
    </div>

    <template #footer>
      <div class="sandbox-modal-footer">
        <label class="sandbox-check-label">
          <input v-model="syncSkillDepsOnConfirm" type="checkbox">
          <span>同时将所选 Skill 声明的语言与依赖带入环境要求</span>
        </label>
        <div class="sandbox-discard-actions">
          <LiquidGlassButton @click="skillPickerVisible = false">取消</LiquidGlassButton>
          <LiquidGlassButton
            type="primary"
            data-testid="sandbox-confirm-skills"
            @click="confirmSkillPicks"
          >
            确认关联 ({{ skillPicks.length }})
          </LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDialog>

  <!-- 弹窗 2：最低依赖组件选择器 -->
  <AppDialog
    v-model="componentModalVisible"
    title="选择最低依赖组件"
    :description="`为「${draftEnv.name || '新环境'}」（${baseConceptLabel}: ${draftEnv.worker}）声明必须安装的软件库。此操作用于准入校验，不会在线安装软件。`"
    width="720px"
    append-to-body
    destroy-on-close
  >
    <div class="sandbox-modal-body" data-testid="sandbox-drawer-add">
      <div class="sandbox-modal-toolbar">
        <LiquidGlassInput
          v-model="componentQuery"
          clearable
          class="sandbox-modal-toolbar__search"
          placeholder="搜索组件名称、小写 ID 或用途"
          aria-label="搜索组件"
          data-testid="sandbox-comp-search"
        >
          <template #prefix>
            <el-icon aria-hidden="true"><Search /></el-icon>
          </template>
        </LiquidGlassInput>

        <div class="sandbox-filter-pills" role="group" aria-label="可选组件分类">
          <button
            v-for="g in SANDBOX_COMPONENT_GROUPS"
            :key="g.key"
            type="button"
            :class="{ 'is-selected': componentModalFilterKind === g.key }"
            @click="componentModalFilterKind = g.key"
          >
            {{ g.label }}
          </button>
          <button
            v-if="candidateStats.pending > 0"
            type="button"
            :class="{ 'is-selected': onlyReadyComponents }"
            data-testid="sandbox-filter-ready-only"
            @click="onlyReadyComponents = !onlyReadyComponents"
          >
            仅看已安装 ({{ candidateStats.ready }})
          </button>
        </div>
      </div>

      <div
        v-if="addModalReadiness.state === 'missing_deps'"
        class="sandbox-manifest-box"
        data-testid="sandbox-add-manifest-notice"
      >
        <div class="sandbox-manifest-box__head">
          <el-icon aria-hidden="true"><WarningFilled /></el-icon>
          <strong>当前镜像/节点缺少组件：{{ addModalReadiness.pendingBuildIds.join('、') }}</strong>
        </div>
        <p>
          已合并当前{{ baseConceptLabel }}已装组件、各环境要求与本次勾选（共 {{ manifestForDraft.components.length }} 项），可下载构建清单交由运维准备镜像。
        </p>
        <code class="sandbox-manifest-box__preview">
          {{ JSON.stringify(manifestForDraft) }}
        </code>
        <div class="sandbox-manifest-box__actions">
          <LiquidGlassButton
            size="small"
            type="primary"
            data-testid="sandbox-download-manifest-add"
            @click="downloadManifest(manifestForDraft, draftEnv.name || draftEnv.id || 'new-env')"
          >
            <el-icon aria-hidden="true"><Download /></el-icon>
            <span>下载依赖清单 JSON</span>
          </LiquidGlassButton>
        </div>
      </div>

      <div v-if="!selectedDraftWorker?.components?.length" class="sandbox-inline-empty">
        {{ baseConceptLabel }}「{{ draftEnv.worker }}」尚未返回组件目录，请确认服务在线并先执行自检或镜像检测。
      </div>
      <div v-else-if="candidateComponents.length === 0" class="sandbox-inline-empty">
        目录中没有匹配的组件
      </div>
      <div v-else class="sandbox-modal-list">
        <label
          v-for="comp in candidateComponents"
          :key="comp.id"
          class="sandbox-list-row is-selectable"
          :class="{ 'is-disabled': isComponentInDraft(comp.id) }"
        >
          <div class="sandbox-list-row__check">
            <input
              type="checkbox"
              :value="normalizeComponentId(comp.id)"
              :checked="picks.includes(normalizeComponentId(comp.id)) || isComponentInDraft(comp.id)"
              :disabled="isComponentInDraft(comp.id)"
              :data-testid="`sandbox-pick-${normalizeComponentId(comp.id)}`"
              @change="toggleComponentPick(comp.id)"
            >
            <div class="sandbox-list-row__main">
              <b>
                {{ comp.name }}
                <code>{{ normalizeComponentId(comp.id) }}</code>
              </b>
              <small>{{ SANDBOX_KIND_LABELS[comp.kind] }} · {{ comp.description }}</small>
            </div>
          </div>
          <div class="sandbox-list-row__end">
            <code v-if="comp.version">{{ comp.version }}</code>
            <span v-if="selectedDraftWorker?.status !== 'UP'" class="sandbox-pill is-neutral">待检测</span>
            <span v-else-if="isComponentInDraft(comp.id)" class="sandbox-pill is-neutral">
              {{ comp.available ? '已添加' : '已添加 · 缺失' }}
            </span>
            <span v-else-if="comp.available" class="sandbox-pill is-success">已安装</span>
            <span v-else class="sandbox-pill is-warning" :data-testid="`sandbox-pending-tag-${normalizeComponentId(comp.id)}`">
              缺失
            </span>
          </div>
        </label>
      </div>
    </div>

    <template #footer>
      <div class="sandbox-discard-actions">
        <LiquidGlassButton @click="componentModalVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :disabled="picks.length === 0"
          data-testid="sandbox-confirm-picks"
          @click="confirmAddPicks"
        >
          确认添加 ({{ picks.length }})
        </LiquidGlassButton>
      </div>
    </template>
  </AppDialog>

  <!-- 弹窗 3：编辑已有环境时的变更确认弹窗 -->
  <AppDialog
    v-model="reviewDialogVisible"
    title="确认环境变更并发布"
    :description="`即将把「${draftEnv.name}」升级为 v${(originalEditingEnv?.version ?? draftEnv.version) + 1}。新提交的任务立即按新版本执行，运行中的任务不受影响。`"
    width="560px"
    append-to-body
    destroy-on-close
  >
    <div class="sandbox-modal-body" data-testid="sandbox-drawer-review">
      <section class="sandbox-drawer-section">
        <h3>本次配置变更</h3>
        <div v-for="(line, idx) in envDiffs" :key="idx" class="sandbox-list-row">
          <span>{{ line }}</span>
        </div>
      </section>

      <div
        v-if="!draftReadiness.canEnable"
        class="sandbox-manifest-box is-blocking"
        role="alert"
        data-testid="sandbox-publish-blocked"
      >
        <div class="sandbox-manifest-box__head">
          <el-icon aria-hidden="true"><WarningFilled /></el-icon>
          <strong>
            {{ draftReadiness.state === 'missing_deps' ? '缺少最低依赖组件，已阻止发布' : `${baseConceptLabel}未就绪，已阻止发布` }}
          </strong>
        </div>
        <p>{{ draftReadiness.reason }}</p>
        <code v-if="draftReadiness.state === 'missing_deps'" class="sandbox-manifest-box__preview">
          {{ JSON.stringify(manifestForDraft) }}
        </code>
        <div class="sandbox-manifest-box__actions">
          <LiquidGlassButton
            v-if="draftReadiness.state === 'missing_deps'"
            size="small"
            data-testid="sandbox-review-strip-pending-btn"
            @click="stripPendingDraftDependencies"
          >
            <span>移除缺失项</span>
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="draftReadiness.state === 'missing_deps'"
            size="small"
            type="primary"
            data-testid="sandbox-download-manifest-review"
            @click="downloadManifest(manifestForDraft, draftEnv.name || draftEnv.id || 'new-env')"
          >
            <el-icon aria-hidden="true"><Download /></el-icon>
            <span>下载依赖清单 JSON</span>
          </LiquidGlassButton>
          <LiquidGlassButton
            size="small"
            :loading="props.checking || probing"
            data-testid="sandbox-review-run-check"
            @click="isOpenSandboxMode ? testImage() : emit('run-check')"
          >
            <el-icon aria-hidden="true"><CircleCheck /></el-icon>
            <span>重新检测</span>
          </LiquidGlassButton>
        </div>
      </div>

      <LiquidGlassNotice
        v-else
        type="success"
        :description="`目标${baseConceptLabel}在线且最低依赖要求均已满足，可安全发布。`"
      />
    </div>

    <template #footer>
      <div class="sandbox-discard-actions">
        <LiquidGlassButton :disabled="props.submitting" @click="reviewDialogVisible = false">
          返回修改
        </LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :loading="props.submitting"
          :disabled="props.submitting || !draftReadiness.canEnable"
          data-testid="sandbox-confirm-publish-btn"
          @click="handlePublishEnv"
        >
          {{ props.submitting ? '发布中…' : '确认发布' }}
        </LiquidGlassButton>
      </div>
    </template>
  </AppDialog>

  <AppDialog
    v-model="discardConfirmVisible"
    title="放弃未保存的修改？"
    description="当前抽屉内有尚未发布的环境配置，关闭后这些修改将被丢弃。"
    width="420px"
  >
    <template #footer>
      <div class="sandbox-discard-actions">
        <LiquidGlassButton @click="discardConfirmVisible = false">继续编辑</LiquidGlassButton>
        <LiquidGlassButton type="primary" data-testid="sandbox-confirm-discard" @click="forceClose">
          放弃修改
        </LiquidGlassButton>
      </div>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.sandbox-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
  color: var(--text-primary);
}

.sandbox-drawer-section {
  display: flex;
  flex-direction: column;
  gap: 8px;

  h3 {
    margin: 0;
    color: var(--text-primary);
    font-size: 14px;
    font-weight: 650;
  }
}

.sandbox-form-group {
  display: flex;
  flex-direction: column;
  gap: 13px;
  padding: 14px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--border-subtle);
  background: color-mix(in srgb, var(--surface-glass-inset) 75%, transparent);
}

.sandbox-form-group__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-divider);

  h4 {
    margin: 0;
    color: var(--text-primary);
    font-size: 13.5px;
    font-weight: 650;
  }
}

.sandbox-section-split {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.sandbox-block-hint {
  display: block;
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.45;
}

.sandbox-env-hero {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border-divider);

  h3 {
    margin: 0;
    color: var(--text-primary);
    font-size: 17px;
    font-weight: 650;
  }

  small {
    display: block;
    margin-top: 5px;
    color: var(--text-muted);
    font-size: 12.5px;
  }
}

.sandbox-env-hero__main {
  min-width: 0;
  flex: 1;
}

.sandbox-env-hero__title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.sandbox-ver-pill {
  padding: 1px 8px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
  font-family: var(--font-family-mono);
  font-size: 11.5px;
  font-weight: 600;
}

.sandbox-image-bar {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
  max-width: 100%;
}

.sandbox-image-bar__label {
  color: var(--text-muted);
  font-size: 12px;
}

.sandbox-image-bar__repo {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sandbox-digest-pill {
  color: var(--brand-on-surface);
  border-color: color-mix(in srgb, var(--brand-primary) 28%, var(--border-subtle));
  background: color-mix(in srgb, var(--brand-primary) 10%, var(--surface-solid-control));
}

.sandbox-copy-btn {
  display: inline-grid;
  place-items: center;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
  cursor: pointer;

  &:hover {
    color: var(--text-primary);
    border-color: var(--border-focus);
  }
}

.sandbox-info-grid {
  display: grid;
  gap: 10px;
}

.sandbox-skill-box {
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  small {
    display: block;
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 600;
    margin-bottom: 5px;
  }

  p {
    margin: 0;
    color: var(--text-secondary);
    font-size: 12.5px;
    line-height: 1.5;
  }
}

.sandbox-image-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
}

.sandbox-image-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.sandbox-segmented {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 3px;
  padding: 3px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
}

.sandbox-segmented__btn {
  height: 27px;
  padding: 0 11px;
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color var(--motion-duration-fast) ease,
    color var(--motion-duration-fast) ease;

  &.is-active {
    background: var(--surface-solid-control);
    color: var(--text-primary);
    box-shadow: var(--inner-highlight);
    font-weight: 650;
  }

  &:disabled {
    opacity: 0.55;
    cursor: not-allowed;
  }
}

.sandbox-probe-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-divider);
  background: var(--surface-glass-inset);
}

.sandbox-probe-bar__target {
  display: grid;
  gap: 5px;
  min-width: 0;
  flex: 1 1 240px;

  .sandbox-image-bar {
    margin-top: 0;
  }
}

.sandbox-probe-bar__placeholder {
  color: var(--text-muted);
  font-size: 12.5px;
}

.sandbox-probe-bar__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;

  small {
    color: var(--text-muted);
    font-size: 11.5px;
    line-height: 1.45;
  }
}

.sandbox-inventory {
  color: var(--text-secondary);
  font-size: 12.5px;

  summary {
    cursor: pointer;
    padding-block: 2px;
    font-weight: 550;
  }

  .sandbox-chips {
    margin-top: 8px;
  }
}

.sandbox-quota-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.sandbox-lang-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.sr-only-check {
  position: absolute;
  width: 1px;
  height: 1px;
  opacity: 0;
  pointer-events: none;
}

.sandbox-lang-pill {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 13px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 550;
  cursor: pointer;
  transition:
    border-color var(--motion-duration-fast) ease,
    background-color var(--motion-duration-fast) ease,
    color var(--motion-duration-fast) ease;

  &.is-checked {
    border-color: color-mix(in srgb, var(--brand-primary) 48%, var(--border-subtle));
    background: color-mix(in srgb, var(--brand-primary) 13%, var(--surface-solid-control));
    color: var(--text-primary);
    font-weight: 650;
  }
}

.sandbox-bound-skills {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.sandbox-bound-skill {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
}

.sandbox-bound-skill__main {
  display: grid;
  gap: 3px;
  min-width: 0;

  small {
    color: var(--text-muted);
    font-size: 11.5px;
  }
}

.sandbox-bound-skill__title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;

  strong {
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 600;
  }
}

.sandbox-sync-deps-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 8px 11px;
  border-radius: var(--radius-md);
  border: 1px solid color-mix(in srgb, var(--brand-primary) 28%, var(--border-subtle));
  background: color-mix(in srgb, var(--brand-primary) 8%, var(--surface-glass-inset));
  font-size: 12px;
  color: var(--text-secondary);
}

.sandbox-modal-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  color: var(--text-primary);
}

.sandbox-modal-toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.sandbox-modal-toolbar__search {
  flex: 1 1 240px;
  min-width: 0;
}

.sandbox-modal-list {
  display: flex;
  flex-direction: column;
  max-height: 410px;
  overflow-y: auto;
  padding-right: 4px;
}

.sandbox-modal-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  width: 100%;
}

.sandbox-skill-dep-line {
  color: var(--brand-on-surface) !important;
}

.sandbox-filter-pills {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
  padding: 3px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);

  button {
    height: 28px;
    padding: 0 12px;
    border: 0;
    border-radius: var(--radius-pill);
    background: transparent;
    color: var(--text-secondary);
    font-size: 12.5px;
    cursor: pointer;

    &.is-selected {
      background: var(--surface-solid-control);
      color: var(--text-primary);
      box-shadow: var(--inner-highlight);
      font-weight: 650;
    }

    &:focus-visible {
      outline: 2px solid var(--border-focus);
      outline-offset: 1px;
    }
  }
}

.sandbox-list-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 4px;
  border-bottom: 1px solid var(--border-divider);
  font-size: 13.5px;

  &.is-selectable {
    cursor: pointer;
    padding-inline: 8px;
    border-radius: var(--radius-sm);

    &:hover:not(.is-disabled) {
      background: var(--surface-hover);
    }
  }

  &.is-disabled {
    opacity: 0.62;
    cursor: not-allowed;
  }
}

.sandbox-list-row__check {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;

  input[type='checkbox'] {
    width: 16px;
    height: 16px;
    margin-top: 2px;
    accent-color: var(--brand-primary);
    flex-shrink: 0;
  }
}

.sandbox-list-row__main {
  min-width: 0;

  b {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
    color: var(--text-primary);
    font-weight: 600;
  }

  small {
    display: block;
    margin-top: 2px;
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1.45;
  }
}

.sandbox-list-row__end {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

code {
  padding: 2px 7px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 12px;

  &.is-error {
    color: var(--status-danger);
    border-color: var(--status-danger-soft);
    background: var(--status-danger-soft);
  }
}

.sandbox-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  background: var(--status-neutral-soft);
  color: var(--status-neutral);

  &.is-success {
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &.is-warning {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  &.is-danger {
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }

  &.is-purple {
    background: color-mix(in srgb, var(--brand-primary) 14%, transparent);
    color: var(--brand-on-surface);
  }
}

.sandbox-field {
  display: grid;
  gap: 6px;

  label,
  .sandbox-field__label {
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 600;
  }

  small {
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1.45;
  }
}

.sandbox-check-label {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  color: var(--text-secondary);
  cursor: pointer;

  input[type='checkbox'] {
    width: 15px;
    height: 15px;
    accent-color: var(--brand-primary);
  }
}

.sandbox-chips {
  display: flex;
  align-items: center;
  gap: 6px;

  &.is-wrap {
    flex-wrap: wrap;
  }
}

.sandbox-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12.5px;

  em {
    font-style: normal;
    color: var(--status-warning);
    font-size: 11px;
    font-weight: 650;
  }

  &.is-pending {
    border-color: var(--status-warning);
    background: var(--status-warning-soft);
    color: var(--text-primary);
  }
}

.sandbox-chip__remove {
  display: inline-grid;
  place-items: center;
  width: 18px;
  height: 18px;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
  cursor: pointer;

  &:hover {
    color: var(--status-danger);
    background: var(--surface-hover);
  }
}

.sandbox-readonly-note {
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border: 1px dashed var(--border-readable);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12.5px;
  line-height: 1.55;
}

.sandbox-manifest-box {
  display: grid;
  gap: 8px;
  padding: 12px 14px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--status-warning);
  background: var(--status-warning-soft);

  &.is-blocking {
    border-width: 1.5px;
  }

  p {
    margin: 0;
    color: var(--text-secondary);
    font-size: 12.5px;
    line-height: 1.6;
  }
}

.sandbox-manifest-box__head {
  display: flex;
  align-items: center;
  gap: 7px;
  color: var(--status-warning);
  font-size: 13.5px;

  strong {
    color: var(--text-primary);
  }
}

.sandbox-manifest-box__preview {
  display: block;
  max-height: 76px;
  overflow: auto;
  word-break: break-all;
  white-space: pre-wrap;
}

.sandbox-manifest-box__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 2px;
}

.sandbox-dl {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  row-gap: 12px;
  column-gap: 12px;
  margin: 0;
  font-size: 13.5px;

  dt {
    color: var(--text-muted);
  }

  dd {
    margin: 0;
    color: var(--text-primary);
    overflow-wrap: anywhere;
  }
}

.sandbox-inline-empty {
  padding: 24px 12px;
  text-align: center;
  color: var(--text-muted);
  font-size: 13px;
  border: 1px dashed var(--border-subtle);
  border-radius: var(--radius-md);
}

.sandbox-drawer-footer {
  display: grid;
  gap: 10px;
  width: 100%;
}

.sandbox-drawer-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-radius: var(--radius-md);
  background: var(--status-danger-soft);
  color: var(--status-danger);
  font-size: 12.5px;
}

.sandbox-drawer-actions,
.sandbox-drawer-actions__end,
.sandbox-discard-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

.sandbox-drawer-actions.is-split {
  justify-content: space-between;
}

@media (max-width: 560px) {
  .sandbox-quota-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
