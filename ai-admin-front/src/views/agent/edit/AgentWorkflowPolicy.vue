<template>
  <section class="workflow-policy" :aria-label="(tool.workflowName || tool.workflowId) + '的执行策略'">
    <div class="policy-fields">
      <el-form-item label="执行模式">
        <el-select :model-value="policy?.mode ?? 'TOOL'" aria-label="执行模式" :disabled="!canWriteAgent" @update:model-value="chooseMode">
          <el-option v-for="(label, value) in modeNames" :key="value" :label="label" :value="value" />
          <el-option value="TOOL" label="普通工具" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="policy" label="调用方式">
        <el-select :model-value="policy.routing" aria-label="调用方式" :disabled="!canWriteAgent" @update:model-value="chooseRouting">
          <el-option v-for="(label, value) in routingNames" :key="value" :label="label" :value="value"
            :disabled="value === 'REQUIRED' && (tool.enabled === false || !!otherRequired)" />
        </el-select>
      </el-form-item>
    </div>
    <div class="policy-note" aria-live="polite">
      <p>{{ modeHint }}</p>
      <p v-if="otherRequired">「{{ otherRequired.workflowName || otherRequired.workflowId }}」已设为必须使用。如需替换，请先修改该流程的调用方式。</p>
      <p v-else-if="policy?.routing === 'REQUIRED'" class="required-note">此智能体的任务必须经过该流程，不能直接调用其他工具。停用前请先更改调用方式。</p>
      <p v-else-if="policy?.routing === 'PREFER'">优先选择此流程，仍可按任务需要使用其他工具。</p>
      <p v-else-if="policy && tool.enabled === false">启用流程后可设为「必须使用」。</p>
    </div>
    <div v-if="policy?.mode === 'SMART'" class="policy-fields smart-fields">
      <el-form-item label="决策上限（次）">
        <el-input-number v-model="policy.maxDecisions" aria-label="决策上限" :disabled="!canWriteAgent"
          :min="1" :max="20" :value-on-clear="5" :precision="0" controls-position="right" />
      </el-form-item>
      <el-form-item label="额外调用上限（次）">
        <el-input-number v-model="policy.maxExtraCalls" aria-label="额外调用上限" :disabled="!canWriteAgent"
          :min="0" :max="10" :value-on-clear="3" :precision="0" controls-position="right" />
      </el-form-item>
      <el-form-item label="调整范围" class="scope">
        <el-select v-model="policy.scope" aria-label="调整范围" :disabled="!canWriteAgent">
          <el-option v-for="(label, value) in scopeNames" :key="value" :label="label" :value="value" />
        </el-select>
      </el-form-item>
      <p v-if="!policy.maxExtraCalls" class="scope">上限为 0 时不允许额外调用。</p>
      <p v-else-if="policy.scope === 'AGENT_READ'" class="scope">仅可补查当前智能体和执行人均有权读取的数据。</p>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { AgentWorkflowToolConfig } from '@/types/agent'
import { useAgentEditorContext } from './useAgentEditor'
import { defaultWorkflowPolicy, modeNames, routingNames, scopeNames, type WorkflowPolicy } from './workflowPolicies'

const props = defineProps<{ tool: AgentWorkflowToolConfig }>()
const { canWriteAgent, workflowPolicies, requiredWorkflow } = useAgentEditorContext()
const policy = computed(() => workflowPolicies.value[props.tool.workflowId])
const otherRequired = computed(() => requiredWorkflow.value?.workflowId !== props.tool.workflowId ? requiredWorkflow.value : undefined)
const modeHints = {
  STRICT: '按已发布流程执行，原样返回结果，不再重新规划。',
  SUPERVISED: '按已发布流程执行，发现业务异常时在结果中附上提示。',
  SMART: '优先按流程图执行。智能体可在节点允许的范围内调整步骤，写入和审批始终固定。',
  TOOL: '智能体可将此流程作为多步任务中的一个工具，并根据结果继续规划。',
}
const modeHint = computed(() => modeHints[policy.value?.mode ?? 'TOOL'])

function chooseMode(mode: WorkflowPolicy['mode'] | 'TOOL') {
  if (!canWriteAgent.value) return
  const id = props.tool.workflowId
  if (mode === 'TOOL') delete workflowPolicies.value[id]
  else workflowPolicies.value[id] = { ...(policy.value ?? defaultWorkflowPolicy()), mode }
}

function chooseRouting(routing: WorkflowPolicy['routing']) {
  if (!canWriteAgent.value || !policy.value) return
  if (routing === 'REQUIRED' && (otherRequired.value || props.tool.enabled === false)) return
  policy.value.routing = routing
}
</script>

<style scoped>
.workflow-policy { display:grid; container-type:inline-size; gap:8px; padding:14px 16px; border-top:1px solid var(--border-divider); }
.policy-fields { display:grid; gap:12px 16px; grid-template-columns:repeat(auto-fit,minmax(min(180px,100%),1fr)); }
.policy-fields :deep(.el-form-item) { margin-bottom:0; min-width:0; }
.policy-fields :deep(.el-input-number) { width:100%; }
.scope { grid-column:1/-1; }
.smart-fields { padding-top:6px; }
@container (min-width:580px) {
  .smart-fields { grid-template-columns:repeat(2,minmax(0,1fr)) minmax(0,2fr); align-items:end; }
  .smart-fields .el-form-item.scope { grid-column:3; }
}
p { margin:0; color:var(--text-secondary); font-size:12px; line-height:1.65; overflow-wrap:anywhere; }
.required-note { color:var(--status-warning); font-weight:600; }
</style>
