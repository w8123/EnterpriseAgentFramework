import type { BusinessResource } from '@/api/projectBusinessResources'
import type { DisplayBinding, DisplayItem, GlossaryEntry, ProjectSemantics } from '@/api/projectSemantics'
import { pageReferences } from '@/components/semantics/semanticReferences'
import { bindingKey, displayRelations, purposes } from './displayInventory'

export type DisplayNode = 'page' | 'term' | 'item' | 'field' | 'cap'
export const termTypes = { METRIC: '指标', RULE: '规则', DIMENSION: '维度', STATUS: '状态' }
export const relationNames = { field: '同字段', term: '同词条', page: '同页面', cap: '同能力' }
export type Relation = keyof typeof relationNames

export function purposeName(row: DisplayItem, term?: GlossaryEntry) {
  if (row.purpose !== 'VALUE' || term?.category === 'METRIC') return purposes[row.purpose]
  return '字段值'
}

function capabilityKey(binding: DisplayBinding) {
  return binding.assetKind && binding.qualifiedName ? JSON.stringify([binding.assetKind, binding.qualifiedName]) : undefined
}

// Resolve only registered keys and unambiguous page routes. A title or a matching unit is not a binding.
export function indexDisplayPaths(rows: DisplayItem[], overview: ProjectSemantics, resources: BusinessResource[]) {
  const resolve = pageReferences(overview.registeredPages ?? [])
  const terms = new Map(overview.glossary.map(entry => [entry.key, entry]))
  const relations = displayRelations(rows, resources)
  const byCap = new Map<string, Set<DisplayItem>>()
  const byPage = new Map<string, Set<DisplayItem>>()
  const paths = new Map(rows.map(row => {
    const term = row.termKey ? terms.get(row.termKey) : undefined
    const { page, warning } = resolve(row)
    const pageKey = row.pageKey || page?.pageKey
    const resource = relations.page(pageKey && !row.pageKey ? { ...row, pageKey } : row)
    if (pageKey) {
      if (!byPage.has(pageKey)) byPage.set(pageKey, new Set())
      byPage.get(pageKey)!.add(row)
    }
    const sources = (row.bindings ?? []).map(binding => {
      const key = capabilityKey(binding)
      if (key) {
        if (!byCap.has(key)) byCap.set(key, new Set())
        byCap.get(key)!.add(row)
      }
      return { binding, capability: key ? relations.capability(binding) : undefined }
    })
    const association = term ? '已关联' : row.termKey ? '词条失效' : '未关联'
    const pageTitle = resource?.title || page?.title || row.pageTitle || row.routePath || row.pageKey
    return [row.key, { row, pageKey, pageTitle, pageWarning: warning, pageResource: resource, term, association,
      purpose: purposeName(row, term), sources }]
  }))
  function related(row: DisplayItem, binding?: DisplayBinding) {
    const path = paths.get(row.key)!
    const capKey = binding && capabilityKey(binding)
    return {
      field: binding && capKey && binding.path ? relations.byField.get(bindingKey(binding)) : undefined,
      term: path.term ? relations.byTerm.get(path.term.key) : undefined,
      page: path.pageKey ? byPage.get(path.pageKey) : undefined,
      cap: capKey ? byCap.get(capKey) : undefined,
    }
  }
  function forResource(resource: BusinessResource) {
    const result = resource.subjectType === 'PAGE' ? byPage.get(resource.qualifiedName)
      : byCap.get(JSON.stringify([resource.subjectType, resource.qualifiedName]))
    return Array.from(result ?? [], row => paths.get(row.key)!)
  }
  return { path: (row: DisplayItem) => paths.get(row.key)!, related, terms, forResource }
}
export type DisplayPath = ReturnType<ReturnType<typeof indexDisplayPaths>['path']>
