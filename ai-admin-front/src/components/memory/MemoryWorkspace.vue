<template>
  <LiquidGlassCard class="memory-workspace" :class="{ compact, collapsed: !compact && folded }" :source="props.source">
    <component
      :is="compact ? AppDrawer : 'aside'" v-if="compact || !folded"
      v-bind="compact ? { title: '记忆空间', modelValue: groupNavigationOpen, direction: 'ltr', size: 'min(330px, 90vw)' } : {}"
      class="memory-tree" :inert="saving || erasing" @update:model-value="groupNavigationOpen = $event"
    >
      <div v-if="!compact" class="tree-head">
        记忆空间
        <button type="button" class="icon-button" aria-label="收起记忆目录" title="收起记忆目录" @click="folded = true">
          <el-icon><Fold /></el-icon>
        </button>
      </div>
      <MemoryDirectory
        :tree="tree" :scope="selection.scope" :group-id="selection.groupId" :system-scoped="systemScoped" :adding="adding"
        @select="select" @create="createIn" @new-group="openGroupCreate" @edit="openGroupEdit"
        @remove="removeGroup" @trigger="rememberGroupTrigger" @add-project="addProject"
      />
    </component>
    <section class="memory-main" aria-label="记忆内容" :inert="saving || erasing">
      <div v-if="systemScoped || isMobile" class="memory-tools">
        <MemoryStatus v-if="api.controls" :state="controls" />
        <div class="actions">
          <LiquidGlassButton v-if="api.controls" source="backdrop" :icon="Setting" @click="controls?.openSettings()">记忆设置</LiquidGlassButton>
          <LiquidGlassButton v-if="canCreate" source="backdrop" type="primary" :icon="Plus" @click="openCreate()">新增记忆</LiquidGlassButton>
        </div>
      </div>
      <header class="memory-head">
        <div class="heading">
          <button
            v-if="compact || folded" ref="groupNavigationToggle" type="button" class="icon-button" aria-label="切换记忆分组"
            title="展开记忆目录" :aria-expanded="groupNavigationOpen" @click="compact ? groupNavigationOpen = true : folded = false"
          ><el-icon><Expand /></el-icon><span v-if="compact">目录</span></button>
          <h2 :title="selectionTitle">{{ selectionTitle }}</h2><span class="count">{{ page.total }} 条</span>
        </div>
        <form v-if="!compact || page.items.length || searchedKeyword" class="memory-search" role="search" aria-label="搜索记忆" @submit.prevent="loadMemories()">
          <LiquidGlassInput v-model="keyword" source="backdrop" clearable placeholder="搜索记忆的标题或内容" aria-label="搜索记忆" @clear="clearSearch">
            <template #prefix>
              <button type="submit" class="icon-button" aria-label="搜索" title="搜索"><el-icon><Search /></el-icon></button>
            </template>
          </LiquidGlassInput>
        </form>
      </header>
      <MemoryWorkspaceControls v-if="api.controls" ref="controls" :api="api.controls" @changed="emit('settingsChanged'); reload()" @count="extraCount = $event" />
      <div v-if="error && (page.items.length || !loadError)" class="memory-error" role="alert">{{ error }}</div>
      <div v-loading="loading" class="memory-list" :class="{ empty: !page.items.length }" :aria-busy="loading">
        <article v-for="{ item, note, excerpt } in entries" :key="item.id" class="memory-row">
          <div class="entry-icon" :class="{ note }"><el-icon><component :is="note ? Document : CollectionTag" /></el-icon></div>
          <div class="entry">
            <button type="button" class="read-entry" @click="read(item)">
              <strong v-if="item.title">{{ item.title }}</strong>
              <span :class="{ untitled: !item.title }">{{ excerpt }}</span>
            </button>
            <div class="metadata">
              <span>{{ placeLabel(item) }}</span>
              <span class="usage">{{ proactive(item) ? '主动参考' : '按需查找' }}</span>
              <span>{{ sourceLabel(item) }}</span>
              <time v-if="item.updatedAt" :datetime="item.updatedAt">{{ formatTime(item.updatedAt) }}</time>
              <span v-if="item.expiresAt">有效至 {{ formatTime(item.expiresAt) }}</span>
            </div>
          </div>
          <div class="row-actions">
            <button type="button" class="icon-button edit" title="编辑" aria-label="编辑" @click="openEdit(item)"><el-icon><EditPen /></el-icon><span>编辑</span></button>
            <button type="button" class="icon-button remove" title="删除" aria-label="删除" @click="forget(item)"><el-icon><Delete /></el-icon></button>
          </div>
        </article>
        <LiquidGlassEmptyState v-if="!loading && !page.items.length && loadError" compact :icon="Warning" title="记忆暂时无法加载" :description="loadError">
          <LiquidGlassButton source="backdrop" :icon="RefreshRight" @click="reload">重新加载</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState v-else-if="!loading && !page.items.length && searchedKeyword" compact :icon="Search" title="没有找到相关记忆" :description="`没有与「${searchedKeyword}」匹配的内容，试试其他关键词。`">
          <LiquidGlassButton source="backdrop" @click="clearSearch">清除搜索</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <div v-else-if="!loading && !page.items.length" class="memory-start">
          <div class="start-icon"><el-icon><EditPen /></el-icon></div>
          <h3>{{ selectedGroup ? `在「${selectedGroup.name}」记下第一条` : selection.scope === 'project' ? '为项目添加记忆' : '从一条记忆开始' }}</h3>
          <p>{{ selectionHint }}</p>
          <template v-if="!editorVisible && selection.scope !== 'project' && quickTarget">
            <div class="quick">
              <textarea v-model="draft.content" maxlength="16000" rows="3" aria-label="第一条记忆" :disabled="saving" :placeholder="draft.kind === 'PREFERENCE' ? '例如，汇报工作时先给结论，再列三条依据。' : '例如，在这个项目里，「一仓」指杭州一号仓。'" />
              <div class="quick-actions">
                <LiquidGlassSelect v-model="draft.target" source="backdrop" aria-label="保存位置" @change="changeQuickTarget">
                  <el-option v-for="option in quickOptions" :key="option.value" :value="option.value" :label="option.label" />
                </LiquidGlassSelect>
                <LiquidGlassSelect v-model="draft.usage" source="backdrop" aria-label="使用方式">
                  <el-option value="PREFERENCE" label="主动参考" /><el-option value="NOTE" label="按需查找" />
                </LiquidGlassSelect>
                <LiquidGlassButton source="backdrop" type="primary" :loading="saving" @click="submitQuick">{{ draft.content.trim() ? '保存记忆' : '新增第一条记忆' }}</LiquidGlassButton>
              </div>
              <div class="quick-more">
                <button type="button" @click="expandDraft"><el-icon><EditPen /></el-icon> 完整编辑 · 标题与有效期{{ draft.kind === 'NOTE' ? ' · Markdown' : '' }}</button>
                <small>{{ draft.content.length }} / 16000</small>
              </div>
            </div>
            <div v-if="!draft.content" class="examples">
              试试这些例子
              <button v-for="example in examples" :key="example.label" type="button" @click="fillExample(example)">{{ example.label }}</button>
            </div>
          </template>
          <LiquidGlassSelect v-if="selection.scope === 'project' && tree.addableProjects.length" model-value="" source="backdrop" aria-label="选择要添加的项目" placeholder="＋ 添加项目记忆" :disabled="adding" @change="addProject">
            <el-option v-for="project in tree.addableProjects" :key="project.projectCode" :value="project.projectCode" :label="project.name" />
          </LiquidGlassSelect>
        </div>
      </div>
      <nav v-if="page.total > sizes[0]" class="actions pagination" aria-label="记忆分页">
        <span>共 {{ page.total }} 条</span>
        <LiquidGlassSelect v-model="pageSize" source="backdrop" size="small" aria-label="每页条数" @change="loadMemories()">
          <el-option v-for="size in sizes" :key="size" :value="size" :label="`${size} 条/页`" />
        </LiquidGlassSelect>
        <button type="button" class="icon-button prev" :disabled="loading || !page.offset" aria-label="上一页" @click="loadMemories(page.offset - page.limit)"><el-icon><ArrowLeft /></el-icon><span>上一页</span></button>
        <span>{{ Math.floor(page.offset / page.limit) + 1 }} / {{ Math.ceil(page.total / page.limit) }}</span>
        <button type="button" class="icon-button next" :disabled="loading || page.offset + page.limit >= page.total" aria-label="下一页" @click="loadMemories(page.offset + page.limit)"><span>下一页</span><el-icon><ArrowRight /></el-icon></button>
      </nav>
      <footer class="memory-foot">
        <span class="privacy"><el-icon><Lock /></el-icon>记忆用于个性化 AI 回答，请勿存入密码或密钥。</span>
        <span class="actions">
          <LiquidGlassButton v-if="api.exportJson" source="backdrop" link :icon="Download" @click="downloadExport">导出</LiquidGlassButton>
          <LiquidGlassButton v-if="canErase" source="backdrop" link type="danger" :icon="Delete" :loading="erasing" @click="eraseAll">{{ props.systemScoped ? '清空本系统记忆' : '清空全部' }}</LiquidGlassButton>
        </span>
      </footer>
    </section>
    <MemoryNoteReader v-model="readerVisible" :item="selectedNote" :location="selectedNote && placeLabel(selectedNote)" :source="selectedNote && sourceLabel(selectedNote)" @edit="openEdit" />
    <AppDialog v-model="editorVisible" destroy-on-close :title="editorTitle" width="min(680px, 94vw)" :show-close="!saving" :close-on-press-escape="!saving" :close-on-click-modal="false">
      <el-form label-position="top" :disabled="saving">
        <div class="editor-grid">
          <el-form-item label="放在哪里" required>
            <LiquidGlassSelect v-model="form.groupId" source="backdrop" placeholder="选择分组" aria-label="记忆分组" @change="changeTarget">
              <el-option-group v-for="entry in destinations" :key="entry.layer.scope" :label="entry.layer.name">
                <el-option v-for="option in entry.options" :key="option.value" :label="option.label" :value="option.value" />
              </el-option-group>
            </LiquidGlassSelect>
          </el-form-item>
          <el-form-item label="使用方式">
            <el-radio-group v-model="usage">
              <el-radio value="PREFERENCE">主动参考</el-radio>
              <el-radio value="NOTE">按需查找</el-radio>
            </el-radio-group>
          </el-form-item>
        </div>
        <el-form-item label="标题（可选）"><el-input v-model="form.title" maxlength="256" placeholder="简短描述这条记忆" /></el-form-item>
        <el-form-item label="内容" required>
          <MemoryNoteEditor v-if="noteMode" v-model="form.content" :disabled="saving" />
          <el-input v-else v-model="form.content" type="textarea" :rows="5" maxlength="16000" show-word-limit placeholder="记下偏好或习惯，请勿存入密码或密钥" />
        </el-form-item>
        <el-form-item label="有效至（留空为长期）"><el-input v-model="expiresAt" type="datetime-local" /></el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton source="backdrop" :disabled="saving" @click="editorVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton source="backdrop" type="primary" :loading="saving" @click="save">保存</LiquidGlassButton>
      </template>
    </AppDialog>

    <AppDialog v-model="groupVisible" :title="groupForm.id ? '编辑分组' : `在「${groupForm.layerName}」下新建分组`" width="min(460px, 94vw)" @closed="restoreGroupFocus">
      <el-form label-position="top">
        <el-form-item label="分组名" required><el-input v-model="groupForm.name" maxlength="64" placeholder="例如：常用仓库、报表习惯" /></el-form-item>
        <el-form-item label="新建记忆的初始用途（不改变已有内容）">
          <el-radio-group v-model="groupForm.kind">
            <el-radio value="PREFERENCE">主动参考（适合偏好、习惯）</el-radio>
            <el-radio value="NOTE">按需查找（适合笔记、资料）</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton source="backdrop" @click="groupVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton source="backdrop" type="primary" :loading="saving" @click="saveGroup">保存</LiquidGlassButton>
      </template>
    </AppDialog>
  </LiquidGlassCard>
</template>

<script setup lang="ts">
import MemoryWorkspaceControls from './MemoryWorkspaceControls.vue'
import MemoryStatus from './MemoryStatus.vue'
import MemoryNoteEditor from './MemoryNoteEditor.vue'
import MemoryNoteReader from './MemoryNoteReader.vue'
import MemoryDirectory from './MemoryDirectory.vue'
import { memoryNoteSummary } from './memoryMarkdown'
import { localMinute } from './memoryTime'
import { defaultGroup, visibleGroups } from './memoryDirectory'
import AppDrawer from '@/components/common/AppDrawer.vue'
import type { PersonalMemoryType } from '@/types/memory'
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, ArrowRight, CollectionTag, Delete, Document, Download, EditPen, Expand, Fold, Lock, Plus, RefreshRight, Search, Setting, Warning } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassEmptyState,
  LiquidGlassInput,
  LiquidGlassSelect,
  type LiquidGlassSource,
} from '@/components/common/liquid-glass'
import { useMobileShell } from '@/utils/mobileShell'
import type {
  PersonalMemory,
  PersonalMemoryApi,
  PersonalMemoryGroup,
  PersonalMemoryGroupKind,
  PersonalMemoryLayerView,
  PersonalMemoryPage,
  PersonalMemoryTree,
} from '@/types/memory'

const props = defineProps<{ api: PersonalMemoryApi; source?: LiquidGlassSource; systemScoped?: boolean }>()
const emit = defineEmits<{ (event: 'settingsChanged'): void; (event: 'changed', total: number): void }>()
const isMobile = useMobileShell()
const api = props.api
const narrow = window.matchMedia?.('(max-width: 900px)')
const smallScreen = ref(narrow?.matches ?? false)
const compact = computed(() => isMobile.value || smallScreen.value)
const folded = ref(false)
function resizeDirectory() {
  smallScreen.value = narrow?.matches ?? false
  groupNavigationOpen.value = false
}
const groupNavigationOpen = ref(false)
const groupNavigationToggle = shallowRef<HTMLButtonElement | null>(null)
const groupReturnFocus = shallowRef<HTMLButtonElement | null>(null)

const tree = reactive<PersonalMemoryTree>({ layers: [], addableProjects: [], total: 0 })
const sizes = [4, 10, 20, 50, 100]
const pageSize = ref(sizes[0])
const page = reactive<PersonalMemoryPage>({ items: [], total: 0, limit: pageSize.value, offset: 0 })
const selection = reactive<{ scope: string | null; groupId: number | null }>({ scope: null, groupId: null })
const keyword = ref('')
const searchedKeyword = ref('')
const initialBooting = ref(true)
const treeLoadingCount = ref(0)
const listLoadingCount = ref(0)
let treeReqSeq = 0
let listReqSeq = 0
let activeTreeLoadingSeq = 0
let activeListLoadingSeq = 0
const loading = computed(() => initialBooting.value || treeLoadingCount.value > 0 || listLoadingCount.value > 0)
const error = ref('')
const loadError = ref('')
const saving = ref(false)
const erasing = ref(false)
const adding = ref(false)
const editorVisible = ref(false)
const editingId = ref<number | null>(null)
const original = ref<PersonalMemory>()
const usage = ref<PersonalMemoryGroupKind>('NOTE')
const expiresAt = ref('')
const controls = ref<InstanceType<typeof MemoryWorkspaceControls>>()
const extraCount = ref(0)
const canErase = computed(() => api.controls && (tree.total || extraCount.value) && !selection.scope && !selection.groupId &&
  !keyword.value.trim() && !searchedKeyword.value && !loading.value && !loadError.value)
let groupRevision: string | undefined
let requestKey = ''
let lastPayload = ''
const form = reactive<{ groupId: number | string | null; title: string; content: string }>({ groupId: null, title: '', content: '' })
const groupVisible = ref(false)
const groupForm = reactive<{ id: number | null; projectCode: string | null; layerName: string; name: string; kind: PersonalMemoryGroupKind }>({
  id: null, projectCode: null, layerName: '', name: '', kind: 'NOTE',
})

const selectedLayer = computed(() => tree.layers.find(layer => layer.scope === selection.scope) || null)
const selectedGroup = computed(() => selectedLayer.value?.groups.find(group => group.id === selection.groupId))
const selectionTitle = computed(() => {
  if (selection.scope === 'project') return '项目记忆'
  if (selectedGroup.value) return `${selectedLayer.value?.name} / ${selectedGroup.value.name}`
  return selectedLayer.value?.name || (props.systemScoped ? '本系统记忆' : '全部记忆')
})
const selectionHint = computed(() => {
  if (selection.scope === 'project') return '选择项目后，记忆只供你在对应的项目中使用。'
  if (selectedLayer.value?.layer === 'PROJECT') return `仅在「${selectedLayer.value.name}」中使用。点击目录里的「＋」还可以创建偏好、笔记或自定义分组。`
  return '写下偏好或工作背景，也可以在对话里对助手说「记住……」。'
})
const canCreate = computed(() => !initialBooting.value && !saving.value && !erasing.value && !loadError.value &&
  (selection.scope === 'project' ? tree.layers.some(l => l.layer === 'PROJECT') : Boolean(page.total || searchedKeyword.value)))

async function guarded<T>(action: () => Promise<T>): Promise<T | undefined> {
  error.value = ''
  try {
    return await action()
  } catch (failure) {
    error.value = messageOf(failure)
    return undefined
  }
}

function messageOf(failure: unknown) {
  const response = (failure as { response?: { data?: { message?: string; reason?: string } } })?.response?.data
  if (response?.message) return response.message
  return failure instanceof Error && failure.message ? failure.message : '操作失败，请稍后重试'
}

async function loadTree(): Promise<'ok' | 'failed' | 'stale'> {
  const seq = ++treeReqSeq
  if (activeTreeLoadingSeq === 0) {
    treeLoadingCount.value += 1
  }
  activeTreeLoadingSeq = seq
  try {
    const data = await api.tree()
    if (seq !== treeReqSeq) return 'stale'
    error.value = ''
    loadError.value = ''
    Object.assign(tree, data)
    emit('changed', data.total)
    if (selection.scope === 'project' && !tree.addableProjects.length && !tree.layers.some(l => l.layer === 'PROJECT')) select(null, null, false)
    else if (selection.scope && selection.scope !== 'project' && !selectedLayer.value) select(null, null, false)
    else if (selection.groupId && (!selectedGroup.value ||
        selectedLayer.value && !visibleGroups(selectedLayer.value).includes(selectedGroup.value))) select(selection.scope, null, false)
    return 'ok'
  } catch (failure) {
    if (seq !== treeReqSeq) return 'stale'
    const msg = messageOf(failure)
    error.value = msg
    loadError.value = msg
    return 'failed'
  } finally {
    if (seq === activeTreeLoadingSeq) {
      activeTreeLoadingSeq = 0
      treeLoadingCount.value = Math.max(0, treeLoadingCount.value - 1)
    }
  }
}

async function loadMemories(offset = 0): Promise<void> {
  page.items = []
  page.total = 0
  const seq = ++listReqSeq
  const requestedScope = selection.scope
  const requestedGroupId = selection.groupId
  const query = keyword.value.trim()
  if (activeListLoadingSeq === 0) {
    listLoadingCount.value += 1
  }
  activeListLoadingSeq = seq
  initialBooting.value = false
  try {
    const data = await api.list({
      scope: requestedScope || undefined,
      groupId: requestedGroupId ?? undefined,
      keyword: query || undefined,
      limit: pageSize.value, offset: Math.max(0, offset),
    })
    if (seq !== listReqSeq) return
    error.value = ''
    if (offset && offset >= data.total) return loadMemories(Math.floor(Math.max(0, data.total - 1) / data.limit) * data.limit)
    Object.assign(page, data)
    searchedKeyword.value = query
    loadError.value = ''
  } catch (failure) {
    if (seq !== listReqSeq) return
    const msg = messageOf(failure)
    error.value = msg
    loadError.value = msg
  } finally {
    if (seq === activeListLoadingSeq) {
      activeListLoadingSeq = 0
      listLoadingCount.value = Math.max(0, listLoadingCount.value - 1)
    }
  }
}

async function reload() {
  const treeOutcome = await loadTree()
  if (treeOutcome !== 'ok') {
    if (treeOutcome === 'failed') {
      initialBooting.value = false
    }
    return
  }
  await loadMemories()
}

function clearSearch() {
  keyword.value = ''
  loadMemories()
}

function select(scope: string | null, groupId: number | null, load = true) {
  groupNavigationOpen.value = false
  selection.scope = scope
  selection.groupId = groupId
  if (load) loadMemories()
}

type Target = { value: number | string; label: string; kind: PersonalMemoryGroupKind }
const kinds: PersonalMemoryGroupKind[] = ['PREFERENCE', 'NOTE']
const allTargets = computed(() => tree.layers.map(layer => {
  const options: Target[] = layer.groups.map(group => ({
    value: group.id, label: `${layer.name} · ${group.name}`, kind: group.kind,
  }))
  // A deleted default is offered as an action. No group is created on open or cancel.
  for (const kind of kinds) {
    if (!defaultGroup(layer, kind)) options.push({
      value: `${layer.scope}/${kind}`, kind,
      label: `${layer.name} · ${kind === 'NOTE' ? '笔记' : '偏好'}（新建）`,
    })
  }
  return { layer, options }
}))
const destinations = computed(() => {
  if (editingId.value) return allTargets.value.map(entry => ({ ...entry, options: entry.options.filter(o => typeof o.value === 'number') }))
  if (selection.scope === 'project' && !createScope.value) return allTargets.value.filter(entry => entry.layer.layer === 'PROJECT')
  return allTargets.value
})
const quickLayer = computed(() => selectedLayer.value ?? tree.layers.find(l => l.layer === 'PERSONAL'))
const quickOptions = computed(() => allTargets.value.find(entry => entry.layer === quickLayer.value)?.options ?? [])
const draft = reactive({ content: '', target: null as Target['value'] | null, kind: 'PREFERENCE' as PersonalMemoryGroupKind, usage: 'PREFERENCE' as PersonalMemoryGroupKind })
const quickTarget = computed(() => quickOptions.value.find(o => o.value === draft.target))
const examples = [
  { label: '先给结论', content: '汇报工作时先给结论，再列三条依据。', kind: 'PREFERENCE' },
  { label: '用表格对比方案', content: '比较多个方案时，用表格列出各自的优点、风险和成本。', kind: 'PREFERENCE' },
  { label: '记录仓库简称', content: '「一仓」指杭州一号仓。', kind: 'NOTE' },
] as const
function defaultTarget(layer: PersonalMemoryLayerView, kind: PersonalMemoryGroupKind) {
  return defaultGroup(layer, kind)?.id ?? `${layer.scope}/${kind}`
}
function changeQuickTarget() {
  draft.kind = draft.usage = quickTarget.value?.kind ?? 'NOTE'
}
function resetDraft() {
  draft.content = ''
  draft.target = selectedGroup.value?.id ?? (quickLayer.value ? defaultTarget(quickLayer.value, 'PREFERENCE') : null)
  changeQuickTarget()
}
// Keep unfinished quick entries local to their original directory and this mounted account.
const drafts = new Map<string, typeof draft>()
const draftKey = computed(() => JSON.stringify([selection.scope, selection.groupId]))
watch([draftKey, quickOptions], ([key], [previous]) => {
  if (previous === key && quickTarget.value) return
  if (previous !== key && draft.content) drafts.set(previous, { ...draft })
  const saved = drafts.get(key)
  drafts.delete(key)
  if (saved && quickOptions.value.some(o => o.value === saved.target)) Object.assign(draft, saved)
  else resetDraft()
})
function fillExample(example: typeof examples[number]) {
  if (!selectedGroup.value && quickLayer.value) {
    draft.target = defaultTarget(quickLayer.value, example.kind)
    changeQuickTarget()
  }
  draft.content = example.content
}

const noteMode = ref(false)
const readerVisible = ref(false)
const selectedNote = ref<PersonalMemory>()
const createScope = ref<string>()
const fromDraft = ref(false)
const editorTitle = computed(() => (editingId.value ? '编辑' : '新增') + (noteMode.value ? '笔记' : '偏好'))
function proactive(item: PersonalMemory) {
  return ['PREFERENCE', 'RULE'].includes(item.type)
}
function isNote(item: PersonalMemory) {
  const group = tree.layers.find(l => l.scope === item.scope)?.groups.find(g => g.id === item.groupId)
  return !proactive(item) || group?.kind === 'NOTE' || /^(?:#{1,6} |[-*>] |```|\|.+\|)|\*\*.+\*\*/m.test(item.content)
}
const entries = computed(() => page.items.map(item => {
  const note = isNote(item)
  return { item, note, excerpt: summary(item, note) }
}))
function summary(item: PersonalMemory, note: boolean) {
  const content = item.content
  const match = searchedKeyword.value && content.toLowerCase().indexOf(searchedKeyword.value.toLowerCase())
  const start = match && match > 100 ? match - 40 : 0
  const excerpt = content.slice(start)
  const text = note ? memoryNoteSummary(excerpt) : ''
  return (start ? '…' : '') + (text || excerpt.slice(0, 140))
}
function read(item: PersonalMemory) {
  if (!isNote(item)) return openEdit(item)
  selectedNote.value = item
  readerVisible.value = true
}
function changeTarget() {
  if (editingId.value) return
  const target = destinations.value.flatMap(d => d.options).find(o => o.value === form.groupId)
  if (target) {
    usage.value = target.kind
    noteMode.value = target.kind === 'NOTE'
  }
}
function prepareCreate(layer: PersonalMemoryLayerView | undefined, kind: PersonalMemoryGroupKind, target?: Target['value']) {
  editingId.value = null
  original.value = undefined
  expiresAt.value = ''
  requestKey = lastPayload = ''
  fromDraft.value = false
  createScope.value = layer?.scope
  form.groupId = target ?? (layer ? defaultTarget(layer, kind) : null)
  usage.value = kind
  noteMode.value = kind === 'NOTE'
  form.title = ''
  form.content = ''
}
function openCreate() {
  prepareCreate(selection.scope === 'project' ? undefined : quickLayer.value, selectedGroup.value?.kind ?? 'NOTE', selectedGroup.value?.id)
  editorVisible.value = true
}
function createIn(layer: PersonalMemoryLayerView, kind: PersonalMemoryGroupKind) {
  groupNavigationOpen.value = false
  prepareCreate(layer, kind)
  editorVisible.value = true
}
function loadDraft() {
  prepareCreate(quickLayer.value, draft.kind, draft.target ?? undefined)
  usage.value = draft.usage
  form.content = draft.content
  fromDraft.value = true
}
function expandDraft() {
  loadDraft()
  editorVisible.value = true
}
function submitQuick() {
  if (!draft.content.trim()) return expandDraft()
  if (saving.value) return
  // Reuse the request key for retries of the same draft.
  if (!fromDraft.value || form.groupId !== draft.target || form.title || expiresAt.value) loadDraft()
  usage.value = draft.usage
  form.content = draft.content
  save()
}

function openEdit(item: PersonalMemory) {
  fromDraft.value = false
  noteMode.value = isNote(item)
  editingId.value = item.id
  original.value = item
  usage.value = ['PREFERENCE', 'RULE'].includes(item.type) ? 'PREFERENCE' : 'NOTE'
  expiresAt.value = localMinute(item.expiresAt)
  form.groupId = item.groupId ?? null
  form.title = item.title || ''
  form.content = item.content
  editorVisible.value = true
}

async function save() {
  if (!form.content.trim()) return ElMessage.warning('请输入记忆内容')
  if (!form.groupId) return ElMessage.warning('请选择分组')
  if (saving.value) return
  const destination = destinations.value.find(entry => entry.options.some(option => option.value === form.groupId))
  if (!destination) return ElMessage.warning('分组已变化，请刷新')
  const { layer } = destination
  const target = destination.options.find(option => option.value === form.groupId)!
  if (original.value && original.value.scope !== layer.scope) {
    try {
      await ElMessageBox.confirm(`将从「${placeLabel(original.value)}」移到「${layer.name}」。` +
        (layer.layer === 'PERSONAL' ? '个人层可能与关联账号共享。' : '仅在此项目使用。'), '确认变更范围')
    } catch { return }
  }
  const kind = original.value?.type
  const type: PersonalMemoryType = kind && (['PREFERENCE','RULE'].includes(kind) === (usage.value === 'PREFERENCE')) ? kind : usage.value
  const location = typeof target.value === 'number'
    ? { groupId: target.value }
    : { defaultGroupKind: target.kind, projectCode: layer.projectCode ?? undefined }
  const expiry = original.value && expiresAt.value === localMinute(original.value.expiresAt)
    ? {}
    : { expiresAt: expiresAt.value ? new Date(expiresAt.value).toISOString() : '' }
  const data = { title: form.title, content: form.content, ...location, type, ...expiry }
  saving.value = true
  const done = await guarded(async () => {
    if (editingId.value) {
      if (!original.value?.revision) throw new Error('原记忆已变化，请刷新后重试')
      await api.update(editingId.value, { ...data, expectedRevision: original.value.revision })
      return '已更新记忆'
    }
    const payload = JSON.stringify(data)
    if (payload !== lastPayload) { requestKey = crypto.randomUUID?.() ?? Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2,'0')).join(''); lastPayload = payload }
    const result = await api.remember({ ...data, title: form.title || undefined, clientRequestId: requestKey })
    if (result.requiresConfirmation) {
      const current = result.memory
      if (!current?.revision || current.scope !== layer.scope) throw new Error('原偏好已变化，请刷新后重试')
      try {
        await ElMessageBox.confirm(`「${placeLabel(current)}」已有一项偏好。将“${current.content}”改为“${data.content}”？原分组和有效期保留。`,
          '更新同一项偏好', { confirmButtonText: '更新原偏好', cancelButtonText: '取消' })
      } catch { return 'CANCELLED' }
      await api.update(current.id, { content: data.content, expectedRevision: current.revision })
      return '已更新原偏好'
    }
    if (!result.created) return `内容相同，原记录仍在「${result.memory ? placeLabel(result.memory) : '我的记忆'}」`
    return `已保存到「${layer.name}」`
  })
  saving.value = false
  if (!done) return ElMessage.error(error.value)
  if (done === 'CANCELLED') return
  ElMessage.success(done)
  editorVisible.value = false
  if (fromDraft.value) resetDraft()
  if (!editingId.value && (selection.scope && selection.scope !== layer.scope ||
      selection.groupId && selection.groupId !== target.value)) {
    select(layer.scope, typeof target.value === 'number' ? target.value : null, false)
  }
  await reload()
}

async function forget(item: PersonalMemory) {
  const revision = item.revision
  if (!revision) return ElMessage.warning('原记忆已变化，请刷新后重试')
  const seq = listReqSeq
  try {
    await ElMessageBox.confirm(`删除「${placeLabel(item)}」中的“${(item.title || item.content).slice(0,50)}”？历史对话中的内容仍可能保留。`, '删除记忆', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
  } catch { return }
  if (seq !== listReqSeq || loading.value || !page.items.includes(item)) return
  const done = await guarded(async () => { await api.forget(item.id, revision); return true })
  if (!done) return ElMessage.error(error.value)
  ElMessage.success('已删除')
  if (await loadTree() === 'ok') await loadMemories(page.offset)
  await controls.value?.refresh()
}

function rememberGroupTrigger(event: Event) {
  groupReturnFocus.value = event.currentTarget as HTMLButtonElement
}

function restoreGroupFocus() {
  const target = groupReturnFocus.value?.getClientRects().length ? groupReturnFocus.value : groupNavigationToggle.value
  if (target?.getClientRects().length) {
    target.focus()
  }
  groupReturnFocus.value = null
}

function openGroupCreate(layer: PersonalMemoryLayerView) {
  groupNavigationOpen.value = false
  Object.assign(groupForm, { id: null, projectCode: layer.projectCode || null, layerName: layer.name, name: '', kind: 'NOTE' })
  groupVisible.value = true
}

function openGroupEdit(group: PersonalMemoryGroup) {
  groupNavigationOpen.value = false
  groupRevision = group.revision
  Object.assign(groupForm, { id: group.id, projectCode: null, layerName: '', name: group.name, kind: group.kind })
  groupVisible.value = true
}

async function saveGroup() {
  if (!groupForm.name.trim()) return ElMessage.warning('请填写分组名')
  saving.value = true
  const saved = await guarded(() => {
    if (!groupForm.id) return api.createGroup({ projectCode: groupForm.projectCode, name: groupForm.name, kind: groupForm.kind })
    if (!groupRevision) throw new Error('原分组已变化，请刷新后重试')
    return api.updateGroup(groupForm.id, { expectedRevision: groupRevision, name: groupForm.name, kind: groupForm.kind })
  })
  saving.value = false
  if (!saved) return ElMessage.error(error.value)
  groupVisible.value = false
  await loadTree()
  if (!groupForm.id) select(groupForm.projectCode ? `project:${groupForm.projectCode}` : 'personal', saved.id)
  else await loadMemories()
}

async function removeGroup(group: PersonalMemoryGroup) {
  const revision = group.revision
  if (!revision) return ElMessage.warning('原分组已变化，请刷新后重试')
  if (group.count > 0) {
    return ElMessage.warning(`分组里还有 ${group.count} 条记忆，请先删除或移到其他分组`)
  }
  try {
    await ElMessageBox.confirm(`删除分组「${group.name}」？`, '删除分组', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
  } catch { return }
  const done = await guarded(async () => { await api.deleteGroup(group.id, revision); return true })
  if (!done) return ElMessage.error(error.value)
  if (selection.groupId === group.id) select(selection.scope, null, false)
  await reload()
}

async function addProject(projectCode: string) {
  if (!projectCode || adding.value) return
  adding.value = true
  const layer = await guarded(() => api.addProject(projectCode))
  adding.value = false
  if (!layer) return ElMessage.error(error.value)
  if (await loadTree() === 'ok') select(layer.scope, null)
}

async function eraseAll() {
  if (!canErase.value || erasing.value || !api.controls) return
  const seq = listReqSeq
  const preview = await guarded(() => api.controls!.preview())
  if (!preview?.revision || seq !== listReqSeq || !canErase.value) return
  try {
    const label = `账号 ${preview.account}（${preview.domain}）的全部 ${preview.total} 条记录，含 ${preview.defaults} 项查询默认值和 ${preview.groups} 个分组。`
    await ElMessageBox.prompt(label + '不会删除其他关联系统的记忆。历史对话仍可能保留。请输入“全部删除”继续。',
      props.systemScoped ? '清空本系统记忆' : '清空全部记忆', {
      confirmButtonText: '永久清空',
      cancelButtonText: '取消',
      type: 'warning',
      inputPlaceholder: '全部删除',
      inputValidator: value => value === '全部删除' || '请输入“全部删除”',
    })
  } catch { return }
  if (seq !== listReqSeq || !canErase.value) return
  erasing.value = true
  const result = await guarded(() => api.eraseAll({ confirmation: 'ERASE_ALL_PERSONAL_MEMORIES', expectedRevision: preview.revision }))
  erasing.value = false
  if (!result) return
  ElMessage.success(`已清空 ${result.memoriesErased} 条记忆`)
  drafts.clear()
  resetDraft()
  selectedNote.value = undefined
  select(null, null, false)
  await controls.value?.refresh()
  await reload()
}

async function downloadExport() {
  if (!api.exportJson) return
  const blob = await guarded(() => api.exportJson!())
  if (!blob) return
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url; anchor.download = 'reachai-personal-memory.json'; anchor.click()
  URL.revokeObjectURL(url)
}

function placeLabel(item: PersonalMemory) {
  const layer = item.layer === 'PROJECT' ? (item.layerName || item.projectCode || '项目') : '个人记忆'
  return item.groupName ? `${layer} · ${item.groupName}` : layer
}

const sourceLabels: Record<string, string> = {
  MANUAL: '手动添加',
  CONVERSATION: '对话中记住',
  AI_TOOL: 'AI 工具记录',
}

function sourceLabel(item: PersonalMemory) {
  const label = sourceLabels[item.sourceType] || item.sourceType
  return item.sourceAgentId ? `${label}（${item.sourceAgentId}）` : label
}

function formatTime(value?: string | null) {
  if (!value) return '-'
  const date = new Date(value)
  if (!Number.isFinite(date.getTime())) return value
  const day = date.toDateString() === new Date().toDateString() ? '今天' : date.toLocaleDateString('zh-CN')
  return day + ' ' + date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
}

onMounted(() => {
  narrow?.addEventListener('change', resizeDirectory)
  reload()
})
onBeforeUnmount(() => {
  narrow?.removeEventListener('change', resizeDirectory)
  treeReqSeq += 1
  listReqSeq += 1
  activeTreeLoadingSeq = 0
  activeListLoadingSeq = 0
  treeLoadingCount.value = 0
  listLoadingCount.value = 0
  initialBooting.value = false
})

defineExpose({ reload, controls, canCreate, openCreate })
</script>

<style scoped lang="scss">
.memory-workspace.liquid-glass-card {
  display: grid;
  grid-template-columns: clamp(226px, 17vw, 270px) minmax(0, 1fr);
  min-height: clamp(510px, calc(100dvh - 166px), 820px);
  padding: 0;
  &.collapsed, &.compact { grid-template-columns: minmax(0, 1fr); }
}
aside.memory-tree {
  padding: 18px 12px;
  min-width: 0;
  border-right: 1px solid var(--border-divider);
  background: color-mix(in srgb, var(--surface-reading-hover) 40%, transparent);
  border-radius: var(--radius-xl) 0 0 var(--radius-xl);
}
.tree-head, .memory-foot, .memory-tools, .memory-head, .quick-more {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.tree-head { padding: 0 4px 12px 11px; color: var(--text-muted); font-size: 13px; font-weight: 600; }
.memory-main { display: flex; min-width: 0; flex-direction: column; gap: 14px; padding: 20px 24px 14px; container-type: inline-size; }
.memory-head, .memory-tools, .memory-foot { flex-wrap: wrap; }
.heading, .actions, .privacy, .row-actions, .metadata, .quick-actions, .examples {
  display: flex;
  align-items: center;
  gap: 10px;
}
.heading { min-width: 0; flex: 1; }
h2, h3, p { margin: 0; }
h2 { font-size: 18px; line-height: 1.5; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.count { font-size: 12px; padding: 2px 8px; color: var(--text-muted); border: 1px solid var(--border-divider); border-radius: var(--radius-pill); white-space: nowrap; }
.memory-search { width: min(340px, 46%); }
.memory-search > *, .editor-grid :deep(.liquid-glass-control), .memory-start > :deep(.liquid-glass-control) { width: 100%; }
.memory-error { color: var(--status-danger); font-size: 13px; }
.memory-list { min-width: 0; flex: 1; min-height: 160px; }
.memory-list.empty { display: grid; place-items: center; grid-template-columns: minmax(0, 1fr); }
.memory-row { display: flex; align-items: flex-start; gap: 15px; padding: 16px 4px; }
.memory-row + .memory-row { border-top: 1px solid var(--border-divider); }
.entry { min-width: 0; flex: 1; overflow-wrap: anywhere; }
.entry-icon, .start-icon {
  display: grid;
  place-items: center;
  flex-shrink: 0;
  width: 40px;
  height: 40px;
  font-size: 19px;
  border-radius: var(--radius-md);
  background: var(--surface-reading-current);
  color: var(--brand-on-surface);
  &.note { color: var(--status-success); background: var(--status-success-soft); }
}
.icon-button, .read-entry, .examples button, .quick-more button {
  padding: 0;
  font: inherit;
  border: none;
  cursor: pointer;
  background: transparent;
  color: inherit;
  &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
}
.icon-button {
  display: inline-flex; align-items: center; justify-content: center; gap: 4px;
  font-size: 16px; color: var(--text-muted); min-height: 30px; min-width: 28px; border-radius: var(--radius-sm);
  &:hover { background: var(--surface-reading-hover); color: var(--brand-on-surface); }
  &.remove:hover { color: var(--status-danger); }
  &.edit { color: var(--brand-on-surface); padding: 0 4px; }
  span { font-size: 13px; }
}
.read-entry {
  display: block;
  width: 100%;
  text-align: left;
  font-size: 14px;
  line-height: 1.65;
  color: var(--text-secondary);
  overflow-wrap: anywhere;
  strong, .untitled { font-weight: 600; font-size: 15px; color: var(--text-primary); }
  strong { display: block; margin-bottom: 4px; }
  span { display: -webkit-box; overflow: hidden; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
  &:hover strong, &:hover .untitled { color: var(--brand-on-surface); }
}
.metadata { margin-top: 6px; flex-wrap: wrap; gap: 5px 14px; font-size: 12px; color: var(--text-muted); line-height: 1.55; }
.usage { color: var(--brand-on-surface); }
.pagination, .actions { justify-content: flex-end; margin-left: auto; }
.memory-foot, .pagination { padding-top: 10px; border-top: 1px solid var(--border-divider); }
.pagination { width: 100%; flex-wrap: wrap; gap: 8px; }
.pagination > :nth-child(2) { width: 106px; }
.pagination .icon-button:disabled { opacity: 0.45; cursor: default; }
.pagination .icon-button span { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
.privacy, .pagination, .quick-more, .examples { font-size: 12px; color: var(--text-muted); line-height: 1.6; }
.privacy { gap: 6px; }
.memory-start { width: min(100%, 660px); text-align: center; padding: 20px 0; }
.start-icon { width: 54px; height: 54px; margin: 0 auto 18px; transform: rotate(-6deg); font-size: 26px; }
h3 { font-size: 21px; line-height: 1.5; overflow-wrap: anywhere; }
.memory-start p { color: var(--text-secondary); margin: 10px 0 22px; font-size: 14px; line-height: 1.65; }
.quick {
  padding: 16px 18px 12px;
  border-radius: var(--radius-xl);
  border: 1px solid color-mix(in srgb, var(--brand-on-surface) 40%, var(--border-divider));
  background: var(--surface-reading-hover);
  box-shadow: 0 10px 28px var(--surface-reading-hover);
  &:focus-within { border-color: var(--border-focus); }
  textarea {
    display: block; width: 100%; resize: vertical; box-sizing: border-box; min-height: 110px;
    padding: 0; outline: 0; border: 0; background: transparent; color: inherit; font: inherit; line-height: 1.7;
    &::placeholder { color: var(--text-muted); }
  }
}
.quick-actions {
  margin-top: 12px;
  flex-wrap: wrap;
  > :first-child { width: min(46%, 210px); }
  > :nth-child(2) { width: min(46%, 150px); }
  > :last-child { margin-left: auto; }
}
.quick-more { margin-top: 12px; }
.quick-more button:hover { color: var(--brand-on-surface); }
.examples { flex-wrap: wrap; margin: 18px 0 0; }
.examples button { padding: 5px 12px; border-radius: var(--radius-pill); background: var(--surface-reading-current); color: var(--brand-on-surface); }
.examples button:hover { text-decoration: underline; }
.editor-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(220px, 0.95fr); gap: 18px; }
.compact .memory-main { padding: 14px; }
@container (max-width: 610px) {
  .memory-head { flex-direction: column; align-items: stretch; }
  .memory-search { width: 100%; }
  .memory-tools { flex-direction: column; align-items: flex-start; }
  .memory-tools .actions { margin-left: 0; }
  .memory-row { gap: 8px; padding: 14px 0; }
  .entry-icon { width: 30px; height: 30px; font-size: 16px; }
  .row-actions { gap: 0; }
  .memory-row { position: relative; }
  .row-actions { position: absolute; top: 10px; right: 0; }
  .row-actions .icon-button { min-width: 34px; min-height: 36px; }
  .read-entry strong, .read-entry .untitled { padding-right: 70px; min-height: 26px; }
  .row-actions span { display: none; }
  .memory-start { padding-block: 8px; }
  .quick-actions > :first-child, .quick-actions > :nth-child(2) { width: 100%; }
  .quick-actions > :last-child { width: 100%; }
  .quick { padding: 12px; }
  .quick textarea { min-height: 80px; }
  .quick-more small { display: none; }
  .quick-more button { text-align: left; }
  .examples { gap: 6px; }
}
@media (max-width: 620px) { .editor-grid { grid-template-columns: 100%; gap: 0; } }
</style>
