<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ChatDotRound, Plus, Refresh, Search } from '@element-plus/icons-vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import WorkHeader from '@/components/personal-work/WorkHeader.vue'
import { formatTime } from '@/components/personal-work/labels'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import ConversationView from '@/conversation/components/ConversationView.vue'
import type { ConversationSnapshot } from '@/conversation/core/conversationTypes'
import { conversationDraft } from '@/conversation/core/conversationDraft'
import ConversationWork from '@/components/personal-work/ConversationWork.vue'
import SystemIcon from '@/components/personal-work/SystemIcon.vue'
import { platformSessionId } from '@/auth/platformSession'
import {
  listPersonalConversations, getPersonalConversation, resumePersonalConversation,
  type PersonalConversation, type ConversationHistory,
} from '@/api/personalConversations'
import { useMyWorkbench } from './useMyWorkbench'
import WorkbenchAssistant from './components/WorkbenchAssistant.vue'
import EmployeeAssistant from '../portal/EmployeeAssistant.vue'

const route = useRoute()
const router = useRouter()
const workspace = useMyWorkbench()
const { systems, connections, loading, busy, expireConnection, selectSystem } = workspace
const rows = ref<PersonalConversation[]>([])
const available = ref<string[]>([])
const next = ref('')
const listBusy = ref(false)
const listError = ref('')
const detailBusy = ref(false)
const detailError = ref('')
const detail = ref<ConversationHistory>()
const live = ref(false)
const liveId = ref('')
const notice = ref('')
const query = ref('')
const project = ref('')
const opening = ref('')
const newKey = ref(0)
const projectRoute = computed(() => parameter(route.query.projectCode))
const activeRoute = computed(() => parameter(route.query.id) || parameter(route.query.sessionId))
const creating = computed(() => route.query.new === '1')
const selected = computed(() => detail.value?.conversation)
const currentCode = computed(() => creating.value ? projectRoute.value : selected.value?.projectCode || '')
const systemUrl = computed(() => systems.value.find(s => s.code === currentCode.value)?.url)
const linked = computed(() => connections.value.find(c => c.profile.projectCode === currentCode.value))
const currentConnection = computed(() => linked.value?.expired ? undefined : linked.value)
const suggestions = computed(() => workspace.selectedCode.value === currentCode.value ? workspace.suggestions.value : [])
const activeItem = computed(() => liveId.value
  ? rows.value.find(item => item.sessionId === liveId.value) || selected.value : selected.value)
const opened = computed(() => creating.value || !!activeRoute.value)
// Scope drafts to an individual verified connection and the current conversation generation.
// A new business credential or a cleared conversation cannot inherit the previous draft.
const drafts = reactive(new Map<NonNullable<typeof linked.value>, Map<string,string>>())
const newThreadId = ref('')
const draftId = computed(() => newThreadId.value || selected.value?.id || (liveId.value ? 'live-' + liveId.value : 'new'))
const draft = computed({
  get: () => linked.value && drafts.get(linked.value)?.get(draftId.value) || '',
  set: (text: string) => {
    if (!platformSessionId.value || !linked.value) return
    if (!drafts.has(linked.value)) drafts.set(linked.value, new Map())
    const records = drafts.get(linked.value)!
    if (text) records.set(draftId.value, text)
    else records.delete(draftId.value)
  },
})
provide(conversationDraft, draft)
const stamp = computed(() => {
  const date = new Date(detail.value?.messages[0]?.createdAt || '')
  return Number.isFinite(date.getTime()) ? date.toLocaleString('zh-CN', { dateStyle: 'medium', timeStyle: 'short' }) : ''
})
const transcript = computed<ConversationSnapshot>(() => ({
  turnStatus: 'idle', sessionId: selected.value?.sessionId,
  messages: (detail.value?.messages || []).map(row => ({
    id: row.id, role: row.role, createdAt: row.createdAt, status: 'completed',
    blocks: [{ id: 'text-' + row.id, type: 'text', text: row.text, status: 'completed' }],
  })),
}))
let listRequest: AbortController | undefined
let detailRequest: AbortController | undefined
let timer: ReturnType<typeof setTimeout> | undefined

function parameter(value: unknown) { return typeof value === 'string' ? value : '' }
function systemName(code: string) { return systems.value.find(s => s.code === code)?.name || code }
function dateLabel(value: string) {
  const date = new Date(value)
  if (!Number.isFinite(date.getTime())) return '更早'
  const today = new Date()
  if (today.toDateString() === date.toDateString()) return '今天'
  today.setDate(today.getDate() - 1)
  if (today.toDateString() === date.toDateString()) return '昨天'
  today.setDate(today.getDate() - 5)
  return date >= today ? '近七天' : '更早'
}
function clearSelection() {
  detailRequest?.abort()
  detail.value = undefined
  opening.value = liveId.value = newThreadId.value = notice.value = detailError.value = ''
  live.value = busy.value = detailBusy.value = false
}
function navigate(id = '', start = false, code = project.value) {
  if (busy.value) return
  if (start && creating.value && projectRoute.value === code) {
    clearSelection()
    newKey.value++
    return
  }
  void router.push({ path: '/me/conversations', query: {
    ...(id ? { id } : {}), ...(code ? { projectCode: code } : {}), ...(start ? { new: '1' } : {}),
    ...(!start && query.value ? { q: query.value } : {}), ...(route.query.mobile === '1' ? { mobile: '1' } : {}),
  } })
}
async function read(id: string, more = false) {
  if (!id || !platformSessionId.value || loading.value) return
  if (!more) clearSelection()
  detailRequest?.abort()
  const request = detailRequest = new AbortController()
  opening.value = id
  detailBusy.value = true
  detailError.value = ''
  const previous = more ? detail.value : undefined
  try {
    const credentials = connections.value.filter(c => !project.value || c.profile.projectCode === project.value)
    const page = await getPersonalConversation(id, credentials, request.signal, previous?.nextBefore || undefined)
    if (request.signal.aborted) return
    if (id !== page.conversation.id && id !== page.conversation.sessionId) throw new Error()
    if (previous && previous.conversation.id === page.conversation.id && previous.revision === page.revision) {
      page.messages = [...page.messages, ...previous.messages]
    } else if (previous) {
      await read(id)
      return
    }
    detail.value = page
  } catch {
    if (request.signal.aborted) return
    detail.value = undefined
    detailError.value = '暂时无法打开这段对话。请检查业务登录和访问权限，或刷新列表。'
  } finally {
    if (!request.signal.aborted) detailBusy.value = false
  }
}
async function refresh(more = false, autoSelect = false) {
  if (!platformSessionId.value || loading.value) return
  listRequest?.abort()
  const request = listRequest = new AbortController()
  listBusy.value = true
  listError.value = ''
  if (!more) { rows.value = []; next.value = '' }
  try {
    const page = await listPersonalConversations({
      projectCode: project.value || undefined, q: query.value.trim() || undefined,
      before: more && next.value || undefined,
    }, request.signal, connections.value)
    if (request.signal.aborted) return
    rows.value = more ? [...rows.value, ...page.items] : page.items
    if (liveId.value && !newThreadId.value && activeItem.value?.id) {
      const original = draft.value
      draft.value = ''
      newThreadId.value = activeItem.value.id
      draft.value = original
    }
    available.value = page.available || []
    if (currentCode.value && !available.value.includes(currentCode.value)) {
      clearSelection()
      notice.value = '业务身份或授权已变化，请重新连接。'
    }
    next.value = page.nextBefore || ''
    if (autoSelect && !opened.value && rows.value[0] && !window.matchMedia('(max-width: 780px)').matches) {
      void read(rows.value[0].id)
    }
  } catch {
    if (!request.signal.aborted) {
      listError.value = '对话列表加载失败，请重试。'
      if (!more && !live.value && !liveId.value) available.value = []
    }
  } finally {
    if (!request.signal.aborted) listBusy.value = false
  }
}
function sync() {
  clearTimeout(timer)
  listRequest?.abort()
  clearSelection()
  rows.value = []; next.value = ''; available.value = []
  listError.value = ''; listBusy.value = false
  project.value = projectRoute.value
  query.value = parameter(route.query.q).slice(0,128)
  if (!platformSessionId.value || loading.value) return
  if (creating.value && project.value) selectSystem(project.value)
  void refresh(false, true)
  if (!creating.value && activeRoute.value) void read(activeRoute.value)
}

watch([platformSessionId, loading], () => drafts.clear(), { flush: 'sync' })
watch([platformSessionId, loading, projectRoute, activeRoute, creating, () => route.query.q], sync, { immediate: true })
const removeBusyGuard = router.beforeEach(to => !(busy.value && to.path === '/me/conversations'))
function search(value: string) {
  query.value = value
  clearTimeout(timer)
  listRequest?.abort()
  if (!opened.value) clearSelection()
  timer = setTimeout(() => void refresh(false, true), 280)
}
function filter(value: string) {
  if (busy.value) return
  if (creating.value) return navigate('', true, value)
  project.value = value
  void router.replace({ path: '/me/conversations', query: { ...(value ? { projectCode: value } : {}), ...(query.value ? { q: query.value } : {}),
    ...(route.query.mobile === '1' ? { mobile: '1' } : {}) } })
}
function getToken() {
  if (!currentConnection.value || !platformSessionId.value) return Promise.reject(new Error('请重新连接业务系统。'))
  return Promise.resolve(currentConnection.value.token)
}
async function resume(token: string, signal: AbortSignal) {
  if (!detail.value?.canResume || !currentConnection.value || signal.aborted) throw new Error()
  return resumePersonalConversation(detail.value, currentConnection.value, token, signal)
}
function resumeFailed() {
  const id = selected.value?.id
  clearSelection()
  if (id) void read(id)
  notice.value = '暂时无法接续。对话可能在其他页面处理中，或登录已变更。请先核对原对话。'
}
function expire(unsent?: string) {
  const token = currentConnection.value?.token
  if (token && unsent) draft.value = unsent
  if (token) expireConnection(token)
  clearSelection()
  notice.value = '业务登录已失效，请重新连接。'
  void refresh()
}
function completed(id?: string) {
  if (id) liveId.value = id
  void refresh()
}
function cleared() {
  draft.value = ''
  liveId.value = newThreadId.value = ''
  if (detail.value) detail.value = { ...detail.value, messages: [], canResume: false,
    conversation: { ...detail.value.conversation, id: '', title: '新对话', preview: '', sessionId: '' } }
  void refresh()
}
function onVisible() {
  if (document.visibilityState !== 'visible' || busy.value) return
  void refresh()
  if (selected.value && !live.value) void read(selected.value.id)
}
onMounted(() => document.addEventListener('visibilitychange', onVisible))
onBeforeUnmount(() => {
  removeBusyGuard()
  drafts.clear()
  document.removeEventListener('visibilitychange', onVisible)
  listRequest?.abort(); detailRequest?.abort(); clearTimeout(timer)
})
</script>

<template>
  <WorkbenchPage class="my-conversations">
    <WorkHeader title="我的对话">
      <template #new-action>
        <LiquidGlassButton type="primary" source="wallpaper" :icon="Plus" :disabled="busy" @click="navigate('', true)">
          新对话
        </LiquidGlassButton>
      </template>
    </WorkHeader>
    <LiquidGlassCard source="wallpaper" class="conversation-layout" :class="{ opened }">
      <section class="conversation-rail" aria-label="对话列表">
        <div class="conversation-filters">
          <LiquidGlassInput :model-value="query" :disabled="busy" aria-label="搜索对话内容" placeholder="搜索对话内容"
            :prefix-icon="Search" clearable :maxlength="128" @update:model-value="search" />
          <LiquidGlassSelect :model-value="project" :disabled="busy" aria-label="按业务系统筛选" placeholder="全部系统"
            @update:model-value="filter">
            <el-option label="全部系统" value="" />
            <el-option v-for="system in systems" :key="system.code" :label="system.name" :value="system.code" />
          </LiquidGlassSelect>
        </div>
        <div class="conversation-list" :aria-busy="loading || listBusy">
          <template v-for="(item,i) in rows" :key="item.id">
            <h3 v-if="!i || dateLabel(item.updatedAt) !== dateLabel(rows[i-1].updatedAt)">{{ dateLabel(item.updatedAt) }}</h3>
            <button type="button" class="conversation-item" :disabled="busy"
              :aria-current="item.id === activeItem?.id ? 'true' : undefined" @click="navigate(item.id)">
              <SystemIcon :code="item.projectCode" />
              <span class="conversation-copy">
                <b :title="item.title">{{ item.title }}</b>
                <small>{{ systemName(item.projectCode) }} · {{ item.agentName || item.agentId }}</small>
              </span>
              <time :datetime="item.updatedAt">{{ formatTime(item.updatedAt) }}</time>
            </button>
          </template>
          <div v-if="listError" class="conversation-state" role="alert">
            {{ listError }}<LiquidGlassButton :icon="Refresh" @click="refresh(!!rows.length, true)">重试</LiquidGlassButton>
          </div>
          <p v-else-if="loading || listBusy" class="conversation-state" role="status">正在加载对话…</p>
          <div v-else-if="!rows.length" class="conversation-state">
            <template v-if="!available.length">
              <b>暂无可用的业务助手</b>请检查业务登录和助手权限。
              <RouterLink to="/me?connectHelp=1">连接业务系统</RouterLink>
            </template>
            <template v-else-if="query">没有匹配的对话，请换个关键词。</template>
            <template v-else>暂无对话<LiquidGlassButton :disabled="busy" @click="navigate('', true)">新对话</LiquidGlassButton></template>
          </div>
          <LiquidGlassButton v-else-if="next" class="more-threads" link @click="refresh(true)">加载更多</LiquidGlassButton>
        </div>
      </section>
      <section class="conversation-reader" aria-label="对话内容">
        <header v-if="opened || selected" class="thread-title">
          <button type="button" class="back" :disabled="busy" aria-label="返回对话列表" @click="navigate()"><ArrowLeft /></button>
          <SystemIcon v-if="currentCode" :code="currentCode" />
          <span class="conversation-copy">
            <b>{{ activeItem?.title || (creating ? '新对话' : '对话记录') }}</b>
            <small v-if="currentCode">{{ systemName(currentCode) }}<template v-if="activeItem"> · {{ activeItem.agentName || activeItem.agentId }}</template></small>
          </span>
          <LiquidGlassButton v-if="currentCode && !creating" link :disabled="busy" :icon="Plus" @click="navigate('', true, currentCode)">新对话</LiquidGlassButton>
        </header>
        <div v-if="notice" class="notice" role="alert">{{ notice }}</div>
        <template v-if="creating">
          <div v-if="loading || (listBusy && !available.length && !liveId)" class="conversation-state" role="status">正在检查可用的助手…</div>
          <div v-else-if="!currentCode" class="conversation-state system-options">
            <b>选择业务系统</b>
            <button type="button" v-for="system in systems.filter(s => available.includes(s.code))" :key="system.code"
              class="conversation-item" @click="navigate('',true,system.code)">
              <SystemIcon :code="system.code" />{{ system.name }}
            </button>
            <RouterLink to="/me?connectHelp=1">连接其他业务系统</RouterLink>
          </div>
          <section v-else-if="currentConnection && available.includes(currentCode)" class="live-chat">
            <WorkbenchAssistant :key="currentCode + ':' + newKey" :system-name="systemName(currentCode)" :get-token="getToken"
              :suggestions="suggestions" @busy="busy = $event" @completed="completed" @expired="expire" @cleared="cleared" />
            <ConversationWork v-if="liveId" :session-id="liveId" />
          </section>
          <div v-else class="conversation-state">
            当前无法使用这个业务助手。请检查业务身份和权限。
            <template v-if="draft">
              <label for="expired-draft">你可以先复制草稿，重新连接后再发送。</label>
              <textarea id="expired-draft" readonly rows="4" :value="draft" />
            </template>
            <RouterLink to="/me?connectHelp=1">连接业务系统</RouterLink>
          </div>
        </template>
        <div v-else-if="detailError" class="conversation-state" role="alert">
          {{ detailError }}
          <LiquidGlassButton v-if="opening" @click="read(opening)">重试</LiquidGlassButton>
          <RouterLink to="/me?connectHelp=1">连接业务系统</RouterLink>
        </div>
        <section v-else-if="detail && live && currentConnection" class="live-chat">
          <EmployeeAssistant :get-token="getToken" :resume="resume" business-only @busy="busy = $event"
            @completed="completed" @cleared="cleared" @expired="expire" @resume-failed="resumeFailed" />
          <ConversationWork v-if="liveId || selected?.sessionId" :session-id="liveId || detail.conversation.sessionId" />
        </section>
        <template v-else-if="detail">
          <small v-if="stamp" class="thread-stamp">{{ stamp }}</small>
          <button v-if="detail.nextBefore" type="button" class="previous" :disabled="detailBusy" @click="read(detail.conversation.id,true)">
            {{ detailBusy ? '正在加载…' : '查看更早的消息' }}
          </button>
          <ConversationView :key="detail.conversation.id" class="read-transcript" :snapshot="transcript" hide-composer
            surface="embed" chrome="inline" :atmosphere="false" :assistant-label="detail.conversation.agentName || '助手'" />
          <ConversationWork :session-id="detail.conversation.sessionId" />
          <footer class="history-footer">
            <template v-if="detail.canResume && currentConnection">
              <small>继续后，原页面将不能再发送消息。</small>
              <LiquidGlassButton type="primary" :disabled="detailBusy" @click="live = true">继续对话</LiquidGlassButton>
            </template>
            <template v-else>
              <small>{{ detail.reason || '仅可回看。请回原业务系统继续。' }}</small>
              <a v-if="systemUrl" :href="systemUrl" target="_blank" rel="noopener noreferrer">回原系统</a>
              <LiquidGlassButton :disabled="busy" @click="navigate('', true, currentCode)">新对话</LiquidGlassButton>
            </template>
          </footer>
        </template>
        <div v-else-if="detailBusy || loading || listBusy" class="conversation-state" role="status">正在读取对话…</div>
        <div v-else class="conversation-state">
          <ChatDotRound aria-hidden="true" />
          {{ rows.length ? '从左侧选择一段对话' : '在已连接的业务系统中开始对话' }}
          <LiquidGlassButton v-if="available.length" @click="navigate('', true)">开始对话</LiquidGlassButton>
          <RouterLink v-else to="/me?connectHelp=1">连接业务系统</RouterLink>
        </div>
      </section>
    </LiquidGlassCard>
  </WorkbenchPage>
</template>

<style scoped lang="scss">
.my-conversations { height: 100%; min-height: min(480px, 80dvh); }
.conversation-layout {
  display: grid;
  grid-template-columns: clamp(285px, 26vw, 365px) minmax(0, 1fr);
  flex: 1 1 0;
  min-height: 0;
  padding: 0;
  overflow: hidden;
}
.conversation-rail, .conversation-reader, .live-chat {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}
.conversation-rail { border-inline-end: 1px solid var(--border-divider); }
.conversation-reader { background: var(--surface-glass-inset); }
.conversation-reader :deep(aside[aria-label="关联工作"]) {
  flex: 0 1 auto;
  max-height: min(220px,25dvh);
  padding: 10px 18px;
  overflow: auto;
  border-top: 1px solid var(--border-divider);
  font-size: 13px;
}
.conversation-filters {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(104px, 38%);
  align-items: center;
  gap: var(--layout-control-gap);
  padding: 18px 14px 10px;
  :deep(.liquid-glass-control) { min-width: 0; }
}
.conversation-list { padding: 0 12px 18px; overflow: auto; scrollbar-width: thin; }
.conversation-list h3 { margin: 12px 10px 5px; font-size: 12px; font-weight: 600; color: var(--text-muted); }
.conversation-item, .thread-title, .history-footer {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  color: var(--text-primary);
}
.conversation-item {
  background: transparent;
  width: 100%;
  margin-block: 2px;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  padding: 11px;
  cursor: pointer;
  text-align: left;
  font: inherit;
  &:hover { background: var(--surface-hover); }
  &[aria-current] {
    background: var(--surface-glass-selected);
    box-shadow: var(--inner-highlight);
    border-color: color-mix(in srgb, var(--brand-primary) 26%, transparent);
  }
  time { align-self: flex-start; color: var(--text-muted); font-size: 11px; white-space: nowrap; }
}
.conversation-item { --icon-size: 32px; }
.conversation-copy {
  min-width: 0;
  flex: 1;
  display: grid;
  gap: 4px;
  font-size: 14px;
  line-height: 1.35;
  b,small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  b { font-weight: 600; }
}
small { color: var(--text-secondary); font-size: 12px; line-height: 1.6; }
.thread-title, .history-footer { flex: none; padding: 15px 22px; }
.thread-title { border-bottom: 1px solid var(--border-divider); b { font-size: 16px; } }
.history-footer {
  border-top: 1px solid var(--border-divider);
  justify-content: space-between;
  flex-wrap: wrap;
  small { flex: 1 1 120px; }
  a { color: var(--brand-on-surface); font-size: 13px; }
}
.back, .previous {
  font: inherit;
  border: 0;
  background: transparent;
  color: var(--brand-on-surface);
  cursor: pointer;
  padding: 8px;
}
.back { display: none; svg { width: 18px; height: 18px; } }
.previous { font-size: 12px; }
.more-threads { margin-block: 8px; }
.conversation-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  min-height: 110px;
  padding: 24px 12px;
  gap: var(--layout-section-gap);
  color: var(--text-secondary);
  font-size: 14px;
  line-height: 1.65;
  > svg { width: 36px; height: 36px; color: var(--brand-primary); }
  a { color: var(--brand-on-surface); }
}
.system-options { width: min(360px, 100%); align-self: center; overflow: auto; justify-content: flex-start; }
.conversation-reader > .conversation-state { flex: 1; }
.conversation-reader .notice { padding: 10px 16px; color: var(--status-warning); font-size: 13px; }
.thread-stamp { text-align: center; padding: 12px 0 0; color: var(--text-muted); }
#expired-draft { max-width: 90%; width: 420px; padding: 10px; background: var(--surface-solid-control); color: var(--text-primary); border-radius: var(--radius-md); border: 1px solid var(--border-divider); font: inherit; }
.conversation-reader .read-transcript { background: transparent; }
.live-chat, .conversation-reader .read-transcript { flex: 1 1 0; min-height: 0; }
.live-chat {
  overflow: auto;
  :deep(.workbench-assistant), :deep(.employee-assistant) { flex: 1; height: auto; min-height: 0; border-radius: 0; }
  :deep(.workbench-assistant:not(.has-conversation)) { overflow: auto; }
  :deep(.workbench-assistant.has-conversation) { display: flex; flex-direction: column; }
}
button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -2px; }
button:disabled { opacity: .65; cursor: default; }
@media (max-width: 1100px) {
  .conversation-layout { grid-template-columns: 255px minmax(0, 1fr); }
  .conversation-filters { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 780px) {
  .conversation-layout { grid-template-columns: minmax(0, 1fr); }
  .conversation-layout:not(.opened) .conversation-reader, .conversation-layout.opened .conversation-rail { display: none; }
  .conversation-filters { grid-template-columns: minmax(0, 1fr) minmax(106px, 36%); }
  .back { display: grid; }
  .thread-title, .history-footer { padding: 10px; gap: 6px; }
  .thread-title .system-icon { display: none; }
  .thread-title b { font-size: 14px; }
}
</style>
