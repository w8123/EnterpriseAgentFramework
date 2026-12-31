<template>
  <div class="node-specific-panel">
    <LiquidGlassNotice
      v-if="sourceError"
      :title="sourceError"
      type="error"
      class="panel-alert"
      data-testid="variable-assign-config-error"
      source="backdrop"
    />
    <ConfigSection v-else title="赋值规则" description="设置目标变量与取值来源">
      <LiquidGlassNotice
        title="var.变量名 用于本次运行，conversation.变量名 可跨轮次使用。简单赋值读取节点开始时的值。有序操作逐项读取上一步结果，全部成功后一起写入。"
        type="info"
        class="panel-alert"
        source="backdrop"
      />
      <LiquidGlassNotice
        v-if="editError"
        :title="editError"
        type="error"
        class="panel-alert"
        data-testid="variable-assign-json-error"
        source="backdrop"
      />
      <div class="field-table-head">
        <strong>赋值项</strong>
        <el-button size="small" type="primary" plain @click="addAssignment">添加赋值</el-button>
      </div>
      <div v-for="(item, index) in rows" :key="index" class="assign-row">
        <el-input v-model="item.target" placeholder="目标，如 customer_id、var.order.status 或 conversation.turnCount" @change="sync" />
        <el-select v-model="item.valueKind" style="width: 132px" :disabled="item.operator === 'clear'" @change="onKindChange(item)">
          <el-option label="表达式/模板" value="expression" />
          <el-option label="数字" value="number" />
          <el-option label="布尔值" value="boolean" />
          <el-option label="对象 / 数组" value="json" />
          <el-option label="空值 null" value="null" />
        </el-select>
        <template v-if="item.operator === 'clear'">
          <el-tag type="info">清空目标变量</el-tag>
        </template>
        <template v-else-if="item.valueKind === 'expression'">
          <el-select
            v-model="item.textValue"
            filterable
            :fit-input-width="true"
            popper-class="workflow-variable-assign-options"
            allow-create
            default-first-option
            placeholder="表达式/模板字符串，如 input 或 {{ params.q }}"
            @change="sync"
          >
            <el-option
              v-for="option in normalizedVariableOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </template>
        <template v-else-if="item.valueKind === 'number'">
          <el-input-number v-model="item.numberValue" controls-position="right" @change="sync" />
        </template>
        <template v-else-if="item.valueKind === 'boolean'">
          <el-switch v-model="item.boolValue" @change="sync" />
        </template>
        <template v-else-if="item.valueKind === 'json'">
          <el-input
            v-model="item.jsonText"
            type="textarea"
            :rows="2"
            placeholder='例如 {"a":1} 或 [1,true]'
            @change="sync"
          />
        </template>
        <template v-else>
          <el-tag type="info">null</el-tag>
        </template>
        <el-select
          v-model="item.operator"
          style="width: 108px"
          aria-label="赋值操作"
          @change="onOperatorChange(item)"
        >
          <el-option
            v-for="op in VARIABLE_ASSIGN_OPERATORS"
            :key="op.value"
            :label="op.label"
            :value="op.value"
          />
        </el-select>
        <el-button text type="danger" @click="removeAssignment(index)">删除</el-button>
      </div>
      <div v-if="!rows.length" class="panel-empty-row">至少配置一条赋值。</div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import { computed, ref, watch } from 'vue'
import type { CanvasNodeData, StudioVariableOption, VariableAssignOperator } from '@/types/studio'
import { variableAssignmentFields } from '@/utils/studio/fromGraphNode'
import {
  buildAssignmentsFromRows,
  VARIABLE_ASSIGN_OPERATORS,
  type VariableAssignRow,
  type VariableAssignValueKind,
} from './variableAssignValue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
  nodeId?: string
}>()

const emit = defineEmits<{
  (e: 'validation-change', payload: { nodeId?: string; valid: boolean; message?: string }): void
}>()

const rows = ref<VariableAssignRow[]>([])
const sourceError = ref('')
const editError = ref('')

const normalizedVariableOptions = computed(() => {
  const options = props.variableOptions || []
  return options
    .map((item) => (typeof item === 'string' ? { value: item, label: item } : item))
    .filter((item) => Boolean(item.value))
})

function detectKind(value: unknown): VariableAssignValueKind {
  if (value === null) return 'null'
  if (typeof value === 'number') return 'number'
  if (typeof value === 'boolean') return 'boolean'
  if (typeof value === 'object') return 'json'
  return 'expression'
}

function toRow(target: string, value: unknown, operator: VariableAssignOperator = 'set'): VariableAssignRow {
  const kind = detectKind(value)
  return {
    target,
    operator,
    valueKind: kind,
    textValue: kind === 'expression' ? String(value ?? '') : '',
    numberValue: kind === 'number' ? Number(value) : undefined,
    boolValue: kind === 'boolean' ? Boolean(value) : false,
    jsonText: kind === 'json' ? JSON.stringify(value, null, 2) : '',
  }
}

watch(
  () => [props.nodeId, props.data.assignments, props.data.variableOperations] as const,
  ([nodeId, assignments, operations]) => {
    sourceError.value = ''
    editError.value = ''
    if (assignments === undefined && operations === undefined) {
      rows.value = []
      emit('validation-change', { nodeId, valid: false, message: '至少配置一条赋值。' })
      return
    }
    try {
      // Validate the entire source before allowing edits. Never mutate a node just by opening it.
      const fields = variableAssignmentFields({ assignments, operations })
      rows.value = fields.operations
        ? fields.operations.map(op => toRow(op.target, op.value ?? null, op.operator))
        : Object.entries(fields.assignments).map(([target, value]) => toRow(target, value))
    } catch (error) {
      rows.value = []
      sourceError.value = error instanceof Error ? error.message : '赋值配置无效。'
      emit('validation-change', { nodeId, valid: false, message: sourceError.value })
      return
    }
    emit('validation-change', { nodeId, valid: true })
  },
  { immediate: true, deep: true },
)

function onKindChange(item: VariableAssignRow) {
  if (item.valueKind === 'number' && item.numberValue == null) item.numberValue = 0
  if (item.valueKind === 'boolean') item.boolValue = false
  if (item.valueKind === 'json' && !item.jsonText) item.jsonText = '{}'
  if (item.valueKind === 'expression' && !item.textValue) item.textValue = 'input'
  sync()
}

function onOperatorChange(item: VariableAssignRow) {
  if (['increment', 'decrement', 'multiply', 'divide'].includes(item.operator || '') && item.valueKind !== 'number' && item.valueKind !== 'expression') {
    item.valueKind = 'number'
    item.numberValue = item.numberValue ?? 1
  }
  sync()
}

function sync() {
  if (sourceError.value) return
  if (!rows.value.length) {
    editError.value = ''
    emit('validation-change', { nodeId: props.nodeId, valid: false, message: '至少配置一条赋值。' })
    return
  }
  // Editing a sequence of set operations must retain its sequential reads.
  const operations = props.data.variableOperations
  const orderedSets = operations && operations.length > 0 && operations.every(op => op.operator === 'set')
  const built = buildAssignmentsFromRows(rows.value, orderedSets)
  if (!built.ok) {
    editError.value = `第 ${built.index + 1} 项：${built.error}`
    emit('validation-change', { nodeId: props.nodeId, valid: false, message: editError.value })
    return
  }
  try {
    variableAssignmentFields(built)
  } catch (error) {
    editError.value = error instanceof Error ? error.message : '赋值配置无效。'
    emit('validation-change', { nodeId: props.nodeId, valid: false, message: editError.value })
    return
  }
  editError.value = ''
  if (built.operations) {
    delete props.data.assignments
    props.data.variableOperations = built.operations
  } else {
    delete props.data.variableOperations
    props.data.assignments = built.assignments
  }
  emit('validation-change', { nodeId: props.nodeId, valid: true })
}

function addAssignment() {
  rows.value.push(toRow(`var_field_${rows.value.length + 1}`, 'input', 'set'))
  sync()
}

function removeAssignment(index: number) {
  rows.value.splice(index, 1)
  sync()
}
</script>

<style scoped>
.panel-alert {
  margin-bottom: 12px;
}
.assign-row {
  display: grid;
  grid-template-columns: minmax(110px, 1fr) 132px minmax(140px, 1.5fr) 108px auto;
  gap: 8px;
  margin-bottom: 8px;
  align-items: center;
  min-width: 0;
}
.assign-row > * {
  min-width: 0;
}
:global(.workflow-variable-assign-options .el-select-dropdown__item) {
  height: auto;
  min-height: var(--el-component-size);
  line-height: 1.5;
  padding-block: 6px;
  white-space: normal;
  overflow-wrap: anywhere;
}
@container studio-config (max-width: 640px) {
  .assign-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    padding: 12px;
    border: 1px solid var(--border-subtle);
    border-radius: 8px;
  }
  .assign-row > :nth-child(2) {
    width: 100% !important;
  }
  .assign-row > :nth-child(3) {
    grid-column: 1 / -1;
    width: 100%;
  }
  .assign-row > .el-button {
    grid-column: 2;
    justify-self: end;
  }
}
.panel-empty-row {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
