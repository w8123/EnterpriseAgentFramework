<script setup lang="ts">
import { computed } from 'vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { ModelInstance } from '@/types/model'
import {
  featureLabels, instanceFeatures,
  formatDateTime,
  formatLatency,
  modelTestFailureHint,
  modelTypeLabel,
  providerDisplayName,
  runtimeStatusLabel,
  runtimeStatusTone,
  testStatusLabel,
  testStatusTone,
} from '../modelCenterUi'
import ModelProviderIcon from './ModelProviderIcon.vue'

const props = defineProps<{
  instance: ModelInstance
  compact?: boolean
  editable?: boolean
  testing?: boolean
  toggling?: boolean
}>()

const emit = defineEmits<{
  manage: [instance: ModelInstance]
  debug: [instance: ModelInstance]
  test: [instance: ModelInstance]
  toggle: [instance: ModelInstance]
}>()

const archived = computed(() => props.instance.status === 'ARCHIVED')
const features = computed(() => instanceFeatures(props.instance).filter(key =>
  key !== 'vision' || props.instance.capabilityTests?.['vision-check'] !== 'OK'))
const io = computed(() => ({
  OCR: props.instance.protocol === 'MEDIA_JSON' ? '图片、PDF → 文字' : '图片 → 文字',
  TTS: '文字 → MP3、WAV',
  ASR: '录音 → 文字',
  EMBEDDING: '文本 → 向量',
  RERANKER: '查询 + 文档 → 相关性排序',
  LLM: '',
})[props.instance.modelType])
</script>

<template>
  <article class="model-instance-card" :class="{ 'is-archived': archived, compact }">
    <header class="model-instance-card__header">
      <ModelProviderIcon :provider="instance.provider" :size="40" />
      <div class="model-instance-card__titles">
        <h3>{{ instance.name }}</h3>
        <p>{{ instance.providerAccountName || providerDisplayName(instance.provider) }} · {{ instance.modelName }}</p>
      </div>
    </header>

    <div class="model-instance-card__tags">
      <StatusTag :label="modelTypeLabel(instance.modelType)" tone="info" />
      <StatusTag
        :label="runtimeStatusLabel(instance.status)"
        :tone="runtimeStatusTone(instance.status)"
      />
      <StatusTag
        :label="testStatusLabel(instance.lastTestStatus)"
        :tone="testStatusTone(instance.lastTestStatus)"
      />
    </div>

    <div class="model-features">
      <span v-if="io">{{ io }}</span>
      <template v-else>
        <span v-for="key in features" :key="key">{{ featureLabels[key] }}</span>
      </template>
      <strong v-if="instance.capabilityTests?.['vision-check'] === 'OK'">✓ 视觉已验证</strong>
      <strong v-else-if="instance.capabilityTests?.['vision-check'] === 'FAILED'" class="warning">视觉验证失败</strong>
      <span v-if="!io && !features.length">待确认能力</span>
    </div>
    <dl class="model-instance-card__meta">
      <div>
        <dt>使用范围</dt>
        <dd>{{ instance.projectCode || '全局' }}</dd>
      </div>
      <div>
        <dt>最近测试</dt>
        <dd>{{ formatDateTime(instance.lastTestAt) }}</dd>
      </div>
      <div>
        <dt>测试耗时</dt>
        <dd>{{ formatLatency(instance.lastTestLatencyMs) }}</dd>
      </div>
      <div>
        <dt>更新时间</dt>
        <dd>{{ formatDateTime(instance.updatedAt) }}</dd>
      </div>
    </dl>

    <div
      v-if="instance.lastTestStatus === 'FAILED'"
      class="model-instance-card__test-failure"
      role="status"
      aria-live="polite"
    >
      <strong>最近失败原因</strong>
      <span>{{ modelTestFailureHint(instance.lastTestError) }}</span>
    </div>

    <p v-if="instance.remark" class="model-instance-card__remark">{{ instance.remark }}</p>

    <footer class="model-instance-card__actions">
      <template v-if="archived">
        <LiquidGlassButton type="primary" @click="emit('manage', instance)">查看详情</LiquidGlassButton>
      </template>
      <template v-else>
        <LiquidGlassButton v-if="instance.status === 'ACTIVE'" @click="emit('debug',instance)">调试</LiquidGlassButton>
        <LiquidGlassButton v-if="editable && instance.modelType !== 'ASR'" :loading="testing" @click="emit('test', instance)">测试</LiquidGlassButton>
        <LiquidGlassButton type="primary" @click="emit('manage', instance)">管理</LiquidGlassButton>
        <LiquidGlassButton v-if="editable" :loading="toggling" @click="emit('toggle', instance)">
          {{ instance.status === 'ACTIVE' ? '停用' : '启用' }}
        </LiquidGlassButton>
      </template>
    </footer>
  </article>
</template>

<style scoped lang="scss">
.model-instance-card {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 14px;
  padding: 18px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-frost);
  box-shadow: var(--shadow-glass-frost);
  -webkit-backdrop-filter: blur(var(--glass-blur-frost));
  backdrop-filter: blur(var(--glass-blur-frost));
  transition: border-color 0.18s ease, transform 0.18s ease;
}

.model-instance-card:hover {
  border-color: color-mix(in srgb, var(--el-color-primary) 35%, var(--border-glass));
  transform: translateY(-1px);
}

.model-instance-card.is-archived {
  opacity: 0.88;
}

.model-instance-card__header {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}

.model-instance-card__titles {
  min-width: 0;
}

.model-instance-card__titles h3,
.model-instance-card__titles p,
.model-instance-card__remark {
  margin: 0;
}

.model-instance-card__titles h3 {
  color: var(--text-primary);
  font-size: 16px;
  line-height: 1.35;
  word-break: break-word;
}

.model-instance-card__titles p {
  margin-top: 4px;
  color: var(--text-secondary);
  font-size: 13px;
  word-break: break-word;
}

.model-instance-card__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.model-instance-card__meta {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
  margin: 0;
}

.model-instance-card__meta dt {
  margin: 0 0 2px;
  color: var(--text-muted);
  font-size: 12px;
}

.model-instance-card__meta dd {
  margin: 0;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  word-break: break-word;
}

.model-instance-card__remark {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.45;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.model-instance-card__test-failure {
  display: grid;
  gap: 3px;
  padding: 10px 12px;
  border: 1px solid color-mix(in srgb, var(--el-color-danger) 28%, var(--border-glass));
  border-radius: var(--radius-sm, 10px);
  background: color-mix(in srgb, var(--status-danger) 10%, transparent);
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.model-instance-card__test-failure strong {
  color: var(--el-color-danger);
  font-size: 12px;
}

.model-instance-card__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: auto;
}

@media (prefers-reduced-motion: reduce) {
  .model-instance-card {
    transition: none;
  }

  .model-instance-card:hover {
    transform: none;
  }
}
 .model-features { display:flex; flex-wrap:wrap; gap:6px; align-items:center; font-size:12px; color:var(--text-secondary) }
.model-features span { padding:3px 8px; background:color-mix(in srgb, var(--el-color-primary) 8%, transparent); border-radius:6px }
.model-features strong {color:var(--el-color-success)}
.model-features .warning {color:var(--el-color-warning)}
.model-instance-card__actions { flex-wrap:wrap; margin-top:auto; gap:6px }
.model-instance-card__actions :deep(button) { margin-left:0; padding-inline:12px }
@media (min-width:1100px) {
  .model-instance-card.compact { display:grid; align-items:center; grid-template-columns:minmax(180px,1.4fr) 1fr 1.25fr 280px; gap:12px; padding:12px 16px }
  .compact .model-instance-card__meta,.compact .model-instance-card__remark { display:none }
  .compact .model-instance-card__actions { justify-content:flex-end; margin:0; grid-column:4; grid-row:1 }
  .compact .model-instance-card__test-failure {grid-column:1/-1}
}
</style>
