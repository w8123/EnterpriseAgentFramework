<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { platformSessionId } from '@/auth/platformSession'
import { decidePluginRelease, listPluginReleases, readPluginRelease,
  type PluginRelease, type ReleaseCatalog, type ReleaseAction } from '@/api/plugins'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassEmptyState } from '@/components/common/liquid-glass'
import AppDialog from '@/components/common/AppDialog.vue'
import { downloadSource, parseEditorDocument, pluginFile } from './studioPackage'
import { labels, pluginError } from './extensions'

const props = defineProps<{ disabled: boolean }>()
const emit = defineEmits<{ install: [file: File] }>()
const router = useRouter()
const status = { PENDING: '待审核', PUBLISHED: '已发布', REJECTED: '已退回', WITHDRAWN: '已下架' }
const actionNames = { PUBLISH: '确认发布', REJECT: '确认退回', WITHDRAW: '确认下架' }
const catalog = shallowRef<ReleaseCatalog>()
const selected = shallowRef<PluginRelease>()
const source = ref('')
const doc = computed(() => parseEditorDocument(source.value))
const reviewed = ref(false)
const note = ref('')
const action = ref<ReleaseAction>()
const query = ref('')
const busy = ref(false)
const error = ref('')
const message = ref('')
const locked = computed(() => props.disabled || busy.value)
const items = computed(() => catalog.value?.items.filter(item =>
  [item.id, item.name, item.version, status[item.status]].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())) ?? [])
let generation = 0

function reset() {
  selected.value = undefined
  source.value = note.value = error.value = ''
  reviewed.value = false
  action.value = undefined
}
async function run(task: (seq: number) => Promise<void>) {
  if (locked.value) return
  const seq = ++generation
  message.value = error.value = ''
  busy.value = true
  try { await task(seq) }
  catch (e) { if (seq === generation) error.value = pluginError(e) }
  finally { if (seq === generation) busy.value = false }
}
function refresh() {
  void run(async seq => {
    const { data } = await listPluginReleases()
    if (seq === generation) catalog.value = data
  })
}
watch(platformSessionId, () => {
  generation++
  busy.value = false
  query.value = message.value = ''
  catalog.value = undefined
  reset()
  refresh()
}, { flush: 'sync', immediate: true })
// Direct navigation can mount this tab while the parent still loads installed plugins.
watch(() => props.disabled, disabled => {
  if (!disabled && !catalog.value && !error.value) refresh()
})
onBeforeUnmount(() => { generation++ })

function view(item: PluginRelease) {
  void run(async seq => {
    const { data } = await readPluginRelease(item)
    if (seq !== generation) return
    const pkg = parseEditorDocument(data.source)
    if (pkg?.id !== item.id || pkg.version !== item.version) throw Error('发布记录已变更，请刷新列表')
    selected.value = item
    source.value = data.source
  })
}
function install() {
  const item = selected.value
  if (!catalog.value?.canManage || item?.status !== 'PUBLISHED' || locked.value) return
  void run(async seq => {
    const { data } = await readPluginRelease(item)
    if (seq !== generation || data.source !== source.value) throw Error('内容已变化，请重新核对')
    const file = pluginFile(data.source)
    reset()
    emit('install', file)
  })
}
function decide() {
  const item = selected.value
  const operation = action.value
  if (!catalog.value?.canManage || !item || !operation || locked.value ||
      (operation === 'PUBLISH' ? !reviewed.value : !note.value.trim())) return
  void run(async seq => {
    const { data } = await decidePluginRelease(item, operation, reviewed.value, note.value.trim())
    if (seq !== generation || !catalog.value) return
    catalog.value = { ...catalog.value, items: [data, ...catalog.value.items.filter(row => row.revision !== item.revision)] }
    reset()
    message.value = data.name + ' v' + data.version + ' ' + status[data.status] +
      (operation === 'PUBLISH' ? '。安装和启用须单独操作。' : '')
  })
}
</script>

<template>
  <LiquidGlassCard source="wallpaper" class="desk">
    <header>
      <div><strong>企业发布</strong><p>已发布的版本供企业内使用，待审核和退回记录仅作者与管理员可见。</p></div>
      <div class="actions">
        <LiquidGlassInput v-model="query" clearable placeholder="搜索名称、标识或状态" aria-label="搜索企业发布" />
        <LiquidGlassButton :loading="busy" :disabled="locked" @click="refresh">刷新记录</LiquidGlassButton>
      </div>
    </header>
    <p v-if="message" role="status">{{ message }}</p>
    <p v-if="error && !selected" role="alert">{{ error }}</p>
    <LiquidGlassEmptyState v-if="catalog && !busy && !error && !items.length" :title="query ? '没有符合条件的版本' : '暂无发布记录'"
      :description="query ? '换一个关键词搜索。' : '在开发工作台提交插件后，可在这里查看审核进度。'" />
    <article v-for="item in items" :key="item.revision">
      <div>
        <strong>{{ item.name }} · v{{ item.version }}</strong>
        <p>{{ item.id }} · 提交人 #{{ item.authorId }} · {{ new Date(item.updatedAt).toLocaleString() }}</p>
        <p v-if="item.note">审核说明 · {{ item.note }}</p>
      </div>
      <el-tag :type="item.status === 'PENDING' ? 'warning' : item.status === 'PUBLISHED' ? 'success' : 'info'">{{ status[item.status] }}</el-tag>
      <LiquidGlassButton :disabled="locked" @click="view(item)">{{ catalog?.canManage && item.status === 'PENDING' ? '审核版本' : '查看版本' }}</LiquidGlassButton>
    </article>

    <AppDialog v-if="selected" :model-value="true" :title="selected.name + ' · ' + status[selected.status]" width="min(830px, 94vw)"
      :close-on-click-modal="false" @update:model-value="!busy && reset()">
      <section class="review">
        <strong>{{ selected.id }} @ {{ selected.version }}</strong>
        <code>SHA-256 {{ selected.sha256 }}</code>
        <p>{{ doc?.description }}</p>
        <div class="actions"><el-tag v-for="ext in doc?.contributes" :key="ext.id" type="info">{{ labels[ext.kind] }} · {{ ext.title }}</el-tag></div>
        <pre aria-label="提交原文">{{ source }}</pre>
        <div class="actions">
          <LiquidGlassButton :disabled="locked" @click="downloadSource(source, selected.id + '-' + selected.version + '.plugin.json')">下载插件包</LiquidGlassButton>
          <LiquidGlassButton v-if="catalog?.canDevelop" :disabled="locked"
            @click="router.push({ name: 'PluginStudio', query: { from: selected.revision } })">在工作台打开</LiquidGlassButton>
        </div>
        <template v-if="action === 'PUBLISH'">
          <p>发布后全局平台读者可以下载本版本。已安装插件保持原状。</p>
          <el-checkbox v-model="reviewed" :disabled="locked">已核对原文、代码和来源，同意在企业内发布</el-checkbox>
        </template>
        <template v-else-if="action">
          <p v-if="action === 'WITHDRAW'">下架将关闭企业目录下载，已安装版本和已导出的文件仍可使用。需要停止执行时请另行停用。</p>
          <LiquidGlassInput v-model="note" :disabled="locked" maxlength="240" aria-label="审核说明" placeholder="填写原因，最多 240 字" />
        </template>
        <p v-if="error" role="alert">{{ error }}</p>
      </section>
      <template #footer>
        <template v-if="action">
          <LiquidGlassButton :disabled="locked" @click="action = undefined; reviewed = false; note = ''">取消</LiquidGlassButton>
          <LiquidGlassButton type="primary" :loading="busy" :disabled="locked || (action === 'PUBLISH' ? !reviewed : !note.trim())"
            @click="decide">{{ actionNames[action] }}</LiquidGlassButton>
        </template>
        <template v-else>
          <LiquidGlassButton :disabled="locked" @click="reset">关闭</LiquidGlassButton>
          <template v-if="catalog?.canManage && selected.status === 'PENDING'">
            <LiquidGlassButton :disabled="locked" @click="action = 'REJECT'">退回修改</LiquidGlassButton>
            <LiquidGlassButton :disabled="locked" type="primary" @click="action = 'PUBLISH'">发布到企业</LiquidGlassButton>
          </template>
          <template v-else-if="catalog?.canManage && selected.status === 'PUBLISHED'">
            <LiquidGlassButton :disabled="locked" @click="action = 'WITHDRAW'">下架</LiquidGlassButton>
            <LiquidGlassButton :disabled="locked" type="primary" @click="install">检查并安装</LiquidGlassButton>
          </template>
        </template>
      </template>
    </AppDialog>
  </LiquidGlassCard>
</template>

<style scoped>
.desk, .review { display: grid; gap: 16px; padding: 18px; overflow-wrap: anywhere; }
.review { padding: 0; gap: 12px; }
header, .actions { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
header { justify-content: space-between; }
header .actions { display: grid; grid-template-columns: minmax(0, 240px) auto; max-width: 100%; }
header .actions > :first-child { min-width: 0; }
article { display: grid; grid-template-columns: minmax(0, 1fr) auto auto; align-items: center; gap: 18px; border-top: 1px solid var(--border-divider); padding-top: 16px; }
p, code { margin: 0; color: var(--text-secondary); font-size: 13px; line-height: 1.6; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 32vh; overflow-y: auto; padding: 14px; margin: 0; font-size: 13px;
  line-height: 1.6; border-radius: var(--radius-md); background: var(--surface-hover); }
[role=status] { color: var(--status-success); }
[role=alert] { color: var(--status-danger); }
@media (max-width: 660px) { article { grid-template-columns: minmax(0, 1fr) auto; } article > div { grid-column: 1 / -1; } }
</style>
