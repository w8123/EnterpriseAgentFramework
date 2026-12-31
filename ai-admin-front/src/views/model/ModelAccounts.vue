<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ArrowRight, CopyDocument, EditPen, Key, Link, Plus, Refresh, Search } from '@element-plus/icons-vue'
import { getModelInstances, getProviderAccounts } from '@/api/model'
import PageHeader from '@/components/common/PageHeader.vue'
import {
  LiquidGlassButton, LiquidGlassCard, LiquidGlassEmptyState, LiquidGlassInput, LiquidGlassPage, LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import type { ModelInstance, ModelProviderAccount } from '@/types/model'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import { formatDateTime, normalizeListPayload, providerDisplayName } from './modelCenterUi'
import AccountInstances from './components/AccountInstances.vue'
import ModelProviderIcon from './components/ModelProviderIcon.vue'
import ProviderConnectionDrawer from './components/ProviderConnectionDrawer.vue'

const accounts = ref<ModelProviderAccount[]>([])
const instances = ref<ModelInstance[]>([])
const loading = ref(false)
const accountError = ref('')
const instanceError = ref('')
const search = ref('')
const selectedId = ref('')
const editing = ref(false)

const results = computed(() => {
  const keyword = search.value.trim().toLowerCase()
  if (!keyword) return accounts.value
  return accounts.value.filter(account => [
    account.name, account.provider, providerDisplayName(account.provider), account.connection.baseUrl,
  ].some(value => value?.toLowerCase().includes(keyword)))
})
const current = computed(() => results.value.find(item => item.id === selectedId.value) ?? results.value[0])
const linked = computed(() => instances.value.filter(item =>
  item.providerAccountId === current.value?.id && item.status !== 'ARCHIVED'))
const totalInstances = computed(() => accounts.value.reduce((sum, item) => sum + item.instanceCount, 0))

function loadError(reason: unknown, subject: string) {
  const error = reason as { response?: { status?: number }, code?: number }
  return (error?.response?.status ?? error?.code) === 403
    ? '没有查看' + subject + '的权限，请联系平台管理员。'
    : subject + '加载失败，请检查网络或服务状态。'
}

async function load() {
  if (loading.value || editing.value) return
  loading.value = true
  const [accountResult, instanceResult] = await Promise.allSettled([getProviderAccounts(), getModelInstances()])
  accountError.value = accountResult.status === 'rejected' ? loadError(accountResult.reason, '厂商账号') : ''
  instanceError.value = instanceResult.status === 'rejected' ? loadError(instanceResult.reason, '关联实例') : ''
  accounts.value = accountResult.status === 'fulfilled' ? normalizeListPayload(accountResult.value.data) : []
  instances.value = instanceResult.status === 'fulfilled' ? normalizeListPayload(instanceResult.value.data) : []
  if (accounts.value.length && !accounts.value.some(account => account.id === selectedId.value)) {
    selectedId.value = accounts.value[0].id
  }
  loading.value = false
}

function switchAccount(id: string) {
  search.value = ''
  selectedId.value = id
}

async function copyAddress(value: string) {
  const { copied } = await copyAiCodingText(value)
  if (copied) ElMessage.success('已复制服务地址')
  else ElMessage.warning('无法自动复制，请选中服务地址手动复制。')
}

async function saved() {
  editing.value = false
  const previousSearch = search.value
  if (current.value) selectedId.value = current.value.id
  await load()
  // 修改地址后，旧地址的搜索词可能隐藏刚保存的账号。
  if (!accountError.value && search.value === previousSearch && current.value?.id !== selectedId.value) search.value = ''
}

const accountList = ref<HTMLElement>()
watch(search, () => accountList.value?.scrollTo({ top: 0 }))
onMounted(load)
</script>

<template>
  <LiquidGlassPage class="accounts" scrollable>
    <PageHeader
      title="厂商账号" domain="platform" variant="overview" presentation="plain" action-presentation="inline"
      :description="accounts.length ? accounts.length + ' 个账号 · ' + totalInstances + ' 个关联实例' : '管理模型实例共用的服务地址和密钥'"
    >
      <template #actions>
        <LiquidGlassButton link source="wallpaper" :icon="Refresh" :loading="loading" @click="load">刷新</LiquidGlassButton>
        <LiquidGlassButton type="primary" source="wallpaper" :icon="Plus" @click="$router.push('/model/instances?create=1')">
          接入模型
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassCard v-if="loading && !accounts.length" source="wallpaper" aria-label="正在加载账号" aria-busy="true">
      <el-skeleton :rows="4" animated />
    </LiquidGlassCard>
    <LiquidGlassEmptyState v-else-if="accountError" source="wallpaper" title="无法读取厂商账号" :description="accountError">
      <LiquidGlassButton :icon="Refresh" @click="load">重试</LiquidGlassButton>
    </LiquidGlassEmptyState>
    <LiquidGlassEmptyState v-else-if="!accounts.length" source="wallpaper" :icon="Key"
      title="还没有厂商账号" description="接入第一个模型时，可以创建账号并保存共享连接。">
      <LiquidGlassButton type="primary" :icon="Plus" @click="$router.push('/model/instances?create=1')">接入模型</LiquidGlassButton>
    </LiquidGlassEmptyState>
    <div v-else class="account-workspace" :aria-busy="loading">
      <LiquidGlassSelect class="compact-accounts" source="wallpaper" filterable :model-value="current?.id"
        placeholder="选择厂商账号" aria-label="切换厂商账号" @change="switchAccount">
        <el-option v-for="item in accounts" :key="item.id" :value="item.id"
          :label="item.name + ' · ' + providerDisplayName(item.provider)" />
      </LiquidGlassSelect>
      <LiquidGlassCard class="directory" source="wallpaper" aria-label="账号列表">
        <div class="directory-search">
          <LiquidGlassInput v-model="search" clearable :prefix-icon="Search" placeholder="搜索账号、厂商或地址" aria-label="搜索账号" />
        </div>
        <nav ref="accountList" class="account-list" aria-label="选择厂商账号">
          <button v-for="item in results" :key="item.id" type="button" class="account-option"
            :aria-pressed="item.id === current?.id" @click="selectedId = item.id">
            <ModelProviderIcon :provider="item.provider" :size="36" aria-hidden="true" />
            <span class="account-text">
              <strong>{{ item.name }}</strong>
              <span>{{ providerDisplayName(item.provider) }} · {{ item.instanceCount }} 个实例<template v-if="!item.apiKeyConfigured"> · 无密钥</template></span>
            </span>
            <el-icon v-if="item.id === current?.id" aria-hidden="true"><ArrowRight /></el-icon>
          </button>
        </nav>
      </LiquidGlassCard>

      <div v-if="current" class="account-detail">
        <LiquidGlassCard source="wallpaper" class="connection" aria-label="账号连接">
          <div class="connection-header">
            <ModelProviderIcon :provider="current.provider" :size="48" aria-hidden="true" />
            <div class="account-text">
              <h2>{{ current.name }}</h2>
              <span>
                {{ providerDisplayName(current.provider) }}
                <time v-if="current.updatedAt" :datetime="current.updatedAt"> · 更新于 {{ formatDateTime(current.updatedAt).slice(0, 16) }}</time>
              </span>
            </div>
            <LiquidGlassButton :icon="EditPen" :disabled="loading || !!instanceError" @click="editing = true">编辑连接</LiquidGlassButton>
          </div>
          <div class="connection-fields">
            <div class="endpoint">
              <span class="field-name"><el-icon aria-hidden="true"><Link /></el-icon>服务地址</span>
              <code>{{ current.connection.baseUrl || '未设置' }}</code>
              <LiquidGlassButton v-if="current.connection.baseUrl" link :icon="CopyDocument"
                title="复制服务地址" aria-label="复制服务地址" @click="copyAddress(current.connection.baseUrl)" />
            </div>
            <span class="key-state" :class="{ configured: current.apiKeyConfigured }">
              <el-icon aria-hidden="true"><Key /></el-icon>{{ current.apiKeyConfigured ? '密钥已配置' : '密钥未配置' }}
            </span>
          </div>
        </LiquidGlassCard>

        <AccountInstances :key="current.id" :items="linked" :count="current.instanceCount"
          :error="instanceError" :loading="loading" @retry="load" />
      </div>
      <LiquidGlassEmptyState v-else source="wallpaper" title="没有匹配的账号" description="试试其他账号名称、厂商或服务地址。">
        <LiquidGlassButton @click="search = ''">清空搜索</LiquidGlassButton>
      </LiquidGlassEmptyState>
    </div>

    <ProviderConnectionDrawer v-if="current" v-model="editing" :account="current" :instances="linked" @saved="saved" />
  </LiquidGlassPage>
</template>

<style scoped lang="scss">
.accounts { container-type: inline-size; }
.accounts .compact-accounts { display: none; }
.account-workspace {
  display: grid;
  grid-template-columns: clamp(292px, 26%, 352px) minmax(0, 1fr);
  grid-template-rows: minmax(0, 1fr);
  align-items: start;
  gap: var(--layout-panel-padding);
  flex: 1;
  min-height: 520px;
}
.directory {
  display: flex;
  flex-direction: column;
  max-height: 100%;
  min-height: 0;
  padding: 12px;
  gap: 10px;
}
.directory-search { padding: 4px; }
.account-list {
  display: grid;
  align-content: start;
  gap: 4px;
  overflow: auto;
}
.account-option {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) 14px;
  align-items: center;
  gap: 10px;
  padding: 15px 10px;
  color: var(--text-primary);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius-lg);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color var(--motion-duration-fast) ease;

  &:hover { background: var(--surface-reading-hover); }
  &[aria-pressed='true'] {
    background: var(--surface-reading-current);
    border-color: color-mix(in srgb, var(--brand-primary) 30%, transparent);
    color: var(--brand-on-surface);
  }
  &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -3px; }
}
.account-text {
  display: grid;
  gap: 5px;
  overflow-wrap: anywhere;
  line-height: 1.45;
  strong { font-size: 14px; font-weight: 650; text-wrap: pretty; }
  h2 { margin: 0; font-size: 19px; line-height: 1.35; }
  span { color: var(--text-secondary); font-size: 12px; }
}
.account-detail {
  display: flex;
  flex-direction: column;
  gap: var(--layout-section-gap);
  min-width: 0;
  min-height: 0;
  max-height: 100%;
}
.connection {
  flex: none;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 18px;
  padding: 22px 24px 18px;
}
.connection-header {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 14px;
}
.connection-fields, .endpoint, .field-name, .key-state {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--text-secondary);
}
.connection-fields {
  justify-content: space-between;
  gap: 16px;
  border-top: 1px solid var(--border-divider);
  padding-top: 14px;
}
.field-name, .key-state { flex: none; }
.configured { color: var(--status-success); }
.endpoint {
  min-width: 0;
  gap: 12px;
  code {
    font-family: var(--font-family-mono);
    padding: 0;
    background: transparent;
    overflow-wrap: anywhere;
    color: var(--text-primary);
    line-height: 1.55;
    user-select: all;
  }
}
.connection-fields .el-icon { font-size: 16px; }
@container (max-width: 1020px) {
  .connection { padding: 18px; }
  .connection-fields { gap: 10px; }
}
@container (max-width: 840px) {
  .account-workspace { grid-template-columns: minmax(0, 1fr); grid-template-rows: auto; flex: none; min-height: auto; }
  .account-list { max-height: 190px; grid-template-columns: repeat(auto-fit, minmax(min(250px, 100%), 1fr)); }
  .directory { max-height: none; }
  .account-detail { max-height: none; }
  .account-option { padding-block: 10px; }
}
@container (max-width: 540px) {
  .accounts .directory { display: none; }
  .accounts .compact-accounts { display: grid; }
  .connection { padding: 16px; gap: 12px; grid-template-columns: 1fr auto; align-items: center; }
  .connection-header, .connection-fields { display: contents; }
  .connection-header .model-provider-icon { display: none; }
  .connection-header .account-text { grid-column: 1 / -1; }
  .account-text h2 { font-size: 16px; }
  .endpoint { display: grid; grid-column: 1 / -1; grid-template-columns: minmax(0, 1fr) auto; gap: 4px; }
  .field-name { grid-column: 1 / -1; }
  .key-state { grid-area: 3 / 1; }
  .connection-header .liquid-glass-button { grid-area: 3 / 2; }
}
@container (max-width: 260px) {
  .connection { grid-template-columns: minmax(0, 1fr); }
  .connection-header .liquid-glass-button { grid-area: 4 / 1; justify-self: start; }
}
@media (prefers-reduced-motion: reduce) {
  .account-option { transition: none; }
}
</style>
