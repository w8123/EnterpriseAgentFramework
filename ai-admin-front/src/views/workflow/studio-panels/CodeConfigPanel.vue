<template>
  <div class="node-specific-panel">
    <el-form-item v-if="!config.pluginProcess" label="执行方式">
      <el-segmented
        :model-value="managed ? 'MANAGED' : 'CODE'"
        :options="[
          { label: '运行代码', value: 'CODE' },
          { label: '委派分析', value: 'MANAGED', disabled: !managed && !sandboxOpts.isPlatformAdmin.value },
        ]"
        @update:model-value="switchTask"
      />
    </el-form-item>
    <ConfigSection v-if="managed" title="委派分析" description="在项目仓库中提交只读分析任务。提交成功后工作流继续执行，不等待分析完成。">
      <el-form-item label="执行器">
        <el-select :model-value="config.executorProvider" :loading="loadingExecutors" placeholder="选择执行器"
          @update:model-value="write({ executorProvider: $event })">
          <el-option v-for="item in choices" :key="item.provider" :value="item.provider" :disabled="!item.ready"
            :label="[item.provider === 'CODEX' ? 'Codex CLI' : 'OpenCode', item.ready ? item.version : item.reason || '不可用'].filter(Boolean).join(' · ')" />
        </el-select>
        <div v-if="loadFailed" class="hint">执行器列表加载失败。<el-button link @click="loadExecutors">重试</el-button></div>
      </el-form-item>
      <el-form-item label="任务目标">
        <el-input type="textarea" :rows="5" :maxlength="8000" show-word-limit
          :model-value="config.objective" placeholder="例如，检查项目依赖，列出需要升级的组件"
          @update:model-value="write({ objective: $event })" />
      </el-form-item>
      <div class="hint">仅发送上方目标文本，不传递工作流变量。输出为 executionId、status 和 executorProvider。调试和评测时不会提交任务。</div>
    </ConfigSection>
    <ConfigSection v-else title="代码" :description="config.pluginProcess ? '在独立进程中运行插件的 JavaScript 计算工具' : '运行 JavaScript 或 Python，也可用表达式直接拼出输出字段'">
      <div v-if="config.pluginProcess" class="hint">代码已复制到本流程。单次计算最多 1 秒，输入上限 8 KiB，代码上限 12,000 字符。</div>
      <el-form-item v-else label="方式">
        <el-segmented
          v-model="language"
          :options="[
            { label: 'JavaScript', value: 'javascript' },
            { label: 'Python', value: 'python' },
            { label: '表达式', value: 'expression' },
          ]"
        />
      </el-form-item>
      <template v-if="language === 'javascript' || language === 'python'">
        <el-form-item v-if="!config.pluginProcess" label="运行模式">
          <div class="execution-mode-field">
            <el-segmented
              v-model="executionMode"
              data-testid="code-execution-mode"
              :options="executionModeOptions"
            />
            <div
              v-if="!sandboxOpts.isPlatformAdmin.value && executionMode !== 'SANDBOX'"
              class="hint"
              data-testid="code-sandbox-admin-hint"
            >
              独立沙箱动态代码执行需要平台管理员（platform:admin）权限。
            </div>
          </div>
        </el-form-item>

        <el-form-item v-if="executionMode === 'SANDBOX'" label="沙箱环境">
          <SandboxEnvironmentSelect
            :model-value="environmentId"
            :options="sandboxOpts.options.value"
            :loading="sandboxOpts.loading.value"
            :load-error="sandboxOpts.errorMessage.value"
            :can-select="sandboxOpts.canSelect.value"
            :execution-enabled="true"
            :required-languages="[requiredSandboxLanguage]"
            :requires-dynamic-code="true"
            compact
            @update:model-value="onEnvironmentChange"
            @compatibility-change="onSandboxCompatibilityChange"
            @retry="sandboxOpts.reload()"
          />
        </el-form-item>

        <div class="field-table-head">
          <strong>输入变量（inputs.名称）</strong>
          <el-button size="small" type="primary" plain @click="addInputRow">添加输入</el-button>
        </div>
        <div v-for="(row, index) in inputRows" :key="`in-${index}`" class="kv-row">
          <el-input
            :model-value="row.key"
            placeholder="变量名，如 items"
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
        <div v-if="!inputRows.length" class="panel-empty-row">暂未绑定输入变量；代码里可通过 <code>inputs</code> 读取。</div>

        <el-form-item label="代码">
          <template #label>
            <div class="code-label-row">
              <span>{{ language === 'python' ? 'Python 3 代码' : 'JavaScript 代码' }}</span>
              <el-dropdown trigger="click" @command="applySnippet">
                <el-button size="small" text type="primary">插入模板</el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item v-for="item in activeSnippets" :key="item.key" :command="item.key">
                      {{ item.label }}
                    </el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
          <el-input
            :model-value="codeText"
            type="textarea"
            class="code-editor"
            :rows="12"
            spellcheck="false"
            @update:model-value="onCodeInput"
            @keydown.tab.prevent="insertTab"
          />
          <div v-if="executionMode === 'SANDBOX'" class="hint">
            独立沙箱模式下在所选隔离沙箱节点执行 <code>main(inputs)</code> 并返回 JSON 对象（最多 60,000 字符，超时与配额遵循平台沙箱策略）。
          </div>
          <div v-else-if="language === 'python'" class="hint">
            定义 <code>def main(inputs): ...</code>（或按输入变量名声明参数）并返回字典。支持 <code>json/math/re/datetime/collections</code> 等纯计算标准库与 <code>print(...)</code> 调试输出；禁止网络、文件、系统调用与危险内建函数，默认限时 3 秒。
          </div>
          <div v-else class="hint">
            定义 <code>function main(inputs) { ... }</code> 或 <code>const main = (inputs) =&gt; ({ ... })</code> 并返回对象。
            支持 <code>console.log(...)</code> 调试输出。不能访问网络、文件和系统。<span v-if="!config.pluginProcess">默认限时 3 秒。</span>
          </div>
        </el-form-item>

        <div class="field-table-head">
          <strong>输出字段声明</strong>
          <el-button size="small" type="primary" plain @click="addOutputRow">添加输出</el-button>
        </div>
        <div v-for="(row, index) in outputRows" :key="`out-${index}`" class="kv-row">
          <el-input
            :model-value="row.key"
            placeholder="输出字段名，如 total"
            @update:model-value="updateOutputRow(index, { key: String($event || '') })"
          />
          <el-select
            :model-value="row.value || 'string'"
            style="width: 100%"
            @update:model-value="updateOutputRow(index, { value: String($event || 'string') })"
          >
            <el-option v-for="t in OUTPUT_TYPES" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
          <el-button text type="danger" @click="removeOutputRow(index)">删除</el-button>
        </div>
        <div class="hint">返回的对象必须包含上述字段；后续节点用 <code>nodeOutput.{{ nodeId || '节点ID' }}.字段名</code> 引用。</div>

        <el-form-item v-if="executionMode !== 'SANDBOX'" label="运行时限">
          <div class="timeout-row">
            <el-input-number v-model="timeoutSeconds" :min="0.1" :max="config.pluginProcess ? 1 : 10" :step="0.5" :precision="1" />
            <span class="hint-inline">秒</span>
          </div>
        </el-form-item>
      </template>

      <template v-else>
        <div class="field-table-head">
          <strong>输出字段（表达式 / 模板）</strong>
          <el-button size="small" type="primary" plain @click="addOutputRow">添加输出</el-button>
        </div>
        <div v-for="(row, index) in outputRows" :key="`expr-${index}`" class="kv-row">
          <el-input
            :model-value="row.key"
            placeholder="字段名，如 result"
            @update:model-value="updateOutputRow(index, { key: String($event || '') })"
          />
          <StudioVariableSelect
            :model-value="row.value"
            :variable-options="variableOptions"
            placeholder="变量路径或模板，如 lastOutput"
            @update:model-value="updateOutputRow(index, { value: $event })"
          />
          <el-button text type="danger" @click="removeOutputRow(index)">删除</el-button>
        </div>
        <div v-if="!outputRows.length" class="panel-empty-row">表达式模式至少需要 1 个输出字段。</div>
      </template>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import { controlRequest } from '@/api/request'
import StudioVariableSelect from './StudioVariableSelect.vue'
import SandboxEnvironmentSelect from '@/components/sandbox/SandboxEnvironmentSelect.vue'
import { computed, ref, watch } from 'vue'
import type { CanvasNodeData, CodeExecutionMode, CodeNodeConfig, StudioVariableOption } from '@/types/studio'
import { DEFAULT_CODE_TEMPLATE, DEFAULT_PYTHON_CODE_TEMPLATE } from '@/utils/studio/defaults'
import { useSandboxOptions } from '@/composables/useSandboxOptions'
import type { SandboxSelectionEvaluation } from '@/utils/sandboxConsumer'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  variableOptions?: Array<string | StudioVariableOption>
}>()

const emit = defineEmits<{
  validationChange: [payload: { nodeId?: string; valid: boolean; message?: string }]
}>()

const sandboxOpts = useSandboxOptions({ immediate: false })
const sandboxEvaluation = ref<SandboxSelectionEvaluation | null>(null)

const OUTPUT_TYPES = [
  { label: '文本 (string)', value: 'string' },
  { label: '数字 (number)', value: 'number' },
  { label: '布尔 (boolean)', value: 'boolean' },
  { label: '对象 (object)', value: 'object' },
  { label: '数组 (array)', value: 'array' },
  { label: '任意 (any)', value: 'any' },
]

const CODE_SNIPPETS: Array<{ key: string; label: string; inputs: Record<string, string>; outputs: Record<string, string>; code: string }> = [
  {
    key: 'clean',
    label: '文本清洗与统计',
    inputs: { text: 'lastOutput' },
    outputs: { result: 'string', length: 'number' },
    code: DEFAULT_CODE_TEMPLATE,
  },
  {
    key: 'sum',
    label: '数组求和与均值',
    inputs: { items: 'var.items' },
    outputs: { total: 'number', count: 'number', average: 'number' },
    code: `function main(inputs) {
  const list = Array.isArray(inputs.items) ? inputs.items : []
  const total = list.reduce((acc, item) => acc + Number(item?.amount ?? item ?? 0), 0)
  return {
    total,
    count: list.length,
    average: list.length ? Number((total / list.length).toFixed(2)) : 0,
  }
}`,
  },
  {
    key: 'json_parse',
    label: 'JSON 解析与提取',
    inputs: { raw: 'lastOutput' },
    outputs: { ok: 'boolean', data: 'object' },
    code: `function main(inputs) {
  try {
    const data = typeof inputs.raw === 'string' ? JSON.parse(inputs.raw) : (inputs.raw || {})
    return { ok: true, data }
  } catch (e) {
    console.warn('JSON parse failed:', e.message)
    return { ok: false, data: {} }
  }
}`,
  },
  {
    key: 'format_date',
    label: '日期编号格式化',
    inputs: { prefix: 'SO', seq: '1' },
    outputs: { code: 'string' },
    code: `function main(inputs) {
  const now = new Date()
  const y = now.getFullYear()
  const m = String(now.getMonth() + 1).padStart(2, '0')
  const d = String(now.getDate()).padStart(2, '0')
  const seq = String(inputs.seq || 1).padStart(4, '0')
  return { code: \`\${inputs.prefix || 'NO'}-\${y}\${m}\${d}-\${seq}\` }
}`,
  },
]

const PYTHON_SNIPPETS: Array<{ key: string; label: string; inputs: Record<string, string>; outputs: Record<string, string>; code: string }> = [
  {
    key: 'py_clean',
    label: '文本清洗与统计',
    inputs: { text: 'lastOutput' },
    outputs: { result: 'string', length: 'number' },
    code: DEFAULT_PYTHON_CODE_TEMPLATE,
  },
  {
    key: 'py_sum',
    label: '列表汇总与均值',
    inputs: { items: 'var.items' },
    outputs: { total: 'number', count: 'number', average: 'number' },
    code: `def main(inputs):
  items = inputs.get("items") or []
  vals = [float(x.get("amount", 0) if isinstance(x, dict) else x) for x in items]
  total = sum(vals)
  count = len(vals)
  return {
    "total": round(total, 2),
    "count": count,
    "average": round(total / count, 2) if count else 0,
  }`,
  },
  {
    key: 'py_regex',
    label: '正则批量提取',
    inputs: { text: 'lastOutput' },
    outputs: { matches: 'array', count: 'number' },
    code: `import re

def main(inputs):
  text = str(inputs.get("text") or "")
  matches = re.findall(r"[A-Z]{2,}-\\d+", text)
  return {"matches": matches, "count": len(matches)}`,
  },
]

const FALLBACK: CodeNodeConfig = { language: 'expression', code: '', outputs: { result: 'lastOutput' } }

/** Read-only view; opening the panel never writes into the node. */
const config = computed<CodeNodeConfig>(() => props.data.codeConfig || FALLBACK)

function write(patch: Partial<CodeNodeConfig>) {
  props.data.codeConfig = { ...config.value, ...patch }
}

interface ExecutorOption { provider: string; ready: boolean; reason?: string; version?: string }
const managed = computed(() => config.value.executionMode === 'MANAGED')
const loadingExecutors = ref(false)
const loadFailed = ref(false)
const choices = ref<ExecutorOption[]>([])
const scriptDraft = ref<CodeNodeConfig>()
const taskDraft = ref<CodeNodeConfig>()
async function loadExecutors() {
  loadingExecutors.value = true
  loadFailed.value = false
  try {
    const body = await controlRequest.get<{ providers: ExecutorOption[] }>('/api/sandbox/executor-options')
    choices.value = body.data.providers.filter((it) => ['CODEX', 'OPENCODE'].includes(it.provider))
  } catch {
    loadFailed.value = true
    choices.value = []
  } finally {
    loadingExecutors.value = false
  }
}
watch(managed, (active) => { if (active) void loadExecutors() }, { immediate: true })
watch(() => props.nodeId, () => { scriptDraft.value = undefined; taskDraft.value = undefined })
function switchTask(mode: string | number | boolean) {
  if (mode === 'MANAGED' && !managed.value && sandboxOpts.isPlatformAdmin.value) {
    scriptDraft.value = config.value
    props.data.codeConfig = taskDraft.value || {
      language: 'javascript', executionMode: 'MANAGED', objective: '', executorProvider: '',
      outputs: { executionId: 'string', status: 'string', executorProvider: 'string' },
    }
  } else if (mode === 'CODE' && managed.value) {
    taskDraft.value = config.value
    props.data.codeConfig = scriptDraft.value || { ...FALLBACK }
  }
}

const savedJsDraft = ref<{ code: string; inputs: Record<string, string>; outputs: Record<string, string> } | null>(null)
const savedPyDraft = ref<{ code: string; inputs: Record<string, string>; outputs: Record<string, string> } | null>(null)
const savedExprDraft = ref<Record<string, string> | null>(null)

const language = computed({
  get: (): CodeNodeConfig['language'] => {
    if (config.value.language === 'javascript') return 'javascript'
    if (config.value.language === 'python') return 'python'
    return 'expression'
  },
  set: (value: CodeNodeConfig['language']) => {
    const prev = config.value.language
    if (prev === 'javascript') {
      savedJsDraft.value = { code: config.value.code || '', inputs: { ...(config.value.inputs || {}) }, outputs: { ...(config.value.outputs || {}) } }
    } else if (prev === 'python') {
      savedPyDraft.value = { code: config.value.code || '', inputs: { ...(config.value.inputs || {}) }, outputs: { ...(config.value.outputs || {}) } }
    } else {
      savedExprDraft.value = { ...(config.value.outputs || {}) }
    }

    if (value === 'javascript') {
      const draft = savedJsDraft.value
      const code = draft?.code || DEFAULT_CODE_TEMPLATE
      const inputs = draft?.inputs || (config.value.inputs && Object.keys(config.value.inputs).length ? config.value.inputs : { text: 'lastOutput' })
      const outputs = draft?.outputs || { result: 'string', length: 'number' }
      write({ language: 'javascript', code, inputs, outputs })
    } else if (value === 'python') {
      const draft = savedPyDraft.value
      const code = draft?.code || DEFAULT_PYTHON_CODE_TEMPLATE
      const inputs = draft?.inputs || (config.value.inputs && Object.keys(config.value.inputs).length ? config.value.inputs : { text: 'lastOutput' })
      const outputs = draft?.outputs || { result: 'string', length: 'number' }
      write({ language: 'python', code, inputs, outputs })
    } else {
      write({
        language: 'expression',
        inputs: undefined,
        timeoutMs: undefined,
        executionMode: undefined,
        environmentId: undefined,
        outputs: savedExprDraft.value && Object.keys(savedExprDraft.value).length
          ? savedExprDraft.value
          : { result: 'lastOutput' },
      })
    }
  },
})

const isScriptedLanguage = computed(() => language.value === 'javascript' || language.value === 'python')

const executionMode = computed<CodeExecutionMode>({
  get: () => (config.value.executionMode === 'SANDBOX' ? 'SANDBOX' : 'LIGHT'),
  set: (next: CodeExecutionMode) => {
    const mode: CodeExecutionMode = next === 'SANDBOX' ? 'SANDBOX' : 'LIGHT'
    write({
      executionMode: mode,
      environmentId: mode === 'SANDBOX' ? (config.value.environmentId || '').trim() : '',
      ...(mode === 'SANDBOX' ? { timeoutMs: undefined } : {}),
    })
  },
})

const environmentId = computed(() => String(config.value.environmentId || '').trim())

const requiredSandboxLanguage = computed(() => (language.value === 'python' ? 'python' : 'node'))

const executionModeOptions = computed(() => [
  { label: '轻量沙箱', value: 'LIGHT' },
  {
    label: '独立沙箱',
    value: 'SANDBOX',
    disabled: !sandboxOpts.isPlatformAdmin.value && executionMode.value !== 'SANDBOX',
  },
])

function onEnvironmentChange(nextEnvId: string) {
  write({ environmentId: String(nextEnvId || '').trim() })
}

function onSandboxCompatibilityChange(evaluation: SandboxSelectionEvaluation) {
  sandboxEvaluation.value = evaluation
  syncSandboxValidation()
}

function syncSandboxValidation() {
  if (!props.nodeId) return
  if (isScriptedLanguage.value && executionMode.value === 'SANDBOX' && sandboxEvaluation.value?.blocking) {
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
  () => isScriptedLanguage.value && executionMode.value === 'SANDBOX',
  (active) => {
    if (active && !sandboxOpts.options.value && !sandboxOpts.loading.value) {
      void sandboxOpts.reload()
    }
    if (!active) {
      sandboxEvaluation.value = null
    }
    syncSandboxValidation()
  },
  { immediate: true },
)

const activeSnippets = computed(() => (language.value === 'python' ? PYTHON_SNIPPETS : CODE_SNIPPETS))

interface KvRow {
  key: string
  value: string
}

const inputRows = ref<KvRow[]>([])
const outputRows = ref<KvRow[]>([])
const codeText = ref('')

function toRows(record?: Record<string, string>): KvRow[] {
  return Object.entries(record || {}).map(([key, value]) => ({ key, value: value == null ? '' : String(value) }))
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
    codeText.value = config.value.code || ''
    if (JSON.stringify(toRecord(inputRows.value)) !== JSON.stringify(config.value.inputs || {})) {
      inputRows.value = toRows(config.value.inputs)
    }
    if (JSON.stringify(toRecord(outputRows.value)) !== JSON.stringify(config.value.outputs || {})) {
      outputRows.value = toRows(config.value.outputs)
    }
  },
  { immediate: true, deep: true },
)

function onCodeInput(val: string) {
  codeText.value = val
  write({ code: val })
}

function insertTab(event: KeyboardEvent) {
  const target = event.target as HTMLTextAreaElement | null
  if (!target) return
  const start = target.selectionStart ?? codeText.value.length
  const end = target.selectionEnd ?? codeText.value.length
  const next = `${codeText.value.slice(0, start)}  ${codeText.value.slice(end)}`
  onCodeInput(next)
  requestAnimationFrame(() => {
    target.selectionStart = target.selectionEnd = start + 2
  })
}

function applySnippet(key: string) {
  const found = activeSnippets.value.find((item) => item.key === key)
  if (!found) return
  write({
    language: language.value === 'python' ? 'python' : 'javascript',
    code: found.code,
    inputs: { ...found.inputs },
    outputs: { ...found.outputs },
  })
}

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

function addOutputRow() {
  const defaultVal = (language.value === 'javascript' || language.value === 'python') ? 'string' : 'lastOutput'
  outputRows.value = [...outputRows.value, { key: `field${outputRows.value.length + 1}`, value: defaultVal }]
  write({ outputs: toRecord(outputRows.value) })
}

function updateOutputRow(index: number, patch: Partial<KvRow>) {
  outputRows.value = outputRows.value.map((row, i) => (i === index ? { ...row, ...patch } : row))
  write({ outputs: toRecord(outputRows.value) })
}

function removeOutputRow(index: number) {
  outputRows.value = outputRows.value.filter((_, i) => i !== index)
  write({ outputs: toRecord(outputRows.value) })
}

const timeoutSeconds = computed({
  get: () => (config.value.timeoutMs || (config.value.pluginProcess ? 1000 : 3000)) / 1000,
  set: (value: number | undefined) => {
    const plugin = config.value.pluginProcess
    const ms = Math.round(Math.max(0.1, Math.min(plugin ? 1 : 10, value || (plugin ? 1 : 3))) * 1000)
    if (ms !== (config.value.timeoutMs || (plugin ? 1000 : 3000))) write({ timeoutMs: ms === 3000 ? undefined : ms })
  },
})
</script>

<style scoped lang="scss">
.execution-mode-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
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

.code-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 8px;
}

.timeout-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.hint-inline {
  color: var(--text-muted);
  font-size: 12px;
}

.code-editor :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.55;
  tab-size: 2;
}
</style>
