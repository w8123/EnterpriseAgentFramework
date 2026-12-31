<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { Box, Refresh, Upload } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { platformSessionId } from '@/auth/platformSession'
import { installPlugin, listPlugins, previewPlugin, updatePlugin, listPluginMarket, previewMarketPlugin, installMarketPlugin,
  type Installation, type PluginAction, type PluginCatalog, type PluginPreview, type Extension, type MarketEntry,
  type PluginMarket as Market } from '@/api/plugins'
import AppDialog from '@/components/common/AppDialog.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import { LiquidGlassPage, LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassEmptyState, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import { labels, destinations, pluginError } from './extensions'
import { canReadPluginContent } from './pluginAccess'
import PluginMarket from './PluginMarket.vue'
import PluginToolTest from './PluginToolTest.vue'
import PluginReleaseDesk from './PluginReleaseDesk.vue'

const route = useRoute()
const router = useRouter()
const catalog = shallowRef<PluginCatalog>()
const market = shallowRef<Market>()
const tab = ref<'local' | 'market' | 'releases'>('local')
const trial = shallowRef<{ item: Installation; extension: Extension }>()
const selected = ref('')
const query = ref('')
const error = ref('')
const busy = ref(false)
const input = ref<HTMLInputElement>()
const migration = ref(false)
const actions = { ENABLE: '启用', DISABLE: '停用', UNINSTALL: '卸载', ROLLBACK: '回退' }
type Confirmation = { action: 'INSTALL'; preview: PluginPreview; file?: File; source: string }
  | { action: PluginAction; item: Installation }
const pending = shallowRef<Confirmation>()
const visibleItems = computed(() => {
  const term = query.value.trim().toLowerCase()
  return catalog.value?.items.filter(({ manifest: m }) =>
    [m.id, m.name, m.description, ...m.extensions.map(x => x.title)].some(x => x.toLowerCase().includes(term))) ?? []
})
const current = computed(() => visibleItems.value.find(i => i.manifest.id === selected.value) ?? visibleItems.value[0])
const confirmTitle = computed(() => {
  const p = pending.value
  if (!p) return ''
  if (p.action !== 'INSTALL') return actions[p.action] + '插件'
  return p.preview.current ? '检查版本变更' : '检查安装包'
})
const manifest = computed(() => pending.value?.action === 'INSTALL'
  ? pending.value.preview.manifest : pending.value?.item.manifest)
const migrationTask = `请在本地把我指定的扩展适配到 ReachAI 插件 v1。先读 docs/developer/plugins.md 和 sdks/plugins 下的开发工具。
核实源码版本和许可证。静态检查来源、依赖、网络访问、凭据和副作用，不运行未知代码或安装脚本。
优先复用标准 Skill、OpenAPI 和 MCP 工具。DSH 独立工具先用适配器检查，列明不能兼容的宿主依赖。
在新目录生成插件包与测试，保留来源和许可说明。核对包内没有环境凭据、默认授权或生产地址。
列出扩展项、测试结果、限制和 SHA-256 供我审阅。不要自动安装、启用、发布或调用真实业务。`
let epoch = 0
function cancel() { pending.value = undefined; error.value = '' }

async function run(task: (key: number) => Promise<void>) {
  if (busy.value) return
  const key = ++epoch
  error.value = ''
  busy.value = true
  try { await task(key) }
  catch (e) {
    if (key === epoch) error.value = pluginError(e)
  } finally { if (key === epoch) busy.value = false }
}
async function refresh(key: number) {
  const { data } = await listPlugins()
  if (key !== epoch) return
  catalog.value = data
  if (canReadPluginContent.value && tab.value === 'market') {
    try {
      const response = await listPluginMarket()
      if (key === epoch) market.value = response.data
    } catch (e) {
      if (key === epoch) market.value = undefined
      throw e
    }
  }
}
function showLocal(id: string) {
  selected.value = id
  query.value = ''
  tab.value = 'local'
}
watch(tab, value => {
  cancel()
  trial.value = undefined
  if (value === 'market') void run(refresh)
}, { flush: 'sync' })
watch([platformSessionId, canReadPluginContent], () => {
  epoch++
  busy.value = false
  cancel()
  selected.value = query.value = ''
  migration.value = false
  tab.value = canReadPluginContent.value && route.query.tab === 'releases' ? 'releases' : 'local'
  trial.value = market.value = undefined
  catalog.value = undefined
  void run(refresh)
}, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { epoch++ })

function inspect(event: Event) {
  const target = event.target as HTMLInputElement
  const file = target.files?.[0]
  target.value = ''
  if (!file || !catalog.value?.canManage) return
  void run(key => reviewFile(key, file))
}
async function reviewFile(key: number, file: File) {
  if (file.size > 1024 * 1024) throw new Error('插件包不能超过 1 MiB')
  const { data } = await previewPlugin(file)
  const source = await file.text()
  if (key !== epoch) return
  if (data.current?.manifest.sha256 === data.manifest.sha256) {
    showLocal(data.manifest.id)
    ElMessage.info('相同版本已经安装，保留当前启用状态')
    await refresh(key)
    return
  }
  pending.value = { action: 'INSTALL', preview: data, file, source }
}
function inspectSample() {
  void run(async key => {
    const response = await fetch('./examples/packing.plugin.json', { mode: 'same-origin', redirect: 'error' })
    if (!response.ok) throw Error('示例包暂时不可用')
    const file = new File([await response.blob()], 'packing.plugin.json', { type: 'application/json' })
    if (key === epoch) await reviewFile(key, file)
  })
}

function inspectRelease(file: File) {
  if (catalog.value?.canManage) void run(key => reviewFile(key, file))
}
function inspectMarket(entry: MarketEntry) {
  void run(async key => {
    const { data } = await previewMarketPlugin(entry)
    if (key === epoch) pending.value = { action: 'INSTALL', preview: data.preview, source: data.source }
  })
}

function confirm() {
  const p = pending.value
  if (!p || !catalog.value?.canManage) return
  void run(async key => {
    try {
      if (p.action === 'INSTALL') {
        if (p.file) await installPlugin(p.file, p.preview)
        else await installMarketPlugin(p.preview)
      } else await updatePlugin(p.item, p.action)
    } catch (e) {
      if (key === epoch) pending.value = undefined
      throw new Error(pluginError(e) + '。请刷新核对当前版本和状态。')
    }
    if (key !== epoch) return
    showLocal(manifest.value?.id ?? '')
    cancel()
    catalog.value = undefined
    ElMessage.success(p.action === 'INSTALL' ? '已安装，请核对后启用' : '已' + actions[p.action])
    await refresh(key)
  })
}
async function copyTask() {
  const result = await copyAiCodingText(migrationTask)
  if (result.copied) ElMessage.success('已复制迁移任务')
  else ElMessage.warning('请选中任务内容手动复制')
}
</script>

<template>
  <LiquidGlassPage class="plugins" scrollable density="compact">
    <PageHeader title="插件中心" domain="tool" variant="overview" presentation="plain" action-presentation="inline"
      description="开发和发布企业插件，从市场或本地安装插件，管理版本和扩展。">
      <template #actions>
        <LiquidGlassButton v-if="tab !== 'releases'" source="wallpaper" :icon="Refresh" :disabled="busy" @click="run(refresh)">刷新</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" @click="migration = true">交给我的 AI 迁移</LiquidGlassButton>
        <LiquidGlassButton v-if="canReadPluginContent" source="wallpaper" :disabled="busy" @click="router.push({ name: 'PluginStudio' })">开发插件</LiquidGlassButton>
        <LiquidGlassButton v-if="catalog?.canManage" source="wallpaper" type="primary" :icon="Upload"
          :disabled="busy" @click="input?.click()">安装插件</LiquidGlassButton>
        <input ref="input" type="file" accept=".json,application/json" hidden aria-label="选择插件包" @change="inspect" />
      </template>
    </PageHeader>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <LiquidGlassTabs v-model="tab" source="wallpaper" class="plugin-tabs">
      <el-tab-pane name="local" label="已安装" :disabled="busy && tab !== 'local'">
    <div v-loading="busy" class="workspace">
      <LiquidGlassCard source="wallpaper" class="catalog">
        <header><strong>本地插件</strong><small>{{ visibleItems.length }} 个插件</small></header>
        <LiquidGlassInput v-model="query" clearable placeholder="搜索名称、标识或扩展项" aria-label="搜索插件" />
        <p v-if="!visibleItems.length && catalog">{{ query ? '没有匹配的插件' : '暂无可用插件' }}</p>
        <button v-for="item in visibleItems" :key="item.revision" type="button"
          :aria-pressed="item === current" class="row" @click="selected = item.manifest.id">
          <span><strong>{{ item.manifest.name }}</strong><small>v{{ item.manifest.version }}</small></span>
          <code>{{ item.manifest.id }}</code>
          <small>{{ item.enabled ? '已启用' : '未启用' }} · {{ item.manifest.extensions.length }} 个扩展项</small>
        </button>
        <a class="example" href="./examples/inventory.plugin.json" download>下载库存助手示例包</a>
        <a class="example" href="./examples/packing.plugin.json" download>下载装箱计算示例包</a>
        <a class="example" href="./examples/dispatch.plugin.json" download>下载出库复核示例包</a>
      </LiquidGlassCard>
      <LiquidGlassCard v-if="current" source="wallpaper" class="detail">
        <header><h2>{{ current.manifest.name }}</h2>
          <el-tag :type="current.enabled ? 'success' : 'info'">{{ current.enabled ? '已启用' : '未启用' }}</el-tag>
        </header>
        <code>{{ current.manifest.id }} @ {{ current.manifest.version }}</code>
        <p>{{ current.manifest.description }}</p>
        <div v-if="catalog?.canManage" class="actions">
          <LiquidGlassButton type="primary" :disabled="busy" @click="pending = { action: current.enabled ? 'DISABLE' : 'ENABLE', item: current }">
            {{ current.enabled ? '停用' : '启用' }}
          </LiquidGlassButton>
          <LiquidGlassButton v-if="current.previousVersion" :disabled="busy" @click="pending = { action: 'ROLLBACK', item: current }">
            回退到 {{ current.previousVersion }}
          </LiquidGlassButton>
          <LiquidGlassButton :disabled="busy" @click="pending = { action: 'UNINSTALL', item: current }">卸载</LiquidGlassButton>
        </div>
        <h3>扩展项与使用位置</h3>
        <div v-for="ext in current.manifest.extensions" :key="ext.id" class="extension">
          <span>{{ labels[ext.kind] }}</span>
          <div><strong>{{ ext.title }}</strong><small>{{ ext.kind === 'page' && !canReadPluginContent ? '需要全局平台读取权限' : destinations[ext.kind] }}</small>
            <small v-if="ext.binding?.name">{{ ext.binding.name }} · {{ ext.binding.description }}</small>
            <small v-if="ext.binding?.tag">{{ ext.binding.on }} · {{ ext.binding.containsAny?.join('、') }} → {{ ext.binding.tag }}</small>
            <small v-if="ext.kind === 'tool'" class="warning">含 JavaScript 代码，请先检查源码</small>
            <small v-else-if="ext.kind === 'page' || ext.kind === 'agentTool'" class="warning">使用同一插件内的计算工具</small>
            <small v-else-if="ext.scripts" class="warning">含附加文件，脚本须单独审核和授权</small>
          </div>
          <LiquidGlassButton v-if="ext.kind === 'tool' && catalog?.canManage && current.enabled" :disabled="busy"
            @click="trial = { item: current, extension: ext }">试运行</LiquidGlassButton>
          <router-link v-if="ext.kind === 'page' && current.enabled && canReadPluginContent" class="example"
            :to="{ name: 'PluginPage', params: { pluginId: current.manifest.id, pageId: ext.id }, query: { revision: current.revision } }">打开页面</router-link>
        </div>
        <p class="checksum">SHA-256 <code>{{ current.manifest.sha256 }}</code></p>
        <small>停用或卸载将关闭插件页面、Agent 扩展及新导入。已导入的资产仍由各模块独立管理。</small>
      </LiquidGlassCard>
      <LiquidGlassEmptyState v-else-if="catalog" source="wallpaper" :icon="Box"
        :title="query ? '试试其他关键词' : '从一份插件包开始'"
        :description="catalog.canManage ? '选择不超过 1 MiB 的插件 JSON 文件，核对来源、版本和扩展内容后安装。' : '请联系平台管理员安装并启用插件。'" />
    </div>
      </el-tab-pane>
      <el-tab-pane v-if="canReadPluginContent" name="releases" label="企业发布" :disabled="busy && tab !== 'releases'">
        <PluginReleaseDesk v-if="tab === 'releases' && catalog" :disabled="busy || !!pending" @install="inspectRelease" />
      </el-tab-pane>
      <el-tab-pane v-if="canReadPluginContent" name="market" label="插件市场" :disabled="busy && tab !== 'market'">
        <div v-loading="busy" class="market-panel">
          <PluginMarket v-if="catalog && market" :market="market" :catalog="catalog" :busy="busy"
            @inspect="inspectMarket" @select="showLocal" @sample="inspectSample" />
          <p v-else-if="!busy">市场暂不可用，请刷新重试。仍可查看已安装的插件。</p>
        </div>
      </el-tab-pane>
    </LiquidGlassTabs>
    <PluginToolTest v-if="trial" :item="trial.item" :extension="trial.extension" @close="trial = undefined" />
    <AppDialog :model-value="Boolean(pending)" :title="confirmTitle" width="min(600px, 94vw)"
      :close-on-click-modal="false" :show-close="!busy" :close-on-press-escape="!busy" @update:model-value="cancel">
      <template v-if="pending && manifest">
        <strong>{{ manifest.name }} · {{ manifest.id }}</strong>
        <p>版本 {{ pending.action === 'INSTALL' && pending.preview.current ? pending.preview.current.manifest.version + ' → ' : '' }}{{ manifest.version }}
          {{ pending.action === 'ROLLBACK' ? ' → ' + pending.item.previousVersion : '' }}</p>
        <template v-if="pending.action === 'INSTALL' || pending.action === 'ENABLE'">
          <p class="checksum">SHA-256 <code>{{ manifest.sha256 }}</code></p>
          <ul><li v-for="ext in manifest.extensions" :key="ext.id">{{ labels[ext.kind] }} · {{ ext.title }}
            <strong v-if="ext.scripts" class="warning">含代码或附加文件，请检查原文</strong></li></ul>
          <p>请核对来源和摘要。启用后，拥有全局读取权限的开发人员可获取这些内容。</p>
          <p v-if="manifest.extensions.some(ext => ext.kind === 'tool')" class="warning">仅使用由平台管理员审核通过的可信工具。计算工具在受限的独立短生命周期子进程中执行。</p>
        </template>
        <template v-if="pending.action === 'INSTALL'">
          <p v-if="!pending.file">市场 {{ market?.source }} · 目录签名和包摘要已核对</p>
          <details><summary>检查包内原文</summary><pre>{{ pending.source }}</pre></details>
          <p>安装后默认停用。更换版本将关闭原页面和 Agent 扩展。使用新版扩展需要重新绑定并发布 Agent。</p>
        </template>
        <p v-else-if="pending.action === 'ROLLBACK'">切回上一个版本后需重新启用，已导入的资产保持原样。</p>
        <p v-else-if="pending.action !== 'ENABLE'">关闭后无法再使用插件页面和 Agent 扩展、导入或试运行。已导入的资产不受影响，服务器保留历史版本包。</p>
      </template>
      <template #footer>
        <LiquidGlassButton :disabled="busy" @click="cancel">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="busy" @click="confirm">
          确认{{ pending && pending.action !== 'INSTALL' ? actions[pending.action] : '安装' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>
    <AppDialog v-model="migration" title="交给我的 AI 迁移" width="min(620px, 94vw)"
      description="把任务交给可读取 ReachAI 源码的编程助手，并指定本地插件目录。复制任务不会发送文件。">
      <pre>{{ migrationTask }}</pre>
      <template #footer><LiquidGlassButton type="primary" @click="copyTask">复制迁移任务</LiquidGlassButton></template>
    </AppDialog>
  </LiquidGlassPage>
</template>

<style scoped>
.plugin-tabs { flex: 0 0 auto; }
.market-panel { min-height: 160px; }
.workspace { display: grid; grid-template-columns: minmax(245px, 30%) minmax(0, 1fr); gap: var(--section-gap);
  flex: 0 0 auto; min-height: 230px; align-items: start; overflow-wrap: anywhere; }
.catalog, .detail { display: grid; gap: 14px; }
header, .row span, .actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
header, .row span { justify-content: space-between; }
h2, h3, p { margin: 0; line-height: 1.65; }
h2 { font-size: 21px; }
h3 { font-size: 15px; padding-top: 10px; }
small, code { font-size: 13px; color: var(--text-secondary); }
small { display: block; line-height: 1.6; }
code { overflow-wrap: anywhere; }
.row { display: grid; gap: 5px; padding: 12px; text-align: left; background: transparent; font: inherit; cursor: pointer;
  color: var(--text-primary); border-radius: var(--radius-md); border: 1px solid var(--border-divider); }
.row:hover { background: var(--surface-hover); }
.row[aria-pressed=true] { border-color: var(--brand-on-surface); box-shadow: inset 3px 0 var(--brand-on-surface); }
.example, .extension > span { color: var(--brand-on-surface); font-size: 13px; }
.extension { display: grid; grid-template-columns: 96px minmax(0, 1fr) auto; align-items: start; gap: 12px; border-top: 1px solid var(--border-divider); padding: 14px 0 0; }
.extension div { display: grid; gap: 5px; }
.checksum { font-size: 12px; color: var(--text-muted); }
.warning { color: var(--status-warning); }
.error { color: var(--status-danger); }
pre { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 35vh; overflow-y: auto;
  padding: 12px; background: var(--surface-hover); font-size: 13px; line-height: 1.7; }
summary { cursor: pointer; }
@media (max-width: 800px) { .workspace { grid-template-columns: 1fr; } .extension { grid-template-columns: 1fr; } }
</style>
