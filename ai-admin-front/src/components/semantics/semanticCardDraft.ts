import type { BusinessDomain, PageLocation, RegisteredPage, SemanticCard } from '@/api/projectSemantics'
import { codeMapping, codeRows, lines } from './semanticEditing'

export function cardDraft(card?: SemanticCard) {
  return {
    domainKey: card?.domainKey ?? '',
    termKeys: [...card?.termKeys ?? []],
    summary: card?.summary ?? '',
    metrics: card?.coveredMetrics?.join('\n') ?? '',
    args: (card?.argHints ?? []).map(({ codeMap, ...rest }) => ({ ...rest, codes: codeRows(codeMap) })),
    fields: (card?.fieldSemantics ?? []).map(row => ({ ...row })),
    caveats: [...card?.caveats ?? []],
    pages: (card?.pageLocations ?? []).map(page => ({
      ...page, breadcrumb: Array.isArray(page.breadcrumb) ? page.breadcrumb.join(' → ') : page.breadcrumb,
    })),
    evidence: (card?.evidence ?? []).map(item => typeof item === 'string' ? { text: item } : {
      ...item, lines: item.lines?.toString(),
    }),
  }
}

type Draft = ReturnType<typeof cardDraft>
function required(text: string | undefined, field: string) {
  if (!text?.trim()) throw new Error(`请填写${field}，或移除空白项。`)
  return text.trim()
}

export function buildSemanticCard(draft: Draft, owner: Pick<SemanticCard, 'qualifiedName' | 'assetKind'>,
  domains: BusinessDomain[], original?: SemanticCard, registeredPages: RegisteredPage[] = []): SemanticCard {
  const domain = domains.find(item => item.key === draft.domainKey)
  const pages: PageLocation[] = draft.pages.map((page, index) => {
    if (!page.pageKey?.trim() && !page.routePath?.trim() && !page.breadcrumb?.trim()) {
      throw new Error('关联页面需填写页面标识、路由或导航路径中的至少一项。')
    }
    const previous = original?.pageLocations?.[index]?.breadcrumb
    const registered = page.pageKey && registeredPages.some(item => item.pageKey === page.pageKey)
    return { ...page, routePath: registered ? undefined : page.routePath,
      breadcrumb: Array.isArray(previous) && previous.join(' → ') === page.breadcrumb
      ? previous : page.breadcrumb }
  })
  const result: SemanticCard = {
    qualifiedName: owner.qualifiedName, assetKind: owner.assetKind, humanLocked: true,
    domainKey: draft.domainKey || null,
    termKeys: draft.termKeys,
    domainName: domain?.name ?? (draft.domainKey === (original?.domainKey ?? '') ? original?.domainName : null) ?? null,
    summary: draft.summary.trim() || undefined, coveredMetrics: lines(draft.metrics),
    argHints: draft.args.map(({ codes, ...hint }) => ({
      ...hint, name: required(hint.name, '参数名'), codeMap: codeMapping(codes),
    })),
    fieldSemantics: draft.fields.map(field => ({ ...field, path: required(field.path, '返回字段路径') })),
    caveats: draft.caveats.map(item => required(item, '注意事项')),
    pageLocations: pages,
    evidence: draft.evidence.map((item, index) => {
      if ('text' in item) return required(item.text, '证据说明')
      const prev = original?.evidence?.[index]
      const previous = typeof prev === 'object' ? prev.lines : undefined
      return { ...item, path: required(item.path, '源码路径'),
        lines: previous?.toString() === item.lines ? previous : item.lines }
    }),
  }
  // Leave executable declarations and their verified hashes to the server on a console edit.
  const retained = original?.usages?.length || original?.accepts?.length || original?.provides?.length
  if (!retained && !result.summary && !draft.termKeys.length && !result.coveredMetrics?.length && !draft.args.length && !draft.fields.length
    && !draft.caveats.length && !pages.length && !draft.evidence.length) throw new Error('请至少填写一项业务语义。')
  // Optional text must be omitted when cleared. Zero and false are valid parameter values.
  return JSON.parse(JSON.stringify(result, (_, value) => typeof value === 'string' && !value.trim() ? undefined : value))
}
