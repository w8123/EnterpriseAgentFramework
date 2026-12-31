<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'

const props = defineProps<{
  checkpoint: ProjectOnboardingCheckpointView
  canWrite: boolean
  submitting: boolean
}>()
const emit = defineEmits<{
  close: []
  publish: [revision: number, policies: Record<string, string>]
}>()
// This drawer is remounted for each review. Never carry a decision over to a new snapshot.
const revision = props.checkpoint.revision
const finalReview = ref(false)
const writePolicyRows = computed(() => props.checkpoint.writeOperations ?? [])
const draftPolicies = reactive<Record<string, string>>(Object.fromEntries(
  writePolicyRows.value.map(op => [op.targetKey, op.policy]),
))
const selected = computed(() => props.checkpoint.modules.filter(m => m.selected))
const blocked = computed(() => !props.canWrite || props.checkpoint.coverage?.ready !== true ||
  props.checkpoint.revision !== revision || props.submitting)
const policyLabels: Record<string, string> = {
  WRITE_APPROVAL: '执行前确认或审批',
  DRAFT_APPROVAL: '草稿送主管审批',
  PAGE_CONFIRM: '员工在页面确认',
  AUTO: '选择自动执行',
}
const policySummary = computed(() => {
  const groups = new Map<string, Map<string, { name: string; actions: string[] }>>()
  for (const row of writePolicyRows.value) {
    const key = draftPolicies[row.targetKey] || row.policy
    const modules = groups.get(key) ?? new Map<string, { name: string; actions: string[] }>()
    const module = modules.get(row.moduleKey) ?? { name: row.moduleName, actions: [] }
    module.actions.push(row.title)
    modules.set(row.moduleKey, module)
    groups.set(key, modules)
  }
  return Array.from(groups, ([key, modules]) => ({
    key, label: policyLabels[key] || key, modules,
    count: Array.from(modules.values()).reduce((total, m) => total + m.actions.length, 0),
  }))
})
</script>

<template>
  <AppDrawer
    :model-value="true"
    :title="!canWrite ? '查看发布规则' : finalReview ? '确认发布到员工 MCP' : '核对并发布'"
    size="min(720px, 100%)"
    :close-on-click-modal="false"
    :close-on-press-escape="!submitting"
    :show-close="!submitting"
    @update:model-value="!$event && !submitting && emit('close')"
  >
    <section class="onboarding-open-panel" data-testid="ready-to-open-panel">
      <div class="onboarding-open-panel__head">
        <h4>{{ checkpoint.project.projectName || checkpoint.project.projectCode }} · {{ selected.length }} 个业务模块</h4>
        <span>{{ selected.map(m => m.moduleName).join('、') }}</span>
      </div>
      <p>确认后将所选模块的已接纳方法发布到员工 MCP，匹配或新建正式业务模块，保留已有主归属。页面助手需单独授权，页面操作需另行审核。</p>
      <template v-if="!finalReview">
        <div class="onboarding-open-panel__head">
          <h4>提交类操作确认方式</h4>
          <span>员工调用仍需相应权限。请核对新增、修改和提交操作的确认规则。</span>
        </div>

        <ul v-if="writePolicyRows.length > 0" class="onboarding-policy-list" role="list">
          <li
            v-for="row in writePolicyRows"
            :key="row.targetKey"
            class="onboarding-policy-list__item"
          >
            <div class="onboarding-policy-list__label">
              <strong>{{ row.title }}</strong>
              <small>{{ row.moduleName }} · {{ row.targetKind === 'PAGE_ACTION' ? '页面提交操作' : '后端写接口' }}</small>
            </div>
            <LiquidGlassSelect
              v-model="draftPolicies[row.targetKey]"
              class="onboarding-policy-select"
              :disabled="!canWrite"
              :aria-label="`${row.title}确认方式`"
            >
              <template v-if="row.targetKind === 'PAGE_ACTION'">
                <el-option value="PAGE_CONFIRM" label="填好草稿，员工在网页点确认提交（默认）" />
                <el-option value="AUTO" label="允许 AI 直接在页面提交" />
                <el-option value="DRAFT_APPROVAL" label="仅填草稿并走主管审批" />
              </template>
              <template v-else>
                <el-option value="WRITE_APPROVAL" label="执行前需确认或审批（默认）" />
                <el-option value="AUTO" label="允许已授权员工直接调用" />
              </template>
            </LiquidGlassSelect>
          </li>
        </ul>
        <p v-else class="onboarding-muted-note">
          本批没有需要配置确认方式的操作。
        </p>
      </template>
      <template v-else>
        <h4>提交规则 · 共 {{ writePolicyRows.length }} 项</h4>
        <section v-for="group in policySummary" :key="group.key" class="policy-summary">
          <strong>{{ group.label }} · {{ group.count }} 项</strong>
          <dl v-for="[key, mod] in group.modules" :key="key">
            <dt>{{ mod.name }}</dt>
            <dd>{{ mod.actions.join('、') }}</dd>
          </dl>
        </section>
        <p v-if="writePolicyRows.some(row => row.targetKind === 'CAPABILITY')">
          员工 MCP 按服务统一控制写入审批。只要有一项要求确认或审批，其他后端写入也需确认或审批。
        </p>
        <p>员工调用仍需角色授权。发布后请使用员工身份核对权限和执行结果。</p>
      </template>
    </section>
    <template #footer>
      <div class="publish-actions">
        <LiquidGlassButton v-if="!canWrite" :disabled="submitting" @click="emit('close')">关闭</LiquidGlassButton>
        <LiquidGlassButton v-else :disabled="submitting" @click="finalReview ? finalReview = false : emit('close')">
          {{ finalReview ? '返回修改' : '取消' }}
        </LiquidGlassButton>
        <LiquidGlassButton v-if="canWrite && !finalReview" type="primary" data-testid="review-policies" :disabled="blocked" @click="finalReview = true">
          下一步，确认范围
        </LiquidGlassButton>
        <LiquidGlassButton
          v-else-if="canWrite" type="primary" data-testid="confirm-open-btn" :disabled="blocked" :loading="submitting"
          @click="emit('publish', revision, { ...draftPolicies })"
        >确认并发布</LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
</template>

<style scoped lang="scss">
.publish-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 10px;
}

.policy-summary {
  font-size: 13px;
  line-height: 1.65;

  dl {
    display: grid;
    grid-template-columns: minmax(72px, 23%) minmax(0, 1fr);
    gap: 12px;
    margin: 0;
    padding: 8px 0;
    border-bottom: 1px solid var(--border-divider);
  }
  dt { font-weight: 600; }
  dd { margin: 0; color: var(--text-secondary); }
}

.onboarding-open-panel {
  overflow-wrap: anywhere;
  p, h4 { margin: 0; }
  p { font-size: 13px; line-height: 1.7; color: var(--text-secondary); }
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px 16px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
}

.onboarding-open-panel__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;

  h4 {
    margin: 0;
    font-size: 14px;
    font-weight: 600;
    color: var(--text-primary);
  }

  span {
    font-size: 12px;
    color: var(--text-muted);
  }
}

.onboarding-policy-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.onboarding-policy-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 8px 10px;
  border-radius: var(--radius-md);
  background: var(--surface-hover);
}

.onboarding-policy-list__label {
  display: flex;
  flex-direction: column;
  gap: 2px;

  strong {
    font-size: 13px;
    color: var(--text-primary);
  }

  small {
    font-size: 12px;
    color: var(--text-muted);
  }
}

.onboarding-policy-select {
  width: min(310px, 100%);
}

</style>
