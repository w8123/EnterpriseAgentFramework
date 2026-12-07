<template>
  <div class="node-specific-panel">
    <ConfigSection title="条件与分支" description="按条件组依次判断，未命中时走默认分支">
      <div class="field-table-head">
        <strong>路由分组</strong>
        <el-button size="small" type="primary" plain @click="addGroup">添加条件组</el-button>
      </div>
      <div v-for="(group, groupIndex) in config.groups" :key="groupIndex" class="condition-group">
        <div class="condition-group-head">
          <el-input
            :model-value="group.id"
            placeholder="路由 ID，如 approved"
            @update:model-value="updateGroup(groupIndex, { id: String($event || '') })"
          />
          <el-input
            :model-value="group.label || ''"
            placeholder="显示名（可选）"
            @update:model-value="updateGroup(groupIndex, { label: String($event || '') })"
          />
          <el-select
            :model-value="group.logic"
            style="width: 88px"
            @update:model-value="updateGroup(groupIndex, { logic: $event === 'OR' ? 'OR' : 'AND' })"
          >
            <el-option label="AND" value="AND" />
            <el-option label="OR" value="OR" />
          </el-select>
          <el-button text type="danger" @click="removeGroup(groupIndex)">删除组</el-button>
        </div>
        <div v-for="(item, index) in group.conditions" :key="index" class="condition-row">
          <StudioVariableSelect
            :model-value="item.left"
            :variable-options="variableOptions"
            placeholder="左值变量，如 lastOutput.status"
            @update:model-value="updateCondition(groupIndex, index, { left: $event })"
          />
          <el-select
            :model-value="item.operator"
            style="width: 150px"
            @update:model-value="updateCondition(groupIndex, index, { operator: $event })"
          >
            <el-option v-for="op in CONDITION_OPERATORS" :key="op.value" :label="op.label" :value="op.value" />
          </el-select>
          <StudioVariableSelect
            :model-value="item.right || ''"
            :variable-options="variableOptions"
            :disabled="isUnaryOperator(item.operator)"
            :placeholder="isUnaryOperator(item.operator) ? '无需右值' : operatorPlaceholder(item.operator)"
            @update:model-value="updateCondition(groupIndex, index, { right: $event })"
          />
          <el-button text type="danger" @click="removeCondition(groupIndex, index)">删除</el-button>
        </div>
        <el-button size="small" text type="primary" @click="addCondition(groupIndex)">添加条件</el-button>
      </div>
      <el-form-item label="默认分支">
        <el-input
          :model-value="config.defaultRoute"
          placeholder="默认分支，如 else"
          @update:model-value="write({ defaultRoute: String($event || '') })"
        />
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import { computed } from 'vue'
import type { CanvasNodeData, ConditionNodeConfig, StudioVariableOption } from '@/types/studio'
import { CONDITION_OPERATORS, isUnaryOperator, operatorPlaceholder } from './conditionOperators'

type ConditionGroup = ConditionNodeConfig['groups'][number]
type ConditionItem = ConditionGroup['conditions'][number]

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
}>()

const DEFAULT_CONFIG: ConditionNodeConfig = {
  groups: [{ id: 'matched', logic: 'AND', conditions: [{ left: 'lastOutput', operator: 'not_empty' }] }],
  defaultRoute: 'else',
}

const config = computed<ConditionNodeConfig>(() => props.data.conditionConfig || DEFAULT_CONFIG)

function ensureConfig(): ConditionNodeConfig {
  if (!props.data.conditionConfig) {
    props.data.conditionConfig = {
      groups: DEFAULT_CONFIG.groups.map((g) => ({
        ...g,
        conditions: g.conditions.map((c) => ({ ...c })),
      })),
      defaultRoute: DEFAULT_CONFIG.defaultRoute,
    }
  }
  return props.data.conditionConfig
}

function write(patch: Partial<ConditionNodeConfig>) {
  Object.assign(ensureConfig(), patch)
}

function nextUniqueGroupId(existing: ConditionGroup[]): string {
  const used = new Set(existing.map((g) => g.id))
  let idx = existing.length + 1
  while (used.has(`route_${idx}`)) idx += 1
  return `route_${idx}`
}

function addGroup() {
  const cfg = ensureConfig()
  cfg.groups.push({
    id: nextUniqueGroupId(cfg.groups),
    logic: 'AND',
    conditions: [{ left: 'lastOutput', operator: 'not_empty' }],
  })
}

function removeGroup(groupIndex: number) {
  ensureConfig().groups.splice(groupIndex, 1)
}

function updateGroup(groupIndex: number, patch: Partial<ConditionGroup>) {
  const group = ensureConfig().groups[groupIndex]
  if (group) Object.assign(group, patch)
}

function addCondition(groupIndex: number) {
  const group = ensureConfig().groups[groupIndex]
  if (group) group.conditions.push({ left: 'lastOutput', operator: 'not_empty' })
}

function removeCondition(groupIndex: number, index: number) {
  const group = ensureConfig().groups[groupIndex]
  if (group) group.conditions.splice(index, 1)
}

function updateCondition(groupIndex: number, index: number, patch: Partial<ConditionItem>) {
  const cond = ensureConfig().groups[groupIndex]?.conditions[index]
  if (cond) Object.assign(cond, patch)
}
</script>
