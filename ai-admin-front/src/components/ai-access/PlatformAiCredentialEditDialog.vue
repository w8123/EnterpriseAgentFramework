<template>
  <AppDialog
    :model-value="Boolean(access.editingRow.value)"
    width="480px"
    align-center
    destroy-on-close
    class="platform-ai-credential-edit-dialog"
    title="编辑访问凭据"
    description="延长有效期后将从当前时间重新计算，原 KEY 保持不变，凭据自动恢复为使用中。"
    @update:model-value="handleVisibleChange"
  >
    <div v-if="access.editingRow.value" class="credential-edit">
      <dl class="credential-edit__meta">
        <div>
          <dt>AI 工具</dt>
          <dd>{{ aiToolLabel(access.editingRow.value.toolKind) }}</dd>
        </div>
        <div>
          <dt>KEY</dt>
          <dd><code>{{ access.editingRow.value.keyHint }}</code></dd>
        </div>
        <div>
          <dt>原有效期至</dt>
          <dd>{{ formatAccessTime(access.editingRow.value.expiresAt) }}</dd>
        </div>
      </dl>

      <div class="credential-edit__form">
        <label>
          <span>凭据名称</span>
          <LiquidGlassInput
            v-model="label"
            class="credential-edit__input"
            source="backdrop"
            maxlength="128"
            placeholder="请输入凭据名称"
            aria-label="编辑凭据名称"
            :disabled="access.savingEdit.value"
          />
        </label>

        <label>
          <span>延长有效期</span>
          <LiquidGlassSelect
            v-model="ttlDays"
            aria-label="延长有效期"
            dropdown-title="延长有效期"
            :disabled="access.savingEdit.value"
          >
            <el-option label="1 天" :value="1" />
            <el-option label="7 天" :value="7" />
            <el-option label="30 天" :value="30" />
            <el-option label="180 天" :value="180" />
          </LiquidGlassSelect>
        </label>
      </div>

      <p v-if="access.editError.value" class="credential-edit__error" role="alert">
        {{ access.editError.value }}
      </p>
    </div>

    <template #footer>
      <div class="credential-edit__footer">
        <LiquidGlassButton
          source="backdrop"
          :disabled="access.savingEdit.value"
          @click="access.closeEdit()"
        >取消</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          source="backdrop"
          :loading="access.savingEdit.value"
          @click="access.saveEdit()"
        >保存并恢复使用</LiquidGlassButton>
      </div>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import { aiToolLabel, formatAccessTime } from './aiAccess'
import type { UsePlatformAiAccessReturn } from './usePlatformAiAccess'

const props = defineProps<{
  access: UsePlatformAiAccessReturn
}>()

const label = computed({
  get: () => props.access.editForm.label,
  set: (value: string) => { props.access.editForm.label = value },
})

const ttlDays = computed({
  get: () => props.access.editForm.ttlDays,
  set: (value: number) => { props.access.editForm.ttlDays = value },
})

function handleVisibleChange(open: boolean) {
  if (!open && !props.access.savingEdit.value) {
    props.access.closeEdit()
  }
}
</script>

<style scoped lang="scss">
.credential-edit {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.credential-edit__meta {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin: 0;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  font-size: 12px;

  > div {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }

  dt {
    color: var(--text-secondary);
  }

  dd {
    margin: 0;
    color: var(--text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  code {
    font-size: 12px;
  }
}

.credential-edit__form {
  display: flex;
  flex-direction: column;
  gap: 14px;

  label {
    display: flex;
    flex-direction: column;
    gap: 8px;
    min-width: 0;
  }

  span {
    color: var(--text-secondary);
    font-size: 12px;
  }
}

.credential-edit__form :deep(.credential-edit__input .liquid-glass-control__content) {
  --control-ink: var(--text-primary);
  --control-ink-muted: var(--text-muted);
  background: var(--surface-solid-opaque);
}

.credential-edit__error {
  margin: 0;
  color: var(--status-danger);
  font-size: 13px;
}

.credential-edit__footer {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
}

@media (max-width: 560px) {
  .credential-edit__meta {
    grid-template-columns: 1fr;
  }
}
</style>
