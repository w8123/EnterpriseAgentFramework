<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { platformSessionId } from '@/auth/platformSession'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { writeCatalog, writePlans, writeDetail, previewWrites, decideWrites, type WritePlan, type WriteOption } from '@/api/businessWrites'
import { channelLabels, policyLabel, writeConfirmation } from '@/utils/businessWritePolicy'
import { businessInput, readFields } from '@/views/me/businessWriteFields'
import { suggestedInput, type WriteSuggestion } from '@/views/me/businessWriteSuggestion'
import BusinessWriteFields from '@/views/me/BusinessWriteFields.vue'
import ApprovalComparison from '@/conversation/components/ApprovalComparison.vue'

const props = defineProps<{ agentId?: string; review?: boolean; projectCode?: string; planId?: string; step?: string; suggestion?: WriteSuggestion }>()
const emit = defineEmits<{ close: []; changed: [] }>()
const labels: Record<string,string> = {
  DRAFT: '已预检', AUTHORIZED: '无需审批', SUBMIT: '提交审批', DIRECT: '本人直接办理', REVIEW: '待各系统审批', READY: '可执行', SENDING: '派发中', UNKNOWN: '等待核对回执',
  EXPIRED: '预检已过期，已释放在途占用', BLOCKED: '已暂停', COMPLETED: '已完成', CANCELLED: '已取消后续步骤', DENIED: '已驳回', PENDING: '待审批',
  APPROVED: '已批准，尚未执行', SUCCEEDED: '已成功', FAILED: '未受理', CREATED: '已预检', CONFIRM: '本人确认',
  CANCEL: '取消未执行步骤', APPROVE: '批准', DENY: '驳回', RESUBMIT: '重新申请', DISPATCH: '已登记派发',
  VERIFIED_NOT_ACCEPTED: '已核实未受理', VERIFIED_SUCCESS: '已核实成功', PREFLIGHT_STOPPED: '执行前核验未通过', CONDITION_STOPPED: '办理条件已变化或无法复核，已暂停',
}
const title = computed(() => props.review ? '应用写入审批与核对' : props.agentId ? '办理业务' : '我的写入记录')
const project = ref(props.projectCode || '')
const catalog = ref<WriteOption[]>([])
const version = ref('')
const emptyStep = () => ({ choice: -1, input: {} as Record<string, unknown>, raw: '{}' })
const steps = ref([emptyStep()])
const proposed = computed(() => suggestedInput(props.suggestion, catalog.value))
const untouched = computed(() => steps.value.length === 1 && steps.value[0].choice === -1)
function applySuggestion() {
  if (untouched.value && proposed.value) steps.value = [proposed.value]
}
const fields = computed(() => catalog.value.map(row => readFields(row.inputSchema)))
const list = ref<WritePlan[]>([])
const offset = ref(0)
const active = ref<WritePlan>()
const visibleSteps = computed(() => active.value?.steps.filter(step =>
  !props.review || props.step == null || String(step.index) === props.step))
const recover = ref('')
const busy = ref(false)
const error = ref('')
const receipt = ref('')
const confirm = ref(false)
const requestId = Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2,'0')).join('')
const reviewed = computed(() => active.value && !['COMPLETED','CANCELLED','DENIED'].includes(active.value.state))
const time = (value: number) => new Date(value).toLocaleString()
const now = ref(Date.now())
const tick = window.setInterval(() => { now.value = Date.now() }, 1000)
onBeforeUnmount(() => window.clearInterval(tick))
const isExpired = computed(() => active.value && (active.value.state === 'EXPIRED' || now.value >= active.value.expiresAt))
const mayReconcile = computed(() => active.value && (active.value.state === 'UNKNOWN'
  || active.value.state === 'SENDING' && now.value - active.value.updated >= 30 * 60 * 1000))
const canCheck = computed(() => active.value?.steps.every(s => s.status === 'SUCCEEDED' || s.arguments != null))
const nextAction = computed(() => active.value?.nextAction)
const confirmation = computed(() => writeConfirmation(active.value))
const failedStep = ref('')
const currentProject = () => props.review ? project.value.trim() : undefined
const lookup = (option: WriteOption) => option.projectCode + ' · ' + option.name + ' · ' + option.sourceRef
function formatSchema(text: string) {
  try { return JSON.stringify(JSON.parse(text), null, 2) } catch { return '' }
}

watch(platformSessionId, () => emit('close'))
async function perform(run: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = receipt.value = ''
  confirm.value = false
  try {
    await run()
    recover.value = failedStep.value = ''
  } catch (e) {
    const status = (e as { response?: { status?: number } })?.response?.status
    if (status === 403 || status === 401) {
      recover.value = failedStep.value = ''
    } else if (active.value) {
      recover.value = active.value.id
      const target = visibleSteps.value?.filter(step => step.status !== 'SUCCEEDED')
      const step = target?.length === 1 ? target[0] : undefined
      failedStep.value = step && (status === 400 || status === 422)
        ? `请核对步骤 ${step.index + 1} · ${step.projectCode} · ${step.name}` : ''
    }
    active.value = undefined
    const reason = (e as { response?: { data?: { message?: string; detail?: string } } })?.response?.data
    const message = reason?.message || reason?.detail
    const condition = status === 422 && [
      '核对结果不大于零，无需办理，未派发本步',
      '业务条件与填写的数值不一致，请重新查询并核对，未派发本步',
      '无法验证只读来源、员工权限或办理条件，未派发本步',
    ].find(text => text === message)
    error.value = condition || (status === 409 ? '状态已更新或有相同操作在途，请先刷新记录。'
      : status === 403 || status === 401 ? '没有处理权限，或身份和授权已变化。'
        : status === 400 || status === 422 ? '未通过核验，请检查参数、操作版本、目标账号和凭据。'
          : '结果尚未确认，请查看写入记录并核对回执，避免重复提交。')
  } finally { busy.value = false }
}
async function refresh(start = 0) {
  if (busy.value || props.review && !currentProject()) return
  active.value = undefined
  list.value = []
  await perform(async () => {
    list.value = (await writePlans(start, currentProject())).data
    offset.value = start
  })
}
function detail(id: string) {
  return perform(async () => { active.value = (await writeDetail(id, currentProject())).data })
}
function preview() {
  const agent = props.agentId
  if (!agent || busy.value) return
  try {
    const payload = steps.value.map(step => {
      const { projectId, projectCode, sourceKind, sourceRef, version } = catalog.value[step.choice]
      const schema = fields.value[step.choice]
      const args = schema ? businessInput(schema, step.input) : JSON.parse(step.raw)
      if (!args || Array.isArray(args) || typeof args !== 'object') throw new Error()
      return { projectId, projectCode, sourceKind, sourceRef, version, arguments: args }
    })
    return perform(async () => {
      active.value = (await previewWrites(requestId, agent, version.value, payload)).data
      emit('changed')
    })
  } catch { error.value = '请核对各步骤的必填项、参数格式和数值范围。' }
}
function decide(action: string, index?: number) {
  const plan = active.value
  if (!plan || busy.value || (props.review && props.step != null && String(index) !== props.step)) return
  if (action === nextAction.value && (!canCheck.value || isExpired.value
    || !confirmation.value.label || (confirmation.value.needsCheck && !confirm.value))) return
  const evidence = action.startsWith('VERIFIED_') ? receipt.value.trim() : undefined
  if (evidence !== undefined && !/^[a-zA-Z0-9._/-]{4,96}$/.test(evidence)) {
    error.value = '请填入目标系统的核对凭据编号，使用 4–96 位字母、数字、点、下划线、斜线或连字符。'
    return
  }
  return perform(async () => {
    active.value = (await decideWrites(plan, action, index, evidence)).data
    emit('changed')
  })
}
onMounted(() => {
  if (props.planId) return detail(props.planId)
  if (!props.agentId) return refresh()
  return perform(async () => {
    const result = (await writeCatalog(props.agentId!)).data
    version.value = result.version
    catalog.value = result.options
  })
})
</script>
<template>
  <AppDialog :model-value="true" :title="title" width="min(740px, 96vw)" :show-close="!busy"
    :close-on-press-escape="!busy" :close-on-click-modal="false" @update:model-value="!$event && !busy && emit('close')">
    <section v-loading="busy" class="write-dialog">
      <p v-if="error" role="alert">{{ error }}</p>
      <div v-if="recover">
        <p v-if="failedStep">{{ failedStep }}</p>
        <p>申请编号 {{ recover }}</p>
        <LiquidGlassButton :disabled="busy" @click="detail(recover)">重新读取办理结果</LiquidGlassButton>
      </div>
      <template v-else-if="active">
        <header><strong>{{ labels[active.state] }}</strong>
          <span>{{ active.agentId }} · 版本 {{ active.version }} · 申请人 #{{ active.userId }}</span>
        </header>
        <p>申请编号 {{ active.id }} · {{ time(active.updated) }} <template v-if="active.channel">· {{ channelLabels[active.channel] }}</template></p>
        <p v-if="reviewed">确认有效至 {{ time(active.expiresAt) }}。授权变化后会停止执行。取消不撤销已成功的步骤。</p>
        <p v-if="active.state === 'UNKNOWN' || active.state === 'SENDING'" role="status">
          请先向目标系统核对执行编号和回执。核实前请勿重试。若派发中断，30 分钟后可由审批人登记核对结果。
        </p>
        <p v-if="active.state === 'BLOCKED'" role="status">操作未完成。请复查身份、版本、审批权限和业务条件。数量或其他条件变化时，请取消后续步骤，按最新结果重新申请。已完成步骤请勿重复提交。</p>
        <p v-if="review && step != null && !visibleSteps?.length" role="status">此步骤已变化，请刷新工作列表。</p>
        <article v-for="s in visibleSteps" :key="s.index">
          <header><strong>{{ s.index + 1 }} · {{ s.projectCode }} · {{ s.name }}</strong>
            <el-tag>{{ active.state === 'DRAFT' && s.status === 'PENDING' ? '已预检' : labels[s.status] }}</el-tag>
          </header>
          <p>{{ policyLabel(s.policy) }}</p>
          <p v-if="s.condition">办理条件 · {{ s.condition }}</p>
          <p>{{ s.sourceKind }} · {{ s.sourceRef }} · 操作版本 {{ s.version.slice(0, 12) }}</p>
          <ApprovalComparison v-if="s.arguments" :args="s.arguments" />
          <pre v-if="s.arguments">{{ JSON.stringify(s.arguments, null, 2) }}</pre>
          <p v-if="s.executionId">执行编号 {{ s.executionId }}</p>
          <p v-if="s.receipt">结果 {{ s.receipt.code }} · 回执 {{ s.receipt.businessRef || s.receipt.traceId || '待核对' }}</p>
          <footer v-if="review && active.state === 'REVIEW' && s.status === 'PENDING'">
            <LiquidGlassButton :disabled="busy" @click="decide('DENY',s.index)">驳回</LiquidGlassButton>
            <LiquidGlassButton :disabled="busy || isExpired" type="primary" @click="decide('APPROVE',s.index)">批准此操作</LiquidGlassButton>
          </footer>
          <template v-if="review && mayReconcile && (s.status === 'UNKNOWN' || s.status === 'SENDING')">
            <p>仅可依据目标系统的正式回执登记。未查明时保持待核对。</p>
            <el-input v-model="receipt" maxlength="96" placeholder="核对凭据编号" aria-label="核对凭据编号" />
            <footer>
              <LiquidGlassButton :disabled="busy || !receipt" @click="decide('VERIFIED_NOT_ACCEPTED',s.index)">已核实未受理</LiquidGlassButton>
              <LiquidGlassButton :disabled="busy || !receipt" @click="decide('VERIFIED_SUCCESS',s.index)">已核实成功</LiquidGlassButton>
            </footer>
          </template>
        </article>
        <details v-if="active.history.length"><summary>审批与执行记录</summary>
          <p v-for="(entry,i) in active.history" :key="i">
            {{ time(entry.time) }} · {{ entry.action === 'EXPIRED' ? '系统' : '#' + entry.actor }} · {{ labels[entry.action] || entry.action }}
            {{ entry.index != null ? '步骤 ' + (entry.index+1) : '' }} {{ entry.attempt }} {{ entry.evidence || entry.receipt?.traceId }}
          </p>
        </details>
        <template v-if="!review && reviewed && !['SENDING','UNKNOWN'].includes(active.state)">
          <p v-if="!canCheck" role="status">当前无法查看完整参数，仅可取消后续步骤。</p>
          <p v-if="canCheck && nextAction === 'DIRECT'" role="status">点击“直接办理”将立即按以上参数提交真实业务操作。</p>
          <el-checkbox v-if="canCheck && confirmation.needsCheck && !isExpired" v-model="confirm">
            {{ confirmation.check }}
          </el-checkbox>
          <footer>
            <LiquidGlassButton :disabled="busy" @click="decide('CANCEL')">取消后续步骤</LiquidGlassButton>
            <LiquidGlassButton v-if="canCheck && (isExpired || active.state === 'BLOCKED')" :disabled="busy" @click="decide('RESUBMIT')">重新预检</LiquidGlassButton>
            <LiquidGlassButton v-else-if="canCheck && nextAction && confirmation.label" type="primary" :disabled="busy || (confirmation.needsCheck && !confirm)" @click="decide(nextAction)">
              {{ confirmation.label }}
            </LiquidGlassButton>
          </footer>
        </template>
      </template>
      <template v-else-if="agentId">
        <p v-if="!busy && !catalog.length && !error">暂无可办理的操作。请确认智能体当前版本的写授权和你的业务账号权限。</p>
        <template v-if="catalog.length">
          <LiquidGlassButton v-if="untouched && proposed" :disabled="busy" @click="applySuggestion">
            从对话带入 {{ catalog[proposed.choice].projectCode }} · {{ catalog[proposed.choice].name }}，待核对
          </LiquidGlassButton>
          <p>最多 8 步。预检不写入数据。需审批的步骤全部通过后，按策略执行。</p>
          <article v-for="(step, i) in steps" :key="i">
            <header><strong>步骤 {{ i + 1 }}</strong>
              <LiquidGlassButton v-if="steps.length > 1" link @click="steps.splice(i,1)">移除</LiquidGlassButton>
            </header>
            <el-select :model-value="step.choice < 0 ? undefined : step.choice" filterable placeholder="选择获准的写操作"
              :aria-label="'步骤 '+(i+1)+' 的操作'" @change="Object.assign(step, emptyStep(), { choice: $event })">
              <el-option v-for="(opt,k) in catalog" :key="k" :value="k" :label="lookup(opt)" />
            </el-select>
            <template v-if="catalog[step.choice]">
              <details><summary>查看参数契约</summary><pre>{{ formatSchema(catalog[step.choice].inputSchema) }}</pre></details>
              <p>{{ policyLabel(catalog[step.choice].policy) }}</p>
              <p v-if="catalog[step.choice].condition">办理条件 · {{ catalog[step.choice].condition }}</p>
              <BusinessWriteFields v-if="fields[step.choice]" :field="fields[step.choice]!" :value="step.input" @change="step.input = $event as Record<string,unknown>" />
              <label v-else>操作参数（JSON 对象）<el-input v-model="step.raw" type="textarea" :rows="4" :maxlength="16000" /></label>
            </template>
          </article>
          <footer>
            <LiquidGlassButton :disabled="busy || steps.length >= 8" @click="steps.push(emptyStep())">添加步骤</LiquidGlassButton>
            <LiquidGlassButton :disabled="busy || steps.some(s => s.choice < 0)" type="primary" @click="preview">预检并核对</LiquidGlassButton>
          </footer>
        </template>
      </template>
      <template v-else-if="!planId">
        <header v-if="review">
          <el-input v-model="project" clearable :disabled="busy" placeholder="请输入负责审批的业务系统编码" aria-label="业务系统编码"
            @input="list = []; offset = 0" @keyup.enter="refresh()" />
          <LiquidGlassButton :disabled="busy || !project.trim()" @click="refresh()">查看待处理</LiquidGlassButton>
        </header>
        <p v-if="!list.length && !error && !busy">{{ review && !project ? '按系统查看待审批、派发中和待核对的写入。' : '没有可显示的记录。' }}</p>
        <article v-for="row in list" :key="row.id">
          <header><strong>{{ row.agentId }} · {{ labels[row.state] }}</strong>
            <LiquidGlassButton link :disabled="busy" @click="detail(row.id)">查看详情</LiquidGlassButton>
          </header>
          <p>申请人 #{{ row.userId }} · {{ time(row.updated) }} · {{ row.id }}</p>
          <p>{{ row.steps.map(s => s.projectCode + ' / ' + s.name).join(' → ') }}</p>
        </article>
        <footer v-if="offset > 0 || list.length === 20">
          <LiquidGlassButton :disabled="busy || !offset" @click="refresh(offset-20)">上一页</LiquidGlassButton>
          <LiquidGlassButton :disabled="busy || list.length < 20" @click="refresh(offset+20)">下一页</LiquidGlassButton>
        </footer>
      </template>
    </section>
    <template #footer>
      <LiquidGlassButton v-if="active && !agentId && !planId" :disabled="busy" @click="refresh(offset)">返回列表</LiquidGlassButton>
      <LiquidGlassButton v-if="active" :disabled="busy" @click="detail(active.id)">刷新状态</LiquidGlassButton>
      <LiquidGlassButton :disabled="busy" @click="emit('close')">关闭</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped>
.write-dialog, article { display: grid; gap: 12px; min-width: 0; overflow-wrap: anywhere; }
header, footer { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
header { justify-content: space-between; }
header :deep(.el-input) { flex: 1; min-width: 170px; }
footer { justify-content: flex-end; }
article { padding: 14px; border: 1px solid var(--border-divider); border-radius: 12px; }
p { margin: 0; color: var(--text-secondary); line-height: 1.55; }
p[role="alert"] { color: var(--el-color-danger); }
pre { margin: 0; max-height: 240px; overflow: auto; font-size: 13px; white-space: pre-wrap; }
summary { cursor: pointer; }
</style>
