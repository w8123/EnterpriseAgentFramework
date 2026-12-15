<template>
  <div class="node-specific-panel">
    <ConfigSection
      title="并行方式"
      :description="isDynamicMap ? '对运行期列表元素动态扇出同一条模板工作分支，并在下游汇合归约' : '从本节点拉出的每条线是一条分支，分支在同一个下游节点汇合'"
    >
      <el-form-item label="模式">
        <el-segmented
          :model-value="isDynamicMap ? 'DYNAMIC_MAP' : 'STATIC'"
          :options="modeOptions"
          block
          @update:model-value="switchMode(String($event))"
        />
      </el-form-item>

      <div v-if="!isDynamicMap" class="parallel-topology-card">
        <div class="parallel-topology-head">
          <strong>当前分支结构</strong>
          <el-tag size="small" :type="topologyOk ? 'success' : 'warning'">
            {{ outgoingBranches.length }} 条分支{{ detectedJoin ? ` · 汇合到 ${nodeLabel(detectedJoin)}` : '' }}
          </el-tag>
        </div>
        <ul v-if="outgoingBranches.length" class="parallel-branch-list">
          <li v-for="(branch, idx) in outgoingBranches" :key="branch.entryId">
            <span class="branch-badge">分支 {{ idx + 1 }}</span>
            <span>{{ branch.chainLabels.join(' → ') }}</span>
          </li>
        </ul>
        <div v-else class="parallel-empty">从本节点右侧拖出至少 2 条连线，并在下游连到同一个节点汇合。</div>
        <div v-if="topologyWarning" class="hint is-warn">{{ topologyWarning }}</div>
      </div>

      <template v-else>
        <div class="parallel-topology-card">
          <div class="parallel-topology-head">
            <strong>动态扇出模板分支</strong>
            <el-tag size="small" :type="dynamicTopologyOk ? 'success' : 'warning'">
              {{ outgoingBranches.length === 1 ? '1 条模板分支' : `${outgoingBranches.length} 条连线` }}
              {{ effectiveDynamicJoin ? ` · 汇合到 ${nodeLabel(effectiveDynamicJoin)}` : '' }}
            </el-tag>
          </div>
          <div v-if="outgoingBranches.length === 1" class="parallel-branch-list">
            <div class="dynamic-chain-preview">
              <span class="branch-badge">模板工作链</span>
              <span>{{ outgoingBranches[0].chainLabels.join(' → ') }}</span>
            </div>
          </div>
          <div v-else class="parallel-empty">从本节点右侧连出 1 条模板工作分支，并在末尾连接到汇合节点。</div>
          <div v-if="dynamicTopologyWarning" class="hint is-warn">{{ dynamicTopologyWarning }}</div>
        </div>

        <el-form-item label="扇出集合表达式">
          <StudioVariableSelect
            :model-value="config.itemsExpression || ''"
            :variable-options="variableOptions"
            placeholder="如 params.topics 或 nodeOutput.plan.subtasks"
            @update:model-value="write({ itemsExpression: String($event || '') })"
          />
        </el-form-item>

        <div class="alias-grid">
          <el-form-item label="当前元素变量名">
            <el-input
              :model-value="config.itemAlias || 'item'"
              placeholder="item"
              @update:model-value="write({ itemAlias: String($event || '').trim() || 'item' })"
            />
          </el-form-item>
          <el-form-item label="当前索引变量名">
            <el-input
              :model-value="config.indexAlias || 'index'"
              placeholder="index"
              @update:model-value="write({ indexAlias: String($event || '').trim() || 'index' })"
            />
          </el-form-item>
        </div>

        <div class="alias-grid">
          <el-form-item label="最大扇出项数">
            <div class="inline-field">
              <el-input-number
                :model-value="config.maxItems ?? 32"
                :min="1"
                :max="64"
                @update:model-value="write({ maxItems: Math.max(1, Math.min(64, Math.floor(Number($event || 32)))) })"
              />
              <span class="hint-inline">最多 64 项</span>
            </div>
          </el-form-item>
          <el-form-item label="汇合节点">
            <el-select
              :model-value="config.joinNodeId || undefined"
              clearable
              filterable
              :placeholder="autoDetectedDynamicJoin ? `自动识别：${nodeLabel(autoDetectedDynamicJoin)}` : '选择下游汇合节点'"
              style="width: 100%"
              @update:model-value="write({ joinNodeId: $event ? String($event) : undefined })"
            >
              <el-option
                v-for="item in joinNodeCandidates"
                :key="item.id"
                :label="`${item.data.label || item.id} (${item.id})`"
                :value="item.id"
              />
            </el-select>
          </el-form-item>
        </div>
      </template>

      <el-form-item label="同时运行">
        <div class="inline-field">
          <el-input-number
            :model-value="config.maxConcurrency"
            :min="1"
            :max="concurrencyMax"
            @update:model-value="write({ maxConcurrency: Math.max(1, Math.min(concurrencyMax, Math.floor(Number($event || 1)))) })"
          />
          <span class="hint-inline">条分支（最多 {{ concurrencyMax }}）</span>
        </div>
      </el-form-item>
      <el-form-item label="分支失败时">
        <el-radio-group
          :model-value="config.failureMode"
          @update:model-value="write({ failureMode: $event === 'CONTINUE' ? 'CONTINUE' : 'FAIL_FAST' })"
        >
          <el-radio value="FAIL_FAST">整体失败（立即停止其余分支）</el-radio>
          <el-radio value="CONTINUE">继续汇合（保留成功分支结果）</el-radio>
        </el-radio-group>
      </el-form-item>
      <div v-if="!isDynamicMap" class="hint">
        各分支在独立的变量副本上运行，完成后按连线顺序合并节点输出与业务变量。
        汇合节点可通过 <code>nodeOutput.{{ nodeId || '本节点' }}.branches</code> / <code>.succeeded</code> / <code>.failed</code> 读取汇总结果。
        分支里不能放回复、用户输入、交互、人工确认、页面动作或另一个并行节点。
      </div>
      <div v-else class="hint">
        每个集合元素会并发运行一次模板工作链，链内通过 <code>var.{{ config.itemAlias || 'item' }}</code> 与
        <code>var.{{ config.indexAlias || 'index' }}</code> 读取当前元素与索引；可搭配画布全局「状态归约策略」（如 <code>append</code> / <code>sum</code>）把各子任务结果归并到同一业务变量。
      </div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import type { CanvasEdge, CanvasNode, CanvasNodeData, ParallelNodeConfig, StudioVariableOption } from '@/types/studio'
import { normalizeParallelConfig } from '@/utils/studio/defaults'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  canvasNodes?: CanvasNode[]
  canvasEdges?: CanvasEdge[]
  variableOptions?: Array<string | StudioVariableOption>
}>()

const modeOptions = [
  { label: '静态多路分支', value: 'STATIC' },
  { label: '动态集合扇出', value: 'DYNAMIC_MAP' },
]

const config = computed<ParallelNodeConfig>(() => normalizeParallelConfig(props.data.parallelConfig))
const isDynamicMap = computed(() => config.value.mode === 'DYNAMIC_MAP')
const concurrencyMax = computed(() => (isDynamicMap.value ? 8 : 4))

function write(patch: Partial<ParallelNodeConfig>) {
  props.data.parallelConfig = normalizeParallelConfig({ ...config.value, ...patch })
}

function switchMode(nextMode: string) {
  if (nextMode === 'DYNAMIC_MAP') {
    write({
      mode: 'DYNAMIC_MAP',
      itemsExpression: config.value.itemsExpression || '',
      itemAlias: config.value.itemAlias || 'item',
      indexAlias: config.value.indexAlias || 'index',
      maxItems: config.value.maxItems ?? 32,
      joinNodeId: config.value.joinNodeId || autoDetectedDynamicJoin.value || undefined,
    })
  } else {
    props.data.parallelConfig = normalizeParallelConfig({
      maxConcurrency: Math.min(4, config.value.maxConcurrency || 4),
      failureMode: config.value.failureMode,
    })
  }
}

function nodeLabel(id: string) {
  const found = (props.canvasNodes || []).find((n) => n.id === id)
  return found?.data.label || id
}

const joinNodeCandidates = computed(() =>
  (props.canvasNodes || []).filter((n) => n.id !== props.nodeId && n.data.kind !== 'start' && n.data.kind !== 'end'),
)

const outgoingBranches = computed(() => {
  if (!props.nodeId || !props.canvasEdges?.length) return []
  const edges = props.canvasEdges
  const starts = edges.filter((e) => e.source === props.nodeId && e.target).map((e) => e.target)
  const incomingCount = new Map<string, number>()
  for (const edge of edges) {
    if (edge.target) incomingCount.set(edge.target, (incomingCount.get(edge.target) || 0) + 1)
  }
  return starts.map((entryId) => {
    const chain: string[] = []
    let cur: string | undefined = entryId
    const visited = new Set<string>()
    let joinCandidate: string | null = null
    while (cur && !visited.has(cur) && cur !== 'end' && chain.length < 16) {
      visited.add(cur)
      if (config.value.joinNodeId && cur === config.value.joinNodeId && cur !== entryId) {
        joinCandidate = cur
        break
      }
      if (!isDynamicMap.value && (incomingCount.get(cur) || 0) > 1 && cur !== entryId) {
        joinCandidate = cur
        break
      }
      chain.push(cur)
      const nextEdge = edges.find((e) => e.source === cur)
      cur = nextEdge?.target
    }
    return {
      entryId,
      joinCandidate,
      chainIds: chain,
      chainLabels: chain.map(nodeLabel),
    }
  })
})

const autoDetectedDynamicJoin = computed(() => {
  if (outgoingBranches.value.length !== 1) return ''
  const ids = outgoingBranches.value[0].chainIds
  return ids.length >= 2 ? ids[ids.length - 1] : ''
})

const effectiveDynamicJoin = computed(() => config.value.joinNodeId || autoDetectedDynamicJoin.value)

const detectedJoin = computed(() => {
  const candidates = outgoingBranches.value.map((b) => b.joinCandidate).filter(Boolean) as string[]
  if (candidates.length < 2 || candidates.length !== outgoingBranches.value.length) return ''
  return candidates.every((id) => id === candidates[0]) ? candidates[0] : ''
})

const topologyWarning = computed(() => {
  if (outgoingBranches.value.length < 2) return '至少需要从本节点连出 2 条分支。'
  if (outgoingBranches.value.length > 8) return '并行节点最多支持 8 条分支。'
  if (!detectedJoin.value) return '请确保所有分支最终连向同一个下游汇合节点。'
  return ''
})

const dynamicTopologyWarning = computed(() => {
  if (outgoingBranches.value.length < 1) return '请从本节点连出 1 条模板工作分支。'
  if (outgoingBranches.value.length > 1) return '动态集合扇出只需连出 1 条模板工作分支，运行期会按集合元素自动扇出多份实例。'
  if (!config.value.itemsExpression?.trim()) return '请选择或输入运行期集合表达式（例如 params.topics）。'
  return ''
})

const topologyOk = computed(() => outgoingBranches.value.length >= 2 && outgoingBranches.value.length <= 8 && !!detectedJoin.value)
const dynamicTopologyOk = computed(() => outgoingBranches.value.length === 1 && !!config.value.itemsExpression?.trim())
</script>

<style scoped lang="scss">
.parallel-topology-card {
  display: grid;
  gap: 8px;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-solid-control);
}

.parallel-topology-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.parallel-branch-list {
  display: grid;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;

  li,
  .dynamic-chain-preview {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    color: var(--text-secondary);
  }
}

.alias-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.branch-badge {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--surface-glass-selected);
  color: var(--brand-primary);
  font-size: 11px;
  font-weight: 600;
}

.parallel-empty {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.inline-field {
  display: flex;
  align-items: center;
  gap: 8px;
}

.hint {
  margin-top: 6px;
  font-size: 12px;
  color: var(--text-muted);
  line-height: 1.5;
}

.hint.is-warn {
  margin-top: 0;
  color: var(--status-warning);
}

.hint-inline {
  font-size: 12px;
  color: var(--text-muted);
}
</style>
