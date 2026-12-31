<template>
  <LiquidGlassButton v-if="candidates.length" size="small" :loading="loading" @click="open">
    审核只读页面操作
  </LiquidGlassButton>
  <AppDialog v-model="visible" title="审核所选模块的只读页面操作" width="min(780px, 94vw)"
    description="请先核对实际代码。仅勾选不提交、不自动保存的查询。已审核、曾撤销、需要确认或不支持的操作请在页面管理中单独审核。"
    :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving">
    <div class="read-review">
      <p v-if="!rows.length">没有可集中审核的新查询。请确认业务页面已同步实施版本和输入字段。</p>
      <article v-for="row in rows" :key="row.contract.catalogHash">
        <el-checkbox v-model="row.selected" :disabled="saving || row.done">
          {{ row.page }} · {{ row.contract.actionTitle }} {{ row.done ? '（已审核）' : '' }}
        </el-checkbox>
        <small>{{ row.contract.routePattern }} · {{ row.contract.actionKey }} · {{ row.contract.implementationVersion }}</small>
        <p>{{ row.contract.actionDescription }}</p>
        <div class="fields">
          <label>业务目标<el-input v-model="row.alias" :disabled="saving || row.done" maxlength="80" /></label>
          <label v-for="(_, key) in row.labels" :key="key">{{ key }}
            <el-input v-model="row.labels[key]" placeholder="字段中文名" :disabled="saving || row.done" maxlength="40" />
          </label>
        </div>
        <details><summary>查看输入契约</summary><pre>{{ JSON.stringify(row.contract.inputSchema, null, 2) }}</pre></details>
      </article>
    </div>
    <template #footer>
      <el-checkbox v-if="rows.length" v-model="accepted" :disabled="saving">我已核对所选操作的实现与权限，确认仅读取数据并承担审核责任</el-checkbox>
      <LiquidGlassButton :disabled="saving" @click="visible = false">关闭</LiquidGlassButton>
      <LiquidGlassButton v-if="rows.length" type="primary" :disabled="!canSubmit" :loading="saving" @click="approve">
        确认审核
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { OnboardingModuleCard } from '@/api/projectOnboardingCheckpoint'
import { previewPageActionEffect, approvePageActionEffect, type PageActionReviewPreview } from '@/api/pageActionEffectReview'

const props = defineProps<{ projectCode: string; modules: OnboardingModuleCard[] }>()
const candidates = computed(() => props.modules.filter(m => m.selected).flatMap(m =>
  (m.pages ?? []).flatMap(page => (page.actions ?? [])
    .filter(a => ['READ', 'READ_ONLY'].includes(a.riskLevel || '') && !a.confirmRequired)
    .map(a => ({ page: page.title, pageKey: page.pageKey, action: a.actionKey, alias: a.targetAlias || page.title })))))
const scope = computed(() => JSON.stringify([props.projectCode, candidates.value]))
const visible = ref(false)
const loading = ref(false)
const saving = ref(false)
const accepted = ref(false)
const rows = ref<Array<{ contract: PageActionReviewPreview; page: string; alias: string; labels: Record<string, string>; selected: boolean; done: boolean }>>([])
const selected = computed(() => rows.value.filter(r => r.selected && !r.done))
const canSubmit = computed(() => accepted.value && selected.value.length > 0 && selected.value.every(r =>
  r.alias.trim().length >= 2 && Object.values(r.labels).every(label => label.trim().length >= 2)))
watch(scope, () => { visible.value = false; accepted.value = false })
watch(rows, () => { if (!saving.value) accepted.value = false }, { deep: true })

async function open() {
  const original = scope.value
  const project = props.projectCode
  loading.value = true
  accepted.value = false
  rows.value = []
  try {
    for (const candidate of candidates.value) {
      const { data } = await previewPageActionEffect(project, candidate.pageKey, candidate.action)
      if (scope.value !== original) return
      if (data.projectCode !== project || data.pageKey !== candidate.pageKey || data.actionKey !== candidate.action
          || !data.readReviewSupported || !data.implementationVersion || data.currentRevision !== 0 || data.approval) continue
      const fields = (data.inputSchema as { properties?: Record<string, { title?: string }> })?.properties ?? {}
      const labels = Object.fromEntries(Object.entries(fields).map(([key, field]) => [key, field.title || '']))
      rows.value.push({ contract: data, page: candidate.page, alias: candidate.alias, labels, selected: true, done: false })
    }
    visible.value = true
  } catch {
    ElMessage.error('读取操作声明失败，请核实项目发布权限和页面登记后重试')
  } finally { loading.value = false }
}

async function approve() {
  if (!canSubmit.value || saving.value) return
  const original = scope.value
  saving.value = true
  try {
    for (const row of selected.value) {
      if (!visible.value || original !== scope.value) return
      const c = row.contract
      await approvePageActionEffect(c.projectCode, c.pageKey, c.actionKey, {
        expectedCatalogHash: c.catalogHash, expectedRevision: c.currentRevision, effect: 'PAGE_READ',
        targetAlias: row.alias.trim(), implementationVersion: c.implementationVersion!, fieldLabels: row.labels,
        responsibilityAccepted: true,
      })
      row.done = true
    }
    ElMessage.success('已审核所选查询。助手调用还需启用页面操作并满足角色权限。')
    visible.value = false
  } catch {
    visible.value = false
    ElMessage.error('审核已停止，已完成的审核保留。请重新打开核对最新版本。')
  } finally { saving.value = false }
}
</script>

<style scoped>
.read-review { max-height: 54vh; overflow: auto; }
article { padding: 12px 6px; border-bottom: 1px solid var(--border-subtle); }
small, summary { color: var(--text-secondary); display: block; overflow-wrap: anywhere; }
summary { cursor: pointer; }
.fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 12px; margin-bottom: 12px; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
