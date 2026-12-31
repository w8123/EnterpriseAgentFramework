<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  analyzeSop, getSopEffects, previewSopDraft, saveSopDraft,
  type EvolutionSopSuggestion, type SopAnalysis, type SopEffects, type SopPreview, type SopVersionStats,
} from '@/api/flowEvolution'
import {
  PLATFORM_PERMISSION_AGENT_EVALUATE,
  PLATFORM_PERMISSION_MODEL_READ,
  PLATFORM_PERMISSION_RUNOPS_READ,
  PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
} from '@/auth/platformAccess'
import { sopAction } from '@/utils/sopPresentation'
import { evaluationPath, formatLatencySec } from './evolutionModel'
import { evidenceRequest, reviewError, type CanAccess } from './sopReview'

const props = defineProps<{ item: EvolutionSopSuggestion; days: number; canAccess: CanAccess; previous?: { revision: string; evidenceId: string } }>()
const emit = defineEmits<{ close: []; trace: [id: string]; saved: [draft: { revision: string; evidenceId: string }] }>()
const router = useRouter()
const request = evidenceRequest(props.item, props.days)
const preview = ref<SopPreview>()
const effects = ref<SopEffects>()
const analysis = ref<SopAnalysis>()
const analyzing = ref(false)
const analysisError = ref('')
const loading = ref(false)
const comparing = ref(false)
const confirming = ref(false)
const saving = ref(false)
const saved = ref<{ revision: string; evidenceId: string }>()
const error = ref('')
const effectError = ref('')
const lifetime = new AbortController()
const can = (permission: string) => props.canAccess(permission, request.projectCode)
const canSave = computed(() => preview.value?.canApply === true && !!preview.value?.proposalId
  && !!preview.value?.baseRevision && !!preview.value?.changes.length && !error.value && !saved.value
  && can(PLATFORM_PERMISSION_WORKFLOW_WRITE) && !analyzing.value)
const outcomes = { IMPROVED: '与成功调整一致', UNCHANGED: '步骤不变', REVIEW: '需复核' }
const metrics = [
  ['runs', '流程运行'], ['changedRuns', '发生调整'], ['successRate', '运行完成率'],
  ['changeRate', '调整占比'], ['avgLatencyMs', '平均耗时'], ['avgTokens', '平均 Token'],
] as const

function metric(stats: SopVersionStats, key: typeof metrics[number][0]) {
  const value = stats[key]
  if (value == null) return '—'
  if (key === 'successRate' || key === 'changeRate') return value.toLocaleString('zh-CN', { maximumFractionDigits: 2 }) + '%'
  if (key === 'avgLatencyMs') return value === 0 ? '0ms' : formatLatencySec(value)
  return value.toLocaleString('zh-CN', { maximumFractionDigits: 1 })
}

async function loadPreview() {
  if (loading.value || saving.value) return
  confirming.value = false
  loading.value = true
  preview.value = undefined
  analysis.value = undefined
  analysisError.value = ''
  error.value = ''
  try {
    const { data } = await previewSopDraft(request, lifetime.signal)
    if (lifetime.signal.aborted) return
    if (data?.workflowId !== request.workflowId || data.workflowVersionId !== request.workflowVersionId
      || data.nodeId !== request.nodeId || data.action !== request.action) {
      throw new Error('建议的流程版本或节点已变化，请刷新建议列表。')
    }
    preview.value = data
    if (props.previous && props.previous.revision === data.baseRevision) saved.value = props.previous
  } catch (cause) {
    if (!lifetime.signal.aborted) error.value = reviewError(cause)
  } finally {
    loading.value = false
  }
}

async function analyze() {
  if (!can(PLATFORM_PERMISSION_MODEL_READ) || analyzing.value || confirming.value || saving.value || saved.value) return
  analyzing.value = true
  analysisError.value = ''
  try {
    const { data } = await analyzeSop(request, lifetime.signal)
    if (!lifetime.signal.aborted) analysis.value = data
  } catch (cause) {
    if (!lifetime.signal.aborted) analysisError.value = reviewError(cause)
  } finally {
    analyzing.value = false
  }
}

async function compare() {
  if (comparing.value) return
  comparing.value = true
  effectError.value = ''
  try {
    const { data } = await getSopEffects(request, lifetime.signal)
    if (lifetime.signal.aborted) return
    if (data?.baseline?.workflowVersionId !== request.workflowVersionId || !data.current) {
      throw new Error('当前无法核对基线版本。')
    }
    effects.value = data
  } catch (cause) {
    if (!lifetime.signal.aborted) effectError.value = reviewError(cause)
  } finally {
    comparing.value = false
  }
}

async function save() {
  const plan = preview.value
  if (!plan || !confirming.value || !canSave.value || saving.value) return
  saving.value = true
  try {
    const { data } = await saveSopDraft({
      ...request, baseRevision: plan.baseRevision, proposalId: plan.proposalId, confirmed: true,
    })
    if (lifetime.signal.aborted) return
    if (data?.workflowId !== request.workflowId || !data.revision || !data.evidenceId) throw new Error('无法核实保存结果，请到 Studio 检查当前草稿。')
    saved.value = { revision: data.revision, evidenceId: data.evidenceId }
    emit('saved', saved.value)
  } catch (cause) {
    if (!lifetime.signal.aborted) error.value = reviewError(cause)
  } finally {
    saving.value = false
    confirming.value = false
  }
}

function navigate(target: 'studio' | 'eval') {
  if (target === 'eval' && (!can(PLATFORM_PERMISSION_AGENT_EVALUATE) || !saved.value)) return
  const path = target === 'studio'
    ? '/workflows/' + encodeURIComponent(request.workflowId) + '/studio?nodeId=' + encodeURIComponent(request.nodeId)
    : evaluationPath({ ...request, ...saved.value!, baseline: request.workflowVersionId, suggestionId: props.item.id })
  window.open(router.resolve(path).href, '_blank', 'noopener')
}

onMounted(() => {
  void loadPreview()
  void compare()
})
onBeforeUnmount(() => lifetime.abort())
</script>

<template>
  <AppDrawer :model-value="true" title="审阅流程改进" size="min(640px, 100vw)"
    :close-on-click-modal="!saving" :close-on-press-escape="!saving" :show-close="!saving"
    @update:model-value="!saving && $emit('close')">
    <div class="draft-review">
      <section>
        <h3>{{ preview?.nodeName || item.nodeId }} · {{ sopAction(item.action) }}</h3>
        <p>{{ item.projectCode }} · {{ item.agentId }} · {{ item.toolName }} · 版本 ID {{ item.workflowVersionId }} · 节点 {{ item.nodeId }}</p>
        <p>近 {{ days }} 天有 {{ preview?.count ?? item.count }} 次运行出现同类调整。</p>
        <LiquidGlassButton v-if="(preview?.traceId || item.traceId) && can(PLATFORM_PERMISSION_RUNOPS_READ)" link
          @click="$emit('trace', preview?.traceId || item.traceId)">查看示例运行</LiquidGlassButton>
      </section>

      <p v-if="loading" role="status">正在核对运行证据与当前草稿…</p>
      <template v-if="preview">
        <section v-if="can(PLATFORM_PERMISSION_MODEL_READ) && (analysis || (!saved && !error))">
          <template v-if="analysis">
            <h3>{{ analysis.source === 'MODEL' ? 'AI 归因参考' : '规则分析 · 未使用模型结果' }}</h3>
            <p>{{ analysis.reason }}</p>
            <p>{{ analysis.advice }}</p>
          </template>
          <template v-else>
            <LiquidGlassButton :disabled="analyzing || confirming" :loading="analyzing" size="small" @click="analyze">AI 分析原因</LiquidGlassButton>
            <p>按需调用智能体模型分析调整类型和次数，分析不会更改候选草稿。</p>
            <p v-if="analysisError" role="alert">{{ analysisError }}</p>
          </template>
        </section>
        <section>
          <h3>候选修改</h3>
          <p>{{ preview.summary }}</p>
          <table v-if="preview.changes.length" aria-label="候选草稿变更">
            <thead><tr><th>字段</th><th>当前</th><th>修改后</th></tr></thead>
            <tbody>
              <tr v-for="change in preview.changes" :key="change.field">
                <th>{{ change.field }}</th><td>{{ change.before || '—' }}</td><td>{{ change.after || '—' }}</td>
              </tr>
            </tbody>
          </table>
          <p v-if="preview.benefit"><b>预期收益</b>　{{ preview.benefit }}</p>
          <p v-if="preview.risk"><b>风险</b>　{{ preview.risk }}</p>
          <p v-if="!preview.canApply" role="alert">{{ preview.blockedReason || '这条建议需要在 Studio 手动核对。' }}</p>
          <p v-else-if="!can(PLATFORM_PERMISSION_WORKFLOW_WRITE)">当前账号只有查看权限，保存草稿需要工作流编辑权限。</p>
        </section>

        <section v-if="preview.historicalCases?.length">
          <h3>历史样本对照 · {{ preview.historicalCases.length }} 次</h3>
          <p>根据已记录的决策推演步骤差异，未重放业务请求。</p>
          <details v-for="(sample, index) in preview.historicalCases" :key="sample.traceId">
            <summary>样本 {{ index + 1 }} · {{ outcomes[sample.outcome] }} · 原运行{{ sample.status === 'COMPLETED' ? '完成' : '失败' }} · {{ formatLatencySec(sample.latencyMs) }}</summary>
            <p>原步骤　{{ sample.before }}</p>
            <p>候选步骤　{{ sample.after }}</p>
            <LiquidGlassButton v-if="sample.traceId && can(PLATFORM_PERMISSION_RUNOPS_READ)" link @click="$emit('trace', sample.traceId)">核对运行</LiquidGlassButton>
          </details>
        </section>
      </template>

      <section>
        <h3>版本对比与发布</h3>
        <p>在 Studio 的「版本记录」核对结构变更。
          {{ can(PLATFORM_PERMISSION_AGENT_EVALUATE)
            ? '保存后再对比评测，评测页会核对来源版本与已保存的修订。'
            : '请由有评测权限的人员比较来源版本和当前草稿。' }}
          {{ can(PLATFORM_PERMISSION_WORKFLOW_PUBLISH) ? '验证通过后在 Studio 手动发布，随后核对助手引用和发布版本。' : '验证通过后交由有发布权限的人员在 Studio 发布。' }}</p>
        <p v-if="saved">草稿修订　{{ saved.revision }}。只读评测至少提供一条成功用例，核对准确答复（answerEquals）或完整结构化结果（metadataEquals.structuredOutput），负例需明确错误码。带审批的流程使用模拟回执，在两个版本上演练批准、拒绝和工具失败。</p>
        <div class="actions">
          <LiquidGlassButton size="small" @click="navigate('studio')">在 Studio 查看节点</LiquidGlassButton>
          <LiquidGlassButton v-if="saved && can(PLATFORM_PERMISSION_AGENT_EVALUATE)" size="small" @click="navigate('eval')">对比评测</LiquidGlassButton>
        </div>
      </section>

      <section>
        <div class="actions">
          <h3>发布后效果</h3>
          <LiquidGlassButton size="small" link :loading="comparing" :disabled="comparing" @click="compare">刷新效果</LiquidGlassButton>
        </div>
        <p>完成率只统计运行状态。请核对助手是否引用了对应版本，并检查实际业务结果。</p>
        <p v-if="effectError" role="alert">{{ effectError }}</p>
        <p v-else-if="comparing" role="status">正在读取版本运行指标…</p>
        <template v-else-if="effects">
          <p v-if="effects.pinnedVersionId == null">当前助手没有生效的流程引用。</p>
          <p v-else-if="effects.pinnedVersionId && effects.pinnedVersionId !== effects.current.workflowVersionId">
            助手仍引用 #{{ effects.pinnedVersionId }}，等待更新引用。最新发布版本尚未在这个助手生效。
          </p>
          <p v-else-if="effects.pinnedVersionId">助手当前引用 #{{ effects.pinnedVersionId }}。</p>
          <p v-if="effects.current.workflowVersionId === effects.baseline.workflowVersionId">当前发布版本仍为来源版本，发布新版本并产生运行后再比较。</p>
          <template v-else>
            <p>{{ effects.sufficient ? '近 ' + days + ' 天的实际运行统计，差异也可能来自其他改动。' : '引用不一致或运行样本不足，暂不判断趋势。' }}</p>
            <table aria-label="工作流版本运行对比">
              <thead><tr><th>指标</th><th>来源 #{{ effects.baseline.workflowVersionId }}</th><th>当前 #{{ effects.current.workflowVersionId }}</th></tr></thead>
              <tbody>
                <tr v-for="[key, label] in metrics" :key="key">
                  <th>{{ label }}</th><td>{{ metric(effects.baseline, key) }}</td><td>{{ metric(effects.current, key) }}</td>
                </tr>
              </tbody>
            </table>
          </template>
        </template>
      </section>
    </div>

    <template #footer>
      <div class="review-footer">
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-else-if="saved" role="status">候选草稿已保存，尚未发布。请在 Studio 核对变更并完成评测。</p>
        <div class="actions">
          <LiquidGlassButton v-if="error" @click="loadPreview">重新预览</LiquidGlassButton>
          <LiquidGlassButton v-else-if="saved" type="primary" @click="navigate('studio')">打开已保存草稿</LiquidGlassButton>
          <LiquidGlassButton v-else-if="canSave" type="primary" :disabled="confirming" @click="confirming = true">保存候选草稿</LiquidGlassButton>
          <LiquidGlassButton v-else @click="$emit('close')">关闭</LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDrawer>
  <AppDialog v-if="canSave" v-model="confirming" title="保存候选草稿" width="min(440px, 94vw)"
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
    <div class="review-footer">
      确认将预览的 {{ preview?.changes.length }} 处修改保存到「{{ item.toolName }}」的当前草稿？线上版本保持不变。
      <p>{{ item.projectCode }} · 版本 ID {{ item.workflowVersionId }} · 节点 {{ item.nodeId }}</p>
    </div>
    <template #footer>
      <LiquidGlassButton :disabled="saving" @click="confirming = false">返回核对</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="saving" :disabled="saving" @click="save">确认保存草稿</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.draft-review, .review-footer {
  font-size: 14px;
  line-height: 1.65;
  color: var(--text-primary);
  overflow-wrap: anywhere;
  p { margin: 5px 0 10px; color: var(--text-secondary); }
  [role="alert"] { color: var(--status-danger); }
  [role="status"] { color: var(--brand-on-surface); }
}
section + section { margin-top: 16px; padding-top: 16px; border-top: 1px solid var(--border-divider); }
h3 { margin: 0; font-size: 15px; }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.review-footer {
  text-align: start;
  .actions { justify-content: flex-end; }
}
table { border-collapse: collapse; width: 100%; table-layout: fixed; margin: 8px 0 14px; font-size: 13px; font-variant-numeric: tabular-nums; }
th, td { border-bottom: 1px solid var(--border-divider); padding: 8px 4px; text-align: start; white-space: pre-wrap; }
th { font-weight: 550; }
td:last-child { color: var(--brand-on-surface); }
details { margin: 6px 0; }
summary { cursor: pointer; color: var(--brand-on-surface); }
</style>
