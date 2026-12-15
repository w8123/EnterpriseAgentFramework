<template>
  <div class="node-specific-panel">
    <ConfigSection title="写入内容" description="把一段文字写进同一项目的知识库；同一次运行重试不会重复写">
      <el-form-item label="知识库">
        <el-select
          :model-value="config.knowledgeBaseCode || undefined"
          filterable
          :loading="knowledgeOptionsLoading"
          placeholder="选择目标知识库"
          style="width: 100%"
          @update:model-value="write({ knowledgeBaseCode: String($event || '') })"
        >
          <el-option
            v-for="item in knowledgeOptions"
            :key="item.code || item.id"
            :label="item.name || item.code"
            :value="item.code || item.id"
          />
        </el-select>
        <div v-if="knowledgeOptionsLoadError" class="hint">
          <span>知识库列表加载失败。</span>
          <el-button link type="primary" size="small" :loading="knowledgeOptionsLoading" @click="emit('reloadKnowledgeOptions')">
            重试加载
          </el-button>
        </div>
      </el-form-item>
      <div class="field-table-head">
        <strong>标题</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoTitle" />
      </div>
      <el-form-item>
        <el-input
          :model-value="config.titleExpression"
          placeholder="例如：客户 {{ params.name }} 的处理记录"
          @update:model-value="write({ titleExpression: String($event || '') })"
        />
      </el-form-item>
      <div class="field-table-head">
        <strong>内容</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoContent" />
      </div>
      <el-form-item>
        <el-input
          ref="contentRef"
          :model-value="config.contentExpression"
          type="textarea"
          :rows="3"
          placeholder="变量路径或模板，例如 lastOutput / {{ nodeOutput.llm_1 }}"
          @update:model-value="write({ contentExpression: String($event || '') })"
        />
      </el-form-item>
      <div class="hint">这是写操作：发布给员工 AI 工具时按写操作处理；评测运行不会真的写入。</div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, nextTick, ref } from 'vue'
import type { CanvasNodeData, KnowledgeWriteNodeConfig, StudioVariableOption } from '@/types/studio'
import type { KnowledgeBase } from '@/types/knowledge'

const props = defineProps<{
  data: CanvasNodeData
  knowledgeOptions: KnowledgeBase[]
  knowledgeOptionsLoading?: boolean
  knowledgeOptionsLoadError?: boolean
  variableOptions?: Array<string | StudioVariableOption>
}>()

const emit = defineEmits<{
  reloadKnowledgeOptions: []
}>()

const contentRef = ref<{ textarea?: HTMLTextAreaElement } | null>(null)

const config = computed<KnowledgeWriteNodeConfig>(() => props.data.knowledgeWriteConfig || {
  knowledgeBaseCode: '',
  titleExpression: '工作流写入',
  contentExpression: 'lastOutput',
  tags: [],
  mode: 'draft',
})

function write(patch: Partial<KnowledgeWriteNodeConfig>) {
  props.data.knowledgeWriteConfig = { ...config.value, ...patch }
}

function insertIntoTitle(token: string) {
  const current = config.value.titleExpression || ''
  write({ titleExpression: current ? `${current}${token}` : token })
}

async function insertIntoContent(token: string) {
  const current = config.value.contentExpression || ''
  const el = contentRef.value?.textarea
  const start = el?.selectionStart ?? current.length
  const end = el?.selectionEnd ?? current.length
  write({ contentExpression: current.slice(0, start) + token + current.slice(end) })
  await nextTick()
  el?.focus()
  el?.setSelectionRange(start + token.length, start + token.length)
}
</script>
