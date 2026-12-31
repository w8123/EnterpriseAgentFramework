<template>
  <div class="office-files" data-reachai-part="office-files" :aria-busy="isBusy">
    <button type="button" class="office-toggle" :class="{ 'is-open': panelOpen, 'has-selection': selectedIds.length > 0 }" :aria-expanded="panelOpen" :aria-controls="panelElementId" aria-label="办公文件" title="办公文件" :disabled="props.disabled || isBusy" @click="togglePanel">
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="m21.44 11.05-9.19 9.19a6 6 0 0 1-8.49-8.49l8.57-8.57A4 4 0 1 1 18 8.84l-8.59 8.57a2 2 0 0 1-2.83-2.83l8.49-8.48" />
      </svg>
      <span class="office-sr-only">办公文件</span>
      <span v-if="selectedIds.length" class="office-badge">{{ selectedIds.length }}</span>
    </button>
    <div v-if="panelOpen" :id="panelElementId" class="office-panel" role="region" aria-label="办公文件">
      <div class="office-head">
        <div class="office-tabs" role="tablist" aria-label="办公文件分类">
          <button v-for="(tab, tabIndex) in TabItems" :key="tab.key" :id="`${panelElementId}-tab-${tab.key}`" type="button" role="tab" class="office-tab" :class="{ 'is-active': activeTab === tab.key }" :aria-selected="activeTab === tab.key" :aria-controls="`${panelElementId}-panel-${tab.key}`" :tabindex="activeTab === tab.key ? 0 : -1" :disabled="props.disabled" @click="switchTab(tab.key)" @keydown="handleTabKeydown($event, tabIndex)">{{ tab.label }}</button>
        </div>
        <button type="button" class="office-close" :disabled="props.disabled || isBusy" aria-label="关闭办公文件" title="关闭" @click="togglePanel">×</button>
      </div>
      <div :id="`${panelElementId}-panel-${activeTab}`" class="office-body" role="tabpanel" :aria-labelledby="`${panelElementId}-tab-${activeTab}`">
        <div class="office-toolbar">
          <span class="office-summary">已选 {{ selectedIds.length }} / {{ files.length }}</span>
          <template v-if="activeTab === 'current'">
            <button ref="uploadButton" type="button" class="office-btn" :disabled="props.disabled || isBusy" @click="fileInputRef?.click()">上传文件</button>
            <input ref="fileInputRef" class="office-input-hidden" type="file" multiple :accept="AcceptedExtensions" :disabled="props.disabled || isBusy" aria-label="上传办公文件" @change="handleFileChange" />
          </template>
        </div>
        <div v-if="errorMessage" class="office-error" role="alert">{{ errorMessage }}</div>
        <div v-else-if="notice" class="office-meta office-notice" role="status">{{ notice }}</div>
        <template v-if="activeTab === 'current'">
          <p v-if="!files.length" class="office-empty">{{ isBusy ? '加载中…' : '暂无办公文件' }}</p>
          <ul v-else class="office-list" aria-label="办公文件列表">
            <li v-for="artifact in files" :key="artifact.id" class="office-item" :class="{ 'is-selected': selectedIds.includes(artifact.id) }">
              <label class="office-check"><input type="checkbox" :checked="selectedIds.includes(artifact.id)" :disabled="props.disabled || isBusy" :aria-label="`选择 ${artifact.name}`" @change="toggleSelect(artifact)" /><span class="office-name" :title="artifact.name">{{ artifact.name }}</span></label>
              <span class="office-meta">{{ artifact.kind === 'OUTPUT' ? '生成' : '上传' }}<template v-if="artifact.version"> · v{{ artifact.version }}</template><template v-if="formatBytes(artifact.size)"> · {{ formatBytes(artifact.size) }}</template></span>
              <div class="office-actions">
                <button type="button" class="office-link" :disabled="props.disabled || isBusy" :aria-label="`下载 ${artifact.name}`" @click="downloadArtifact(artifact)">下载</button>
                <button type="button" class="office-link" :disabled="props.disabled || isBusy" :aria-expanded="sharingFileId === artifact.id" :aria-label="`分享 ${artifact.name}`" @click="toggleShareBox(artifact)">分享</button>
                <button type="button" class="office-link is-danger" :disabled="props.disabled || isBusy" :aria-label="`删除 ${artifact.name}`" @click="deleteArtifact(artifact)">删除</button>
              </div>
              <div v-if="sharingFileId === artifact.id" class="office-share">
                <input v-model="recipientInput" type="text" class="office-share-input" placeholder="输入同项目员工ID" :aria-label="`分享 ${artifact.name} 接收人员工ID`" :disabled="props.disabled || isBusy" @keydown.enter.prevent="confirmShare(artifact)" @keydown.escape.prevent="cancelShare" />
                <button type="button" class="office-btn" :disabled="props.disabled || isBusy" :aria-label="`确认分享 ${artifact.name}`" @click="confirmShare(artifact)">确认分享</button>
                <button type="button" class="office-link" :disabled="props.disabled || isBusy" :aria-label="`取消分享 ${artifact.name}`" @click="cancelShare">取消</button>
                <span class="office-meta">24小时独立副本，删除不撤回</span>
              </div>
            </li>
          </ul>
        </template>
        <template v-else>
          <p v-if="!activeRemoteFiles.length" class="office-empty">{{ isBusy ? '加载中…' : activeTab === 'inbox' ? '暂无同事分享' : '暂无定时报表' }}</p>
          <ul v-else class="office-list" :aria-label="activeTab === 'inbox' ? '同事分享列表' : '定时报表列表'">
            <li v-for="artifact in activeRemoteFiles" :key="artifact.id" class="office-item">
              <span class="office-name office-remote-name" :title="artifact.name">{{ artifact.name }}</span>
              <span class="office-meta">{{ artifact.kind === 'OUTPUT' ? '生成' : '上传' }}<template v-if="artifact.version"> · v{{ artifact.version }}</template><template v-if="formatBytes(artifact.size)"> · {{ formatBytes(artifact.size) }}</template></span>
              <div class="office-actions">
                <button type="button" class="office-link" :disabled="props.disabled || isBusy" :aria-label="`接收 ${artifact.name}`" @click="receiveRemoteArtifact(activeTab, artifact)">接收</button>
                <button type="button" class="office-link is-danger" :disabled="props.disabled || isBusy" :aria-label="`忽略 ${artifact.name}`" @click="dismissRemoteArtifact(activeTab, artifact)">忽略</button>
              </div>
            </li>
          </ul>
        </template>
      </div>
    </div>
  </div>
</template>
<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
interface Artifact { id: string; name: string; size: number; kind: 'UPLOAD' | 'OUTPUT'; version: number; createdAt: number; expiresAt: number; skill?: string; runId?: string; inputIds: string[] }
type RemoteBox = 'inbox' | 'reports'
type TabKey = 'current' | RemoteBox
const props = withDefaults(defineProps<{ apiBase?: string; ensureSession: () => Promise<string>; resolveToken: () => Promise<string>; sessionId?: string; disabled?: boolean; refresh?: number }>(), { apiBase: '', sessionId: '', disabled: false, refresh: 0 })
const emit = defineEmits<{ (event: 'select', ids: string[] | undefined): void; (event: 'select-items', items: Array<{ id: string; name: string }>): void; (event: 'busy', active: boolean): void }>()
const MaxSelectedFiles = 8, AcceptedExtensions = '.xlsx,.docx,.pptx,.csv,.txt,.json,.png,.pdf'
const TabItems: ReadonlyArray<{ key: TabKey; label: string }> = [{ key: 'current', label: '当前对话' }, { key: 'inbox', label: '同事分享' }, { key: 'reports', label: '定时报表' }]
const panelElementId = `office-panel-${Math.random().toString(36).slice(2, 8)}`
const panelOpen = ref(false), activeTab = ref<TabKey>('current'), files = ref<Artifact[]>([]), inboxFiles = ref<Artifact[]>([]), reportFiles = ref<Artifact[]>([])
const selectedIds = ref<string[]>([]), sharingFileId = ref(''), recipientInput = ref('')
const notice = ref('')
const errorMessage = ref(''), busyCount = ref(0), internalSessionId = ref(props.sessionId || '')
const fileInputRef = ref<HTMLInputElement | null>(null), isBusy = computed(() => busyCount.value > 0)
const uploadButton = ref<HTMLButtonElement | null>(null)
const activeRemoteFiles = computed(() => (activeTab.value === 'inbox' ? inboxFiles.value : reportFiles.value))
let unmounted = false, sessionEpoch = 0, listSequence = 0, currentLoaded = false, lastEmittedSignature = 'undefined'
let sessionPromise: Promise<string> | null = null
const normalizeName = (name: string) => (name || '').trim().toLowerCase()
const getExistingSessionId = () => props.sessionId || internalSessionId.value
function buildFilesUrl(targetId: string, ...segments: string[]): string {
  let base = props.apiBase || ''
  while (base.endsWith('/')) base = base.slice(0, -1)
  const suffix = segments.map((segment) => `/${encodeURIComponent(segment)}`).join('')
  return `${base}/chat/sessions/${encodeURIComponent(targetId)}/files${suffix}`
}
async function buildAuthHeaders(): Promise<Record<string, string>> {
  const token = await props.resolveToken()
  return token ? { Authorization: token.startsWith('Bearer ') ? token : `Bearer ${token}` } : {}
}
async function requestEnvelope<DataType>(url: string, init: RequestInit): Promise<DataType> {
  const response = await fetch(url, init), payload = await response.json().catch(() => null)
  if (response.status === 503) throw new Error('办公文件服务未启用或暂时不可用，请联系管理员')
  if (!response.ok || !payload || payload.code !== 200) throw new Error(payload?.message || `请求失败 (${response.status})`)
  return payload.data as DataType
}
async function resolveSessionId(epoch: number): Promise<string> {
  const existing = getExistingSessionId()
  if (existing) return existing
  if (!sessionPromise) sessionPromise = props.ensureSession().finally(() => { sessionPromise = null })
  const createdId = await sessionPromise
  if (!createdId) throw new Error('创建会话失败')
  if (!unmounted && epoch === sessionEpoch) { internalSessionId.value = createdId; currentLoaded = true }
  return createdId
}
async function runTask(fallback: string, worker: (epoch: number) => Promise<void>, isCurrent?: () => boolean) {
  const epoch = sessionEpoch
  errorMessage.value = ''
  notice.value = ''
  if (++busyCount.value === 1 && !unmounted) emit('busy', true)
  try { await worker(epoch) } catch (failure) {
    if (!unmounted && epoch === sessionEpoch && (!isCurrent || isCurrent())) errorMessage.value = failure instanceof Error && failure.message ? failure.message : fallback
  } finally {
    busyCount.value = Math.max(0, busyCount.value - 1)
    if (busyCount.value === 0 && !unmounted) emit('busy', false)
  }
}
function emitSelection(nextValue: string[] | undefined) {
  if (unmounted) return
  const payload = nextValue ? [...nextValue] : undefined, signature = payload ? JSON.stringify(payload) : 'undefined'
  const byId = new Map(files.value.map((item) => [item.id, item.name]))
  emit('select-items', (payload || []).map((id) => ({ id, name: byId.get(id) || id })))
  if (signature !== lastEmittedSignature) { lastEmittedSignature = signature; emit('select', payload) }
}
function removeSelected(id: string) {
  if (props.disabled || !selectedIds.value.includes(id)) return
  selectedIds.value = selectedIds.value.filter((item) => item !== id)
  emitSelection(selectedIds.value)
}
async function openPanel() {
  if (props.disabled || isBusy.value) return
  const epoch = sessionEpoch
  if (!panelOpen.value) await togglePanel()
  else if (activeTab.value !== 'current') await switchTab('current')
  await nextTick()
  if (!unmounted && epoch === sessionEpoch && panelOpen.value) uploadButton.value?.focus()
}
const formatBytes = (bytes?: number) => typeof bytes !== 'number' || Number.isNaN(bytes) || bytes < 0 ? '' : bytes < 1024 ? `${bytes} B` : bytes < 1048576 ? `${(bytes / 1024).toFixed(1)} KB` : `${(bytes / 1048576).toFixed(1)} MB`
function withoutSameName(targetName: string, excludeId?: string): string[] {
  const key = normalizeName(targetName), byId = new Map(files.value.map((item) => [item.id, item]))
  return selectedIds.value.filter((id) => id !== excludeId && normalizeName(byId.get(id)?.name || '') !== key)
}
function normalizeArtifacts(loaded: Artifact[]): Artifact[] {
  const byId = new Map<string, Artifact>()
  for (const item of Array.isArray(loaded) ? loaded : []) if (item?.id) byId.set(item.id, item)
  return Array.from(byId.values())
}
function applyLoadedFiles(loaded: Artifact[]) {
  files.value = normalizeArtifacts(loaded)
  currentLoaded = true
  const validIds = new Set(files.value.map((item) => item.id))
  selectedIds.value = selectedIds.value.filter((id) => validIds.has(id))
  if (panelOpen.value) emitSelection(selectedIds.value)
}
async function loadFiles(targetId: string) {
  const sequence = ++listSequence, stillLatest = () => sequence === listSequence
  await runTask('获取文件列表失败', async (epoch) => {
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch || !stillLatest()) return
    const list = await requestEnvelope<Artifact[]>(buildFilesUrl(targetId), { method: 'GET', headers })
    if (!unmounted && epoch === sessionEpoch && stillLatest()) applyLoadedFiles(list)
  }, stillLatest)
}
async function loadRemoteFiles(box: RemoteBox) {
  const sequence = ++listSequence, stillLatest = () => sequence === listSequence
  await runTask(box === 'inbox' ? '获取同事分享失败' : '获取定时报表失败', async (epoch) => {
    const activeId = await resolveSessionId(epoch)
    if (unmounted || epoch !== sessionEpoch || !stillLatest()) return
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch || !stillLatest()) return
    const list = await requestEnvelope<Artifact[]>(buildFilesUrl(activeId, box), { method: 'GET', headers })
    if (unmounted || epoch !== sessionEpoch || !stillLatest()) return
    if (box === 'inbox') inboxFiles.value = normalizeArtifacts(list)
    else reportFiles.value = normalizeArtifacts(list)
  }, stillLatest)
}
async function switchTab(nextTab: TabKey) {
  if (props.disabled || activeTab.value === nextTab) return
  errorMessage.value = ''
  notice.value = ''
  cancelShare()
  activeTab.value = nextTab
  if (nextTab === 'current') {
    listSequence += 1
    if (!currentLoaded && getExistingSessionId()) await loadFiles(getExistingSessionId())
    return
  }
  await loadRemoteFiles(nextTab)
}
function handleTabKeydown(event: KeyboardEvent, tabIndex: number) {
  if (props.disabled) return
  let nextIndex = -1
  if (event.key === 'ArrowRight') nextIndex = (tabIndex + 1) % TabItems.length
  else if (event.key === 'ArrowLeft') nextIndex = (tabIndex + TabItems.length - 1) % TabItems.length
  else if (event.key === 'Home') nextIndex = 0
  else if (event.key === 'End') nextIndex = TabItems.length - 1
  if (nextIndex < 0) return
  event.preventDefault()
  const tabs = (event.currentTarget as HTMLElement | null)?.parentElement?.querySelectorAll<HTMLButtonElement>('[role="tab"]')
  tabs?.[nextIndex]?.focus()
  void switchTab(TabItems[nextIndex].key)
}
async function togglePanel() {
  if (props.disabled) return
  errorMessage.value = ''
  notice.value = ''
  if (panelOpen.value) {
    panelOpen.value = false; listSequence += 1; currentLoaded = false; activeTab.value = 'current'
    cancelShare(); selectedIds.value = []; emitSelection(undefined); return
  }
  panelOpen.value = true; activeTab.value = 'current'; emitSelection(selectedIds.value)
  if (getExistingSessionId()) await loadFiles(getExistingSessionId())
}
async function handleFileChange(event: Event) {
  const input = event.target as HTMLInputElement | null, picked = input?.files ? Array.from(input.files) : []
  if (input) input.value = ''
  if (!picked.length || props.disabled) return
  const batch = new Map<string, File>()
  for (const rawFile of picked) {
    if (rawFile.size > 4194304) { errorMessage.value = '单个文件不能超过 4 MiB'; return }
    batch.set(normalizeName(rawFile.name), rawFile)
  }
  const retained = files.value.filter((file) => selectedIds.value.includes(file.id) && !batch.has(normalizeName(file.name)))
  const total = [...retained, ...batch.values()].reduce((size, file) => size + file.size, 0)
  if (retained.length + batch.size > 8 || total > 8388608) { errorMessage.value = '每次最多选择 8 个文件，共 8 MiB'; return }
  await runTask('上传文件失败', async (epoch) => {
    const activeId = await resolveSessionId(epoch)
    if (unmounted || epoch !== sessionEpoch) return
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch) return
    for (const rawFile of batch.values()) {
      const formData = new FormData()
      formData.append('file', rawFile)
      const created = await requestEnvelope<Artifact>(buildFilesUrl(activeId), { method: 'POST', headers, body: formData })
      if (unmounted || epoch !== sessionEpoch) return
      listSequence += 1
      files.value = files.value.some((item) => item.id === created.id) ? files.value.map((item) => (item.id === created.id ? created : item)) : [...files.value, created]
      selectedIds.value = [...withoutSameName(created.name, created.id), created.id].slice(-MaxSelectedFiles)
      if (panelOpen.value) emitSelection(selectedIds.value)
    }
  })
}
function toggleSelect(artifact: Artifact) {
  if (props.disabled) return
  errorMessage.value = ''
  notice.value = ''
  if (selectedIds.value.includes(artifact.id)) { selectedIds.value = selectedIds.value.filter((id) => id !== artifact.id); emitSelection(selectedIds.value); return }
  const filtered = withoutSameName(artifact.name)
  if (filtered.length >= MaxSelectedFiles) { errorMessage.value = `最多同时选择 ${MaxSelectedFiles} 个文件`; return }
  if (files.value.filter((file) => filtered.includes(file.id)).reduce((sum, file) => sum + file.size, artifact.size) > 8388608) {
    errorMessage.value = '所选文件合计不能超过 8 MiB'
    return
  }
  selectedIds.value = [...filtered, artifact.id]; emitSelection(selectedIds.value)
}
async function downloadArtifact(artifact: Artifact) {
  const activeId = getExistingSessionId()
  if (!activeId || props.disabled) return
  await runTask('下载文件失败', async (epoch) => {
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch) return
    const response = await fetch(buildFilesUrl(activeId, artifact.id), { method: 'GET', headers })
    if (!response.ok) { const errBody = await response.json().catch(() => null); throw new Error(errBody?.message || `下载失败 (${response.status})`) }
    const blob = await response.blob()
    if (unmounted || epoch !== sessionEpoch) return
    const objectUrl = URL.createObjectURL(blob), anchor = document.createElement('a')
    anchor.href = objectUrl; anchor.download = artifact.name || 'download'
    document.body.appendChild(anchor); anchor.click(); anchor.remove(); URL.revokeObjectURL(objectUrl)
  })
}
function toggleShareBox(artifact: Artifact) {
  if (props.disabled) return
  errorMessage.value = ''
  notice.value = ''
  if (sharingFileId.value === artifact.id) { cancelShare(); return }
  sharingFileId.value = artifact.id
  recipientInput.value = ''
}
function cancelShare() {
  sharingFileId.value = ''
  recipientInput.value = ''
}
async function confirmShare(artifact: Artifact) {
  if (props.disabled) return
  const recipientId = recipientInput.value.trim()
  if (!recipientId) { errorMessage.value = '请输入接收人员工ID'; return }
  await runTask('分享文件失败', async (epoch) => {
    const activeId = await resolveSessionId(epoch)
    if (unmounted || epoch !== sessionEpoch) return
    const authHeaders = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch) return
    await requestEnvelope<boolean>(buildFilesUrl(activeId, artifact.id, 'share'), {
      method: 'POST',
      headers: { ...authHeaders, 'Content-Type': 'application/json' },
      body: JSON.stringify({ recipientId }),
    })
    if (!unmounted && epoch === sessionEpoch && sharingFileId.value === artifact.id) {
      cancelShare()
      notice.value = `已发送副本给 ${recipientId}`
    }
  })
}
async function deleteArtifact(artifact: Artifact) {
  const activeId = getExistingSessionId()
  if (!activeId || props.disabled) return
  if (typeof window !== 'undefined' && typeof window.confirm === 'function' && !window.confirm(`确定删除文件“${artifact.name}”吗？`)) return
  await runTask('删除文件失败', async (epoch) => {
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch) return
    await requestEnvelope<boolean>(buildFilesUrl(activeId, artifact.id), { method: 'DELETE', headers })
    if (unmounted || epoch !== sessionEpoch) return
    listSequence += 1
    if (sharingFileId.value === artifact.id) cancelShare()
    files.value = files.value.filter((item) => item.id !== artifact.id)
    selectedIds.value = selectedIds.value.filter((id) => id !== artifact.id)
    if (panelOpen.value) emitSelection(selectedIds.value)
  })
}
async function receiveRemoteArtifact(tabKey: TabKey, artifact: Artifact) {
  if (tabKey === 'current' || props.disabled) return
  await runTask('接收文件失败', async (epoch) => {
    const activeId = await resolveSessionId(epoch)
    if (unmounted || epoch !== sessionEpoch) return
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch) return
    const received = await requestEnvelope<Artifact>(buildFilesUrl(activeId, tabKey, artifact.id, 'receive'), { method: 'POST', headers })
    if (unmounted || epoch !== sessionEpoch) return
    listSequence += 1
    if (activeTab.value === tabKey) notice.value = `已接收「${received.name}」，请到「当前对话」查看`
    files.value = files.value.some((item) => item.id === received.id) ? files.value.map((item) => (item.id === received.id ? received : item)) : [...files.value, received]
  })
}
async function dismissRemoteArtifact(tabKey: TabKey, artifact: Artifact) {
  if (tabKey === 'current' || props.disabled) return
  await runTask('忽略文件失败', async (epoch) => {
    const activeId = await resolveSessionId(epoch)
    if (unmounted || epoch !== sessionEpoch) return
    const headers = await buildAuthHeaders()
    if (unmounted || epoch !== sessionEpoch) return
    await requestEnvelope<boolean>(buildFilesUrl(activeId, tabKey, artifact.id), { method: 'DELETE', headers })
    if (unmounted || epoch !== sessionEpoch) return
    listSequence += 1
    if (tabKey === 'inbox') inboxFiles.value = inboxFiles.value.filter((item) => item.id !== artifact.id)
    else reportFiles.value = reportFiles.value.filter((item) => item.id !== artifact.id)
  })
}
watch(() => props.sessionId, (nextId, prevId) => {
  if (!prevId && nextId) { internalSessionId.value = nextId; return }
  if ((nextId || '') !== (prevId || '')) {
    sessionEpoch += 1; listSequence += 1; sessionPromise = null; currentLoaded = false
    internalSessionId.value = nextId || ''; panelOpen.value = false; activeTab.value = 'current'
    files.value = []; inboxFiles.value = []; reportFiles.value = []; selectedIds.value = []
    cancelShare(); errorMessage.value = ''; notice.value = ''; emitSelection(undefined)
  }
})
watch(() => props.refresh, (nextVal, prevVal) => {
  if (!panelOpen.value || (nextVal ?? 0) <= (prevVal ?? 0) || !getExistingSessionId()) return
  if (activeTab.value === 'current') void loadFiles(getExistingSessionId())
  else { currentLoaded = false; void loadRemoteFiles(activeTab.value) }
})
onBeforeUnmount(() => { unmounted = true; sessionEpoch += 1; listSequence += 1; sessionPromise = null })
defineExpose({ removeSelected, openPanel })
</script>
<style scoped>
.office-files {
  max-width: 100%;
  box-sizing: border-box;
  font-size: 12.5px;
  color: var(--reachai-chat-text, #0f172a);
  display: inline-flex;
  align-items: center;
}
.office-sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
.office-toggle {
  position: relative;
  align-items: center;
  gap: 5px;
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: border-color 130ms ease, background 130ms ease, color 130ms ease;
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  padding: 0;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--reachai-chat-text-secondary, #64748b);
}
.office-toggle:hover:not(:disabled) {
  border-color: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary, #6366f1);
  background: var(--reachai-chat-surface-muted, #f1f5f9);
}
.office-toggle.is-open,
.office-toggle.has-selection {
  border-color: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 42%, var(--reachai-chat-border, #e2e8f0));
  background: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 8%, var(--reachai-chat-surface, #ffffff));
  color: var(--reachai-chat-primary, #6366f1);
}
.office-badge {
  display: inline-grid;
  place-items: center;
  border-radius: 999px;
  background: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary-contrast, #ffffff);
  font-weight: 700;
  line-height: 1;
  position: absolute;
  top: -2px;
  right: -2px;
  min-width: 15px;
  height: 15px;
  padding: 0 3px;
  font-size: 10px;
}
.office-toggle:disabled, .office-tab:disabled, .office-btn:disabled, .office-link:disabled, .office-close:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.office-panel {
  border: 1px solid var(--reachai-chat-border-strong, rgb(15 23 42 / 0.12));
  border-radius: var(--reachai-chat-card-radius, 12px);
  background: var(--reachai-chat-surface, #ffffff);
  box-shadow: 0 -12px 28px -6px rgb(15 23 42 / 0.16), 0 2px 8px rgb(15 23 42 / 0.06);
  overflow: hidden;
  text-align: left;
  position: absolute;
  left: 0;
  right: 0;
  bottom: calc(100% + 8px);
  z-index: 20;
  margin-top: 0;
}
.office-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 6px 8px 0 10px;
  border-bottom: 1px solid var(--reachai-chat-border, #e2e8f0);
  background: var(--reachai-chat-surface-muted, #f8fafc);
}
.office-tabs {
  display: flex;
  gap: 2px;
  flex-wrap: wrap;
}
.office-tab {
  padding: 6px 8px 8px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--reachai-chat-text-muted, #64748b);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.office-tab.is-active {
  border-bottom-color: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary, #6366f1);
  font-weight: 650;
}
.office-close {
  flex: 0 0 24px;
  width: 24px;
  height: 24px;
  margin-bottom: 4px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--reachai-chat-text-muted, #64748b);
  font-size: 16px;
  line-height: 1;
  cursor: pointer;
}
.office-close:hover:not(:disabled) {
  background: var(--reachai-chat-border, #e2e8f0);
  color: var(--reachai-chat-text, #0f172a);
}
.office-body {
  padding: 9px 11px 10px;
}
.office-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.office-summary, .office-meta {
  font-size: 12px;
  color: var(--reachai-chat-text-muted, #64748b);
  white-space: nowrap;
}
.office-notice {
  display: block;
  margin-top: 6px;
  white-space: normal;
  color: var(--reachai-chat-primary, #6366f1);
}
.office-empty {
  margin: 10px 0 4px;
  font-size: 12px;
  color: var(--reachai-chat-text-muted, #64748b);
  text-align: center;
}
.office-btn {
  padding: 4px 10px;
  border: 1px solid var(--reachai-chat-primary, #6366f1);
  border-radius: 7px;
  background: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary-contrast, #ffffff);
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.office-btn:hover:not(:disabled) {
  background: var(--reachai-chat-primary-deep, #4f46e5);
}
.office-input-hidden { display: none; }
.office-error {
  margin-top: 6px;
  padding: 5px 8px;
  border-radius: 7px;
  border: 1px solid color-mix(in srgb, var(--reachai-chat-danger, #b42318) 25%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 6%, #ffffff);
  color: var(--reachai-chat-danger, #b42318);
  font-size: 12px;
}
.office-list {
  list-style: none;
  margin: 8px 0 0;
  padding: 0;
  max-height: 172px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.office-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 6px 8px;
  border-radius: 8px;
  background: var(--reachai-chat-surface-muted, #f8fafc);
  border: 1px solid var(--reachai-chat-border, #e2e8f0);
}
.office-item.is-selected {
  border-color: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 42%, var(--reachai-chat-border, #e2e8f0));
  background: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 8%, var(--reachai-chat-surface, #ffffff));
}
.office-check {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1 1 140px;
  min-width: 0;
  cursor: pointer;
}
.office-check input {
  margin: 0;
  accent-color: var(--reachai-chat-primary, #6366f1);
}
.office-remote-name { flex: 1 1 140px; min-width: 0; }
.office-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}
.office-actions { display: flex; align-items: center; gap: 6px; }
.office-link {
  padding: 2px 4px;
  border: none;
  background: transparent;
  color: var(--reachai-chat-primary, #6366f1);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.office-link:hover:not(:disabled) { text-decoration: underline; }
.office-link.is-danger { color: var(--reachai-chat-danger, #b42318); }
.office-share {
  flex: 1 0 100%;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding-top: 6px;
  border-top: 1px solid var(--reachai-chat-border, #e2e8f0);
}
.office-share-input {
  flex: 1 1 130px;
  min-width: 0;
  padding: 4px 8px;
  border: 1px solid var(--reachai-chat-border-strong, #cbd5e1);
  border-radius: 6px;
  font: inherit;
  font-size: 12px;
  color: var(--reachai-chat-text, #0f172a);
  background: var(--reachai-chat-surface, #ffffff);
}
.office-share-input:focus {
  outline: none;
  border-color: var(--reachai-chat-primary, #6366f1);
}
</style>
