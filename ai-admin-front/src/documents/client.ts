import type {
  DocumentSummary,
  DocContent,
  DocumentMode,
  WorkspaceDocument,
  WorkspaceInput,
  Anchor,
} from './types'
import type { EafPageBridge } from '../sdk/eafPageBridge'

import type { PdfEdit, PdfPage, PdfPreview } from './pdf/model'

export type Command =
  | { action: 'PDF_PAGE'; id: string; revision: number; page: number }
  | ({ action: 'PDF_PREVIEW' } & PdfEdit)
  | ({ action: 'PDF_APPLY'; proof: string; comments: DocContent['comments']; suggestions: DocContent['suggestions'] } & PdfEdit)
  | { action: 'PDF_RESTORE'; id: string; baseRevision: number; revision: number }
  | { action: 'LIST' }
  | { action: 'GET' | 'HISTORY'; id: string }
  | { action: 'CREATE' | 'PDF_CREATE'; title: string; content: DocContent; externalRef?: string }
  | { action: 'VERSION'; id: string; revision: number }
  | { action: 'SAVE'; id: string; baseRevision: number; title: string; label?: string; content: DocContent }
export type ResponseBody<C> = C extends { action: 'PDF_PAGE' }
  ? PdfPage
  : C extends { action: 'PDF_PREVIEW' }
  ? PdfPreview
  : C extends { action: 'LIST' }
  ? { documents: DocumentSummary[] }
  : C extends { action: 'HISTORY' }
    ? { versions: DocumentSummary[] }
    : WorkspaceDocument

export interface AgentOption {
  id: string
  name: string
  description?: string
}
export interface Turn {
  agentId: string
  sessionId?: string
  message: string
  workspace: WorkspaceInput
  files: File[]
}
export interface Answer {
  answer?: string
  sessionId?: string
  metadata?: { workspaceResult?: unknown; traceId?: string }
  success?: boolean
}
export interface WorkspaceClient {
  /** Only clients with an authenticated, model-backed document route can run with an empty agentId. */
  defaultAssistant?: Pick<AgentOption, 'name' | 'description'>
  command: <C extends Command>(request: C) => Promise<ResponseBody<C>>
  agents: () => Promise<AgentOption[]>
  run?: (request: Turn, signal: AbortSignal) => Promise<Answer>
  artifact?: (id: string) => Promise<File>
  upload?: boolean
  writeback?: (current: WorkspaceDocument, file: Blob) => Promise<void>
}
export interface WordFont {
  family: string
  bytes: Uint8Array
  weight?: number
  italic?: boolean
  faceIndex?: number
}
export interface DocumentOptions {
  /** Host-provided licensed fonts are used in memory, never sent with a draft. */
  wordFonts?: () => Promise<readonly WordFont[]>
  /** Select the import engine for new DOCX files. Existing drafts keep their format. */
  wordEngine?: 'native' | 'classic'
  title?: string
  documentId?: string
  externalRef?: string
  file?: File
  mode?: DocumentMode
  agentId?: string
  hideAssistant?: boolean
  readOnly?: boolean
  bridge?: EafPageBridge
  onEvent?: (name: string, value: unknown) => void
}
export interface DocumentHandle {
  snapshot: () => WorkspaceInput & { draftRevision: number }
  select: (anchor: Anchor) => void
  present: (value: unknown) => void
  run: (message: string) => Promise<void>
  save: () => Promise<void>
  exportFile: (review?: boolean) => Blob
  exportFileAsync?: (review?: boolean) => Promise<Blob>
}

export class DocumentError extends Error {
  constructor(
    message: string,
    readonly status: number,
  ) {
    super(message)
  }
}
export interface EmbedConnection {
  baseUrl: string
  // Hosts can provide an active session, or let the SDK bind a new one using a short-lived token.
  tokenProvider?: (page: {
    pageKey: string
    pageInstanceId: string
    route: string
    origin: string
  }) => Promise<string | { token: string }>
  pageKey?: string
  bridge?: EafPageBridge
  // A token and its session are resolved together on every call. Never persist the token.
  session?: () => Promise<{ token: string; sessionId: string }> | { token: string; sessionId: string }
  agentName?: string
}
export function createEmbedClient(connection: EmbedConnection): WorkspaceClient {
  const base = new URL(connection.baseUrl, document.baseURI)
  if (
    !['http:', 'https:'].includes(base.protocol) ||
    base.search ||
    base.hash ||
    base.username ||
    base.password
  )
    throw Error('无效的服务地址')
  if (!connection.session && !connection.tokenProvider) throw Error('请提供嵌入令牌或已建立的会话')
  const page = Object.freeze({
    pageKey: connection.pageKey || 'documents',
    pageInstanceId:
      connection.bridge?.pageInstanceId ||
      'document-' +
        Array.from(crypto.getRandomValues(new Uint8Array(16)), (x) => x.toString(16).padStart(2, '0')).join(
          '',
        ),
    route: connection.bridge?.route || location.pathname,
    origin: location.origin,
  })
  let bound = ''
  let opening: Promise<string> | undefined
  async function credentials(signal?: AbortSignal) {
    if (connection.session) return connection.session()
    const fresh = await connection.tokenProvider!(page)
    const token = (typeof fresh === 'string' ? fresh : fresh?.token)?.replace(/^Bearer +/i, '')
    if (!token) throw Error('未收到有效嵌入令牌')
    if (!bound) {
      opening ??= fetch(base.href.replace(/\/$/, '') + '/api/embed/chat/sessions', {
        method: 'POST',
        credentials: 'omit',
        redirect: 'error',
        signal,
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
        body: JSON.stringify({
          pageKey: page.pageKey,
          pageInstanceId: page.pageInstanceId,
          route: page.route,
          bridgeActions: connection.bridge?.registeredActions ?? [],
          sdkVersion: 'documents-1',
        }),
      })
        .then(async (r) => {
          const data = await r.json().catch(() => null)
          if (!r.ok || data?.code !== 200 || typeof data.data?.sessionId !== 'string' || !data.data.sessionId.trim())
            throw new DocumentError(data?.message || '无法建立嵌入会话', r.status)
          return String(data.data.sessionId)
        })
        .finally(() => {
          opening = undefined
        })
      return { sessionId: await opening, token }
    }
    return { sessionId: bound, token }
  }
  async function request(path: string, body?: unknown, signal?: AbortSignal, download = false) {
    const { token: rawToken, sessionId } = await credentials(signal)
    const token = rawToken?.replace(/^Bearer +/i, '')
    if (
      !token ||
      !sessionId ||
      sessionId !== sessionId.trim() ||
      !/^[-.\w:]{1,160}$/.test(sessionId) ||
      /^\.+$/.test(sessionId)
    )
      throw Error('请先建立嵌入会话')
    if (bound && bound !== sessionId) throw Error('会话已切换，请重新打开文档工作台')
    bound = sessionId
    const headers: Record<string, string> = { Authorization: 'Bearer ' + token }
    const form = body instanceof FormData
    if (body && !form) headers['Content-Type'] = 'application/json'
    const resp = await fetch(
      base.href.replace(/\/$/, '') + '/api/embed/chat/sessions/' + encodeURIComponent(sessionId) + path,
      {
        method: body ? 'POST' : 'GET',
        headers,
        signal,
        credentials: 'omit',
        redirect: 'error',
        body: form ? body : body ? JSON.stringify(body) : undefined,
      },
    )
    if (download && resp.ok) return resp.blob()
    const payload = await resp.json().catch(() => null)
    const documentCommand = path === '/documents/commands'
    if (!resp.ok || !payload || typeof payload !== 'object' || Array.isArray(payload)
      || (documentCommand ? 'code' in payload : payload.code !== 200 || !payload.data)) {
      throw new DocumentError(payload?.message || '文档请求失败', resp.status)
    }
    return documentCommand ? payload : payload.data
  }
  return {
    command: (cmd) => request('/documents/commands', cmd),
    agents: async () => [{ id: 'bound', name: connection.agentName || '企业智能体' }],
    upload: true,
    async run({ message, workspace, files }, signal) {
      const ids: string[] = []
      if (
        files.length > 8 ||
        files.some((f) => f.size > 4194304) ||
        files.reduce((n, f) => n + f.size, 0) > 8388608
      )
        throw Error('办公文件每个不超过 4 MiB，最多 8 个，共 8 MiB')
      for (const f of files) {
        const form = new FormData()
        form.append('file', f)
        const artifact = await request('/files', form, signal)
        if (!artifact.id) throw Error('未收到办公文件标识')
        ids.push(artifact.id)
      }
      return request('/messages', { message, workspace, officeFileIds: ids.length ? ids : undefined }, signal)
    },
    async artifact(id) {
      if (!/^[0-9a-f-]{36}$/.test(id)) throw Error('无效的办公文件标识')
      return new File([await request('/files/' + id, undefined, undefined, true)], '候选文件.docx')
    },
  }
}
