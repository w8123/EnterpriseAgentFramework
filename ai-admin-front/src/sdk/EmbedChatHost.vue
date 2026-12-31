<template>
  <div class="eaf-chat-host" data-reachai-part="host">
    <div
      v-if="authState.status !== 'ready'"
      class="eaf-chat-auth"
      :class="`is-${authState.status}`"
      :role="authState.status === 'error' ? 'alert' : 'status'"
      aria-live="polite"
    >
      <span>{{ authState.message }}</span>
      <button
        v-if="authState.status === 'error'"
        type="button"
        @click="onAuthenticationRetry"
      >
        {{ locale === 'en-US' ? 'Retry' : '重试' }}
      </button>
    </div>
    <div
      v-if="authState.status === 'ready' && !memoryOpen && !aiToolOpen && showStatusBar"
      class="eaf-chat-statusbar"
      data-reachai-part="status-bar"
    >
      <EmbedPageSharing
        v-if="!hosted && pageAwareness"
        ref="pageSharing"
        :locale="locale"
        :active="authState.status === 'ready'"
        :disabled="clearBlocked"
      />
      <span v-else class="eaf-chat-statusbar__identity">
        <i aria-hidden="true" />
        {{ hosted ? (locale === 'en-US' ? 'Read only · Independent turns' : '本人只读查询 · 每次独立提问')
          : (locale === 'en-US' ? 'Authenticated session' : '本人身份执行') }}
      </span>
      <div
        v-if="!hosted && (showDelegationRequest || (!useShellHeaderMenu && hasMoreMenuItems))"
        class="eaf-chat-tools"
      >
        <label v-if="!hosted && showDelegationRequest" class="eaf-chat-memory-toggle eaf-chat-memory-toggle--check">
          <input v-model="requestDelegation" type="checkbox" :disabled="clearBlocked">
          {{ locale === 'en-US' ? 'Delegate turn' : '请求委派（仅本轮）' }}
        </label>
        <button
          v-if="!useShellHeaderMenu && hasMoreMenuItems"
          type="button"
          class="eaf-chat-memory-toggle eaf-chat-inline-more"
          data-reachai-part="more-button"
          aria-haspopup="menu"
          :aria-expanded="moreMenuOpen"
          :aria-label="locale === 'en-US' ? 'More options' : '更多选项'"
          @click="toggleMoreMenu($event.currentTarget as HTMLElement)"
        >···</button>
      </div>
    </div>
    <div
      v-if="moreMenuOpen && authState.status === 'ready' && !memoryOpen && !aiToolOpen"
      ref="moreMenuRef"
      class="eaf-chat-more-menu"
      :class="{ 'is-inline': !useShellHeaderMenu }"
      data-reachai-part="more-menu"
      role="menu"
      :aria-label="locale === 'en-US' ? 'More options' : '更多选项'"
      @keydown="onMoreMenuKeydown"
      @focusout="onMoreMenuFocusOut"
    >
      <button
        v-if="canSkipMemory"
        type="button"
        role="menuitemcheckbox"
        :aria-checked="skipMemory"
        class="eaf-chat-more-item"
        data-reachai-part="menu-skip-memory"
        :disabled="clearBlocked || optionsLoading"
        @click="skipMemory = !skipMemory; closeMoreMenu(true)"
      >
        <span>{{ skipMemoryLabel }}</span>
        <span class="eaf-chat-memory-check" aria-hidden="true">{{ skipMemory ? '✓' : '' }}</span>
      </button>
      <button
        v-if="hasSession"
        type="button"
        role="menuitem"
        class="eaf-chat-more-item"
        data-reachai-part="menu-clear-context"
        :disabled="clearBlocked"
        @click="onMenuClearContext"
      >
        <span>{{ locale === 'en-US' ? 'Clear context' : '清除上下文' }}</span>
      </button>
      <button
        v-if="!hosted && memoryPanel"
        type="button"
        role="menuitem"
        class="eaf-chat-more-item"
        data-reachai-part="menu-memories"
        @click="onMenuOpenMemories"
      >
        <span>{{ locale === 'en-US' ? 'My memories' : '我的记忆' }}</span>
      </button>
      <button
        v-if="!hosted && aiToolPanel"
        type="button"
        role="menuitem"
        class="eaf-chat-more-item eaf-chat-more-item--ai-tools"
        data-reachai-part="menu-ai-tools"
        @click="onMenuOpenAiTools"
      >
        <span>{{ locale === 'en-US' ? 'Use in my AI tool' : '在我的 AI 工具中使用' }}</span>
      </button>
    </div>
    <div v-if="clearConfirm" class="eaf-chat-auth eaf-chat-auth--confirm" role="group"
      :aria-label="locale === 'en-US' ? 'Confirm context clear' : '确认清除上下文'">
      <span>{{ locale === 'en-US' ? 'Clear the current conversation context? Saved memories and audit records remain.' : '清除当前对话上下文？已保存的记忆和审计记录会保留。' }}</span>
      <div class="eaf-chat-auth__actions">
        <button type="button" :disabled="clearing" @click="clearConfirm = false">{{ locale === 'en-US' ? 'Cancel' : '取消' }}</button>
        <button type="button" class="is-danger" :disabled="clearBlocked" @click="onClearContext">{{ clearing ? (locale === 'en-US' ? 'Clearing…' : '清除中…') : (locale === 'en-US' ? 'Clear' : '清除') }}</button>
      </div>
    </div>
    <div v-if="clearError" class="eaf-chat-auth is-error" role="alert">{{ clearError }}</div>
    <div v-if="navigationError" class="eaf-chat-auth is-error" role="alert">{{ navigationError }}</div>
    <div v-if="modelStatus && authState.status === 'ready'" class="eaf-chat-auth" role="status">
      <span>{{ modelStatus }}</span>
      <button v-if="optionsFailed || noModels" type="button" :disabled="clearBlocked || optionsLoading" @click="retryOptions">
        {{ locale === 'en-US' ? 'Refresh' : '刷新' }}
      </button>
    </div>
    <EmbedBusinessWrites v-if="businessWrites && officeSession && authState.status === 'ready'" :key="officeSession" :suggestion="writeSuggestion"
      v-show="!memoryOpen && !aiToolOpen" :session-id="officeSession" :get-token="() => resolveToken('send')"
      :api-base="apiBase" :disabled="clearBlocked" :locale="locale" />
    <EmbedAiToolPanel
      v-if="!hosted && aiToolOpen"
      :api-base="apiBase"
      :get-token="() => resolveToken('send')"
      :locale="locale"
      @close="closeAiTools"
    />
    <EmbedMemoryPanel
      v-if="!hosted && memoryOpen"
      :api-base="apiBase"
      :get-token="() => resolveToken('send')"
      :locale="locale"
      @close="closeMemories"
    />
    <EmbedShortcutBar
      v-if="!hosted && authState.status === 'ready' && shortcutsEnabled && shortcutsActive"
      v-show="!memoryOpen && !aiToolOpen"
      :api-base="apiBase"
      :get-token="() => resolveToken('send')"
      :route="currentRoute"
      :locale="locale"
      :disabled="clearBlocked"
      @pick="onShortcutPick"
    />
    <ConversationView
      ref="conversationRef"
      class="eaf-chat__conversation"
      :class="{ 'eaf-chat-has-models': models.length }"
      :inert="memoryOpen || aiToolOpen || officeBusy"
      chrome="inline"
      density="compact"
      surface="embed"
      atmosphere
      :snapshot="snapshot"
      :placeholder="placeholder"
      :force-composer-disabled="authState.status !== 'ready' || clearing || officeBusy || optionsLoading || needsModel"
      :resolve-status-hint="resolveEmbedStatusHint"
      :fetch-approval-status="controller.approvalStatus"
      @send="onSend"
      @stop="onStop"
      @retry="onConversationRetry"
      @interaction-submit="onInteractionSubmit"
      @interaction-cancel="onInteractionCancel"
    >
      <template #empty>
        <div class="eaf-chat-welcome" data-reachai-part="welcome">
          <div class="eaf-chat-welcome__eyebrow">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 3l1.85 5.65a2 2 0 0 0 1.28 1.28L20.8 11.8l-5.67 1.87a2 2 0 0 0-1.28 1.28L12 20.6l-1.85-5.65a2 2 0 0 0-1.28-1.28L3.2 11.8l5.67-1.87a2 2 0 0 0 1.28-1.28L12 3z" />
            </svg>
            <span>{{ locale === 'en-US' ? 'AI Workspace Assistant' : '智能工作台助手' }}</span>
          </div>
          <strong class="eaf-chat-welcome__title">
            {{ locale === 'en-US' ? 'Ask in plain language to check data or handle tasks' : '可直接用日常话术查数据、办业务' }}
          </strong>
          <p class="eaf-chat-welcome__desc">
            {{ locale === 'en-US'
              ? 'Results match your permissions on this system. Page operations and business writes ask for confirmation first.'
              : '查询范围与您当前登录权限一致；涉及页面操作或修改数据前会先请您核对确认。' }}
          </p>
        </div>
      </template>
      <template v-if="!hosted" #composer-above>
        <button
          v-if="canSkipMemory && skipMemory"
          type="button"
          class="eaf-chat-memory-toggle eaf-chat-memory-skip"
          data-reachai-part="skip-memory-active"
          :aria-label="locale === 'en-US' ? 'Cancel skipping memory' : '取消本轮不用个人记忆'"
          :disabled="clearBlocked || optionsLoading"
          @click="skipMemory = false"
        >{{ skipMemoryLabel }} <span aria-hidden="true">×</span></button>
        <div v-if="officeSelectedItems.length" class="eaf-chat-file-chips" data-reachai-part="selected-files">
          <span
            v-for="item in officeSelectedItems"
            :key="item.id"
            class="eaf-chat-file-chip"
          >
            <button
              type="button"
              class="eaf-chat-file-chip__name"
              :title="item.name"
              @click="officeFilesRef?.openPanel()"
            >{{ item.name }}</button>
            <button
              type="button"
              class="eaf-chat-file-chip__remove"
              :aria-label="locale === 'en-US' ? `Remove ${item.name}` : `移除 ${item.name}`"
              @click="officeFilesRef?.removeSelected(item.id)"
            >×</button>
          </span>
        </div>
      </template>
      <template #composer-actions-start>
        <select
          v-if="models.length"
          v-model="selectedModel"
          data-reachai-part="model-selector"
          class="eaf-chat-model-selector"
          :aria-label="locale === 'en-US' ? 'Conversation model' : '对话模型'"
          :title="models.find(model => model.id === selectedModel)?.name"
          :disabled="clearBlocked || optionsLoading || authState.status !== 'ready' || clearConfirm"
          @change="modelNotice = ''"
        >
          <option v-if="!selectedModel" value="" disabled>{{ locale === 'en-US' ? 'Choose a model' : '请选择模型' }}</option>
          <option v-for="model in models" :key="model.id" :value="model.id">{{ model.name }}</option>
        </select>
        <EmbedOfficeFiles
          v-if="!hosted"
          v-show="authState.status === 'ready' && !memoryOpen && !aiToolOpen"
          ref="officeFilesRef"
          :key="officeGeneration"
          :api-base="apiBase"
          :ensure-session="ensureHostSession"
          :resolve-token="() => resolveToken('send')"
          :session-id="officeSession"
          :disabled="clearBlocked && !officeBusy"
          :refresh="officeRefresh"
          @select="officeSelection = $event"
          @select-items="officeSelectedItems = $event"
          @busy="officeBusy = $event"
        />
      </template>
    </ConversationView>
  </div>
</template>

<script setup lang="ts">
import { computed, inject, nextTick, onUnmounted, provide, ref, watch } from 'vue'
import { ATTACHMENT_PICKER } from '../conversation/core/attachmentPicker'
import { resultComponents } from '../conversation/renderers/resultView'
import EmbedPageSharing from './EmbedPageSharing.vue'
import {
  ConversationView,
  createConversationController,
  createEmbedTransport,
  createEmptySnapshot,
  textContentOf,
  type ConversationMessage,
  type ConversationSnapshot,
} from '@/conversation/embed'
import type { ConversationEventEnvelope } from '@/conversation/core/conversationEvents'
import type { EafPageBridge } from './eafPageBridge'
import EmbedOfficeFiles from './EmbedOfficeFiles.vue'
import { splitSuggestion, type WriteSuggestion } from '../views/me/businessWriteSuggestion'
import EmbedBusinessWrites from './EmbedBusinessWrites.vue'
import EmbedAiToolPanel from './EmbedAiToolPanel.vue'
import EmbedMemoryPanel from './EmbedMemoryPanel.vue'
import EmbedShortcutBar from './EmbedShortcutBar.vue'
import { buildEafChatSessionPayload, type EafPageDescriptor } from './embedSession'
import { fetchEmbedChatOptions, type EmbedChatOptions } from './embedChatOptions'
import { extractEmbedPublicMetadata } from '@/conversation/core/adapters/adaptEmbedEvent'
import type {
  EafChatAuthState,
  EafChatError,
  EafChatTokenProvider,
  EafChatTokenReason,
  EafChatTokenValue,
} from './eafChat'

interface EmbedChatHostEvent {
  type: string
  data: unknown
  sessionId?: string
  turnId?: string
  terminal?: boolean
}

interface EmbedChatHostMessageResponse {
  answer?: string
  sessionId?: string
  metadata?: Record<string, unknown>
  uiRequest?: unknown
  intentType?: unknown
  toolCalls?: unknown
  turnId?: string
}

const props = withDefaults(defineProps<{
  apiBase: string
  tokenProvider: EafChatTokenProvider
  tokenTimeoutMs?: number
  bridge: EafPageBridge
  page?: EafPageDescriptor
  pageAwareness?: boolean
  placeholder?: string
  locale?: string
  preferStream?: boolean
  strictSession?: boolean
  /** Show the end user's 我的记忆 entry (their own personal memories). */
  memoryPanel?: boolean
  /** Show 在我的 AI 工具中使用: the end user connects their own Claude Code / Codex as themselves. */
  aiToolPanel?: boolean
  businessWrites?: boolean
  /** Standalone hosts provide their own trigger for the same overflow menu. */
  shellHeaderMenu?: boolean
  /** Show 快捷操作 a manager recommended for the current page (主动感知). */
  shortcutsEnabled?: boolean
  showDelegationRequest?: boolean
  onMoreMenuExpandedChange?: (expanded: boolean) => void
  onMoreMenuAvailableChange?: (available: boolean) => void
  onEvent?: (event: EmbedChatHostEvent) => void
  onError?: (error: EafChatError) => void
  onAuthStateChange?: (state: EafChatAuthState) => void
  onTokenChanged?: (token: string) => void
  onSessionChanged?: (sessionId: string) => void
  onUnauthorized?: () => Promise<string | void>
}>(), {
  placeholder: '输入消息',
  locale: 'zh-CN',
  preferStream: true,
  memoryPanel: true,
  aiToolPanel: true,
  shortcutsEnabled: true,
  tokenTimeoutMs: 10_000,
})

const snapshot = ref<ConversationSnapshot>(createEmptySnapshot())
const pageSharing = ref<InstanceType<typeof EmbedPageSharing> | null>(null)
const officeFilesRef = ref<InstanceType<typeof EmbedOfficeFiles> | null>(null)
let interactiveSend = false
const memoryOpen = ref(false)
const aiToolOpen = ref(false)
const moreMenuOpen = ref(false)
const moreMenuRef = ref<HTMLElement | null>(null)
let moreMenuTrigger: HTMLElement | null = null
let aiToolTrigger: HTMLElement | null = null
let memoryTrigger: HTMLElement | null = null
const clearConfirm = ref(false)
const clearError = ref('')
const navigationError = ref('')
const clearing = ref(false)
const sending = ref(false)
const hasSession = ref(false)
const writeSuggestion = ref<WriteSuggestion>()
const officeSession = ref('')
const officeSelection = ref<string[]>()
const officeSelectedItems = ref<Array<{ id: string; name: string }>>([])
const officeRefresh = ref(0)
const officeGeneration = ref(0)
const requestDelegation = ref(false)
const skipMemory = ref(false)
const officeBusy = ref(false)
const useShellHeaderMenu = computed(() => props.shellHeaderMenu === true)
const hosted = ref(false)
const chatOptions = ref<EmbedChatOptions | null>(null)
const optionsLoading = ref(false)
const optionsFailed = ref(false)
const selectedModel = ref('')
const modelNotice = ref('')
const models = computed(() => chatOptions.value?.models ?? [])
const needsModel = computed(() => chatOptions.value?.selectable === true && !selectedModel.value)
const noModels = computed(() => needsModel.value && models.value.length === 0)
const modelStatus = computed(() => {
  const english = props.locale === 'en-US'
  if (optionsFailed.value) return english
    ? 'Assistant options unavailable. Refresh or send with default settings.'
    : '助手选项暂不可用，可刷新或按默认设置发送。'
  if (noModels.value) return english
    ? 'No models are available. Refresh or contact your administrator.'
    : '当前没有可用模型，请刷新或联系管理员。'
  if (needsModel.value) return english
    ? 'Choose an available model before sending.'
    : '请先在下方选择可用模型。'
  return modelNotice.value
})
const canSkipMemory = computed(() => !hosted.value && chatOptions.value?.personalMemoryEnabled === true)
const skipMemoryLabel = computed(() => props.locale === 'en-US' ? 'Skip personal memory this turn' : '本轮不用个人记忆')
const hasMoreMenuItems = computed(() => !hosted.value
  && Boolean(canSkipMemory.value || props.memoryPanel || props.aiToolPanel || hasSession.value))
const showStatusBar = computed(() => hosted.value || props.pageAwareness || props.showDelegationRequest
  || (!useShellHeaderMenu.value && hasMoreMenuItems.value))

watch(hasMoreMenuItems, (available) => {
  props.onMoreMenuAvailableChange?.(available)
  if (!available && moreMenuOpen.value) moreMenuOpen.value = false
}, { immediate: true })

watch(moreMenuOpen, (expanded) => {
  props.onMoreMenuExpandedChange?.(expanded)
  if (typeof window === 'undefined') return
  if (expanded) {
    window.addEventListener('pointerdown', onWindowMoreMenuPointerDown, true)
  } else {
    window.removeEventListener('pointerdown', onWindowMoreMenuPointerDown, true)
  }
})

function onWindowMoreMenuPointerDown(event: PointerEvent) {
  const target = event.target as Node | null
  if (!target) return
  if (moreMenuRef.value?.contains(target) || moreMenuTrigger?.contains(target)) return
  moreMenuOpen.value = false
}

function resetOfficeFiles() {
  requestDelegation.value = false
  skipMemory.value = false
  officeSelection.value = undefined
  officeSelectedItems.value = []
  officeBusy.value = false
  officeGeneration.value++
}
const pageRebinding = ref(false)
const clearBlocked = computed(() => officeBusy.value || clearing.value || sending.value || pageRebinding.value || documentContinuationBusy.value || pageTransferBusy.value
  || ['sending', 'streaming', 'waiting'].includes(snapshot.value.turnStatus))
const authState = ref<EafChatAuthState>({
  phase: 'token',
  status: 'loading',
  reason: 'initial',
  attempt: 0,
  message: props.locale === 'en-US' ? 'Connecting to ReachAI…' : '正在连接 ReachAI…',
})
let sessionId = ''
// Props describe the initial page only. During an SPA navigation the facade
// swaps these bindings after the target page has registered its actions.
let activeBridge = props.bridge
let activePage = props.page
const conversationRef = ref<InstanceType<typeof ConversationView> | null>(null)
const currentRoute = ref(buildEafChatSessionPayload(props.bridge, props.page).route)
// Shortcuts load only once the employee actually opens the chat, so an idle page makes no extra requests.
const shortcutsActive = ref(false)
function syncCurrentRouteFromLocation() {
  const fromBridge = buildEafChatSessionPayload(activeBridge, activePage).route
  if (typeof window !== 'undefined' && window.location) {
    const loc = `${window.location.pathname || '/'}`
    currentRoute.value = loc && loc !== '/' ? loc : fromBridge
    return
  }
  currentRoute.value = fromBridge
}
function onBrowserRouteChange() {
  if (typeof window !== 'undefined' && window.location?.pathname) {
    currentRoute.value = window.location.pathname
  }
}
if (typeof window !== 'undefined') {
  window.addEventListener('popstate', onBrowserRouteChange)
  window.addEventListener('hashchange', onBrowserRouteChange)
}
function activateShortcuts() {
  syncCurrentRouteFromLocation()
  shortcutsActive.value = true
}
let cachedToken = ''
let cachedTokenExpiresAt = 0
let disposed = false
let tokenAttempt = 0
let tokenRequest: Promise<string> | null = null
let tokenAbortController: AbortController | null = null
let rebindAbortController: AbortController | null = null
let continuationAbortController: AbortController | null = null
const attemptedDocumentContinuations = new Set<string>()
const documentContinuationBusy = ref(false)
const pageTransferBusy = ref(false)
let pageTransferAbortController: AbortController | null = null
let optionsAbort: AbortController | undefined
let optionsReady: Promise<void> | undefined
interface SubmittedTurn { message: string; skipMemory: boolean; modelInstanceId?: string }
let lastSubmitted: SubmittedTurn | undefined
let pendingSend: {
  resolve: (value: EmbedChatHostMessageResponse) => void
  reject: (error: unknown) => void
  /** 本轮开始后才允许用终态 settle，避免沿用上一轮 completed 过早 resolve */
  armed: boolean
} | null = null

function updateAuthState(state: EafChatAuthState) {
  authState.value = state
  props.onAuthStateChange?.(state)
}

function resetModel() {
  selectedModel.value = chatOptions.value?.defaultModelInstanceId || ''
  modelNotice.value = ''
}

function discardOptions() {
  optionsAbort?.abort()
  optionsAbort = undefined
  optionsReady = undefined
  optionsLoading.value = false
  optionsFailed.value = false
  chatOptions.value = null
  skipMemory.value = false
  resetModel()
}

// Never cache options across mounts. A renewal can narrow the published model list.
function refreshOptions(token: string) {
  optionsAbort?.abort()
  const request = new AbortController()
  optionsAbort = request
  optionsLoading.value = true
  const timeout = setTimeout(() => request.abort(), 5000)
  const aborted = new Promise<never>((_, reject) => {
    request.signal.addEventListener('abort', () => reject(new DOMException('Request cancelled', 'AbortError')), { once: true })
  })
  optionsReady = Promise.race([fetchEmbedChatOptions(props.apiBase, token, request.signal), aborted])
    .catch(() => undefined)
    .then(options => {
      if (disposed || optionsAbort !== request || token !== cachedToken) return
      optionsFailed.value = options === undefined
      chatOptions.value = options ?? null
      if (!canSkipMemory.value) skipMemory.value = false
      if (!models.value.some(model => model.id === selectedModel.value)) {
        if (selectedModel.value) modelNotice.value = modelChangedMessage()
        selectedModel.value = chatOptions.value?.defaultModelInstanceId || ''
      }
    })
    .finally(() => {
      clearTimeout(timeout)
      if (optionsAbort === request) {
        optionsAbort = undefined
        optionsLoading.value = false
      }
    })
}

function retryOptions() {
  void resolveToken('send').then(token => {
    if (!disposed && !optionsLoading.value) refreshOptions(token)
  }).catch(reportError)
}

function modelChangedMessage() {
  return props.locale === 'en-US'
    ? 'Model options changed. Check the model before sending again.'
    : '可用模型已变化，请核对后重新发送。'
}

function tokenFromProviderValue(value: EafChatTokenValue | void): { token: string; expiresAt: number } {
  const raw = typeof value === 'string' ? value : value?.token
  const explicitExpiresAt = typeof value === 'object' && value
    ? Number(value.expiresAt || 0)
    : 0
  const expiresIn = typeof value === 'object' && value
    ? Number(value.expiresIn || 0)
    : 0
  return {
    token: String(raw || '').trim(),
    expiresAt: explicitExpiresAt > 0
      ? explicitExpiresAt
      : expiresIn > 0
        ? Date.now() + expiresIn * 1000
        : 0,
  }
}

function tokenHttpStatus(error: unknown): number | undefined {
  if (!error || typeof error !== 'object') return undefined
  const value = (error as { httpStatus?: unknown; status?: unknown }).httpStatus
    ?? (error as { status?: unknown }).status
    ?? (error as { response?: { status?: unknown } }).response?.status
  const status = Number(value)
  return Number.isFinite(status) && status > 0 ? status : undefined
}

function tokenError(
  code: string,
  message: string,
  cause?: unknown,
  httpStatus?: number,
): Error & EafChatError {
  const error = new Error(message) as Error & EafChatError
  error.name = 'EafChatTokenError'
  error.code = code
  error.phase = 'token'
  error.retryable = httpStatus !== 403
  error.httpStatus = httpStatus
  error.cause = cause
  return error
}

function normalizeTokenError(error: unknown): Error & EafChatError {
  if (error && typeof error === 'object' && (error as EafChatError).code && (error as EafChatError).phase === 'token') {
    return error as Error & EafChatError
  }
  const status = tokenHttpStatus(error)
  if (status === 401) {
    return tokenError(
      'TOKEN_PROVIDER_UNAUTHORIZED',
      props.locale === 'en-US'
        ? 'Authentication expired. Sign in again and retry.'
        : '身份认证已失效，请重新登录后重试',
      error,
      status,
    )
  }
  if (status === 403) {
    return tokenError(
      'TOKEN_PROVIDER_FORBIDDEN',
      props.locale === 'en-US'
        ? 'This page cannot access the assistant. Ask your administrator to check access and embed settings.'
        : '当前页面无法访问该助手，请联系管理员检查权限与接入设置',
      error,
      status,
    )
  }
  if (status != null && status >= 500) {
    return tokenError(
      'TOKEN_PROVIDER_UNAVAILABLE',
      props.locale === 'en-US'
        ? 'ReachAI is temporarily unavailable. Retry later.'
        : 'ReachAI 暂时不可用，请稍后重试',
      error,
      status,
    )
  }
  if (error instanceof TypeError || (error && typeof error === 'object' && (error as { code?: string }).code === 'ERR_NETWORK')) {
    return tokenError(
      'TOKEN_PROVIDER_NETWORK_ERROR',
      props.locale === 'en-US'
        ? 'Network connection failed. Check your network and retry.'
        : '网络连接失败，请检查网络后重试',
      error,
      status,
    )
  }
  const code = error && typeof error === 'object' ? (error as { code?: unknown }).code : undefined
  if (typeof code === 'string' && !code.startsWith('ERR_') && code !== 'ECONNABORTED') {
    return error as Error & EafChatError
  }
  return tokenError(
    'TOKEN_PROVIDER_FAILED',
    props.locale === 'en-US'
      ? 'Unable to connect to ReachAI. Retry later.'
      : '暂时无法连接 ReachAI，请稍后重试',
    error,
    status,
  )
}

function safeAuthError(error: EafChatError): Omit<EafChatError, 'cause'> {
  return {
    message: error.message,
    code: error.code,
    phase: error.phase,
    httpStatus: error.httpStatus,
    retryable: error.retryable,
  }
}

function navigationInProgressError(): EafChatError {
  return tokenError('PAGE_NAVIGATION_IN_PROGRESS', props.locale === 'en-US'
    ? 'The page is changing. Retry shortly.' : '页面正在切换，请稍后重试')
}

async function resolveToken(reason: EafChatTokenReason, force = false): Promise<string> {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (pageRebinding.value && reason !== 'page-navigation') {
    throw navigationInProgressError()
  }
  const expiring = cachedTokenExpiresAt > 0 && Date.now() + 30_000 >= cachedTokenExpiresAt
  if (cachedToken && !force && !expiring) return cachedToken
  if (tokenRequest) return tokenRequest

  const requestReason: EafChatTokenReason = expiring && reason === 'send' ? 'expiring' : reason

  const attempt = ++tokenAttempt
  const controller = new AbortController()
  tokenAbortController = controller
  updateAuthState({
    phase: 'token',
    status: 'loading',
    reason: requestReason,
    attempt,
    message: props.locale === 'en-US' ? 'Connecting to ReachAI…' : '正在连接 ReachAI…',
  })

  let timeoutHandle: ReturnType<typeof setTimeout> | undefined
  const timeoutMs = Number.isFinite(props.tokenTimeoutMs) && props.tokenTimeoutMs > 0
    ? props.tokenTimeoutMs
    : 10_000
  const pageContext = buildEafChatSessionPayload(activeBridge, activePage)
  const providerContext = {
    reason: requestReason,
    signal: controller.signal,
    attempt,
    sessionId: sessionId || undefined,
    pageKey: pageContext.pageKey,
    pageInstanceId: pageContext.pageInstanceId,
    route: pageContext.route,
    origin: activePage?.origin || (typeof location !== 'undefined' ? location.origin : ''),
  }
  const providerPromise = Promise.resolve().then(async () => {
    if (reason === 'unauthorized' && props.onUnauthorized) {
      const refreshed = await props.onUnauthorized()
      if (refreshed) return refreshed
    }
    return props.tokenProvider(providerContext)
  })
  const timeoutPromise = new Promise<never>((_, reject) => {
    timeoutHandle = setTimeout(() => {
      reject(tokenError(
        'TOKEN_PROVIDER_TIMEOUT',
        props.locale === 'en-US'
          ? 'Connection timed out. Retry.'
          : '连接超时，请重试',
      ))
      controller.abort()
    }, timeoutMs)
  })
  let rejectOnAbort: (() => void) | undefined
  const abortPromise = new Promise<never>((_, reject) => {
    rejectOnAbort = () => reject(new DOMException('The operation was aborted.', 'AbortError'))
    controller.signal.addEventListener('abort', rejectOnAbort, { once: true })
  })

  tokenRequest = Promise.race([providerPromise, timeoutPromise, abortPromise])
    .then((value) => {
      if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
      const next = tokenFromProviderValue(value)
      if (!next.token) {
        throw tokenError(
          'TOKEN_PROVIDER_EMPTY',
          props.locale === 'en-US'
            ? 'Authentication token is unavailable. Retry.'
            : '登录凭证不可用，请重试',
        )
      }
      const nextHosted = next.token.startsWith('hosted.')
      if (nextHosted !== hosted.value) discardOptions()
      hosted.value = nextHosted
      if (hosted.value) {
        requestDelegation.value = memoryOpen.value = aiToolOpen.value = false
        resetOfficeFiles()
      }
      cachedToken = next.token
      cachedTokenExpiresAt = next.expiresAt
      refreshOptions(next.token)
      if (requestReason !== 'page-navigation') props.onTokenChanged?.(next.token)
      updateAuthState({
        phase: 'token',
        status: 'ready',
        reason: requestReason,
        attempt,
      })
      return next.token
    })
    .catch((error) => {
      if (error instanceof DOMException && error.name === 'AbortError' && (disposed || controller.signal.aborted)) throw error
      const normalized = normalizeTokenError(error)
      discardOptions()
      cachedToken = ''
      cachedTokenExpiresAt = 0
      props.onTokenChanged?.('')
      updateAuthState({
        phase: 'token',
        status: 'error',
        reason: requestReason,
        attempt,
        message: normalized.message,
        error: safeAuthError(normalized),
      })
      throw normalized
    })
    .finally(() => {
      if (timeoutHandle !== undefined) clearTimeout(timeoutHandle)
      if (rejectOnAbort) controller.signal.removeEventListener('abort', rejectOnAbort)
      if (tokenAbortController === controller) tokenAbortController = null
      tokenRequest = null
    })

  return tokenRequest
}

async function refreshToken(reason: EafChatTokenReason = 'unauthorized'): Promise<string> {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (pageRebinding.value && reason !== 'page-navigation') throw navigationInProgressError()
  cachedToken = ''
  cachedTokenExpiresAt = 0
  props.onTokenChanged?.('')
  return resolveToken(reason, true)
}

function retryAuthentication(): Promise<string> {
  return refreshToken('retry')
}

function updateSessionId(nextSessionId: string | null | undefined) {
  const next = String(nextSessionId || '')
  const changed = next !== sessionId
  if (changed && sessionId) {
    if (!sending.value) lastSubmitted = undefined
    resetModel()
    resetOfficeFiles()
    pageSharing.value?.reset()
  }
  if (changed) writeSuggestion.value = undefined
  sessionId = next
  officeSession.value = next
  hasSession.value = Boolean(next)
  if (changed && next) props.onSessionChanged?.(next)
}

const registry = inject(resultComponents, undefined)
function currentAttachmentPrompt(interactionId: string): boolean {
  const current = snapshot.value
  if (disposed || hosted.value || authState.value.status !== 'ready' || !officeFilesRef.value
    || !officeSession.value || current.sessionId !== officeSession.value || memoryOpen.value || aiToolOpen.value
    || clearBlocked.value || current.turnStatus !== 'completed') return false
  const latest = current.messages[current.messages.length - 1]
  return latest?.role === 'assistant' && latest.status === 'completed'
    && latest.blocks.some(block => block.type === 'interaction' && block.request.interactionId === interactionId
      && block.request.type === 'AGENT_DISPLAY' && block.request.extension?.officeAttachment === 'session-upload')
}
provide(ATTACHMENT_PICKER, {
  current: currentAttachmentPrompt,
  open(id) {
    if (currentAttachmentPrompt(id)) void officeFilesRef.value?.openPanel()
  },
})
const transport = createEmbedTransport({
  resultKeys: registry ? [...registry.keys()].slice(0, 32) : undefined,
  apiBase: props.apiBase,
  tokenProvider: () => cachedToken,
  getSessionId: () => sessionId || undefined,
  getOfficeFileIds: () => officeSelection.value,
  setSessionId: updateSessionId,
  getPageObservation: () => pageSharing.value?.take(interactiveSend,
    Boolean(activePage?.pageKey && activeBridge.route === location.pathname && !location.hash)),
  createSessionPayload: () => ({
    ...buildEafChatSessionPayload(activeBridge, activePage),
  } as Record<string, unknown>),
  preferStream: props.preferStream,
  strictSession: props.strictSession,
  restoreHistory: true,
  onUnauthorized: () => refreshToken('unauthorized'),
})

// Keep optional form metadata out of rendered text, including restored and streamed responses.
function visibleConversation(state: ConversationSnapshot): ConversationSnapshot {
  const marker = '<!--REACHAI_WRITE_SUGGESTION:'
  let changed = false
  const messages = state.messages.map(message => {
    if (message.role !== 'assistant') return message
    const boundary = textContentOf(message).indexOf(marker)
    if (boundary < 0) return message
    changed = true
    let remaining = boundary
    const blocks = message.blocks.map(block => {
      if (block.type !== 'text') return block
      const text = block.text.slice(0, remaining)
      remaining -= text.length
      return { ...block, text }
    })
    return { ...message, blocks }
  })
  return changed ? { ...state, messages } : state
}
const controller = createConversationController({
  transport,
  onPublicEvent: forwardPublicEvent,
  onChange(state) {
    if (state.turnStatus === 'sending' && snapshot.value.turnStatus !== 'sending') {
      props.onEvent?.({ type: 'turn.preparing', data: {}, sessionId: sessionId || undefined })
    }
    snapshot.value = visibleConversation(state)
    if (state.sessionId) updateSessionId(state.sessionId)
    settlePendingIfTerminal(state)
  },
})

// UI 已挂载后再异步获取 Token；失败保留可见入口并进入可重试状态。
void resolveToken('initial').catch((error) => {
  if (!disposed) reportError(error)
})

/**
 * 将内部 Conversation 事件映射为 createEafChat.onEvent 公共协议。
 * 不转发 supervisor.step / reasoning.delta。
 */
function forwardPublicEvent(event: ConversationEventEnvelope) {
  const data = event.data
  const extras = {
    sessionId: event.sessionId || sessionId || undefined,
    turnId: event.turnId,
  }
  switch (event.type) {
    case 'message.delta':
      props.onEvent?.({ type: 'message.delta', data, ...extras })
      return
    case 'ui.requested':
      props.onEvent?.({ type: 'ui.requested', data, ...extras })
      return
    case 'page.action.requested':
      props.onEvent?.({ type: 'page.action.requested', data, ...extras })
      return
    case 'turn.progress':
      props.onEvent?.({ type: 'turn.progress', data, ...extras })
      return
    case 'turn.started':
      props.onEvent?.({ type: 'turn.started', data, ...extras })
      return
    case 'turn.completed':
    case 'turn.waiting':
      props.onEvent?.({
        type: 'message.completed',
        data: buildMessageResponseFromEvent(event),
        terminal: event.type === 'turn.completed',
        ...extras,
      })
      return
    case 'turn.failed':
      if ((data as { code?: string } | undefined)?.code === 'AGENT_MODEL_UNAVAILABLE' && cachedToken) {
        selectedModel.value = ''
        refreshOptions(cachedToken)
      }
      props.onEvent?.({ type: 'error', data, ...extras })
      return
    case 'interaction.submitted':
      props.onEvent?.({ type: 'interaction.submitted', data, ...extras })
      return
    case 'interaction.cancelled':
      props.onEvent?.({ type: 'interaction.cancelled', data, ...extras })
      return
    default:
      return
  }
}

function buildMessageResponseFromEvent(event: ConversationEventEnvelope): EmbedChatHostMessageResponse {
  const record = (event.data && typeof event.data === 'object')
    ? event.data as Record<string, unknown>
    : {}
  const metadata = extractEmbedPublicMetadata(record)
  return {
    answer: record.answer != null ? String(record.answer) : undefined,
    sessionId: event.sessionId || (record.sessionId != null ? String(record.sessionId) : sessionId) || undefined,
    uiRequest: record.uiRequest,
    metadata,
    intentType: record.intentType,
    toolCalls: record.toolCalls,
    turnId: event.turnId,
  }
}

function settlePendingIfTerminal(state: ConversationSnapshot) {
  if (!pendingSend) return
  const status = state.turnStatus
  if (status === 'sending' || status === 'streaming') {
    pendingSend.armed = true
    return
  }
  if (!pendingSend.armed) return
  if (
    status !== 'completed'
    && status !== 'waiting'
    && status !== 'failed'
    && status !== 'cancelled'
  ) {
    return
  }
  const waiter = pendingSend
  pendingSend = null
  if (status === 'failed') {
    if (state.errorRetryable === false) lastSubmitted = undefined
    waiter.reject(new Error(state.error || 'Message failed'))
    return
  }
  lastSubmitted = undefined
  if (status === 'cancelled') {
    waiter.reject(new DOMException('The operation was aborted.', 'AbortError'))
    return
  }
  waiter.resolve(buildMessageResponse(state))
}

function buildMessageResponse(state: ConversationSnapshot): EmbedChatHostMessageResponse {
  let answer = ''
  let uiRequest: unknown
  let metadata: Record<string, unknown> | undefined
  let intentType: unknown
  let toolCalls: unknown
  for (let index = state.messages.length - 1; index >= 0; index -= 1) {
    const message = state.messages[index]
    if (message.role !== 'assistant') continue
    answer = textContentOf(message)
    for (const block of message.blocks) {
      if (block.type === 'interaction' && (block.state === 'waiting' || block.state === 'submitting'
        || block.request.type === 'AGENT_DISPLAY' && block.request.component === 'a2ui')) {
        uiRequest = block.request
      }
    }
    // message.metadata 必须已是后端内层 metadata
    metadata = message.metadata ? { ...message.metadata } : undefined
    intentType = message.completion?.intentType
    toolCalls = message.completion?.toolCalls
    break
  }
  if (metadata) {
    delete metadata.result
    delete metadata.answer
    delete metadata.uiRequest
    delete metadata.sessionId
    delete metadata.intentType
    delete metadata.toolCalls
  }
  return {
    answer,
    sessionId: state.sessionId || sessionId || undefined,
    uiRequest,
    metadata: metadata && Object.keys(metadata).length ? metadata : undefined,
    intentType,
    toolCalls,
    turnId: state.turnId,
  }
}

async function sendMessage(message: string, requestExecutor = false, interactive = false, skip = false, retry?: SubmittedTurn): Promise<EmbedChatHostMessageResponse> {
  if (disposed) {
    throw new DOMException('The operation was aborted.', 'AbortError')
  }
  const text = message.trim()
  if (!text) return {}
  if (officeBusy.value || pendingSend || sending.value || clearing.value || documentContinuationBusy.value || pageTransferBusy.value) {
    throw new Error('Another message is still in flight')
  }
  sending.value = true
  try {
    const requestedModel = retry ? retry.modelInstanceId : selectedModel.value
    writeSuggestion.value = undefined
    interactiveSend = interactive
    await resolveToken('send')
    await optionsReady
    if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
    if (needsModel.value || (requestedModel && !models.value.some(item => item.id === requestedModel))) {
      modelNotice.value = modelChangedMessage()
      if (interactive) {
        conversationRef.value?.fillDraft(text)
        skipMemory.value = skip && canSkipMemory.value
      }
      throw new Error(modelStatus.value)
    }
    const modelInstanceId = retry ? retry.modelInstanceId : requestedModel || selectedModel.value || undefined
    modelNotice.value = ''
    lastSubmitted = { message: text, skipMemory: skip, modelInstanceId }
    const response = await new Promise<EmbedChatHostMessageResponse>((resolve, reject) => {
      pendingSend = { resolve, reject, armed: false }
      void controller.send({ message: text, managedExecutorRequested: requestExecutor, skipMemory: skip, modelInstanceId }).catch((error) => {
        if (!pendingSend) return
        pendingSend = null
        reject(error)
      })
    })
    if (props.businessWrites && interactive && response.answer) {
      const parsed = splitSuggestion(response.answer, text)
      writeSuggestion.value = parsed.suggestion
      return { ...response, answer: parsed.answer }
    }
    return response
  } finally {
    interactiveSend = false
    sending.value = false
    officeRefresh.value++
  }
}

async function clearContext() {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (clearBlocked.value) throw new Error('Conversation is busy')
  clearing.value = true
  clearError.value = ''
  try {
    await resolveToken('send')
    await controller.clearSession()
    resetOfficeFiles()
    resetModel()
    lastSubmitted = undefined
    pageSharing.value?.reset()
    clearConfirm.value = false
    props.onEvent?.({ type: 'context.cleared', data: {}, sessionId: sessionId || undefined })
  } finally {
    clearing.value = false
  }
}

function onClearContext() {
  void clearContext().catch((error) => {
    const status = tokenHttpStatus(error)
    clearError.value = status === 409
      ? (props.locale === 'en-US' ? 'The conversation is busy. Try again after it finishes.' : '对话正在处理中，请结束后重试。')
      : status === 423
        ? (props.locale === 'en-US' ? 'This conversation is protected and cannot be cleared.' : '该对话受保护，暂时无法清除。')
        : (props.locale === 'en-US' ? 'Could not clear the context. Try again later.' : '清除上下文失败，请稍后重试。')
    reportError(error)
  })
}

/** 页面动作轮询专用：没有会话时返回 null，绝不创建会话 */
function getExistingSessionId() {
  return sessionId || null
}

async function restoreHistory() {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (!sessionId) throw new Error('An authenticated Embed session is required to restore history')
  if (sending.value || pendingSend || clearing.value) throw new Error('Conversation is busy')
  return controller.restore()
}

/** Internal employee portal entry. The server must first transfer the idle session to this exact page. */
async function attachPortalSession(claim: (token: string) => Promise<string>) {
  if (sessionId || !props.strictSession || disposed || sending.value) throw new Error('Invalid portal session')
  const token = await resolveToken('send')
  if (hosted.value || disposed) throw new Error('Portal conversation unavailable')
  const id = await claim(token)
  if (sessionId || disposed || !id) throw new Error('Portal conversation changed')
  updateSessionId(id)
  if (!await restoreHistory()) throw new Error('Portal conversation could not be restored')
}

async function preparePageTransfer() {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (!sessionId || clearBlocked.value || pendingSend) throw new Error('The conversation is not ready to move')
  const current = sessionId
  const bridge = activeBridge
  pageTransferBusy.value = true
  const abort = new AbortController()
  pageTransferAbortController = abort
  try {
    const token = await resolveToken('send')
    if (disposed || abort.signal.aborted || sessionId !== current || activeBridge !== bridge) {
      throw new DOMException('The page session changed', 'AbortError')
    }
    const response = await fetch(`${props.apiBase}/chat/sessions/${encodeURIComponent(current)}/page-transfers`, {
      method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: '{}', signal: abort.signal,
    })
    if (!response.ok) throw new Error(`Unable to prepare page transfer: HTTP ${response.status}`)
    const payload = await response.json()
    const data = payload?.data
    if (disposed || abort.signal.aborted || sessionId !== current || activeBridge !== bridge) {
      throw new DOMException('The page session changed', 'AbortError')
    }
    if (payload?.code !== 200
        || typeof data?.transferTicket !== 'string' || !/^[A-Za-z0-9_-]{32,128}$/.test(data.transferTicket)
        || typeof data.expiresInSeconds !== 'number' || !Number.isFinite(data.expiresInSeconds)
        || data.expiresInSeconds <= 0 || data.expiresInSeconds > 86400) throw new Error('Invalid page transfer response')
    return { sessionId: current, transferTicket: data.transferTicket, expiresInSeconds: data.expiresInSeconds }
  } finally {
    if (pageTransferAbortController === abort) pageTransferAbortController = null
    pageTransferBusy.value = false
  }
}

async function claimPageTransfer(transfer: { sessionId: string; transferTicket: string }) {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (sessionId || pageRebinding.value || pageTransferBusy.value || sending.value || pendingSend || clearing.value
      || !activePage?.pageKey || !transfer?.sessionId || !/^[A-Za-z0-9_-]{32,128}$/.test(transfer.transferTicket)) {
    throw new Error('The page transfer cannot be claimed')
  }
  pageRebinding.value = true
  const abort = new AbortController()
  pageTransferAbortController = abort
  try {
    const token = await refreshToken('page-navigation')
    const target = buildEafChatSessionPayload(activeBridge, activePage)
    const url = `${props.apiBase}/chat/sessions/${encodeURIComponent(transfer.sessionId)}/page-transfers/claim`
    const init: RequestInit = { method: 'POST', signal: abort.signal,
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ transferTicket: transfer.transferTicket, bridgeActions: target.bridgeActions, sdkVersion: target.sdkVersion }) }
    let response: Response | undefined
    try { response = await fetch(url, init) } catch (error) {
      if (!(error instanceof TypeError) || abort.signal.aborted) throw error
    }
    if ((!response || [502, 503, 504].includes(response.status)) && !abort.signal.aborted) response = await fetch(url, init)
    if (!response || disposed || abort.signal.aborted) throw new DOMException('The operation was aborted.', 'AbortError')
    if (!response.ok) throw new Error('Page transfer failed: HTTP ' + response.status)
    const payload = await response.json().catch(() => null)
    if (disposed || abort.signal.aborted) throw new DOMException('The operation was aborted.', 'AbortError')
    const bound = payload?.data
    if (payload?.code !== 200
        || bound?.sessionId !== transfer.sessionId || bound.pageKey !== target.pageKey
        || bound.pageInstanceId !== target.pageInstanceId || bound.route !== target.route) {
      throw new Error('Page transfer was not confirmed')
    }
    updateSessionId(transfer.sessionId)
    props.onTokenChanged?.(token)
  } finally {
    if (pageTransferAbortController === abort) pageTransferAbortController = null
    pageRebinding.value = false
  }
}

async function continueDocumentNavigation(navigationRequestId: string, cancel = false) {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  if (!sessionId || !navigationRequestId || pageRebinding.value || sending.value || clearing.value) {
    throw new Error('The target session is not ready for navigation continuation')
  }
  if (attemptedDocumentContinuations.has(navigationRequestId)) {
    throw new Error('The navigation continuation was already submitted; check its result')
  }
  if (documentContinuationBusy.value) throw new Error('A navigation continuation is already in progress')
  documentContinuationBusy.value = true
  if (cancel) navigationError.value = ''
  const expectedSessionId = sessionId
  const expectedBridge = activeBridge
  const expectedPage = activePage
  const ensureCurrent = () => {
    if (disposed || clearing.value || sending.value || pendingSend || pageRebinding.value || sessionId !== expectedSessionId
        || activeBridge !== expectedBridge || activePage !== expectedPage || abort?.signal.aborted) {
      throw new DOMException('The page session changed before continuation', 'AbortError')
    }
  }
  let abort: AbortController | undefined
  try {
    const token = await resolveToken('send')
    ensureCurrent()
    abort = new AbortController()
    continuationAbortController = abort
    const response = await fetch(`${props.apiBase}/chat/sessions/${encodeURIComponent(sessionId)}`
      + `/page-bridge/navigations/${encodeURIComponent(navigationRequestId)}/${cancel ? 'cancelled-interaction' : 'interaction'}`, {
      headers: { Authorization: `Bearer ${token}` }, signal: abort.signal,
    })
    ensureCurrent()
    if (!response.ok) throw new Error(`Navigation continuation is not ready: HTTP ${response.status}`)
    const payload = await response.json()
    ensureCurrent()
    const data = payload?.data
    if (payload?.code !== 200
        || data?.navigationRequestId !== navigationRequestId || typeof data?.interactionId !== 'string'
        || !/^wfi_[a-f0-9]{32}$/.test(data.interactionId)) {
      throw new Error('Invalid navigation continuation response')
    }
    // Mark before the POST. An uncertain write outcome must not be retried automatically.
    attemptedDocumentContinuations.add(navigationRequestId)
    await controller.submitInteraction(data.interactionId, cancel ? 'cancel' : 'confirm', {})
  } catch (error) {
    if (cancel && !disposed) navigationError.value = props.locale === 'en-US'
      ? 'The cancellation could not be confirmed. Check the conversation before continuing.'
      : '取消状态尚未确认，请核对当前对话后再继续。'
    throw error
  } finally {
    if (continuationAbortController === abort) continuationAbortController = null
    documentContinuationBusy.value = false
  }
}

async function ensureHostSession(): Promise<string> {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  await resolveToken('send')
  if (sessionId) return sessionId
  return transport.ensureSession()
}

async function rebindPage(
  bridge: EafPageBridge,
  page: EafPageDescriptor,
  navigationRequestId: string,
  resumeSessionId?: string,
) {
  if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
  const targetSessionId = resumeSessionId || sessionId
  if (!targetSessionId) throw new Error('An active Embed chat session is required before page rebinding')
  if (resumeSessionId && (sessionId || sending.value || pendingSend)) {
    throw new Error('A page navigation can only be resumed in an unused chat host')
  }
  if (!navigationRequestId) throw new Error('A platform navigation request id is required before page rebinding')
  if (pageRebinding.value || clearing.value) throw new Error('Page navigation is already in progress')

  const previousBridge = activeBridge
  const previousPage = activePage
  pageRebinding.value = true
  let switched = false
  try {
    // An in-flight source-page refresh cannot authenticate a target-page rebind.
    if (tokenRequest) await tokenRequest
    if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
    activeBridge = bridge
    activePage = page
    pageSharing.value?.reset()
    currentRoute.value = buildEafChatSessionPayload(bridge, page).route
    switched = true
    const token = await refreshToken('page-navigation')
    if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
    const rebindController = new AbortController()
    rebindAbortController = rebindController
    // v2 guarantees replay cannot restore an obsolete page; older Control
    // versions must fail closed instead of receiving an unsafe retry.
    const rebindUrl = `${props.apiBase}/chat/sessions/${encodeURIComponent(targetSessionId)}/page-bridge/rebind-v2`
    const targetPayload = buildEafChatSessionPayload(activeBridge, activePage)
    const rebindRequest: RequestInit = {
      method: 'POST',
      signal: rebindController.signal,
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({
        ...targetPayload,
        navigationRequestId,
      }),
    }
    let response: Response | undefined
    try {
      response = await fetch(rebindUrl, rebindRequest)
    } catch (error) {
      // The server may have committed before the connection failed. Replaying
      // the identical navigation is safe only because Control checks that the
      // session still belongs to this exact completed target instance.
      if (!(error instanceof TypeError) || rebindController.signal.aborted) throw error
    }
    if ((!response || [502, 503, 504].includes(response.status)) && !rebindController.signal.aborted) {
      response = await fetch(rebindUrl, rebindRequest)
    }
    if (!response) throw new DOMException('The operation was aborted.', 'AbortError')
    if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
    const payload = await response.json().catch(() => ({}))
    if (disposed) throw new DOMException('The operation was aborted.', 'AbortError')
    if (!response.ok) {
      const error = tokenError(
        'PAGE_NAVIGATION_REBIND_FAILED',
        payload?.message || `Page navigation rebind failed: ${response.status}`,
        undefined,
        response.status,
      )
      error.phase = 'page-action'
      throw error
    }
    const bound = payload?.data
    if (payload?.code !== 200 || !bound || bound.sessionId !== targetSessionId || bound.pageKey !== targetPayload.pageKey
        || bound.pageInstanceId !== targetPayload.pageInstanceId || bound.route !== targetPayload.route) {
      const error = tokenError('PAGE_NAVIGATION_REBIND_INVALID_RESPONSE',
        'Page navigation rebind returned an invalid target', undefined, response.status)
      error.phase = 'page-action'
      throw error
    }
    // An MPA host must not adopt the supplied session id until Control has
    // verified the target token, principal and the pending navigation.
    if (resumeSessionId) updateSessionId(targetSessionId)
    props.onTokenChanged?.(token)
  } catch (error) {
    if (switched) {
      activeBridge = previousBridge
      activePage = previousPage
      currentRoute.value = buildEafChatSessionPayload(previousBridge, previousPage).route
      cachedToken = ''
      cachedTokenExpiresAt = 0
      discardOptions()
      if (!disposed) props.onTokenChanged?.('')
    }
    throw error
  } finally {
    rebindAbortController = null
    pageRebinding.value = false
  }
}

/** Embed 仅展示通用思考文案，绝不注入 Supervisor / reasoning */
function resolveEmbedStatusHint(message: ConversationMessage) {
  if (message.role !== 'assistant') return undefined
  if (message.status !== 'pending' && message.status !== 'streaming') return undefined
  const publicProgress = message.metadata?.publicProgress
  if (publicProgress && typeof publicProgress === 'object' && !Array.isArray(publicProgress)) {
    const progressMessage = (publicProgress as Record<string, unknown>).message
    if (typeof progressMessage === 'string' && progressMessage.trim()) {
      return progressMessage.trim().slice(0, 120)
    }
  }
  const hasText = message.blocks.some((b) => b.type === 'text' && b.text)
  return hasText ? '正在生成回答' : '正在处理'
}

function onSend(text: string) {
  const skip = canSkipMemory.value && skipMemory.value
  skipMemory.value = false
  const requested = props.showDelegationRequest === true && requestDelegation.value
  requestDelegation.value = false
  void sendMessage(text, requested, true, skip).catch(reportError)
}

function onShortcutPick(prompt: string) {
  const text = prompt.trim()
  if (!text) return
  // Prefill the composer instead of auto-sending so employees can review and fill placeholders.
  conversationRef.value?.fillDraft(text)
}

function onAuthenticationRetry() {
  void retryAuthentication().catch(reportError)
}

function onConversationRetry() {
  if (authState.value.status === 'error') {
    onAuthenticationRetry()
    return
  }
  if (!lastSubmitted || pendingSend || snapshot.value.turnStatus !== 'failed' || snapshot.value.errorRetryable === false) return
  void sendMessage(lastSubmitted.message, false, false, lastSubmitted.skipMemory, lastSubmitted).catch(reportError)
}

function onStop() {
  void controller.cancel().then(() => {
    if (pendingSend) {
      const waiter = pendingSend
      pendingSend = null
      waiter.reject(new DOMException('The operation was aborted.', 'AbortError'))
    }
  })
}

function onInteractionSubmit(interactionId: string, action: string, values: Record<string, unknown>) {
  if (clearing.value) return
  void controller.submitInteraction(interactionId, action, values).catch(reportError)
}

/** 取消交互卡片：只提交 action=cancel，绝不 abort 当前流 / session cancel */
function onInteractionCancel(interactionId: string) {
  if (clearing.value) return
  void controller.submitInteraction(interactionId, 'cancel', {}).catch(reportError)
}

function reportError(error: unknown) {
  const candidate = error && typeof error === 'object' ? error as EafChatError : undefined
  const wrapped: EafChatError = {
    message: candidate?.message || (error instanceof Error ? error.message : String(error)),
    cause: candidate?.cause ?? error,
    code: candidate?.code,
    phase: candidate?.phase,
    httpStatus: candidate?.httpStatus ?? tokenHttpStatus(error),
    retryable: candidate?.retryable,
  }
  try {
    props.onError?.(wrapped)
  } catch {
    // Consumer callbacks must not create an unhandled SDK rejection.
  }
}

function toggleMoreMenu(trigger?: HTMLElement | null) {
  if (trigger) moreMenuTrigger = trigger
  else if (document.activeElement instanceof HTMLElement) moreMenuTrigger = document.activeElement
  if (moreMenuOpen.value) {
    closeMoreMenu(true)
    return
  }
  if (authState.value.status !== 'ready' || !hasMoreMenuItems.value || memoryOpen.value || aiToolOpen.value) return
  moreMenuOpen.value = true
  void nextTick(() => {
    const first = moreMenuRef.value?.querySelector<HTMLButtonElement>('button[role^="menuitem"]:not(:disabled)')
    first?.focus({ preventScroll: true })
  })
}

function closeMoreMenu(restoreFocus = false) {
  if (!moreMenuOpen.value) return
  moreMenuOpen.value = false
  if (restoreFocus) {
    void nextTick(() => {
      if (moreMenuTrigger?.isConnected) moreMenuTrigger.focus({ preventScroll: true })
    })
  }
}

function onMoreMenuKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.stopPropagation()
    event.preventDefault()
    closeMoreMenu(true)
    return
  }
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return
  const items = Array.from(moreMenuRef.value?.querySelectorAll<HTMLButtonElement>('button[role^="menuitem"]:not(:disabled)') || [])
  if (!items.length) return
  event.preventDefault()
  const idx = items.indexOf(document.activeElement as HTMLButtonElement)
  const next = event.key === 'Home' ? 0 : event.key === 'End' ? items.length - 1
    : (idx + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length
  items[next]?.focus({ preventScroll: true })
}

function onMoreMenuFocusOut(event: FocusEvent) {
  const next = event.relatedTarget as Node | null
  if (next && !moreMenuRef.value?.contains(next) && !moreMenuTrigger?.contains(next)) closeMoreMenu()
}

function onMenuClearContext() {
  moreMenuOpen.value = false
  clearConfirm.value = true
}

function onMenuOpenMemories() {
  if (hosted.value) return
  memoryTrigger = moreMenuTrigger
  moreMenuOpen.value = false
  aiToolOpen.value = false
  memoryOpen.value = true
}

function onMenuOpenAiTools() {
  if (hosted.value) return
  aiToolTrigger = moreMenuTrigger
  moreMenuOpen.value = false
  memoryOpen.value = false
  aiToolOpen.value = true
}

function openMemories() {
  if (hosted.value) return
  memoryTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  moreMenuOpen.value = false
  aiToolOpen.value = false
  memoryOpen.value = true
}

function closeMemories() {
  memoryOpen.value = false
  void nextTick(() => {
    if (memoryTrigger?.isConnected) memoryTrigger.focus({ preventScroll: true })
  })
}

function openAiTools() {
  if (hosted.value) return
  aiToolTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : moreMenuTrigger
  moreMenuOpen.value = false
  memoryOpen.value = false
  aiToolOpen.value = true
}

function closeAiTools() {
  aiToolOpen.value = false
  void nextTick(() => {
    if (aiToolTrigger?.isConnected) aiToolTrigger.focus({ preventScroll: true })
  })
}

function disposeHost() {
  disposed = true
  discardOptions()
  moreMenuOpen.value = false
  if (typeof window !== 'undefined') {
    window.removeEventListener('pointerdown', onWindowMoreMenuPointerDown, true)
    window.removeEventListener('popstate', onBrowserRouteChange)
    window.removeEventListener('hashchange', onBrowserRouteChange)
  }
  cachedToken = ''
  cachedTokenExpiresAt = 0
  tokenAbortController?.abort()
  tokenAbortController = null
  rebindAbortController?.abort()
  rebindAbortController = null
  continuationAbortController?.abort()
  continuationAbortController = null
  pageTransferAbortController?.abort()
  pageTransferAbortController = null
  if (pendingSend) {
    const waiter = pendingSend
    pendingSend = null
    waiter.reject(new DOMException('The operation was aborted.', 'AbortError'))
  }
  controller.dispose()
}

onUnmounted(() => {
  disposeHost()
})

defineExpose({
  activateShortcuts,
  busy: clearBlocked,
  sendMessage,
  clearContext,
  retryAuthentication,
  refreshToken,
  resolvePageToken: () => resolveToken('page-action'),
  getExistingSessionId,
  attachPortalSession,
  restoreHistory,
  preparePageTransfer,
  claimPageTransfer,
  continueDocumentNavigation,
  ensureHostSession,
  rebindPage,
  toggleMoreMenu,
  closeMoreMenu,
  openMemories,
  openAiTools,
  disposeHost,
})
</script>

<style scoped>
.eaf-chat-host {
  position: relative;
  display: flex;
  flex: 1;
  flex-direction: column;
  width: 100%;
  min-width: 0;
  max-width: 100%;
  min-height: 0;
  height: 100%;
  background: var(--reachai-chat-panel-bg, #f8fafc);
}

.eaf-chat-auth {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin: 10px 12px 0;
  padding: 9px 11px;
  border: 1px solid var(--reachai-chat-border, #e2e8f0);
  border-radius: calc(var(--reachai-chat-card-radius, 12px) - 2px);
  color: var(--reachai-chat-text-secondary, #475569);
  background: var(--reachai-chat-surface, #ffffff);
  box-shadow: 0 1px 2px rgb(15 23 42 / 0.04);
  font-size: 12.5px;
  line-height: 1.5;
}

.eaf-chat-auth--confirm {
  flex-wrap: wrap;
}

.eaf-chat-auth__actions {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
}

.eaf-chat-auth.is-error {
  border-color: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 28%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 4%, var(--reachai-chat-surface, Canvas));
  color: var(--reachai-chat-danger, #b42318);
}

.eaf-chat-auth button {
  flex: 0 0 auto;
  white-space: nowrap;
  border: 1px solid var(--reachai-chat-border-strong, #cbd5e1);
  border-radius: 7px;
  padding: 4px 10px;
  color: var(--reachai-chat-text-secondary, #475569);
  background: var(--reachai-chat-surface, #ffffff);
  cursor: pointer;
  font: inherit;
  font-size: 12px;
  font-weight: 500;
}

.eaf-chat-auth.is-error button,
.eaf-chat-auth button.is-danger {
  border-color: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 36%, transparent);
  color: var(--reachai-chat-danger, #b42318);
}

.eaf-chat-auth button:hover:not(:disabled) {
  background: var(--reachai-chat-surface-muted, #f8fafc);
}

/* 保持 position: static，使 EmbedPageSharing 内部 .sharing-panel (position: absolute) 锚定到 .eaf-chat-host */
.eaf-chat-statusbar {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 30px;
  padding: 2px 14px;
  border-bottom: 1px solid var(--reachai-chat-border, rgb(15 23 42 / 0.08));
  background: var(--reachai-chat-surface, #ffffff);
  font-size: 12px;
}

.eaf-chat-more-menu {
  position: absolute;
  top: 6px;
  right: 10px;
  z-index: 24;
  min-width: 184px;
  max-width: calc(100% - 20px);
  max-height: calc(100% - 12px);
  overflow-y: auto;
  padding: 5px;
  border: 1px solid var(--reachai-chat-border-strong, rgb(15 23 42 / 0.12));
  border-radius: 11px;
  background: var(--reachai-chat-surface, #ffffff);
  box-shadow:
    0 14px 32px -6px rgb(15 23 42 / 0.18),
    0 2px 6px rgb(15 23 42 / 0.06);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.eaf-chat-more-menu.is-inline {
  top: 32px;
  max-height: calc(100% - 38px);
}

.eaf-chat-tools .eaf-chat-inline-more {
  font-weight: 700;
  font-size: 16px;
}

.eaf-chat-memory-check {
  display: grid;
  place-items: center;
  box-sizing: border-box;
  width: 15px;
  height: 15px;
  border: 1px solid var(--reachai-chat-border-strong, #cbd5e1);
  border-radius: 4px;
  font-weight: 700;
  line-height: 1;
}

[aria-checked="true"] .eaf-chat-memory-check {
  color: var(--reachai-chat-primary-contrast, #ffffff);
  background: var(--reachai-chat-primary, #6366f1);
  border-color: transparent;
}

.eaf-chat-more-item {
  width: 100%;
  padding: 7px 10px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--reachai-chat-text, #0f172a);
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  line-height: 1.4;
  text-align: left;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  cursor: pointer;
  transition: background 120ms ease, color 120ms ease;
}

.eaf-chat-more-item:hover:not(:disabled),
.eaf-chat-more-item:focus-visible {
  outline: none;
  background: var(--reachai-chat-surface-muted, #f1f5f9);
  color: var(--reachai-chat-primary, #6366f1);
}

.eaf-chat-more-item:disabled {
  opacity: 0.48;
  cursor: not-allowed;
}

.eaf-chat-statusbar__identity {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  color: var(--reachai-chat-text-secondary, #475569);
  font-size: 12px;
}

.eaf-chat-statusbar__identity i {
  width: 7px;
  height: 7px;
  flex: 0 0 7px;
  border-radius: 50%;
  background: var(--reachai-chat-primary, #6366f1);
}

.eaf-chat-tools {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  margin-left: auto;
}

.eaf-chat-memory-toggle {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex: 0 0 auto;
  padding: 3px 7px;
  border: 1px solid transparent;
  border-radius: 6px;
  color: var(--reachai-chat-text-secondary, #475569);
  background: transparent;
  font: inherit;
  font-size: 12px;
  line-height: 1.35;
  cursor: pointer;
  transition: background 130ms ease, color 130ms ease;
}

.eaf-chat-memory-skip {
  align-self: flex-start;
  background: var(--reachai-chat-surface-muted, #f1f5f9);
}

/* Give the full first line to the draft only when a model picker is present. */
.eaf-chat-has-models :deep(.reachai-composer__capsule-row) {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  row-gap: 4px;
}

.eaf-chat-has-models :deep(.reachai-composer__input) {
  grid-area: 1 / 1 / 2 / -1;
  padding-inline: 6px;
}

.eaf-chat-has-models :deep(.reachai-composer__actions-start) {
  gap: 4px;
}

.eaf-chat-model-selector {
  min-width: 0;
  max-width: min(240px, 100%);
  height: 28px;
  padding: 2px 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  border: 1px solid transparent;
  border-radius: 8px;
  background: var(--reachai-chat-surface-muted, #f1f5f9);
  color: var(--reachai-chat-text-secondary, #475569);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  appearance: auto;
  cursor: pointer;
}

.eaf-chat-model-selector:focus-visible,
.eaf-chat-model-selector:hover:not(:disabled) {
  border-color: var(--reachai-chat-primary, #6366f1);
}

.eaf-chat-model-selector:disabled {
  opacity: 0.62;
  cursor: not-allowed;
}

.eaf-chat-memory-toggle--check input {
  margin: 0;
  accent-color: var(--reachai-chat-primary, #6366f1);
}

.eaf-chat-memory-toggle:hover:not(:disabled) {
  color: var(--reachai-chat-primary, #6366f1);
  background: var(--reachai-chat-primary-soft, rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.08));
}

.eaf-chat-memory-toggle:disabled {
  opacity: 0.52;
  cursor: not-allowed;
}

.eaf-chat-welcome {
  text-align: left;
  margin: 12px 2px 4px;
  padding: 16px;
  border: 1px solid var(--reachai-chat-border, rgb(15 23 42 / 0.08));
  border-radius: var(--reachai-chat-card-radius, 12px);
  background: var(--reachai-chat-surface, #ffffff);
  box-shadow: 0 1px 2px rgb(15 23 42 / 0.03);
}

.eaf-chat-welcome__eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--reachai-chat-primary, #6366f1);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.3;
}

.eaf-chat-welcome__title {
  display: block;
  margin-top: 7px;
  color: var(--reachai-chat-text, #0f172a);
  font-size: 14.5px;
  font-weight: 650;
  line-height: 1.45;
}

.eaf-chat-welcome__desc {
  margin: 5px 0 0;
  color: var(--reachai-chat-text-secondary, #475569);
  font-size: 12px;
  line-height: 1.62;
}

.eaf-chat-file-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  padding: 2px 2px 3px;
}

.eaf-chat-file-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  padding: 2px 6px 2px 8px;
  border-radius: 6px;
  border: 1px solid var(--reachai-chat-primary-border, rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.22));
  background: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 8%, var(--reachai-chat-surface, #ffffff));
  color: var(--reachai-chat-primary, #6366f1);
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.35;
}

.eaf-chat-file-chip__name {
  border: 0;
  padding: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.eaf-chat-file-chip__remove {
  border: 0;
  padding: 0 2px;
  background: transparent;
  color: inherit;
  font: inherit;
  font-size: 13px;
  line-height: 1;
  opacity: 0.72;
  cursor: pointer;
}

.eaf-chat-file-chip__remove:hover {
  opacity: 1;
}

.eaf-chat__conversation {
  flex: 1;
  align-self: stretch;
  width: 100%;
  min-width: 0;
  max-width: 100%;
  min-height: 0;
  height: 100%;
  border: none;
  border-radius: 0;
  background: transparent;
}
</style>
