<template>
  <div class="node-specific-panel skill-config-panel" data-testid="skill-config-panel">
    <ConfigSection title="Skill 绑定" description="选择已评审发布的标准 Skill 并锁定运行版本">
      <div class="skill-catalog-head">
        <span v-if="activeIdentityLabel" class="skill-identity-pill" data-testid="skill-identity-pill">
          {{ activeIdentityLabel }}
        </span>
        <span v-else class="hint-inline">仅展示当前项目可用的已发布 Skill 版本</span>
        <el-button
          size="small"
          text
          type="primary"
          :loading="catalogLoading"
          data-testid="skill-catalog-reload"
          @click="loadCatalog(true)"
        >
          刷新目录
        </el-button>
      </div>

      <LiquidGlassNotice
        v-if="catalogError"
        :title="catalogError"
        type="warning"
        source="backdrop"
      />

      <el-form-item label="选择 Skill">
        <el-select
          :model-value="selectedSkillId"
          filterable
          placeholder="搜索并选择已发布的 Skill"
          :loading="catalogLoading"
          data-testid="skill-select"
          style="width: 100%"
          @update:model-value="handleSkillChange"
        >
          <el-option
            v-for="group in skillCatalogGroups"
            :key="group.skill.id"
            :value="group.skill.id"
            :label="formatSkillOptionLabel(group.skill)"
          >
            <div class="skill-select-option">
              <div class="skill-select-option__head">
                <strong>{{ group.skill.displayName || group.skill.name }}</strong>
                <span class="skill-select-option__slug">{{ group.skill.publisher }}/{{ group.skill.name }}</span>
              </div>
              <small v-if="group.skill.description" class="skill-select-option__desc">
                {{ group.skill.description }}
              </small>
            </div>
          </el-option>
          <el-option
            v-if="fallbackSkillOption"
            :key="`fallback-skill-${fallbackSkillOption.id}`"
            :value="fallbackSkillOption.id"
            :label="fallbackSkillOption.label"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="固定版本">
        <el-select
          :model-value="selectedVersionId"
          placeholder="选择已发布版本"
          :disabled="!selectedSkillId"
          :loading="detailLoading"
          data-testid="skill-version-select"
          style="width: 100%"
          @update:model-value="handleVersionChange"
        >
          <el-option
            v-for="ver in availableVersionsForSelectedSkill"
            :key="ver.id"
            :value="ver.id"
            :label="`v${ver.version}`"
          >
            <div class="skill-version-option">
              <strong>v{{ ver.version }}</strong>
              <span class="skill-version-option__tag" :class="ver.hasScripts ? 'has-scripts' : 'doc-only'">
                {{ ver.hasScripts ? '含脚本' : '说明与资源' }}
              </span>
            </div>
          </el-option>
          <el-option
            v-if="fallbackVersionOption"
            :key="`fallback-ver-${fallbackVersionOption.id}`"
            :value="fallbackVersionOption.id"
            :label="fallbackVersionOption.label"
          />
        </el-select>
        <div class="hint">工作流保存后将绑定所选版本的受控快照，不会随 Skill 新版本自动漂移。</div>
      </el-form-item>

      <LiquidGlassNotice
        v-if="requiresScriptApproval && !sandboxOpts.canApprove.value"
        title="当前 Skill 涉及沙箱脚本执行，保存草稿与运行需具备全局 skill:script:approve 权限。"
        type="warning"
        source="backdrop"
        data-testid="skill-script-permission-notice"
      />
    </ConfigSection>

    <ConfigSection title="执行方式" description="脚本模式按清单确定性执行；AI 驱动由模型按 SKILL.md 说明受控编排">
      <el-form-item label="运行模式">
        <el-segmented
          :model-value="mode"
          data-testid="skill-mode-select"
          :options="modeOptions"
          @update:model-value="handleModeChange"
        />
      </el-form-item>

      <template v-if="mode === 'SCRIPT'">
        <LiquidGlassNotice
          v-if="hasResolvedVersion && parsedSandbox.scriptOptions.length === 0"
          title="所选 Skill 版本未登记可执行脚本，无法以脚本模式运行；请切换为 AI 驱动或更换含脚本的 Skill 版本。"
          type="error"
          source="backdrop"
          data-testid="skill-no-scripts-error"
        />

        <el-form-item label="登记脚本">
          <el-select
            :model-value="config.scriptPath"
            filterable
            placeholder="选择包内已登记的可执行脚本"
            :disabled="!selectedSkillId"
            data-testid="skill-script-select"
            style="width: 100%"
            @update:model-value="handleScriptPathChange"
          >
            <el-option
              v-for="opt in parsedSandbox.scriptOptions"
              :key="opt.path"
              :value="opt.path"
              :label="opt.label"
            >
              <div class="skill-script-option">
                <div class="skill-script-option__head">
                  <code>{{ opt.path }}</code>
                  <span v-if="opt.runtime" class="skill-script-option__badge">
                    {{ formatSandboxRuntimeLabel(opt.runtime) }}
                  </span>
                </div>
                <small class="skill-script-option__meta">
                  {{ opt.fromContract ? '契约入口' : '清单脚本' }}
                  <template v-if="opt.steps.length > 1"> · {{ opt.steps.join(' → ') }}</template>
                </small>
              </div>
            </el-option>
            <el-option
              v-if="unlistedSavedScriptPath"
              :key="`saved-${unlistedSavedScriptPath}`"
              :value="unlistedSavedScriptPath"
              :label="unlistedSavedScriptPath"
            />
          </el-select>
        </el-form-item>

        <div v-if="selectedScriptOption && (hasContractInputs || hasContractOutputs)" class="skill-contract-box">
          <div v-if="hasContractInputs" class="skill-contract-row">
            <span class="skill-contract-row__label">契约入参：</span>
            <code v-for="(type, key) in selectedScriptOption.inputs" :key="`in-${key}`" class="skill-contract-chip">
              {{ key }}: {{ type }}
            </code>
            <el-button
              v-if="hasMissingContractInputs"
              size="small"
              link
              type="primary"
              data-testid="skill-seed-contract-inputs"
              @click="seedContractInputs"
            >
              带入缺失入参
            </el-button>
          </div>
          <div v-if="hasContractOutputs" class="skill-contract-row">
            <span class="skill-contract-row__label">契约输出：</span>
            <code v-for="(type, key) in selectedScriptOption.outputs" :key="`out-${key}`" class="skill-contract-chip">
              {{ key }}: {{ type }}
            </code>
          </div>
        </div>
      </template>

      <template v-else>
        <el-form-item label="驱动模型">
          <el-select
            :model-value="selectedModelSelectValue"
            filterable
            clearable
            placeholder="使用 Workflow 默认模型"
            :loading="modelOptionsLoading"
            data-testid="skill-model-select"
            style="width: 100%"
            @visible-change="handleModelSelectVisible"
            @update:model-value="handleModelChange"
          >
            <el-option
              v-for="item in normalizedModelOptions"
              :key="item.rawId"
              :label="`${item.name} / ${item.modelName}`"
              :value="item.numericId"
            />
            <el-option
              v-if="fallbackModelOption"
              :key="`fallback-model-${fallbackModelOption}`"
              :label="`模型实例 #${fallbackModelOption}`"
              :value="fallbackModelOption"
            />
            <template #empty>
              <ModelSelectEmptyState
                model-type="LLM"
                :option-count="normalizedModelOptions.length"
                :loading="Boolean(modelOptionsLoading)"
                :load-error="Boolean(modelOptionsLoadError)"
                @retry="emit('reloadModelOptions')"
              />
            </template>
          </el-select>
        </el-form-item>

        <el-form-item label="最大轮数">
          <div class="iterations-row">
            <el-input-number
              :model-value="maxIterationsValue"
              :min="1"
              :max="6"
              :step="1"
              :precision="0"
              data-testid="skill-max-iterations"
              @update:model-value="handleMaxIterationsChange"
            />
            <span class="hint-inline">轮（1–6，仅允许读取包内文件与调用已登记脚本，禁止自编代码）</span>
          </div>
        </el-form-item>

        <div v-if="selectedSkillId && selectedVersionId" class="skill-doc-preview-card">
          <div class="skill-doc-preview-card__head">
            <div>
              <strong>Skill 说明（SKILL.md）</strong>
              <span class="skill-doc-preview-card__sub">
                {{ parsedSandbox.scriptOptions.length ? `可受控调用 ${parsedSandbox.scriptOptions.length} 个已登记脚本` : '纯说明与参考资源驱动' }}
              </span>
            </div>
            <el-button
              size="small"
              text
              type="primary"
              :loading="skillDocLoading"
              data-testid="skill-doc-toggle"
              @click="toggleSkillDocPreview"
            >
              {{ skillDocVisible ? '收起说明' : '查看说明' }}
            </el-button>
          </div>
          <div v-if="skillDocVisible" class="skill-doc-preview-card__body" data-testid="skill-doc-content">
            <pre v-if="skillDocContent">{{ skillDocContent }}</pre>
            <span v-else class="hint-inline">{{ skillDocError || '暂无说明内容' }}</span>
          </div>
        </div>

        <el-form-item label="执行说明">
          <template #label>
            <div class="prompt-label-row">
              <span>任务说明 / 提示词</span>
              <StudioVariableInsertButton
                :variable-options="variableOptions"
                label="插入变量"
                @insert="insertPromptVariable"
              />
            </div>
          </template>
          <el-input
            :model-value="promptText"
            type="textarea"
            :rows="5"
            data-testid="skill-prompt-input"
            placeholder="说明本节点需要按 Skill 完成的具体任务，支持 {{ 变量 }} 引用上游数据"
            @update:model-value="handlePromptChange"
          />
        </el-form-item>
      </template>
    </ConfigSection>

    <ConfigSection title="输入参数映射" description="以 JSON 对象传入脚本标准输入或附加到 AI 任务上下文">
      <div class="field-table-head">
        <strong>入参映射（inputs）</strong>
        <el-button size="small" type="primary" plain data-testid="skill-add-input" @click="addInputRow">
          添加入参
        </el-button>
      </div>
      <div v-for="(row, index) in inputRows" :key="`skill-in-${index}`" class="kv-row">
        <el-input
          :model-value="row.key"
          placeholder="参数名，如 reportDate"
          @update:model-value="updateInputRow(index, { key: String($event || '') })"
        />
        <StudioVariableSelect
          :model-value="row.value"
          :variable-options="variableOptions"
          placeholder="选择上游变量或常量"
          @update:model-value="updateInputRow(index, { value: $event })"
        />
        <el-button text type="danger" @click="removeInputRow(index)">删除</el-button>
      </div>
      <div v-if="!inputRows.length" class="panel-empty-row">
        暂未配置输入参数；下游可通过 <code>nodeOutput.{{ nodeId || '节点ID' }}</code> 读取输出与生成文件。
      </div>
    </ConfigSection>

    <ConfigSection title="运行沙箱环境" description="自动匹配满足运行时与依赖组件的就绪节点，授权用户可指定环境">
      <SandboxEnvironmentSelect
        :model-value="environmentId"
        :options="sandboxOpts.options.value"
        :loading="sandboxOpts.loading.value"
        :load-error="sandboxOpts.errorMessage.value"
        :can-select="sandboxOpts.canSelect.value"
        :execution-enabled="sandboxExecutionNeeded"
        :required-languages="requiredSandboxLanguages"
        :required-components="parsedSandbox.required"
        :skill-identities="skillIdentities"
        :requires-dynamic-code="false"
        compact
        @update:model-value="handleEnvironmentChange"
        @compatibility-change="handleSandboxCompatibilityChange"
        @retry="sandboxOpts.reload()"
      />
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import SandboxEnvironmentSelect from '@/components/sandbox/SandboxEnvironmentSelect.vue'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import { getAgentSkill, getAgentSkillFilePreview, listBindableAgentSkillVersions } from '@/api/skill'
import { useSandboxOptions } from '@/composables/useSandboxOptions'
import {
  formatSandboxRuntimeLabel,
  inferScriptRuntimeFromPath,
  parseSkillSandboxContract,
  type SandboxSelectionEvaluation,
} from '@/utils/sandboxConsumer'
import type { ModelInstance } from '@/types/model'
import type { AgentSkillDetail, AgentSkillSummary, AgentSkillVersion } from '@/types/skill'
import type {
  CanvasNodeData,
  SkillExecutionMode,
  SkillNodeConfig,
  SkillNodeMeta,
  StudioVariableOption,
} from '@/types/studio'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  modelOptions?: ModelInstance[]
  modelOptionsLoading?: boolean
  modelOptionsLoadError?: boolean
  variableOptions?: Array<string | StudioVariableOption>
  projectCode?: string | null
}>()

const emit = defineEmits<{
  validationChange: [payload: { nodeId?: string; valid: boolean; message?: string }]
  reloadModelOptions: []
}>()

const FALLBACK_CONFIG: SkillNodeConfig = {
  skillId: 0,
  skillVersionId: 0,
  mode: 'SCRIPT',
  scriptPath: '',
  environmentId: '',
  inputs: {},
  prompt: '',
  maxIterations: 4,
}

/** Read-only view; mounting never mutates props.data. */
const config = computed<SkillNodeConfig>(() => props.data.skillConfig || FALLBACK_CONFIG)

function write(patch: Partial<SkillNodeConfig>, metaPatch?: SkillNodeMeta | null) {
  const merged: SkillNodeConfig = {
    ...config.value,
    ...patch,
  }
  if (merged.modelInstanceId === undefined || merged.modelInstanceId === null || merged.modelInstanceId === 0) {
    delete merged.modelInstanceId
  }
  props.data.skillConfig = merged
  if (metaPatch !== undefined) {
    props.data.skillMeta = metaPatch || undefined
  }
}

const sandboxOpts = useSandboxOptions({ immediate: false })
const sandboxEvaluation = ref<SandboxSelectionEvaluation | null>(null)

const catalogLoading = ref(false)
const catalogError = ref('')
const bindableRows = ref<Array<{ skill: AgentSkillSummary; version: AgentSkillVersion }>>([])
const detailCache = ref<Record<number, AgentSkillDetail>>({})
const detailLoading = ref(false)
let catalogRequestSeq = 0
let detailRequestSeq = 0

const skillDocVisible = ref(false)
const skillDocLoading = ref(false)
const skillDocContent = ref('')
const skillDocError = ref('')
let skillDocLoadedKey = ''

interface SkillCatalogGroup {
  skill: AgentSkillSummary
  versions: AgentSkillVersion[]
}

const skillCatalogGroups = computed<SkillCatalogGroup[]>(() => {
  const map = new Map<number, SkillCatalogGroup>()
  for (const row of bindableRows.value) {
    if (!row?.skill?.id || !row?.version?.id) continue
    let group = map.get(row.skill.id)
    if (!group) {
      group = { skill: row.skill, versions: [] }
      map.set(row.skill.id, group)
    }
    if (!group.versions.some((item) => item.id === row.version.id)) {
      group.versions.push(row.version)
    }
  }
  for (const detail of Object.values(detailCache.value)) {
    if (!detail?.skill?.id) continue
    let group = map.get(detail.skill.id)
    if (!group) {
      group = { skill: detail.skill, versions: [] }
      map.set(detail.skill.id, group)
    }
    for (const ver of detail.versions || []) {
      const isPinned = ver.id === config.value.skillVersionId
      if ((ver.status === 'PUBLISHED' || isPinned) && !group.versions.some((item) => item.id === ver.id)) {
        group.versions.push(ver)
      }
    }
  }
  return [...map.values()]
})

const selectedSkillId = computed<number | undefined>(() =>
  config.value.skillId > 0 ? config.value.skillId : undefined,
)
const selectedVersionId = computed<number | undefined>(() =>
  config.value.skillVersionId > 0 ? config.value.skillVersionId : undefined,
)

const activeGroup = computed<SkillCatalogGroup | null>(() => {
  if (!selectedSkillId.value) return null
  return skillCatalogGroups.value.find((group) => group.skill.id === selectedSkillId.value) ?? null
})

const availableVersionsForSelectedSkill = computed<AgentSkillVersion[]>(() => activeGroup.value?.versions ?? [])

const activeVersion = computed<AgentSkillVersion | null>(() => {
  if (!selectedVersionId.value) return null
  return availableVersionsForSelectedSkill.value.find((ver) => ver.id === selectedVersionId.value) ?? null
})

const fallbackSkillOption = computed(() => {
  if (!selectedSkillId.value || activeGroup.value) return null
  const meta = props.data.skillMeta
  const label = meta?.displayName || (meta?.publisher && meta?.name ? `${meta.publisher}/${meta.name}` : `Skill #${selectedSkillId.value}`)
  return { id: selectedSkillId.value, label }
})

const fallbackVersionOption = computed(() => {
  if (!selectedVersionId.value || activeVersion.value) return null
  const verText = props.data.skillMeta?.version
  return {
    id: selectedVersionId.value,
    label: verText ? `v${verText}` : `版本 #${selectedVersionId.value}`,
  }
})

const effectiveVersionSource = computed<Pick<AgentSkillVersion, 'packageManifest' | 'hasScripts'> | null>(() => {
  if (activeVersion.value) return activeVersion.value
  if (props.data.skillMeta && (props.data.skillMeta.packageManifest || props.data.skillMeta.hasScripts !== undefined)) {
    return {
      packageManifest: props.data.skillMeta.packageManifest ?? null,
      hasScripts: Boolean(props.data.skillMeta.hasScripts),
    }
  }
  return null
})

const hasResolvedVersion = computed(() => Boolean(effectiveVersionSource.value))

const parsedSandbox = computed(() => parseSkillSandboxContract(effectiveVersionSource.value))

const activeIdentity = computed(() => {
  const publisher = activeGroup.value?.skill.publisher || props.data.skillMeta?.publisher || ''
  const name = activeGroup.value?.skill.name || props.data.skillMeta?.name || ''
  return publisher && name ? `${publisher}/${name}` : ''
})

const activeIdentityLabel = computed(() => {
  const display = activeGroup.value?.skill.displayName || props.data.skillMeta?.displayName || ''
  const ver = activeVersion.value?.version || props.data.skillMeta?.version || ''
  const base = display || activeIdentity.value
  if (!base) return ''
  return ver ? `${base} · v${ver}` : base
})

const skillIdentities = computed(() => (activeIdentity.value ? [activeIdentity.value] : []))

const mode = computed<SkillExecutionMode>(() => (config.value.mode === 'AI' ? 'AI' : 'SCRIPT'))

const modeOptions = [
  { label: '脚本模式 (SCRIPT)', value: 'SCRIPT' },
  { label: 'AI 驱动 (AI)', value: 'AI' },
]

const requiresScriptApproval = computed(() =>
  mode.value === 'SCRIPT' || parsedSandbox.value.hasExecutableScripts,
)

const selectedScriptOption = computed(() => {
  const path = String(config.value.scriptPath || '').trim()
  if (!path) return null
  return parsedSandbox.value.scriptOptions.find((opt) => opt.path === path) ?? null
})

const unlistedSavedScriptPath = computed(() => {
  const path = String(config.value.scriptPath || '').trim()
  if (!path) return ''
  if (parsedSandbox.value.scriptOptions.some((opt) => opt.path === path)) return ''
  return path
})

const hasContractInputs = computed(() =>
  Boolean(selectedScriptOption.value && Object.keys(selectedScriptOption.value.inputs).length > 0),
)
const hasContractOutputs = computed(() =>
  Boolean(selectedScriptOption.value && Object.keys(selectedScriptOption.value.outputs).length > 0),
)
const hasMissingContractInputs = computed(() => {
  if (!selectedScriptOption.value) return false
  const currentInputs = config.value.inputs || {}
  return Object.keys(selectedScriptOption.value.inputs).some((key) => !(key in currentInputs))
})

const normalizedModelOptions = computed(() =>
  (props.modelOptions || [])
    .map((item) => {
      const rawId = String(item.id ?? '').trim()
      const numericId = /^[1-9]\d{0,15}$/.test(rawId) ? Number(rawId) : NaN
      return {
        rawId,
        numericId,
        name: item.name,
        modelName: item.modelName,
      }
    })
    .filter((item) => Number.isSafeInteger(item.numericId) && item.numericId > 0),
)

const selectedModelSelectValue = computed<number | undefined>(() => {
  const raw = config.value.modelInstanceId
  if (typeof raw === 'number' && Number.isSafeInteger(raw) && raw > 0) return raw
  return undefined
})

const fallbackModelOption = computed<number | null>(() => {
  const val = selectedModelSelectValue.value
  if (!val) return null
  if (normalizedModelOptions.value.some((item) => item.numericId === val)) return null
  return val
})

const maxIterationsValue = computed(() => {
  const raw = Number(config.value.maxIterations)
  if (!Number.isFinite(raw)) return 4
  return Math.max(1, Math.min(6, Math.round(raw)))
})

const environmentId = computed(() => String(config.value.environmentId || '').trim())

const sandboxExecutionNeeded = computed(() =>
  mode.value === 'SCRIPT'
  || parsedSandbox.value.hasExecutableScripts
  || environmentId.value.length > 0,
)

const requiredSandboxLanguages = computed<string[]>(() => {
  if (mode.value === 'SCRIPT') {
    const opt = selectedScriptOption.value
    if (opt) {
      const langs = new Set<string>()
      const primary = opt.runtime || inferScriptRuntimeFromPath(opt.path)
      if (primary) langs.add(primary)
      for (const step of opt.steps) {
        const stepRt = inferScriptRuntimeFromPath(step)
        if (stepRt) langs.add(stepRt)
      }
      if (langs.size > 0) return [...langs]
    }
    const directRt = inferScriptRuntimeFromPath(config.value.scriptPath)
    if (directRt) return [directRt]
  }
  return parsedSandbox.value.inferredRuntimes
})

function formatSkillOptionLabel(skill: AgentSkillSummary): string {
  const title = skill.displayName || skill.name
  return `${title} (${skill.publisher}/${skill.name})`
}

function buildSkillMeta(skill: AgentSkillSummary, version: AgentSkillVersion): SkillNodeMeta {
  return {
    publisher: skill.publisher,
    name: skill.name,
    displayName: skill.displayName || skill.name,
    version: version.version,
    hasScripts: Boolean(version.hasScripts),
    packageManifest: version.packageManifest ?? null,
  }
}

async function loadCatalog(force = false) {
  if (catalogLoading.value && !force) return
  const seq = ++catalogRequestSeq
  catalogLoading.value = true
  catalogError.value = ''
  try {
    const res = await listBindableAgentSkillVersions({
      ...(props.projectCode ? { agentProjectCode: props.projectCode } : {}),
    })
    if (seq !== catalogRequestSeq) return
    bindableRows.value = Array.isArray(res.data) ? res.data : []
    if (selectedSkillId.value) {
      void ensureSkillDetailLoaded(selectedSkillId.value)
    }
  } catch (err: unknown) {
    if (seq !== catalogRequestSeq) return
    const message = (err as { message?: string })?.message || '加载已发布 Skill 目录失败'
    catalogError.value = message
  } finally {
    if (seq === catalogRequestSeq) {
      catalogLoading.value = false
    }
  }
}

async function ensureSkillDetailLoaded(skillId: number) {
  if (!skillId || skillId <= 0 || detailCache.value[skillId]) return
  const seq = ++detailRequestSeq
  detailLoading.value = true
  try {
    const res = await getAgentSkill(skillId)
    if (res.data?.skill?.id) {
      detailCache.value = {
        ...detailCache.value,
        [skillId]: res.data,
      }
    }
  } catch {
    // Bindable catalog already serves primary selection; detail enrichment is best-effort.
  } finally {
    if (seq === detailRequestSeq) {
      detailLoading.value = false
    }
  }
}

function pickPreferredVersion(skill: AgentSkillSummary, versions: AgentSkillVersion[]): AgentSkillVersion | null {
  if (!versions.length) return null
  if (skill.defaultVersionId) {
    const def = versions.find((v) => v.id === skill.defaultVersionId)
    if (def) return def
  }
  if (skill.latestVersionId) {
    const latest = versions.find((v) => v.id === skill.latestVersionId)
    if (latest) return latest
  }
  return versions[0] ?? null
}

function applySelectedSkillVersion(skill: AgentSkillSummary, version: AgentSkillVersion) {
  const parsed = parseSkillSandboxContract(version)
  let nextMode: SkillExecutionMode = mode.value
  let nextScriptPath = config.value.scriptPath
  let nextInputs = { ...(config.value.inputs || {}) }

  if (!parsed.hasExecutableScripts) {
    nextMode = 'AI'
    nextScriptPath = ''
  } else if (nextMode === 'SCRIPT') {
    const validCurrent = parsed.scriptOptions.some((opt) => opt.path === nextScriptPath)
    if (!validCurrent) {
      const firstOpt = parsed.scriptOptions[0]
      nextScriptPath = firstOpt?.path || ''
      if (firstOpt && Object.keys(nextInputs).length === 0 && Object.keys(firstOpt.inputs).length > 0) {
        nextInputs = Object.fromEntries(Object.keys(firstOpt.inputs).map((key) => [key, '']))
      }
    }
  }

  write(
    {
      skillId: skill.id,
      skillVersionId: version.id,
      mode: nextMode,
      scriptPath: nextScriptPath,
      inputs: nextInputs,
    },
    buildSkillMeta(skill, version),
  )

  if (!props.data.label || ['Skill', 'Skill 节点', 'skill'].includes(props.data.label)) {
    props.data.label = skill.displayName || skill.name
  }

  skillDocVisible.value = false
  skillDocContent.value = ''
  skillDocLoadedKey = ''
  void ensureSkillDetailLoaded(skill.id)
  syncValidationState()
}

function handleSkillChange(nextSkillIdRaw: number | string | null | undefined) {
  const nextSkillId = Number(nextSkillIdRaw)
  if (!Number.isSafeInteger(nextSkillId) || nextSkillId <= 0) return
  const group = skillCatalogGroups.value.find((item) => item.skill.id === nextSkillId)
  if (!group) {
    write({ skillId: nextSkillId, skillVersionId: 0, scriptPath: '' }, null)
    void ensureSkillDetailLoaded(nextSkillId)
    syncValidationState()
    return
  }
  const preferred = pickPreferredVersion(group.skill, group.versions)
  if (!preferred) {
    write({ skillId: nextSkillId, skillVersionId: 0, scriptPath: '' }, null)
    void ensureSkillDetailLoaded(nextSkillId)
    syncValidationState()
    return
  }
  applySelectedSkillVersion(group.skill, preferred)
}

function handleVersionChange(nextVersionIdRaw: number | string | null | undefined) {
  const nextVersionId = Number(nextVersionIdRaw)
  if (!Number.isSafeInteger(nextVersionId) || nextVersionId <= 0) return
  const group = activeGroup.value
  const version = group?.versions.find((item) => item.id === nextVersionId)
  if (group && version) {
    applySelectedSkillVersion(group.skill, version)
    return
  }
  write({ skillVersionId: nextVersionId })
  syncValidationState()
}

function handleModeChange(nextRaw: string | number) {
  const nextMode: SkillExecutionMode = String(nextRaw).toUpperCase() === 'AI' ? 'AI' : 'SCRIPT'
  let nextScriptPath = config.value.scriptPath
  if (nextMode === 'SCRIPT' && !nextScriptPath && parsedSandbox.value.scriptOptions.length > 0) {
    nextScriptPath = parsedSandbox.value.scriptOptions[0]!.path
  }
  write({ mode: nextMode, scriptPath: nextScriptPath })
  syncValidationState()
}

function handleScriptPathChange(nextPathRaw: string | number | null | undefined) {
  const nextPath = String(nextPathRaw || '').trim()
  const opt = parsedSandbox.value.scriptOptions.find((item) => item.path === nextPath)
  const currentInputs = config.value.inputs || {}
  const shouldSeedInputs = opt && Object.keys(currentInputs).length === 0 && Object.keys(opt.inputs).length > 0
  write({
    scriptPath: nextPath,
    ...(shouldSeedInputs
      ? { inputs: Object.fromEntries(Object.keys(opt!.inputs).map((key) => [key, ''])) }
      : {}),
  })
  syncValidationState()
}

function seedContractInputs() {
  if (!selectedScriptOption.value) return
  const nextInputs: Record<string, string> = { ...(config.value.inputs || {}) }
  for (const key of Object.keys(selectedScriptOption.value.inputs)) {
    if (!(key in nextInputs)) nextInputs[key] = ''
  }
  write({ inputs: nextInputs })
}

function handleModelSelectVisible(visible: boolean) {
  if (visible && !normalizedModelOptions.value.length && !props.modelOptionsLoading) {
    emit('reloadModelOptions')
  }
}

function handleModelChange(val: number | string | null | undefined) {
  if (val === null || val === undefined || val === '') {
    write({ modelInstanceId: undefined })
    return
  }
  const num = Number(val)
  if (Number.isSafeInteger(num) && num > 0) {
    write({ modelInstanceId: num })
  }
}

function handleMaxIterationsChange(val: number | null | undefined) {
  const num = Number(val)
  const clamped = Number.isFinite(num) ? Math.max(1, Math.min(6, Math.round(num))) : 4
  write({ maxIterations: clamped })
}

async function toggleSkillDocPreview() {
  if (skillDocVisible.value) {
    skillDocVisible.value = false
    return
  }
  skillDocVisible.value = true
  const sId = selectedSkillId.value
  const vId = selectedVersionId.value
  if (!sId || !vId) return
  const cacheKey = `${sId}:${vId}`
  if (skillDocLoadedKey === cacheKey && skillDocContent.value) return
  skillDocLoading.value = true
  skillDocError.value = ''
  try {
    const res = await getAgentSkillFilePreview(sId, vId, 'SKILL.md')
    skillDocContent.value = res.data?.content || ''
    skillDocLoadedKey = cacheKey
  } catch (err: unknown) {
    skillDocError.value = (err as { message?: string })?.message || '读取 SKILL.md 失败'
  } finally {
    skillDocLoading.value = false
  }
}

const promptText = ref('')

function handlePromptChange(val: string) {
  promptText.value = val
  write({ prompt: val })
}

function insertPromptVariable(token: string) {
  const current = promptText.value
  const sep = current && !current.endsWith(' ') && !current.endsWith('\n') ? ' ' : ''
  handlePromptChange(`${current}${sep}${token}`)
}

interface KvRow {
  key: string
  value: string
}

const inputRows = ref<KvRow[]>([])

function toRows(record?: Record<string, string>): KvRow[] {
  return Object.entries(record || {}).map(([key, value]) => ({
    key,
    value: value == null ? '' : String(value),
  }))
}

function toRecord(rows: KvRow[]): Record<string, string> {
  const out: Record<string, string> = {}
  for (const row of rows) {
    const key = row.key.trim()
    if (key) out[key] = row.value
  }
  return out
}

watch(
  () => [props.data, config.value] as const,
  () => {
    promptText.value = config.value.prompt || ''
    if (JSON.stringify(toRecord(inputRows.value)) !== JSON.stringify(config.value.inputs || {})) {
      inputRows.value = toRows(config.value.inputs)
    }
  },
  { immediate: true, deep: true },
)

function addInputRow() {
  inputRows.value = [...inputRows.value, { key: `arg${inputRows.value.length + 1}`, value: '' }]
  write({ inputs: toRecord(inputRows.value) })
}

function updateInputRow(index: number, patch: Partial<KvRow>) {
  inputRows.value = inputRows.value.map((row, i) => (i === index ? { ...row, ...patch } : row))
  write({ inputs: toRecord(inputRows.value) })
}

function removeInputRow(index: number) {
  inputRows.value = inputRows.value.filter((_, i) => i !== index)
  write({ inputs: toRecord(inputRows.value) })
}

function handleEnvironmentChange(nextEnvId: string) {
  write({ environmentId: String(nextEnvId || '').trim() })
}

function handleSandboxCompatibilityChange(evaluation: SandboxSelectionEvaluation) {
  sandboxEvaluation.value = evaluation
  syncValidationState()
}

function syncValidationState() {
  if (!props.nodeId) return
  if (mode.value === 'SCRIPT' && hasResolvedVersion.value && parsedSandbox.value.scriptOptions.length === 0) {
    emit('validationChange', {
      nodeId: props.nodeId,
      valid: false,
      message: '所选 Skill 版本未登记可执行脚本',
    })
    return
  }
  if (sandboxExecutionNeeded.value && sandboxEvaluation.value?.blocking) {
    emit('validationChange', {
      nodeId: props.nodeId,
      valid: false,
      message: sandboxEvaluation.value.title,
    })
    return
  }
  emit('validationChange', { nodeId: props.nodeId, valid: true })
}

watch(
  sandboxExecutionNeeded,
  (needed) => {
    if (needed && !sandboxOpts.options.value && !sandboxOpts.loading.value) {
      void sandboxOpts.reload()
    }
    syncValidationState()
  },
  { immediate: true },
)

watch(
  () => props.projectCode,
  () => {
    void loadCatalog()
  },
)

onMounted(() => {
  void loadCatalog()
  if (sandboxExecutionNeeded.value && !sandboxOpts.options.value && !sandboxOpts.loading.value) {
    void sandboxOpts.reload()
  }
})
</script>

<style scoped lang="scss">
.skill-catalog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.skill-identity-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: 999px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 600;
}

.skill-select-option {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 2px 0;

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  &__slug {
    color: var(--text-muted);
    font-family: var(--font-mono, monospace);
    font-size: 11px;
  }

  &__desc {
    color: var(--text-secondary);
    font-size: 11px;
    line-height: 1.4;
    white-space: normal;
  }
}

.skill-version-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;

  &__tag {
    padding: 1px 7px;
    border-radius: 999px;
    font-size: 11px;
    border: 1px solid var(--border-subtle);
    background: var(--surface-glass-inset);
    color: var(--text-secondary);

    &.has-scripts {
      color: var(--status-warning);
      border-color: var(--status-warning);
    }

    &.doc-only {
      color: var(--status-success);
      border-color: var(--status-success);
    }
  }
}

.skill-script-option {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 2px 0;

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  &__badge {
    padding: 0 6px;
    border-radius: 6px;
    border: 1px solid var(--border-subtle);
    background: var(--surface-glass-inset);
    font-size: 11px;
    color: var(--text-secondary);
  }

  &__meta {
    color: var(--text-muted);
    font-size: 11px;
  }
}

.skill-contract-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
}

.skill-contract-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;

  &__label {
    font-size: 11.5px;
    color: var(--text-muted);
  }
}

.skill-contract-chip {
  padding: 1px 6px;
  border-radius: 5px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
  font-size: 11px;
  color: var(--text-secondary);
}

.iterations-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.prompt-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 8px;
}

.skill-doc-preview-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;

    strong {
      display: block;
      font-size: 12.5px;
      color: var(--text-primary);
    }
  }

  &__sub {
    font-size: 11.5px;
    color: var(--text-muted);
  }

  &__body {
    max-height: 200px;
    overflow-y: auto;
    padding: 8px 10px;
    border-radius: 6px;
    background: var(--surface-solid-control);
    border: 1px solid var(--border-subtle);

    pre {
      margin: 0;
      white-space: pre-wrap;
      word-break: break-word;
      font-family: var(--font-mono, monospace);
      font-size: 11.5px;
      line-height: 1.5;
      color: var(--text-secondary);
    }
  }
}

.kv-row {
  display: grid;
  grid-template-columns: minmax(90px, 0.85fr) minmax(130px, 1.35fr) auto;
  gap: 8px;
  align-items: center;
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-solid-control);
}

.hint-inline {
  color: var(--text-muted);
  font-size: 12px;
}
</style>
