import type { BusinessObject, GlossaryEntry, ObjectIdentifier, ProjectSemantics, SemanticCard } from '@/api/projectSemantics'
import type { BusinessResource } from '@/api/projectBusinessResources'
import { pageReferences } from '@/components/semantics/semanticReferences'
import { cardId, retired, type SemanticDirectory } from './semanticDirectory'

export interface Topic {
  key: string
  title: string
  term?: GlossaryEntry
  capabilities: Set<BusinessResource>
  pages: Set<BusinessResource>
}
interface Issue { card: SemanticCard; row: BusinessResource; reason: string }
interface ObjectLink {
  row: BusinessResource
  identifiers: Set<ObjectIdentifier>
  suspended: boolean
}
export interface ObjectInsight {
  definition: BusinessObject
  metrics: Map<string, GlossaryEntry>
  providers: Map<BusinessResource, ObjectLink>
  consumers: Map<BusinessResource, ObjectLink>
}

// Exact aliases only. An ambiguous term is left as its own topic rather than binding to an arbitrary definition.
function uniqueIndex<T>(rows: T[], labels: (item: T) => (string | undefined)[]) {
  const result = new Map<string, T | null>()
  for (const row of rows) {
    for (const value of labels(row)) {
      const key = value?.trim()
      if (key) result.set(key, !result.has(key) || result.get(key) === row ? row : null)
    }
  }
  return result
}
export function semanticInsights(directory: SemanticDirectory, resources: BusinessResource[], glossary: GlossaryEntry[], scope: string,
  overview: Pick<ProjectSemantics, 'objects' | 'disputes'>) {
  const pages = resources.filter(row => row.subjectType === 'PAGE' && !retired(row))
  const byKey = uniqueIndex(pages, row => [row.qualifiedName])
  const resolve = pageReferences(pages.map(row => ({ pageKey: row.qualifiedName, title: row.title, routePattern: row.routePattern })))
  const terms = uniqueIndex(glossary, term => [term.term, term.key, ...term.aliases ?? []])
  const byTermKey = new Map(glossary.map(entry => [entry.key, entry]))
  const topics = new Map<string, Topic>()
  const objects = new Map<string, ObjectInsight>()
  for (const definition of overview.objects) {
    const metrics = new Map<string, GlossaryEntry>()
    for (const view of definition.perspectives ?? []) {
      for (const key of view.metricKeys) {
        const entry = byTermKey.get(key)
        if (entry?.category === 'METRIC') metrics.set(key, entry)
      }
    }
    objects.set(definition.key, { definition, metrics, providers: new Map(), consumers: new Map() })
  }
  const suspendedNames = new Set(overview.disputes.filter(item => item.status === 'OPEN').flatMap(item => item.qualifiedNames ?? []))
  const linkedCapabilities = new Set<BusinessResource>()
  const suspendedCapabilities = new Set<BusinessResource>()
  const issues: Issue[] = []
  let hidden = 0
  for (const { row, card } of directory.entries) {
    if (!row) {
      if (scope) hidden++
      continue
    }
    if (retired(row)) {
      issues.push({ row, card, reason: '能力来源缺失或已归档' })
      continue
    }
    const linked = new Set<BusinessResource>()
    const warnings = new Set<string>()
    const suspended = suspendedNames.has(card.qualifiedName)
    if (suspended) warnings.add('存在未裁决分歧，已暂停自动绑定')
    for (const direction of ['providers', 'consumers'] as const) {
      const pairs = direction === 'providers' ? card.providesObjects : card.acceptsObjects
      for (const pair of pairs ?? []) {
        const object = objects.get(pair.object)
        const id = object?.definition.identifiers.find(item => item.key === pair.identifier)
        if (!object || !id) {
          warnings.add(object ? '未登记标识 ' + pair.object + '.' + pair.identifier : '未登记业务对象 ' + pair.object)
          continue
        }
        const links = object[direction]
        if (!links.has(row)) links.set(row, { row, identifiers: new Set(), suspended })
        links.get(row)!.identifiers.add(id)
        linkedCapabilities.add(row)
        if (suspended) suspendedCapabilities.add(row)
      }
    }
    for (const location of card.pageLocations ?? []) {
      const reference = resolve(location)
      const page = reference.page && byKey.get(reference.page.pageKey)
      if (page) linked.add(page)
      if (reference.warning) warnings.add(reference.warning)
    }
    const labels = new Set(card.coveredMetrics?.map(m => m.trim()).filter(Boolean))
    const references = new Map<string, { title: string; term?: GlossaryEntry }>()
    for (const key of card.termKeys ?? []) {
      const term = byTermKey.get(key)
      if (term) references.set('term:' + key, { title: term.term, term })
      else warnings.add('未匹配到项目词条 ' + key)
    }
    for (const label of labels) {
      const term = terms.get(label) ?? undefined
      references.set(term ? 'term:' + term.key : 'metric:' + label, { title: term?.term || label, term })
    }
    if (warnings.size) issues.push({ row, card, reason: [...warnings].join('；') })
    // An explicit page location is useful even if no metric or alternative name was recorded.
    if (!references.size) {
      for (const page of linked) {
        const key = 'page:' + page.qualifiedName
        if (!topics.has(key)) topics.set(key, { key, title: page.title || page.qualifiedName, pages: new Set([page]), capabilities: new Set() })
        topics.get(key)!.capabilities.add(row)
      }
    }
    for (const [key, reference] of references) {
      if (!topics.has(key)) topics.set(key, { key, ...reference, pages: new Set(), capabilities: new Set() })
      const topic = topics.get(key)!
      topic.capabilities.add(row)
      for (const page of linked) topic.pages.add(page)
    }
  }
  return { topics, issues, hidden, objects, linkedCount: linkedCapabilities.size, suspendedCount: suspendedCapabilities.size }
}

type InsightRow = { key: string } & ({ issue: Issue } | { topic: Topic } | { object: ObjectInsight } | { term: GlossaryEntry; linked?: Topic })

export function searchInsights(keyword: string, section: string, glossary: GlossaryEntry[], insights?: ReturnType<typeof semanticInsights>,
  summaries?: ReadonlyMap<string, string>): InsightRow[] {
  const text = keyword.trim().toLowerCase()
  const matches = (...values: (string | undefined)[]) => !text || values.join(' ').toLowerCase().includes(text)
  if (section === 'objects') return [...insights?.objects.values() ?? []]
    .filter(({ definition, metrics, providers, consumers }) =>
      matches(definition.key, definition.name, definition.summary, ...definition.aliases ?? [])
      || definition.perspectives?.some(view => matches(view.key, view.name, ...view.aliases ?? [], ...view.metricKeys))
      || [...metrics.values()].some(term => matches(term.term, ...term.aliases ?? []))
      || definition.identifiers.some(id => matches(id.name, id.key, id.description))
      || [...providers.keys(), ...consumers.keys()].some(row => matches(row.title, row.qualifiedName)))
    .sort((a, b) => b.providers.size + b.consumers.size - a.providers.size - a.consumers.size)
    .map(object => ({ key: object.definition.key, object }))
  if (section === 'issues') return (insights?.issues || [])
    .filter(({ row, card, reason }) => matches(row.title, card.qualifiedName, reason, card.summary))
    .map(issue => ({ key: cardId(issue.card), issue }))
  if (section === 'topics') return [...insights?.topics.values() ?? []]
    .filter(topic => matches(topic.title, topic.term?.key, topic.term?.definition, ...topic.term?.aliases ?? [])
      || [...topic.capabilities, ...topic.pages].some(row => matches(row.title, row.qualifiedName, row.routePattern)))
    .sort((a, b) => b.capabilities.size - a.capabilities.size || b.pages.size - a.pages.size)
    .map(topic => ({ key: topic.key, topic }))
  return glossary.filter(term => (section !== 'rules' || ['RULE', 'METRIC'].includes(term.category))
    && matches(term.term, term.key, term.definition, ...term.aliases ?? [], JSON.stringify(term.codeMapping), summaries?.get(term.key)))
    .map(term => ({ key: term.key, term, linked: insights?.topics.get('term:' + term.key) }))
}
