<template>
  <AppDialog
    :model-value="modelValue"
    :title="dialogTitle"
    :description="dialogDescription"
    width="520px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="intent" class="confirm-body">
      <div class="target-summary">
        <div class="target-summary__row">
          <span class="target-summary__label">目标项目</span>
          <strong>{{ projectLabel }}</strong>
        </div>
        <div class="target-summary__row">
          <span class="target-summary__label">操作对象</span>
          <strong>{{ targetObjectText }}</strong>
        </div>
        <div class="target-summary__row">
          <span class="target-summary__label">执行效果</span>
          <span class="target-summary__value">{{ effectText }}</span>
        </div>
      </div>

      <el-form label-position="top" @submit.prevent>
        <el-form-item label="变更原因" required>
          <el-input
            v-model="reason"
            maxlength="200"
            show-word-limit
            placeholder="请填写本次变更原因，用于审计留痕"
            aria-label="确认变更原因"
            @keydown.enter="handleEnter"
          />
          <div class="reason-presets">
            <button
              v-for="preset in presets"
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
    </div>

    <template #footer>
      <LiquidGlassButton :disabled="submitting" @click="emit('update:modelValue', false)">取消</LiquidGlassButton>
      <LiquidGlassButton
        :type="confirmButtonType"
        :loading="submitting"
        @click="handleConfirm"
      >{{ confirmButtonLabel }}</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { ProjectAutoGrantRule } from './projectMembers'

export type ProjectConfirmIntent =
  | {
      kind: 'REMOVE'
      userId: number
      memberName: string
      roleCode: string
      roleName: string
    }
  | {
      kind: 'SUSPEND'
      userId: number
      memberName: string
    }
  | {
      kind: 'RESUME'
      userId: number
      memberName: string
    }
  | {
      kind: 'TOGGLE_RULE'
      rule: ProjectAutoGrantRule
      nextEnabled: boolean
    }

const props = defineProps<{
  modelValue: boolean
  intent: ProjectConfirmIntent | null
  projectLabel: string
  submitting: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  confirm: [reason: string]
}>()

const reason = ref('')
const validationMessage = ref('')

const dialogTitle = computed(() => {
  if (!props.intent) return '确认变更'
  switch (props.intent.kind) {
    case 'REMOVE':
      return '移除项目角色'
    case 'SUSPEND':
      return '暂停项目访问'
    case 'RESUME':
      return '恢复项目访问'
    case 'TOGGLE_RULE':
      return props.intent.nextEnabled ? '启用自动授权规则' : '停用自动授权规则'
  }
})

const dialogDescription = computed(() => {
  if (!props.intent) return ''
  switch (props.intent.kind) {
    case 'REMOVE':
      return '仅移除该成员的此项直接角色授权；若该成员同时命中自动授权规则，规则来源角色仍按规则生效。'
    case 'SUSPEND':
      return '暂停该成员在本项目的直接与自动授权。全局授权仍然有效，业务系统的权限不变。'
    case 'RESUME':
      return '恢复后该成员在本项目下未过期的角色授权将重新生效。'
    case 'TOGGLE_RULE':
      return props.intent.nextEnabled
        ? '启用后符合条件的人员将自动获得规则授予的项目角色。'
        : '停用后由该规则产生的自动角色授权将立即停止生效。'
  }
})

const targetObjectText = computed(() => {
  if (!props.intent) return ''
  switch (props.intent.kind) {
    case 'REMOVE':
      return `${props.intent.memberName} · ${props.intent.roleName}`
    case 'SUSPEND':
    case 'RESUME':
      return props.intent.memberName
    case 'TOGGLE_RULE':
      return `规则「${props.intent.rule.name}」`
  }
})

const effectText = computed(() => {
  if (!props.intent) return ''
  switch (props.intent.kind) {
    case 'REMOVE':
      return `撤销直接授予的角色「${props.intent.roleName}」`
    case 'SUSPEND':
      return '冻结该成员在当前项目内的访问权限'
    case 'RESUME':
      return '解除暂停状态，恢复有效授权'
    case 'TOGGLE_RULE':
      return props.intent.nextEnabled ? '规则切换为启用状态' : '规则切换为停用状态'
  }
})

const confirmButtonLabel = computed(() => {
  if (!props.intent) return '确认'
  switch (props.intent.kind) {
    case 'REMOVE':
      return '确认移除'
    case 'SUSPEND':
      return '确认暂停'
    case 'RESUME':
      return '确认恢复'
    case 'TOGGLE_RULE':
      return props.intent.nextEnabled ? '确认启用' : '确认停用'
  }
})

const confirmButtonType = computed(() => {
  if (!props.intent) return 'primary'
  if (props.intent.kind === 'REMOVE') return 'danger'
  if (props.intent.kind === 'SUSPEND') return 'warning'
  if (props.intent.kind === 'TOGGLE_RULE' && !props.intent.nextEnabled) return 'warning'
  return 'primary'
})

const presets = computed(() => {
  if (!props.intent) return []
  switch (props.intent.kind) {
    case 'REMOVE':
      return ['岗位职责调整', '临时授权到期回收', '项目分工变更']
    case 'SUSPEND':
      return ['临时交接暂停访问', '风险排查期间冻结', '休假/外派期间暂停']
    case 'RESUME':
      return ['交接完成恢复访问', '核验通过恢复权限']
    case 'TOGGLE_RULE':
      return props.intent.nextEnabled
        ? ['启用自动授权规则', '恢复团队自动授权']
        : ['停用自动授权规则', '组织架构调整暂停规则']
  }
})

watch(
  () => [props.modelValue, props.intent] as const,
  ([open]) => {
    if (!open) return
    reason.value = ''
    validationMessage.value = ''
  },
  { immediate: true },
)

function applyPreset(value: string) {
  reason.value = value
  validationMessage.value = ''
}

function handleEnter(event: KeyboardEvent) {
  if (event.isComposing) return
  event.preventDefault()
  handleConfirm()
}

function handleConfirm() {
  if (props.submitting || !props.intent) return
  const trimmed = reason.value.trim()
  if (!trimmed) {
    validationMessage.value = '请填写变更原因'
    return
  }
  validationMessage.value = ''
  emit('confirm', trimmed)
}
</script>

<style scoped lang="scss">
.confirm-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.target-summary {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  font-size: 13px;
}

.target-summary__row {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;

  strong {
    color: var(--text-primary);
  }
}

.target-summary__value {
  color: var(--text-secondary);
}

.target-summary__label {
  min-width: 64px;
  color: var(--text-muted);
  font-size: 12px;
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
</style>
