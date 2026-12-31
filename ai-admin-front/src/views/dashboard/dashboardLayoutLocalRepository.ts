import type { DashboardLayoutDocument } from '@/types/operationsDashboard'
import {
  cloneLayoutDocument,
  DASHBOARD_LAYOUT_SCHEMA_VERSION,
  parseLayoutDocument,
} from './layoutEngine'
import { sanitizeLayoutItems } from './widgetRegistry'

/**
 * 当前账号的浏览器布局仓储。
 */
export interface DashboardLayoutRepository {
  load(): DashboardLayoutDocument | null
  /**
   * 保存布局并返回新文档（revision 自增）。
   * 存储失败时抛出 DashboardLayoutSaveError；调用方负责保留草稿并提示用户。
   */
  save(document: DashboardLayoutDocument): DashboardLayoutDocument
}

/** 存储写入失败（例如 localStorage 配额 / 隐私模式）时的受控错误。 */
export class DashboardLayoutSaveError extends Error {
  constructor(message = '当前浏览器布局保存失败，草稿未丢失，可重试或取消') {
    super(message)
    this.name = 'DashboardLayoutSaveError'
  }
}

const STORAGE_KEY = `reachai.dashboard.consoleLayout.local.v${DASHBOARD_LAYOUT_SCHEMA_VERSION}`

/**
 * 前端临时布局仓储：只保存“当前浏览器布局”。
 * 畸形数据、未知 schemaVersion 回退 null，由调用方回退默认布局。
 * 区分两种“空 items”：
 * - 文档本身就是空 items：用户刻意清空布局，照常返回；
 * - 文档 items 非空但全部 widgetKey 未知或 DISABLED（收口后为空）：返回 null 回退默认。
 */
export function createDashboardLayoutLocalRepository(
  ownerId: () => number | undefined,
  /** 当前身份工作台；每个身份各存一份布局，切换身份时概览随之切换。 */
  workspace?: () => string | undefined,
): DashboardLayoutRepository {
  function storageKey() {
    const id = ownerId()
    if (!(typeof id === 'number' && Number.isSafeInteger(id) && id > 0)) return null
    const scope = workspace?.()
    return scope ? `${STORAGE_KEY}.user.${id}.workspace.${scope}` : `${STORAGE_KEY}.user.${id}`
  }
  return {
    load(): DashboardLayoutDocument | null {
      if (typeof localStorage === 'undefined') return null
      try {
        const key = storageKey()
        const raw = key ? localStorage.getItem(key) : null
        if (!raw) return null
        const parsed = parseLayoutDocument(JSON.parse(raw))
        if (!parsed.ok) return null
        if (!parsed.document.items.length) return parsed.document
        const items = sanitizeLayoutItems(parsed.document.items)
        if (!items.length) return null
        return { ...parsed.document, items }
      } catch {
        return null
      }
    },
    save(document: DashboardLayoutDocument): DashboardLayoutDocument {
      const key = storageKey()
      if (!key) throw new DashboardLayoutSaveError('登录后才能保存个人布局')
      const next: DashboardLayoutDocument = {
        ...cloneLayoutDocument(document),
        schemaVersion: DASHBOARD_LAYOUT_SCHEMA_VERSION,
        revision: document.revision + 1,
      }
      if (typeof localStorage !== 'undefined') {
        try {
          localStorage.setItem(key, JSON.stringify(next))
        } catch (error) {
          throw new DashboardLayoutSaveError(
            error instanceof Error && error.message
              ? `当前浏览器布局保存失败（${error.message}），草稿未丢失，可重试或取消`
              : undefined,
          )
        }
      }
      return next
    },
  }
}
