<template>
  <AppDrawer
    v-model="visible"
    :title="templateSummary ? `${templateSummary.name} · ${templateSummary.promptKey}` : '提示词版本详情'"
    :description="templateSummary?.description || '不可变版本管理、环境标签灰度切换、跨版本 Diff 与变量在线渲染试跑'"
    size="min(880px, 92vw)"
    append-to-body
  >
    <div v-loading="loading" class="prompt-detail-shell">
      <div v-if="templateSummary" class="prompt-label-strip">
        <div class="prompt-label-strip__items">
          <span class="strip-caption">当前环境指针：</span>
          <el-tag
            v-for="(ver, label) in activeLabels"
            :key="label"
            :type="promptLabelTagType(label)"
            size="small"
            effect="plain"
          >
            {{ label }} → v{{ ver }}
          </el-tag>
          <span v-if="!Object.keys(activeLabels).length" class="muted-text">暂未分配环境标签。SDK 未指定版本和标签时读取 latest v{{ templateSummary.latestVersion }}，Agent 和 Workflow 引用请固定版本或指定已分配的标签。</span>
        </div>
        <LiquidGlassButton
          v-if="canWrite && selectedVersion"
          size="small"
          type="primary"
          @click="$emit('forkVersion', selectedVersion)"
        >
          基于 v{{ selectedVersion.version }} 发新版
        </LiquidGlassButton>
      </div>

      <LiquidGlassNotice
        v-if="versionsLoadError"
        type="error"
        :title="versionsLoadError"
        source="backdrop"
      >
        <template #actions>
          <LiquidGlassButton size="small" :loading="loading" @click="loadVersions">重试</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <LiquidGlassTabs v-model="activeTab">
        <el-tab-pane label="版本与环境标签" name="versions">
          <div class="version-workspace">
            <aside class="version-timeline" aria-label="版本列表">
              <button
                v-for="ver in versions"
                :key="ver.version"
                type="button"
                :class="['version-card', { 'is-active': selectedVersionNumber === ver.version }]"
                @click="selectVersion(ver.version)"
              >
                <div class="version-card__head">
                  <strong>v{{ ver.version }}</strong>
                  <div class="version-card__badges">
                    <el-tag
                      v-for="label in labelsForVersion(ver.version)"
                      :key="label"
                      :type="promptLabelTagType(label)"
                      size="small"
                      effect="plain"
                    >
                      {{ label }}
                    </el-tag>
                  </div>
                </div>
                <p class="version-card__commit">{{ ver.commitMessage || '无变更说明' }}</p>
                <small class="version-card__meta">{{ formatDateTime(ver.createdAt) }} · {{ ver.createdBy || 'system' }}</small>
              </button>
            </aside>

            <section v-if="selectedVersion" class="version-inspector">
              <div v-if="canPublish" class="promote-bar">
                <span>将 <strong>v{{ selectedVersion.version }}</strong> 设为：</span>
                <LiquidGlassButton
                  v-for="envLabel in STANDARD_PROMPT_LABELS"
                  :key="envLabel"
                  size="small"
                  :loading="promotingLabel === envLabel"
                  :disabled="activeLabels[envLabel] === selectedVersion.version"
                  @click="promoteLabel(envLabel, selectedVersion.version)"
                >
                  {{ activeLabels[envLabel] === selectedVersion.version ? `当前已是 ${envLabel}` : `切换至 ${envLabel}` }}
                </LiquidGlassButton>
              </div>

              <div class="inspector-meta-grid">
                <div><span>内容摘要（SHA-256）</span><code>{{ selectedVersion.contentDigest.slice(0, 16) }}…</code></div>
                <div><span>推荐模型别名</span><code>{{ selectedVersion.modelAlias || '未指定（由调用方传入）' }}</code></div>
              </div>

              <div v-if="selectedVersion.systemTemplate" class="template-block">
                <header><strong>System Template</strong></header>
                <pre>{{ selectedVersion.systemTemplate }}</pre>
              </div>

              <div class="template-block">
                <header><strong>User Template</strong></header>
                <pre>{{ selectedVersion.userTemplate }}</pre>
              </div>

              <div v-if="selectedVersion.variablesSchema" class="template-block">
                <header><strong>变量校验 Schema</strong></header>
                <pre>{{ JSON.stringify(selectedVersion.variablesSchema, null, 2) }}</pre>
              </div>
            </section>
          </div>
        </el-tab-pane>

        <el-tab-pane label="版本 Diff 对比" name="diff">
          <div class="diff-toolbar">
            <div class="diff-selectors">
              <span>基准版本</span>
              <el-select v-model="diffFromVersion" style="width: 120px" @change="loadDiff">
                <el-option v-for="ver in versions" :key="`from-${ver.version}`" :label="`v${ver.version}`" :value="ver.version" />
              </el-select>
              <span>对比目标</span>
              <el-select v-model="diffToVersion" style="width: 120px" @change="loadDiff">
                <el-option v-for="ver in versions" :key="`to-${ver.version}`" :label="`v${ver.version}`" :value="ver.version" />
              </el-select>
              <LiquidGlassButton size="small" :loading="diffLoading" @click="loadDiff">刷新对比</LiquidGlassButton>
            </div>
            <div v-if="diffView" class="diff-changed-tags">
              <el-tag v-if="!diffView.changed" type="success" size="small" effect="plain">内容完全一致</el-tag>
              <el-tag
                v-for="field in diffView.changedFields"
                :key="field"
                type="warning"
                size="small"
                effect="plain"
              >
                变更: {{ field }}
              </el-tag>
            </div>
          </div>

          <LiquidGlassNotice
            v-if="diffLoadError"
            type="error"
            :title="diffLoadError"
            source="backdrop"
          >
            <template #actions>
              <LiquidGlassButton size="small" :loading="diffLoading" @click="loadDiff">重试</LiquidGlassButton>
            </template>
          </LiquidGlassNotice>
          <LiquidGlassNotice
            v-else-if="versions.length < 2"
            type="info"
            title="当前模板仅有 1 个版本，发布 v2 后可在此对比不同版本的提示词与变量契约差异。"
            source="backdrop"
          />
          <div v-else-if="diffView" class="diff-columns">
            <div class="diff-column">
              <header>
                <strong>v{{ diffView.fromVersion }}</strong>
                <code>{{ diffView.fromDigest.slice(0, 12) }}</code>
              </header>
              <pre>{{ JSON.stringify(diffView.fromSnapshot, null, 2) }}</pre>
            </div>
            <div class="diff-column">
              <header>
                <strong>v{{ diffView.toVersion }}</strong>
                <code>{{ diffView.toDigest.slice(0, 12) }}</code>
              </header>
              <pre>{{ JSON.stringify(diffView.toSnapshot, null, 2) }}</pre>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="projectCode ? '在线渲染与 SDK 调用' : '在线渲染'" name="render">
          <div class="render-workspace">
            <div class="render-controls">
              <div class="render-selector-row">
                <span>目标版本：<strong>v{{ selectedVersion?.version ?? '-' }}</strong></span>
                <LiquidGlassButton size="small" @click="resetSampleVariables">填充示例变量</LiquidGlassButton>
                <LiquidGlassButton size="small" type="primary" :loading="rendering" @click="runRenderPreview">
                  校验并渲染预览
                </LiquidGlassButton>
              </div>
              <el-input
                v-model="renderVariablesText"
                type="textarea"
                :rows="6"
                spellcheck="false"
                class="mono-textarea"
                placeholder='输入变量 JSON，如 {"orderNo":"ORD-2026","reason":"尺码偏小"}'
              />
              <LiquidGlassNotice
                v-if="renderError"
                type="warning"
                :title="renderError"
                source="backdrop"
              />
            </div>

            <div v-if="renderedPreview" class="rendered-output">
              <header class="rendered-output__head">
                <strong>渲染后消息序列（v{{ renderedPreview.version }}）</strong>
                <code>digest: {{ renderedPreview.contentDigest.slice(0, 12) }}</code>
              </header>
              <article
                v-for="(msg, index) in renderedPreview.messages"
                :key="index"
                class="rendered-msg-card"
              >
                <span class="rendered-msg-role">{{ msg.role }}</span>
                <pre>{{ msg.content }}</pre>
              </article>
            </div>

            <div v-if="projectCode && sdkSnippets" class="sdk-snippet-section">
              <div class="sdk-snippet-head">
                <strong>SDK 渲染提示词并调用模型</strong>
                <el-radio-group v-model="sdkLang" size="small">
                  <el-radio-button value="java">Java</el-radio-button>
                  <el-radio-button value="python">Python</el-radio-button>
                  <el-radio-button value="node">Node.js / TS</el-radio-button>
                </el-radio-group>
              </div>
              <div class="sdk-snippet-head">
                <span>调用模型需要已启用「业务代码直调」的模型别名。请按实际配置替换示例中的 default-llm。</span>
                <router-link v-if="grantLink" :to="grantLink.to" target="_blank" rel="noopener noreferrer">{{ grantLink.label }} ↗</router-link>
              </div>
              <pre class="sdk-code-box">{{ sdkSnippets[sdkLang] }}</pre>
            </div>
          </div>
        </el-tab-pane>
      </LiquidGlassTabs>
    </div>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import {
  assignPromptLabel,
  diffPromptVersions,
  listPromptVersions,
  renderPromptPreview,
} from '@/api/prompt'
import type {
  PromptTemplateSummary,
  PromptVersionDiffView,
  PromptVersionView,
  RenderedPromptView,
} from '@/types/prompt'
import { formatDateTime } from '@/utils/dateTime'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import { sdkDirectGrantLink } from '@/views/registry/sdkDirectGrantLink'
import {
  buildPromptSdkSnippets,
  buildSamplePromptVariables,
  promptLabelTagType,
  STANDARD_PROMPT_LABELS,
} from '../promptRegistryHelpers'

const props = defineProps<{
  projectCode: string
  templateSummary: PromptTemplateSummary | null
  canWrite: boolean
  canPublish: boolean
}>()

const emit = defineEmits<{
  updated: []
  forkVersion: [version: PromptVersionView]
}>()

const visible = defineModel<boolean>({ required: true })
const activeTab = ref<'versions' | 'diff' | 'render'>('versions')
const loading = ref(false)
const versionsLoadError = ref('')
const versions = ref<PromptVersionView[]>([])
const selectedVersionNumber = ref<number | null>(null)
const localLabels = ref<Record<string, number>>({})
const promotingLabel = ref<string | null>(null)

const diffFromVersion = ref<number>(1)
const diffToVersion = ref<number>(1)
const diffLoading = ref(false)
const diffLoadError = ref('')
const diffView = ref<PromptVersionDiffView | null>(null)

const renderVariablesText = ref('{}')
const rendering = ref(false)
const renderError = ref('')
const renderedPreview = ref<RenderedPromptView | null>(null)
const sdkLang = ref<'java' | 'python' | 'node'>('java')

let versionsSeq = 0
let diffSeq = 0
let previewSeq = 0

const activeLabels = computed(() => localLabels.value)
const selectedVersion = computed(() =>
  versions.value.find((item) => item.version === selectedVersionNumber.value) || versions.value[0] || null,
)

const projectScope = usePageProjectScope()
const grantLink = computed(() => sdkDirectGrantLink(projectScope?.readableProjects.value.find(project =>
  project.id === projectScope.requestParams.value?.projectId && project.projectCode === props.projectCode,
)))
const sdkSnippets = computed(() => {
  if (!selectedVersion.value) return null
  let sampleVariables: Record<string, unknown> = {}
  try {
    const parsed = JSON.parse(renderVariablesText.value || '{}')
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      sampleVariables = parsed as Record<string, unknown>
    }
  } catch {
    sampleVariables = buildSamplePromptVariables(selectedVersion.value)
  }
  const preferredLabel = Object.entries(activeLabels.value).find(
    ([, ver]) => ver === selectedVersion.value?.version,
  )?.[0]
  return buildPromptSdkSnippets({
    promptKey: selectedVersion.value.promptKey,
    label: preferredLabel,
    version: selectedVersion.value.version,
    sampleVariables,
  })
})

function labelsForVersion(versionNumber: number): string[] {
  return Object.entries(activeLabels.value)
    .filter(([, ver]) => ver === versionNumber)
    .map(([label]) => label)
}

function invalidateAllRequests() {
  versionsSeq += 1
  diffSeq += 1
  previewSeq += 1
  loading.value = false
  diffLoading.value = false
  rendering.value = false
}

function selectVersion(versionNumber: number) {
  previewSeq += 1
  rendering.value = false
  selectedVersionNumber.value = versionNumber
  renderedPreview.value = null
  renderError.value = ''
  if (selectedVersion.value) {
    renderVariablesText.value = JSON.stringify(buildSamplePromptVariables(selectedVersion.value), null, 2)
  }
}

function resetSampleVariables() {
  if (!selectedVersion.value) return
  renderVariablesText.value = JSON.stringify(buildSamplePromptVariables(selectedVersion.value), null, 2)
  renderError.value = ''
}

async function loadVersions() {
  const targetProjectCode = props.projectCode
  const targetPromptKey = props.templateSummary?.promptKey
  const target = targetProjectCode ? targetPromptKey : props.templateSummary?.templateId
  if (!targetPromptKey || !target) {
    invalidateAllRequests()
    versions.value = []
    selectedVersionNumber.value = null
    diffView.value = null
    renderedPreview.value = null
    return
  }
  const seq = ++versionsSeq
  diffSeq += 1
  previewSeq += 1
  diffLoading.value = false
  rendering.value = false
  versionsLoadError.value = ''
  diffLoadError.value = ''
  diffView.value = null
  renderedPreview.value = null
  renderError.value = ''
  loading.value = true
  localLabels.value = { ...(props.templateSummary?.labels || {}) }
  try {
    const res = await listPromptVersions(targetProjectCode, target)
    if (
      seq !== versionsSeq
      || props.projectCode !== targetProjectCode
      || props.templateSummary?.promptKey !== targetPromptKey
    ) {
      return
    }
    const rows = res.data
    versions.value = Array.isArray(rows) ? rows : []
    if (versions.value.length) {
      const latest = versions.value[0]
      selectedVersionNumber.value = latest.version
      localLabels.value = { ...(latest.labels || localLabels.value) }
      renderVariablesText.value = JSON.stringify(buildSamplePromptVariables(latest), null, 2)
      diffToVersion.value = latest.version
      diffFromVersion.value = versions.value[1]?.version ?? latest.version
      if (versions.value.length >= 2) {
        await loadDiff()
      } else {
        diffView.value = null
      }
    } else {
      selectedVersionNumber.value = null
      diffView.value = null
    }
  } catch (err) {
    if (
      seq !== versionsSeq
      || props.projectCode !== targetProjectCode
      || props.templateSummary?.promptKey !== targetPromptKey
    ) {
      return
    }
    versions.value = []
    selectedVersionNumber.value = null
    diffView.value = null
    versionsLoadError.value = err instanceof Error ? err.message : '加载提示词版本历史失败'
  } finally {
    if (seq === versionsSeq) {
      loading.value = false
    }
  }
}

async function promoteLabel(label: string, versionNumber: number) {
  if (!props.canPublish) return
  const targetProjectCode = props.projectCode
  const targetPromptKey = props.templateSummary?.promptKey
  const target = targetProjectCode ? targetPromptKey : props.templateSummary?.templateId
  if (!targetPromptKey || !target) return
  promotingLabel.value = label
  try {
    const res = await assignPromptLabel(
      targetProjectCode,
      target,
      label,
      versionNumber,
    )
    if (props.projectCode !== targetProjectCode || props.templateSummary?.promptKey !== targetPromptKey) return
    const summary = res.data
    localLabels.value = { ...(summary?.labels || {}), [label]: versionNumber }
    ElMessage.success(`已将 ${label} 指针切换到 v${versionNumber}`)
    emit('updated')
  } catch (err) {
    if (props.projectCode === targetProjectCode && props.templateSummary?.promptKey === targetPromptKey) {
      ElMessage.error(err instanceof Error ? err.message : '更新环境标签失败')
    }
  } finally {
    if (promotingLabel.value === label) {
      promotingLabel.value = null
    }
  }
}

async function loadDiff() {
  const targetProjectCode = props.projectCode
  const targetPromptKey = props.templateSummary?.promptKey
  const target = targetProjectCode ? targetPromptKey : props.templateSummary?.templateId
  const targetFrom = diffFromVersion.value
  const targetTo = diffToVersion.value
  if (!targetPromptKey || !target || versions.value.length < 2) {
    diffSeq += 1
    diffLoading.value = false
    diffLoadError.value = ''
    diffView.value = null
    return
  }
  const seq = ++diffSeq
  diffLoading.value = true
  diffLoadError.value = ''
  diffView.value = null
  try {
    const res = await diffPromptVersions(
      targetProjectCode,
      target,
      targetFrom,
      targetTo,
    )
    if (
      seq !== diffSeq
      || props.projectCode !== targetProjectCode
      || props.templateSummary?.promptKey !== targetPromptKey
      || diffFromVersion.value !== targetFrom
      || diffToVersion.value !== targetTo
    ) {
      return
    }
    diffView.value = res.data
  } catch (err) {
    if (
      seq !== diffSeq
      || props.projectCode !== targetProjectCode
      || props.templateSummary?.promptKey !== targetPromptKey
    ) {
      return
    }
    diffLoadError.value = err instanceof Error ? err.message : '对比版本差异失败'
  } finally {
    if (seq === diffSeq) {
      diffLoading.value = false
    }
  }
}

async function runRenderPreview() {
  if (!selectedVersion.value) return
  previewSeq += 1
  rendering.value = false
  renderedPreview.value = null
  renderError.value = ''
  let variables: Record<string, unknown> = {}
  try {
    const parsed = JSON.parse(renderVariablesText.value.trim() || '{}')
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      renderError.value = '渲染变量必须是 JSON 对象'
      return
    }
    variables = parsed as Record<string, unknown>
  } catch {
    renderError.value = '渲染变量 JSON 格式不合法'
    return
  }

  const targetProjectCode = props.projectCode
  const targetPromptKey = selectedVersion.value.promptKey
  const targetVersion = selectedVersion.value.version
  const seq = ++previewSeq
  rendering.value = true
  try {
    const target = targetProjectCode ? targetPromptKey : props.templateSummary?.templateId
    if (!target) return
    const res = await renderPromptPreview(target, {
      projectCode: targetProjectCode,
      version: targetVersion,
      variables,
    })
    if (
      seq !== previewSeq
      || props.projectCode !== targetProjectCode
      || props.templateSummary?.promptKey !== targetPromptKey
      || selectedVersion.value?.version !== targetVersion
    ) {
      return
    }
    renderedPreview.value = res.data
  } catch (err) {
    if (
      seq !== previewSeq
      || props.projectCode !== targetProjectCode
      || props.templateSummary?.promptKey !== targetPromptKey
      || selectedVersion.value?.version !== targetVersion
    ) {
      return
    }
    renderError.value = err instanceof Error ? err.message : '变量校验或模板渲染失败'
  } finally {
    if (seq === previewSeq) {
      rendering.value = false
    }
  }
}

watch(
  () => [visible.value, props.projectCode, props.templateSummary?.promptKey] as const,
  ([isOpen]) => {
    if (isOpen && props.templateSummary) {
      activeTab.value = 'versions'
      versions.value = []
      selectedVersionNumber.value = null
      diffView.value = null
      renderedPreview.value = null
      renderError.value = ''
      versionsLoadError.value = ''
      diffLoadError.value = ''
      void loadVersions()
    } else {
      invalidateAllRequests()
      diffView.value = null
      renderedPreview.value = null
      renderError.value = ''
      versionsLoadError.value = ''
      diffLoadError.value = ''
    }
  },
  { immediate: true },
)

onBeforeUnmount(invalidateAllRequests)

defineExpose({ reload: loadVersions })
</script>

<style scoped lang="scss">
.prompt-detail-shell {
  display: grid;
  gap: 14px;
}

.prompt-label-strip {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.prompt-label-strip__items {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.strip-caption {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--text-secondary);
}

.muted-text {
  font-size: 12px;
  color: var(--text-muted);
}

.version-workspace {
  display: grid;
  grid-template-columns: 250px minmax(0, 1fr);
  gap: 16px;
}

.version-timeline {
  display: grid;
  align-content: start;
  gap: 8px;
  max-height: 62vh;
  overflow-y: auto;
}

.version-card {
  display: grid;
  gap: 4px;
  text-align: left;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
  cursor: pointer;

  &.is-active {
    border-color: var(--brand-primary);
    background: var(--surface-glass-selected);
  }
}

.version-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;

  strong {
    color: var(--text-primary);
    font-family: var(--font-family-mono);
    font-size: 13px;
  }
}

.version-card__badges {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.version-card__commit {
  margin: 0;
  font-size: 12px;
  color: var(--text-secondary);
}

.version-card__meta {
  font-size: 11px;
  color: var(--text-muted);
}

.version-inspector {
  display: grid;
  align-content: start;
  gap: 12px;
  min-width: 0;
}

.promote-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-solid-control);
  font-size: 12.5px;
  color: var(--text-secondary);
}

.inspector-meta-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;

  div {
    display: grid;
    gap: 4px;
    padding: 8px 12px;
    border: 1px solid var(--border-subtle);
    border-radius: var(--radius-md);
    background: var(--surface-glass-inset);
  }

  span {
    font-size: 11.5px;
    color: var(--text-muted);
  }

  code {
    font-size: 12px;
    color: var(--text-primary);
  }
}

.template-block {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  overflow: hidden;

  header {
    padding: 7px 12px;
    border-bottom: 1px solid var(--border-subtle);
    font-size: 12px;
    color: var(--text-secondary);
  }

  pre {
    margin: 0;
    padding: 10px 12px;
    white-space: pre-wrap;
    word-break: break-word;
    font-family: var(--font-family-mono);
    font-size: 12px;
    color: var(--text-primary);
    max-height: 220px;
    overflow-y: auto;
  }
}

.diff-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.diff-selectors,
.diff-changed-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: var(--text-secondary);
}

.diff-columns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.diff-column {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  min-width: 0;

  header {
    display: flex;
    justify-content: space-between;
    padding: 8px 12px;
    border-bottom: 1px solid var(--border-subtle);
    font-size: 12px;
  }

  pre {
    margin: 0;
    padding: 10px 12px;
    white-space: pre-wrap;
    word-break: break-word;
    font-family: var(--font-family-mono);
    font-size: 11.5px;
    max-height: 52vh;
    overflow-y: auto;
  }
}

.render-workspace {
  display: grid;
  gap: 14px;
}

.render-controls {
  display: grid;
  gap: 8px;
}

.render-selector-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.rendered-output {
  display: grid;
  gap: 8px;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.rendered-output__head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12.5px;
}

.rendered-msg-card {
  display: grid;
  gap: 4px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);

  pre {
    margin: 0;
    white-space: pre-wrap;
    word-break: break-word;
    font-size: 12.5px;
    color: var(--text-primary);
  }
}

.rendered-msg-role {
  font-family: var(--font-family-mono);
  font-size: 11px;
  font-weight: 600;
  text-transform: uppercase;
  color: var(--brand-primary);
}

.sdk-snippet-section {
  display: grid;
  gap: 8px;
}

.sdk-snippet-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
}

.sdk-code-box {
  margin: 0;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  font-family: var(--font-family-mono);
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text-primary);
}

.mono-textarea :deep(textarea) {
  font-family: var(--font-family-mono);
  font-size: 12px;
}

@media (max-width: 760px) {
  .version-workspace,
  .diff-columns,
  .inspector-meta-grid {
    grid-template-columns: 1fr;
  }
}
</style>
