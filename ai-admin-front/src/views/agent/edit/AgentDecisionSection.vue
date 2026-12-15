<template>
  <AgentSplit v-show="activeConfigSection === 'decision'" id="agent-config-decision">
    <template #left>
      <WorkbenchPanel title="模型与决策" density="compact">
        <template #actions>
          <el-button link :icon="Setting" @click="advancedSettingsVisible = true">高级设置</el-button>
        </template>
        <el-form-item label="默认模型">
          <el-select
            v-model="supervisor.modelInstanceId"
            clearable
            filterable
            class="supervisor-inline-control"
            placeholder="发布前必选"
            :loading="llmModelInstancesLoading"
            @visible-change="handleModelSelectVisible"
          >
            <el-option
              v-for="item in llmModelInstances"
              :key="item.id"
              :label="`${item.name} (${item.modelName})`"
              :value="item.id"
            />
            <template #empty>
              <ModelSelectEmptyState
                model-type="LLM"
                :option-count="llmModelInstances.length"
                :loading="llmModelInstancesLoading"
                :load-error="llmModelInstancesLoadError"
                @retry="loadModelInstances"
              />
            </template>
          </el-select>
        </el-form-item>
        <div class="limits">
          <el-form-item label="权限与风险策略" class="wide">
            <el-select v-model="supervisor.policyProfile">
              <el-option label="标准策略" value="STANDARD" />
              <el-option label="严格策略" value="STRICT" />
              <el-option label="研发模式（放宽租户与权限检查）" value="DEV_ALLOW_ALL" />
            </el-select>
          </el-form-item>
          <h3 class="wide">运行限制</h3>
          <el-form-item label="最多执行步骤">
            <el-input-number controls-position="right" v-model="supervisor.maxPlanSteps" :min="1" :max="20" />
          </el-form-item>
          <el-form-item label="最多调用 Workflow">
            <el-input-number controls-position="right" v-model="supervisor.maxWorkflowCalls" :min="1" :max="20" />
          </el-form-item>
          <el-form-item label="最多重新规划">
            <el-input-number controls-position="right" v-model="supervisor.maxReplans" :min="0" :max="10" />
          </el-form-item>
          <el-form-item label="总超时（秒）">
            <el-input-number controls-position="right" v-model="totalTimeoutSeconds" :min="10" :max="600" />
          </el-form-item>
        </div>
        <div class="parallel">
          <span>并行执行只读 Workflow</span>
          <el-switch v-model="supervisor.parallelReadOnly" aria-label="并行执行只读 Workflow" />
        </div>
      </WorkbenchPanel>
    </template>
    <WorkbenchPanel class="instructions" title="工作要求" density="compact">
      <template #actions>
        <AgentPromptLibrary
          :disabled="isPromptReadOnly"
          target-hint="工作要求（当前光标位置）"
          @before-open="captureInlineSelection"
          @insert="insertInlinePromptReference"
          @copy="supervisor.systemPrompt = [supervisor.systemPrompt, $event].filter(Boolean).join('\n\n')"
        />
        <el-button :icon="FullScreen" link aria-label="放大编辑工作要求" @click="openSystemPromptEditor" />
      </template>
      <div class="prompt">
        <textarea
          ref="inlinePromptTextareaRef"
          v-model="supervisor.systemPrompt"
          aria-label="工作要求"
          placeholder="说明助手的职责、处理规则和操作边界"
          @focus="rememberInlineSelection"
          @click="rememberInlineSelection"
          @keyup="rememberInlineSelection"
          @select="rememberInlineSelection"
        />
        <footer><span>Markdown · 支持 &#123;&#123;prompt:key@v2&#125;&#125; 引用</span><span>{{ supervisor.systemPrompt?.length || 0 }} 字</span></footer>
      </div>
    </WorkbenchPanel>
  </AgentSplit>

  <AppDialog
    v-model="systemPromptDialogVisible"
    title="编辑 Agent 的工作要求"
    description="说明它的职责、判断规则、可调用范围和回答边界。"
    width="760px"
    append-to-body
    destroy-on-close
  >
    <div class="system-prompt-dialog-toolbar">
      <span>支持同项目提示词引用（固定版本 <code>&#123;&#123;prompt:key@v2&#125;&#125;</code> 或跟随生产 <code>&#123;&#123;prompt:key@production&#125;&#125;</code>）</span>
      <AgentPromptLibrary
        :disabled="isPromptReadOnly"
        target-hint="工作要求草稿（当前光标位置）"
        @before-open="captureDialogSelection"
        @insert="insertDialogPromptReference"
        @copy="systemPromptDraft = [systemPromptDraft, $event].filter(Boolean).join('\n\n')"
      />
    </div>
    <el-input
      ref="dialogPromptInputRef"
      v-model="systemPromptDraft"
      type="textarea"
      :rows="18"
      class="system-prompt-editor"
      placeholder="例如：你是企业业务助手。先理解用户要解决的问题，再选择合适的 Workflow；没有可用流程时，直接说明限制。"
      @focus="rememberDialogSelection"
    />
    <template #footer>
      <LiquidGlassButton @click="systemPromptDialogVisible = false">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" @click="applySystemPromptDraft">保存工作要求</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import type { InputInstance } from 'element-plus'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import AgentSplit from './AgentSplit.vue'
import AgentPromptLibrary from './AgentPromptLibrary.vue'
import { FullScreen, Setting } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import type { PromptReferenceSelection } from '@/components/prompt/PromptReferencePicker.vue'
import { insertSnippetAtSelection } from '@/utils/promptReference'
import { useAgentEditorContext } from './useAgentEditor'

const {
  advancedSettingsVisible,
  systemPromptDialogVisible,
  systemPromptDraft,
  totalTimeoutSeconds,
  activeConfigSection,
  llmModelInstances,
  llmModelInstancesLoading,
  llmModelInstancesLoadError,
  supervisor,
  canWriteAgent,
  openSystemPromptEditor,
  applySystemPromptDraft,
  loadModelInstances,
  handleModelSelectVisible,
} = useAgentEditorContext()

interface SelectionSnapshot {
  start: number
  end: number
}

const isPromptReadOnly = computed(() => canWriteAgent !== undefined && !canWriteAgent.value)
const inlinePromptTextareaRef = ref<HTMLTextAreaElement | null>(null)
const inlinePromptSelection = ref<SelectionSnapshot | null>(null)
const inlinePromptTouched = ref(false)

const dialogPromptInputRef = ref<InputInstance | null>(null)
const dialogPromptTextareaRef = ref<HTMLTextAreaElement | null>(null)
const dialogPromptSelection = ref<SelectionSnapshot | null>(null)
const dialogPromptTouched = ref(false)

function readTextareaSelection(el: HTMLTextAreaElement | null | undefined): SelectionSnapshot | null {
  if (!el || !el.isConnected) return null
  if (typeof el.selectionStart !== 'number' || typeof el.selectionEnd !== 'number') return null
  return { start: el.selectionStart, end: el.selectionEnd }
}

function rememberInlineSelection() {
  inlinePromptTouched.value = true
  const snap = readTextareaSelection(inlinePromptTextareaRef.value)
  if (snap) inlinePromptSelection.value = snap
}

function captureInlineSelection() {
  if (!inlinePromptTouched.value) {
    inlinePromptSelection.value = null
    return
  }
  const snap = readTextareaSelection(inlinePromptTextareaRef.value)
  if (snap) inlinePromptSelection.value = snap
}

async function insertInlinePromptReference(selection: PromptReferenceSelection) {
  if (isPromptReadOnly.value) return
  const current = supervisor.systemPrompt || ''
  const live = inlinePromptTouched.value ? readTextareaSelection(inlinePromptTextareaRef.value) : null
  const snap = inlinePromptSelection.value ?? live
  const { text, caret } = insertSnippetAtSelection(
    current,
    selection.token,
    snap ? snap.start : current.length,
    snap ? snap.end : current.length,
  )
  supervisor.systemPrompt = text
  inlinePromptSelection.value = { start: caret, end: caret }
  inlinePromptTouched.value = true
  await nextTick()
  const el = inlinePromptTextareaRef.value
  if (el?.isConnected) {
    el.focus()
    el.setSelectionRange(caret, caret)
  }
}

function resolveDialogTextarea(): HTMLTextAreaElement | null {
  if (dialogPromptTextareaRef.value?.isConnected) return dialogPromptTextareaRef.value
  const exposed = dialogPromptInputRef.value?.textarea
  return exposed?.isConnected ? exposed : null
}

function rememberDialogSelection(event?: FocusEvent) {
  dialogPromptTouched.value = true
  if (event?.target instanceof HTMLTextAreaElement) {
    dialogPromptTextareaRef.value = event.target
  }
  const snap = readTextareaSelection(resolveDialogTextarea())
  if (snap) dialogPromptSelection.value = snap
}

function captureDialogSelection() {
  if (!dialogPromptTouched.value) {
    dialogPromptSelection.value = null
    return
  }
  const snap = readTextareaSelection(resolveDialogTextarea())
  if (snap) dialogPromptSelection.value = snap
}

async function insertDialogPromptReference(selection: PromptReferenceSelection) {
  if (isPromptReadOnly.value) return
  const current = systemPromptDraft.value || ''
  const el = resolveDialogTextarea()
  const live = dialogPromptTouched.value ? readTextareaSelection(el) : null
  const snap = dialogPromptSelection.value ?? live
  const { text, caret } = insertSnippetAtSelection(
    current,
    selection.token,
    snap ? snap.start : current.length,
    snap ? snap.end : current.length,
  )
  systemPromptDraft.value = text
  dialogPromptSelection.value = { start: caret, end: caret }
  dialogPromptTouched.value = true
  await nextTick()
  const targetEl = resolveDialogTextarea()
  if (targetEl?.isConnected) {
    targetEl.focus()
    targetEl.setSelectionRange(caret, caret)
  }
}

watch(systemPromptDialogVisible, (open) => {
  if (!open) {
    dialogPromptTextareaRef.value = null
    dialogPromptSelection.value = null
    dialogPromptTouched.value = false
  }
})
</script>

<style scoped lang="scss">
.limits {
  display:grid;
  grid-template-columns:repeat(2,minmax(0,1fr));
  column-gap:14px;
  :deep(.el-input-number) { width:100%; }
  :deep(.el-input-number .el-input__inner) { text-align:left; }
  .wide { grid-column:1/-1; }
  h3 { font-size:14px; margin:6px 0 18px; border-top:1px solid var(--border-divider); padding-top:18px; }
}
.parallel, footer { display:flex; align-items:center; justify-content:space-between; gap:6px; }
.parallel { border-top:1px solid var(--border-divider); padding-top:14px; font-size:14px; font-weight:600; }
.instructions :deep(.workbench-panel__body) { display:flex; flex:1; min-height:260px; }
.prompt {
  display:flex; flex:1; flex-direction:column; border-radius:12px;
  background:var(--surface-solid-control); border:1px solid var(--border-divider);
  &:focus-within { border-color:var(--brand-active); }
  textarea { flex:1; width:100%; box-sizing:border-box; padding:20px; resize:none; outline:none; border:0; background:transparent; color:var(--text-primary); font:inherit; font-size:15px; line-height:1.95; }
  footer { border-top:1px solid var(--border-divider); color:var(--text-muted); font-size:12px; padding:10px 16px; }
}
.system-prompt-dialog-toolbar {
  display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:8px;
  margin-bottom:10px; color:var(--text-muted); font-size:12px;
  code { font-family:var(--font-family-mono); color:var(--text-secondary); }
}
@container (max-width:290px) { .limits { grid-template-columns:1fr; } }
</style>
