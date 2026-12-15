<template>
  <AppDialog
    :model-value="modelValue"
    title="环境变量与对话变量"
    width="660px"
    @update:model-value="emit('update:modelValue', $event)"
    @open="reset"
  >
    <div class="vars-tabs" role="tablist" aria-label="变量类型">
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'env'"
        :class="['vars-tab', { 'is-active': activeTab === 'env' }]"
        @click="activeTab = 'env'"
      >
        环境变量 (env)
      </button>
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'conversation'"
        :class="['vars-tab', { 'is-active': activeTab === 'conversation' }]"
        data-testid="tab-conversation-vars"
        @click="activeTab = 'conversation'"
      >
        对话变量 (conversation)
        <span v-if="convRows.length" class="vars-tab__count">{{ convRows.length }}</span>
      </button>
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'reducers'"
        :class="['vars-tab', { 'is-active': activeTab === 'reducers' }]"
        data-testid="tab-state-reducers"
        @click="activeTab = 'reducers'"
      >
        状态归约 (reducers)
        <span v-if="reducerRows.length" class="vars-tab__count">{{ reducerRows.length }}</span>
      </button>
    </div>

    <template v-if="activeTab === 'env'">
      <p class="env-hint">
        工作流级常量，节点里用 <code>env.名称</code> 或 <code v-pre>{{ env.名称 }}</code> 引用，例如默认仓库、审批金额上限。
        密码、密钥不要放这里，请用「Workflow 凭据」。
      </p>
      <div v-for="(row, index) in rows" :key="index" class="env-row">
        <el-input v-model="row.name" placeholder="名称，如 warehouse" :disabled="readOnly" />
        <el-input v-model="row.value" placeholder="值" :disabled="readOnly" />
        <el-button v-if="!readOnly" text type="danger" @click="rows.splice(index, 1)">删除</el-button>
      </div>
      <div v-if="!rows.length" class="env-empty">还没有环境变量。</div>
    </template>

    <template v-else-if="activeTab === 'conversation'">
      <p class="env-hint">
        多轮对话状态变量，跨轮次按 <code>conversationId</code> 自动持久化；节点中用 <code>conversation.名称</code>
        读取，并在「变量赋值」节点中写入 <code>conversation.名称</code> 更新。
      </p>
      <div v-for="(row, index) in convRows" :key="index" class="conv-row">
        <el-input v-model="row.name" placeholder="名称，如 turnCount" :disabled="readOnly" />
        <el-select v-model="row.type" :disabled="readOnly" aria-label="变量类型">
          <el-option label="文本 (string)" value="string" />
          <el-option label="整数 (integer)" value="integer" />
          <el-option label="数字 (number)" value="number" />
          <el-option label="布尔 (boolean)" value="boolean" />
          <el-option label="数组 (array)" value="array" />
          <el-option label="对象 (object)" value="object" />
        </el-select>
        <el-input v-model="row.defaultText" placeholder="默认值（可选）" :disabled="readOnly" />
        <el-input v-model="row.description" placeholder="说明（可选）" :disabled="readOnly" />
        <el-button v-if="!readOnly" text type="danger" @click="convRows.splice(index, 1)">删除</el-button>
      </div>
      <div v-if="!convRows.length" class="env-empty">还没有对话变量。</div>
    </template>

    <template v-else>
      <p class="env-hint">
        并发分支、动态集合扇出（<code>DYNAMIC_MAP</code>）或受控回边循环写回同一业务变量（如 <code>var.tags</code>）时的字段归约策略，保存在 <code>stateSchema.reducers</code>。
      </p>
      <div v-for="(row, index) in reducerRows" :key="index" class="env-row">
        <el-input v-model="row.field" placeholder="业务变量名，如 tags / messages" :disabled="readOnly" />
        <el-select v-model="row.strategy" :disabled="readOnly" aria-label="归约策略">
          <el-option label="列表追加 (append)" value="append" />
          <el-option label="消息按 ID 归并 (add_messages)" value="add_messages" />
          <el-option label="数值累加 (sum)" value="sum" />
          <el-option label="取最小值 (min)" value="min" />
          <el-option label="取最大值 (max)" value="max" />
          <el-option label="字典浅合并 (merge_dict)" value="merge_dict" />
          <el-option label="字典深合并 (deep_merge)" value="deep_merge" />
          <el-option label="列表拼接 (concat_list)" value="concat_list" />
          <el-option label="后写覆盖 (last_value)" value="last_value" />
        </el-select>
        <el-button v-if="!readOnly" text type="danger" @click="reducerRows.splice(index, 1)">删除</el-button>
      </div>
      <div v-if="!reducerRows.length" class="env-empty">还没有状态归约策略（默认后写入覆盖）。</div>
    </template>

    <div v-if="error" class="env-error">{{ error }}</div>
    <template #footer>
      <el-button v-if="!readOnly" @click="addRow">添加</el-button>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button v-if="!readOnly" type="primary" @click="apply">确定</el-button>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import { ref } from 'vue'
import type { WorkflowConversationVariable } from '@/types/agent'

const props = defineProps<{
  modelValue: boolean
  env: Record<string, string>
  conversationVariables?: WorkflowConversationVariable[]
  stateReducers?: Record<string, string>
  readOnly?: boolean
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  apply: [env: Record<string, string>]
  applyConversationVariables: [variables: WorkflowConversationVariable[]]
  applyStateReducers: [reducers: Record<string, string>]
}>()

const NAME = /^[A-Za-z_][A-Za-z0-9_]{0,63}$/
const SECRET_HINT = /(password|passwd|secret|token|api[_-]?key|密码|密钥)/i
const RESERVED = new Set([
  'input', 'message', 'params', 'sys', 'env', 'conversation', 'var',
  'nodeOutput', 'lastOutput', 'previousOutput', 'route', 'lastRoute',
])

const activeTab = ref<'env' | 'conversation' | 'reducers'>('env')
const rows = ref<Array<{ name: string; value: string }>>([])
const convRows = ref<Array<{
  name: string
  type: WorkflowConversationVariable['type']
  defaultText: string
  description: string
}>>([])
const reducerRows = ref<Array<{ field: string; strategy: string }>>([])
const error = ref('')

function formatDefaultValue(value: unknown): string {
  if (value === undefined || value === null) return ''
  if (typeof value === 'string') return value
  try {
    return JSON.stringify(value)
  } catch {
    return String(value)
  }
}

function parseDefaultValue(raw: string, type: WorkflowConversationVariable['type']): unknown {
  const trimmed = raw.trim()
  if (!trimmed) {
    if (type === 'integer' || type === 'number') return 0
    if (type === 'boolean') return false
    if (type === 'array') return []
    if (type === 'object') return {}
    return ''
  }
  if (type === 'integer') {
    const n = Number.parseInt(trimmed, 10)
    if (Number.isNaN(n)) throw new Error(`「${trimmed}」不是合法整数`)
    return n
  }
  if (type === 'number') {
    const n = Number(trimmed)
    if (Number.isNaN(n)) throw new Error(`「${trimmed}」不是合法数字`)
    return n
  }
  if (type === 'boolean') return trimmed.toLowerCase() === 'true'
  if (type === 'array' || type === 'object') {
    const parsed = JSON.parse(trimmed)
    if (type === 'array' && !Array.isArray(parsed)) throw new Error('数组默认值必须是 JSON 数组')
    if (type === 'object' && (!parsed || typeof parsed !== 'object' || Array.isArray(parsed))) {
      throw new Error('对象默认值必须是 JSON 对象')
    }
    return parsed
  }
  return raw
}

function reset() {
  activeTab.value = 'env'
  rows.value = Object.entries(props.env || {}).map(([name, value]) => ({ name, value: String(value ?? '') }))
  convRows.value = (props.conversationVariables || []).map((item) => ({
    name: item.name || '',
    type: item.type || 'string',
    defaultText: formatDefaultValue(item.defaultValue),
    description: item.description || '',
  }))
  reducerRows.value = Object.entries(props.stateReducers || {}).map(([field, strategy]) => ({
    field,
    strategy: String(strategy || 'append'),
  }))
  error.value = ''
}

function addRow() {
  error.value = ''
  if (activeTab.value === 'env') {
    rows.value.push({ name: '', value: '' })
  } else if (activeTab.value === 'conversation') {
    convRows.value.push({ name: '', type: 'string', defaultText: '', description: '' })
  } else {
    reducerRows.value.push({ field: '', strategy: 'append' })
  }
}

function apply() {
  error.value = ''
  const nextEnv: Record<string, string> = {}
  for (const row of rows.value) {
    const name = row.name.trim()
    if (!name && !row.value.trim()) continue
    if (!NAME.test(name)) {
      error.value = `名称「${name || '（空）'}」只能用字母、数字和下划线，且不能以数字开头`
      return
    }
    if (name === 'reachaiTrustedPageDraft') {
      error.value = '受限页面草稿标识由构建功能管理，请勿在环境变量中手动填写'
      return
    }
    if (SECRET_HINT.test(name)) {
      error.value = `「${name}」看起来是密钥，请改用 Workflow 凭据`
      return
    }
    if (name in nextEnv) {
      error.value = `名称「${name}」重复了`
      return
    }
    nextEnv[name] = row.value
  }

  const nextConv: WorkflowConversationVariable[] = []
  const seenConv = new Set<string>()
  for (const row of convRows.value) {
    const name = row.name.trim()
    if (!name && !row.defaultText.trim() && !row.description.trim()) continue
    if (!NAME.test(name) || RESERVED.has(name)) {
      error.value = `对话变量名称「${name || '（空）'}」不合法或使用了保留字`
      return
    }
    if (seenConv.has(name)) {
      error.value = `对话变量「${name}」重复了`
      return
    }
    seenConv.add(name)
    try {
      nextConv.push({
        name,
        type: row.type,
        defaultValue: parseDefaultValue(row.defaultText, row.type),
        ...(row.description.trim() ? { description: row.description.trim() } : {}),
      })
    } catch (e) {
      error.value = `对话变量「${name}」默认值无效：${e instanceof Error ? e.message : String(e)}`
      return
    }
  }

  const nextReducers: Record<string, string> = {}
  for (const row of reducerRows.value) {
    const cleanField = row.field.trim().replace(/^var\./, '')
    if (!cleanField) continue
    if (!NAME.test(cleanField) || RESERVED.has(cleanField)) {
      error.value = `状态归约变量名「${cleanField}」不合法或使用了保留字`
      return
    }
    if (cleanField in nextReducers) {
      error.value = `状态归约变量名「${cleanField}」重复了`
      return
    }
    nextReducers[cleanField] = row.strategy || 'append'
  }

  emit('apply', nextEnv)
  if (props.conversationVariables !== undefined || nextConv.length > 0) {
    emit('applyConversationVariables', nextConv)
  }
  if (props.stateReducers !== undefined || Object.keys(nextReducers).length > 0) {
    emit('applyStateReducers', nextReducers)
  }
  emit('update:modelValue', false)
}
</script>

<style scoped>
.vars-tabs {
  display: inline-flex;
  gap: 6px;
  padding: 3px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: var(--bg-muted, rgba(148, 163, 184, 0.14));
}

.vars-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.vars-tab.is-active {
  background: var(--bg-surface, var(--el-bg-color));
  color: var(--text-primary);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}

.vars-tab__count {
  padding: 0 6px;
  border-radius: 999px;
  font-size: 11px;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.env-hint { margin: 0 0 12px; color: var(--text-muted); font-size: 13px; line-height: 1.6; }
.env-row { display: grid; grid-template-columns: 1fr 1.4fr auto; gap: 8px; margin-bottom: 8px; }
.conv-row { display: grid; grid-template-columns: 1fr 124px 1fr 1fr auto; gap: 8px; margin-bottom: 8px; }
.env-empty { color: var(--text-muted); font-size: 13px; padding: 8px 0; }
.env-error { color: var(--el-color-danger); font-size: 13px; margin-top: 8px; }
</style>
