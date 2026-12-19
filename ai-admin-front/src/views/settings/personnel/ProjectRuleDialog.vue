<template>
  <AppDialog
    :model-value="modelValue"
    :title="editingRule ? '编辑自动授权规则' : '新建自动授权规则'"
    description="组织（可选含下级）、岗位、团队条件可自由组合且需同时满足；同时选择组织与岗位时按同一条任职匹配。"
    width="740px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-form label-position="top" class="rule-form" @submit.prevent>
      <div class="form-grid">
        <el-form-item label="规则名称" required>
          <el-input
            v-model="draft.name"
            maxlength="80"
            placeholder="例如：信息技术部研发授权"
            aria-label="规则名称"
          />
        </el-form-item>

        <el-form-item label="授予项目角色" required>
          <el-select
            v-model="draft.roleCode"
            placeholder="请选择授予角色"
            aria-label="规则授予角色"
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
      </div>

      <div class="condition-box">
        <div class="condition-box__header">
          <strong>匹配条件组合</strong>
          <span>至少配置一项条件；组织与岗位按同一条任职匹配</span>
        </div>

        <div class="form-grid">
          <el-form-item label="组织">
            <el-select
              v-model="draft.orgId"
              clearable
              filterable
              placeholder="不限组织"
              aria-label="匹配组织"
              class="full-width"
            >
              <el-option
                v-for="org in orgOptions"
                :key="org.id"
                :label="org.indentLabel"
                :value="org.id"
              />
            </el-select>
            <div class="org-children-toggle">
              <el-checkbox
                v-model="draft.includeChildren"
                :disabled="draft.orgId == null"
                aria-label="包含下级组织"
              >包含下级组织</el-checkbox>
            </div>
          </el-form-item>

          <el-form-item label="岗位">
            <el-select
              v-model="draft.positionId"
              clearable
              filterable
              placeholder="不限岗位"
              aria-label="匹配岗位"
              class="full-width"
            >
              <el-option
                v-for="pos in positionOptions"
                :key="pos.id"
                :label="pos.name"
                :value="pos.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="团队">
            <el-select
              v-model="draft.teamId"
              clearable
              filterable
              placeholder="不限团队"
              aria-label="匹配团队"
              class="full-width"
            >
              <el-option
                v-for="team in teamOptions"
                :key="team.id"
                :label="team.name"
                :value="team.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="过期时间（可选）">
            <el-date-picker
              v-model="draft.expiresAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ss"
              format="YYYY-MM-DD HH:mm:ss"
              placeholder="留空表示长期有效"
              clearable
              aria-label="规则过期时间"
              class="full-width"
            />
          </el-form-item>
        </div>

        <div class="rule-enabled-row">
          <span>规则启用状态</span>
          <el-switch
            v-model="draft.enabled"
            inline-prompt
            active-text="启用"
            inactive-text="停用"
            aria-label="规则启用状态"
          />
        </div>
      </div>

      <section class="match-preview" aria-label="规则匹配人员预览">
        <div class="match-preview__header">
          <div>
            <strong>匹配人员预览</strong>
            <span class="match-preview__condition">{{ conditionSummary }}</span>
          </div>
          <el-tag :type="hasCondition ? 'primary' : 'info'" size="small" effect="light">
            {{ hasCondition ? `匹配 ${matchedPeople.length} 人` : '待选择条件' }}
          </el-tag>
        </div>

        <p v-if="!hasCondition" class="match-preview__hint">
          请至少选择组织、岗位或团队中的一项以预览命中人员。
        </p>
        <p v-else-if="!matchedPeople.length" class="match-preview__hint">
          当前条件下暂无匹配的在职目录人员；保存后新入职或调岗满足条件的人员将自动获得授权。
        </p>
        <template v-else>
          <div class="matched-person-chips">
            <div
              v-for="person in visibleMatchedPeople"
              :key="person.id"
              class="matched-person-chip"
            >
              <strong>{{ person.name }}</strong>
              <small>@{{ person.username }}</small>
              <span v-if="personBrief(person)" class="matched-person-chip__unit">
                · {{ personBrief(person) }}
              </span>
            </div>
          </div>
          <el-button
            v-if="matchedPeople.length > previewLimit && !showAllMatches"
            link
            type="primary"
            @click="showAllMatches = true"
          >展开全部 {{ matchedPeople.length }} 人</el-button>
        </template>
      </section>

      <el-form-item label="变更原因" required class="reason-item">
        <el-input
          v-model="reason"
          maxlength="200"
          show-word-limit
          placeholder="请填写新增或修改自动授权规则的原因"
          aria-label="规则变更原因"
          @keydown.enter="handleReasonEnter"
        />
        <div class="reason-presets">
          <button
            v-for="preset in reasonPresets"
            :key="preset"
            type="button"
            class="preset-chip"
            @click="applyPreset(preset)"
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
        @click="handleSubmit"
      >{{ editingRule ? '保存规则' : '创建规则' }}</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  buildOrgTreeOptions,
  buildRulePayload,
  buildUnitMap,
  canGrantProjectRole,
  computeRuleMatchedPeople,
  formatPersonAppointments,
  formatPersonTeams,
  formatRuleCondition,
  hasRuleCondition,
  normalizeLocalDateTime,
  PROJECT_ADMIN_ROLE_CODE,
  type ProjectAutoGrantRule,
  type ProjectDirectoryPerson,
  type ProjectDirectoryUnit,
  type ProjectMembersDetail,
  type ProjectRuleDraft,
  type ProjectRulePayload,
} from './projectMembers'

const props = defineProps<{
  modelValue: boolean
  editingRule: ProjectAutoGrantRule | null
  detail: ProjectMembersDetail | null
  submitting: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  submit: [payload: { rule: ProjectRulePayload; reason: string }]
}>()

const previewLimit = 12
const showAllMatches = ref(false)
const reason = ref('')
const validationMessage = ref('')
const reasonPresets = ['按组织架构自动授权', '按团队协作范围授权', '岗位职责变更同步']

const draft = reactive<ProjectRuleDraft>({
  name: '',
  orgId: null,
  positionId: null,
  teamId: null,
  includeChildren: true,
  roleCode: '',
  expiresAt: null,
  enabled: true,
})

const unitMap = computed(() => buildUnitMap(props.detail?.units ?? []))
const orgOptions = computed(() => buildOrgTreeOptions(props.detail?.units ?? []))
const positionOptions = computed<ProjectDirectoryUnit[]>(() => (
  (props.detail?.units ?? []).filter((unit) => unit.kind === 'POSITION')
))
const teamOptions = computed<ProjectDirectoryUnit[]>(() => (
  (props.detail?.units ?? []).filter((unit) => unit.kind === 'TEAM')
))

const roleOptions = computed(() => {
  const platformAdmin = Boolean(props.detail?.platformAdmin)
  return (props.detail?.roles ?? []).filter(role => role.code !== PROJECT_ADMIN_ROLE_CODE).map((role) => ({
    code: role.code,
    name: role.name,
    grantable: canGrantProjectRole(role.code, platformAdmin),
  }))
})

const hasCondition = computed(() => hasRuleCondition(draft))

const conditionSummary = computed(() => formatRuleCondition(draft, unitMap.value))

const matchedPeople = computed<ProjectDirectoryPerson[]>(() => (
  computeRuleMatchedPeople(props.detail?.people ?? [], props.detail?.units ?? [], draft)
))

const visibleMatchedPeople = computed(() => (
  showAllMatches.value ? matchedPeople.value : matchedPeople.value.slice(0, previewLimit)
))

watch(
  () => [props.modelValue, props.editingRule] as const,
  ([open, rule]) => {
    if (!open) return
    showAllMatches.value = false
    validationMessage.value = ''
    reason.value = ''
    if (rule) {
      draft.name = rule.name
      draft.orgId = rule.orgId ?? null
      draft.positionId = rule.positionId ?? null
      draft.teamId = rule.teamId ?? null
      draft.includeChildren = rule.orgId != null ? Boolean(rule.includeChildren) : true
      draft.roleCode = rule.roleCode
      draft.expiresAt = normalizeLocalDateTime(rule.expiresAt)
      draft.enabled = Boolean(rule.enabled)
    } else {
      const firstGrantable = roleOptions.value.find((role) => role.grantable)
      draft.name = ''
      draft.orgId = null
      draft.positionId = null
      draft.teamId = null
      draft.includeChildren = true
      draft.roleCode = firstGrantable?.code ?? ''
      draft.expiresAt = null
      draft.enabled = true
    }
  },
  { immediate: true },
)

function personBrief(person: ProjectDirectoryPerson): string {
  const appts = formatPersonAppointments(person, unitMap.value)
  const teams = formatPersonTeams(person, unitMap.value).map((team) => `团队:${team}`)
  return [...appts, ...teams].slice(0, 2).join(' / ')
}

function applyPreset(preset: string) {
  reason.value = preset
  validationMessage.value = ''
}

function handleReasonEnter(event: KeyboardEvent) {
  if (event.isComposing) return
  event.preventDefault()
  handleSubmit()
}

function handleSubmit() {
  if (props.submitting) return
  validationMessage.value = ''

  if (!draft.name.trim()) {
    validationMessage.value = '请填写规则名称'
    return
  }
  if (!hasRuleCondition(draft)) {
    validationMessage.value = '请至少选择组织、岗位或团队中的一项匹配条件'
    return
  }
  if (!draft.roleCode) {
    validationMessage.value = '请选择授予的项目角色'
    return
  }
  if (!canGrantProjectRole(draft.roleCode, false)) {
    validationMessage.value = '项目管理员只能由平台管理员直接任命'
    return
  }
  const trimmedReason = reason.value.trim()
  if (!trimmedReason) {
    validationMessage.value = '请填写变更原因'
    return
  }

  emit('submit', {
    rule: buildRulePayload(draft, props.editingRule?.id ?? null),
    reason: trimmedReason,
  })
}
</script>

<style scoped lang="scss">
.rule-form {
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

.condition-box {
  margin-bottom: 14px;
  padding: 12px 14px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.condition-box__header {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px;
  margin-bottom: 10px;

  strong {
    color: var(--text-primary);
    font-size: 13px;
  }

  span {
    color: var(--text-muted);
    font-size: 12px;
  }
}

.org-children-toggle {
  margin-top: 4px;
}

.rule-enabled-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 8px;
  border-top: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 13px;
}

.match-preview {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 14px;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-solid-control);
}

.match-preview__header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  > div {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    gap: 8px;
  }

  strong {
    color: var(--text-primary);
    font-size: 13px;
  }
}

.match-preview__condition {
  color: var(--text-muted);
  font-size: 12px;
}

.match-preview__hint {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.matched-person-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 168px;
  overflow-y: auto;
}

.matched-person-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 8px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
  font-size: 12px;

  strong {
    color: var(--text-primary);
  }

  small,
  .matched-person-chip__unit {
    color: var(--text-muted);
  }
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

.reason-item {
  margin-bottom: 4px;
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
