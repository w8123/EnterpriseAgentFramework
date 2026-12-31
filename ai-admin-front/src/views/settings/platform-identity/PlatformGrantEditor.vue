<template>
  <div class="grant-editor">
    <div v-if="!modelValue.length" class="grant-empty">
      <el-icon><Lock /></el-icon>
      <div>
        <strong>尚未授权</strong>
        <span>账号可以登录个人空间，但不会获得管理端平台资源访问权限。</span>
      </div>
    </div>

    <div v-for="(grant, index) in modelValue" :key="`${grant.roleId}-${index}`" class="grant-item">
      <div v-if="grant.preservedGrants?.length" class="grant-meta-line" role="alert">
        <strong>{{ grant.roleName || grant.roleCode || '角色 #' + grant.roleId }}</strong>
        <span class="grant-hint">原授权范围冲突或不受支持，无法保存。请核对后删除该行，按需重新授权。</span>
        <span class="conflict-scopes">{{ formatPreservedGrants(grant) }}</span>
        <el-button :icon="Delete" circle plain aria-label="删除授权" @click="removeGrant(index)" />
      </div>
      <div v-else class="grant-row">
        <el-select
          :model-value="grant.roleId || undefined"
          filterable
          placeholder="选择角色"
          aria-label="选择授权角色"
          @update:model-value="selectRole(index, Number($event))"
        >
          <el-option
            v-for="role in roleOptionsForRow(grant)"
            :key="role.id"
            :label="`${role.roleName} (${role.roleCode})`"
            :value="role.id"
            :disabled="role.status !== 'ACTIVE'"
          >
            <div class="role-option">
              <span class="role-option__name">{{ role.roleName }}</span>
              <small class="role-option__meta">
                {{ role.roleCode }} · {{ isBuiltInSystemRole(role) ? '内置' : '自定义' }}
                <template v-if="role.status !== 'ACTIVE'"> · 已停用</template>
                <template v-else> · {{ canAssignIndependent(role.id) ? '项目 / 全局 / 独立资源' : roleScopePolicyLabel(role.roleCode) }}</template>
              </small>
            </div>
          </el-option>
        </el-select>

        <el-segmented
          :model-value="grant.scopeType"
          :options="scopeOptionsForRow(grant)"
          :disabled="isScopeLocked(grant)"
          aria-label="授权作用范围"
          @update:model-value="updateScope(index, String($event) as PlatformGrantEditorRow['scopeType'])"
        />

        <div v-if="grant.scopeType === 'PROJECT'" class="grant-project-field">
          <ProjectMultiSelect
            :model-value="knownProjectIdsOfRow(grant)"
            placeholder="选择授权项目（可多选）"
            @update:model-value="updateKnownProjects(index, $event)"
          />
          <div v-if="unknownProjects(grant).length" class="unknown-projects" aria-label="未在当前项目目录匹配到的既有项目授权">
            <el-tag
              v-for="item in unknownProjects(grant)"
              :key="item.placeholderId"
              type="warning"
              size="small"
              effect="plain"
              closable
              class="unknown-project-tag"
              @close="removeUnknownProject(index, item.placeholderId)"
            >
              未知项目: {{ item.scopeValue }}
            </el-tag>
            <span class="unknown-projects__note">未在当前目录匹配到，保存时将保留原授权；点 × 可移除。</span>
          </div>
        </div>
        <el-input
          v-else
          :model-value="globalScopeDisplayText(grant)"
          disabled
          :aria-label="grant.scopeType === 'INDEPENDENT' ? '独立资源说明' : '全局范围说明'"
        />

        <el-button :icon="Delete" circle plain aria-label="删除授权" @click="removeGrant(index)" />
      </div>

      <div v-if="!grant.preservedGrants?.length && roleHint(grant)" class="grant-meta-line">
        <p class="grant-hint">{{ roleHint(grant) }}</p>
      </div>
    </div>

    <div class="grant-editor__footer">
      <el-button :icon="Plus" plain @click="addGrant">添加角色授权</el-button>
      <span class="grant-editor__rule-note">自定义角色只含独立资源相关权限时可选择「独立资源」。需要跨项目管理时才选择「全部项目」。</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { Delete, Lock, Plus } from '@element-plus/icons-vue'
import ProjectMultiSelect from '@/components/ProjectMultiSelect.vue'
import type { PlatformRoleManagementView } from '@/api/platformAuth'
import { useProjectStore } from '@/store/project'
import {
  applyRoleSelectionToGrantRow,
  applyScopeSelectionToGrantRow,
  createEmptyGrantEditorRow,
  isBuiltInSystemRole,
  knownProjectIdsOfRow,
  removeRowUnknownProject,
  resolveRoleScopePolicy,
  roleScopePolicyLabel,
  supportsIndependentScope,
  unknownProjectEntriesOfRow,
  updateRowKnownProjects,
  type PlatformGrantEditorRow,
} from '@/utils/platformUserGrants'

const props = defineProps<{
  modelValue: PlatformGrantEditorRow[]
  roles: PlatformRoleManagementView[]
}>()

const emit = defineEmits<{
  'update:modelValue': [value: PlatformGrantEditorRow[]]
}>()

const projectStore = useProjectStore()
const activeRoles = computed(() => props.roles.filter((role) => role.status === 'ACTIVE'))

interface RoleOptionItem {
  id: number
  roleCode: string
  roleName: string
  roleKind: 'SYSTEM' | 'CUSTOM'
  status: string
  description?: string
}

function roleOf(roleId: number, fallbackRow?: PlatformGrantEditorRow): RoleOptionItem | undefined {
  const matched = props.roles.find((role) => role.id === roleId)
  if (matched) return matched
  if (fallbackRow && fallbackRow.roleId === roleId && roleId > 0) {
    return {
      id: roleId,
      roleCode: fallbackRow.roleCode || `ROLE_${roleId}`,
      roleName: fallbackRow.roleName || fallbackRow.roleCode || `角色 #${roleId}`,
      roleKind: isBuiltInSystemRole(fallbackRow) ? 'SYSTEM' : 'CUSTOM',
      status: 'INACTIVE',
    }
  }
  return undefined
}

function roleOptionsForRow(row: PlatformGrantEditorRow): RoleOptionItem[] {
  const list: RoleOptionItem[] = [...activeRoles.value]
  if (row.roleId && !list.some((role) => role.id === row.roleId)) {
    const current = roleOf(row.roleId, row)
    if (current) list.unshift(current)
  }
  return list
}

function policyOfRow(row: PlatformGrantEditorRow) {
  const role = roleOf(row.roleId, row)
  return resolveRoleScopePolicy(role?.roleCode ?? row.roleCode)
}

function canAssignIndependent(roleId: number) {
  const role = props.roles.find(item => item.id === roleId)
  return role?.status === 'ACTIVE' && supportsIndependentScope(role)
}

function scopeOptionsForRow(row: PlatformGrantEditorRow) {
  const policy = policyOfRow(row)
  return [
    {
      label: '指定项目',
      value: 'PROJECT',
      disabled: policy === 'GLOBAL_ONLY',
    },
    {
      label: '独立资源',
      value: 'INDEPENDENT',
      disabled: !canAssignIndependent(row.roleId),
    },
    {
      label: '全部项目',
      value: 'GLOBAL',
      disabled: policy === 'PROJECT_ONLY',
    },
  ]
}

function isScopeLocked(row: PlatformGrantEditorRow) {
  const policy = policyOfRow(row)
  if (policy === 'GLOBAL_ONLY' && row.scopeType === 'GLOBAL') return true
  if (policy === 'PROJECT_ONLY' && row.scopeType === 'PROJECT') return true
  return false
}

function globalScopeDisplayText(row: PlatformGrantEditorRow): string {
  if (row.scopeType === 'INDEPENDENT') return '按单项资源授权使用，不授予项目权限'
  return '全部项目（平台全局）'
}

function formatPreservedGrants(row: PlatformGrantEditorRow): string {
  return (row.preservedGrants ?? [])
    .map((item) => `${item.scopeType}:${item.scopeValue}`)
    .join('、')
}

function roleHint(row: PlatformGrantEditorRow): string {
  if (!row.roleId) return ''
  const role = roleOf(row.roleId, row)
  const policy = policyOfRow(row)
  const scopeNote =
    policy === 'GLOBAL_ONLY'
      ? '平台管理员仅支持全局范围，拥有跨全部项目的治理权限。'
      : policy === 'PROJECT_ONLY'
        ? '内置项目角色仅限指定项目范围生效，不可授予全局。'
        : row.scopeType === 'INDEPENDENT'
          ? '仅可创建有对应写权限的独立资源。协作与使用权限由各资源负责人分配。'
        : row.scopeType === 'GLOBAL'
          ? '已显式选择全部项目范围；如仅负责部分业务系统，请切回「指定项目」。'
          : '默认限定在所选项目生效；确需覆盖全部业务系统时再显式切换为「全部项目」。'
  const inactiveNote = role && role.status !== 'ACTIVE' ? '当前角色已停用，保留原有授权记录。' : ''
  return [role?.description, scopeNote, inactiveNote].filter(Boolean).join(' ')
}

function unknownProjects(row: PlatformGrantEditorRow) {
  return unknownProjectEntriesOfRow(row)
}

function replaceRows(rows: PlatformGrantEditorRow[]) {
  emit('update:modelValue', rows)
}

function replaceRow(index: number, nextRow: PlatformGrantEditorRow) {
  replaceRows(props.modelValue.map((row, rowIndex) => (rowIndex === index ? nextRow : row)))
}

function selectRole(index: number, roleId: number) {
  const current = props.modelValue[index]
  if (!current) return
  const targetRole = roleOf(roleId, current) ?? { id: roleId }
  replaceRow(index, applyRoleSelectionToGrantRow(current, targetRole))
}

function updateScope(index: number, scopeType: PlatformGrantEditorRow['scopeType']) {
  const current = props.modelValue[index]
  if (!current) return
  if (scopeType === 'INDEPENDENT' && !canAssignIndependent(current.roleId)) return
  const role = roleOf(current.roleId, current)
  replaceRow(index, applyScopeSelectionToGrantRow(current, scopeType, role?.roleCode))
}

function updateKnownProjects(index: number, projectIds: number[]) {
  const current = props.modelValue[index]
  if (!current) return
  replaceRow(index, updateRowKnownProjects(current, projectIds, projectStore.projects))
}

function removeUnknownProject(index: number, placeholderId: number) {
  const current = props.modelValue[index]
  if (!current) return
  replaceRow(index, removeRowUnknownProject(current, placeholderId))
}

function removeGrant(index: number) {
  replaceRows(props.modelValue.filter((_, rowIndex) => rowIndex !== index))
}

function addGrant() {
  replaceRows([...props.modelValue, createEmptyGrantEditorRow()])
}
</script>

<style scoped lang="scss">
.grant-editor {
  display: grid;
  gap: 12px;
}

.grant-item {
  display: grid;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.grant-row {
  display: grid;
  grid-template-columns: minmax(185px, 0.95fr) minmax(245px, auto) minmax(165px, 1.15fr) 36px;
  gap: 10px;
  align-items: start;
}

.grant-project-field {
  display: grid;
  min-width: 0;
  gap: 6px;
}

.unknown-projects {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.unknown-project-tag {
  max-width: 100%;
}

.unknown-projects__note {
  color: var(--status-warning);
  font-size: 11px;
  line-height: 1.4;
}

.grant-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 12px;
}

.grant-hint {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.conflict-scopes {
  overflow-wrap: anywhere;
  color: var(--status-warning);
  font-size: 12px;
  line-height: 1.4;
}

.grant-editor__footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px 14px;
}

.grant-editor__rule-note {
  color: var(--text-secondary);
  font-size: 12px;
}

.grant-empty {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
  border: 1px dashed var(--border-divider);
  border-radius: var(--radius-lg);
  color: var(--text-secondary);
  background: var(--surface-glass-control);

  .el-icon {
    flex: 0 0 auto;
    font-size: 22px;
  }

  div {
    display: grid;
    gap: 3px;
  }

  strong {
    color: var(--text-primary);
  }

  span {
    font-size: 13px;
  }
}

.role-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;

  &__name {
    font-weight: 500;
  }

  &__meta {
    color: var(--text-secondary);
    font-size: 11px;
  }
}

@media (max-width: 980px) {
  .grant-row {
    grid-template-columns: 1fr;
  }
}
</style>
