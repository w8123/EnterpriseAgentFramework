<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { controlRequest } from '@/api/request'
type ExecutorProvider = 'CODEX' | 'OPENCODE' | 'DEEPSEEK_HARNESS' | 'ANTIGRAVITY'
type SandboxProfile = 'ANALYZE_READONLY' | 'WORKSPACE_PATCH'
type JsonRec = Record<string, unknown>
interface ManagedExecutor {
  enabled: boolean
  executorProvider: ExecutorProvider | ''
  sandboxProfile: SandboxProfile
  allowedTools: string[]
  autoRouteEnabled: boolean
  priority?: number
  modelRef?: string
  acceptanceProfile: string
  maxWallTimeSeconds: number
  approvalTimeoutSeconds: number
  maxDelegationsPerRun: number
}
interface ExecutorOpt {
  provider: string
  version?: string | undefined
  ready: boolean
  environment?: string | undefined
  reason?: string | undefined
}
const DEFAULT_TOOLS = [
  'managed_executor.start',
  'managed_executor.status',
  'managed_executor.read_result',
] as const
const DEFAULT_APPROVAL_SECONDS = 30 * 60
const PROVIDERS: ReadonlyArray<{ value: ExecutorProvider; label: string }> = [
  { value: 'CODEX', label: 'Codex CLI' },
  { value: 'OPENCODE', label: 'OpenCode CLI' },
  { value: 'DEEPSEEK_HARNESS', label: 'DeepSeek Harness CLI' },
  { value: 'ANTIGRAVITY', label: 'Antigravity CLI' },
]
const PROFILES: ReadonlyArray<{ value: SandboxProfile; label: string }> = [
  { value: 'ANALYZE_READONLY', label: '只读分析' },
  { value: 'WORKSPACE_PATCH', label: '工作区改动' },
]
const props = defineProps<{ modelValue: string; disabled?: boolean }>()
const emit = defineEmits<{ (e: 'update:modelValue', value: string): void }>()
const pid = `ec-${Math.random().toString(36).slice(2, 8)}`
const optMap = ref<Record<string, ExecutorOpt>>({})
const platformAuto = ref(false)
const modes = [
  { value: 'off', label: '禁用委派', hint: '由 AgentScope 调用已授权的业务工具、流程和沙箱。' },
  { value: 'manual', label: '手动委派', hint: '仅在本轮明确请求时，才允许使用外部执行器。' },
  { value: 'auto', label: '智能委派', hint: '由 AgentScope 结合任务需求、可用工具和成本判断。' },
] as const
const loading = ref(false),
  loaded = ref(false),
  loadError = ref(false)
let reqSeq = 0
const isRec = (v: unknown): v is JsonRec => typeof v === 'object' && v !== null && !Array.isArray(v)
const isProv = (v: unknown): v is ExecutorProvider => PROVIDERS.some((p) => p.value === v)
const isProf = (v: unknown): v is SandboxProfile => PROFILES.some((p) => p.value === v)
const canUseProfile = (provider: string, profile: SandboxProfile) =>
  profile !== 'WORKSPACE_PATCH' || !['ANTIGRAVITY', 'DEEPSEEK_HARNESS'].includes(provider)
const str = (v: unknown) => (typeof v === 'string' ? v : undefined)
const readTools = (m: JsonRec | null) =>
  Array.isArray(m?.allowedTools)
    ? m.allowedTools.filter((t): t is string => typeof t === 'string')
    : [...DEFAULT_TOOLS]
const clamp = (v: unknown, def: number, min: number, max: number) => {
  const n = typeof v === 'number' ? v : typeof v === 'string' && v.trim() ? Number(v) : NaN
  return Number.isFinite(n) ? Math.min(max, Math.max(min, Math.trunc(n))) : def
}
const parsed = computed(() => {
  const raw = (props.modelValue || '').trim()
  if (!raw) return { cfg: {} as JsonRec, me: null as JsonRec | null, bad: false }
  try {
    const o: unknown = JSON.parse(raw)
    if (!isRec(o) || (o.managedExecutor != null && !isRec(o.managedExecutor)))
      return { cfg: {} as JsonRec, me: null as JsonRec | null, bad: true }
    return { cfg: o, me: isRec(o.managedExecutor) ? o.managedExecutor : null, bad: false }
  } catch {
    return { cfg: {} as JsonRec, me: null as JsonRec | null, bad: true }
  }
})
const isDisabled = computed(() => Boolean(props.disabled) || parsed.value.bad)
const savedOff = computed(() => parsed.value.me?.enabled === false)
const mode = computed(() => !parsed.value.me || savedOff.value ? 'off'
  : parsed.value.me.autoRouteEnabled === true ? 'auto' : 'manual')
const awaitingProvider = computed(() => mode.value !== 'off' && parsed.value.me?.executorProvider === '')
const selectedProvider = computed(() => {
  if (mode.value === 'off' || awaitingProvider.value) return ''
  return str(parsed.value.me?.executorProvider)?.trim() || '__UNKNOWN__'
})
const knownProv = computed(() => isProv(selectedProvider.value))
const hasUnknownSavedProvider = computed(() => mode.value !== 'off' && !awaitingProvider.value && !knownProv.value)
const detail = computed(() => {
  const m = parsed.value.me
  if (!m || m.enabled === false || awaitingProvider.value) return null
  const sp = str(m.sandboxProfile)?.trim() || 'ANALYZE_READONLY'
  return {
    sandboxProfile: sp,
    unknownProfile: isProf(sp) ? '' : sp,
    allowedTools: readTools(m),
    modelRef: str(m.modelRef) ?? '',
    acceptanceProfile: str(m.acceptanceProfile)?.trim() || 'PROJECT_DEFAULT',
    maxWallTimeSeconds: clamp(m.maxWallTimeSeconds, 600, 60, 14400),
    approvalTimeoutSeconds: clamp(m.approvalTimeoutSeconds, DEFAULT_APPROVAL_SECONDS, 30, 1800),
    maxDelegationsPerRun: 1,
  }
})
const isReady = (p: ExecutorProvider) => loaded.value && !loadError.value && Boolean(optMap.value[p]?.ready)
const hasAnyReadyProvider = computed(() => PROVIDERS.some((p) => isReady(p.value)))
const optText = (p: { value: ExecutorProvider; label: string }) => {
  const info = optMap.value[p.value]
  if (loading.value && !loaded.value) return `${p.label}（检测中）`
  if (loadError.value) return `${p.label}（状态不可用）`
  if (!info) return `${p.label}（未就绪）`
  return info.ready
    ? `${p.label}（可用${info.version ? ` ${info.version}` : ''}）`
    : `${p.label}（不可用${info.reason ? ` ${info.reason}` : ''}）`
}
const statusNote = computed<{ text: string; warn: boolean } | null>(() => {
  if (parsed.value.bad) return { text: 'Agent 配置 JSON 无效，请先修正后再编辑托管执行器。', warn: true }
  if (loadError.value) return { text: '执行器状态获取失败，已保留当前配置，可刷新重试。', warn: true }
  if (savedOff.value) return { text: '检测到已停用的托管执行器配置，修改前将保留原值。', warn: false }
  if (hasUnknownSavedProvider.value)
    return { text: '当前执行器未识别，已保留原配置。请先改选已就绪的执行器，或禁用委派。', warn: true }
  if (!knownProv.value || !loaded.value) return null
  const info = optMap.value[selectedProvider.value]
  if (!info) return { text: '当前执行器未在可用列表中，已保留当前配置。', warn: true }
  const meta = [info.ready ? info.version : info.reason || info.version, info.environment]
    .filter((x): x is string => Boolean(x && x.trim()))
    .join(' / ')
  return info.ready
    ? { text: `当前执行器已就绪${meta ? `（${meta}）` : ''}。`, warn: false }
    : { text: `当前执行器不可用${meta ? `（${meta}）` : ''}，已保留当前配置。`, warn: true }
})
const emitCfg = (me: ManagedExecutor | null) => {
  if (isDisabled.value) return
  const next: JsonRec = { ...parsed.value.cfg }
  if (me) next.managedExecutor = me
  else delete next.managedExecutor
  emit('update:modelValue', JSON.stringify(next, null, 2))
}
const updateMe = (patch: Partial<ManagedExecutor>) => {
  const cur = parsed.value.me
  const provider =
    patch.executorProvider ?? (cur && isProv(cur.executorProvider) ? cur.executorProvider : null)
  if (provider == null) return
  const model = (patch.modelRef !== undefined ? patch.modelRef : (str(cur?.modelRef) ?? '')).trim()
  const cfg: ManagedExecutor = {
    enabled: true,
    executorProvider: provider,
    sandboxProfile:
      patch.sandboxProfile ?? (cur && isProf(cur.sandboxProfile) ? cur.sandboxProfile : 'ANALYZE_READONLY'),
    allowedTools: patch.allowedTools ?? readTools(cur),
    autoRouteEnabled: patch.autoRouteEnabled ?? (cur?.autoRouteEnabled === true),
    acceptanceProfile:
      (patch.acceptanceProfile ?? str(cur?.acceptanceProfile) ?? '').trim() || 'PROJECT_DEFAULT',
    maxWallTimeSeconds: clamp(patch.maxWallTimeSeconds ?? cur?.maxWallTimeSeconds, 600, 60, 14400),
    approvalTimeoutSeconds: clamp(patch.approvalTimeoutSeconds ?? cur?.approvalTimeoutSeconds, DEFAULT_APPROVAL_SECONDS, 30, 1800),
    maxDelegationsPerRun: 1,
    ...(typeof cur?.priority === 'number' ? { priority: cur.priority } : {}),
  }
  if (model) cfg.modelRef = model
  emitCfg(cfg)
}
const changeMode = (next: typeof modes[number]['value']) => {
  if (next === mode.value || isDisabled.value || (next !== 'off' && hasUnknownSavedProvider.value)) return
  if (next === 'off') return emitCfg(null)
  const cur = parsed.value.me
  if (cur && !savedOff.value) {
    // Preserve custom allowlists, limits and unrecognised provider/profile values verbatim.
    emit('update:modelValue', JSON.stringify({
      ...parsed.value.cfg, managedExecutor: { ...cur, autoRouteEnabled: next === 'auto' },
    }, null, 2))
  } else {
    updateMe({ executorProvider: '', sandboxProfile: 'ANALYZE_READONLY', autoRouteEnabled: next === 'auto' })
  }
}
const onProv = (e: Event) => {
  const el = e.target as HTMLSelectElement
  if (isProv(el.value) && isReady(el.value))
    updateMe({ executorProvider: el.value, sandboxProfile: 'ANALYZE_READONLY' })
  else el.value = selectedProvider.value
}
const onProf = (e: Event) => {
  const v = (e.target as HTMLSelectElement).value
  if (isProf(v) && canUseProfile(selectedProvider.value, v)) updateMe({ sandboxProfile: v })
}
const onModel = (e: Event) => updateMe({ modelRef: (e.target as HTMLInputElement).value })
const onAccept = (e: Event) => {
  const el = e.target as HTMLInputElement
  el.value = el.value.trim() || 'PROJECT_DEFAULT'
  updateMe({ acceptanceProfile: el.value })
}
const onNum = (
  k: 'maxWallTimeSeconds' | 'approvalTimeoutSeconds',
  d: number,
  min: number,
  max: number,
  e: Event,
) => {
  const el = e.target as HTMLInputElement
  const v = clamp(el.value, d, min, max)
  el.value = String(v)
  updateMe(k === 'maxWallTimeSeconds' ? { maxWallTimeSeconds: v } : { approvalTimeoutSeconds: v })
}
const loadOptions = async () => {
  const seq = ++reqSeq
  loading.value = true
  loadError.value = false
  try {
    const { data: body } = await controlRequest.get<{ providers: ExecutorOpt[]; autoRouteEnabled: boolean }>(
      '/api/sandbox/executor-options',
    )
    if (seq !== reqSeq) return
    if (!body || !Array.isArray(body.providers)) throw new Error('invalid')
    const next: Record<string, ExecutorOpt> = {}
    for (const i of body.providers)
      if (isRec(i) && typeof i.provider === 'string' && typeof i.ready === 'boolean')
        next[i.provider.trim().toUpperCase()] = {
          provider: i.provider,
          ready: i.ready,
          version: str(i.version),
          environment: str(i.environment),
          reason: str(i.reason),
        }
    optMap.value = next
    platformAuto.value = body.autoRouteEnabled === true
    loaded.value = true
  } catch {
    if (seq === reqSeq) loadError.value = true
  } finally {
    if (seq === reqSeq) loading.value = false
  }
}
onMounted(() => {
  void loadOptions()
})
</script>
<template>
  <section class="ec-box" aria-label="外部任务委派">
    <div class="ec-heading">
      <strong>外部任务委派</strong>
      <span class="ec-hint">主框架 · AgentScope Java（内置）</span>
    </div>
    <div class="ec-modes" role="radiogroup" aria-label="委派策略">
      <label v-for="item in modes" :key="item.value" class="ec-mode" :class="{ 'is-active': mode === item.value }">
        <input type="radio" :name="pid" :value="item.value" :checked="mode === item.value"
          :disabled="isDisabled || (item.value !== 'off' && hasUnknownSavedProvider)" @change="changeMode(item.value)" />
        <span>{{ item.label }}</span>
        <span class="ec-hint">{{ item.hint }}</span>
      </label>
    </div>
    <p v-if="mode === 'auto' && loaded && !loadError && !platformAuto" class="ec-note ec-warn" role="status">
      平台尚未开启自动路由。可保存智能委派，开启前按手动委派执行。
    </p>
    <div v-if="mode !== 'off'" class="ec-field">
      <label class="ec-label" :for="pid">托管执行器</label>
      <div class="ec-row">
        <select :id="pid" class="ec-ctrl" :value="selectedProvider" :disabled="isDisabled" @change="onProv">
          <option value="" disabled>请选择已就绪的执行器</option>
          <option v-if="selectedProvider && !knownProv" :value="selectedProvider" disabled>
            {{
              selectedProvider === '__UNKNOWN__'
                ? '未知执行器（已保存）'
                : `${selectedProvider}（已保存未知项）`
            }}
          </option>
          <option v-for="p in PROVIDERS" :key="p.value" :value="p.value" :disabled="!isReady(p.value)">
            {{ optText(p) }}
          </option>
        </select>
        <button type="button" class="ec-btn" :disabled="loading || isDisabled" @click="loadOptions">
          {{ loading ? '刷新中' : '刷新状态' }}
        </button>
      </div>
      <p v-if="awaitingProvider && loaded && !loadError && !hasAnyReadyProvider" class="ec-note ec-warn">
        暂无就绪的执行器，请联系管理员检查沙箱管理中的执行器状态。
      </p>
      <p v-else-if="awaitingProvider" class="ec-note ec-warn">请选择执行器后再保存。各执行器使用各自的模型授权和运行环境。</p>
      <p v-if="mode === 'manual' || !platformAuto" class="ec-hint">
        发布后，在调试页选择线上版本并勾选「请求委派（仅本轮）」，或在本轮 API 请求中传入 managedExecutorRequested: true。
      </p>
    </div>
    <p v-if="statusNote && (mode !== 'off' || parsed.bad || savedOff)" :class="['ec-note', { 'ec-warn': statusNote.warn }]">{{ statusNote.text }}</p>
    <div v-if="detail" class="ec-grid">
      <label class="ec-field"
        ><span class="ec-label">沙箱权限</span
        ><select
          class="ec-ctrl"
          :value="detail.sandboxProfile"
          :disabled="isDisabled || !knownProv"
          @change="onProf"
        >
          <option v-if="detail.unknownProfile" :value="detail.unknownProfile" disabled>
            {{ detail.unknownProfile }}（已保存未知项）
          </option>
          <option
            v-for="p in PROFILES"
            :disabled="!canUseProfile(selectedProvider, p.value)"
            :key="p.value"
            :value="p.value"
          >
            {{ p.label }}
          </option></select
        ><span class="ec-hint">仅限隔离工作区</span></label
      >
      <label class="ec-field"
        ><span class="ec-label">模型标识（可选）</span
        ><input
          class="ec-ctrl"
          type="text"
          :value="detail.modelRef"
          :disabled="isDisabled || !knownProv"
          placeholder="留空沿用所选 CLI 默认模型"
          @input="onModel"
        /><span class="ec-hint">需与所选 CLI 独立模型授权对应</span></label
      >
      <label class="ec-field"
        ><span class="ec-label">验收档位</span
        ><input
          class="ec-ctrl"
          type="text"
          :value="detail.acceptanceProfile"
          :disabled="isDisabled || !knownProv"
          placeholder="PROJECT_DEFAULT"
          @change="onAccept"
        /><span class="ec-hint">必填项，留空将回退为 PROJECT_DEFAULT</span></label
      >
      <label class="ec-field"
        ><span class="ec-label">执行时限（秒）</span
        ><input
          class="ec-ctrl"
          type="number"
          min="60"
          max="14400"
          step="1"
          :value="detail.maxWallTimeSeconds"
          :disabled="isDisabled || !knownProv"
          @change="onNum('maxWallTimeSeconds', 600, 60, 14400, $event)"
        /><span class="ec-hint">范围 60 至 14400，默认 600。<template v-if="selectedProvider === 'CODEX'">等待人工审批时暂停计时。</template></span></label
      >
      <label v-if="selectedProvider === 'CODEX'" class="ec-field"
        ><span class="ec-label">单次审批时限（秒）</span
        ><input
          class="ec-ctrl"
          type="number"
          min="30"
          max="1800"
          step="1"
          :value="detail.approvalTimeoutSeconds"
          :disabled="isDisabled || !knownProv"
          @change="onNum('approvalTimeoutSeconds', DEFAULT_APPROVAL_SECONDS, 30, 1800, $event)"
        /><span class="ec-hint">范围 30 至 1800，默认 30 分钟。每个任务累计最多等待 2 小时。</span></label
      >
      <p class="ec-hint ec-full">
        单次运行最多委派 {{ detail.maxDelegationsPerRun }} 次，允许工具
        {{ detail.allowedTools.length }} 项。
      </p>
    </div>
  </section>
</template>
<style scoped>
.ec-box {
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid var(--border-divider);
  overflow-wrap: anywhere;
}
.ec-heading {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  align-items: baseline;
  font-size: 14px;
}
.ec-modes {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr));
  gap: 10px;
}
.ec-mode {
  display: grid;
  grid-template-columns: auto 1fr;
  align-content: start;
  align-items: center;
  gap: 5px 8px;
  padding: 12px;
  border-radius: 12px;
  border: 1px solid var(--border-divider);
  cursor: pointer;
  font-weight: 600;
}
.ec-mode.is-active {
  border-color: var(--el-color-primary);
  background: color-mix(in srgb, var(--el-color-primary) 7%, transparent);
}
.ec-mode input { margin: 0; accent-color: var(--el-color-primary); }
.ec-mode .ec-hint { grid-column: 2; font-weight: 400; }
.ec-mode:has(input:disabled) { cursor: not-allowed; opacity: 0.7; }
.ec-box,
.ec-grid {
  display: grid;
  gap: 10px;
  color: var(--text-primary, #111827);
  font-size: 13px;
}
.ec-grid {
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
}
.ec-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 0;
}
.ec-row {
  display: flex;
  gap: 8px;
  align-items: center;
}
.ec-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--text-primary, #111827);
}
.ec-ctrl,
.ec-btn {
  height: 32px;
  padding: 0 8px;
  border: 1px solid var(--border-subtle, #d1d5db);
  border-radius: 6px;
  background: transparent;
  color: var(--text-primary, #111827);
  font: inherit;
  box-sizing: border-box;
}
.ec-ctrl {
  width: 100%;
  min-width: 0;
}
.ec-btn {
  flex-shrink: 0;
  cursor: pointer;
  padding: 0 10px;
}
.ec-ctrl:focus,
.ec-btn:focus {
  outline: 2px solid var(--text-primary, #111827);
  outline-offset: 1px;
  border-color: var(--text-primary, #111827);
}
.ec-ctrl:disabled,
.ec-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.ec-hint,
.ec-note {
  margin: 0;
  font-size: 12px;
  line-height: 1.4;
  color: var(--text-secondary, #6b7280);
}
.ec-warn {
  color: var(--el-color-warning-dark-2);
}
.ec-full {
  grid-column: 1 / -1;
}
</style>
