<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  proposeSopExperience,
  reviewSopExperience,
  type EvolutionSopSuggestion,
  type SopExperience,
  type SopScope,
} from '@/api/flowEvolution'
import {
  PLATFORM_PERMISSION_AGENT_PUBLISH as publish,
  PLATFORM_PERMISSION_AGENT_READ as read,
  PLATFORM_PERMISSION_AGENT_WRITE as write,
  PLATFORM_PERMISSION_RUNOPS_READ as runs,
  PLATFORM_PERMISSION_WORKFLOW_READ as workflows,
} from '@/auth/platformAccess'
import { formatDateTime } from '@/utils/dateTime'
import { experienceStatus as status } from './evolutionModel'
import { sopAction } from '@/utils/sopPresentation'
import SopDraftReview from './SopDraftReview.vue'
import { evidenceRequest, reviewError, scopeKey, type CanAccess } from './sopReview'

const props = defineProps<{
  item: EvolutionSopSuggestion | SopExperience
  records: SopExperience[]
  recordsReady: boolean
  saved?: { revision: string; evidenceId: string }
  days: number
  canAccess: CanAccess
}>()
const emit = defineEmits<{ changed: [value: SopExperience]; reload: []; saved: [draft: { revision: string; evidenceId: string }] }>()
const router = useRouter()
const draft = ref<EvolutionSopSuggestion>()
const selected = ref<EvolutionSopSuggestion | SopExperience>()
const experience = computed(() => selected.value && 'status' in selected.value ? selected.value : undefined)

const experienceActions = new Set(['SKIP', 'ADJUST', 'ADVANCE', 'READ', 'RETRY'])
const previous = computed(() => props.records.find(record => scopeKey(record) === scopeKey(props.item)))
const busy = ref(false)
const decision = ref<'APPROVE' | 'REVOKE'>()
const result = ref('')
const error = ref('')
const lifetime = new AbortController()

function readable(item: SopScope) {
  return scopeKey(item) === scopeKey(props.item) && props.canAccess(read, item.projectCode)
}

function scope(item: SopScope) {
  return [item.projectCode, item.agentId, item.toolName || item.workflowId, '版本 ID ' + item.workflowVersionId,
    '节点 ' + item.nodeId].join(' · ')
}

function showStudio(item: SopScope) {
  if (!readable(item) || !props.canAccess(workflows, item.projectCode)) return
  const path = '/workflows/' + encodeURIComponent(item.workflowId) + '/studio?nodeId=' + encodeURIComponent(item.nodeId)
  window.open(router.resolve(path).href, '_blank', 'noopener')
}

function showVersions(item: SopScope) {
  if (readable(item)) window.open(router.resolve('/agent/' + encodeURIComponent(item.agentId) + '/edit?tab=versions').href,
    '_blank', 'noopener')
}

function open(item?: EvolutionSopSuggestion | SopExperience) {
  if (busy.value) return
  decision.value = undefined
  error.value = ''
  result.value = ''
  selected.value = item
}

function example(item: SopScope, traceId: string) {
  if (traceId && props.canAccess(runs, item.projectCode)) void router.push('/runops/' + encodeURIComponent(traceId))
}

function canPropose(item: EvolutionSopSuggestion) {
  return experienceActions.has(item.action) && props.recordsReady && readable(item) && props.canAccess(write, item.projectCode)
    && (!previous.value || previous.value.status === 'REVOKED')
}

async function save() {
  const item = selected.value
  const act = decision.value
  if (!item || busy.value || !readable(item) || error.value) return
  if ('status' in item) {
    if (!act || !props.canAccess(publish, item.projectCode) || item.status === 'REVOKED'
        || (act === 'APPROVE' && item.status !== 'PENDING')) return
  } else if (!canPropose(item)) return
  busy.value = true
  result.value = ''
  try {
    const { data } = 'status' in item
      ? await reviewSopExperience(item.id, { projectCode: item.projectCode, version: item.version, decision: act! })
      : await proposeSopExperience(evidenceRequest(item, props.days))
    if (lifetime.signal.aborted) return
    if (!data || scopeKey(data) !== scopeKey(item) || !readable(data) || ('status' in item && data.id !== item.id)) {
      throw new Error('无法核对审核结果，请刷新经验列表。')
    }
    emit('changed', data)
    selected.value = data
    result.value = { PENDING: '候选已生成，等待人工审核。', ACTIVE: '已启用，后续智能执行可参考这条经验。', REVOKED: '已撤销，后续智能执行不再使用这条经验。' }[data.status]
  } catch (cause) {
    if (!lifetime.signal.aborted) error.value = reviewError(cause)
  } finally {
    busy.value = false
    decision.value = undefined
  }
}

onBeforeUnmount(() => lifetime.abort())
</script>

<template>
  <section class="sop-suggestions">
    <h3>{{ sopAction(item.action) }} · {{ item.count }} 次运行</h3>
    <small>{{ scope(item) }}</small>
    <template v-if="'status' in item">
      <p>企业执行经验 · {{ status[item.status] }} · 不受当前统计周期限制</p>
      <p v-if="item.status !== 'PENDING'">提示 {{ item.usedCount }} 次，其中 {{ item.matchedCount }} 次采纳同类调整。需结合实际业务结果判断效果。</p>
      <LiquidGlassButton @click="open(item)">
        {{ item.status === 'PENDING' && canAccess(publish, item.projectCode) ? '审核经验' : '查看经验' }}
      </LiquidGlassButton>
    </template>
    <template v-else>
      <p>近 {{ days }} 天内，同一版本和节点每次运行只计一次。请对照未调整的运行，核对该做法是否只适用于部分请求。</p>
      <div class="suggestion-actions">
        <LiquidGlassButton v-if="item.traceId && canAccess(runs, item.projectCode)" link
          @click="example(item, item.traceId)">查看运行</LiquidGlassButton>
        <LiquidGlassButton v-if="item.workflowId && canAccess(workflows, item.projectCode)" link
          @click="showStudio(item)">在 Studio 核对</LiquidGlassButton>
        <LiquidGlassButton v-if="item.agentId && readable(item)" link @click="showVersions(item)">助手版本记录</LiquidGlassButton>
      </div>
      <section v-if="canAccess(workflows, item.projectCode)" class="choice">
        <h3>核对流程改动</h3>
        <p>对照历史样本，检查适用范围、候选修改和发布后的运行指标。保存草稿后再评测本次修订。</p>
        <LiquidGlassButton type="primary" @click="draft = item">预览改进</LiquidGlassButton>
      </section>
      <p v-else>预览改动和对照版本需要工作流查看权限。</p>
      <section v-if="canPropose(item) || previous" class="choice">
        <h3>保留判断依据</h3>
        <p>经审核启用后，助手执行这个版本时可参考经验。原流程的审批和执行约束保持不变。</p>
        <LiquidGlassButton v-if="canPropose(item)" @click="open(item)">提炼经验</LiquidGlassButton>
        <LiquidGlassButton v-else-if="previous" @click="open(previous)">经验{{ status[previous.status] }}</LiquidGlassButton>
      </section>
    </template>
  </section>

  <SopDraftReview v-if="draft && readable(draft) && canAccess(workflows, draft.projectCode)"
    :item="draft" :days="days" :can-access="canAccess" :previous="saved" @close="draft = undefined"
    @saved="$emit('saved', $event)" @trace="example(draft, $event)" />

  <AppDrawer v-if="selected && readable(selected)" :model-value="true" size="min(530px, 100vw)"
    :title="experience ? '企业执行经验' : '提炼企业执行经验'" :close-on-click-modal="!busy"
    :close-on-press-escape="!busy" :show-close="!busy" @update:model-value="open()">
    <div class="experience-review">
      <section>
        <strong>{{ experience ? status[experience.status] : '改进建议' }} · {{ sopAction(selected.action) }}</strong>
        <p>{{ 'advice' in selected ? selected.advice : selected.suggestion }}</p>
        <small v-if="experience">生成于 {{ formatDateTime(experience.createdAt) }}
          <template v-if="experience.reviewedAt"> · 处理于 {{ formatDateTime(experience.reviewedAt) }}</template>
        </small>
      </section>
      <section>
        <strong>适用范围</strong>
        <p>{{ scope(selected) }}</p>
        <p>仅供上述范围的智能执行参考。审批、权限和流程约束保持不变。</p>
      </section>
      <section>
        <strong>依据与使用情况</strong>
        <p>{{ experience ? '生成前' : '近' }} {{ experience?.days ?? days }} 天有 {{ selected.count }} 次运行采纳了这类调整。</p>
        <LiquidGlassButton v-if="selected.traceId && canAccess(runs, selected.projectCode)" link
          @click="example(selected, selected.traceId)">查看示例运行</LiquidGlassButton>
        <p v-if="experience && experience.status !== 'PENDING' && experience.usedCount">
          在 {{ experience.usedCount }} 次收到提示的流程调用中，{{ experience.matchedCount }} 次采纳了同类调整。
          不能仅凭一致次数判断业务结果是否改善。
        </p>
        <p v-else-if="experience && experience.status !== 'PENDING'">尚无使用样本。</p>
      </section>
      <p v-if="result" role="status">{{ result }}</p>
      <p v-if="error" role="alert">{{ error }} 请先核对最新状态。</p>
      <p v-else-if="experience?.status === 'PENDING' && !canAccess(publish, selected.projectCode)">
        请由有智能体发布权限的人员审核。
      </p>
    </div>
    <template #footer>
      <div class="suggestion-actions">
        <LiquidGlassButton v-if="error" @click="open(); $emit('reload')">刷新经验列表</LiquidGlassButton>
        <template v-else-if="experience && experience.status !== 'REVOKED' && canAccess(publish, selected.projectCode)">
          <LiquidGlassButton :disabled="!!decision" @click="decision = 'REVOKE'">撤销经验</LiquidGlassButton>
          <LiquidGlassButton v-if="experience.status === 'PENDING'" type="primary" :disabled="!!decision"
            @click="decision = 'APPROVE'">审核启用</LiquidGlassButton>
        </template>
        <LiquidGlassButton v-else-if="!('status' in selected) && canPropose(selected)" type="primary" :disabled="busy" :loading="busy"
          @click="save">生成待审候选</LiquidGlassButton>
        <LiquidGlassButton v-else @click="open()">关闭</LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
  <AppDialog v-if="experience && readable(experience) && canAccess(publish, experience.projectCode) && decision"
    :model-value="true" :title="decision === 'APPROVE' ? '启用企业执行经验' : '撤销企业执行经验'"
    :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy"
    width="min(440px, 94vw)" @update:model-value="!busy && (decision = undefined)">
    <div class="experience-review">
      {{ decision === 'APPROVE' ? '确认向该智能体提供这条经验？'
        : experience.status === 'ACTIVE' ? '确认撤销这条经验？后续运行将不再收到该提示。' : '确认撤销这条待审候选？' }}
      <p>{{ experience.advice }}</p>
      <small>{{ scope(experience) }}</small>
    </div>
    <template #footer>
      <LiquidGlassButton :disabled="busy" @click="decision = undefined">返回核对</LiquidGlassButton>
      <LiquidGlassButton :type="decision === 'APPROVE' ? 'primary' : 'danger'" :disabled="busy" :loading="busy" @click="save">
        {{ decision === 'APPROVE' ? '确认启用' : '确认撤销' }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.sop-suggestions, .experience-review {
  min-width: 0;
  color: var(--text-primary);
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
  p, small { color: var(--text-secondary); font-size: 12px; }
  p { margin: 4px 0 8px; }
}
.suggestion-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 14px; }
.sop-suggestions {
  h3 { margin: 0 0 5px; font-size: 16px; font-weight: 620; }
  p { margin: 8px 0 12px; font-size: 14px; }
  small { font-size: 13px; }
}
.choice { margin-top: 18px; padding-top: 16px; border-top: 1px solid var(--border-divider); }
.experience-review {
  section { margin-bottom: 16px; padding-bottom: 12px; border-bottom: 1px solid var(--border-divider); }
  strong { font-size: 15px; }
  p { font-size: 14px; }
  [role="alert"] { color: var(--status-danger); }
  [role="status"] { color: var(--brand-on-surface); font-weight: 600; }
}
</style>
