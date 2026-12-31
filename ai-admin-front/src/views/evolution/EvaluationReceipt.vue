<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getWorkflowWorkingCopy } from '@/api/workflow'
import { PLATFORM_PERMISSION_WORKFLOW_READ } from '@/auth/platformAccess'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { WorkflowImprovementReview } from '@/types/workflow'
import { reviewError, type CanAccess } from './sopReview'
import type { WorkItem } from './evolutionModel'

const props = defineProps<{ row: WorkItem; canAccess: CanAccess }>()
const emit = defineEmits<{ checked: [review: WorkflowImprovementReview] }>()
const router = useRouter()
const route = useRoute()
const { value: item, kind } = props.row
const verified = ref<WorkflowImprovementReview>()
const loading = ref(false)
const error = ref('')
const lifetime = new AbortController()
const query = route.query

// A return link can locate a row. Only the current server-side draft receipt can attest an experiment.
async function check() {
  if (loading.value || !item.workflowId || !props.canAccess(PLATFORM_PERMISSION_WORKFLOW_READ, item.projectCode)) return
  loading.value = true
  verified.value = undefined
  error.value = ''
  try {
    const { data } = await getWorkflowWorkingCopy(item.workflowId, { signal: lifetime.signal, errorFeedback: 'local' })
    if (lifetime.signal.aborted) return
    const review = data.improvementReview
    if (data.workflowId !== item.workflowId || data.projectCode !== item.projectCode || !review ||
        (query.evolutionFromStudio === '1' && review.evidenceId !== query.evolutionItem) ||
        review.revision !== data.revision || review.revision !== query.evolutionRevision ||
        (kind === 'suggestion' && (review.kind !== 'FLOW_SOP' || review.evidenceId !== query.evolutionItem ||
          item.workflowVersionId !== review.baselineVersionId || data.activeVersion?.id !== review.baselineVersionId)) ||
        (kind === 'hotspot' && (review.kind !== 'FLOW_NEW' || !!review.baselineVersionId || !!data.activeVersion))) {
      throw new Error('当前修订已变化、已发布或与返回记录不符。请重新核对工作流版本。')
    }
    if (query.evolutionExperiment && String(review.evaluation.experimentId) !== query.evolutionExperiment) {
      throw new Error('返回的实验与本次修订的最新评测不一致。请在评测页核对。')
    }
    verified.value = review
    emit('checked', review)
  } catch (cause) {
    if (!lifetime.signal.aborted) error.value = reviewError(cause)
  } finally {
    if (!lifetime.signal.aborted) loading.value = false
  }
}
function studio() {
  if (!item.workflowId || !props.canAccess(PLATFORM_PERMISSION_WORKFLOW_READ, item.projectCode)) return
  const path = '/workflows/' + encodeURIComponent(item.workflowId) + '/studio'
  window.open(router.resolve(path).href, '_blank', 'noopener')
}
onMounted(check)
onBeforeUnmount(() => lifetime.abort())
</script>

<template>
  <section class="receipt" aria-label="当前草稿评测">
    <p v-if="loading" role="status">正在检查草稿修订和评测记录…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="verified">
      <strong>{{ verified.evaluation.passed ? '本次修订评测通过' : '本次修订尚未通过评测' }}
        <span v-if="verified.evaluation.experimentId"> · 实验 #{{ verified.evaluation.experimentId }}</span>
      </strong>
      <p>草稿修订 {{ verified.revision }} · {{ verified.evaluation.message }}</p>
      <p v-if="verified.rehearsal">审批演练未发送审批或业务请求。演练通过后请在 Studio 人工发布，核对助手引用。上线后另查真实审批与业务回执。</p>
    </template>
    <div>
      <LiquidGlassButton size="small" link :disabled="loading" @click="check">刷新评测记录</LiquidGlassButton>
      <LiquidGlassButton size="small" link @click="studio">在 Studio 核对修订</LiquidGlassButton>
    </div>
  </section>
</template>

<style scoped>
.receipt { border-left: 3px solid var(--brand-primary); background: var(--surface-hover); padding: 12px 16px; margin-bottom: 18px; }
p { margin: 5px 0; font-size: 13px; line-height: 1.6; }
[role="alert"] { color: var(--status-warning); }
</style>
