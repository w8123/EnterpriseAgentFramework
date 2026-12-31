<template>
  <AppDialog
    v-model="visible"
    title="引用提示词"
    width="min(860px, calc(100vw - 32px))"
    append-to-body
    destroy-on-close
  >
    <div class="prompt-ref-picker">
      <LiquidGlassEmptyState
        v-if="!normalizedProjectCode && !independent"
        compact
        title="未选择归属项目"
        :description="missingProjectMessage"
      />

      <template v-else>
        <div class="prompt-ref-toolbar">
          <div class="prompt-ref-scope" aria-label="当前提示词范围">
            <span>引用范围</span>
            <strong>{{ independent ? '独立授权' : projectLabel || normalizedProjectCode }}</strong>
            <code v-if="projectLabel && projectLabel !== normalizedProjectCode">{{ normalizedProjectCode }}</code>
            <small v-if="independent">请选择静态文本，发布前请让模板负责人授予该应用使用权。</small><small v-else>仅引用静态文本，变量请写在引用外</small>
          </div>
          <div class="prompt-ref-search">
            <LiquidGlassInput
              v-model="keyword"
              clearable
              :prefix-icon="Search"
              :aria-label="independent ? '搜索独立提示词' : '搜索项目提示词'"
              placeholder="搜索名称、英文标识（promptKey）或说明"
            />
            <LiquidGlassButton
              :icon="Refresh"
              :loading="templatesLoading"
              :aria-label="independent ? '刷新独立提示词列表' : '刷新项目提示词列表'"
              @click="loadTemplates"
            >
              刷新
            </LiquidGlassButton>
          </div>
        </div>

        <LiquidGlassNotice
          v-if="templatesError"
          type="error"
          :title="templatesError"
          source="backdrop"
        >
          <template #actions>
            <LiquidGlassButton size="small" :loading="templatesLoading" @click="loadTemplates">
              重试
            </LiquidGlassButton>
          </template>
        </LiquidGlassNotice>

        <div v-else class="prompt-ref-workspace">
          <aside class="prompt-ref-list-pane" v-loading="templatesLoading" :aria-label="independent ? '独立提示词列表' : '项目提示词列表'">
            <LiquidGlassEmptyState
              v-if="!templatesLoading && templates.length === 0"
              compact
              :title="independent ? '暂无获授权的独立提示词' : '当前项目暂无提示词模板'"
              description="可在「提示词库」中创建并发布模板，或联系模板负责人申请访问。"
            />
            <LiquidGlassEmptyState
              v-else-if="!templatesLoading && filteredTemplates.length === 0"
              compact
              title="没有匹配的提示词模板"
              description="尝试搜索英文标识（promptKey）、名称或说明关键词。"
            >
              <LiquidGlassButton size="small" @click="keyword = ''">清空搜索</LiquidGlassButton>
            </LiquidGlassEmptyState>
            <div v-else class="prompt-ref-list" role="listbox" :aria-label="independent ? '可引用的独立提示词' : '可引用的项目提示词'">
              <button
                v-for="item in filteredTemplates"
                :key="templateIdentity(item)"
                type="button"
                role="option"
                :aria-selected="selectedPromptKey === templateIdentity(item)"
                :class="['prompt-ref-item', { 'is-active': selectedPromptKey === templateIdentity(item) }]"
                @click="selectTemplate(templateIdentity(item))"
              >
                <div class="prompt-ref-item__head">
                  <strong>{{ item.name || item.promptKey }}</strong>
                  <span class="prompt-ref-item__ver">v{{ item.latestVersion }}</span>
                </div>
                <code class="prompt-ref-item__key">{{ item.promptKey }}{{ independent ? ' #' + item.templateId : '' }}</code>
                <p v-if="item.description" class="prompt-ref-item__desc">{{ item.description }}</p>
                <div v-if="item.labels?.production" class="prompt-ref-item__tags">
                  <el-tag type="success" size="small" effect="plain">
                    production: v{{ item.labels.production }}
                  </el-tag>
                </div>
              </button>
            </div>
          </aside>

          <section class="prompt-ref-detail-pane" v-loading="versionsLoading" aria-label="提示词版本与片段预览">
            <LiquidGlassEmptyState
              v-if="!selectedTemplate"
              compact
              title="请选择提示词模板"
              description="从左侧选择一个模板，选择固定版本或跟随生产，并预览片段内容。"
            />

            <template v-else>
              <header class="prompt-ref-detail-head">
                <div class="prompt-ref-detail-title">
                  <strong>{{ selectedTemplate.name || selectedTemplate.promptKey }}</strong>
                  <code>{{ selectedTemplate.promptKey }}{{ independent ? ' #' + selectedTemplate.templateId : '' }}</code>
                  <el-input v-if="independent" v-model="localAlias" placeholder="引用别名" aria-label="引用别名" maxlength="96" />
                </div>
                <span v-if="targetHint" class="prompt-ref-target-hint">插入位置：{{ targetHint }}</span>
              </header>

              <LiquidGlassNotice
                v-if="versionsError"
                type="error"
                :title="versionsError"
                source="backdrop"
              >
                <template #actions>
                  <LiquidGlassButton size="small" :loading="versionsLoading" @click="loadVersions(templateIdentity(selectedTemplate))">
                    重试
                  </LiquidGlassButton>
                </template>
              </LiquidGlassNotice>

              <template v-else>
                <div class="prompt-ref-mode-box">
                  <span class="prompt-ref-field-label">引用方式</span>
                  <el-radio-group v-model="referenceMode" aria-label="提示词引用方式">
                    <el-radio value="version">固定版本</el-radio>
                    <el-radio value="production">
                      跟随生产版
                      <small v-if="productionVersionNumber" class="prompt-ref-inline-meta">
                        当前 v{{ productionVersionNumber }}
                      </small>
                      <small v-else class="prompt-ref-inline-meta is-muted">未绑定</small>
                    </el-radio>
                  </el-radio-group>

                  <div v-if="referenceMode === 'version'" class="prompt-ref-version-row">
                    <label class="prompt-ref-field-label" :for="versionSelectId">固定版本</label>
                    <el-select
                      :id="versionSelectId"
                      v-model="selectedVersionNumber"
                      aria-label="选择固定版本"
                      placeholder="选择提示词版本"
                      :disabled="!versions.length"
                    >
                      <el-option
                        v-for="ver in versions"
                        :key="ver.version"
                        :label="formatVersionOptionLabel(ver)"
                        :value="ver.version"
                      />
                    </el-select>
                  </div>
                  <p v-else class="prompt-ref-mode-hint">
                    切换 production 标签后，下次运行会自动使用新版本。
                  </p>
                </div>

                <div v-if="generatedToken" class="prompt-ref-token-bar">
                  <span>将插入引用：</span>
                  <code class="prompt-ref-token-code">{{ generatedToken }}</code>
                </div>

                <LiquidGlassNotice
                  v-if="!keyValid"
                  type="warning"
                  title="该模板的英文标识（promptKey）格式不合法，无法生成引用。"
                  source="backdrop"
                />
                <LiquidGlassNotice
                  v-else-if="productionMissing"
                  type="warning"
                  title="该提示词尚未绑定 production 标签，无法跟随生产版本。"
                  description="请先在提示词库中为稳定版本绑定 production 标签，或改用「固定版本」。"
                  source="backdrop"
                />
                <LiquidGlassNotice
                  v-else-if="productionVersionNotFound"
                  type="warning"
                  :title="`未找到 production 标签指向的 v${productionVersionNumber} 版本内容，请刷新后重试。`"
                  source="backdrop"
                />
                <template v-else-if="activeVersion && evaluation">
                  <LiquidGlassNotice
                    v-if="!evaluation.supported"
                    type="warning"
                    :title="evaluation.reasonMessage"
                    :description="evaluation.reasonCode === 'MULTI_TURN_UNSUPPORTED'
                      ? `当前 v${activeVersion.version} 包含 ${activeVersion.messagesTemplate?.length || 0} 条多轮消息（messagesTemplate），不支持作为片段插入。`
                      : undefined"
                    source="backdrop"
                  />

                  <div v-if="evaluation.content" class="prompt-ref-preview">
                    <header class="prompt-ref-preview__head">
                      <strong>
                        {{ evaluation.supported ? '片段内容预览' : '内容预览（不可引用）' }}
                      </strong>
                      <div class="prompt-ref-preview__badges">
                        <el-tag size="small" effect="plain">v{{ activeVersion.version }}</el-tag>
                        <el-tag
                          size="small"
                          effect="plain"
                          :type="evaluation.source === 'systemTemplate' ? 'primary' : 'info'"
                        >
                          {{ evaluation.source === 'systemTemplate' ? '系统提示词' : '用户提示词' }}
                        </el-tag>
                      </div>
                    </header>
                    <pre class="prompt-ref-preview__content">{{ evaluation.content }}</pre>
                  </div>
                </template>
              </template>
            </template>
          </section>
        </div>
      </template>
    </div>

    <template #footer>
      <LiquidGlassButton @click="visible = false">取消</LiquidGlassButton>
      <LiquidGlassButton v-if="allowCopy && copyText" title="追加纯文本，后续版本变化不会同步" @click="copyInstructions">
        仅复制正文
      </LiquidGlassButton>
      <LiquidGlassButton type="primary" :disabled="!canConfirm" @click="handleConfirm">
        {{ confirmLabel }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'
import { Refresh, Search } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassInput,
  LiquidGlassNotice,
} from '@/components/common/liquid-glass'
import { listPromptTemplates, listPromptVersions, listIndependentPromptTemplates } from '@/api/prompt'
import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'
import {
  buildPromptReferenceToken,
  evaluatePromptReferenceVersion,
  isValidPromptReferenceKey,
  resolvePromptProductionVersion,
  sortPromptVersionsDesc,
  type PromptReferenceMode,
  type PromptSnippetSource,
} from '@/utils/promptReference'

export interface PromptReferenceSelection {
  token: string
  promptKey: string
  mode: PromptReferenceMode
  version: number | null
  snippet: string
  source: PromptSnippetSource
}

const props = withDefaults(defineProps<{
  independent?: boolean
  allowCopy?: boolean
  projectCode?: string | null
  projectLabel?: string | null
  missingProjectMessage?: string
  confirmLabel?: string
  targetHint?: string
}>(), {
  projectCode: null,
  projectLabel: null,
  missingProjectMessage: '当前未选择归属项目，无法引用项目提示词。请先设置所属项目后再试（禁止跨项目引用）。',
  confirmLabel: '插入引用',
  targetHint: '',
})

const emit = defineEmits<{
  select: [selection: PromptReferenceSelection]
  copy: [text: string]
}>()

const visible = defineModel<boolean>({ required: true })
const versionSelectId = `prompt-ref-version-${useId()}`

const templates = ref<PromptTemplateSummary[]>([])
const templatesLoading = ref(false)
const templatesError = ref('')
const keyword = ref('')

const selectedPromptKey = ref('')
const localAlias = ref('')
function templateIdentity(item: PromptTemplateSummary) {
  return props.independent ? String(item.templateId) : item.promptKey
}
const versions = ref<PromptVersionView[]>([])
const versionsLoading = ref(false)
const versionsError = ref('')
const referenceMode = ref<PromptReferenceMode>('version')
const selectedVersionNumber = ref<number | undefined>(undefined)

let templatesReqSeq = 0
let versionsReqSeq = 0

const normalizedProjectCode = computed(() => (props.projectCode || '').trim())

const filteredTemplates = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return templates.value
  return templates.value.filter((item) =>
    [item.promptKey, item.name, item.description]
      .some((field) => String(field || '').toLowerCase().includes(kw)),
  )
})

const selectedTemplate = computed(() =>
  filteredTemplates.value.find((item) => templateIdentity(item) === selectedPromptKey.value) || null,
)

const referenceKey = computed(() => props.independent ? localAlias.value.trim() : selectedTemplate.value?.promptKey || '')
const referenceId = computed(() => props.independent ? selectedTemplate.value?.templateId : undefined)
const keyValid = computed(() => Boolean(selectedTemplate.value && isValidPromptReferenceKey(referenceKey.value)))

const productionVersionNumber = computed(() =>
  resolvePromptProductionVersion(selectedTemplate.value, versions.value),
)

const activeVersion = computed<PromptVersionView | null>(() => {
  if (!selectedTemplate.value || versionsLoading.value || versionsError.value) return null
  if (referenceMode.value === 'production') {
    if (productionVersionNumber.value == null) return null
    return versions.value.find((item) => item.version === productionVersionNumber.value) || null
  }
  if (selectedVersionNumber.value === undefined) return null
  return versions.value.find((item) => item.version === selectedVersionNumber.value) || null
})

const productionMissing = computed(() =>
  referenceMode.value === 'production'
  && !versionsLoading.value
  && !versionsError.value
  && Boolean(selectedTemplate.value)
  && productionVersionNumber.value == null,
)

const productionVersionNotFound = computed(() =>
  referenceMode.value === 'production'
  && !versionsLoading.value
  && !versionsError.value
  && Boolean(selectedTemplate.value)
  && productionVersionNumber.value != null
  && !activeVersion.value,
)

const evaluation = computed(() =>
  activeVersion.value ? evaluatePromptReferenceVersion(activeVersion.value) : null,
)

const generatedToken = computed(() => {
  if (!selectedTemplate.value || !keyValid.value) return ''
  if (referenceMode.value === 'production') {
    return buildPromptReferenceToken(referenceKey.value, { mode: 'production' }, referenceId.value)
  }
  if (selectedVersionNumber.value === undefined || selectedVersionNumber.value <= 0) return ''
  return buildPromptReferenceToken(referenceKey.value, {
    mode: 'version',
    version: selectedVersionNumber.value,
  }, referenceId.value)
})

const canConfirm = computed(() => Boolean(
  (normalizedProjectCode.value || props.independent)
  && !templatesLoading.value
  && !versionsLoading.value
  && !templatesError.value
  && !versionsError.value
  && selectedTemplate.value
  && keyValid.value
  && activeVersion.value
  && evaluation.value?.supported
  && evaluation.value.source
  && generatedToken.value,
))

function invalidateAllRequests() {
  templatesReqSeq += 1
  versionsReqSeq += 1
  templatesLoading.value = false
  versionsLoading.value = false
}

function resetSelectionState() {
  selectedPromptKey.value = ''
  versions.value = []
  versionsError.value = ''
  referenceMode.value = 'version'
  selectedVersionNumber.value = undefined
}

function formatVersionOptionLabel(version: PromptVersionView): string {
  const tags: string[] = []
  if (versions.value[0]?.version === version.version) tags.push('最新')
  if (productionVersionNumber.value === version.version) tags.push('production')
  const suffix = tags.length ? `（${tags.join(' · ')}）` : ''
  const commit = version.commitMessage?.trim() ? ` - ${version.commitMessage.trim()}` : ''
  return `v${version.version}${suffix}${commit}`
}

async function loadTemplates() {
  const targetProject = normalizedProjectCode.value
  if (!targetProject && !props.independent) {
    invalidateAllRequests()
    templates.value = []
    templatesError.value = ''
    resetSelectionState()
    return
  }
  const seq = ++templatesReqSeq
  versionsReqSeq += 1
  versionsLoading.value = false
  templatesLoading.value = true
  templatesError.value = ''
  try {
    const res = props.independent ? await listIndependentPromptTemplates() : await listPromptTemplates(targetProject)
    if (seq !== templatesReqSeq || !visible.value || normalizedProjectCode.value !== targetProject) return
    const rows = res.data
    templates.value = rows.filter(row => props.independent
      ? !row.projectCode && Number.isSafeInteger(row.templateId) && Number(row.templateId) > 0
      : row.projectCode === targetProject)
    templatesLoading.value = false
    if (!templates.value.length) {
      resetSelectionState()
      return
    }
    const preserved = templates.value.find((item) => templateIdentity(item) === selectedPromptKey.value)
    await selectTemplate(templateIdentity(preserved || templates.value[0]))
  } catch (err) {
    if (seq !== templatesReqSeq || !visible.value || normalizedProjectCode.value !== targetProject) return
    templates.value = []
    resetSelectionState()
    const label = props.independent ? '独立提示词' : '项目提示词'
    templatesError.value = err instanceof Error && err.message.trim()
      ? `${label}加载失败：${err.message.trim()}`
      : `${label}加载失败，请稍后重试。`
  } finally {
    if (seq === templatesReqSeq) {
      templatesLoading.value = false
    }
  }
}

async function selectTemplate(promptKey: string) {
  selectedPromptKey.value = promptKey
  localAlias.value = selectedTemplate.value?.promptKey || ''
  referenceMode.value = 'version'
  selectedVersionNumber.value = undefined
  versions.value = []
  versionsError.value = ''
  await loadVersions(promptKey)
}

async function loadVersions(promptKey: string) {
  const targetProject = normalizedProjectCode.value
  const targetKey = promptKey.trim()
  if ((!targetProject && !props.independent) || !targetKey) {
    versionsReqSeq += 1
    versionsLoading.value = false
    versions.value = []
    selectedVersionNumber.value = undefined
    return
  }
  const seq = ++versionsReqSeq
  versionsLoading.value = true
  versionsError.value = ''
  try {
    const res = await listPromptVersions(targetProject, props.independent ? Number(targetKey) : targetKey)
    if (
      seq !== versionsReqSeq
      || !visible.value
      || normalizedProjectCode.value !== targetProject
      || selectedPromptKey.value !== promptKey
    ) {
      return
    }
    const sorted = sortPromptVersionsDesc(res.data)
    versions.value = sorted.filter(row => props.independent
      ? !row.projectCode && row.promptKey === selectedTemplate.value?.promptKey && row.templateId === Number(targetKey)
      : row.projectCode === targetProject && row.promptKey === targetKey)
    selectedVersionNumber.value = versions.value[0]?.version
    if (!versions.value.length) versionsError.value = props.independent ? '未找到该模板的可用版本，请刷新后重试。' : '未找到该项目下的提示词版本，请刷新后重试。'
  } catch (err) {
    if (
      seq !== versionsReqSeq
      || !visible.value
      || normalizedProjectCode.value !== targetProject
      || selectedPromptKey.value !== promptKey
    ) {
      return
    }
    versions.value = []
    selectedVersionNumber.value = undefined
    versionsError.value = err instanceof Error && err.message.trim()
      ? `提示词版本加载失败：${err.message.trim()}`
      : '提示词版本加载失败，请稍后重试。'
  } finally {
    if (seq === versionsReqSeq) {
      versionsLoading.value = false
    }
  }
}

const copyText = computed(() => {
  if (props.independent || !props.allowCopy || templatesLoading.value || !activeVersion.value) return ''
  const version = activeVersion.value
  return version.systemTemplate || version.messagesTemplate?.filter(row => row.role === 'system')
    .map(row => row.content).join('\n') || evaluation.value?.content || ''
})

function copyInstructions() {
  if (!copyText.value) return
  emit('copy', copyText.value)
  visible.value = false
}

function handleConfirm() {
  if (
    !canConfirm.value
    || !selectedTemplate.value
    || !activeVersion.value
    || !evaluation.value?.supported
    || !evaluation.value.source
  ) {
    return
  }
  emit('select', {
    token: generatedToken.value,
    promptKey: referenceKey.value,
    mode: referenceMode.value,
    version: referenceMode.value === 'version' ? activeVersion.value.version : null,
    snippet: evaluation.value.content,
    source: evaluation.value.source,
  })
  visible.value = false
}

watch(
  [normalizedProjectCode, () => props.independent],
  () => {
    invalidateAllRequests()
    templates.value = []
    templatesError.value = ''
    keyword.value = ''
    resetSelectionState()
    visible.value = false
  },
)

watch(
  () => visible.value,
  (isOpen) => {
    if (isOpen) {
      keyword.value = ''
      templatesError.value = ''
      resetSelectionState()
      if (normalizedProjectCode.value || props.independent) {
        void loadTemplates()
      } else {
        invalidateAllRequests()
        templates.value = []
      }
    } else {
      invalidateAllRequests()
    }
  },
  { immediate: true },
)

onBeforeUnmount(invalidateAllRequests)
</script>

<style scoped lang="scss">
.prompt-ref-picker {
  display: grid;
  gap: 12px;
  min-width: 0;
}

.prompt-ref-toolbar {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.25fr);
  @media (max-width: 720px) { grid-template-columns: minmax(0, 1fr); }
  gap: 10px;
}

.prompt-ref-scope {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
  padding: 8px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12.5px;

  strong {
    color: var(--text-primary);
    font-weight: 600;
  }

  code {
    padding: 1px 6px;
    border: 1px solid var(--border-subtle);
    border-radius: var(--radius-sm);
    background: var(--surface-solid-control);
    color: var(--text-primary);
    font-family: var(--font-family-mono);
    font-size: 11.5px;
  }

  small {
    margin-left: auto;
    color: var(--text-muted);
    font-size: 11.5px;
  }
}

.prompt-ref-search {
  display: flex;
  align-items: center;
  gap: 8px;

  > :first-child {
    flex: 1;
    min-width: 0;
  }
}

.prompt-ref-workspace {
  display: grid;
  grid-template-columns: minmax(220px, 280px) minmax(0, 1fr);
  gap: 14px;
  min-height: 320px;
}

.prompt-ref-list-pane {
  min-width: 0;
  max-height: 440px;
  overflow-y: auto;
  padding: 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.prompt-ref-list {
  display: grid;
  align-content: start;
  gap: 6px;
}

.prompt-ref-item {
  display: grid;
  gap: 4px;
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  transition: border-color var(--motion-duration-fast) ease, background-color var(--motion-duration-fast) ease;

  &:hover {
    border-color: var(--border-readable);
  }

  &.is-active {
    border-color: var(--brand-primary);
    background: var(--surface-glass-selected);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 1px;
  }
}

.prompt-ref-item__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 13px;
    font-weight: 600;
    color: var(--text-primary);
  }
}

.prompt-ref-item__ver {
  flex-shrink: 0;
  padding: 1px 6px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
  font-family: var(--font-family-mono);
  font-size: 11px;
}

.prompt-ref-item__key {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--brand-on-surface);
  font-family: var(--font-family-mono);
  font-size: 11.5px;
}

.prompt-ref-item__desc {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.45;
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.prompt-ref-item__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 2px;
}

.prompt-ref-detail-pane {
  display: grid;
  align-content: start;
  gap: 12px;
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.prompt-ref-detail-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-divider);
}

.prompt-ref-detail-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  min-width: 0;

  strong {
    color: var(--text-primary);
    font-size: 14px;
    font-weight: 650;
  }

  code {
    padding: 1px 6px;
    border: 1px solid var(--border-subtle);
    border-radius: var(--radius-sm);
    background: var(--surface-solid-control);
    color: var(--brand-on-surface);
    font-family: var(--font-family-mono);
    font-size: 12px;
  }
}

.prompt-ref-target-hint {
  color: var(--text-muted);
  font-size: 12px;
}

.prompt-ref-mode-box {
  display: grid;
  gap: 8px;
}

.prompt-ref-field-label {
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
}

.prompt-ref-inline-meta {
  margin-left: 4px;
  color: var(--status-success);
  font-family: var(--font-family-mono);
  font-size: 11.5px;

  &.is-muted {
    color: var(--text-muted);
    font-family: inherit;
  }
}

.prompt-ref-version-row {
  display: grid;
  gap: 6px;
}

.prompt-ref-mode-hint {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.55;

  code {
    padding: 0 4px;
    border-radius: var(--radius-sm);
    background: var(--surface-solid-control);
    color: var(--text-primary);
    font-family: var(--font-family-mono);
    font-size: 11.5px;
  }
}

.prompt-ref-token-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
  font-size: 12px;
}

.prompt-ref-token-code {
  color: var(--brand-on-surface);
  font-family: var(--font-family-mono);
  font-size: 12.5px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.prompt-ref-preview {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-solid-control);
  overflow: hidden;
}

.prompt-ref-preview__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--border-divider);
  background: var(--surface-glass-inset);

  strong {
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 600;
  }
}

.prompt-ref-preview__badges {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.prompt-ref-preview__content {
  margin: 0;
  padding: 10px 12px;
  max-height: 220px;
  overflow-y: auto;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text-primary);
  font-family: var(--font-family-mono);
  font-size: 12px;
  line-height: 1.65;
}

@media (max-width: 720px) {
  .prompt-ref-workspace {
    grid-template-columns: 1fr;
  }

  .prompt-ref-scope small {
    margin-left: 0;
  }
}
</style>
