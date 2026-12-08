<template>
  <AppDrawer
    :model-value="modelValue"
    title="代码流程安全参数热调"
    description="代码定义的 Workflow 保持节点拓扑、业务方法引用与资源权限绑定只读；仅支持对白名单非结构参数（提示词、温度、检索数、模板与审批文案）做受控热调，并在后续代码同步时自动保留存活项。"
    size="660px"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="sdk-hot-tune-drawer">
      <LiquidGlassNotice
        v-if="errorMessage"
        type="error"
        source="backdrop"
        :title="errorMessage"
      />

      <LiquidGlassNotice
        v-if="!tunableNodes.length"
        type="info"
        source="backdrop"
        title="当前代码流程没有可热调的节点参数"
        description="仅 LLM、知识检索、模板、回答、意图分类和人工审批节点的非结构参数支持控制台热调；纯业务方法链请直接通过 Java 代码修订并重新同步。"
      />

      <template v-else>
        <div class="hot-tune-summary">
          <span>可热调节点：<strong>{{ tunableNodes.length }}</strong> 个</span>
          <span>当前已热调节点：<strong>{{ activeOverrideCount }}</strong> 个</span>
        </div>

        <section
          v-for="item in tunableNodes"
          :key="item.nodeId"
          class="hot-tune-node"
          :class="{ 'is-selected': item.nodeId === selectedNodeId }"
        >
          <header class="hot-tune-node__head">
            <div>
              <strong>{{ item.name }}</strong>
              <code>{{ item.nodeId }}</code>
              <el-tag size="small" effect="plain" type="info">{{ item.typeLabel }}</el-tag>
              <el-tag v-if="nodeHasOverride(item.nodeId)" size="small" effect="plain" type="warning">已热调</el-tag>
            </div>
            <LiquidGlassButton
              v-if="canWrite && nodeHasOverride(item.nodeId)"
              size="small"
              @click="resetNode(item.nodeId)"
            >
              恢复此节点默认
            </LiquidGlassButton>
          </header>

          <el-form label-position="top" size="small" class="hot-tune-form" :disabled="!canWrite" @submit.prevent>
            <template v-if="item.type === 'LLM'">
              <el-form-item label="系统提示词 (systemPrompt)">
                <el-input v-model="drafts[item.nodeId].systemPrompt" type="textarea" :rows="3" placeholder="留空表示不覆盖代码默认值" />
              </el-form-item>
              <el-form-item label="用户提示词模板 (userPrompt)">
                <el-input v-model="drafts[item.nodeId].userPrompt" type="textarea" :rows="4" placeholder="留空表示不覆盖代码默认值" />
              </el-form-item>
              <div class="hot-tune-grid">
                <el-form-item label="温度 (0–2)">
                  <el-input-number v-model="drafts[item.nodeId].temperature" :min="0" :max="2" :step="0.1" :precision="2" controls-position="right" />
                </el-form-item>
                <el-form-item label="Top-P (0–1)">
                  <el-input-number v-model="drafts[item.nodeId].topP" :min="0.01" :max="1" :step="0.05" :precision="2" controls-position="right" />
                </el-form-item>
                <el-form-item label="最大 Token">
                  <el-input-number v-model="drafts[item.nodeId].maxTokens" :min="1" :max="131072" :step="128" controls-position="right" />
                </el-form-item>
                <el-form-item label="输出格式">
                  <LiquidGlassSelect v-model="drafts[item.nodeId].outputFormat" clearable placeholder="沿用代码默认">
                    <el-option value="text" label="text（纯文本）" />
                    <el-option value="json" label="json（结构化对象）" />
                  </LiquidGlassSelect>
                </el-form-item>
              </div>
            </template>

            <template v-else-if="item.type === 'KNOWLEDGE_RETRIEVAL'">
              <el-form-item label="检索查询表达式 (query)">
                <el-input v-model="drafts[item.nodeId].query" placeholder="例如 {{ params.question }}" />
              </el-form-item>
              <div class="hot-tune-grid">
                <el-form-item label="返回片段数 TopK (1–50)">
                  <el-input-number v-model="drafts[item.nodeId].topK" :min="1" :max="50" :step="1" controls-position="right" />
                </el-form-item>
                <el-form-item label="相似度阈值 (0–1)">
                  <el-input-number v-model="drafts[item.nodeId].similarityThreshold" :min="0" :max="1" :step="0.05" :precision="2" controls-position="right" />
                </el-form-item>
              </div>
            </template>

            <template v-else-if="item.type === 'TEMPLATE' || item.type === 'ANSWER'">
              <el-form-item label="输出模板 (template)">
                <el-input v-model="drafts[item.nodeId].template" type="textarea" :rows="4" />
              </el-form-item>
            </template>

            <template v-else-if="item.type === 'INTENT_CLASSIFIER'">
              <el-form-item label="分类指令 (instruction)">
                <el-input v-model="drafts[item.nodeId].instruction" type="textarea" :rows="3" />
              </el-form-item>
            </template>

            <template v-else-if="item.type === 'HUMAN_APPROVAL'">
              <el-form-item label="审批标题 (title)">
                <el-input v-model="drafts[item.nodeId].title" maxlength="256" />
              </el-form-item>
              <el-form-item label="审批说明文案 (prompt)">
                <el-input v-model="drafts[item.nodeId].prompt" type="textarea" :rows="3" />
              </el-form-item>
            </template>
          </el-form>
        </section>
      </template>
    </div>

    <template #footer>
      <div class="hot-tune-footer">
        <LiquidGlassButton
          v-if="canWrite && activeOverrideCount > 0"
          type="danger"
          plain
          :loading="saving"
          @click="handleResetAll"
        >
          全部恢复代码默认
        </LiquidGlassButton>
        <div class="hot-tune-footer__right">
          <LiquidGlassButton @click="emit('update:modelValue', false)">取消</LiquidGlassButton>
          <LiquidGlassButton
            v-if="canWrite && tunableNodes.length"
            type="primary"
            :loading="saving"
            @click="handleSave"
          >
            保存热调参数
          </LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDrawer from '@/components/common/AppDrawer.vue'
import {
  LiquidGlassButton,
  LiquidGlassNotice,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import { applySdkWorkflowParamOverrides } from '@/api/workflow'

interface TunableNode {
  nodeId: string
  name: string
  type: 'LLM' | 'KNOWLEDGE_RETRIEVAL' | 'TEMPLATE' | 'ANSWER' | 'INTENT_CLASSIFIER' | 'HUMAN_APPROVAL'
  typeLabel: string
  baseConfig: Record<string, unknown>
}

const NODE_TYPE_LABELS: Record<TunableNode['type'], string> = {
  LLM: '大模型',
  KNOWLEDGE_RETRIEVAL: '知识检索',
  TEMPLATE: '模板',
  ANSWER: '回复输出',
  INTENT_CLASSIFIER: '意图分类',
  HUMAN_APPROVAL: '人工审批',
}

const FIELDS_BY_TYPE: Record<TunableNode['type'], string[]> = {
  LLM: ['systemPrompt', 'userPrompt', 'temperature', 'topP', 'maxTokens', 'outputFormat'],
  KNOWLEDGE_RETRIEVAL: ['query', 'topK', 'similarityThreshold'],
  TEMPLATE: ['template'],
  ANSWER: ['template'],
  INTENT_CLASSIFIER: ['instruction'],
  HUMAN_APPROVAL: ['title', 'prompt'],
}

const props = defineProps<{
  modelValue: boolean
  workflowId: string
  baseRevision: string
  graphSpecJson: string
  extraJson?: string | null
  selectedNodeId?: string
  canWrite: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  applied: []
}>()

const saving = ref(false)
const errorMessage = ref('')
const tunableNodes = ref<TunableNode[]>([])
const drafts = reactive<Record<string, Record<string, any>>>({})

function parseJsonObject(raw?: string | null): Record<string, unknown> {
  if (!raw) return {}
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {}
  } catch {
    return {}
  }
}

function readNodeConfig(node: Record<string, any>, type: TunableNode['type']): Record<string, unknown> {
  const top = (node.config && typeof node.config === 'object') ? node.config : {}
  const nestedKey = type === 'LLM' ? 'llmConfig'
    : type === 'KNOWLEDGE_RETRIEVAL' ? 'knowledgeConfig'
      : type === 'ANSWER' ? 'answerConfig'
        : type === 'INTENT_CLASSIFIER' ? 'classifierConfig'
          : ''
  const nested = nestedKey && top[nestedKey] && typeof top[nestedKey] === 'object' ? top[nestedKey] : {}
  return { ...nested, ...top }
}

function normalizeNodeType(raw: unknown): TunableNode['type'] | null {
  const upper = String(raw || '').trim().toUpperCase()
  return upper in NODE_TYPE_LABELS ? (upper as TunableNode['type']) : null
}

function initState() {
  errorMessage.value = ''
  for (const key of Object.keys(drafts)) {
    delete drafts[key]
  }
  const extra = parseJsonObject(props.extraJson)
  const baseGraphRaw = typeof extra.sdkBaseGraphSpecJson === 'string' && extra.sdkBaseGraphSpecJson.trim()
    ? extra.sdkBaseGraphSpecJson
    : props.graphSpecJson
  const baseSpec = parseJsonObject(baseGraphRaw)
  const currentSpec = parseJsonObject(props.graphSpecJson)
  const savedOverrides = (extra.sdkParamOverrides && typeof extra.sdkParamOverrides === 'object')
    ? (extra.sdkParamOverrides as Record<string, Record<string, unknown>>)
    : {}

  const baseNodesById = new Map<string, Record<string, any>>()
  if (Array.isArray(baseSpec.nodes)) {
    for (const node of baseSpec.nodes) {
      if (node && typeof node === 'object' && typeof (node as any).id === 'string') {
        baseNodesById.set((node as any).id.trim(), node as Record<string, any>)
      }
    }
  }

  const list: TunableNode[] = []
  const currentNodes = Array.isArray(currentSpec.nodes) ? currentSpec.nodes : []
  for (const rawNode of currentNodes) {
    if (!rawNode || typeof rawNode !== 'object') continue
    const node = rawNode as Record<string, any>
    const nodeId = typeof node.id === 'string' ? node.id.trim() : ''
    const type = normalizeNodeType(node.type)
    if (!nodeId || !type) continue

    const baseNode = baseNodesById.get(nodeId) || node
    const baseCfg = readNodeConfig(baseNode, type)
    const currentCfg = readNodeConfig(node, type)
    const nodeOverride = savedOverrides[nodeId] || {}

    list.push({
      nodeId,
      name: String(node.name || nodeId),
      type,
      typeLabel: NODE_TYPE_LABELS[type],
      baseConfig: baseCfg,
    })

    const draft: Record<string, any> = {}
    for (const field of FIELDS_BY_TYPE[type]) {
      const value = field in nodeOverride
        ? nodeOverride[field]
        : (field === 'similarityThreshold' && 'scoreThreshold' in nodeOverride)
          ? nodeOverride.scoreThreshold
          : currentCfg[field]
      if (['temperature', 'topP', 'maxTokens', 'topK', 'similarityThreshold'].includes(field)) {
        const num = typeof value === 'number' ? value : (value !== undefined && value !== null && value !== '' ? Number(value) : undefined)
        draft[field] = Number.isFinite(num) ? num : undefined
      } else {
        draft[field] = value === undefined || value === null ? '' : String(value)
      }
    }
    drafts[nodeId] = draft
  }

  // Keep selected node at the top when opened with a node selected.
  if (props.selectedNodeId) {
    list.sort((a, b) => (a.nodeId === props.selectedNodeId ? -1 : b.nodeId === props.selectedNodeId ? 1 : 0))
  }
  tunableNodes.value = list
}

function buildNodeOverride(node: TunableNode): Record<string, unknown> {
  const draft = drafts[node.nodeId] || {}
  const patch: Record<string, unknown> = {}
  for (const field of FIELDS_BY_TYPE[node.type]) {
    const val = draft[field]
    const baseVal = node.baseConfig[field]
    const isNumeric = ['temperature', 'topP', 'maxTokens', 'topK', 'similarityThreshold'].includes(field)
    if (isNumeric) {
      const baseNum = typeof baseVal === 'number' ? baseVal : (baseVal !== undefined && baseVal !== null && baseVal !== '' ? Number(baseVal) : undefined)
      if (val !== undefined && val !== null && val !== baseNum) {
        patch[field] = val
      }
    } else {
      const textVal = typeof val === 'string' ? val : ''
      const baseText = baseVal === undefined || baseVal === null ? '' : String(baseVal)
      if (textVal !== baseText && textVal !== '') {
        patch[field] = textVal
      }
    }
  }
  return patch
}

function nodeHasOverride(nodeId: string): boolean {
  const node = tunableNodes.value.find((item) => item.nodeId === nodeId)
  if (!node) return false
  return Object.keys(buildNodeOverride(node)).length > 0
}

const activeOverrideCount = computed(() =>
  tunableNodes.value.filter((item) => nodeHasOverride(item.nodeId)).length,
)

function resetNode(nodeId: string) {
  const node = tunableNodes.value.find((item) => item.nodeId === nodeId)
  if (!node) return
  const draft: Record<string, any> = {}
  for (const field of FIELDS_BY_TYPE[node.type]) {
    const baseVal = node.baseConfig[field]
    if (['temperature', 'topP', 'maxTokens', 'topK', 'similarityThreshold'].includes(field)) {
      const num = typeof baseVal === 'number' ? baseVal : (baseVal !== undefined && baseVal !== null && baseVal !== '' ? Number(baseVal) : undefined)
      draft[field] = Number.isFinite(num) ? num : undefined
    } else {
      draft[field] = baseVal === undefined || baseVal === null ? '' : String(baseVal)
    }
  }
  drafts[nodeId] = draft
}

async function submitOverrides(overrides: Record<string, Record<string, unknown>>, successText: string) {
  if (!props.canWrite || saving.value) return
  errorMessage.value = ''
  saving.value = true
  try {
    await applySdkWorkflowParamOverrides(props.workflowId, {
      baseRevision: props.baseRevision,
      overrides,
    })
    ElMessage.success(successText)
    emit('applied')
    emit('update:modelValue', false)
  } catch (err: any) {
    errorMessage.value = err?.response?.data?.message || err?.message || '保存热调参数失败，请刷新草稿后重试。'
  } finally {
    saving.value = false
  }
}

async function handleSave() {
  const overrides: Record<string, Record<string, unknown>> = {}
  for (const node of tunableNodes.value) {
    const patch = buildNodeOverride(node)
    if (Object.keys(patch).length > 0) {
      overrides[node.nodeId] = patch
    }
  }
  await submitOverrides(overrides, Object.keys(overrides).length > 0 ? '安全参数热调已保存至草稿，发布后对线上生效' : '已恢复全部节点为代码默认参数')
}

async function handleResetAll() {
  await submitOverrides({}, '已清空所有热调参数并恢复代码默认值')
}

watch(
  () => [props.modelValue, props.graphSpecJson, props.extraJson, props.selectedNodeId] as const,
  ([open]) => {
    if (open) initState()
  },
  { immediate: true },
)
</script>

<style scoped lang="scss">
.sdk-hot-tune-drawer {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.hot-tune-summary {
  display: flex;
  align-items: center;
  gap: 16px;
  font-size: 13px;
  color: var(--text-secondary);
}

.hot-tune-node {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background: var(--surface-subtle, transparent);
}

.hot-tune-node.is-selected {
  border-color: var(--border-focus);
}

.hot-tune-node__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;

  > div {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }

  code {
    font-size: 12px;
    color: var(--text-secondary);
  }
}

.hot-tune-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 8px 12px;
}

.hot-tune-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.hot-tune-footer__right {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
</style>
