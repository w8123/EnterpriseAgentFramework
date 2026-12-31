<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { crystallizeFlowEvolution, type CrystallizeResult, type EvolutionHotspot } from '@/api/flowEvolution'
import {
  PLATFORM_PERMISSION_AGENT_EVALUATE, PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_RUNOPS_READ, PLATFORM_PERMISSION_WORKFLOW_READ, PLATFORM_PERMISSION_WORKFLOW_WRITE,
} from '@/auth/platformAccess'
import { evaluationPath, formatCompactTokens, formatLatencySec, reviewCategory } from './evolutionModel'
import { reviewError, type CanAccess } from './sopReview'

const props = defineProps<{ item: EvolutionHotspot; days: number; canAccess: CanAccess }>()
const emit = defineEmits<{ saved: [id: string, draft: CrystallizeResult]; refresh: [] }>()
const router = useRouter()
const category = computed(() => reviewCategory(props.item))
const step = ref(0)
const confirming = ref(false)
const saving = ref(false)
const error = ref('')
const saved = ref('')
let disposed = false
onBeforeUnmount(() => { disposed = true })

const can = (permission: string) => props.canAccess(permission, props.item.projectCode)
const canSeeTrace = computed(() => can(PLATFORM_PERMISSION_RUNOPS_READ))
const canOpen = computed(() => can(PLATFORM_PERMISSION_WORKFLOW_READ))
const canWrite = computed(() => can(PLATFORM_PERMISSION_AGENT_WRITE) && can(PLATFORM_PERMISSION_WORKFLOW_WRITE))
const canCreate = computed(() => category.value === 'create' && !props.item.workflowId && !!props.item.evidenceId &&
  !!props.item.sourceRefs.length && props.item.canDraft && !props.item.blockedReason && canWrite.value && !error.value)
const active = computed(() => props.item.workflowStatus === 'ACTIVE')
const observesWrite = computed(() => category.value === 'observe' && (!props.item.readOnly || props.item.category === 'WRITE_BOUND'))
const observation = computed(() => props.item.approvalObservation)
const stages = computed(() => active.value
  ? ['看样本', '核对改动', '核对引用']
  : ['看样本', '核对改动', props.item.readOnly ? '对比评测' : '审批演练', '发布审核'])
const steps = computed(() => props.item.sourceRefs.map(ref => {
  const node = props.item.nodes.find(n => n.capabilityRef === ref && !n.title.includes('→'))
  return { ref, title: node?.title || ref }
}))
const status = computed(() => {
  if (observesWrite.value && props.item.routeStatus !== 'DISABLED') return '核对真实的审批决定以及批准后流程是否继续，逐笔查验业务单据。'
  switch (props.item.routeStatus) {
    case 'DISABLED': return '此助手已停用该流程。自动任务不会恢复绑定。'
    case 'POLICY': return '助手当前配置了流程执行策略，直达捷径已关闭。历史交付数据只供回查。'
    case 'HISTORICAL': return '这里只展示历史运行。请到助手版本记录核对当前引用。'
    case 'DELIVERED': return '已发现直达交付记录。请抽查实际回答，核对是否查错对象、漏选条件或遗漏审批。'
    default: return '绑定不代表已经命中。待当前版本产生直达交付记录后再核对结果。'
  }
})
function show(path: string) {
  window.open(router.resolve(path).href, '_blank', 'noopener')
}
function agent(target: 'versions' | 'workflows') {
  if (can(PLATFORM_PERMISSION_AGENT_READ) && props.item.agentId) {
    show('/agent/' + encodeURIComponent(props.item.agentId) + '/edit?tab=' +
      (target === 'versions' ? 'versions' : 'config&section=workflows'))
  }
}
function studio() {
  if (props.item.workflowId && canOpen.value) show('/workflows/' + encodeURIComponent(props.item.workflowId) + '/studio')
}
function trace(id: string) {
  if (id && canSeeTrace.value) show('/runops/' + encodeURIComponent(id))
}
function evaluate() {
  const { workflowId, revision, evidenceId, agentId, projectCode, workflowVersionId } = props.item
  if (!can(PLATFORM_PERMISSION_AGENT_EVALUATE) || !canOpen.value || !workflowId || !revision || !evidenceId) return
  show(evaluationPath({ workflowId, revision, evidenceId, agentId, projectCode, days: props.days,
    baseline: workflowVersionId ?? undefined }))
}
async function create() {
  const { agentId, sourceRefs, id, evidenceId, projectCode } = props.item
  if (!confirming.value || !canCreate.value || !evidenceId || saving.value || disposed) return
  saving.value = true
  try {
    const { data } = await crystallizeFlowEvolution({
      agentId, projectCode, evidenceId, days: props.days, sourceRefs,
    })
    if (disposed || props.item.id !== id || props.item.evidenceId !== evidenceId) return
    if (!data.workflowId || !data.revision || data.evidenceId !== evidenceId ||
        data.agentConfigVersionId !== props.item.agentConfigVersionId) {
      throw new Error('未能核对草稿证据和助手版本，请刷新后查看最新记录。')
    }
    saved.value = data.created ? '已生成待审草稿，线上版本保持不变。' : '已找到现有草稿，请核对内容。'
    emit('saved', id, data)
  } catch (cause) {
    if (!disposed) error.value = reviewError(cause)
  } finally {
    confirming.value = saving.value = false
  }
}
</script>

<template>
  <div class="review">
    <nav v-if="category === 'create'" class="stages" aria-label="提炼新流程">
      <button v-for="(label, index) in stages" :key="label" type="button" :aria-current="index === step ? 'step' : undefined"
        :disabled="index >= 2 && !item.workflowId" @click="step = index">
        <small>0{{ index + 1 }}</small>{{ label }}
      </button>
    </nav>
    <template v-if="category === 'observe'">
      <p>{{ status }}</p>
      <p v-if="item.agentConfigVersionId || item.workflowVersionId" class="sub">
        <span v-if="item.agentConfigVersionId">助手配置 #{{ item.agentConfigVersionId }}　</span>
        <span v-if="item.workflowVersionId">流程版本 #{{ item.workflowVersionId }}</span>
      </p>
      <template v-if="observesWrite">
        <template v-if="observation">
          <h3>{{ observation.runCount }} 次运行 · {{ observation.confirmationCount }} 个确认会话</h3>
          <p class="sub">运行已去重。一次运行可有多次确认，批准后还可能等待下一次确认。状态未知包含缺少结束凭据的会话。</p>
          <p v-if="observation.waiting" class="sub">指定审批人作出决定后，还需由原发起人继续流程。待确认或继续包含这类等待。</p>
          <dl class="observations" aria-label="审批决定">
            <div><dt>待确认或继续</dt><dd>{{ observation.waiting }}</dd></div>
            <div><dt>已批准</dt><dd>{{ observation.approved }}</dd></div>
            <div><dt>已拒绝</dt><dd>{{ observation.rejected }}</dd></div>
            <div><dt>已取消</dt><dd>{{ observation.cancelled }}</dd></div>
            <div><dt>已过期</dt><dd>{{ observation.expired }}</dd></div>
            <div><dt>状态未知</dt><dd>{{ observation.unknown }}</dd></div>
          </dl>
          <h3>流程恢复与回执</h3>
          <dl class="observations" aria-label="流程恢复与回执">
            <div><dt>正在恢复</dt><dd>{{ observation.resuming }}</dd></div>
            <div><dt>批准后本次恢复已结束</dt><dd>{{ observation.completedAfterApproval }}</dd></div>
            <div><dt>批准后恢复失败</dt><dd>{{ observation.failedAfterApproval }}</dd></div>
          </dl>
          <div v-if="canSeeTrace" class="actions">
            <LiquidGlassButton v-for="(id, i) in observation.sampleTraceIds" :key="id" link @click="trace(id)">核对审批记录 {{ i + 1 }}</LiquidGlassButton>
          </div>
        </template>
        <p v-else class="sub">当前范围没有能可靠关联此版本的审批记录。请到运行中心核对原单和审批来源。</p>
        <p class="warning">批准或恢复结束都不能证明业务写入成功。拒绝不计入恢复完成。结果未明时先核对业务回执，避免重复提交。</p>
      </template>
      <template v-else>
      <table aria-label="运行记录对照">
        <thead><tr><th>实测指标</th><th>原推理</th><th>直达交付</th></tr></thead>
        <tbody>
          <tr><th>轮次</th><td>{{ item.runCount }}</td><td>{{ item.directRunCount }}</td></tr>
          <tr><th>平均耗时</th><td>{{ formatLatencySec(item.avgLatencyMs) }}</td><td>{{ formatLatencySec(item.directAvgLatencyMs) }}</td></tr>
          <tr><th>平均 Token</th><td>{{ formatCompactTokens(item.avgTokens) }}</td><td>{{ formatCompactTokens(item.directAvgTokens) }}</td></tr>
        </tbody>
      </table>
      <p class="sub">两组样本可能来自不同请求。缺失数据以「—」表示，无法据此判定业务结果是否改善。</p>
      <p v-if="item.latencySavedMs != null && item.latencySavedMs < 0" class="warning">直达组平均慢 {{ formatLatencySec(-item.latencySavedMs) }}，请核对运行记录和流程版本。</p>
      <div v-if="canSeeTrace" class="actions">
        <LiquidGlassButton v-for="(id, i) in item.directSampleTraceIds" :key="id" link @click="trace(id)">查看直达样本 {{ i + 1 }}</LiquidGlassButton>
      </div>
      </template>
    </template>
    <template v-else-if="category === 'inspect'">
      <p>近 {{ days }} 天有 {{ item.runCount }} 次相关异常<span v-if="item.uniqueUsers">，涉及 {{ item.uniqueUsers }} 名员工</span>。</p>
      <div class="sequence">
        <div v-for="(node, index) in item.nodes" :key="index">
          <strong>{{ node.title }}</strong><small>{{ node.subtitle }}</small>
        </div>
      </div>
      <p class="warning">若可能涉及写入，请先核对业务单据、审批与执行回执。状态未明时不要重复提交。</p>
    </template>
    <template v-else-if="step === 0">
      <h3>这条调用路径适用于哪些请求？</h3>
      <div class="facts">
        <span><b>{{ item.runCount }}</b>次运行</span>
        <span v-if="item.uniqueUsers"><b>{{ item.uniqueUsers }}</b>名员工</span>
        <span><b>{{ formatLatencySec(item.avgLatencyMs) }}</b>平均耗时</span>
        <span><b>{{ formatCompactTokens(item.avgTokens) }}</b>平均 Token</span>
      </div>
      <p class="sub">按助手和能力调用顺序归集。相同调用可能服务于不同的员工意图。</p>
      <p class="warning"><strong>需要补查的反例</strong>　多条匹配时是否应请员工选择？没有结果、缺少参数或没有权限时，如何停止并说明原因？</p>
    </template>
    <template v-else-if="step === 1">
      <h3>{{ item.readOnly ? '核对只读调用与参数来源' : '核对写入前的确认和审批' }}</h3>
      <div class="sequence">
        <div v-for="(node, index) in steps" :key="index">
          <strong>{{ node.title }}</strong><small v-if="node.ref !== node.title">{{ node.ref }}</small>
        </div>
      </div>
      <p v-if="steps.length > 1">能力调用先后不能证明参数依赖。请逐项核对上游输出、下游入参和异常分支。</p>
      <p v-if="!item.readOnly" class="warning">每次写入前都要保留人工审批。生成草稿后先在 Studio 核对参数和拒绝分支，再用模拟回执演练。演练不会发送审批或写入业务系统。</p>
      <p v-else>核对输入字段、员工权限、无结果处理和最终回复。草稿不会改变线上助手。</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-else-if="saved" role="status">{{ saved }}</p>
      <p v-else-if="item.workflowId">{{ active ? '已有发布版本，请核对助手引用。' : '已存在工作流，请先核对当前草稿。' }}</p>
      <p v-else-if="!canCreate" class="warning">{{ item.blockedReason || (!canWrite ? '生成草稿需要该项目的助手和工作流编辑权限。' : '当前证据不足，请先人工核对运行及字段映射。') }}</p>
      <div class="actions">
        <LiquidGlassButton v-if="error" @click="$emit('refresh')">刷新核对</LiquidGlassButton>
        <LiquidGlassButton v-else-if="canCreate" type="primary" :disabled="confirming || saving" @click="confirming = true">
          {{ item.readOnly ? '生成流程草稿' : '生成带审批草稿' }}
        </LiquidGlassButton>
        <LiquidGlassButton v-if="item.workflowId && canOpen" @click="studio">在 Studio 核对</LiquidGlassButton>
      </div>
    </template>
    <template v-else-if="active">
      <h3>已有发布版本，请核对助手引用</h3>
      <p>当前助手尚未绑定此流程。先在 Studio 核对发布版本及授权范围，再到助手的流程调用配置中检查引用和发布状态。</p>
    </template>
    <template v-else-if="step === 2">
      <h3>{{ item.readOnly ? '核对同一修订的业务结果' : '用模拟回执核对审批和写入' }}</h3>
      <p v-if="item.revision" class="sub">草稿修订　{{ item.revision }}</p>
      <p v-if="item.readOnly">至少提供一条成功用例。成功用例要核对准确答复（answerEquals）或完整结构化结果（metadataEquals.structuredOutput），负例需明确错误码。只检查运行完成无法证明答案正确。</p>
      <p v-else>填写脱敏的流程输入、各工具的预期入参、模拟回执和准确回复。服务端会逐一检查全部批准、逐个拒绝、逐个工具失败三类场景。演练不会发送审批、调用业务系统或模型。</p>
      <p v-if="!item.workflowVersionId" class="warning">新流程没有已发布基线。先验证草稿，再与原助手的实际样本人工核对。</p>
      <p v-if="!item.revision || !item.evidenceId">未能定位草稿修订，请在 Studio 核对并刷新。</p>
      <p v-else-if="!canOpen || !can(PLATFORM_PERMISSION_AGENT_EVALUATE)">请由有工作流查看和评测权限的人员验证草稿。</p>
      <div v-else class="actions">
        <LiquidGlassButton type="primary" @click="evaluate">{{ !item.readOnly ? '进入审批演练' : item.workflowVersionId ? '对比评测' : '评测草稿' }}</LiquidGlassButton>
      </div>
    </template>
    <template v-else>
      <h3>发布前核对本次修订</h3>
      <p v-if="!item.readOnly">演练通过后仍需人工发布。上线后在「上线观察」抽查审批人、写入参数和真实业务回执，遇到超时先核对原单。</p>
      <p>请在 Studio 核对修改内容、评测结论和影响范围。草稿变更后需要重新评测。工作流发布后还需核对助手引用，发布助手配置后才能供员工使用。</p>
      <p class="warning">若发现业务结果错误，请到助手的流程调用配置停用该引用，或在版本记录中核对回退范围。</p>
    </template>
    <div v-if="step === 0 && !observesWrite && item.sampleTraceIds.length" class="actions">
      <template v-if="canSeeTrace">
        <LiquidGlassButton v-for="(id, i) in item.sampleTraceIds" :key="id" link @click="trace(id)">
          {{ category === 'inspect' ? '查看失败轨迹' : '查看运行样本' }}{{ item.sampleTraceIds.length > 1 ? ' ' + (i + 1) : '' }}
        </LiquidGlassButton>
      </template>
      <p v-else class="sub">查看样本需要运行记录读取权限。</p>
    </div>
    <div v-if="category === 'observe' || (category === 'create' && step === stages.length - 1)" class="actions">
      <LiquidGlassButton v-if="item.workflowId && canOpen" type="primary" @click="studio">在 Studio 核对版本</LiquidGlassButton>
      <template v-if="item.agentId && can(PLATFORM_PERMISSION_AGENT_READ)">
        <LiquidGlassButton @click="agent('workflows')">核对流程引用</LiquidGlassButton>
        <LiquidGlassButton @click="agent('versions')">助手版本记录</LiquidGlassButton>
      </template>
    </div>
    <footer v-if="category === 'create'">
      <span v-if="step === 0" class="sub">{{ item.readOnly ? '只读候选' : '涉及写入 · 需审批' }}</span>
      <LiquidGlassButton v-else :disabled="saving" @click="step--">上一步</LiquidGlassButton>
      <LiquidGlassButton v-if="step === 0 || (step < stages.length - 1 && item.workflowId)" :type="step === 2 ? 'default' : 'primary'"
        @click="step++">{{ ['核对建议改动', active ? '查看引用要求' : item.readOnly ? '查看评测要求' : '查看演练要求', '查看发布范围'][step] }}</LiquidGlassButton>
    </footer>
    <AppDialog v-if="confirming && canCreate" v-model="confirming" title="生成待审草稿" width="min(460px, 94vw)"
      :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
      <p>{{ item.projectCode }} · {{ item.agentName }} · {{ item.title }}</p>
      <p>仅按本次证据生成工作流草稿，不发布工作流，不改变助手引用。</p>
      <template #footer>
        <LiquidGlassButton :disabled="saving" @click="confirming = false">返回核对</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" :disabled="saving" @click="create">确认生成草稿</LiquidGlassButton>
      </template>
    </AppDialog>
  </div>
</template>

<style scoped lang="scss">
.review { display: grid; gap: 16px; line-height: 1.7; font-size: 14px; overflow-wrap: anywhere; }
p, h3 { margin: 0; }
h3 { font-size: 16px; }
.sub, small { font-size: 13px; color: var(--text-secondary); }
.stages {
  display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); margin-bottom: 4px;
  button {
    background: transparent; color: var(--text-secondary); border: 0; border-bottom: 2px solid var(--border-divider);
    font: inherit; font-weight: 600; cursor: pointer; padding: 4px 0 12px;
    &[aria-current] { color: var(--brand-on-surface); border-color: var(--brand-primary); }
    &:disabled { cursor: default; color: var(--text-muted); }
    &:focus-visible { outline: 2px solid var(--brand-primary); }
    small { color: inherit; margin-inline-end: 6px; font-variant-numeric: tabular-nums; }
    @media (max-width: 680px) { font-size: 12px; small { display: none; } }
  }
}
.facts { display: flex; gap: 12px 28px; flex-wrap: wrap; font-variant-numeric: tabular-nums; }
.observations { margin: 0; display: grid; grid-template-columns: repeat(auto-fit, minmax(max(165px, 30%), 1fr)); gap: 0 18px; }
.observations div { display: flex; justify-content: space-between; align-items: center; gap: 6px; padding-block: 8px; border-bottom: 1px solid var(--border-divider); }
.observations dt { color: var(--text-secondary); font-size: 13px; }
.observations dd { margin: 0; font-variant-numeric: tabular-nums; font-weight: 620; }
.facts span { display: grid; font-size: 12px; color: var(--text-secondary); }
.facts b { font-size: 20px; color: var(--text-primary); font-weight: 620; }
.sequence {
  counter-reset: step; padding-inline-start: 13px;
  > div { position: relative; display: grid; padding: 0 0 18px 25px; border-left: 1px solid var(--border-subtle); }
  > div:last-child { border-color: transparent; padding-bottom: 0; }
  > div::before {
    counter-increment: step; content: counter(step); color: var(--brand-on-surface);
    position: absolute; width: 24px; height: 24px; left: -13px; font-size: 12px;
    display: grid; place-items: center; border: 1px solid var(--border-subtle); border-radius: 50%; background: var(--surface-solid-opaque);
  }
}
.warning { border-inline-start: 3px solid var(--status-warning); padding: 8px 14px; background: var(--surface-hover); }
[role="alert"] { color: var(--status-danger); }
[role="status"] { color: var(--brand-on-surface); }
.actions, footer { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.actions:empty { display: none; }
footer { border-top: 1px solid var(--border-divider); padding-top: 16px; justify-content: space-between; }
table { border-collapse: collapse; width: 100%; font-variant-numeric: tabular-nums; }
td, th { text-align: start; padding: 10px; border-bottom: 1px solid var(--border-divider); }
th { font-weight: 560; }
</style>
