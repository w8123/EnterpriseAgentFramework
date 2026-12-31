<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Check, Lock, Search } from '@element-plus/icons-vue'
import type { ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import { publishedMethods } from './onboardingCapabilityReport'

const props = defineProps<{
  checkpoint: ProjectOnboardingCheckpointView
  online: boolean
  canWrite: boolean
}>()
const emit = defineEmits<{
  capabilities: []
  mcp: []
  verified: [value: boolean]
}>()

const heading = ref<HTMLElement>()
const detail = ref<'permissions' | 'rules' | null>(null)
const checked = ref<string[]>([])
const saved = ref(false)
const pageOnly = ref(false)

// Match published source operations to the declared method in the same module.
// A page action or an accepted draft alone is not evidence of employee publication.
const methods = computed(() => publishedMethods(props.checkpoint).flatMap(group => group.methods))
const query = computed(() => methods.value.find(m => m.kind === 'read'))
const write = computed(() => methods.value.find(m => m.kind === 'write'))
const rule = computed(() => {
  const required = props.checkpoint.employeeMcp?.writeApprovalRequired
  if (required === true) return '写入前需审批'
  if (required === false) return '授权后直接调用'
  return ''
})
const checks = computed(() => [
  {
    key: 'result', title: '业务结果一致', action: '查看业务能力',
    description: query.value
      ? `用同一员工身份对比「${query.value.title || query.value.name}」与业务系统原页面的结果和条数。`
      : '用同一员工身份，对比已有操作回执与业务系统的实际处理结果。',
  },
  {
    key: 'permissions', title: '权限边界正确', action: '权限说明',
    description: query.value
      ? '用未获授权的员工身份发起相同查询，确认请求被拒绝且未返回业务数据。'
      : '确认未获授权的员工看不到相应工具，并核对已有拒绝记录。',
  },
  ...(write.value ? [{
    key: 'rules', title: '写入规则生效', action: '查看规则',
    description: rule.value
      ? `核对「${write.value.title || write.value.name}」是否按「${rule.value}」处理。`
      : '对照员工 MCP 的写入规则，检查已有操作的审批与执行记录。',
  }] : []),
])
const unavailable = computed(() => {
  const { stage, coverage, employeeMcp } = props.checkpoint
  if (stage !== 'OPENED' || employeeMcp?.employeeAccessEnabled !== true) return '请先核对员工 MCP 的开放状态。'
  if (!coverage?.ready || !coverage.published || coverage.published !== coverage.required || !methods.value.length) {
    return '尚未核实本批全部方法的发布版本，请先核对员工 MCP。'
  }
  if (methods.value.some(m => m.kind === 'unknown')) return '部分业务方法的操作类型不明确，请先核对业务能力。'
  return ''
})
const editable = computed(() => !unavailable.value && props.online && props.canWrite)
const complete = computed(() => checks.value.every(item => checked.value.includes(item.key)))

// Platform sessions have no tenant identifier. Keep only manual check marks in
// this tab and never reuse them across login sessions, projects or releases.
const scope = computed(() => {
  const { project, batchId, revision, openedAt, employeeMcp, stage } = props.checkpoint
  return JSON.stringify([platformSessionId.value, platformSessionUser.value?.userId,
    project.projectId, project.projectCode, batchId, revision, stage, openedAt,
    employeeMcp?.publicationId, employeeMcp?.writeApprovalRequired, checks.value.length])
})
const storageKey = computed(() => {
  const cp = props.checkpoint
  if (!platformSessionId.value || !platformSessionUser.value?.userId || !cp.batchId ||
      !cp.project.projectId || !cp.project.projectCode || !cp.revision || !cp.employeeMcp?.publicationId) return ''
  return 'reachai.employeeChecks.v1.' + scope.value
})
watch([scope, unavailable, () => props.canWrite], () => {
  detail.value = null
  saved.value = false
  checked.value = []
  pageOnly.value = !storageKey.value
  if (pageOnly.value || unavailable.value || !props.canWrite) return
  try {
    const value = sessionStorage.getItem(storageKey.value)
    saved.value = value === 'saved'
    checked.value = checks.value.map(c => c.key).filter(key => saved.value || value?.split(',').includes(key))
  } catch { pageOnly.value = true }
}, { immediate: true })
watch(() => saved.value && editable.value, value => emit('verified', value), { immediate: true })

function record(value: string[], finish = false) {
  if (!editable.value || (finish && !complete.value)) return
  checked.value = value
  saved.value = finish
  if (pageOnly.value) return
  try {
    if (value.length) sessionStorage.setItem(storageKey.value, finish ? 'saved' : value.join(','))
    else sessionStorage.removeItem(storageKey.value)
  } catch { pageOnly.value = true }
}
function toggle(key: string) {
  if (saved.value) return
  record(checked.value.includes(key) ? checked.value.filter(k => k !== key) : [...checked.value, key])
}
function showInfo(key: string) {
  if (key === 'rules' || key === 'permissions') detail.value = key
  else emit('capabilities')
}
function openMcp() {
  detail.value = null
  emit('mcp')
}
async function focusChecks() {
  await nextTick()
  heading.value?.scrollIntoView?.({ block: 'nearest' })
  heading.value?.focus({ preventScroll: true })
}
defineExpose({ focusChecks })
</script>

<template>
  <LiquidGlassCard class="employee-checks" data-testid="employee-checks" aria-label="员工验收清单">
    <header class="checks-heading">
      <h2 ref="heading" tabindex="-1">验收清单</h2>
      <span aria-live="polite">已核对 {{ checked.length }} / {{ checks.length }} 项</span>
      <small>{{ saved ? '人工核对已记录' : '人工核对' }} · 仅在{{ pageOnly ? '本页' : '本机当前标签页' }}有效</small>
      <LiquidGlassButton v-if="saved && editable" link @click="record([])">重新核对</LiquidGlassButton>
      <LiquidGlassButton v-else-if="complete && editable" type="primary" size="small" :icon="Check"
        data-testid="save-employee-checks" @click="record(checked, true)">保存本地核对结果</LiquidGlassButton>
    </header>
    <p v-if="unavailable" class="checks-note" role="status">
      {{ unavailable }}
      <LiquidGlassButton link type="primary" @click="openMcp">员工 MCP 开放</LiquidGlassButton>
    </p>
    <template v-else>
      <p v-if="!canWrite" class="checks-note">当前账号只读，记录核对结果需要项目写权限。</p>
      <p v-else-if="!online" class="checks-note">业务服务离线。恢复连接后再用员工账号核对。</p>
      <div class="checks-grid">
        <article v-for="item in checks" :key="item.key" :class="{ 'is-checked': checked.includes(item.key) }">
          <div class="check-meta">
            <span class="check-icon" aria-hidden="true">
              <el-icon v-if="item.key !== 'rules'"><component :is="item.key === 'result' ? Search : Lock" /></el-icon>
              <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round">
                <path d="M12 2 4 5v6c0 5 4 9 8 11 4-2 8-6 8-11V5L12 2ZM8 11l3 3 5-5" />
              </svg>
            </span>
            <span class="check-flag">{{ checked.includes(item.key) ? '已核对' : online ? '待验收' : '待连接' }}</span>
          </div>
          <h3>{{ item.title }}</h3>
          <p>{{ item.description }}</p>
          <footer>
            <label>
              <input type="checkbox" :aria-label="item.title" :checked="checked.includes(item.key)"
                :disabled="saved || !editable" @change="toggle(item.key)">
              {{ checked.includes(item.key) ? '已核对' : !online ? '等待连接' : '确认已核对' }}
            </label>
            <LiquidGlassButton link @click="showInfo(item.key)">{{ item.action }}</LiquidGlassButton>
          </footer>
        </article>
      </div>
    </template>
  </LiquidGlassCard>

  <AppDrawer :model-value="detail !== null" :title="detail === 'rules' ? '写入规则' : '权限说明'"
    :description="checkpoint.project.projectName" size="min(480px, 100%)" @update:model-value="detail = null">
    <div class="check-help">
      <template v-if="detail === 'rules'">
        <h3>本批发布时的规则</h3>
        <p>{{ rule || '没有可用的审批快照，请在员工 MCP 开放中核对当前设置。' }}</p>
        <p>员工 MCP 的写入审批对该服务的非只读操作统一生效。原业务系统仍会执行自己的授权和审批流程。</p>
        <h3>如何核对</h3>
        <p>先核对当前生效的发布版本和规则，再检查已有写入记录。需要审批时，确认审批前没有执行写入，并对照审批结论和最终回执。</p>
      </template>
      <template v-else>
        <h3>员工能使用哪些能力</h3>
        <p>发布到员工 MCP 后，调用仍需相应的业务角色权限。业务系统继续检查员工身份、租户和数据范围。</p>
        <h3>如何核对</h3>
        <p>用已授权和未授权的员工账号分别登录，在同一项目核对可见能力。对照原系统的数据范围，确认未授权的请求被拒绝且没有返回业务数据。</p>
      </template>
      <p>请根据实际结果勾选。本页不会代替员工发起调用或提交验收记录。</p>
    </div>
    <template #footer>
      <LiquidGlassButton @click="detail = null">关闭</LiquidGlassButton>
      <LiquidGlassButton type="primary" @click="openMcp">员工 MCP 开放</LiquidGlassButton>
    </template>
  </AppDrawer>
</template>

<style scoped lang="scss">
.employee-checks {
  padding: clamp(16px, 2.4vw, 30px);
  container-type: inline-size;
  font-size: 13px;
}
.checks-heading, .check-meta, footer, label {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px 12px;
}
.checks-heading {
  color: var(--text-muted);
  h2 { margin: 0; font-size: 18px; line-height: 1.45; color: var(--text-primary); }
  h2:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 3px; }
  small { font-size: 12px; }
  .liquid-glass-button { margin-inline-start: auto; }
}
.checks-note { color: var(--text-secondary); margin: 12px 0 0; line-height: 1.65; }
.checks-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 248px), 1fr));
  gap: 16px;
  margin-top: 20px;
}
article {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 201px;
  padding: 20px;
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-glass-edge);
  box-shadow: var(--shadow-glass-inset);
  border-radius: var(--radius-lg);
  h3 { margin: 13px 0 5px; font-size: 15px; line-height: 1.55; }
  p { margin: 0 0 13px; color: var(--text-secondary); line-height: 1.6; overflow-wrap: anywhere; }
}
.check-meta, footer { justify-content: space-between; }
.check-icon {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  color: var(--brand-on-surface);
  border-radius: var(--radius-md);
  background: var(--surface-glass-selected);
  border: 1px solid var(--border-readable);
  svg, .el-icon { width: 18px; height: 18px; font-size: 18px; }
}
.check-flag {
  color: var(--text-muted);
  background: var(--status-neutral-soft);
  font-size: 11px;
  font-weight: 600;
  padding: 3px 9px;
  border-radius: var(--radius-pill);
}
.is-checked {
  .check-flag, .check-icon { color: var(--status-success); background: var(--status-success-soft); }
  label { color: var(--status-success); }
}
footer {
  margin-block-start: auto;
  min-height: 55px;
  padding-block-start: 15px;
  border-top: 1px solid var(--border-divider);
}
label { gap: 7px; cursor: pointer; }
label:has(:disabled) { cursor: default; }
input { width: 16px; height: 16px; margin: 0; accent-color: var(--brand-primary); }
input:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 3px; }
.check-help { line-height: 1.7; color: var(--text-secondary); }
.check-help h3 { font-size: 16px; color: var(--text-primary); }
@container (max-width: 780px) {
  .checks-grid { grid-template-columns: minmax(0, 1fr); gap: 12px; margin-top: 14px; }
  article { padding: 15px; min-height: 0; }
  footer { padding-block-start: 10px; min-height: 42px; }
}
</style>
