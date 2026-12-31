<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { LiquidGlassButton, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { ApiMarketEntryDetail, ApiMarketOperation } from '@/types/httpApiMarket'
import { formatApiMarketAuth, formatApiMarketPricing, formatApiMarketSideEffect, formatApiMarketVerification } from './marketLabels'
const props = defineProps<{ detail: ApiMarketEntryDetail; writable: boolean }>()
const emit = defineEmits<{ back: []; select: [operation: ApiMarketOperation & { baseUrl: string; versionKey: string }] }>()
const versionId = ref(props.detail.versions[0]?.id)
const baseId = ref<number>()
const version = computed(() => props.detail.versions.find(item => item.id === versionId.value))
const base = computed(() => props.detail.versions.find(item => item.id === baseId.value))
watch(version, () => { baseId.value = undefined })
const changes = computed(() => {
  if (!version.value || !base.value) return []
  const before = new Map(base.value.operations.map(op => [op.operationKey, op]))
  const after = new Map(version.value.operations.map(op => [op.operationKey, op]))
  const rows: Array<{ key: string; action: string; previous?: ApiMarketOperation; current?: ApiMarketOperation }> = []
  const structure = (op: ApiMarketOperation) => JSON.stringify([op.httpMethod, op.path, op.authRequired, op.status, op.sideEffect,
    op.requestSchema, op.responseSchema, op.responseStatus, op.responseContentType])
  for (const key of new Set([...before.keys(), ...after.keys()])) {
    const previous = before.get(key)
    const current = after.get(key)
    if (previous && current && structure(previous) === structure(current)) continue
    rows.push({ key, action: !current ? '移除' : !previous ? '新增' : '契约变更', previous, current })
  }
  return rows
})
const proof = computed(() => props.detail.verifications.find(item =>
  item.versionId === version.value?.id && item.verificationType === 'CONNECTIVITY'))
const verificationProblem = computed(() => {
  const entry = props.detail.entry
  if (entry.source?.status !== 'ACTIVE' || entry.provider?.status !== 'ACTIVE') return '来源或提供方尚未启用'
  if (!entry.httpsSupported || entry.verificationStatus !== 'VERIFIED' || version.value?.deprecatedAt) return '目录未通过验证、缺少 HTTPS 支持或已弃用'
  const record = proof.value
  // The catalog detail only carries the 20 most recent records across all versions.
  if (!record && props.detail.verifications.length >= 20) return ''
  if (!record || !record.checkedAt || record.status !== 'VERIFIED' || !record.httpStatus
    || record.httpStatus < 200 || record.httpStatus >= 300 || !record.checkedUrl) return '当前版本缺少成功的 HTTPS 连通性验证记录'
  try {
    const checked = new URL(record.checkedUrl)
    if (checked.protocol === 'https:' && !checked.username && !checked.password
      && checked.origin === new URL(version.value?.baseUrl || '').origin) return ''
  } catch { /* The service will also validate the canonical URL on save. */ }
  return '当前版本的验证记录与目标主机不一致，请核对 HTTPS 主机和端口'
})
function blocker(op: ApiMarketOperation) {
  if (props.detail.entry.publicationStatus !== 'PUBLISHED' || version.value?.publicationStatus !== 'PUBLISHED'
    || op.status !== 'ACTIVE') return '条目、版本或操作不可用'
  if (!version.value.baseUrl?.startsWith('https://') || props.detail.entry.authType !== 'NONE' || op.authRequired !== false) return '仅支持无需认证的 HTTPS 操作'
  if (op.httpMethod !== 'GET' || !['READ_ONLY', 'NONE'].includes(op.sideEffect)) return '仅支持明确只读的 GET 操作'
  if (!version.value.versionKey?.trim() || !op.operationKey?.trim() || !/^[a-f0-9]{64}$/.test(version.value.specHash || ''))
    return '来源契约不完整，缺少版本、操作标识或规范摘要'
  if (!op.responseContentType || !/^application\/(?:[\w.+-]+\+)?json$/.test(op.responseContentType)
    || !op.responseStatus || op.responseStatus < 200 || op.responseStatus >= 300)
    return '响应契约不完整，需要明确的 JSON 类型及 2xx 成功状态'
  const fields = op.requestSchema?.properties
  if (op.requestSchema?.type !== 'object' || !fields || typeof fields !== 'object' || Array.isArray(fields)
    || Object.keys(fields).length > 64 || op.responseSchema?.type !== 'object')
    return '契约不完整，需要请求对象、参数定义和 JSON 对象响应'
  if (Object.values(fields).some(field => !['PATH', 'QUERY'].includes(String(field?.location).toUpperCase())))
    return '参数契约缺少明确的路径或查询位置'
  if (verificationProblem.value) return verificationProblem.value
  return ''
}
</script>
<template>
  <section class="market-entry glass-surface-panel">
    <header>
      <LiquidGlassButton @click="emit('back')">返回列表</LiquidGlassButton>
      <strong>{{ detail.entry.title }}</strong>
      <span>{{ detail.entry.provider?.name || '提供方未注明' }} · {{ formatApiMarketAuth(detail.entry.authType) }} · {{ formatApiMarketPricing(detail.entry.pricingType) }}</span>
    </header>
    <p>{{ detail.description || detail.entry.summary }}</p>
    <details>
      <summary>目录来源与验证记录（{{ detail.verifications.length }}）</summary>
      <p>{{ detail.entry.source?.name || '人工维护' }} · 目录验证仅供参考，连接保存与应用发布时会再次核验。</p>
      <a v-for="url in [detail.docsUrl, detail.termsUrl].filter(item => item?.startsWith('https://'))"
        :key="url!" :href="url!" target="_blank" rel="noopener noreferrer">{{ url === detail.docsUrl ? '官方文档' : '服务条款' }}</a>
      <p v-for="item in detail.verifications" :key="item.id">
        {{ item.checkedAt }} · {{ item.verificationType }} · {{ formatApiMarketVerification(item.status) }} {{ item.evidenceSummary }}
      </p>
    </details>
    <header>
      <LiquidGlassSelect v-model="versionId" aria-label="目录版本" placeholder="请选择目录版本">
        <el-option v-for="item in detail.versions" :key="item.id" :value="item.id" :label="item.versionKey" />
      </LiquidGlassSelect>
      <LiquidGlassSelect v-if="detail.versions.length > 1" v-model="baseId" clearable aria-label="比较基准版本" placeholder="选择基准版本比较">
        <el-option v-for="item in detail.versions.filter(row => row.id !== versionId)" :key="item.id" :value="item.id" :label="item.versionKey" />
      </LiquidGlassSelect>
      <code>{{ version?.baseUrl }}</code>
    </header>
    <p v-if="verificationProblem" role="alert">{{ verificationProblem }}。目录条目的验证状态不能替代具体版本的核验。</p>
    <p v-else-if="!proof">最近 20 条记录未包含该版本连通性证据，创建连接时由服务端核验。</p>
    <div v-if="base && version">
      <strong>{{ base.versionKey }} → {{ version.versionKey }} · {{ changes.length }} 项操作差异</strong>
      <p v-if="base.baseUrl !== version.baseUrl">服务地址变更 · {{ base.baseUrl }} → {{ version.baseUrl }}</p>
      <details v-for="row in changes" :key="row.key"><summary>{{ row.action }} · {{ row.key }}</summary>
        <pre>{{ JSON.stringify({ 基准版本: row.previous, 当前版本: row.current }, null, 2) }}</pre>
      </details>
    </div>
    <p v-if="!version?.operations.length">此版本没有可用操作。</p>
    <article v-for="op in version?.operations" :key="op.id">
      <header><strong>{{ op.title }}</strong><code>{{ op.httpMethod }} {{ op.path }}</code>
        <span>{{ formatApiMarketSideEffect(op.sideEffect) }}</span>
        <LiquidGlassButton v-if="writable" :disabled="!!blocker(op)" @click="version && !blocker(op) && emit('select', { ...op, baseUrl: version.baseUrl, versionKey: version.versionKey })">新建连接</LiquidGlassButton>
      </header>
      <p v-if="blocker(op) && blocker(op) !== verificationProblem" role="alert">{{ blocker(op) }}</p>
      <details><summary>参数与响应 · {{ op.responseStatus || '未声明' }} {{ op.responseContentType }}</summary>
        <p>{{ op.description }}</p>
        <pre>{{ JSON.stringify({ 请求: op.requestSchema, 响应: op.responseSchema }, null, 2) }}</pre>
      </details>
    </article>
  </section>
</template>
<style scoped>
.market-entry { display: grid; gap: 16px; padding: 20px; min-width: 0; overflow-wrap: anywhere; }
header { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
article { padding-top: 12px; border-top: 1px solid var(--border-divider); }
p, pre { white-space: pre-wrap; color: var(--text-secondary); line-height: 1.55; }
[role=alert] { color: var(--status-warning); }
summary { cursor: pointer; margin: 8px 0; }
a { margin-inline-end: 12px; }
</style>
