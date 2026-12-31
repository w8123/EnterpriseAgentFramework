<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'
import { listPersonalWork, type PersonalWorkItem } from '@/api/personalWork'
import { listPersonalConversations, type PersonalConversation } from '@/api/personalConversations'
import { usePersonalWork } from '@/store/personalWork'
import { literalSearch, parsePersonalSearch, searchExamples } from './personalSearch'
import WorkRows from './WorkRows.vue'
import ChatRows from './ChatRows.vue'

type Scope = 'work' | 'chat'
const previewSize = 5
function empty<T>() {
  return { items: [] as T[], next: '', total: null as number | null, pending: false, failed: false }
}
const work = usePersonalWork()
const q = ref('')
const literal = ref(false)
const refresh = ref(0)
const parsed = computed(() => parsePersonalSearch(q.value))
const search = computed(() => literal.value ? literalSearch(q.value) : parsed.value)
const rows = reactive(empty<PersonalWorkItem>())
const chats = reactive(empty<PersonalConversation>())
const partial = ref(false)
const disconnected = ref(false)
const expanded = ref<Scope>()
const changed = ref(false)
let request: AbortController | undefined

watch(() => work.actor, () => { q.value = '' }, { flush:'sync' })
watch(() => work.searching, open => { if (!open) q.value = '' }, { flush:'sync' })
watch(q, () => { literal.value = false; changed.value = false })
watch([search, refresh, () => work.searching, () => work.actor], (_, __, cleanup) => {
  Object.assign(rows, empty())
  Object.assign(chats, empty())
  partial.value = disconnected.value = false
  expanded.value = undefined
  if (!q.value.trim() || !work.searching || !work.actor) return
  const controller = request = new AbortController()
  rows.pending = search.value.scope !== 'chat'
  chats.pending = search.value.scope !== 'work'
  const timer = window.setTimeout(() => {
    if (rows.pending) void load('work', controller.signal)
    if (chats.pending) void load('chat', controller.signal)
  }, 250)
  cleanup(() => { window.clearTimeout(timer); controller.abort() })
})

function append<T extends { id:string }>(target: ReturnType<typeof empty<T>>, items: T[],
  total?: number | null, next?: string | null) {
  // A live source can change between clicks. Do not splice two inconsistent result sets together.
  const count = target.items.length + items.length
  const ids = new Set(target.items.map(item => item.id))
  if (target.items.length && ((total != null && target.total !== total) || items.some(item => ids.has(item.id))
      || (total != null && !next && count !== total))) {
    changed.value = true
    refresh.value++
    return
  }
  target.items.push(...items)
  target.total = total ?? (next ? null : count)
  target.next = next || ''
}

async function load(scope: Scope, signal: AbortSignal) {
  const current = scope === 'work' ? rows : chats
  const { keyword, updatedFrom, updatedUntil, delegatedFrom, delegatedUntil, kind, tab, searchMode, matchAll } = search.value
  const common = { q:keyword || undefined, updatedFrom, updatedUntil, limit:current.next ? 30 : previewSize }
  current.failed = false
  current.pending = true
  try {
    if (scope === 'work') {
      const { data } = await listPersonalWork({
        ...common, kind, tab, searchMode, delegatedFrom, delegatedUntil, cursor:rows.next || undefined,
      }, signal)
      if (signal.aborted) return
      partial.value = !!data.unavailable.length
      append(rows, data.items, data.total, data.nextCursor)
    } else {
      const data = await listPersonalConversations({
        ...common, matchAll, includeTotal:true, before:chats.next || undefined,
      }, signal)
      if (signal.aborted) return
      disconnected.value = !data.available.length
      append(chats, data.items, data.total, data.nextBefore)
    }
  } catch {
    if (!signal.aborted) current.failed = true
  } finally {
    if (!signal.aborted) current.pending = false
  }
}

function more(scope: Scope) {
  const target = scope === 'work' ? rows : chats
  if (!request || request.signal.aborted || target.pending || !target.next) return
  expanded.value = scope
  void load(scope, request.signal)
}
</script>

<template>
  <AppDialog v-model="work.searching" title="搜索工作与对话" width="min(660px, 95vw)">
    <LiquidGlassInput v-model="q" autofocus clearable maxlength="120" placeholder="输入关键词，或用一句话查找" aria-label="搜索关键词" />
    <div v-if="!q.trim()" class="examples">
      <p>试试这样问</p>
      <button v-for="example in searchExamples" :key="example" type="button" @click="q = example">{{ example }}</button>
      <p>在浏览器中识别筛选条件，只查你有权查看的工作和已连接系统的对话。</p>
    </div>
    <template v-else>
      <div v-if="parsed.interpreted" class="filters" aria-live="polite">
        <span v-for="label in search.labels" :key="label">{{ label }}</span>
        <span v-if="search.keyword">{{ search.matchAll ? '同时包含' : '关键词' }} {{ search.keyword }}</span>
        <button class="link" type="button" @click="literal = !literal">{{ literal ? '恢复条件搜索' : '按原文搜索' }}</button>
        <small v-if="search.dateLabel">{{ search.dateLabel }}</small>
        <small v-if="search.delegatedFrom != null">按委托发起时间筛选，只列出能核实发起时间的任务。</small>
        <small v-else-if="search.dateLabel && (search.kind || search.searchMode === 'approvals')">按最后更新时间筛选，未限定发起时间或等待时长。</small>
      </div>
      <p v-if="changed" role="status">结果已变化，已重新查询。</p>
      <p v-if="partial || rows.failed || chats.failed" role="alert">
        部分结果暂时无法加载，数量仅包含已查到的记录。
        <button class="link" type="button" @click="refresh++">重新查询</button>
      </p>
      <button v-if="expanded" class="link back" type="button" @click="expanded = undefined">返回搜索结果</button>
      <section v-if="search.scope !== 'chat' && expanded !== 'chat'" aria-label="工作">
        <h3>工作{{ rows.total == null ? '' : ' · ' + rows.total }}
          <button v-if="!expanded && (rows.next || rows.items.length > previewSize)" type="button" class="link"
            @click="rows.items.length > previewSize ? expanded = 'work' : more('work')">查看全部工作</button>
          <RouterLink v-else-if="!search.interpreted && rows.items.length" :to="{path:'/me/work',query:{q:search.keyword,tab:'all'}}"
            @click="work.searching=false">前往消息与待办</RouterLink>
        </h3>
        <WorkRows :items="expanded ? rows.items : rows.items.slice(0,previewSize)" :tab="search.tab" compact />
        <p v-if="rows.pending" role="status">正在查询工作…</p>
        <p v-else-if="!rows.failed && !partial && !rows.items.length">没有找到相关工作。</p>
        <LiquidGlassButton v-if="expanded && rows.next && !rows.pending" link @click="more('work')">加载更多工作</LiquidGlassButton>
      </section>
      <section v-if="search.scope !== 'work' && expanded !== 'work'" aria-label="对话">
        <h3>对话{{ chats.total == null ? '' : ' · ' + chats.total }}
          <button v-if="!expanded && (chats.next || chats.items.length > previewSize)" type="button" class="link"
            @click="chats.items.length > previewSize ? expanded = 'chat' : more('chat')">查看全部对话</button>
          <RouterLink v-else-if="!search.interpreted && chats.items.length" :to="{path:'/me/conversations',query:{q:search.keyword}}"
            @click="work.searching=false">前往我的对话</RouterLink>
        </h3>
        <ChatRows :items="expanded ? chats.items : chats.items.slice(0,previewSize)" />
        <p v-if="chats.pending" role="status">正在查询对话…</p>
        <p v-else-if="disconnected">还没有可查询的业务系统。<RouterLink to="/me?connectHelp=1" @click="work.searching=false">去连接</RouterLink></p>
        <p v-else-if="!chats.failed && !chats.items.length">没有找到相关对话。</p>
        <LiquidGlassButton v-if="expanded && chats.next && !chats.pending" link @click="more('chat')">加载更多对话</LiquidGlassButton>
      </section>
    </template>
  </AppDialog>
</template>

<style scoped>
h3 { display:flex; align-items:center; justify-content:space-between; font-size:14px; margin:18px 0 6px; }
button { padding:0; font:inherit; cursor:pointer; border:0; background:transparent; text-align:left; }
a,.link { color:var(--brand-on-surface); font-size:13px; text-decoration:none; font-weight:500; }
a:hover,.link:hover { text-decoration:underline; }
.back { margin-top:12px; }
p,small { font-size:13px; line-height:1.6; color:var(--text-muted); margin:12px 0 4px; }
.filters { margin-top:12px; display:flex; gap:6px; align-items:center; flex-wrap:wrap; }
.filters span { font-size:12px; line-height:1.5; padding:4px 10px; border-radius:14px; color:var(--brand-on-surface); background:var(--surface-reading-current); overflow-wrap:anywhere; }
.filters button { margin-inline-start:auto; }
.filters small { margin:0; flex-basis:100%; font-size:12px; }
.examples { display:grid; gap:4px; }
.examples button { padding:10px 12px; color:var(--text-primary); background:var(--surface-glass-inset); border-radius:12px; font-size:14px; line-height:1.5; }
.examples button:hover,.examples button:focus-visible { background:var(--surface-reading-current); color:var(--brand-on-surface); }
p[role="alert"] { color:var(--status-danger); }
</style>
