import type { EafPageBridge } from '../sdk/eafPageBridge'
import type { DocumentHandle } from './client'
import type { Anchor } from './types'
import { assertAgentBudget } from './workspace'

/** Only registered actions participate. Host writeback and accepting content always remain user actions. */
export function registerDocumentActions(bridge: EafPageBridge, api: DocumentHandle) {
  const unregister: Array<() => void> = []
  const bind = (
    key: string,
    title: string,
    handle: (args: Record<string, unknown>) => unknown,
    confirmRequired = false,
  ) => {
    unregister.push(
      bridge.registerAction(
        'document.' + key,
        (args, event) => {
          // The bridge only displays its confirmation when the incoming request explicitly asks for it.
          if (confirmRequired && event.confirm !== true) throw Error('本操作需要页面确认')
          return handle(args)
        },
        { title, confirmRequired, description: title },
      ),
    )
  }
  const current = (args: Record<string, unknown>) => {
    const doc = api.snapshot()
    assertAgentBudget(doc)
    if (
      args.pageInstanceId !== bridge.pageInstanceId ||
      args.documentId !== doc.documentId ||
      args.revision !== doc.revision ||
      args.draftRevision !== doc.draftRevision
    )
      throw Error('页面或文档版本已变化，请重新获取上下文')
    return doc
  }
  try {
    bind('getContext', '查看当前文档标题、版本和页面标识', () => {
      const { documentId, revision, draftRevision, title, mode } = api.snapshot()
      return { pageInstanceId: bridge.pageInstanceId, documentId, revision, draftRevision, title, mode }
    })
    bind('read', '读取已授权的当前文档快照', (args) => current(args), true)
    bind('getSelection', '查看当前文档选区', (args) => current(args).selection ?? null, true)
    bind('locate', '按原文或当前页坐标定位', (args) => {
      const doc = current(args)
      if (args.anchor) api.select(args.anchor as Anchor)
      else {
        const { page, x, y, layoutId } = args
        if (!doc.layout || doc.layout.layoutId !== layoutId || typeof x !== 'number' || typeof y !== 'number')
          throw Error('请重新读取当前版面')
        const matches = doc.layout.blocks.filter(
          (b) => b.page === page && x >= b.x && x < b.x + b.width && y >= b.y && y < b.y + b.height,
        )
        const block = matches.length === 1 && doc.blocks.find((b) => b.id === matches[0].blockId)
        if (!block || !block.text) throw Error('无法唯一定位段落，请使用文字锚点')
        api.select({ blockId: block.id, start: 0, end: block.text.length, quote: block.text })
      }
      return { located: true }
    })
    bind(
      'present',
      '在当前文档展示批注和建议',
      (args) => {
        const { documentId, revision, draftRevision } = current(args)
        api.present({
          type: 'document',
          documentId,
          revision,
          draftRevision,
          suggestions: args.suggestions,
          comments: args.comments,
          highlights: args.highlights,
          components: args.components,
        })
        return { presented: true }
      },
      true,
    )
    bind(
      'runAgent',
      '请当前企业智能体处理文档',
      (args) => {
        current(args)
        if (typeof args.message !== 'string' || !args.message.trim() || args.message.length > 4000)
          throw Error('请提供文档任务')
        return api.run(args.message).then(() => ({ completed: true }))
      },
      true,
    )
  } catch (err) {
    unregister.forEach((remove) => remove())
    throw err
  }
  return () => unregister.forEach((remove) => remove())
}
