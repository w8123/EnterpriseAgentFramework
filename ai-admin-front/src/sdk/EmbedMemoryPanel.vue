<template>
  <section class="eaf-memory" role="dialog" :aria-label="t.title">
    <header class="eaf-memory__head">
      <strong>{{ t.title }}</strong>
      <button type="button" class="eaf-memory__close" :aria-label="t.close" @click="emit('close')">×</button>
    </header>
    <p class="eaf-memory__hint">{{ t.hint }}</p>

    <div v-if="layerOptions.length > 1 || scopeFilter" class="eaf-memory__tabs" role="tablist">
      <button
        type="button"
        role="tab"
        :aria-selected="scopeFilter === ''"
        :class="{ active: scopeFilter === '' }"
        @click="selectScope('')"
      >{{ t.all }} ({{ allTotal }})</button>
      <button
        v-for="layer in layerOptions"
        :key="layer.scope"
        type="button"
        role="tab"
        :aria-selected="scopeFilter === layer.scope"
        :class="{ active: scopeFilter === layer.scope }"
        @click="selectScope(layer.scope)"
      >{{ layer.name }} ({{ layer.count }})</button>
    </div>

    <div v-if="error" class="eaf-memory__error" role="alert">{{ error }}</div>

    <div class="eaf-memory__body" :aria-busy="loading">
      <MemoryControls ref="settings" :api="controls" :locale="locale" @changed="reload" @count="extraCount = $event" />
      <button v-if="error" type="button" class="eaf-memory__link" @click="reload">{{ t.retry }}</button>
      <p v-if="!loading && !error && !memories.items.length" class="eaf-memory__empty">{{ t.emptyMemories }}</p>
      <article v-for="item in memories.items" :key="item.id" class="eaf-memory__item">
        <div class="eaf-memory__text">
          <span class="eaf-memory__tag">{{ placeLabel(item) }}</span>
          <p>{{ item.content }}</p>
          <small>{{ formatTime(item.updatedAt) }}<template v-if="item.sourceAgentId"> · {{ item.sourceAgentId }}</template></small>
        </div>
        <div>
          <button type="button" class="eaf-memory__link danger" :disabled="busyId !== null || erasing" @click="forget(item)">
            {{ deleteId === item.id ? t.confirmDelete : t.delete }}
          </button>
          <button v-if="deleteId === item.id" type="button" class="eaf-memory__link" @click="deleteId = null">{{ t.cancel }}</button>
        </div>
      </article>
      <nav v-if="memories.total > limit" class="eaf-memory__foot">
        <button type="button" class="eaf-memory__link" :disabled="loading || !offset" @click="go(offset-limit)">{{ t.prev }}</button>
        <span>{{ offset+1 }}–{{ Math.min(offset+limit, memories.total) }} / {{ memories.total }}</span>
        <button type="button" class="eaf-memory__link" :disabled="loading || offset+limit>=memories.total" @click="go(offset+limit)">{{ t.next }}</button>
      </nav>
    </div>

    <footer v-if="!scopeFilter && (allTotal || extraCount)" class="eaf-memory__foot">
      <button v-if="!preview" type="button" class="eaf-memory__link danger"
              :disabled="loading || erasing || busyId !== null" @click="previewErase">{{ t.eraseAll }}</button>
      <template v-else>
        <span>{{ preview.account }} · {{ preview.domain }} · {{ preview.total - preview.defaults }} {{ t.entries }} · {{ preview.groups }} {{ t.groups }} · {{ preview.defaults }} {{ t.defaults }}。{{ t.eraseConfirm }}</span>
        <button type="button" class="eaf-memory__link danger" :disabled="erasing" @click="eraseAll">{{ t.eraseYes }}</button>
        <button type="button" class="eaf-memory__link" @click="preview = undefined">{{ t.cancel }}</button>
      </template>
    </footer>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'

import MemoryControls from '@/components/memory/MemoryControls.vue'
import { memoryControls } from '@/components/memory/memoryControls'
import type { MemoryErasePreview, PersonalMemoryTree } from '@/types/memory'

interface MemoryItem {
  revision: string
  id: number
  content: string
  layer?: 'PERSONAL' | 'PROJECT'
  scope?: string
  layerName?: string | null
  groupName?: string | null
  sourceAgentId?: string | null
  updatedAt?: string | null
}

interface Page<T> { items: T[]; total: number }

const props = withDefaults(defineProps<{
  apiBase: string
  getToken: () => Promise<string>
  locale?: string
}>(), { locale: 'zh-CN' })

const emit = defineEmits<{ (event: 'close'): void }>()

const zh = {
  title: '我的记忆',
  close: '关闭',
  hint: '授权的助手可参考这些信息，个人记忆可与关联账号共享。删除后不再作为长期记忆使用；当前对话仍可能保留已发送的内容。',
  all: '全部',
  personal: '个人记忆',
  emptyMemories: '还没有记住任何信息。对助手说“请记住……”即可添加。',
  delete: '删除', confirmDelete: '确认删除', prev: '上一页', next: '下一页', retry: '重新加载', entries: '条记忆', groups: '个分组', defaults: '个查询默认值',
  eraseAll: '清空全部记忆',
  eraseConfirm: '清空本账号所有范围并取消待确认项，不影响其他账号。无法恢复，确定吗？',
  eraseYes: '确定清空',
  cancel: '取消',
  failed: '操作失败，请稍后重试',
}
const en: typeof zh = {
  title: 'My memories',
  close: 'Close',
  hint: 'The assistant uses these to answer you. Personal entries may be shared with linked accounts. Deleted items are no longer used as long-term memory; messages already sent may remain in the current conversation.',
  all: 'All',
  personal: 'Personal',
  emptyMemories: 'Nothing remembered yet. Say "remember ..." to add something.',
  delete: 'Delete', confirmDelete: 'Confirm delete', prev: 'Previous', next: 'Next', retry: 'Reload', entries: 'memories', groups: 'groups', defaults: 'query defaults',
  eraseAll: 'Erase all memories',
  eraseConfirm: 'Erase all scopes and cancel pending changes on this account only? This cannot be undone.',
  eraseYes: 'Erase',
  cancel: 'Cancel',
  failed: 'Something went wrong. Try again later.',
}
const t = computed(() => (props.locale === 'en-US' ? en : zh))

const loading = ref(false)
const error = ref('')
const busyId = ref<number | null>(null)
const preview = ref<MemoryErasePreview>()
const settings = ref<InstanceType<typeof MemoryControls>>()
const controls = memoryControls((path, method, body) =>
  call(path, { method, body: body === undefined ? undefined : JSON.stringify(body) }))
const deleteId = ref<number | null>(null)
const extraCount = ref(0)
const allTotal = ref(0)
const limit = 100
const offset = ref(0)
const erasing = ref(false)
const scopeFilter = ref('')
const knownLayers = ref<PersonalMemoryTree['layers']>([])
const memories = reactive<Page<MemoryItem>>({ items: [], total: 0 })
const layerOptions = computed(() => knownLayers.value)
let loadReqSeq = 0

async function call<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = await props.getToken()
  const response = await fetch(`${props.apiBase}/memories${path}`, {
    ...init,
    headers: {
      ...(init.body ? { 'Content-Type': 'application/json' } : {}),
      Authorization: `Bearer ${token}`,
    },
  })
  const payload = await response.json().catch(() => ({}))
  if (!response.ok || payload?.code !== 200) {
    throw new Error(payload.message || t.value.failed)
  }
  return payload.data as T
}

async function guarded(action: () => Promise<void>) {
  error.value = ''
  try {
    await action()
  } catch (failure) {
    error.value = failure instanceof Error && failure.message ? failure.message : t.value.failed
  }
}

async function loadMemories() {
  const seq = ++loadReqSeq
  const requestedScope = scopeFilter.value
  deleteId.value = null
  preview.value = undefined
  memories.items = []
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset.value) })
  if (requestedScope) query.set('scope', requestedScope)
  const [page, tree] = await Promise.all([call<Page<MemoryItem>>(`?${query}`), call<PersonalMemoryTree>('/tree')])
  if (seq !== loadReqSeq) return
  allTotal.value = tree.total
  knownLayers.value = tree.layers || []
  memories.total = page.total
  if (offset.value && offset.value >= page.total) {
    await go(Math.max(0, Math.floor((page.total - 1) / limit) * limit))
    return
  }
  memories.items = page.items
}

async function go(index: number) {
  offset.value = index
  await reload()
}

async function reload() {
  const expectedSeq = loadReqSeq + 1
  loading.value = true
  error.value = ''
  try {
    await loadMemories()
  } catch (failure) {
    if (loadReqSeq === expectedSeq) {
      error.value = failure instanceof Error && failure.message ? failure.message : t.value.failed
    }
  } finally {
    if (loadReqSeq === expectedSeq) {
      loading.value = false
    }
  }
}

async function selectScope(scope: string) {
  scopeFilter.value = scope
  await go(0)
}

async function forget(item: MemoryItem) {
  preview.value = undefined
  if (deleteId.value !== item.id) { deleteId.value = item.id; return }
  busyId.value = item.id
  deleteId.value = null
  await guarded(async () => {
    if (!item.revision) throw new Error(t.value.failed)
    await call('/' + item.id + '?expectedRevision=' + encodeURIComponent(item.revision), { method: 'DELETE' })
    await reload()
  })
  busyId.value = null
}

async function previewErase() {
  const seq = loadReqSeq
  erasing.value = true
  deleteId.value = null
  await guarded(async () => {
    const result = await controls.preview()
    if (!result?.revision) throw new Error(t.value.failed)
    if (seq === loadReqSeq && !scopeFilter.value) preview.value = result
  })
  erasing.value = false
}

async function eraseAll() {
  if (!preview.value?.revision || erasing.value || scopeFilter.value) return
  const expectedRevision = preview.value.revision
  erasing.value = true
  preview.value = undefined
  await guarded(async () => {
    await call('/erase-all', {
      method: 'POST',
      body: JSON.stringify({ confirmation: 'ERASE_ALL_PERSONAL_MEMORIES', expectedRevision }),
    })
    scopeFilter.value = ''
    await Promise.all([go(0), settings.value?.refresh()])
  })
  erasing.value = false
}

function placeLabel(item: MemoryItem) {
  const layer = item.layer === 'PROJECT' ? (item.layerName || '') : t.value.personal
  return item.groupName ? `${layer} · ${item.groupName}` : layer
}

function formatTime(value?: string | null) {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '' : date.toLocaleDateString(props.locale)
}

onMounted(reload)
onBeforeUnmount(() => {
  loadReqSeq += 1
})

defineExpose({ reload })
</script>

<style scoped>
.eaf-memory {
  position: absolute;
  inset: 0;
  z-index: 5;
  display: flex;
  flex-direction: column;
  min-height: 0;
  color: var(--reachai-chat-text, #1f2a2a);
  background: var(--reachai-chat-surface, #fff);
  font-size: 13px;
}

/* SDK 只依赖自身主题变量，避免嵌入业务系统时耦合管理端样式。 */
@supports (backdrop-filter: blur(1px)) or (-webkit-backdrop-filter: blur(1px)) {
  .eaf-memory {
    background: color-mix(in srgb, var(--reachai-chat-surface, #fff) 82%, transparent);
    -webkit-backdrop-filter: blur(32px) saturate(1.15);
    backdrop-filter: blur(32px) saturate(1.15);
  }
}

:global([data-reduce-transparency='true'] .eaf-memory) {
  background: var(--reachai-chat-surface, #fff);
  -webkit-backdrop-filter: none;
  backdrop-filter: none;
}

@media (prefers-reduced-transparency: reduce) {
  .eaf-memory {
    background: var(--reachai-chat-surface, #fff);
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }
}

@media (forced-colors: active) {
  .eaf-memory {
    color: CanvasText;
    background: Canvas;
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }
}

.eaf-memory__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 13px 16px 11px;
  border-bottom: 1px solid var(--reachai-chat-border, #e2e8f0);
  background: var(--reachai-chat-surface-muted, #f8fafc);
  font-size: 14px;
}

.eaf-memory__close {
  display: grid;
  width: 28px;
  height: 28px;
  place-items: center;
  border: 1px solid var(--reachai-chat-border, #e2e8f0);
  border-radius: 8px;
  background: var(--reachai-chat-surface, #ffffff);
  color: var(--reachai-chat-text-secondary, #475569);
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}

.eaf-memory__close:hover {
  color: var(--reachai-chat-primary, #6366f1);
  background: var(--reachai-chat-surface-muted, #f8fafc);
}

.eaf-memory__hint {
  margin: 10px 16px 8px;
  color: var(--reachai-chat-text-secondary, #475569);
  font-size: 12px;
  line-height: 1.55;
}

.eaf-memory__tabs {
  display: flex;
  gap: 4px;
  padding: 0 14px;
  border-bottom: 1px solid var(--reachai-chat-border, #d7e0de);
}

.eaf-memory__tabs button {
  padding: 6px 8px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--reachai-chat-text-muted, #52605f);
  font: inherit;
  cursor: pointer;
}

.eaf-memory__tabs button.active {
  border-bottom-color: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary, #6366f1);
  font-weight: 600;
}

.eaf-memory__error {
  margin: 8px 14px 0;
  color: var(--reachai-chat-danger, #b42318);
  font-size: 12px;
}

.eaf-memory__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 10px 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.eaf-memory__body :deep(.memory-controls__content) { max-height: none; }
.eaf-memory__empty {
  margin: 16px 0;
  color: var(--reachai-chat-text-muted, #52605f);
  text-align: center;
}

.eaf-memory__item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 10px;
  border: 1px solid var(--reachai-chat-border, #d7e0de);
  border-radius: 8px;
}

.eaf-memory__text {
  min-width: 0;
}

.eaf-memory__text p {
  margin: 4px 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.eaf-memory__text small {
  color: var(--reachai-chat-text-muted, #52605f);
  font-size: 11px;
}

.eaf-memory__tag {
  display: inline-block;
  padding: 0 6px;
  border-radius: 4px;
  background: rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.1);
  color: var(--reachai-chat-primary, #6366f1);
  font-size: 11px;
}

.eaf-memory__link {
  flex-shrink: 0;
  border: none;
  padding: 2px 4px;
  background: transparent;
  color: var(--reachai-chat-text-muted, #52605f);
  font: inherit;
  cursor: pointer;
}

.eaf-memory__link.danger { color: var(--reachai-chat-danger, #b42318); }
.eaf-memory__link:disabled { opacity: 0.5; cursor: wait; }

.eaf-memory__foot {
  overflow-wrap: anywhere;
  flex-wrap: wrap;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 8px 14px 12px;
  border-top: 1px solid var(--reachai-chat-border, #d7e0de);
  color: var(--reachai-chat-text-muted, #52605f);
  font-size: 12px;
}
</style>
