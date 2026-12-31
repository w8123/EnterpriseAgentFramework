<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformGlobalPermissionGrant, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { getApiMarketEntry, listApiMarketEntries, listApiMarketSources } from '@/api/httpApiMarket'
import type { ApiMarketEntryDetail, ApiMarketEntrySummary, ApiMarketOperation, ApiMarketSource } from '@/types/httpApiMarket'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice, LiquidGlassSelect, LiquidGlassPage, LiquidGlassNav } from '@/components/common/liquid-glass'
import MarketEntrySelection from './MarketEntrySelection.vue'
import MarketConnections from './MarketConnections.vue'
import { apiMarketVerificationTone, formatApiMarketAuth, formatApiMarketCategory, formatApiMarketSpec, formatApiMarketVerification } from './marketLabels'

const route = useRoute()
const router = useRouter()
const manage = computed(() => hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE))
const tabs = computed(() => [
  { key: 'discover', label: '发现 API' },
  ...(manage.value ? [{ key: 'connections', label: '连接与授权' }] : []),
  { key: 'changes', label: '变更与风险' },
  { key: 'sources', label: '来源与质量' },
])
const tab = computed(() => tabs.value.find(item => item.key === route.query.tab)?.key || 'discover')
const entries = ref<ApiMarketEntrySummary[]>([])
const sources = ref<ApiMarketSource[]>([])
const detail = ref<ApiMarketEntryDetail>()
const operation = ref<ApiMarketOperation & { baseUrl: string; versionKey: string }>()
const keyword = ref('')
const source = ref('')
const status = ref('')
const risk = ref('CHANGED')
const current = ref(1)
const size = 24
const total = ref(0)
const loading = ref(false)
const error = ref('')
let sequence = 0
function switchTab(next: string) {
  if (next === tab.value) { reset(); return }
  void router.push({ name: 'ApiMarket', query: next === 'discover' ? {} : { tab: next } })
}
function reset() {
  detail.value = operation.value = undefined
  keyword.value = source.value = status.value = ''
  risk.value = 'CHANGED'
  current.value = 1
  void load()
}
async function load() {
  const request = ++sequence
  entries.value = []
  total.value = 0
  loading.value = false
  error.value = ''
  detail.value = undefined
  if (tab.value === 'connections') return
  loading.value = true
  const filter = tab.value === 'changes' ? risk.value : status.value
  try {
    const res = await listApiMarketSources().catch(() => null)
    if (request !== sequence) return
    sources.value = res?.data || []
    if (tab.value === 'sources') {
      if (!res) throw new Error()
      return
    }
    const { data } = await listApiMarketEntries({
      current: current.value, size, source: source.value || undefined, keyword: keyword.value.trim() || undefined,
      ...(filter === 'CHANGED' ? { specStatus: filter } : { verificationStatus: filter || undefined }),
    })
    if (request !== sequence) return
    if (!Array.isArray(data?.records)) throw new Error()
    entries.value = data.records
    total.value = data.total
  } catch {
    if (request === sequence) error.value = '无法读取市场目录，请核对访问权限后重试。'
  } finally {
    if (request === sequence) loading.value = false
  }
}
function search() { current.value = 1; void load() }
async function openEntry(entry: ApiMarketEntrySummary) {
  const request = ++sequence
  loading.value = true
  error.value = ''
  try {
    const { data } = await getApiMarketEntry(entry.entryKey)
    if (request !== sequence) return
    if (data.entry.id !== entry.id || data.entry.entryKey !== entry.entryKey) throw new Error()
    detail.value = data
  } catch {
    if (request === sequence) error.value = '无法核实目录条目，请刷新后重试。'
  } finally {
    if (request === sequence) loading.value = false
  }
}
watch([platformSessionId, tab, manage], reset, { immediate: true })
</script>

<template>
  <LiquidGlassPage class="market" density="compact">
    <PageHeader variant="overview" presentation="plain" action-presentation="inline" domain="tool"
      title="API 市场" description="查看公开接口的来源与版本。连接可授权给指定 Agent、项目内的所有 Agent、企业内所有 Agent 或指定独立工作流。">
      <template #actions>
        <LiquidGlassNav source="wallpaper" aria-label="市场功能">
          <button v-for="item in tabs" :key="item.key" :class="{ 'is-active': tab === item.key }"
            :aria-pressed="tab === item.key" @click="switchTab(item.key)">{{ item.label }}</button>
        </LiquidGlassNav>
        <AiHandoffButton scenario="api-market-integrate" :context="{}" />
      </template>
    </PageHeader>
    <LiquidGlassNotice v-if="error" type="error" :title="error">
      <template #actions><LiquidGlassButton @click="load">重新读取</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <MarketConnections v-if="manage && (tab === 'connections' || operation)" :key="(platformSessionId || '') + ':' + (operation?.id ?? 'list')" :operation="operation"
      @back="operation = undefined" @created="switchTab('connections')" />
    <MarketEntrySelection v-else-if="detail" :detail="detail" :writable="manage" @back="detail = undefined" @select="operation = $event" />
    <section v-else-if="tab === 'sources'" class="catalog" v-loading="loading">
      <article v-for="item in sources" :key="item.sourceKey" class="glass-surface-panel">
        <strong>{{ item.name }} · {{ item.status === 'ACTIVE' ? '已启用' : item.status }}</strong>
        <p>{{ item.description }}</p>
        <p>{{ item.sourceType }} · {{ item.trustLevel || '信任级别未标注' }} · 已发布 {{ item.entryCount }} 条</p>
        <p>{{ item.syncStrategy || '人工审核' }} · 最近同步 {{ item.lastSyncedAt || '暂无记录' }}</p>
        <a v-if="item.homepageUrl?.startsWith('https://')" :href="item.homepageUrl" target="_blank" rel="noopener noreferrer">来源主页</a>
      </article>
      <p v-if="!loading && !error && !sources.length">暂无来源记录。</p>
    </section>
    <section v-else class="listing">
      <div class="filters">
        <LiquidGlassInput v-model="keyword" clearable aria-label="搜索 API" placeholder="搜索名称、能力或提供方" @keyup.enter="search" @clear="search" />
        <LiquidGlassSelect v-model="source" clearable aria-label="目录来源" placeholder="全部来源" @change="search">
          <el-option v-for="item in sources" :key="item.sourceKey" :label="item.name" :value="item.sourceKey" />
        </LiquidGlassSelect>
        <LiquidGlassSelect v-if="tab === 'changes'" v-model="risk" aria-label="变更与风险" @change="search">
          <el-option label="接口规范有变更" value="CHANGED" /><el-option label="验证已过期" value="STALE" /><el-option label="验证失败" value="FAILED" />
        </LiquidGlassSelect>
        <LiquidGlassSelect v-else v-model="status" clearable aria-label="验证状态" placeholder="全部验证状态" @change="search">
          <el-option v-for="value in ['VERIFIED', 'UNVERIFIED', 'STALE', 'FAILED']" :key="value" :label="formatApiMarketVerification(value)" :value="value" />
        </LiquidGlassSelect>
        <LiquidGlassButton @click="search">查询</LiquidGlassButton>
      </div>
      <p v-if="tab === 'changes'">打开条目可比较两个版本的操作与契约。目录变化不会自动升级应用已固定的操作。</p>
      <p v-if="loading" role="status">正在读取市场目录…</p>
      <p v-else-if="!error && !entries.length">未找到符合条件的 API，请调整筛选条件。</p>
      <div class="catalog">
        <article v-for="item in entries" :key="item.entryKey" class="glass-surface-panel">
          <header><strong>{{ item.title }}</strong><StatusTag :label="formatApiMarketVerification(item.verificationStatus)" :tone="apiMarketVerificationTone(item.verificationStatus)" /></header>
          <small>{{ item.provider?.name || item.source?.name || '人工维护' }} · {{ formatApiMarketCategory(item.categoryCode) }}</small>
          <p>{{ item.summary }}</p>
          <small>{{ formatApiMarketAuth(item.authType) }} · {{ formatApiMarketSpec(item.specStatus) }}</small>
          <LiquidGlassButton :disabled="loading" @click="openEntry(item)">查看版本与操作</LiquidGlassButton>
        </article>
      </div>
      <el-pagination v-if="total > size" :current-page="current" :total="total" :page-size="size"
        layout="prev, pager, next" :pager-count="5" @current-change="current = $event; load()" />
    </section>
  </LiquidGlassPage>
</template>
<style scoped>
.listing, .catalog, article { display: grid; gap: 14px; min-width: 0; }
.catalog { grid-template-columns: repeat(auto-fill, minmax(min(310px, 100%), 1fr)); }
.filters, header { display: flex; gap: 10px; flex-wrap: wrap; align-items: center; }
.filters > :not(button) { flex: 1 1 175px; min-width: 0; }
article { padding: 18px; overflow-wrap: anywhere; grid-template-rows: auto auto 1fr auto auto; }
p, small { margin: 0; color: var(--text-secondary); line-height: 1.55; }
</style>
