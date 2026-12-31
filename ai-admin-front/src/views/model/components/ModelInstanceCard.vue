<script setup lang="ts">
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import { computed } from 'vue'
import { CircleCheck, CircleClose, Clock, MoreFilled, VideoPlay } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassDropdown } from '@/components/common/liquid-glass'
import type { ModelInstance } from '@/types/model'
import {
  formatDateTime, formatLatency, modelTestFailureHint,
  modelTypeLabel, providerDisplayName, testStatusLabel,
} from '../modelCenterUi'
import { modelReferenceLabel, modelReferenceNotice, referenceScope } from '../modelReferences'
import { capabilityTags } from '@/utils/modelCapabilities'
import ModelProviderIcon from './ModelProviderIcon.vue'

const props = defineProps<{
  instance: ModelInstance
  compact?: boolean
  canRegister?: boolean
  editable?: boolean
  testing?: boolean
  toggling?: boolean
}>()

const emit = defineEmits<{
  register: [instance: ModelInstance]
  manage: [instance: ModelInstance]
  debug: [instance: ModelInstance]
  test: [instance: ModelInstance]
  toggle: [instance: ModelInstance]
  inspect: [instance: ModelInstance]
}>()

const active = computed(() => props.instance.status === 'ACTIVE')
const archived = computed(() => props.instance.status === 'ARCHIVED')
const tested = computed(() => ['SUCCESS', 'FAILED'].includes(props.instance.lastTestStatus))
const failed = computed(() => props.instance.lastTestStatus === 'FAILED')
const needsRecording = computed(() => props.instance.modelType === 'ASR')
const dedicated = computed(() => props.instance.capabilityMode === 'DECISION')
const canDebug = computed(() => active.value && !dedicated.value)
const canTest = computed(() => !dedicated.value && (!needsRecording.value || active.value))
const account = computed(() => props.instance.providerAccountName || providerDisplayName(props.instance.provider))
const additionalId = computed(() => {
  const { name, modelName } = props.instance
  return modelName && !name.includes(modelName) ? modelName : ''
})
const features = computed(() => capabilityTags(props.instance))
const extraDetails = computed(() => features.value.slice(3).map(tag => tag.label + ' · ' + tag.detail).join('，'))
const lastTest = computed(() => formatDateTime(props.instance.lastTestAt))
const shortTest = computed(() => lastTest.value.slice(5, 16).replace('-', '/'))
const referenceLabel = computed(() => modelReferenceLabel(props.instance.references))
const notice = computed(() => modelReferenceNotice(props.instance.references))
const groups = computed(() => [
  { name: 'Agent', entries: props.instance.references?.agents },
  { name: '工作流', entries: props.instance.references?.workflows },
])
const hasReferences = computed(() => groups.value.some(group => group.entries?.length))
</script>

<template>
  <article class="model-instance-card" :aria-label="instance.name" :class="{ compact, 'is-archived': archived }">
    <header class="model-identity">
      <ModelProviderIcon :provider="instance.provider" :size="40" />
      <div class="model-titles">
        <h3>
          <button type="button" class="model-name" :title="instance.name" @click="emit('manage', instance)">
            {{ instance.name }}
          </button>
        </h3>
        <p class="source-line">
          <span :title="account">{{ account }}</span>
        <span class="scope">{{ instance.projectCode || (instance.resourceRegistered === true ? '独立授权'
          : instance.resourceRegistered === false ? '全局' : '归属未确认') }}</span>
        </p>
        <p v-if="additionalId" class="model-id" :title="additionalId">{{ additionalId }}</p>
      </div>
      <span class="model-status" :class="{ enabled: active }">{{ archived ? '已归档' : active ? '已启用' : '已停用' }}</span>
    </header>
    <div class="model-features">
      <span class="kind">{{ modelTypeLabel(instance.modelType) }}</span>
      <el-tooltip v-for="tag in features.slice(0, 3)" :key="tag.label" placement="top" :content="tag.detail">
        <span class="feature" tabindex="0" :aria-label="tag.label + '，' + tag.detail"
          :class="{ verified: tag.state === 'OK', warning: tag.state === 'FAILED' }">
          {{ tag.state === 'OK' ? '✓ ' : tag.state === 'FAILED' ? '! ' : '' }}{{ tag.label }}
        </span>
      </el-tooltip>
      <el-tooltip v-if="features.length > 3" :content="extraDetails" placement="top">
        <span class="feature extra" tabindex="0" :aria-label="extraDetails">+{{ features.length - 3 }}</span>
      </el-tooltip>
    </div>

    <div class="model-test" :class="{ failed, passed: tested && !failed }">
      <div class="test-line">
        <span class="test-state">
          <el-icon><CircleClose v-if="failed" /><CircleCheck v-else-if="tested" /><Clock v-else /></el-icon>
          {{ tested ? testStatusLabel(instance.lastTestStatus) : '尚未测试' }}
        </span>
        <span v-if="tested && instance.lastTestLatencyMs != null" class="latency">{{ formatLatency(instance.lastTestLatencyMs) }}</span>
        <time v-if="tested && instance.lastTestAt" :title="lastTest" :datetime="instance.lastTestAt">{{ shortTest }}</time>
        <span v-if="testing" role="status">测试中…</span>
      </div>
      <p v-if="failed" class="test-error" role="status" :title="modelTestFailureHint(instance.lastTestError)">
        {{ modelTestFailureHint(instance.lastTestError) }}
      </p>
    </div>

    <footer class="model-actions">
      <el-popover trigger="click" placement="bottom-start" :width="292" :show-arrow="false">
        <template #reference>
          <button
            class="reference-button" :class="{ used: hasReferences }" type="button"
            :aria-label="instance.name + ' 的使用位置，' + referenceLabel"
          >{{ referenceLabel }}</button>
        </template>
        <section class="reference-panel" aria-label="使用位置">
          <strong>使用位置</strong>
          <p>{{ referenceScope }}</p>
          <p v-if="notice">{{ notice }}</p>
          <div class="reference-entries">
            <template v-for="group in groups" :key="group.name">
              <div v-if="group.entries">
                <b>{{ group.name }} · {{ group.entries.length }}</b>
                <ul v-if="group.entries.length">
                  <li v-for="entry in group.entries" :key="entry.id" :title="entry.id">{{ entry.name }}</li>
                </ul>
              </div>
            </template>
          </div>
        </section>
      </el-popover>

      <div class="action-buttons">
        <ResourceAccessButton v-if="!instance.projectCode && instance.resourceActions?.includes('MANAGE')" resource-type="MODEL" :id="instance.id" :name="instance.name" />
        <LiquidGlassButton v-if="canDebug" link class="debug-btn" :icon="VideoPlay" @click="emit('debug', instance)">调试</LiquidGlassButton>
        <LiquidGlassButton v-else link @click="emit('manage', instance)">{{ archived || !editable ? '查看详情' : '管理' }}</LiquidGlassButton>
        <LiquidGlassDropdown v-if="editable && !archived" trigger="click" placement="bottom-end">
          <LiquidGlassButton link :icon="MoreFilled" :aria-label="instance.name + ' 的更多操作'" :loading="toggling || testing" />
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-if="canRegister && !instance.projectCode && instance.resourceRegistered === false" @click="emit('register', instance)">登记独立授权</el-dropdown-item>
              <el-dropdown-item v-if="canDebug" @click="emit('manage', instance)">管理</el-dropdown-item>
              <el-dropdown-item
                v-if="canTest" class="test-action" :disabled="testing"
                @click="needsRecording ? emit('debug', instance) : emit('test', instance)"
              >{{ needsRecording ? '上传录音测试' : tested ? '重新测试' : '立即测试' }}</el-dropdown-item>
              <el-dropdown-item v-if="instance.modelType === 'LLM' && !dedicated" @click="emit('inspect', instance)">能力检测</el-dropdown-item>
              <el-dropdown-item :divided="canTest" :disabled="toggling" @click="emit('toggle', instance)">
                {{ active ? '停用' : '启用' }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </LiquidGlassDropdown>
      </div>
    </footer>
  </article>
</template>

<style scoped lang="scss">
.model-instance-card {
  container-type: inline-size;
  display: flex;
  min-width: 0;
  flex-direction: column;
  padding: 18px 18px 12px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-frost);
  box-shadow: var(--shadow-glass-frost);
  -webkit-backdrop-filter: blur(var(--glass-blur-frost));
  backdrop-filter: blur(var(--glass-blur-frost));
  color: var(--text-primary);
  font-size: 13px;
  transition: border-color .18s ease;

  &:hover, &:focus-within {
    border-color: color-mix(in srgb, var(--brand-on-surface) 32%, var(--border-glass));
  }

  &.is-archived { opacity: .86; }
  :deep(button:focus-visible), .feature:focus-visible {
    outline: 2px solid var(--brand-on-surface);
    outline-offset: 2px;
  }
}

.model-identity, .source-line, .model-features, .model-status, .test-line,
.test-state, .action-buttons, .model-actions {
  display: flex;
  align-items: center;
  min-width: 0;
}

.model-identity { gap: 11px; }
.model-titles {
  min-width: 0;
  h3 {
    margin: 0;
    font-size: 16px;
    line-height: 22px;
  }
  .model-name {
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    max-width: 100%;
    padding: 0;
    border: 0;
    background: transparent;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
    word-break: break-word;
    &:hover, &:focus-visible { color: var(--brand-on-surface); text-decoration: underline; text-underline-offset: 3px; }
  }
  p {
    margin: 3px 0 0;
    font-size: 12px;
    line-height: 17px;
    color: var(--text-secondary);
  }
}

.model-id, .source-line span {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.source-line .scope {
  flex: none;
  max-width: 52%;
  color: var(--text-muted);
  &::before { content: '·'; margin: 0 6px; }
}

.model-features {
  flex-wrap: wrap;
  gap: 5px 7px;
  padding-top: 15px;
  margin-top: auto;
  font-size: 12px;
  line-height: 22px;
}
.kind, .feature {
  padding: 0 7px;
  border-radius: 6px;
  color: var(--text-secondary);
  background: color-mix(in srgb, var(--text-secondary) 7%, transparent);
}
.kind {
  font-weight: 600;
  color: var(--brand-on-surface);
  background: color-mix(in srgb, var(--brand-on-surface) 9%, transparent);
}
.feature { cursor: help; white-space: nowrap; }
.feature.verified { background: var(--status-success-soft); }
.feature.warning { background: var(--status-warning-soft); }
.verified, .passed .test-state, .model-status.enabled { color: var(--status-success); }
.feature.warning { color: var(--status-warning); }
.failed .test-state, .test-error { color: var(--status-danger, var(--el-color-danger)); }
.model-status {
  margin-left: auto;
  align-self: flex-start;
  flex: none;
  font-size: 12px;
  line-height: 22px;
  gap: 5px;
  white-space: nowrap;
  color: var(--text-muted);
  &::before {
    content: '';
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: currentColor;
  }
}

.model-test {
  min-width: 0;
  margin: 10px 0;
  font-size: 12px;
  color: var(--text-secondary);
}
.test-line {
  min-height: 25px;
  flex-wrap: wrap;
  gap: 2px 6px;
  font-variant-numeric: tabular-nums;
  line-height: 20px;
  white-space: nowrap;
}
.test-state {
  gap: 5px;
  .el-icon { font-size: 15px; }
}
.latency, time {
  &::before { content: '·'; margin-right: 6px; color: var(--text-muted); }
}
time { color: var(--text-muted); }
.test-error {
  margin: 4px 0 0;
  line-height: 1.5;
  overflow-wrap: anywhere;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
}

.model-actions {
  gap: 4px 8px;
  flex-wrap: wrap;
  justify-content: space-between;
  border-top: 1px solid color-mix(in srgb, var(--text-secondary) 14%, transparent);
  padding-top: 11px;
}
.action-buttons {
  gap: 9px;
  margin-left: auto;
  --control-height: 32px;
  :deep(.el-button) { margin-left: 0; min-height: 30px; font-size: 13px; font-weight: 550; }
  :deep(.el-dropdown .el-button) { width: 30px; font-size: 18px; padding: 3px; }
}
.reference-button {
  min-height: 28px;
  margin: 0;
  padding: 0;
  background: transparent;
  border: 0;
  color: var(--text-muted);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  &.used { color: var(--brand-on-surface); font-weight: 550; }
  &:hover, &:focus-visible { text-decoration: underline; text-underline-offset: 3px; }
}
.reference-panel {
  font-size: 13px;
  line-height: 1.6;
  p { margin: 6px 0; font-size: 12px; }
}
.reference-entries {
  max-height: min(260px, 45vh);
  overflow: auto;
  overflow-wrap: anywhere;
  ul { padding-left: 18px; margin: 2px 0 8px; }
}

/* The list uses the same information in one row. Cards keep their footer aligned. */
@media (min-width: 1100px) {
  .model-instance-card.compact {
    display: grid;
    grid-template-columns: minmax(165px, 1.45fr) 1fr 1.15fr minmax(240px, 1.3fr);
    align-items: center;
    gap: 14px;
    padding: 12px 16px;
  }
  .compact {
    .model-features, .model-test, .model-actions { margin: 0; padding: 0; border: none; }
    .model-features { justify-content: flex-start; }
    .model-status { align-self: center; }
  }
}
@container (max-width: 290px) {
  .action-buttons { gap: 5px; }
}
@media (prefers-reduced-motion: reduce) {
  .model-instance-card { transition: none; }
}
</style>
