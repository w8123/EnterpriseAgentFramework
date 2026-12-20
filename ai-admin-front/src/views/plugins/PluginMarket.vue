<script setup lang="ts">
import { computed, ref } from 'vue'
import type { MarketEntry, PluginCatalog, PluginMarket } from '@/api/plugins'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput } from '@/components/common/liquid-glass'

const props = defineProps<{ catalog: PluginCatalog; market: PluginMarket; busy: boolean }>()
const emit = defineEmits<{ inspect: [entry: MarketEntry]; select: [id: string]; sample: [] }>()
const term = ref('')
const updates = ref(false)

function compare(a: string, b: string) {
  const parts = b.split('.').map(Number)
  return a.split('.').map(Number).reduce((cmp, n, i) => cmp || n - parts[i], 0)
}
const rows = computed(() => {
  const installed = new Map(props.catalog.items.map(item => [item.manifest.id, item.manifest]))
  return props.market.items.map(entry => {
    const local = installed.get(entry.id)
    const order = local ? compare(entry.version, local.version) : 0
    const conflict = Boolean(local && !order && entry.sha256 !== local.sha256)
    return { entry, local, newer: order > 0, conflict }
  })
})
const updateCount = computed(() => rows.value.filter(row => row.newer).length)
const visible = computed(() => {
  const q = term.value.trim().toLowerCase()
  return rows.value.filter(({ entry, newer }) => (!updates.value || newer) &&
    [entry.name, entry.id, entry.description].some(value => value.toLowerCase().includes(q)))
})
</script>

<template>
  <LiquidGlassCard source="wallpaper" class="market">
    <template v-if="market.configured">
      <header>
        <div>
          <strong>{{ market.source }}</strong>
          <small>目录签名已验证 · 有效期至 {{ new Date(market.expiresAt).toLocaleString() }}</small>
        </div>
        <div class="filters">
          <el-checkbox v-model="updates">仅看可更新 ({{ updateCount }})</el-checkbox>
          <LiquidGlassInput v-model="term" clearable placeholder="搜索插件名称、标识或说明" aria-label="搜索市场" />
        </div>
      </header>
      <small v-if="!catalog.canManage">请联系平台管理员安装或更新插件。</small>
      <p v-if="!visible.length">{{ market.items.length ? '没有匹配的插件，请调整筛选条件。' : '市场尚未发布插件。' }}</p>
      <article v-for="{ entry, local, newer, conflict } in visible" :key="entry.id">
        <div class="description">
          <div class="title">
            <strong>{{ entry.name }}</strong>
            <code>{{ entry.id }}</code>
            <el-tag v-if="newer" type="success">可更新</el-tag>
            <el-tag v-else-if="conflict" type="danger">同版本内容冲突</el-tag>
            <el-tag v-else-if="local" type="info">已安装</el-tag>
          </div>
          <p>{{ entry.description }}</p>
          <small v-if="conflict">本地版本与市场摘要不同，已阻止覆盖。请联系发布方核对。</small>
          <small v-else-if="local && local.version !== entry.version">本地 v{{ local.version }} · 市场 v{{ entry.version }}</small>
          <small v-else>v{{ entry.version }}</small>
        </div>
        <LiquidGlassButton v-if="catalog.canManage && (!local || newer)" type="primary" :disabled="busy"
          @click="emit('inspect', entry)">{{ newer ? '检查更新' : '查看并安装' }}</LiquidGlassButton>
        <LiquidGlassButton v-else-if="local" :disabled="busy" @click="emit('select', entry.id)">查看本地版本</LiquidGlassButton>
      </article>
    </template>
    <template v-else>
      <strong>尚未连接企业插件市场</strong>
      <p v-if="catalog.canManage">在 Control 服务配置 HTTPS 目录地址和发布公钥后重启。离线插件仍可安装。</p>
      <p v-else>请联系平台管理员配置市场。已启用的插件仍可使用。</p>
      <code v-if="catalog.canManage">REACHAI_PLUGIN_MARKET_URL · REACHAI_PLUGIN_MARKET_PUBLIC_KEY</code>
      <article v-if="catalog.canManage">
        <div><strong>装箱计算器</strong><small>本地示例 · 试运行 JavaScript 计算工具，或导入 Workflow 草稿。</small></div>
        <LiquidGlassButton :disabled="busy" type="primary" @click="emit('sample')">检查示例包</LiquidGlassButton>
      </article>
    </template>
  </LiquidGlassCard>
</template>

<style scoped>
.market { display: grid; gap: 14px; overflow-wrap: anywhere; }
header, article, .filters, .title { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; }
header, article { justify-content: space-between; }
article { border-top: 1px solid var(--border-divider); padding: 18px 0 4px; gap: 18px; }
.description { flex: 1 1 320px; min-width: 0; }
.filters { flex: 0 1 430px; }
.filters > :last-child { flex: 1 1 230px; min-width: 0; }
strong { font-size: 16px; }
small, code { color: var(--text-secondary); font-size: 13px; }
small { display: block; margin-top: 6px; }
p { margin: 5px 0; line-height: 1.6; }
</style>
