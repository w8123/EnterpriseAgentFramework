import type { BusinessResource } from '@/api/projectBusinessResources'
import type { DisplayItem, GlossaryEntry, ProjectSemantics, SemanticDispute } from '@/api/projectSemantics'
import { metricSummaries } from '@/components/semantics/metricSemantics'
import { displayRelations, inventoryScope, searchInventory } from './displayInventory'
import { resourceTypes, inModule } from './resourceModel'
import { retired, type SemanticDirectory } from './semanticDirectory'
import { searchInsights, semanticInsights, type ObjectInsight, type Topic } from './semanticInsights'

export const sections = {
  dictionary: '业务词典', objects: '业务对象与关联', rules: '口径与计算规则', topics: '意图与资源关联', issues: '分歧与异常',
}
export type SemanticTab = keyof typeof sections
export const columns = {
  dictionary: ['业务词条', '类型', '定义摘要', '别名'],
  objects: ['业务对象', '标识类型', '关联词条', '标识字段'],
  rules: ['业务词条', '单位', '口径与计算规则', '适用范围'],
  topics: ['业务意图', '意图类型', '页面数据项', '数据来源'],
  issues: ['分歧与异常', '类型', '待核对内容', '适用范围'],
}
const categories = { METRIC: '指标', DIMENSION: '维度', STATUS: '状态', RULE: '规则' }
const intentTypes: Record<DisplayItem['purpose'], string> = {
  VALUE: '查询', MOM: '环比对比', YOY: '同期对比', TREND: '趋势分析', TARGET: '目标查询', LIST: '列表查询', SUMMARY: '汇总查询',
}
export interface SemanticRow {
  key: string; title: string; kind: string; description?: string; extra?: string
  term?: GlossaryEntry; linked?: Topic; object?: ObjectInsight; dispute?: SemanticDispute; resource?: BusinessResource
  summary?: string; pages?: BusinessResource[]; sources?: BusinessResource[]
  display?: DisplayItem; displays?: DisplayItem[]
}

// Keep page inventory, project definitions and module-scoped capability cards separate.
// Only a declared termKey links a data item to a dictionary entry.
export function semanticWorkbench(overview: ProjectSemantics, resources: BusinessResource[], scope: string,
  directory?: SemanticDirectory, inventoryValid = false) {
  const insights = directory && directory.revision === overview.revision
    ? semanticInsights(directory, resources, overview.glossary, scope, overview) : undefined
  const items = inventoryValid && (!directory || directory.revision === overview.revision)
    ? inventoryScope(overview.displayItems ?? [], scope) : []
  const relations = displayRelations(items, resources.filter(row => !retired(row) && inModule(row, scope)))
  const names = new Map(overview.objects.map(obj => [obj.key, obj.name]))
  const terms = new Map(overview.glossary.map(entry => [entry.key, entry]))
  const summaries = metricSummaries(overview)
  const searchLabels = new Map(overview.glossary.map(term => [term.key,
    [summaries.get(term.key), term.unit, ...term.objectKeys?.map(key => names.get(key) || key) ?? []].join(' ')]))
  const rows = (section: SemanticTab, keyword: string, history = false): SemanticRow[] => {
    const list = section === 'issues' && history ? [] : searchInsights(keyword, section, overview.glossary, insights, searchLabels)
    const entries: SemanticRow[] = list.map(item => {
      const key = item.key
      if ('term' in item) {
        const { term, linked } = item
        return { key, title: term.term, kind: categories[term.category], description: term.definition, term, linked,
          summary: summaries.get(key), displays: Array.from(relations.byTerm.get(key) ?? []),
          extra: section === 'rules' ? term.objectKeys?.map(k => names.get(k) || k).join('、') : term.aliases?.join('、') }
      }
      if ('object' in item) {
        const { definition, metrics } = item.object
        return { key, title: definition.name, kind: definition.identifiers.map(id => id.name).join('、'),
          description: [...metrics.values()].map(t => t.term).join('、') || definition.perspectives?.map(v => v.name).join('、'),
          extra: definition.identifiers.map(id => id.key).join('、'), object: item.object }
      }
      if ('topic' in item) {
        const { topic } = item
        return { key, title: topic.title, kind: topic.term ? '业务词条' : topic.key.startsWith('page:') ? '业务页面' : '能力语义',
          term: topic.term, pages: [...topic.pages], sources: [...topic.capabilities],
          displays: topic.term ? Array.from(relations.byTerm.get(topic.term.key) ?? []) : [] }
      }
      const { row, reason } = item.issue
      return { key, title: row.title || row.qualifiedName, kind: '关联异常', description: reason, resource: row }
    })
    if (section === 'issues') {
      const disputes = overview.disputes.filter(d => d.status === (history ? 'RESOLVED' : 'OPEN'))
        .map(dispute => ({ key: 'dispute:' + dispute.id, title: dispute.title, kind: history ? '已裁决' : '口径分歧',
          description: dispute.question, extra: '项目共享', dispute,
          summary: history ? [dispute.options.find(o => o.key === dispute.selectedOption)?.label, dispute.resolutionNote].filter(Boolean).join(' · ') : '' }))
        .filter(row => [row.title, row.description, row.summary, row.dispute.glossaryKey, ...row.dispute.qualifiedNames ?? []]
          .join(' ').toLowerCase().includes(keyword.trim().toLowerCase()))
      return [...disputes, ...entries]
    }
    if (section === 'topics') {
      const query = keyword.trim().toLowerCase()
      const matches = query ? new Set(searchInventory(items, keyword, '', overview)) : null
      for (const display of items) {
        const page = relations.page(display)
        const term = display.termKey ? terms.get(display.termKey) : undefined
        const kind = intentTypes[display.purpose]
        const verb = display.purpose === 'YOY' || display.purpose === 'MOM' ? '对比' : '查询'
        const title = display.title.startsWith(verb) ? display.title : verb + display.title
        const sources = new Set<BusinessResource>()
        for (const binding of display.bindings ?? []) {
          const row = relations.capability(binding)
          if (row) sources.add(row)
        }
        if (matches && !matches.has(display) && !kind.includes(query) && !title.toLowerCase().includes(query) &&
          ![page, ...sources].some(row => row?.title?.toLowerCase().includes(query))) continue
        entries.push({ key: 'display:' + display.key, title, kind, display, term,
          pages: page ? [page] : [], sources: [...sources],
          description: page ? undefined : display.pageTitle || display.routePath || display.pageKey })
      }
    }
    return entries
  }
  return { insights, rows }
}

export function resourceLabel(row: BusinessResource) {
  return resourceTypes[row.subjectType] + ' ' + (row.title || row.qualifiedName)
}
