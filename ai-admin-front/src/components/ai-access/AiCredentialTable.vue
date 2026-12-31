<template>
  <div class="ai-credentials">
    <p v-if="error" class="ai-credentials__error" role="alert">{{ error }}</p>
    <p v-if="loading && !rows.length" class="ai-credentials__muted" role="status">正在加载凭据…</p>
    <LiquidGlassEmptyState
      v-else-if="!loading && !error && !rows.length"
      title="还没有访问凭据"
      description="在「接入与体验」里选好 AI 工具，获取安装提示词后，这里会多出一条凭据。"
    />
    <div v-else-if="rows.length" class="ai-credentials__scroll">
      <table class="ai-credentials__table">
        <thead>
          <tr>
            <th>凭据名称</th>
            <th>AI 工具</th>
            <th>KEY</th>
            <th>能操作</th>
            <th>有效期至</th>
            <th>最近使用</th>
            <th>状态</th>
            <th class="ai-credentials__ops">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id" data-testid="credential-row">
            <td class="ai-credentials__name" :title="row.name">
              <span v-if="$slots.activeAction" class="ai-credentials__muted">#{{ row.id }} · </span>
              <strong>{{ row.name }}</strong>
            </td>
            <td>{{ aiToolLabel(row.toolKind) }}</td>
            <td><code>{{ row.keyHint }}</code></td>
            <td class="ai-credentials__scope" :title="row.scope">{{ row.scope }}</td>
            <td>{{ formatAccessTime(row.expiresAt) }}</td>
            <td>{{ row.lastUsedAt ? formatAccessTime(row.lastUsedAt) : '还未使用' }}</td>
            <td>
              <div class="ai-credentials__status-group">
                <span class="ai-credentials__status" :class="row.status === 'ACTIVE' ? 'is-active' : 'is-off'">
                  {{ credentialStatusLabel(row.status) }}
                </span>
                <span
                  v-if="allowSyncPermissions && row.status === 'ACTIVE' && row.permissionsOutdated"
                  class="ai-credentials__outdated"
                  data-testid="credential-permissions-outdated"
                  title="你的账号有新增平台权限尚未同步到此凭据快照"
                >有新权限可同步</span>
              </div>
            </td>
            <td class="ai-credentials__ops">
              <div class="ai-credentials__ops-actions">
                <template v-if="row.status === 'ACTIVE'">
                  <LiquidGlassButton
                    v-if="allowSyncPermissions && row.permissionsOutdated"
                    link
                    type="primary"
                    :loading="busyId === row.id && busyAction === 'sync'"
                    :disabled="busyId !== null && (busyId !== row.id || busyAction !== 'sync')"
                    @click="emit('syncPermissions', row)"
                  >同步最新权限</LiquidGlassButton>
                  <slot name="activeAction" :row="row" />
                  <LiquidGlassButton
                    link
                    type="danger"
                    :loading="busyId === row.id && (!busyAction || busyAction === 'revoke')"
                    :disabled="busyId !== null && (busyId !== row.id || (!!busyAction && busyAction !== 'revoke'))"
                    @click="emit('revoke', row)"
                  >停用</LiquidGlassButton>
                </template>
                <template v-else-if="row.status === 'REVOKED' && (allowEnable || allowDelete)">
                  <LiquidGlassButton
                    v-if="allowEnable"
                    link
                    type="primary"
                    :loading="busyId === row.id && busyAction === 'enable'"
                    :disabled="busyId !== null && (busyId !== row.id || busyAction !== 'enable')"
                    @click="emit('enable', row)"
                  >启用</LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="allowDelete"
                    link
                    type="danger"
                    :loading="busyId === row.id && busyAction === 'delete'"
                    :disabled="busyId !== null && (busyId !== row.id || busyAction !== 'delete')"
                    @click="emit('delete', row)"
                  >删除</LiquidGlassButton>
                </template>
                <template v-else-if="row.status === 'EXPIRED' && (allowEdit || allowDelete)">
                  <LiquidGlassButton
                    v-if="allowEdit"
                    link
                    type="primary"
                    :disabled="busyId !== null"
                    @click="emit('edit', row)"
                  >编辑</LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="allowDelete"
                    link
                    type="danger"
                    :loading="busyId === row.id && busyAction === 'delete'"
                    :disabled="busyId !== null && (busyId !== row.id || busyAction !== 'delete')"
                    @click="emit('delete', row)"
                  >删除</LiquidGlassButton>
                </template>
                <span v-else class="ai-credentials__muted">-</span>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { LiquidGlassButton, LiquidGlassEmptyState } from '@/components/common/liquid-glass'
import { aiToolLabel, credentialStatusLabel, formatAccessTime, type AiCredentialRow } from './aiAccess'

withDefaults(defineProps<{
  rows: AiCredentialRow[]
  loading?: boolean
  error?: string
  busyId?: number | null
  busyAction?: 'revoke' | 'enable' | 'delete' | 'sync' | null
  allowEnable?: boolean
  allowEdit?: boolean
  allowDelete?: boolean
  allowSyncPermissions?: boolean
}>(), {
  loading: false,
  error: '',
  busyId: null,
  busyAction: null,
  allowEnable: false,
  allowEdit: false,
  allowDelete: false,
  allowSyncPermissions: false,
})

const emit = defineEmits<{
  (event: 'revoke', row: AiCredentialRow): void
  (event: 'enable', row: AiCredentialRow): void
  (event: 'edit', row: AiCredentialRow): void
  (event: 'delete', row: AiCredentialRow): void
  (event: 'syncPermissions', row: AiCredentialRow): void
}>()
</script>

<style scoped lang="scss">
.ai-credentials__muted { margin: 0; color: var(--text-secondary); font-size: 13px; }
.ai-credentials__error { margin: 0 0 8px; color: var(--status-danger); font-size: 13px; }
.ai-credentials__scroll { overflow-x: auto; }

.ai-credentials__table {
  width: 100%;
  min-width: 640px;
  border-collapse: collapse;
  font-size: 13px;

  th, td { padding: 8px 10px; border-bottom: 1px solid var(--border-divider); text-align: left; white-space: nowrap; }
  th { color: var(--text-secondary); font-weight: 500; background: var(--surface-glass-inset); }
  td { color: var(--text-primary); }
  code { font-size: 12px; }
}

.ai-credentials__name { max-width: 170px; overflow: hidden; text-overflow: ellipsis; }
.ai-credentials__scope { max-width: 170px; overflow: hidden; text-overflow: ellipsis; }
.ai-credentials__ops { text-align: right !important; }
.ai-credentials__ops-actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}

.ai-credentials__status-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.ai-credentials__status {
  padding: 1px 8px;
  border: 1px solid currentColor;
  border-radius: var(--radius-sm);
  font-size: 12px;

  &.is-active { color: var(--status-success); }
  &.is-off { color: var(--text-secondary); }
}

.ai-credentials__outdated {
  padding: 1px 8px;
  border: 1px solid currentColor;
  border-radius: var(--radius-sm);
  color: var(--status-warning);
  font-size: 12px;
}
</style>
