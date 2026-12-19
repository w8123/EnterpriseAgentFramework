<template>
  <section class="project-member-panel">
    <LiquidGlassTable
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="member-table"
      :loading="loading"
      :total="filteredRows.length"
      :page-sizes="[10, 20, 50, 100]"
      :show-pagination="filteredRows.length > 10"
      pagination-label="项目成员分页"
    >
      <template #toolbar>
        <div class="panel-toolbar">
          <div class="panel-toolbar__filters">
            <LiquidGlassInput
              v-model="keyword"
              class="keyword-filter"
              clearable
              :prefix-icon="Search"
              placeholder="搜索成员、团队或授权来源"
              aria-label="搜索项目成员"
            />
            <LiquidGlassSelect
              v-model="orgFilter"
              class="compact-filter"
              clearable
              placeholder="全部组织"
              dropdown-title="按组织筛选（含下级）"
              aria-label="按组织筛选"
            >
              <el-option
                v-for="org in orgOptions"
                :key="org.id"
                :label="org.indentLabel"
                :value="org.id"
              />
            </LiquidGlassSelect>
            <LiquidGlassSelect
              v-model="teamFilter"
              class="compact-filter"
              clearable
              placeholder="全部团队"
              dropdown-title="按团队筛选"
              aria-label="按团队筛选"
            >
              <el-option
                v-for="team in teamOptions"
                :key="team.id"
                :label="team.name"
                :value="team.id"
              />
            </LiquidGlassSelect>
            <LiquidGlassSelect
              v-model="roleFilter"
              class="compact-filter"
              clearable
              placeholder="全部角色"
              dropdown-title="按项目角色筛选"
              aria-label="按项目角色筛选"
            >
              <el-option
                v-for="role in roleFilterOptions"
                :key="role.code"
                :label="role.name"
                :value="role.code"
              />
            </LiquidGlassSelect>
            <LiquidGlassSelect
              v-model="statusFilter"
              class="compact-filter"
              clearable
              placeholder="全部状态"
              dropdown-title="访问状态"
              aria-label="访问状态"
            >
              <el-option label="生效中" value="ACTIVE" />
              <el-option label="已暂停" value="SUSPENDED" />
              <el-option label="已过期" value="EXPIRED" />
              <el-option label="非在职人员" value="INACTIVE" />
            </LiquidGlassSelect>
            <LiquidGlassButton
              v-if="hasActiveFilters"
              aria-label="重置成员筛选"
              @click="resetFilters"
            >重置</LiquidGlassButton>
          </div>
          <div class="panel-toolbar__actions">
            <LiquidGlassButton
              type="primary"
              :icon="Plus"
              :disabled="!detail || loading || submitting"
              @click="emit('openAdd')"
            >添加成员</LiquidGlassButton>
          </div>
        </div>
      </template>

      <el-table :data="pagedRows" row-key="userId">
        <el-table-column label="成员" min-width="210">
          <template #default="{ row }">
            <div class="member-identity">
              <span class="member-avatar" aria-hidden="true">{{ initials(row.displayName) }}</span>
              <div class="member-identity__meta">
                <div class="member-identity__title">
                  <strong v-if="protectedIds.has(row.userId)">{{ row.displayName }}</strong>
                  <button
                    v-else
                    type="button"
                    class="member-name-btn"
                    :disabled="submitting"
                    @click="emit('openManage', row)"
                  >{{ row.displayName }}</button>
                  <el-tag v-if="!row.person" size="small" type="warning" effect="plain">目录缺失</el-tag>
                  <el-tag v-else-if="!row.personActive" size="small" type="danger" effect="plain">
                    {{ row.personStatusLabel }}
                  </el-tag>
                </div>
                <span class="member-username">@{{ row.username }}</span>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="组织任职与团队" min-width="240">
          <template #default="{ row }">
            <div v-if="row.appointmentsText.length || row.teamsText.length" class="unit-stack">
              <div v-for="(item, idx) in row.appointmentsText" :key="`appt-${idx}`" class="appointment-line">
                {{ item }}
              </div>
              <div v-if="row.teamsText.length" class="team-tags">
                <el-tag
                  v-for="teamName in row.teamsText"
                  :key="teamName"
                  size="small"
                  type="info"
                  effect="plain"
                >团队：{{ teamName }}</el-tag>
              </div>
            </div>
            <span v-else class="muted">未分配组织或团队</span>
          </template>
        </el-table-column>

        <el-table-column label="项目角色与权限来源" min-width="340">
          <template #default="{ row }">
            <div v-if="row.grants.length" class="grant-list">
              <div
                v-for="(grant, index) in row.grants"
                :key="`${grant.roleCode}-${grant.source}-${index}`"
                class="grant-chip"
                :class="{ 'is-expired': isDateTimeExpired(grant.expiresAt) }"
              >
                <span class="grant-chip__role">
                  {{ grant.roleName || resolveRoleName(grant.roleCode, detail?.roles ?? []) }}
                </span>
                <span
                  class="grant-chip__source"
                  :class="{ 'is-direct': grant.source === DIRECT_GRANT_SOURCE }"
                >{{ formatGrantSourceLabel(grant.source) }}</span>
                <span v-if="grant.expiresAt" class="grant-chip__expiry">
                  {{ isDateTimeExpired(grant.expiresAt) ? '已过期' : `至 ${formatDisplayDateTime(grant.expiresAt)}` }}
                </span>
                <button
                  v-if="grant.editable && !protectedIds.has(row.userId)"
                  type="button"
                  class="grant-chip__remove"
                  :disabled="submitting"
                  :aria-label="`移除 ${row.displayName} 的直接角色 ${grant.roleName || grant.roleCode}`"
                  title="移除此直接授权角色"
                  @click.stop="emit('requestRemoveGrant', { row, grant })"
                >
                  <el-icon aria-hidden="true"><Close /></el-icon>
                </button>
              </div>
            </div>
            <span v-else class="muted">当前无角色授权（仅保留访问状态记录）</span>
          </template>
        </el-table-column>

        <el-table-column label="访问状态" width="116">
          <template #default="{ row }">
            <el-tag :type="row.accessState.tagType" effect="light">
              {{ row.accessState.label }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="168" fixed="right" align="right">
          <template #default="{ row }">
            <span v-if="protectedIds.has(row.userId)" class="muted">仅平台管理员可调整</span>
            <el-button
              v-else
              link
              type="primary"
              :disabled="submitting"
              @click="emit('openManage', row)"
            >调整角色</el-button>
            <el-button
              v-if="!protectedIds.has(row.userId)"
              link
              :type="row.suspended ? 'success' : 'warning'"
              :disabled="submitting"
              @click="emit('requestToggleSuspend', row)"
            >{{ row.suspended ? '恢复访问' : '暂停访问' }}</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="hasActiveFilters ? '没有匹配筛选条件的项目成员' : '当前项目暂无成员，可点击右上角添加目录人员或配置自动授权规则'" />
        </template>
      </el-table>
    </LiquidGlassTable>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Close, Plus, Search } from '@element-plus/icons-vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import {
  buildMemberViewRows,
  protectedProjectAdmins,
  buildOrgTreeOptions,
  buildUnitMap,
  DIRECT_GRANT_SOURCE,
  formatDisplayDateTime,
  formatGrantSourceLabel,
  isDateTimeExpired,
  isOrgInSubtree,
  resolveRoleName,
  type ProjectDirectoryUnit,
  type ProjectGrantableRole,
  type ProjectMemberGrant,
  type ProjectMembersDetail,
  type ProjectMemberViewRow,
} from './projectMembers'

const props = defineProps<{
  detail: ProjectMembersDetail | null
  projectCode: string
  loading: boolean
  submitting: boolean
}>()

const emit = defineEmits<{
  openAdd: []
  openManage: [row: ProjectMemberViewRow]
  requestRemoveGrant: [payload: { row: ProjectMemberViewRow; grant: ProjectMemberGrant }]
  requestToggleSuspend: [row: ProjectMemberViewRow]
}>()

const keyword = ref('')
const orgFilter = ref<number | undefined>(undefined)
const teamFilter = ref<number | undefined>(undefined)
const roleFilter = ref('')
const statusFilter = ref('')
const currentPage = ref(1)
const pageSize = ref(20)

const unitMap = computed(() => buildUnitMap(props.detail?.units ?? []))
const orgOptions = computed(() => buildOrgTreeOptions(props.detail?.units ?? []))
const teamOptions = computed<ProjectDirectoryUnit[]>(() => (
  (props.detail?.units ?? []).filter((unit) => unit.kind === 'TEAM')
))

const protectedIds = computed(() => protectedProjectAdmins(props.detail))
const memberRows = computed<ProjectMemberViewRow[]>(() => (
  props.detail ? buildMemberViewRows(props.detail) : []
))

const roleFilterOptions = computed<ProjectGrantableRole[]>(() => {
  const seen = new Map<string, string>()
  for (const role of props.detail?.roles ?? []) {
    seen.set(role.code, role.name)
  }
  for (const row of memberRows.value) {
    for (const grant of row.grants) {
      if (!seen.has(grant.roleCode)) {
        seen.set(grant.roleCode, resolveRoleName(grant.roleCode, props.detail?.roles ?? [], grant.roleName))
      }
    }
  }
  return Array.from(seen.entries()).map(([code, name]) => ({ code, name }))
})

const hasActiveFilters = computed(() => Boolean(
  keyword.value.trim()
  || orgFilter.value != null
  || teamFilter.value != null
  || roleFilter.value
  || statusFilter.value,
))

const filteredRows = computed<ProjectMemberViewRow[]>(() => {
  const term = keyword.value.trim().toLowerCase()
  const targetOrgId = orgFilter.value
  const targetTeamId = teamFilter.value
  const targetRole = roleFilter.value
  const targetStatus = statusFilter.value

  return memberRows.value.filter((row) => {
    if (targetOrgId != null) {
      const appointments = row.person?.appointments ?? []
      if (!appointments.some((appt) => isOrgInSubtree(appt.orgId, targetOrgId, unitMap.value))) {
        return false
      }
    }
    if (targetTeamId != null) {
      const teamIds = row.person?.teamIds ?? []
      if (!teamIds.includes(targetTeamId)) return false
    }
    if (targetRole) {
      if (!row.grants.some((grant) => grant.roleCode === targetRole)) return false
    }
    if (targetStatus) {
      if (row.accessState.code !== targetStatus) return false
    }
    if (!term) return true

    const haystacks = [
      row.displayName,
      row.username,
      ...row.appointmentsText,
      ...row.teamsText,
      ...row.grants.flatMap((grant) => [
        grant.roleCode,
        grant.roleName,
        formatGrantSourceLabel(grant.source),
      ]),
    ]
    return haystacks.some((item) => item?.toLowerCase().includes(term))
  })
})

const pagedRows = computed<ProjectMemberViewRow[]>(() => {
  const offset = (currentPage.value - 1) * pageSize.value
  return filteredRows.value.slice(offset, offset + pageSize.value)
})

watch([keyword, orgFilter, teamFilter, roleFilter, statusFilter], () => {
  currentPage.value = 1
})

watch(() => props.projectCode, () => {
  resetFilters()
})

watch(() => filteredRows.value.length, (total) => {
  const maxPage = Math.max(1, Math.ceil(total / pageSize.value))
  if (currentPage.value > maxPage) {
    currentPage.value = maxPage
  }
})

function resetFilters() {
  keyword.value = ''
  orgFilter.value = undefined
  teamFilter.value = undefined
  roleFilter.value = ''
  statusFilter.value = ''
  currentPage.value = 1
}

function initials(name: string): string {
  return (name || '?').trim().slice(0, 2).toUpperCase()
}
</script>

<style scoped lang="scss">
.project-member-panel {
  display: flex;
  min-height: 100%;
  flex-direction: column;
}

.member-table {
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
  flex: 1 1 560px;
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
  flex: 2 1 260px;
  min-width: 220px;
}

.compact-filter {
  flex: 1 1 144px;
  max-width: 190px;
}

.member-identity {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.member-avatar {
  display: grid;
  width: 34px;
  height: 34px;
  flex: 0 0 auto;
  place-items: center;
  border: 1px solid rgb(var(--brand-primary-rgb) / 0.22);
  border-radius: var(--radius-md);
  color: var(--brand-on-surface);
  background: rgb(var(--brand-selected-rgb) / 0.5);
  font-size: 12px;
  font-weight: 700;
}

.member-identity__meta {
  display: grid;
  min-width: 0;
  gap: 2px;
}

.member-identity__title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.member-name-btn {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 650;
  cursor: pointer;
  text-align: left;

  &:hover:not(:disabled) {
    color: var(--text-link);
    text-decoration: underline;
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
    border-radius: var(--radius-sm);
  }

  &:disabled {
    cursor: not-allowed;
    opacity: 0.65;
  }
}

.member-username {
  color: var(--text-muted);
  font-size: 12px;
}

.unit-stack {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.appointment-line {
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.45;
}

.team-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.grant-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.grant-chip {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  font-size: 12px;
  line-height: 1.4;

  &.is-expired {
    border-style: dashed;
    opacity: 0.82;
  }
}

.grant-chip__role {
  color: var(--text-primary);
  font-weight: 600;
}

.grant-chip__source {
  padding: 1px 6px;
  border-radius: var(--radius-pill);
  color: var(--status-info);
  background: var(--status-info-soft);
  font-size: 11px;

  &.is-direct {
    color: var(--brand-on-surface);
    background: var(--brand-soft-bg);
  }
}

.grant-chip__expiry {
  color: var(--text-muted);
  font-size: 11px;
}

.grant-chip__remove {
  display: inline-flex;
  width: 18px;
  height: 18px;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--text-muted);
  cursor: pointer;
  transition: background-color var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;

  &:hover:not(:disabled) {
    color: var(--status-danger);
    background: var(--status-danger-soft);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 1px;
  }

  &:disabled {
    cursor: not-allowed;
    opacity: 0.5;
  }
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
    max-width: none;
  }
}
</style>
