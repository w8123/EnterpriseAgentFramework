<template>
  <div class="node-specific-panel">
    <ConfigSection title="检索来源" description="选择知识库与检索内容">
      <el-form-item label="知识库">
        <el-select v-if="independentWorkflow" :model-value="config.expectedBaseId" filterable
          placeholder="选择获准使用的独立知识库" style="width: 100%" @change="selectResource">
          <el-option v-for="kb in knowledgeOptions" :key="kb.id" :label="kb.name + ' · ' + kb.code + ' #' + kb.id" :value="kb.id" />
        </el-select>
        <el-select v-else v-model="config.knowledgeBaseCodes" multiple filterable placeholder="选择知识库" style="width: 100%">
          <el-option
            v-for="kb in knowledgeOptions"
            :key="kb.code"
            :label="`${kb.name} / ${kb.code}`"
            :value="kb.code"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="查询表达式">
        <StudioVariableSelect
          v-model="config.query"
          :variable-options="variableOptions"
          placeholder="例如：input / params.question / 上游输出"
        />
      </el-form-item>
    </ConfigSection>
    <ConfigSection
      title="检索参数"
      description="默认沿用知识库设置，按需覆盖"
      collapsible
      :default-open="!followKnowledgeBase"
    >
      <el-form-item label="检索设置">
        <el-switch
          :model-value="followKnowledgeBase"
          active-text="使用知识库设置"
          @update:model-value="setFollowKnowledgeBase(Boolean($event))"
        />
      </el-form-item>
      <template v-if="!followKnowledgeBase">
        <el-form-item label="返回数量">
          <el-input-number v-model="config.topK" :min="1" :max="20" />
        </el-form-item>
        <el-form-item label="相似度">
          <el-slider v-model="config.similarityThreshold" :min="0" :max="1" :step="0.01" show-input />
        </el-form-item>
        <el-form-item label="检索模式">
          <el-select v-model="config.searchMode" style="width: 100%">
            <el-option label="混合（向量 + 关键词）" value="hybrid" />
            <el-option label="向量" value="vector" />
            <el-option label="关键词" value="keyword" />
          </el-select>
        </el-form-item>
        <el-form-item label="重排">
          <el-switch v-model="config.rerankEnabled" />
        </el-form-item>
      </template>
    </ConfigSection>
    <ConfigSection
      title="元数据过滤"
      description="按文件名、类型、章节路径或元素类型精确筛选命中片段"
      :count="(config.metadataFilters || []).length"
      collapsible
      :default-open="(config.metadataFilters || []).length > 0"
    >
      <div class="kb-filter-toolbar">
        <el-radio-group
          :model-value="config.metadataFilterLogic || 'AND'"
          size="small"
          @update:model-value="setFilterLogic($event)"
        >
          <el-radio-button value="AND">满足全部 (AND)</el-radio-button>
          <el-radio-button value="OR">满足任一 (OR)</el-radio-button>
        </el-radio-group>
        <el-button size="small" type="primary" plain @click="addMetadataFilter">添加过滤条件</el-button>
      </div>
      <div v-for="(filter, idx) in config.metadataFilters || []" :key="idx" class="kb-filter-row">
        <el-select v-model="filter.field" size="small" style="width: 112px">
          <el-option label="文件名" value="fileName" />
          <el-option label="文件类型" value="fileType" />
          <el-option label="文件 ID" value="fileId" />
          <el-option label="元素类型" value="elementType" />
          <el-option label="章节路径" value="sectionPath" />
          <el-option label="标题" value="title" />
          <el-option label="知识库编码" value="knowledgeBaseCode" />
        </el-select>
        <el-select v-model="filter.operator" size="small" style="width: 100px">
          <el-option label="等于" value="equals" />
          <el-option label="不等于" value="not_equals" />
          <el-option label="包含" value="contains" />
          <el-option label="不包含" value="not_contains" />
          <el-option label="开头是" value="starts_with" />
          <el-option label="属于列表" value="in" />
        </el-select>
        <el-input
          v-model="filter.value"
          size="small"
          placeholder="值或 {{ params.docType }}"
          style="flex: 1"
        />
        <StudioVariableInsertButton
          :variable-options="variableOptions"
          @insert="(token) => { filter.value = `${filter.value || ''}${token}` }"
        />
        <el-button size="small" text type="danger" @click="removeMetadataFilter(idx)">删除</el-button>
      </div>
      <div v-if="!(config.metadataFilters || []).length" class="kb-filter-empty">
        未配置元数据过滤，将检索所选知识库中的全部可用文档。
      </div>
    </ConfigSection>
    <ConfigSection
      title="上下文扩展与多查询增强"
      description="父子相邻段落拼接与多查询改写融合 (RRF)"
      collapsible
      :default-open="Boolean((config.contextWindowChunks && config.contextWindowChunks > 0) || config.queryRewriteEnabled)"
    >
      <el-form-item label="父子/相邻段落扩展">
        <el-select
          :model-value="config.contextWindowChunks || 0"
          style="width: 100%"
          @update:model-value="setContextWindow($event)"
        >
          <el-option :value="0" label="不扩展（仅返回命中切片）" />
          <el-option :value="1" label="前后各 1 段（推荐：完整段落上下文）" />
          <el-option :value="2" label="前后各 2 段（宽章节上下文）" />
          <el-option :value="3" label="前后各 3 段（最大父文档窗口）" />
        </el-select>
      </el-form-item>
      <el-form-item label="多查询改写融合 (RRF)">
        <el-switch
          :model-value="Boolean(config.queryRewriteEnabled)"
          active-text="开启多视角子查询融合"
          @update:model-value="setQueryRewriteEnabled(Boolean($event))"
        />
      </el-form-item>
      <template v-if="config.queryRewriteEnabled">
        <el-form-item label="扩展子查询上限">
          <el-input-number v-model="config.maxRewriteQueries" :min="1" :max="4" />
        </el-form-item>
        <el-form-item label="改写模型实例 ID（可选）">
          <el-input
            v-model="config.queryRewriteModelInstanceId"
            clearable
            placeholder="留空则沿用默认模型或自动子句拆解"
          />
        </el-form-item>
      </template>
    </ConfigSection>
    <ConfigSection title="无结果时怎么处理" description="决定是否要求检索证据与分支连线">
      <el-form-item label="证据策略">
        <el-select v-model="config.evidencePolicy" style="width: 100%">
          <el-option label="必须有证据（推荐）" value="REQUIRED" />
          <el-option label="允许通用知识回退" value="OPTIONAL" />
        </el-select>
      </el-form-item>
      <LiquidGlassNotice
        :title="evidencePolicyHint"
        :type="config.evidencePolicy === 'REQUIRED' ? 'warning' : 'info'"
        source="backdrop"
      />
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed } from 'vue'
import type { CanvasNodeData, KnowledgeNodeConfig, StudioVariableOption } from '@/types/studio'
import type { KnowledgeBase } from '@/types/knowledge'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'

const props = defineProps<{
  data: CanvasNodeData
  knowledgeOptions: KnowledgeBase[]
  workflowId?: string
  projectCode?: string | null
  projectId?: number | null
  variableOptions?: Array<string | StudioVariableOption>
}>()

const independentWorkflow = computed(() => !!props.workflowId && !props.projectCode && !props.projectId)
function selectResource(id: number) {
  const kb = props.knowledgeOptions.find(item => item.id === id && item.scope === 'RESOURCE')
  if (!kb || !Number.isSafeInteger(kb.id) || kb.id <= 0) return
  config.value.expectedBaseId = kb.id
  config.value.knowledgeBaseCodes = [kb.code]
}

const config = computed<KnowledgeNodeConfig>(() => {
  props.data.knowledgeConfig ||= {
    knowledgeBaseCodes: [],
    query: 'input',
    evidencePolicy: 'REQUIRED',
  }
  const cfg = props.data.knowledgeConfig
  cfg.evidencePolicy ??= 'REQUIRED'
  return cfg
})

const followKnowledgeBase = computed(() => config.value.topK == null
  && config.value.similarityThreshold == null
  && !config.value.searchMode
  && config.value.rerankEnabled == null)

function setFollowKnowledgeBase(follow: boolean) {
  const cfg = config.value
  if (follow) {
    delete cfg.topK
    delete cfg.similarityThreshold
    delete cfg.searchMode
    delete cfg.rerankEnabled
    return
  }
  cfg.topK = 5
  cfg.similarityThreshold = 0.5
  cfg.searchMode = 'hybrid'
  cfg.rerankEnabled = true
}

const evidencePolicyHint = computed(() => config.value.evidencePolicy === 'REQUIRED'
  ? '必须连接“有证据”和“无证据”两个分支；无证据分支应使用固定回复，禁止继续交给 LLM 凭空生成。'
  : '仅在业务明确允许通用模型知识回退时使用；无证据时仍沿普通连线继续。')

function setFilterLogic(value: unknown) {
  config.value.metadataFilterLogic = value === 'OR' ? 'OR' : 'AND'
}

function addMetadataFilter() {
  if (!config.value.metadataFilters) {
    config.value.metadataFilters = []
  }
  config.value.metadataFilters.push({
    field: 'fileType',
    operator: 'equals',
    value: '',
  })
}

function removeMetadataFilter(index: number) {
  if (!config.value.metadataFilters) return
  config.value.metadataFilters.splice(index, 1)
}

function setContextWindow(val: unknown) {
  const n = Number(val)
  if (!Number.isFinite(n) || n <= 0) {
    delete config.value.contextWindowChunks
  } else {
    config.value.contextWindowChunks = Math.min(3, Math.round(n))
  }
}

function setQueryRewriteEnabled(enabled: boolean) {
  if (!enabled) {
    delete config.value.queryRewriteEnabled
    delete config.value.maxRewriteQueries
    delete config.value.queryRewriteModelInstanceId
    return
  }
  config.value.queryRewriteEnabled = true
  if (!config.value.maxRewriteQueries) {
    config.value.maxRewriteQueries = 3
  }
}
</script>

<style scoped lang="scss">
.kb-filter-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}

.kb-filter-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}

.kb-filter-empty {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}
</style>
