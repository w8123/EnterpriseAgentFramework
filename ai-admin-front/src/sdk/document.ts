import './document-theme.css'
import { createApp } from 'vue'
import Workspace from '../documents/Workspace.vue'
import ControlledPanel from '../interaction/ControlledPanel.vue'
import { readPanel, type UiReply } from '../interaction/controlledUi'
import {
  createEmbedClient,
  type DocumentOptions,
  type EmbedConnection,
  type DocumentHandle,
  type WorkspaceClient,
} from '../documents/client'

export { createEafPageBridge } from './eafPageBridge'
export type { DocumentOptions, DocumentHandle, EmbedConnection } from '../documents/client'
export type { WorkspaceDocument, WorkspaceInput, Anchor, LayoutInfo } from '../documents/types'
export interface MountDocuments extends EmbedConnection, DocumentOptions {
  container: HTMLElement
  onWriteback?: WorkspaceClient['writeback']
}

const mounted = new WeakSet<HTMLElement>()

/** Reuse the same controlled components on a non-document host. Only the host receives the reply. */
export function createControlledPanel(
  container: HTMLElement,
  components: unknown,
  onReply: (reply: UiReply) => void,
) {
  if (!container || mounted.has(container)) throw Error('请提供独立的交互面板容器')
  const items = readPanel(components)
  const app = createApp(ControlledPanel, { items, onReply })
  container.classList.add('reachai-documents-host')
  app.mount(container)
  mounted.add(container)
  let closed = false
  return {
    destroy() {
      if (closed) return
      closed = true
      app.unmount()
      container.classList.remove('reachai-documents-host')
      mounted.delete(container)
    },
  }
}
/** The host owns the container, credential provider and explicit business writeback. */
export function createDocumentWorkspace(
  config: MountDocuments,
): DocumentHandle & { destroy(): void; isDirty(): boolean } {
  const { container, session, tokenProvider, pageKey, baseUrl, agentName, onWriteback, ...options } = config
  if (!container || mounted.has(container)) throw Error('请提供独立的文档工作台容器')
  if (onWriteback && !options.documentId && !options.externalRef && !options.file)
    throw Error('回写必须绑定一份文档')
  const client = createEmbedClient({
    baseUrl,
    session,
    tokenProvider,
    pageKey,
    agentName,
    bridge: options.bridge,
  })
  if (onWriteback && !options.readOnly) client.writeback = onWriteback
  const app = createApp(Workspace, { client, options })
  container.classList.add('reachai-documents-host')
  const instance = app.mount(container) as unknown as { handle: DocumentHandle; dirty: boolean }
  mounted.add(container)
  let closed = false
  function ensureActive() {
    if (closed) throw Error('文档工作台已关闭')
    return instance.handle
  }
  return {
    snapshot: () => ensureActive().snapshot(),
    select: (a) => ensureActive().select(a),
    present: (r) => ensureActive().present(r),
    save: () => ensureActive().save(),
    run: (m) => ensureActive().run(m),
    exportFile: (review) => ensureActive().exportFile(review),
    exportFileAsync: (review) => ensureActive().exportFileAsync!(review),
    isDirty: () => !closed && instance.dirty,
    destroy() {
      if (!closed) {
        closed = true
        app.unmount()
        container.classList.remove('reachai-documents-host')
        mounted.delete(container)
      }
    },
  }
}
