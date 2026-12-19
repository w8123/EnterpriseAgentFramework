<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { getUsageEvidence } from '@/api/mcp'
import type { AiUsageReport, EvidenceSelection, UsageEvidencePage } from '@/types/mcp'
import { PLATFORM_PERMISSION_RUNOPS_READ } from '@/auth/platformAccess'
import { useMobileShell } from '@/utils/mobileShell'
import { canUseProjectPermission } from './usageAccess'
import { usageError } from './useUsageReport'
import { formatDateTime } from './aiUsageView'

const props = defineProps<{ report: AiUsageReport }>()
const selected = defineModel<EvidenceSelection | null>({ required: true })
const router = useRouter()
const mobile = useMobileShell()
const page = shallowRef<UsageEvidencePage | null>(null)
const error = ref('')
const busy = ref(false)
const offset = ref(0)
const retry = ref(0)
const labels: Record<string, string> = {
  COMPLETED: '已完成', FAILED: '失败', TIMED_OUT: '超时', CANCELLED: '已取消', RUNNING: '运行中', SUSPENDED: '等待中',
  SUCCESS: '调用成功', SUCCEEDED: '执行成功', EXECUTING: '执行中', REJECTED: '已拒绝', EXPIRED: '已过期', PENDING: '待审批',
}

watch(() => props.report, () => { selected.value = null })
watch(selected, () => { offset.value = 0 }, { flush: 'sync' })
watch([selected, offset, retry], async ([choice, start], _old, cleanup) => {
  page.value = null
  error.value = ''
  if (!choice) return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  busy.value = true
  const { title: _title, ...filters } = choice
  try {
    const { data } = await getUsageEvidence({
      ...filters,
      days: props.report.days,
      asOf: props.report.asOf,
      projectCode: filters.projectCode || props.report.projectCode || undefined,
      offset: start,
    }, controller.signal)
    if (!controller.signal.aborted) page.value = data
  } catch (e) {
    if (!controller.signal.aborted) error.value = usageError(e)
  } finally {
    if (!controller.signal.aborted) busy.value = false
  }
}, { immediate: true })

function openApproval(id: number, projectCode?: string) {
  void router.push({ path: '/mcp-hub/write-approvals', query: { id: String(id), projectCode, state: 'ALL' } })
}
</script>

<template>
  <AppDrawer
    :model-value="!!selected"
    :title="selected?.title || '使用记录'"
    :description="[(selected?.unassigned ? '未归属业务系统' : selected?.projectCode || report.projectCode || '全部业务系统'), '近 ' + report.days + ' 天'].join(' · ')"
    size="min(640px, 96vw)"
    destroy-on-close
    @update:model-value="(open) => { if (!open) selected = null }"
  >
    <p v-if="busy" role="status">正在读取记录…</p>
    <LiquidGlassNotice v-else-if="error" type="error" title="明细加载失败" :description="error">
      <template #actions><LiquidGlassButton @click="retry++">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <div v-else-if="page" class="evidence">
      <p v-if="selected?.kind === 'CALL' || selected?.kind === 'ASSISTANT'">
        调用成功可能仅表示已提交审批。写入结果请查看审批记录。
      </p>
      <p v-if="!page.rows.length">该范围内没有匹配的记录。</p>
      <article v-for="(row, index) in page.rows" :key="row.id ?? row.traceId ?? index">
        <div class="row">
          <strong>{{ row.label || '助手对话' }}</strong>
          <span :class="{ problem: ['FAILED', 'TIMED_OUT'].includes(row.status) }">
            {{ selected?.kind === 'APPROVAL' && row.status === 'FAILED' ? '执行失败' : labels[row.status] || row.status }}
          </span>
        </div>
        <small>{{ [formatDateTime(row.at), row.projectCode, row.account, row.id ? '#' + row.id : null].filter(Boolean).join(' · ') }}</small>
        <small v-if="row.errorCode" class="problem">{{ row.errorCode }}</small>
        <div class="links">
          <LiquidGlassButton
            v-if="selected?.kind === 'APPROVAL' && row.id && !mobile"
            link type="primary" @click="openApproval(row.id, row.projectCode)"
          >查看审批单</LiquidGlassButton>
          <LiquidGlassButton
            v-if="row.traceId && !mobile && canUseProjectPermission(PLATFORM_PERMISSION_RUNOPS_READ, row.projectCode)"
            link type="primary" @click="router.push({ name: 'RunOpsDetail', params: { traceId: row.traceId } })"
          >查看运行记录</LiquidGlassButton>
        </div>
      </article>
      <div v-if="page.hasMore || offset" class="row">
        <LiquidGlassButton :disabled="!offset" @click="offset -= 20">上一页</LiquidGlassButton>
        <small>第 {{ offset / 20 + 1 }} 页</small>
        <LiquidGlassButton :disabled="!page.hasMore" @click="offset += 20">下一页</LiquidGlassButton>
      </div>
    </div>
  </AppDrawer>
</template>

<style scoped lang="scss">
.evidence { display: grid; gap: 14px; overflow-wrap: anywhere; }
.evidence article { display: grid; gap: 6px; padding-block-end: 12px; border-bottom: 1px solid var(--border-divider); }
.row, .links { display: flex; align-items: center; flex-wrap: wrap; gap: var(--layout-control-gap); }
.row { justify-content: space-between; }
.links:empty { display: none; }
small, p { color: var(--text-secondary); line-height: 1.6; margin: 0; }
.problem { color: var(--status-danger); }
</style>
