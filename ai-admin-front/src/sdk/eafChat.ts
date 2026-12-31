import { createApp, type App, type ComponentPublicInstance } from 'vue'
import {
  EAF_PAGE_NAVIGATE_ACTION,
  createEafPageBridge,
  type EafPageActionDefinition,
  type EafPageBridge,
  type PageActionResult,
} from './eafPageBridge'
import { resultComponents, validResultKey } from '../conversation/renderers/resultView'
import EmbedChatHost from './EmbedChatHost.vue'
import {
  dispatchPageActionExactlyOnce,
  pageActionQueueFromResponse,
  targetsCurrentPage,
  pollPendingPageActions,
  processMessagePageActionQueue,
  type PageActionResultDelivered,
} from './embedPageActions'
import { createPageActionTurnCompletion } from './pageActionTurnCompletion'
import { createDocumentNavigationReadiness } from './documentNavigationReadiness'
import {
  buildEafChatSessionPayload,
  type EafChatPageSessionPayload,
  type EafChatSessionPayload,
  type EafPageDescriptor,
} from './embedSession'
import { createPendingPageActionPollScheduler } from './pendingPageActionPollScheduler'
import {
  createEmbedChatShell,
  type EafChatLauncherVariant,
  type EmbedChatShellController,
} from './embedChatShell'
import {
  EAF_CHAT_THEME_PRESETS,
  resolveEafChatThemePrimary,
  type EafChatThemePreset,
} from './themePresets'

export type {
  EafChatLauncherVariant,
  EafChatPageSessionPayload,
  EafChatSessionPayload,
  EafPageDescriptor,
  EafChatThemePreset,
}

export {
  buildEafChatSessionPayload,
  EAF_CHAT_THEME_PRESETS,
  resolveEafChatThemePrimary,
}

export type EafChatTokenReason = 'initial' | 'send' | 'expiring' | 'unauthorized' | 'retry' | 'page-action' | 'page-navigation'

export interface EafChatTokenProviderContext {
  reason: EafChatTokenReason
  signal: AbortSignal
  attempt: number
  sessionId?: string
  /** 当前页面目录键；未传 createEafChat({ page }) 时为空。 */
  pageKey?: string
  /** SDK Page Bridge 创建的页面实例 ID，必须原样传给业务 Token Broker。 */
  pageInstanceId: string
  /** 与 Chat Session 使用同一份页面路由。 */
  route: string
  /** 页面来源；业务 Token Broker 必须原样转发给 ReachAI。 */
  origin: string
}

export interface EafChatTokenResult {
  token: string
  /** Unix epoch milliseconds. */
  expiresAt?: number
  /** Relative lifetime in seconds. */
  expiresIn?: number
}

export type EafChatTokenValue = string | EafChatTokenResult
export type EafChatTokenProvider = (
  context?: EafChatTokenProviderContext,
) => Promise<EafChatTokenValue> | EafChatTokenValue

export type EafChatAuthStatus = 'loading' | 'ready' | 'error'
export type EafChatPosition = 'inline' | 'bottom-right' | 'bottom-left'

export interface EafChatAuthState {
  phase: 'token'
  status: EafChatAuthStatus
  reason: EafChatTokenReason
  attempt: number
  message?: string
  error?: Omit<EafChatError, 'cause'>
}

/** Display-only projections. Treat every string as text, including headings. */
export interface EafResultData {
  readonly title: string
  readonly headers: readonly string[]
  readonly rows: readonly (readonly string[])[]
}

/** Mount synchronously and optionally return an unmount function. */
export type EafResultComponent = (target: HTMLElement, data: EafResultData) => void | (() => void)

export interface EafChatOptions {
  /** Trusted local renderers for Workflow table views. Scoped to this chat instance. */
  resultComponents?: Readonly<Record<string, EafResultComponent>>
  agentId: string
  mount: string | HTMLElement
  tokenProvider: EafChatTokenProvider
  /** 单次 tokenProvider 调用超时，默认 10000ms；仅影响等待，Provider 应响应 signal 主动取消请求。 */
  tokenTimeoutMs?: number
  bridge?: EafPageBridge
  /** 把当前页面及其页面动作登记到 ReachAI 页面目录；用当前 Embed Token 鉴权，浏览器不持有项目密钥。 */
  pageRegistry?: EafPageRegistryOptions
  /** Opt in to ordinary page-transfer lifecycle events. */
  pageTransfer?: boolean
  page?: EafPageDescriptor
  apiBase?: string
  embedPathPrefix?: string
  stream?: boolean
  /** Show the end user's 我的记忆 entry inside the chat. Defaults to true. */
  memories?: boolean
  /** Show 在我的 AI 工具中使用 (connect the user's own Claude Code / Codex as themselves). Defaults to true. */
  aiTools?: boolean
  /** Enable the employee form only on a host supporting interactive confirmation. */
  businessWrites?: boolean
  /** Show 快捷操作 a manager recommended for the current page once the chat is opened. Defaults to true. */
  shortcuts?: boolean
  /** Show the one-turn delegation request control for a configured Agent. Off by default. */
  showDelegationRequest?: boolean
  theme?: EafChatTheme
  locale?: 'zh-CN' | 'en-US' | string
  position?: EafChatPosition
  initialOpen?: boolean
  /** 是否渲染 SDK 内置收起态悬浮球；设为 false 时可由宿主自有悬浮按钮（如 3D 头像）配合 open()/close()/onOpenChange 控制，默认 true。 */
  launcher?: boolean
  /** 是否允许用户调整对话框宽高，默认 true。 */
  resizable?: boolean
  /** 浮动模式下是否允许拖动悬浮球并吸附到视口边缘，默认 true。 */
  launcherDraggable?: boolean
  /** Enable local page/operation summaries. Form and row values require a one-turn preview and opt-in. */
  pageAwareness?: boolean
  context?: Record<string, unknown>
  onEvent?: (event: EafChatEvent) => void
  onError?: (error: EafChatError) => void
  onStateChange?: (state: EafChatAuthState) => void
  /** 对话框展开/收起状态变化回调，便于宿主联动隐藏或恢复自有悬浮入口。 */
  onOpenChange?: (open: boolean) => void
}

export interface EafChatClient {
  readonly bridge: EafPageBridge
  readonly sessionId: string | null
  isOpen(): boolean
  open(): void
  close(): void
  toggle(): void
  send(message: string): Promise<EafChatMessageResponse>
  /** 清除当前对话上下文，不删除长期记忆或审计记录。 */
  clearContext(): Promise<void>
  /** 重新获取 Embed Token；不会自动重发上一条用户消息。 */
  retry(): Promise<void>
  /**
   * Complete a platform-requested SPA navigation with the newly mounted target
   * Page Bridge. Call this from the target page after all of its actions have
   * been registered. The SDK reuses the active Embed session and exchanges a
   * fresh token for the target page; callers do not pass session ids or any
   * internal navigation request id.
   */
  rebindPage(binding: EafChatPageBinding): Promise<void>
  /** Rebind a new document to a server-verified pending navigation. */
  resumePageNavigation(binding: EafChatPageBinding, navigation: EafPageNavigationResume): Promise<void>
  /** Retry reading authorized history after a successful page rebind. */
  restoreHistory(): Promise<void>
  /** Retry the read-only readiness check only if no continuation was submitted. */
  continuePageNavigation(requestId: string): Promise<void>
  /** Prepare a short-lived, server-bound transfer for ordinary same-tab navigation. */
  preparePageTransfer(): Promise<EafPageTransfer>
  /** Claim an ordinary page transfer with the current page's fresh Embed token. */
  resumePageTransfer(transfer: Pick<EafPageTransfer, 'sessionId' | 'transferTicket'>): Promise<void>
  registerPageCatalog(): Promise<void>
  setContext(context: Record<string, unknown>): void
  destroy(): void
}

export interface EafChatPageBinding {
  bridge: EafPageBridge
  page: EafPageDescriptor
}

/** Opaque identifiers only. These values do not authenticate the caller. */
export interface EafPageNavigationResume {
  sessionId: string
  requestId: string
}

export interface EafPageTransfer {
  sessionId: string
  transferTicket: string
  expiresInSeconds: number
}

export interface EafPageRegistryOptions {
  /** 拿到 Embed Token 后自动登记，默认 true。 */
  registerOnStart?: boolean
}

export interface EafChatTheme {
  /**
   * 官方 7 色预设（与管理端 data-brand 对齐）。
   * 优先级：primaryColor 显式覆盖 > preset > 默认 tech-purple。
   */
  preset?: EafChatThemePreset
  /** 显式品牌主色；存在时覆盖 preset */
  primaryColor?: string
  brandName?: string
  /** 顶栏可选副标题；省略时标题单行居中展示 */
  brandSubtitle?: string
  /** 顶栏与悬浮入口的可选品牌图标地址（仅支持 http/https 或同源相对路径） */
  brandLogoUrl?: string
  /** 收起态悬浮入口形态：默认 'badge'（品牌色圆形徽章），可选 'pill'（胶囊带名称）、'prism'（棱镜球）或 'none'（不渲染内置入口，由宿主自定义触发器接管） */
  launcherVariant?: EafChatLauncherVariant
  /** 顶栏背景覆盖（合法 CSS 颜色或渐变，等价于 --reachai-chat-header-bg） */
  headerBackground?: string
  /** 顶栏文字颜色覆盖（等价于 --reachai-chat-header-text） */
  headerTextColor?: string
  /** 面板外圆角（数字按 px 或 CSS 长度，等价于 --reachai-chat-panel-radius） */
  panelRadius?: number | string
  /** 内部卡片与输入框圆角（等价于 --reachai-chat-card-radius） */
  cardRadius?: number | string
  /** 浮动面板默认宽度（等价于 --reachai-chat-width） */
  width?: number | string
  /** 浮动面板默认高度（等价于 --reachai-chat-height） */
  height?: number | string
  /** 距视口左右边缘偏移（等价于 --reachai-chat-offset-x） */
  offsetX?: number | string
  /** 展开面板底部偏移，默认 20px。 */
  panelOffsetY?: number | string
  /** 收起入口底部偏移，默认 24px。 */
  launcherOffsetY?: number | string
  /** 浮动容器层级（等价于 --reachai-chat-z-index） */
  zIndex?: number
}

export interface EafChatEvent {
  type:
    | 'message.delta'
    | 'ui.requested'
    | 'page.action.requested'
    | 'page.action.result.delivered'
    | 'page.action.result.settled'
    | 'page.navigation.ready'
    | 'page.transfer.invalidated'
    | 'context.cleared'
    | 'turn.progress'
    | 'message.completed'
    | 'interaction.submitted'
    | 'interaction.cancelled'
    | 'error'
    | string
  data: unknown
  /** 可选：envelope / Host 透传的会话身份，旧业务可忽略 */
  sessionId?: string
  turnId?: string
  /** Internal host marker: waiting interactions are not completed turns. */
  terminal?: boolean
}

export interface EafChatError {
  message: string
  cause?: unknown
  code?: string
  phase?: 'token' | 'session' | 'message' | 'page-action' | string
  httpStatus?: number
  retryable?: boolean
}

export interface EafChatMessageResponse {
  answer?: string
  sessionId?: string
  metadata?: Record<string, unknown>
  uiRequest?: unknown
  intentType?: unknown
  toolCalls?: unknown
  /** Controller 本轮 turnId，用于跨轮事件身份 */
  turnId?: string
}

type EmbedChatHostInstance = ComponentPublicInstance & {
  sendMessage: (message: string) => Promise<EafChatMessageResponse>
  retryAuthentication: () => Promise<string>
  clearContext: () => Promise<void>
  openAiTools: () => void
  toggleMoreMenu: (trigger?: HTMLElement | null) => void
  closeMoreMenu: () => void
  activateShortcuts?: () => void
  refreshToken: (reason?: EafChatTokenReason) => Promise<string>
  resolvePageToken: () => Promise<string>
  getExistingSessionId: () => string | null
  restoreHistory: () => Promise<unknown>
  continueDocumentNavigation: (requestId: string, cancel?: boolean) => Promise<void>
  preparePageTransfer: () => Promise<EafPageTransfer>
  claimPageTransfer: (transfer: Pick<EafPageTransfer, 'sessionId' | 'transferTicket'>) => Promise<void>
  rebindPage: (bridge: EafPageBridge, page: EafPageDescriptor, navigationRequestId: string, resumeSessionId?: string) => Promise<void>
  disposeHost: () => void
}

function normalizeThemeLength(value?: number | string | null): string | null {
  if (typeof value === 'number') {
    return Number.isFinite(value) && value >= 0 ? `${value}px` : null
  }
  if (typeof value === 'string') {
    const trimmed = value.trim()
    return /^\d+(?:\.\d+)?(?:px|rem|em|vw|vh|%)$/i.test(trimmed) ? trimmed : null
  }
  return null
}

function sanitizeThemePaint(value?: string | null): string | null {
  if (typeof value !== 'string') return null
  const trimmed = value.trim()
  if (!trimmed || /[;{}<>]|url\s*\(|expression\s*\(/i.test(trimmed)) return null
  return trimmed
}

function sanitizeBrandLogoUrl(value?: string | null): string | null {
  if (typeof value !== 'string') return null
  const trimmed = value.trim()
  if (!trimmed || /[\u0000-\u001F"'<>\\]/.test(trimmed)) return null
  if (/^(?:https?:\/\/|\/(?!\/)|\.\.?\/)/i.test(trimmed)) return trimmed
  return null
}

/** 写入品牌锚点及可选公开外观覆盖；未显式传入的布局变量保留给宿主容器 CSS 级联覆盖 */
function applyChatTheme(
  root: HTMLElement,
  theme?: EafChatTheme,
) {
  const resolved = resolveEafChatThemePrimary({
    preset: theme?.preset,
    primaryColor: theme?.primaryColor,
  })
  root.style.setProperty('--reachai-chat-primary', resolved.primary)
  root.style.setProperty('--reachai-chat-spectrum-anchor', resolved.primary)
  root.style.setProperty('--reachai-chat-primary-rgb', resolved.rgb)
  if (theme?.preset && theme.preset in EAF_CHAT_THEME_PRESETS) {
    root.dataset.chatPreset = theme.preset
  } else if (resolved.source === 'default') {
    root.dataset.chatPreset = 'tech-purple'
  } else {
    delete root.dataset.chatPreset
  }

  const setOptionalVar = (name: string, value: string | null) => {
    if (value !== null) root.style.setProperty(name, value)
  }
  const headerBg = sanitizeThemePaint(theme?.headerBackground)
  setOptionalVar('--reachai-chat-header-bg', headerBg)
  if (headerBg && /^(?:#fff(?:fff)?|white|rgb\(\s*255\s*,\s*255\s*,\s*255\s*\))$/i.test(headerBg)) {
    root.dataset.headerTone = 'light'
  } else {
    delete root.dataset.headerTone
  }
  setOptionalVar('--reachai-chat-header-text', sanitizeThemePaint(theme?.headerTextColor))
  setOptionalVar('--reachai-chat-panel-radius', normalizeThemeLength(theme?.panelRadius))
  setOptionalVar('--reachai-chat-card-radius', normalizeThemeLength(theme?.cardRadius))
  setOptionalVar('--reachai-chat-width', normalizeThemeLength(theme?.width))
  setOptionalVar('--reachai-chat-height', normalizeThemeLength(theme?.height))
  setOptionalVar('--reachai-chat-offset-x', normalizeThemeLength(theme?.offsetX))
  setOptionalVar('--reachai-chat-panel-offset-y', normalizeThemeLength(theme?.panelOffsetY))
  setOptionalVar('--reachai-chat-launcher-offset-y', normalizeThemeLength(theme?.launcherOffsetY))
  if (typeof theme?.zIndex === 'number' && Number.isFinite(theme.zIndex)) {
    root.style.setProperty('--reachai-chat-z-index', String(Math.round(theme.zIndex)))
  }
}

export async function createEafChat(options: EafChatOptions): Promise<EafChatClient> {
  if (!options.agentId) throw new Error('agentId is required')
  const mount = typeof options.mount === 'string'
    ? document.querySelector<HTMLElement>(options.mount)
    : options.mount
  if (!mount) throw new Error('mount element not found')

  let activeBridge = options.bridge || createEafPageBridge({ route: location.pathname })
  let activePage = options.page
  let pageBindingEpoch = 0
  let pageRebinding = false
  const apiBase = resolveEafChatEmbedApiRoot(options.apiBase, options.embedPathPrefix)
  const locale = options.locale || 'zh-CN'
  let token = ''
  let context: Record<string, unknown> = { ...(options.context || {}) }
  const handledPageActions = new Set<string>()
  const inFlightPageActions = new Map<string, Promise<void>>()
  const pendingPageActionResults = new Map<string, PageActionResult>()
  const emittedPageActionEventIds = new Set<string>()
  let pageCatalogTimer: number | undefined
  let pageCatalogTokenSeen = false
  let destroyed = false
  const lifetime = new AbortController()
  let chatApp: App | null = null
  let hostInstance: EmbedChatHostInstance | null = null
  let sendInFlight = false
  function pollableActionCount(bridge: EafPageBridge) {
    return bridge.registeredActions.length + (bridge.supportsNavigation ? 1 : 0)
  }
  let registeredActionCount = pollableActionCount(activeBridge)
  let pendingNavigation: {
    requestId: string
    targetPageKey?: string
    route?: string
  } | null = null
  let unregisterPageCatalogChange: () => void = () => undefined
  const pageActionTurnCompletion = createPageActionTurnCompletion((result) => {
    // Let the synchronous conversation reducer finish processing its terminal
    // event before a host callback is allowed to navigate away.
    queueMicrotask(() => {
      if (!destroyed && pageActionTurnCompletion.isCurrent(result.sessionId, result.turnId)) {
        const { sessionId, turnId, ...data } = result
        options.onEvent?.({ type: 'page.action.result.settled', data, sessionId, turnId })
      }
    })
  })
  const documentNavigationReadiness = createDocumentNavigationReadiness((result) => {
    queueMicrotask(() => {
      if (!destroyed && documentNavigationReadiness.isCurrent(result.sessionId, result.turnId)) {
        const { sessionId, turnId, ...data } = result
        options.onEvent?.({ type: 'page.navigation.ready', data, sessionId, turnId })
      }
    })
  }, (result) => {
    // Let the waiting event finish updating the controller before submitting cancellation.
    setTimeout(() => {
      if (!destroyed && documentNavigationReadiness.isCurrent(result.sessionId, result.turnId)
          && hostInstance?.getExistingSessionId() === result.sessionId) {
        void hostInstance.continueDocumentNavigation(result.requestId, true).catch(reportError)
      }
    }, 0)
  })

  function publishPageActionDelivered(result: PageActionResultDelivered, sessionId: string) {
    if (!destroyed) pageActionTurnCompletion.delivered(sessionId, result)
    if (!destroyed) documentNavigationReadiness.delivered(sessionId, result)
    options.onEvent?.({ type: 'page.action.result.delivered', data: result, sessionId })
  }

  /**
   * 公开事件发布幂等（按 requestId）：只调用 onEvent，不执行 Bridge。
   * @returns 本次是否首次对外发布
   */
  function publishPageActionRequested(
    request: unknown,
    extras: { sessionId?: string; turnId?: string } = {},
  ): boolean {
    if (!targetsCurrentPage(request, activeBridge)) return false
    const data = request && typeof request === 'object'
      ? request as Record<string, unknown>
      : {}
    const requestId = String(data.requestId || '')
    if (requestId) {
      if (emittedPageActionEventIds.has(requestId)) return false
      emittedPageActionEventIds.add(requestId)
    }
    if (String(data.actionKey || '') === EAF_PAGE_NAVIGATE_ACTION && requestId) {
      const metadata = data.metadata && typeof data.metadata === 'object'
        ? data.metadata as Record<string, unknown>
        : {}
      pendingNavigation = {
        requestId,
        targetPageKey: typeof metadata.pageKey === 'string' ? metadata.pageKey : undefined,
        route: typeof metadata.route === 'string' ? metadata.route : undefined,
      }
    }
    options.onEvent?.({
      type: 'page.action.requested',
      data: request,
      sessionId: extras.sessionId,
      turnId: extras.turnId,
    })
    return true
  }

  /**
   * 统一 Page Bridge 执行入口（SSE / completion queue / poll 共用）。
   * onRequested 只 publish，禁止再次 dispatch，避免递归。
   */
  function dispatchOrSchedulePageAction(
    request: unknown,
    sessionId: string | undefined,
    responseMetadata?: Record<string, unknown>,
  ) {
    if (destroyed || token.startsWith('hosted.')) return
    if (!sessionId) {
      reportError(new Error('Page action requires an active embed session; no sessionId available'))
      return
    }
    const pageBridge = activeBridge
    const pageEpoch = pageBindingEpoch
    void dispatchPageActionExactlyOnce({
      request,
      bridge: pageBridge,
      sessionId,
      apiBase,
      token,
      handledPageActions,
      inFlightPageActions,
      pendingPageActionResults,
      responseMetadata,
      isActive: () => !destroyed,
      isCurrentPage: () => !pageRebinding && pageBindingEpoch === pageEpoch && activeBridge === pageBridge,
      signal: lifetime.signal,
      onRequested: (req) => publishPageActionRequested(req, { sessionId }),
      onClaimed: (req, traceId) => {
        pageActionTurnCompletion.claimed(sessionId, req.requestId, req.actionKey, traceId)
        documentNavigationReadiness.claimed(sessionId, req.requestId, req.actionKey, traceId)
      },
      onDelivered: (result) => publishPageActionDelivered(result, sessionId),
      onError: reportError,
      refreshToken: async () => {
        await refreshTokenForCurrentSession()
        return token
      },
    }).catch(reportError)
  }

  function resolvePageActionSessionId(event: EafChatEvent): string | undefined {
    if (event.sessionId) return event.sessionId
    const data = event.data && typeof event.data === 'object'
      ? event.data as Record<string, unknown>
      : {}
    if (data.sessionId != null && String(data.sessionId)) return String(data.sessionId)
    return hostInstance?.getExistingSessionId()
      || undefined
  }

  /**
   * Facade 公开事件出口。
   * 契约顺序：message.delta → ui.requested → page.action.requested → message.completed
   * Bridge/result 可晚于 completed；pending poll 属迟到补偿。
   */
  function forCurrentPage(response: EafChatMessageResponse): EafChatMessageResponse {
    const queue = response?.metadata?.pageActionQueue
    if (!Array.isArray(queue)) return response
    const visible = queue.filter(request => targetsCurrentPage(request, activeBridge))
    if (visible.length === queue.length) return response
    return { ...response, metadata: { ...response.metadata, pageActionQueue: visible } }
  }

  function emitPublicEvent(event: EafChatEvent) {
    // This event is generated only after the SDK validates the result POST ACK.
    // Never forward a similarly named event from the upstream conversation stream.
    if (event.type === 'page.action.result.delivered' || event.type === 'page.action.result.settled'
        || event.type === 'page.transfer.invalidated' || event.type === 'page.navigation.ready') return
    if (event.type === 'turn.preparing') {
      pageActionTurnCompletion.preparing(event.sessionId)
      documentNavigationReadiness.preparing(event.sessionId)
      if (options.pageTransfer === true) {
        options.onEvent?.({ type: 'page.transfer.invalidated', data: { reason: 'turn-started' }, sessionId: event.sessionId })
      }
      return
    }
    if (event.type === 'context.cleared') {
      if (options.pageTransfer === true) {
        options.onEvent?.({ type: 'page.transfer.invalidated', data: { reason: 'context-cleared' }, sessionId: event.sessionId })
      }
      return
    }
    if (event.type === 'turn.started') {
      pageActionTurnCompletion.started(event.sessionId, event.turnId)
      documentNavigationReadiness.started(event.sessionId, event.turnId)
      return
    }
    if (event.type === 'page.action.requested') {
      // 独立 SSE：先 publish，再统一 dispatch（不依赖 completion metadata）
      const published = publishPageActionRequested(event.data, {
        sessionId: event.sessionId,
        turnId: event.turnId,
      })
      dispatchOrSchedulePageAction(
        event.data,
        resolvePageActionSessionId(event),
        event.data && typeof event.data === 'object'
          ? (event.data as Record<string, unknown>).metadata as Record<string, unknown> | undefined
          : undefined,
      )
      if (published) pendingPollScheduler.notifyActivity()
      return
    }
    if (event.type === 'message.completed') {
      const response = forCurrentPage(event.data as EafChatMessageResponse)
      if (event.terminal === true && response?.metadata?.code === 'SUPERVISOR_COMPLETED') {
        pageActionTurnCompletion.completed(event.sessionId || response.sessionId, response.metadata.traceId, event.turnId)
      }
      if (event.terminal === false && response) {
        documentNavigationReadiness.waiting(event.sessionId || response.sessionId, event.turnId, response)
      }
      if (shell && !shell.isOpen()) {
        unread = true
        syncLauncherVisualState()
      }
      // 先同步 publish queue 中的 page.action（已由 SSE 发过的 requestId 会跳过）
      for (const request of pageActionQueueFromResponse(response)) {
        publishPageActionRequested(request, { sessionId: response.sessionId, turnId: response.turnId })
      }
      options.onEvent?.({ ...event, data: response })
      // Bridge / result POST 可晚于 completed（与 SSE 共用 dispatch 去重）
      void processMessageCompletion(response).catch(reportError)
      pendingPollScheduler.notifyActivity()
      return
    }
    options.onEvent?.(event)
  }

  async function processMessageCompletion(response: EafChatMessageResponse | null | undefined) {
    if (!response || destroyed || token.startsWith('hosted.')) return
    const sessionId = response.sessionId
      || hostInstance?.getExistingSessionId()
    const queue = pageActionQueueFromResponse(response)
    if (!sessionId) {
      if (queue.length > 0) {
        reportError(new Error('Page action requires an active embed session; no sessionId available'))
      }
      return
    }
    const pageBridge = activeBridge
    const pageEpoch = pageBindingEpoch
    await processMessagePageActionQueue({
      response,
      bridge: pageBridge,
      sessionId,
      apiBase,
      token,
      handledPageActions,
      inFlightPageActions,
      pendingPageActionResults,
      isActive: () => !destroyed,
      isCurrentPage: () => !pageRebinding && pageBindingEpoch === pageEpoch && activeBridge === pageBridge,
      signal: lifetime.signal,
      onRequested: (request) => publishPageActionRequested(request, { sessionId }),
      onClaimed: (request, traceId) => {
        pageActionTurnCompletion.claimed(sessionId, request.requestId, request.actionKey, traceId)
        documentNavigationReadiness.claimed(sessionId, request.requestId, request.actionKey, traceId)
      },
      onDelivered: (result) => publishPageActionDelivered(result, sessionId),
      onError: reportError,
      refreshToken: async () => {
        await refreshTokenForCurrentSession()
        return token
      },
    })
  }

  function reportError(error: unknown) {
    const wrapped = { message: error instanceof Error ? error.message : String(error), cause: error }
    options.onError?.(wrapped)
  }

  async function pollPendingPageActionsOnce() {
    if (destroyed || pageRebinding || token.startsWith('hosted.')) return
    const existingSessionId = hostInstance?.getExistingSessionId()
    if (!existingSessionId) return
    const pageBridge = activeBridge
    const pageEpoch = pageBindingEpoch
    await pollPendingPageActions({
      apiBase,
      token,
      sessionId: existingSessionId,
      bridge: pageBridge,
      handledPageActions,
      inFlightPageActions,
      pendingPageActionResults,
      context,
      isActive: () => !destroyed,
      isCurrentPage: () => !pageRebinding && pageBindingEpoch === pageEpoch && activeBridge === pageBridge,
      signal: lifetime.signal,
      onClaimed: (request, traceId) => {
        pageActionTurnCompletion.claimed(existingSessionId, request.requestId, request.actionKey, traceId)
        documentNavigationReadiness.claimed(existingSessionId, request.requestId, request.actionKey, traceId)
      },
      // poll 自己已 dispatch；此处只 publish，禁止再走 emitPublicEvent→dispatch 递归
      onEvent: (event) => {
        if (event.type === 'page.action.requested') {
          publishPageActionRequested(event.data, { sessionId: existingSessionId })
        } else if (event.type === 'page.action.result.delivered') {
          publishPageActionDelivered(event.data as PageActionResultDelivered, existingSessionId)
        }
      },
      onError: reportError,
      refreshToken: async () => {
        await refreshTokenForCurrentSession()
        return token
      },
    })
  }

  const pendingPollScheduler = createPendingPageActionPollScheduler({
    getSessionId: () => hostInstance?.getExistingSessionId() || null,
    hasRegisteredActions: () => !token.startsWith('hosted.') && pollableActionCount(activeBridge) > 0,
    isDestroyed: () => destroyed,
    poll: pollPendingPageActionsOnce,
    onError: reportError,
  })

  let authStatus: EafChatAuthStatus = 'loading'
  let messageInFlight = false
  let unread = false
  let shell!: EmbedChatShellController

  function syncLauncherVisualState() {
    if (!shell) return
    shell.setLauncherState(
      authStatus === 'error'
        ? 'error'
        : authStatus === 'loading' || messageInFlight
          ? 'thinking'
          : unread
            ? 'unread'
            : 'idle',
    )
  }

  function notifyOpenChange(open: boolean) {
    try {
      options.onOpenChange?.(open)
    } catch (error) {
      reportError(error)
    }
  }

  const effectiveLauncherVariant: EafChatLauncherVariant | undefined =
    options.launcher === false ? 'none' : options.theme?.launcherVariant

  shell = createEmbedChatShell({
    mount,
    position: options.position,
    initialOpen: options.initialOpen,
    brandName: options.theme?.brandName || 'ReachAI',
    brandSubtitle: options.theme?.brandSubtitle,
    brandLogoUrl: sanitizeBrandLogoUrl(options.theme?.brandLogoUrl),
    launcherVariant: effectiveLauncherVariant,
    locale,
    resizable: options.resizable,
    launcherDraggable: options.launcherDraggable,
    moreMenu: true,
    onMoreMenuToggle: (trigger) => hostInstance?.toggleMoreMenu(trigger),
    onOpen: () => {
      unread = false
      syncLauncherVisualState()
      pendingPollScheduler.notifyActivity()
      hostInstance?.activateShortcuts?.()
    },
    onClose: () => {
      hostInstance?.closeMoreMenu()
    },
    onOpenChange: notifyOpenChange,
  })
  shell.setMoreMenuAvailable(options.memories !== false || options.aiTools !== false)
  const { root, body: bodyEl, connectionStatus } = shell
  applyChatTheme(root, options.theme)

  function handleAuthState(state: EafChatAuthState) {
    authStatus = state.status
    root.dataset.authState = state.status
    connectionStatus.hidden = state.status === 'ready'
    if (shell.moreButton) shell.moreButton.disabled = state.status !== 'ready'
    if (state.status !== 'ready') hostInstance?.closeMoreMenu()
    connectionStatus.classList.toggle('is-error', state.status === 'error')
    connectionStatus.textContent = state.status === 'loading'
      ? (locale === 'en-US' ? 'Connecting' : '正在连接')
      : state.status === 'error'
        ? (locale === 'en-US' ? 'Connection failed' : '连接失败')
        : ''
    syncLauncherVisualState()
    try {
      options.onStateChange?.(state)
    } catch (error) {
      try {
        options.onError?.({
          message: 'ReachAI state callback failed',
          cause: error,
          code: 'STATE_CALLBACK_FAILED',
          phase: 'token',
          retryable: false,
        })
      } catch {
        // Consumer callbacks must not break SDK authentication state.
      }
    }
  }

  chatApp = createApp(EmbedChatHost, {
    apiBase,
    tokenProvider: options.tokenProvider,
    tokenTimeoutMs: options.tokenTimeoutMs,
    bridge: activeBridge,
    page: activePage,
    locale,
    placeholder: locale === 'zh-CN' ? '输入消息' : 'Type a message',
    preferStream: options.stream !== false,
    memoryPanel: options.memories !== false,
    aiToolPanel: options.aiTools !== false,
    businessWrites: options.businessWrites === true,
    shellHeaderMenu: true,
    shortcutsEnabled: options.shortcuts !== false,
    showDelegationRequest: options.showDelegationRequest === true,
    pageAwareness: options.pageAwareness === true,
    onMoreMenuExpandedChange: (expanded: boolean) => shell.setMoreMenuExpanded(expanded),
    onMoreMenuAvailableChange: (available: boolean) => shell.setMoreMenuAvailable(available),
    onEvent: emitPublicEvent,
    onError: (error: EafChatError) => options.onError?.(error),
    onAuthStateChange: handleAuthState,
    onTokenChanged: (nextToken: string) => {
      token = nextToken
      if (nextToken && !pageCatalogTokenSeen) {
        pageCatalogTokenSeen = true
        schedulePageCatalogRegistration(0)
      }
    },
    onSessionChanged: () => {
      pendingPollScheduler.notifyActivity()
    },
  })
  if (options.resultComponents) {
    const renderers = Object.entries(options.resultComponents)
      .filter(([key, render]) => validResultKey(key) && typeof render === 'function')
    chatApp.provide(resultComponents, new Map(renderers))
  }
  hostInstance = chatApp.mount(bodyEl) as EmbedChatHostInstance
  if (shell.isOpen()) hostInstance?.activateShortcuts?.()

  function subscribeToActiveBridge() {
    unregisterPageCatalogChange()
    unregisterPageCatalogChange = activeBridge.onActionDefinitionsChange(() => {
    schedulePageCatalogRegistration()
    const nextCount = pollableActionCount(activeBridge)
    pendingPollScheduler.notifyActionsChanged(registeredActionCount, nextCount)
    registeredActionCount = nextCount
    })
  }

  subscribeToActiveBridge()

  schedulePageCatalogRegistration(0)

  function schedulePageCatalogRegistration(delay = 250) {
    if (!options.pageRegistry || options.pageRegistry.registerOnStart === false || !activePage || !token || token.startsWith('hosted.')) return
    if (pageCatalogTimer) window.clearTimeout(pageCatalogTimer)
    pageCatalogTimer = window.setTimeout(() => {
      pageCatalogTimer = undefined
      void registerPageCatalog().catch(reportError)
    }, delay)
  }

  async function registerPageCatalog() {
    if (destroyed || !options.pageRegistry || !activePage) return
    if (!hostInstance || pageRebinding) throw new Error('Page registration requires a stable binding')
    const epoch = pageBindingEpoch
    const currentToken = await hostInstance.resolvePageToken()
    if (destroyed || pageRebinding || epoch !== pageBindingEpoch) {
      throw new DOMException('The page binding changed', 'AbortError')
    }
    await registerPageCatalogIfConfigured(apiBase, currentToken, options, activeBridge, activePage)
  }

  async function refreshTokenForCurrentSession() {
    if (!hostInstance) throw new Error('Embed chat host is not ready')
    const refreshed = await hostInstance.refreshToken('page-action')
    if (destroyed) throw new DOMException('The operation was aborted.', 'AbortError')
    token = refreshed
  }

  async function send(message: string): Promise<EafChatMessageResponse> {
    const text = message.trim()
    if (!text || !hostInstance || destroyed) return {}
    if (sendInFlight) throw new Error('Another message is still in flight')
    sendInFlight = true
    messageInFlight = true
    syncLauncherVisualState()
    pendingPollScheduler.notifyActivity()
    try {
      // 会话由 EmbedChatHost / EmbedTransport 唯一创建；完成事件由 Host onPublicEvent 转发
      const response = forCurrentPage(await hostInstance.sendMessage(text))
      // 与 UI 路径共用 processMessageCompletion；requestId/in-flight 保证精确一次
      await processMessageCompletion(response)
      pendingPollScheduler.notifyActivity()
      return response
    } catch (error) {
      reportError(error)
      throw error
    } finally {
      sendInFlight = false
      messageInFlight = false
      syncLauncherVisualState()
    }
  }

  const client = {
    get bridge() {
      return activeBridge
    },
    get sessionId() {
      return hostInstance?.getExistingSessionId() || null
    },
    isOpen() {
      return shell.isOpen()
    },
    open() {
      shell.open()
    },
    close() {
      shell.close()
    },
    toggle() {
      shell.toggle()
    },
    send,
    async clearContext() {
      if (!hostInstance || destroyed) throw new Error('Embed chat client has been destroyed')
      await hostInstance.clearContext()
    },
    async retry() {
      if (!hostInstance || destroyed) return
      const refreshed = await hostInstance.retryAuthentication()
      if (destroyed) throw new DOMException('The operation was aborted.', 'AbortError')
      token = refreshed
    },
    async rebindPage(binding: EafChatPageBinding) {
      if (destroyed) throw new Error('Embed chat client has been destroyed')
      if (!binding?.bridge || !binding.page?.pageKey) {
        throw new Error('rebindPage requires the target bridge and page.pageKey')
      }
      if (!hostInstance) throw new Error('Embed chat host is not ready')
      const navigation = pendingNavigation
      if (!navigation) {
        throw new Error('No platform navigation is pending; rebindPage is only valid after onNavigate')
      }
      if (navigation.targetPageKey && navigation.targetPageKey !== binding.page.pageKey) {
        throw new Error(`Target page does not match pending navigation: ${navigation.targetPageKey}`)
      }
      if (pageRebinding) throw new Error('Page navigation is already in progress')
      const previousActionCount = registeredActionCount
      pageBindingEpoch += 1
      pageRebinding = true
      try {
        await hostInstance.rebindPage(binding.bridge, binding.page, navigation.requestId)
        if (destroyed) throw new DOMException('The operation was aborted.', 'AbortError')
        activeBridge = binding.bridge
        activePage = binding.page
        registeredActionCount = pollableActionCount(activeBridge)
        subscribeToActiveBridge()
        pendingNavigation = null
        pendingPollScheduler.notifyActionsChanged(previousActionCount, registeredActionCount)
        schedulePageCatalogRegistration(0)
        pendingPollScheduler.notifyActivity()
      } finally {
        pageRebinding = false
      }
    },
    async resumePageNavigation(binding: EafChatPageBinding, navigation: EafPageNavigationResume) {
      if (destroyed) throw new Error('Embed chat client has been destroyed')
      if (!binding?.bridge || !binding.page?.pageKey || !navigation?.sessionId || !navigation.requestId) {
        throw new Error('A target bridge, page, session and navigation request are required')
      }
      if (!hostInstance) throw new Error('Embed chat host is not ready')
      if (pageRebinding) throw new Error('Page navigation is already in progress')
      const previousActionCount = registeredActionCount
      pageBindingEpoch += 1
      pageRebinding = true
      try {
        await hostInstance.rebindPage(binding.bridge, binding.page, navigation.requestId, navigation.sessionId)
        if (destroyed) throw new DOMException('The operation was aborted.', 'AbortError')
        activeBridge = binding.bridge
        activePage = binding.page
        registeredActionCount = pollableActionCount(activeBridge)
        subscribeToActiveBridge()
        await hostInstance.restoreHistory()
        pendingPollScheduler.notifyActionsChanged(previousActionCount, registeredActionCount)
        schedulePageCatalogRegistration(0)
        pendingPollScheduler.notifyActivity()
      } finally {
        pageRebinding = false
      }
      await hostInstance.continueDocumentNavigation(navigation.requestId)
    },
    async restoreHistory() {
      if (destroyed) throw new Error('Embed chat client has been destroyed')
      if (!hostInstance) throw new Error('Embed chat host is not ready')
      await hostInstance.restoreHistory()
    },
    async continuePageNavigation(requestId: string) {
      if (destroyed) throw new Error('Embed chat client has been destroyed')
      if (!hostInstance || pageRebinding) throw new Error('The target page is not ready')
      await hostInstance.continueDocumentNavigation(requestId)
    },
    async preparePageTransfer() {
      if (destroyed || !hostInstance) throw new Error('Embed chat host is not ready')
      if (pageRebinding) throw new Error('Page navigation is already in progress')
      return hostInstance.preparePageTransfer()
    },
    async resumePageTransfer(transfer: Pick<EafPageTransfer, 'sessionId' | 'transferTicket'>) {
      if (destroyed || !hostInstance) throw new Error('Embed chat host is not ready')
      if (pageRebinding) throw new Error('Page navigation is already in progress')
      pageBindingEpoch += 1
      pageRebinding = true
      try {
        await hostInstance.claimPageTransfer(transfer)
        if (destroyed) throw new DOMException('The operation was aborted.', 'AbortError')
        await hostInstance.restoreHistory()
        pendingPollScheduler.notifyActivity()
      } finally {
        pageRebinding = false
      }
    },
    registerPageCatalog,
    setContext(nextContext: Record<string, unknown>) {
      context = { ...context, ...(nextContext || {}) }
    },
    destroy() {
      destroyed = true
      pageActionTurnCompletion.clear()
      documentNavigationReadiness.clear()
      lifetime.abort()
      token = ''
      context = {}
      pendingPollScheduler.destroy()
      unregisterPageCatalogChange()
      if (pageCatalogTimer) window.clearTimeout(pageCatalogTimer)
      hostInstance?.disposeHost()
      chatApp?.unmount()
      chatApp = null
      hostInstance = null
      shell.destroy()
    },
  }

  // Vitest 专用：验证无 sessionId 时的安全失败路径（不进入正式公开 API 文档）
  if (typeof process !== 'undefined' && process.env?.VITEST) {
    Object.assign(client, {
      __emitPublicEventForTests: emitPublicEvent,
    })
  }

  return client
}

async function registerPageCatalogIfConfigured(
  embedApiRoot: string,
  token: string,
  options: EafChatOptions,
  bridge: EafPageBridge,
  page: EafPageDescriptor | undefined,
) {
  if (!options.pageRegistry || !page || !token || token.startsWith('hosted.')) return
  const response = await fetch(`${embedApiRoot}/pages/register`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({
      pageKey: page.pageKey,
      name: page.name || page.pageKey,
      routePattern: page.routePattern || bridge.route || location.pathname,
      replaceActions: true,
      actions: bridge.actionDefinitions.map(toCatalogAction),
      metadata: page.metadata || {},
    }),
  })
  const payload = await response.json().catch(() => ({}))
  if (!response.ok || !payload || typeof payload !== 'object' || 'code' in payload
      || payload.source !== 'SDK' || payload.page?.pageKey !== page.pageKey
      || !Array.isArray(payload.actions) || !payload.actions.every((action: { pageKey?: unknown; actionKey?: unknown } | null) =>
        action?.pageKey === page.pageKey && typeof action.actionKey === 'string' && action.actionKey.trim())) {
    throw requestError(payload?.message || `Page catalog registration failed: ${response.status}`, response.status)
  }
}

function toCatalogAction(action: EafPageActionDefinition) {
  return {
    actionKey: action.actionKey,
    title: action.title || action.actionKey,
    description: action.description || '',
    confirmRequired: action.confirmRequired === true,
    inputSchema: action.inputSchema || {},
    outputSchema: action.outputSchema || {},
    sampleArgs: action.sampleArgs || {},
    allowedAgentIds: action.allowedAgentIds || [],
    metadata: action.metadata || {},
  }
}

function requestError(message: string, status: number): Error & { status?: number } {
  const error = new Error(message) as Error & { status?: number }
  error.status = status
  return error
}

export function resolveEafChatEmbedApiRoot(apiBase?: string, embedPathPrefix?: string): string {
  const base = trimTrailingSlash((apiBase || '').trim())
  if (embedPathPrefix !== undefined) {
    const prefix = normalizePathPrefix(embedPathPrefix || '/api/embed')
    return joinBaseAndPrefix(stripPathSuffix(base, prefix), prefix)
  }
  if (isKnownEmbedApiRoot(base)) {
    return base
  }
  return joinBaseAndPrefix(base, '/api/embed')
}

export function resolveEafChatPlatformBase(apiBase?: string): string {
  const base = trimTrailingSlash((apiBase || '').trim())
  if (!base) return ''
  if (isKnownEmbedApiRoot(base)) {
    return base.replace(/\/api\/(?:reachai\/)?embed$/i, '')
  }
  return base
}

function joinBaseAndPrefix(base: string, prefix: string): string {
  const normalizedBase = trimTrailingSlash(base)
  const normalizedPrefix = normalizePathPrefix(prefix)
  if (!normalizedBase) return normalizedPrefix || ''
  if (!normalizedPrefix) return normalizedBase
  return `${normalizedBase}${normalizedPrefix}`
}

function stripPathSuffix(value: string, suffix: string): string {
  const normalizedSuffix = normalizePathPrefix(suffix)
  if (!value || !normalizedSuffix) return value
  return value.toLowerCase().endsWith(normalizedSuffix.toLowerCase())
    ? trimTrailingSlash(value.slice(0, -normalizedSuffix.length))
    : value
}

function normalizePathPrefix(value: string): string {
  const trimmed = trimTrailingSlash((value || '').trim())
  if (!trimmed) return ''
  return trimmed.startsWith('/') ? trimmed : `/${trimmed}`
}

function isKnownEmbedApiRoot(value: string): boolean {
  return /\/api\/(?:reachai\/)?embed$/i.test(value)
}

function trimTrailingSlash(value: string) {
  return value.endsWith('/') ? value.slice(0, -1) : value
}
