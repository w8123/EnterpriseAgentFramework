<template>
  <div class="node-specific-panel">
    <ConfigSection title="并行方式" description="从本节点拉出的每条线是一条分支，分支在同一个下游节点汇合">
      <div class="parallel-topology-card">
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

      <el-form-item label="同时运行">
        <div class="inline-field">
          <el-input-number
            :model-value="config.maxConcurrency"
            :min="1"
            :max="4"
            @update:model-value="write({ maxConcurrency: Math.max(1, Math.min(4, Math.floor(Number($event || 1)))) })"
          />
          <span class="hint-inline">条分支（最多 4）</span>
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
      <div class="hint">
        各分支在独立的变量副本上运行，完成后按连线顺序合并节点输出与业务变量。
        汇合节点可通过 <code>nodeOutput.{{ nodeId || '本节点' }}.branches</code> / <code>.succeeded</code> / <code>.failed</code> 读取汇总结果。
        分支里不能放回复、用户输入、交互、人工确认、页面动作或另一个并行节点。
      </div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import ConfigSection from './ConfigSection.vue'
import type { CanvasEdge, CanvasNode, CanvasNodeData, ParallelNodeConfig } from '@/types/studio'
import { normalizeParallelConfig } from '@/utils/studio/defaults'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  canvasNodes?: CanvasNode[]
  canvasEdges?: CanvasEdge[]
}>()

const config = computed<ParallelNodeConfig>(() => normalizeParallelConfig(props.data.parallelConfig))

function write(patch: Partial<ParallelNodeConfig>) {
  props.data.parallelConfig = normalizeParallelConfig({ ...config.value, ...patch })
}

function nodeLabel(id: string) {
  const found = (props.canvasNodes || []).find((n) => n.id === id)
  return found?.data.label || id
}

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
    while (cur && !visited.has(cur) && chain.length < 16) {
      visited.add(cur)
      if ((incomingCount.get(cur) || 0) > 1 && cur !== entryId) {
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
      chainLabels: chain.map(nodeLabel),
    }
  })
})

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

const topologyOk = computed(() => outgoingBranches.value.length >= 2 && outgoingBranches.value.length <= 8 && !!detectedJoin.value)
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

  li {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    color: var(--text-secondary);
  }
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
