<template>
  <section class="project-rule-panel">
    <LiquidGlassTable
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="rule-table"
      :loading="loading"
      :total="filteredRules.length"
      :page-sizes="[10, 20, 50, 100]"
      :show-pagination="filteredRules.length > 10"
      pagination-label="自动授权规则分页"
    >
      <template #toolbar>
        <div class="panel-toolbar">
          <div class="panel-toolbar__filters">
            <LiquidGlassInput
              v-model="keyword"
              class="keyword-filter"
              clearable
              :prefix-icon="Search"
              placeholder="搜索规则名称、组织、岗位、团队或授予角色"
              aria-label="搜索自动授权规则"
            />
            <LiquidGlassSelect
              v-model="stateFilter"
              class="compact-filter"
              clearable
              placeholder="全部状态"
              dropdown-title="规则状态"
              aria-label="规则状态"
            >
              <el-option label="生效中" value="ACTIVE" />
              <el-option label="已停用" value="DISABLED" />
              <el-option label="已过期" value="EXPIRED" />
            </LiquidGlassSelect>
            <LiquidGlassButton
              v-if="keyword.trim() || stateFilter"
              aria-label="重置规则筛选"
              @click="resetFilters"
            >重置</LiquidGlassButton>
          </div>
          <div class="panel-toolbar__actions">
            <LiquidGlassButton
              type="primary"
              :icon="Plus"
              :disabled="!detail || loading || submitting || !hasGrantableRoles"
              @click="emit('openCreateRule')"
            >新建规则</LiquidGlassButton>
          </div>
        </div>
      </template>

      <el-table :data="pagedRules" row-key="id">
        <el-table-column label="规则 / 项目" min-width="200">
          <template #default="{ row }">
            <div class="rule-title-cell">
              <strong>{{ row.rule.name }}</strong>
              <small>{{ projectName }}</small>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="匹配条件" min-width="260">
          <template #default="{ row }">
            <span class="condition-text">{{ row.conditionText }}</span>
          </template>
        </el-table-column>

        <el-table-column label="授予角色" min-width="150">
          <template #default="{ row }">
            <div class="role-cell">
              <span>{{ row.roleName }}</span>
              <el-tag
                v-if="row.rule.roleCode === PROJECT_ADMIN_ROLE_CODE"
                size="small"
                type="warning"
                effect="plain"
              >项目管理员</el-tag>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="匹配人员" width="120">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :aria-label="`查看规则 ${row.rule.name} 的匹配人员`"
              @click="openMatchPreview(row)"
            >{{ row.matchedCount }} 人</el-button>
          </template>
        </el-table-column>

        <el-table-column label="状态" min-width="175">
          <template #default="{ row }">
            <div class="state-cell">
              <el-tag :type="row.state.tagType" effect="light">
                {{ row.state.label }}
              </el-tag>
              <small class="expiry-note">
                {{ row.rule.expiresAt ? `至 ${formatDisplayDateTime(row.rule.expiresAt)}` : '长期有效' }}
              </small>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="144" fixed="right" align="right">
          <template #default="{ row }">
            <el-tooltip
              :disabled="canManageRule(row.rule)"
              content="仅平台管理员可修改授予项目管理员（PROJECT_ADMIN）的规则"
              placement="top"
            >
              <span class="action-wrap">
                <el-button
                  link
                  type="primary"
                  :disabled="submitting || !canManageRule(row.rule)"
                  @click="emit('openEditRule', row.rule)"
                >编辑</el-button>
                <el-button
                  link
                  :type="row.rule.enabled ? 'warning' : 'success'"
                  :disabled="submitting || !canManageRule(row.rule)"
                  @click="emit('requestToggleRule', row.rule)"
                >{{ row.rule.enabled ? '停用' : '启用' }}</el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="keyword.trim() || stateFilter ? '没有匹配的自动授权规则' : '当前项目暂未配置自动授权规则'" />
        </template>
      </el-table>
    </LiquidGlassTable>

    <p class="rule-footnote">
      所有条件需同时满足，组织与岗位按同一条任职匹配；人员调动或团队变更后自动更新。
    </p>

    <AppDialog
      v-model="previewOpen"
      :title="previewTarget ? `${previewTarget.rule.name} · 匹配人员` : '匹配人员预览'"
      :description="previewTarget ? `匹配条件：${previewTarget.conditionText} ｜ 授予角色：${previewTarget.roleName}` : ''"
      width="700px"
    >
      <template v-if="previewTarget">
        <div class="preview-summary">
          <span>共匹配 <strong>{{ previewTarget.matchedPeople.length }}</strong> 位目录人员</span>
          <span v-if="previewTarget.missingCount > 0" class="muted">
            （另有 {{ previewTarget.missingCount }} 条标识不在当前可见人员目录）
          </span>
        </div>
        <el-table
          v-if="previewTarget.matchedPeople.length"
          :data="previewTarget.matchedPeople"
          row-key="id"
          size="small"
          max-height="360"
        >
          <el-table-column label="人员" min-width="160">
            <template #default="{ row }">
              <strong>{{ row.name }}</strong>
              <span class="preview-username">@{{ row.username }}</span>
            </template>
          </el-table-column>
          <el-table-column label="组织与岗位" min-width="210">
            <template #default="{ row }">
              <div v-if="personAppointments(row).length">
                <div v-for="(line, idx) in personAppointments(row)" :key="idx">{{ line }}</div>
              </div>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="所属团队" min-width="170">
            <template #default="{ row }">
              <div v-if="personTeams(row).length" class="preview-teams">
                <el-tag
                  v-for="team in personTeams(row)"
                  :key="team"
                  size="small"
                  type="info"
                  effect="plain"
                >{{ team }}</el-tag>
              </div>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag :type="isPersonActive(row) ? 'success' : 'info'" size="small" effect="light">
                {{ formatPersonStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <el-empty v-else description="当前没有匹配的目录人员" />
      </template>
      <template #footer>
        <LiquidGlassButton @click="previewOpen = false">关闭</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Plus, Search } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import {
  buildUnitMap,
  canGrantProjectRole,
  filterGrantableRoles,
  formatDisplayDateTime,
  formatPersonAppointments,
  formatPersonStatusLabel,
  formatPersonTeams,
  formatRuleCondition,
  isPersonActive,
  PROJECT_ADMIN_ROLE_CODE,
  resolveRoleName,
  resolveRuleMatchedPeople,
  resolveRuleState,
  type ProjectAutoGrantRule,
  type ProjectDirectoryPerson,
  type ProjectMembersDetail,
  type RuleLifecycleState,
} from './projectMembers'

interface RuleViewRow {
  rule: ProjectAutoGrantRule
  conditionText: string
  roleName: string
  matchedPeople: ProjectDirectoryPerson[]
  matchedCount: number
  missingCount: number
  state: RuleLifecycleState
}

const props = defineProps<{
  detail: ProjectMembersDetail | null
  projectCode: string
  projectName: string
  loading: boolean
  submitting: boolean
}>()

const emit = defineEmits<{
  openCreateRule: []
  openEditRule: [rule: ProjectAutoGrantRule]
  requestToggleRule: [rule: ProjectAutoGrantRule]
}>()

const keyword = ref('')
const stateFilter = ref('')
const currentPage = ref(1)
const pageSize = ref(20)
const previewOpen = ref(false)
const previewRuleId = ref<number | null>(null)

const unitMap = computed(() => buildUnitMap(props.detail?.units ?? []))

const hasGrantableRoles = computed(() => (
  filterGrantableRoles(props.detail?.roles ?? [], Boolean(props.detail?.platformAdmin)).length > 0
))

const ruleRows = computed<RuleViewRow[]>(() => {
  const detail = props.detail
  if (!detail) return []
  return detail.rules.map((rule) => {
    const matchedPeople = resolveRuleMatchedPeople(rule, detail.people, detail.units)
    const serverIdsCount = Array.isArray(rule.matchedIds) ? rule.matchedIds.length : matchedPeople.length
    return {
      rule,
      conditionText: formatRuleCondition(rule, unitMap.value),
      roleName: resolveRoleName(rule.roleCode, detail.roles),
      matchedPeople,
      matchedCount: serverIdsCount,
      missingCount: Math.max(0, serverIdsCount - matchedPeople.length),
      state: resolveRuleState(rule),
    }
  })
})

const previewTarget = computed<RuleViewRow | null>(() => (
  previewRuleId.value == null
    ? null
    : ruleRows.value.find((row) => row.rule.id === previewRuleId.value) ?? null
))

const filteredRules = computed<RuleViewRow[]>(() => {
  const term = keyword.value.trim().toLowerCase()
  return ruleRows.value.filter((row) => {
    if (stateFilter.value && row.state.code !== stateFilter.value) return false
    if (!term) return true
    return [row.rule.name, row.conditionText, row.roleName, props.projectName]
      .some((text) => text?.toLowerCase().includes(term))
  })
})

const pagedRules = computed<RuleViewRow[]>(() => {
  const offset = (currentPage.value - 1) * pageSize.value
  return filteredRules.value.slice(offset, offset + pageSize.value)
})

watch([keyword, stateFilter], () => {
  currentPage.value = 1
})

watch(() => props.projectCode, () => {
  previewOpen.value = false
  previewRuleId.value = null
  resetFilters()
})

function resetFilters() {
  keyword.value = ''
  stateFilter.value = ''
  currentPage.value = 1
}

function canManageRule(rule: ProjectAutoGrantRule): boolean {
  return canGrantProjectRole(rule.roleCode, Boolean(props.detail?.platformAdmin))
}

function openMatchPreview(row: RuleViewRow) {
  previewRuleId.value = row.rule.id
  previewOpen.value = true
}

function personAppointments(person: ProjectDirectoryPerson): string[] {
  return formatPersonAppointments(person, unitMap.value)
}

function personTeams(person: ProjectDirectoryPerson): string[] {
  return formatPersonTeams(person, unitMap.value)
}
</script>

<style scoped lang="scss">
.project-rule-panel {
  display: flex;
  min-height: 100%;
  flex-direction: column;
  gap: var(--layout-control-gap);
}

.rule-table {
  min-height: 0;
}

.panel-toolbar {
  display: flex;
  width: 100%;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--layout-control-gap);
}

.panel-toolbar__filters {
  display: flex;
  flex: 1 1 420px;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--layout-control-gap);
}

.panel-toolbar__actions {
  display: flex;
  align-items: center;
  gap: var(--layout-control-gap);
}

.keyword-filter {
  flex: 2 1 280px;
  min-width: 220px;
}

.compact-filter {
  flex: 0 1 156px;
}

.rule-title-cell {
  display: grid;
  gap: 2px;

  strong {
    color: var(--text-primary);
    font-weight: 650;
  }

  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}

.condition-text {
  color: var(--text-secondary);
  line-height: 1.5;
}

.role-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  color: var(--text-primary);
}

.state-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
}

.expiry-note {
  color: var(--text-muted);
  font-size: 11px;
}

.action-wrap {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.rule-footnote {
  margin: 0;
  padding: 0 4px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.preview-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
  color: var(--text-secondary);
  font-size: 13px;
}

.preview-username {
  margin-left: 6px;
  color: var(--text-muted);
  font-size: 12px;
}

.preview-teams {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.muted {
  color: var(--text-muted);
  font-size: 12px;
}

@media (max-width: 820px) {
  .panel-toolbar,
  .panel-toolbar__filters,
  .panel-toolbar__actions {
    width: 100%;
    align-items: stretch;
  }

  .compact-filter {
    flex: 1 1 100%;
  }
}
</style>
