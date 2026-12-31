<template>
  <AppDialog
    :model-value="modelValue"
    title="接入 Agent"
    width="560px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-form label-position="top">
      <el-form-item label="选择 Agent">
        <el-select
          v-model="agentId"
          filterable
          placeholder="选择要使用本知识库回答问题的 Agent"
          :loading="agentsLoading"
          style="width: 100%"
        >
          <el-option
            v-for="agent in agents"
            :key="agent.id"
            :label="agent.projectCode ? `${agent.name}（${agent.projectCode}）` : agent.name"
            :value="agent.id"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <div class="attach-explain">
      <p v-if="resourceId">自动接入需能管理独立智能体、知识库和所用模型，且可创建、发布工作流。</p>
      <p v-if="projectCode">仅显示项目 {{ projectCode }} 内的 Agent。</p>
      <p v-if="selected"><strong>{{ selected.name }}</strong> · {{ selected.projectCode || (resourceId ? '独立应用' : '项目未核实') }}
        <template v-if="selected.displayConfigVersionNo"> · {{ selected.configStatus === 'DRAFT' ? '草稿' : '配置' }} v{{ selected.displayConfigVersionNo }}</template>
        <template v-if="selected.configStatus === 'DRAFT'">。如需同时调整草稿，请先到 Agent 配置页处理。</template>
      </p>
      <p>将为「{{ kbName }}」创建或复用知识问答 Workflow，必要时先发布 Workflow。随后将它加入所选 Agent 并发布新的配置版本。</p>
      <p>发布后，Agent 可按需检索资料。请在发布前核对目标项目和知识范围。</p>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
    </div>
    <template #footer>
      <LiquidGlassButton @click="emit('update:modelValue', false)">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="submitting" :disabled="!agentId" @click="handleAttach">接入并发布</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { independent, granted } from '@/auth/independentResources'
import { listAgents } from '@/api/workflow'
import { attachKnowledgeToAgent } from '@/api/knowledge'
import type { Agent } from '@/types/workflow'
import type { KnowledgeQaAttachResult } from '@/types/knowledge'

const props = defineProps<{
  modelValue: boolean
  kbCode: string
  kbName: string
  resourceId?: number
  projectCode?: string | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  attached: [result: KnowledgeQaAttachResult]
}>()

const error = ref('')
let generation = 0
const agents = ref<Agent[]>([])
const agentsLoading = ref(false)
const agentId = ref('')
const submitting = ref(false)
const selected = computed(() => agents.value.find(item => item.id === agentId.value))

watch([() => props.modelValue, () => props.kbCode, () => props.resourceId, () => props.projectCode], ([open]) => {
  generation++
  agents.value = []
  error.value = ''
  agentId.value = ''
  if (open) void fetchAgents()
})

async function fetchAgents() {
  const id = generation
  agentsLoading.value = true
  try {
    const { data } = await listAgents()
    if (id !== generation) return
    agents.value = (Array.isArray(data) ? data : []).filter((agent) =>
      agent.enabled !== false && (props.resourceId
        ? granted(agent, 'MANAGE') && granted(agent, 'WRITE') && granted(agent, 'PUBLISH')
        : !independent(agent) && (!props.projectCode || agent.projectCode === props.projectCode)))
    if (agents.value.length === 1) agentId.value = agents.value[0].id
  } catch {
    if (id === generation) error.value = '无法读取 Agent 列表，请重新打开或检查权限。'
  } finally {
    if (id === generation) agentsLoading.value = false
  }
}

async function handleAttach() {
  if (!selected.value || submitting.value) return
  submitting.value = true
  try {
    const { data } = await attachKnowledgeToAgent(agentId.value, {
      knowledgeBaseCode: props.kbCode,
      ...(props.resourceId ? { knowledgeBaseId: props.resourceId } : {}),
      knowledgeBaseName: props.kbName,
    })
    ElMessage.success(data.alreadyAttached
      ? `${data.agentName} 已在使用本知识库`
      : `已接入 ${data.agentName}，Agent 配置已发布为 v${data.agentConfigVersion ?? ''}`)
    emit('attached', data)
    emit('update:modelValue', false)
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped lang="scss">
.attach-explain {
  font-size: 13px;
  line-height: 1.7;
  color: var(--text-secondary);

  p {
    margin: 0 0 4px;
  }

  ol {
    margin: 0 0 8px;
    padding-left: 20px;
  }
}
</style>
