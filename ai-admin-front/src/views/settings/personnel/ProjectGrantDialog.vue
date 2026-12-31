<template>
  <AppDialog
    :model-value="modelValue"
    :title="dialogTitle"
    :description="dialogDescription"
    width="660px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="mode === 'manage' && targetMember" class="existing-grants-section">
      <div class="section-header">
        <h4>当前角色与权限来源</h4>
        <el-tag :type="targetMember.accessState.tagType" size="small" effect="light">
          {{ targetMember.accessState.label }}
        </el-tag>
      </div>

      <div v-if="targetMember.grants.length" class="existing-grants-list">
        <div
          v-for="(grant, idx) in targetMember.grants"
          :key="`${grant.roleCode}-${grant.source}-${idx}`"
          class="existing-grant-row"
        >
          <div class="existing-grant-row__main">
            <span class="existing-grant-row__role">
              {{ grant.roleName || resolveRoleName(grant.roleCode, detail?.roles ?? []) }}
            </span>
            <el-tag
              size="small"
              :type="grant.source === DIRECT_GRANT_SOURCE ? 'primary' : 'info'"
              effect="plain"
            >{{ formatGrantSourceLabel(grant.source) }}</el-tag>
            <span class="existing-grant-row__expiry">
              {{ grant.expiresAt ? (isDateTimeExpired(grant.expiresAt) ? `已过期（${formatDisplayDateTime(grant.expiresAt)}）` : `至 ${formatDisplayDateTime(grant.expiresAt)}`) : '长期有效' }}
            </span>
          </div>
          <div class="existing-grant-row__action">
            <el-button
              v-if="grant.editable"
              link
              type="danger"
              :loading="submitting"
              :aria-label="`移除角色 ${grant.roleName || grant.roleCode}`"
              @click="handleRemoveExistingGrant(grant)"
            >移除角色</el-button>
            <span v-else class="readonly-hint">
              {{ grant.source === DIRECT_GRANT_SOURCE ? '受保护授权' : '由自动规则管理' }}
            </span>
          </div>
        </div>
      </div>
      <p v-else class="empty-grants-hint">当前成员暂无直接或规则角色授权，可在下方直接授予角色。</p>
    </div>

    <el-form label-position="top" class="grant-form" @submit.prevent>
      <div v-if="mode === 'manage'" class="section-divider">
        <span>新增或更新直接角色授权</span>
      </div>

      <el-form-item v-if="mode === 'add'" label="目录人员" required>
        <el-select
          v-model="selectedUserId"
          filterable
          clearable
          placeholder="搜索姓名、账号、组织或团队选择人员"
          aria-label="选择目录人员"
          class="full-width"
        >
          <el-option
            v-for="person in personOptions"
            :key="person.id"
            :label="person.optionLabel"
            :value="person.id"
            :disabled="!person.active"
          >
            <div class="person-option">
              <div class="person-option__primary">
                <span>{{ person.name }}</span>
                <small>@{{ person.username }}</small>
                <el-tag v-if="person.isExistingMember" size="small" type="info" effect="plain">已在项目</el-tag>
                <el-tag v-if="!person.active" size="small" type="danger" effect="plain">{{ person.statusLabel }}</el-tag>
              </div>
              <small v-if="person.unitSummary" class="person-option__secondary">{{ person.unitSummary }}</small>
            </div>
          </el-option>
        </el-select>
      </el-form-item>

      <div class="form-grid">
        <el-form-item label="授予项目角色" required>
          <el-select
            v-model="selectedRoleCode"
            placeholder="请选择项目角色"
            aria-label="选择授予项目角色"
            class="full-width"
          >
            <el-option
              v-for="role in roleOptions"
              :key="role.code"
              :label="role.name"
              :value="role.code"
              :disabled="!role.grantable"
            >
              <div class="role-option">
                <span>{{ role.name }}</span>
                <small v-if="!role.grantable">仅平台管理员可授予</small>
              </div>
            </el-option>
          </el-select>
        </el-form-item>

        <el-form-item label="过期时间（可选）">
          <el-date-picker
            v-model="expiresAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            format="YYYY-MM-DD HH:mm:ss"
            placeholder="留空表示长期有效"
            clearable
            aria-label="角色授权过期时间"
            class="full-width"
          />
        </el-form-item>
      </div>

      <el-form-item label="变更原因" required>
        <el-input
          ref="reasonInputRef"
          v-model="reason"
          maxlength="200"
          show-word-limit
          placeholder="请填写授权或移除原因，用于安全审计记录"
          aria-label="变更原因"
          @keydown.enter="handleReasonEnter"
        />
        <div class="reason-presets" aria-label="常用变更原因草稿">
          <button
            v-for="preset in reasonPresets"
            :key="preset"
            type="button"
            class="preset-chip"
            @click="applyReasonPreset(preset)"
          >{{ preset }}</button>
        </div>
      </el-form-item>

      <p v-if="validationMessage" class="validation-error" role="alert">
        {{ validationMessage }}
      </p>
    </el-form>

    <template #footer>
      <LiquidGlassButton :disabled="submitting" @click="emit('update:modelValue', false)">取消</LiquidGlassButton>
      <LiquidGlassButton
        type="primary"
        :loading="submitting"
        :disabled="!hasAnyGrantableRole"
        @click="handleSubmitAdd"
      >{{ mode === 'add' ? '确认添加' : '授予角色' }}</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  buildUnitMap,
  canGrantProjectRole,
  DIRECT_GRANT_SOURCE,
  formatDisplayDateTime,
  formatGrantSourceLabel,
  formatPersonAppointments,
  formatPersonStatusLabel,
  formatPersonTeams,
  isDateTimeExpired,
  isPersonActive,
  normalizeLocalDateTime,
  parseLocalDateTime,
  PROJECT_ADMIN_ROLE_CODE,
  protectedProjectAdmins,
  resolveRoleName,
  type ProjectMemberGrant,
  type ProjectMembersDetail,
  type ProjectMemberViewRow,
} from './projectMembers'

const props = defineProps<{
  modelValue: boolean
  mode: 'add' | 'manage'
  detail: ProjectMembersDetail | null
  targetMember: ProjectMemberViewRow | null
  submitting: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  submitAdd: [payload: {
    userId: number
    roleCode: string
    expiresAt: string | null
    reason: string
  }]
  submitRemove: [payload: {
    userId: number
    roleCode: string
    roleName: string
    reason: string
  }]
}>()

const selectedUserId = ref<number | undefined>(undefined)
const selectedRoleCode = ref('')
const expiresAt = ref<string | null>(null)
const reason = ref('')
const validationMessage = ref('')
const reasonInputRef = ref<{ focus?: () => void } | null>(null)

const reasonPresets = ['项目协作需要', '岗位职责调整', '临时跟岗授权', '权限到期回收']

const dialogTitle = computed(() => (
  props.mode === 'add'
    ? '添加项目成员'
    : `调整项目角色 · ${props.targetMember?.displayName ?? ''}`
))

const dialogDescription = computed(() => {
  if (props.mode === 'add') {
    return props.detail?.platformAdmin
      ? '从人员目录选择成员并直接授予项目角色。'
      : '可以为成员授予项目观察者或项目编辑者角色。其他角色需要平台管理员直接授权。'
  }
  return '可查看当前成员的全部权限来源、移除可编辑的直接授权，或补充新的直接角色授权。'
})

const unitMap = computed(() => buildUnitMap(props.detail?.units ?? []))

const existingMemberIdSet = computed(() => (
  new Set((props.detail?.members ?? []).map((member) => member.userId))
))

const protectedIds = computed(() => protectedProjectAdmins(props.detail))
const personOptions = computed(() => (
  (props.detail?.people ?? []).filter(person => !protectedIds.value.has(person.id)).map((person) => {
    const active = isPersonActive(person)
    const appointments = formatPersonAppointments(person, unitMap.value)
    const teams = formatPersonTeams(person, unitMap.value).map((team) => `团队:${team}`)
    const unitSummary = [...appointments, ...teams].join(' ｜ ')
    return {
      id: person.id,
      name: person.name,
      username: person.username,
      active,
      statusLabel: formatPersonStatusLabel(person.status),
      isExistingMember: existingMemberIdSet.value.has(person.id),
      unitSummary,
      optionLabel: `${person.name} (@${person.username})${unitSummary ? ` · ${unitSummary}` : ''}`,
    }
  })
))

const roleOptions = computed(() => {
  const platformAdmin = Boolean(props.detail?.platformAdmin)
  return (props.detail?.roles ?? []).map((role) => ({
    code: role.code,
    name: role.name,
    grantable: canGrantProjectRole(role.code, platformAdmin),
  }))
})

const hasAnyGrantableRole = computed(() => roleOptions.value.some((role) => role.grantable))

watch(
  () => [props.modelValue, props.mode, props.targetMember?.userId] as const,
  ([open]) => {
    if (!open) return
    validationMessage.value = ''
    reason.value = ''
    expiresAt.value = null
    selectedUserId.value = props.mode === 'manage' ? props.targetMember?.userId : undefined
    const firstGrantable = roleOptions.value.find(role => role.grantable && role.code === 'PROJECT_VIEWER')
      ?? roleOptions.value.find(role => role.grantable && role.code !== PROJECT_ADMIN_ROLE_CODE)
    selectedRoleCode.value = firstGrantable?.code ?? ''
  },
  { immediate: true },
)

function applyReasonPreset(preset: string) {
  reason.value = preset
  validationMessage.value = ''
}

function handleReasonEnter(event: KeyboardEvent) {
  if (event.isComposing) return
  event.preventDefault()
  handleSubmitAdd()
}

function handleSubmitAdd() {
  if (props.submitting) return
  validationMessage.value = ''

  const userId = props.mode === 'manage' ? props.targetMember?.userId : selectedUserId.value
  if (userId == null) {
    validationMessage.value = '请选择要授权的目录人员'
    return
  }
  if (!personOptions.value.some(person => person.id === userId && person.active)) {
    validationMessage.value = '请选择在职且可授权的目录人员'
    return
  }
  if (expiresAt.value && !parseLocalDateTime(expiresAt.value)) {
    validationMessage.value = '授权期限无效，请重新选择日期和时间'
    return
  }
  if (!selectedRoleCode.value) {
    validationMessage.value = '请选择要授予的项目角色'
    return
  }
  if (!roleOptions.value.some(role => role.code === selectedRoleCode.value && role.grantable)) {
    validationMessage.value = `当前人员无权直接授予 ${selectedRoleCode.value}`
    return
  }
  const trimmedReason = reason.value.trim()
  if (!trimmedReason) {
    validationMessage.value = '请填写变更原因'
    reasonInputRef.value?.focus?.()
    return
  }

  emit('submitAdd', {
    userId,
    roleCode: selectedRoleCode.value,
    expiresAt: normalizeLocalDateTime(expiresAt.value),
    reason: trimmedReason,
  })
}

function handleRemoveExistingGrant(grant: ProjectMemberGrant) {
  if (props.submitting || !props.targetMember || !grant.editable) return
  const trimmedReason = reason.value.trim()
  if (!trimmedReason) {
    validationMessage.value = '请先在下方填写变更原因，再点击移除角色'
    reasonInputRef.value?.focus?.()
    return
  }
  validationMessage.value = ''
  emit('submitRemove', {
    userId: props.targetMember.userId,
    roleCode: grant.roleCode,
    roleName: grant.roleName || resolveRoleName(grant.roleCode, props.detail?.roles ?? []),
    reason: trimmedReason,
  })
}
</script>

<style scoped lang="scss">
.existing-grants-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 14px;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  h4 {
    margin: 0;
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 650;
  }
}

.existing-grants-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.existing-grant-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
}

.existing-grant-row__main {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.existing-grant-row__role {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
}

.existing-grant-row__expiry,
.readonly-hint,
.empty-grants-hint {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
}

.section-divider {
  margin-bottom: 12px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 600;
}

.grant-form {
  min-width: 0;
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}

.full-width {
  width: 100%;
}

.person-option {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-block: 2px;
  line-height: 1.35;
}

.person-option__primary {
  display: flex;
  align-items: center;
  gap: 6px;

  small {
    color: var(--text-muted);
  }
}

.person-option__secondary {
  color: var(--text-muted);
  font-size: 11px;
}

.role-option {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  small {
    color: var(--text-muted);
    font-size: 11px;
  }
}

.reason-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}

.preset-chip {
  padding: 2px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12px;
  cursor: pointer;
  transition: border-color var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;

  &:hover {
    border-color: var(--border-focus);
    color: var(--text-primary);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 1px;
  }
}

.validation-error {
  margin: 4px 0 0;
  color: var(--status-danger);
  font-size: 12px;
}

@media (max-width: 680px) {
  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
