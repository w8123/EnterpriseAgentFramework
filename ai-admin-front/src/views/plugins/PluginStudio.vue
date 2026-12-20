<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { ArrowLeft, Download, FolderOpened, Plus, VideoPlay } from '@element-plus/icons-vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformGlobalPermissionGrant, PLATFORM_PERMISSION_ADMIN, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { checkPluginDraft, debugPluginDraft, listPluginReleases, readPluginRelease, submitPluginDraft,
  type PluginManifest, type PluginDebugResult, type PluginRelease } from '@/api/plugins'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassPage, LiquidGlassCard, LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { labels, pluginError } from './extensions'
import { downloadSource, parseEditorDocument, pluginFile, starterPackage } from './studioPackage'

const router = useRouter()
const route = useRoute()
const has = (permission: string) => hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, permission)
const canDevelop = computed(() => has(PLATFORM_PERMISSION_ADMIN) || (has(PLATFORM_PERMISSION_READ) && has(PLATFORM_PERMISSION_WRITE)))
const source = ref(starterPackage())
const baseline = ref(source.value)
const dirty = computed(() => baseline.value !== source.value)
const doc = computed(() => parseEditorDocument(source.value))
const tools = computed(() => doc.value?.contributes.filter(x => x.kind === 'tool' && typeof x.content.code === 'string') ?? [])
const toolId = ref('')
const tool = computed(() => tools.value.find(item => item.id === toolId.value) ?? tools.value[0])
const checked = shallowRef<PluginManifest>()
const submitted = shallowRef<PluginRelease>()
const result = shallowRef<PluginDebugResult>()
const reviewed = ref(false)
const confirming = ref(false)
const editor = ref<'script' | 'json'>('script')
const inputs = ref('')
const error = ref('')
const busy = ref('')
const filePicker = ref<HTMLInputElement>()
let generation = 0

function resetResult() {
  result.value = undefined
  error.value = ''
}
function useExample() {
  inputs.value = JSON.stringify(tool.value?.content.example ?? {}, null, 2)
  resetResult()
}
watch(() => JSON.stringify([tool.value?.id, tool.value?.content.example]), useExample, { immediate: true, flush: 'sync' })
watch(inputs, resetResult, { flush: 'sync' })
watch(toolId, () => { reviewed.value = false; useExample() }, { flush: 'sync' })
watch(source, () => {
  generation++
  busy.value = ''
  reviewed.value = confirming.value = false
  checked.value = submitted.value = undefined
  resetResult()
}, { flush: 'sync' })

function load(text: string, mode: 'script' | 'json') {
  source.value = baseline.value = text
  toolId.value = ''
  editor.value = tools.value.length ? mode : 'json'
  reviewed.value = confirming.value = false
  checked.value = submitted.value = undefined
  useExample()
}

function edit(field: 'id' | 'name' | 'version' | 'description' | 'code', value: string) {
  if (!doc.value || busy.value) return
  const copy = JSON.parse(source.value)
  if (field === 'code') {
    if (!tool.value) return
    copy.contributes[doc.value.contributes.indexOf(tool.value)].content.code = value
  } else copy[field] = value
  source.value = JSON.stringify(copy, null, 2) + '\n'
}

async function run(name: string, task: (seq: number) => Promise<void>) {
  if (busy.value) return
  const seq = ++generation
  busy.value = name
  error.value = ''
  try { await task(seq) }
  catch (e) { if (seq === generation) error.value = pluginError(e) }
  finally { if (seq === generation) busy.value = '' }
}
async function check(seq: number) {
  if (checked.value) return checked.value
  const { data } = await checkPluginDraft(pluginFile(source.value))
  if (seq !== generation) return
  checked.value = data
  return data
}
function verify(pack = false) {
  void run('check', async seq => {
    const manifest = await check(seq)
    if (manifest && pack) {
      downloadSource(source.value, manifest.id + '-' + manifest.version + '.plugin.json')
      baseline.value = source.value
    }
  })
}
function debug() {
  if (!reviewed.value || !canDevelop.value || !tool.value) return
  const id = tool.value.id
  const args = inputs.value
  result.value = undefined
  void run('test', async seq => {
    const manifest = await check(seq)
    if (!manifest || !reviewed.value || !canDevelop.value || args !== inputs.value || tool.value?.id !== id) return
    const { data } = await debugPluginDraft(pluginFile(source.value), manifest.sha256, id, args)
    if (seq === generation && args === inputs.value && tool.value?.id === id) result.value = data
  })
}
function prepare() {
  if (!canDevelop.value || submitted.value) return
  void run('check', async seq => { if (await check(seq)) confirming.value = true })
}
function submit() {
  if (!canDevelop.value || !checked.value || !confirming.value || submitted.value) return
  const hash = checked.value.sha256
  void run('submit', async seq => {
    const { data } = await submitPluginDraft(pluginFile(source.value), hash)
    if (seq !== generation) return
    submitted.value = data
    baseline.value = source.value
    confirming.value = false
  })
}

function confirmLeave() {
  if (busy.value) return false
  if (!dirty.value) return true
  return ElMessageBox.confirm('未下载或提交的修改会丢失。', '放弃当前草稿？',
    { confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning' }).then(() => true, () => false)
}
onBeforeRouteLeave(confirmLeave)
onBeforeRouteUpdate(confirmLeave)
function beforeUnload(event: BeforeUnloadEvent) {
  if (dirty.value) { event.preventDefault(); event.returnValue = '' }
}
onMounted(() => window.addEventListener('beforeunload', beforeUnload))
onBeforeUnmount(() => { generation++; window.removeEventListener('beforeunload', beforeUnload) })
async function create() {
  const seq = generation
  if (await confirmLeave() && seq === generation) load(starterPackage(), 'script')
}
async function open(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const seq = generation
  if (!file || !await confirmLeave() || seq !== generation) return
  void run('open', async key => {
    if (file.size > 1024 * 1024) throw Error('插件包不能超过 1 MiB')
    let value: string
    try { value = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(await file.arrayBuffer()) }
    catch { throw Error('无法读取文件，请选择 UTF-8 编码的插件 JSON') }
    if (key === generation) load(value, 'json')
  })
}
watch([platformSessionId, () => route.fullPath], () => {
  generation++
  busy.value = ''
  load(starterPackage(), 'script')
  const revision = route.query.from
  if (typeof revision !== 'string' || !revision) return
  void run('open', async seq => {
    const { data } = await listPluginReleases()
    if (seq !== generation) return
    const entry = data.items.find(item => item.revision === revision)
    if (!entry) throw Error('发布记录已更新或不可见，请返回企业发布重新选择')
    const reply = await readPluginRelease(entry)
    if (seq === generation) load(reply.data.source, 'json')
  })
}, { immediate: true, flush: 'sync' })
</script>

<template>
  <LiquidGlassPage class="studio" scrollable density="compact">
    <PageHeader title="插件开发工作台" domain="tool" variant="overview" presentation="plain" action-presentation="inline"
      description="从运费示例开始，或打开已有插件。校验与调试不会改变已安装版本。">
      <template #actions>
        <LiquidGlassButton source="wallpaper" :icon="ArrowLeft" :disabled="!!busy" @click="router.push('/plugins')">插件中心</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" :icon="FolderOpened" :disabled="!!busy" @click="filePicker?.click()">打开文件</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" :icon="Plus" :disabled="!!busy" @click="create">新建插件</LiquidGlassButton>
        <input ref="filePicker" hidden type="file" aria-label="打开插件文件" accept=".json,application/json" @change="open" />
      </template>
    </PageHeader>

    <div class="panes">
      <LiquidGlassCard source="wallpaper" class="edit-pane">
        <header>
          <div class="line"><strong>插件草稿</strong><small v-if="dirty" class="changed">有未保存修改</small></div>
          <el-segmented v-model="editor" aria-label="编辑视图" :disabled="!!busy" :options="[
            { label: '计算代码', value: 'script', disabled: !tools.length }, { label: '完整清单', value: 'json' }]" />
        </header>
        <template v-if="editor === 'script' && doc && tool">
          <div class="fields">
            <label>插件名称<LiquidGlassInput aria-label="插件名称" :model-value="doc.name" :disabled="!!busy" @update:model-value="edit('name', $event)" /></label>
            <label>插件标识<LiquidGlassInput aria-label="插件标识" :model-value="doc.id" :disabled="!!busy" @update:model-value="edit('id', $event)" /></label>
            <label>版本<LiquidGlassInput aria-label="版本" :model-value="doc.version" :disabled="!!busy" @update:model-value="edit('version', $event)" /></label>
          </div>
          <label>说明<LiquidGlassInput aria-label="插件说明" :model-value="doc.description" :disabled="!!busy" @update:model-value="edit('description', $event)" /></label>
          <div class="editor">
            <header><strong>{{ tool.title }}</strong><code>JavaScript · main(inputs)</code></header>
            <LiquidGlassInput class="mono" type="textarea" :rows="10" :model-value="String(tool.content.code)"
              :disabled="!!busy" spellcheck="false" aria-label="JavaScript 代码" @update:model-value="edit('code', $event)" />
          </div>
        </template>
        <template v-else>
          <LiquidGlassInput class="mono" v-model="source" :disabled="!!busy" type="textarea" :rows="19" aria-label="完整清单" spellcheck="false" />
          <small>编辑 contributes 可增加扩展、修改参数声明和调整引用。校验会检查整个插件包。</small>
        </template>
        <div v-if="doc" class="inventory">
          <strong>扩展项 · {{ doc.contributes.length }}</strong>
          <div class="line"><span v-for="(ext, i) in doc.contributes" :key="i">{{ labels[ext.kind] || ext.kind }} · {{ ext.title }}</span></div>
        </div>
        <footer>
          <LiquidGlassButton :disabled="!!busy" @click="downloadSource(source, 'draft.plugin.json'); baseline = source">保存草稿到本机</LiquidGlassButton>
          <LiquidGlassButton :disabled="!!busy" :loading="busy === 'check'" @click="verify()">校验插件</LiquidGlassButton>
          <LiquidGlassButton :icon="Download" :disabled="!!busy" @click="verify(true)">校验并打包</LiquidGlassButton>
        </footer>
      </LiquidGlassCard>

      <div class="side">
        <LiquidGlassCard source="wallpaper" class="debug-pane">
          <header><strong>工具调试</strong><small>独立进程 · 限时 1 秒</small></header>
          <template v-if="tool">
            <LiquidGlassSelect v-if="tools.length > 1" :model-value="tool.id" aria-label="选择计算工具" :disabled="!!busy"
              @update:model-value="toolId = $event">
              <el-option v-for="item in tools" :key="item.id" :label="item.title" :value="item.id" />
            </LiquidGlassSelect>
            <header><span>测试参数</span><button type="button" :disabled="!!busy" @click="useExample">还原示例</button></header>
            <LiquidGlassInput v-model="inputs" class="mono" type="textarea" :rows="5" :disabled="!!busy" spellcheck="false" aria-label="测试参数" />
            <template v-if="canDevelop">
              <el-checkbox v-model="reviewed" :disabled="!!busy">已检查代码，仅用模拟数据调试</el-checkbox>
              <LiquidGlassButton type="primary" :icon="VideoPlay" :disabled="!!busy || !reviewed" :loading="busy === 'test'" @click="debug">
                运行测试
              </LiquidGlassButton>
            </template>
            <div v-if="result" class="result" role="status">
              <header><strong>返回值</strong><small>耗时 {{ result.elapsedMs }} ms · 含进程启动</small></header>
              <output>{{ JSON.stringify(result.result) }}</output>
              <pre v-if="result.logs.length">{{ result.logs.join('\n') }}</pre>
            </div>
            <small v-else>工具应返回仅含 result 的对象，值类型为 {{ tool.content.output }}。</small>
          </template>
          <p v-else>当前清单中没有可调试的计算工具，仍可校验并打包其他扩展。</p>
        </LiquidGlassCard>

        <LiquidGlassCard source="wallpaper" class="release-pane">
          <header><strong>企业发布</strong><small :class="{ valid: checked }">{{ checked ? '校验通过' : '待校验' }}</small></header>
          <code v-if="checked" class="hash">SHA-256 {{ checked.sha256 }}</code>
          <p v-if="submitted" role="status">{{ submitted.name }} v{{ submitted.version }} 已提交，等待管理员审核。</p>
          <p v-else-if="!canDevelop">当前账号可编辑、校验和打包。调试与提交需要全局平台写入权限。</p>
          <p v-else>管理员审核后可在企业内下载或安装。发布不会自动启用插件。</p>
          <div class="line">
            <LiquidGlassButton v-if="canDevelop && !submitted" :disabled="!!busy" @click="prepare">提交审核</LiquidGlassButton>
            <LiquidGlassButton :disabled="!!busy" @click="router.push({ name: 'PluginCenter', query: { tab: 'releases' } })">查看发布记录</LiquidGlassButton>
          </div>
          <p v-if="error && !confirming" class="error" role="alert">{{ error }}</p>
        </LiquidGlassCard>
      </div>
    </div>
    <AppDialog v-if="checked && confirming" :model-value="true" title="提交企业审核" width="min(560px, 95vw)"
      :close-on-click-modal="false" @update:model-value="confirming = false">
      <strong>{{ checked.name }} · {{ checked.id }} @ {{ checked.version }}</strong>
      <p>本次提交包含 {{ checked.extensions.length }} 个扩展项和完整原文。请确认已移除密钥、个人信息和业务数据。</p>
      <code class="hash">SHA-256 {{ checked.sha256 }}</code>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <template #footer>
        <LiquidGlassButton :disabled="!!busy" @click="confirming = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="busy === 'submit'" :disabled="!!busy" @click="submit">确认提交</LiquidGlassButton>
      </template>
    </AppDialog>
  </LiquidGlassPage>
</template>

<style scoped>
.panes { display: grid; grid-template-columns: minmax(0, 1.7fr) minmax(320px, 1fr); gap: 18px; align-items: start; }
.side, .edit-pane, .debug-pane, .release-pane, .editor, .inventory, .result { display: grid; gap: 12px; min-width: 0; }
.side { gap: 16px; }
header, footer, .line { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
header { justify-content: space-between; }
header strong { font-size: 16px; }
footer { padding-top: 12px; border-top: 1px solid var(--border-divider); }
.fields { display: grid; grid-template-columns: 1fr 1.25fr minmax(90px, .56fr); gap: 12px; }
.edit-pane label { display: grid; min-width: 0; font-size: 13px; gap: 6px; }
.mono :deep(textarea), pre, code, output { font-family: Consolas, 'SFMono-Regular', monospace; line-height: 1.65; font-size: 13px; }
.mono :deep(textarea) { tab-size: 2; }
small, code, p { color: var(--text-secondary); font-size: 13px; line-height: 1.65; }
p, pre { margin: 0; }
.hash, .result, .inventory, .editor, p { overflow-wrap: anywhere; }
.result { border-left: 3px solid var(--status-success); background: var(--surface-hover); padding: 12px 16px; border-radius: var(--radius-md); gap: 6px; }
.result pre { white-space: pre-wrap; max-height: 180px; overflow-y: auto; }
output { font-size: 25px; font-weight: 600; color: var(--brand-on-surface); }
.inventory span { font-size: 12px; padding: 5px 8px; background: var(--surface-hover); border-radius: var(--radius-sm); }
.debug-pane header button { color: var(--brand-on-surface); cursor: pointer; border: 0; padding: 0; background: transparent; font: inherit; font-size: 13px; }
.changed { color: var(--status-warning); }
.error { color: var(--status-danger); }
.valid { color: var(--status-success); }
@media (max-width: 1000px) { .panes { grid-template-columns: minmax(0, 1fr); } }
@media (max-width: 650px) { .fields { grid-template-columns: minmax(0, 1fr); } }
</style>
