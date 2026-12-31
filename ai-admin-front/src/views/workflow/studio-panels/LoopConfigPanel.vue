<template>
  <div class="node-specific-panel">
    <ConfigSection title="循环方式" description="逐项处理列表，或重复执行直到满足退出条件">
      <el-form-item label="方式">
        <el-segmented
          v-model="loopMode"
          :options="[
            { label: '逐项处理列表', value: 'FOREACH' },
            { label: '按条件重复', value: 'WHILE' },
          ]"
        />
      </el-form-item>
      <el-form-item v-if="config.mode !== 'WHILE'" label="集合表达式">
        <StudioVariableSelect
          :model-value="config.collection"
          :variable-options="variableOptions"
          :preferred-types="['array']"
          placeholder="例如：var.items / params.list"
          @update:model-value="write({ collection: $event })"
        />
      </el-form-item>
      <el-form-item label="循环体节点">
        <el-select
          :model-value="config.bodyNodeIds"
          multiple
          filterable
          clearable
          placeholder="选择属于本循环的画布节点"
          style="width: 100%"
          @update:model-value="updateBodyNodes($event as string[])"
        >
          <el-option v-for="item in candidateNodes" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
        <div class="hint">
          候选已排除开始/结束、其他循环、并行分支、交互、人工确认以及已被其他循环占用的节点。
        </div>
      </el-form-item>
      <el-form-item label="循环体入口">
        <el-select
          :model-value="config.bodyEntry"
          clearable
          filterable
          placeholder="从循环体节点中选择"
          style="width: 100%"
          @update:model-value="write({ bodyEntry: String($event || '') })"
        >
          <el-option v-for="item in selectedBodyOptions" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="循环体出口">
        <el-select
          :model-value="config.bodyExit"
          clearable
          filterable
          placeholder="从循环体节点中选择"
          style="width: 100%"
          @update:model-value="write({ bodyExit: String($event || '') })"
        >
          <el-option v-for="item in selectedBodyOptions" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
      </el-form-item>
    </ConfigSection>
    <ConfigSection
      v-if="config.mode === 'WHILE'"
      title="循环变量与退出条件"
      description="每轮结束后检查退出条件；变量在各轮之间保留"
    >
      <div class="field-table-head">
        <strong>循环变量</strong>
        <el-button size="small" type="primary" plain @click="addVariable">添加变量</el-button>
      </div>
      <div v-for="(item, index) in config.loopVariables || []" :key="`lv-${index}`" class="condition-row">
        <el-input
          :model-value="item.name"
          placeholder="变量名，如 page（写入 var.page）"
          @update:model-value="patchVariable(index, { name: String($event || '') })"
        />
        <StudioVariableSelect
          :model-value="typeof item.value === 'string' ? item.value : JSON.stringify(item.value)"
          :variable-options="variableOptions"
          placeholder="初始值，如 1 或 params.start"
          @update:model-value="patchVariable(index, { value: $event })"
        />
        <el-button text type="danger" @click="removeVariable(index)">删除</el-button>
      </div>
      <div class="hint">循环体里用「变量赋值」节点更新这些变量（目标写 <code>var.变量名</code>），每轮结束后再检查退出条件。</div>
      <div class="field-table-head">
        <strong>退出条件</strong>
        <div class="break-head-actions">
          <el-select v-model="breakLogic" style="width: 110px">
            <el-option label="全部满足" value="AND" />
            <el-option label="任一满足" value="OR" />
          </el-select>
          <el-button size="small" type="primary" plain @click="addBreakCondition">添加条件</el-button>
        </div>
      </div>
      <div v-for="(item, index) in config.breakConditions || []" :key="`b-${index}`" class="condition-row">
        <StudioVariableSelect
          :model-value="item.left"
          :variable-options="variableOptions"
          :extra-options="loopScopedOptions"
          placeholder="左值：var.done"
          @update:model-value="patchBreakCondition(index, { left: $event })"
        />
        <el-select
          :model-value="item.operator"
          style="width: 150px"
          @update:model-value="patchBreakCondition(index, { operator: $event })"
        >
          <el-option v-for="op in operators" :key="op.value" :label="op.label" :value="op.value" />
        </el-select>
        <StudioVariableSelect
          v-if="!isUnaryOperator(item.operator)"
          :model-value="item.right == null ? '' : String(item.right)"
          :variable-options="variableOptions"
          :extra-options="loopScopedOptions"
          :placeholder="operatorPlaceholder(item.operator)"
          @update:model-value="patchBreakCondition(index, { right: $event })"
        />
        <el-input v-else model-value="" disabled placeholder="无需右值" />
        <el-button text type="danger" @click="removeBreakCondition(index)">删除</el-button>
      </div>
      <div v-if="!config.breakConditions?.length" class="panel-empty-row">
        按条件重复必须至少配置 1 个退出条件，否则无法发布或运行。
      </div>
    </ConfigSection>
    <ConfigSection title="执行与结果" description="设置并行、出错处理、输出和次数上限" collapsible>
      <el-form-item v-if="config.mode !== 'WHILE'" label="同时处理">
        <div class="inline-field">
          <el-input-number v-model="parallelism" :min="1" :max="4" />
          <span class="hint-inline">项（1 为逐项串行，最多 4）</span>
        </div>
      </el-form-item>
      <el-form-item v-if="config.mode !== 'WHILE'" label="某项出错时">
        <el-radio-group v-model="errorMode">
          <el-radio value="TERMINATE">停止循环</el-radio>
          <el-radio value="SKIP">跳过该项</el-radio>
          <el-radio value="KEEP">保留错误信息</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="config.mode !== 'WHILE'" label="当前项变量名">
        <el-input
          :model-value="config.itemAlias"
          placeholder="item"
          @update:model-value="write({ itemAlias: String($event || '') })"
        />
      </el-form-item>
      <el-form-item :label="config.mode === 'WHILE' ? '轮次变量名' : '索引变量名'">
        <el-input
          :model-value="config.indexAlias"
          placeholder="index"
          @update:model-value="write({ indexAlias: String($event || '') })"
        />
      </el-form-item>
      <el-form-item label="输出别名">
        <el-input
          :model-value="config.outputAlias"
          placeholder="loop_results → var.loop_results"
          @update:model-value="updateOutputAlias(String($event || ''))"
        />
      </el-form-item>
      <el-form-item label="循环体输出">
        <StudioVariableSelect
          :model-value="config.bodyOutput"
          :variable-options="variableOptions"
          :extra-options="bodyOutputOptions"
          placeholder="lastOutput / var.rendered"
          @update:model-value="write({ bodyOutput: $event })"
        />
      </el-form-item>
      <el-form-item :label="config.mode === 'WHILE' ? '最多轮数' : '最大次数'">
        <el-input-number
          :model-value="config.maxIterations"
          :min="1"
          :max="config.mode === 'WHILE' ? 50 : 1000"
          @update:model-value="write({ maxIterations: Number($event || 1) })"
        />
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import { computed, watch } from 'vue'
import type { CanvasNode, CanvasNodeData, LoopNodeConfig, LoopVariable, StudioCondition, StudioVariableOption } from '@/types/studio'
import { listLoopBodyCandidates, syncLoopBodyMembership } from '@/utils/studioLoop'
import { normalizeLoopConfig } from '@/utils/studio/defaults'
import { CONDITION_OPERATORS, isUnaryOperator, operatorPlaceholder } from './conditionOperators'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  canvasNodes?: CanvasNode[]
  variableOptions?: Array<string | StudioVariableOption>
}>()

const operators = CONDITION_OPERATORS

/** Read-only normalized view; opening the panel never mutates the node. */
const config = computed<LoopNodeConfig>(() => normalizeLoopConfig(props.data.loopConfig))

function write(patch: Partial<LoopNodeConfig>) {
  props.data.loopConfig = normalizeLoopConfig({ ...config.value, ...patch })
}

function updateOutputAlias(alias: string) {
  const trimmed = alias.trim()
  write({ outputAlias: trimmed || 'loop_results' })
  props.data.outputAlias = trimmed || 'loop_results'
}

function updateBodyNodes(bodyNodeIds: string[]) {
  const synced = syncLoopBodyMembership({
    loopNodeId: props.nodeId || '',
    nodes: props.canvasNodes || [],
    loopConfig: { ...config.value, bodyNodeIds },
  })
  props.data.loopConfig = synced
}

const candidateNodes = computed(() => {
  const base = listLoopBodyCandidates({
    loopNodeId: props.nodeId || '',
    nodes: props.canvasNodes || [],
  })
  const byId = new Map(base.map((item) => [item.id, item]))
  for (const id of config.value.bodyNodeIds || []) {
    if (byId.has(id)) continue
    const canvasNode = (props.canvasNodes || []).find((item) => item.id === id)
    if (!canvasNode) continue
    byId.set(id, {
      id,
      kind: canvasNode.data.kind,
      label: `${canvasNode.data.label || id} · ${canvasNode.data.kind} · ${id}`,
    })
  }
  return Array.from(byId.values())
})

const loopScopedOptions = computed<StudioVariableOption[]>(() => {
  const out: StudioVariableOption[] = []
  const idx = config.value.indexAlias || 'index'
  out.push({ value: `var.${idx}`, label: `循环轮次 · ${idx}`, group: '业务变量', description: '从 0 开始的轮次编号' })
  for (const lv of config.value.loopVariables || []) {
    const clean = lv.name?.trim().replace(/^var\./, '')
    if (clean) {
      out.push({ value: `var.${clean}`, label: `循环变量 · ${clean}`, group: '业务变量', description: `循环跨轮变量 var.${clean}` })
    }
  }
  return out
})

const bodyOutputOptions = computed<StudioVariableOption[]>(() => {
  const out: StudioVariableOption[] = []
  for (const id of config.value.bodyNodeIds || []) {
    const bodyNode = (props.canvasNodes || []).find((n) => n.id === id)
    const label = bodyNode?.data.label || id
    out.push({ value: `nodeOutput.${id}`, label: `循环体节点 · ${label}`, group: '节点输出', description: `nodeOutput.${id}` })
    if (bodyNode?.data.outputAlias) {
      out.push({ value: `var.${bodyNode.data.outputAlias}`, label: `循环体别名 · ${bodyNode.data.outputAlias}`, group: '业务变量', description: `var.${bodyNode.data.outputAlias}` })
    }
  }
  return out
})

const loopMode = computed({
  get: () => config.value.mode || 'FOREACH',
  set: (value: LoopNodeConfig['mode']) => {
    if (value === 'WHILE') {
      write({
        mode: 'WHILE',
        parallelism: 1,
        errorMode: 'TERMINATE',
        breakLogic: config.value.breakLogic || 'AND',
        maxIterations: config.value.maxIterations > 50 ? 10 : config.value.maxIterations,
      })
    } else {
      write({ mode: 'FOREACH' })
    }
  },
})

const parallelism = computed({
  get: () => config.value.parallelism || 1,
  set: (value: number | undefined) => write({ parallelism: Math.max(1, Math.min(4, value || 1)) }),
})
const errorMode = computed({
  get: () => config.value.errorMode || 'TERMINATE',
  set: (value: NonNullable<LoopNodeConfig['errorMode']>) => write({ errorMode: value }),
})
const breakLogic = computed({
  get: () => config.value.breakLogic || 'AND',
  set: (value: NonNullable<LoopNodeConfig['breakLogic']>) => write({ breakLogic: value }),
})

function addVariable() {
  write({ loopVariables: [...(config.value.loopVariables || []), { name: '', value: '' }] })
}
function patchVariable(index: number, patch: Partial<LoopVariable>) {
  write({
    loopVariables: (config.value.loopVariables || []).map((item, i) => (i === index ? { ...item, ...patch } : item)),
  })
}
function removeVariable(index: number) {
  write({ loopVariables: (config.value.loopVariables || []).filter((_, i) => i !== index) })
}

function addBreakCondition() {
  write({
    breakConditions: [
      ...(config.value.breakConditions || []),
      { left: 'var.done', operator: 'equals', right: 'true' },
    ],
  })
}
function patchBreakCondition(index: number, patch: Partial<StudioCondition>) {
  write({
    breakConditions: (config.value.breakConditions || []).map((item, i) => (i === index ? { ...item, ...patch } : item)),
  })
}
function removeBreakCondition(index: number) {
  write({ breakConditions: (config.value.breakConditions || []).filter((_, i) => i !== index) })
}

const selectedBodyOptions = computed(() => {
  const selected = new Set(config.value.bodyNodeIds || [])
  return candidateNodes.value.filter((item) => selected.has(item.id))
})

watch(
  () => [props.nodeId, props.canvasNodes?.map((n) => n.id).join(',')] as const,
  () => {
    if (!props.data.loopConfig) return
    const synced = syncLoopBodyMembership({
      loopNodeId: props.nodeId || '',
      nodes: props.canvasNodes || [],
      loopConfig: config.value,
    })
    if (
      JSON.stringify(config.value.bodyNodeIds) !== JSON.stringify(synced.bodyNodeIds)
      || config.value.bodyEntry !== synced.bodyEntry
      || config.value.bodyExit !== synced.bodyExit
    ) {
      props.data.loopConfig = synced
    }
  },
)
</script>

<style scoped lang="scss">
.break-head-actions,
.inline-field {
  display: flex;
  align-items: center;
  gap: 8px;
}

.hint-inline {
  font-size: 12px;
  color: var(--text-muted);
}

.hint {
  margin-top: 6px;
  font-size: 12px;
  color: var(--text-muted);
  line-height: 1.5;
}
</style>
