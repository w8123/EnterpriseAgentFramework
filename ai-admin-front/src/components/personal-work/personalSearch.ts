import type { WorkTab } from '@/api/personalWork'

export const searchExamples = [
  '我昨天交给 AI 的事情还有哪些没办完？',
  '帮我找到上次分析华东区销售情况的对话。',
  '最近有哪些审批一直没有处理？',
  '帮我整理一下本周的 AI 工作成果。',
]

export interface PersonalSearch {
  interpreted: boolean
  scope: 'both' | 'work' | 'chat'
  keyword: string
  labels: string[]
  matchAll?: boolean
  tab?: WorkTab
  kind?: 'delegation'
  searchMode?: 'open' | 'approvals' | 'unreadReports' | 'results'
  updatedFrom?: number
  updatedUntil?: number
  delegatedFrom?: number
  delegatedUntil?: number
  dateLabel?: string
}

export function literalSearch(text: string): PersonalSearch {
  return { interpreted: false, scope: 'both', keyword: text.trim(), labels: [] }
}

const datePattern = /今天|今日|昨天|昨日|前天|本周|这周|上周|本星期|这星期|上星期|本月|这个月|上个月|上月|(?:最近|近|过去)\s*(?:一周|一个月|[1-9]\d?\s*天)|最近|近期/
const conversation = /对话(?:记录)?|会话(?:记录)?|聊天(?:记录)?/
const approval = /审批|审核/
const pending = /待我(?:处理|确认|审[核批])|待办|待[审处](?:理|批|核)|(?:还|一直)?(?:没(?:有)?|未)(?:处理|审[核批]|确认)/
const delegation = /(?:交给|委托给?|交由|委派给?|安排给?)\s*AI|AI\s*(?:委托|委派)|(?:委托|委派)(?=的(?:任务|工作|事))/i
const open = /(?:还|一直)?(?:没(?:有)?|未|尚未)(?:办完|办结|结束|做完|完成|处理完|处理好)|未完结|没完[成结]?/
const results = /(?:工作)?(?:成果|产出|结果)/
const work = /任务|工作|事项|事情|待办|汇报|报告|审批|审核|委托|委派|待我|跟进|处理中/
const question = /^(?:请|帮我|替我|给我|搜索|查找|查询|查看|找[到出]|列出|看看|整理|总结|汇总)|哪些|有什么|多少|还有什么/
const command = /^(?:\s|请|帮我|替我|给我|(?:查一查|查找|查询|查看|查|搜[索]?|找[到出]?|列[出]?|整理|总结|汇总|看看|看)(?:一下)?|我?(?:最近一次|上一次|上次|最新(?:一次)?))+/
const fillers = /(?:还)?有(?:哪些|多少|什么)|哪些|什么|多少|一直|仍然|还有/g

function calendarDate(date: Date) {
  return [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('/')
}

// Local calendar boundaries, including 23/25-hour days. The upper bound is always exclusive.
function rangeFor(term: string, now: Date, byDelegation: boolean) {
  const day = (offset: number) => new Date(now.getFullYear(), now.getMonth(), now.getDate() + offset)
  const monday = -(now.getDay() + 6) % 7
  let start = day(0)
  let end = day(1)
  if (/昨天|昨日|前天/.test(term)) {
    const delta = term === '前天' ? -2 : -1
    start = day(delta)
    end = day(delta + 1)
  } else if (/上周|上星期/.test(term)) {
    start = day(monday - 7)
    end = day(monday)
  } else if (/本周|这周|本星期|这星期/.test(term)) {
    start = day(monday)
  } else if (/上个月|上月/.test(term)) {
    start = new Date(now.getFullYear(), now.getMonth() - 1, 1)
    end = new Date(now.getFullYear(), now.getMonth(), 1)
  } else if (/本月|这个月/.test(term)) {
    start = new Date(now.getFullYear(), now.getMonth(), 1)
  } else if (/近|过去/.test(term)) {
    const days = Number(term.match(/\d+/)?.[0]) || (term.includes('月') ? 30 : 7)
    start = day(1 - days)
  }
  const first = calendarDate(start)
  const last = calendarDate(new Date(end.getTime() - 1))
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || '本地时间'
  return {
    ...(byDelegation
      ? { delegatedFrom:start.getTime(), delegatedUntil:end.getTime() }
      : { updatedFrom:start.getTime(), updatedUntil:end.getTime() }),
    dateLabel: (byDelegation ? '委托于 ' : '更新于 ') + first + (first === last ? '' : ' 至 ' + last) + ' · 浏览器时区 ' + zone,
  }
}

function clean(text: string) {
  return text.replace(command, '').replace(fillers, '').replace(/[？?。，,！!、：:]/g, ' ')
    .replace(/^(?:\s|我|的|关于|有关|跟|和|所有|全部)+|(?:\s|的|吗|呢|了|都|相关|有关)+$/g, '').trim()
}

/** Pure browser-side intent recognition. Only existing directory filters and literal terms reach Control. */
export function parsePersonalSearch(raw: string, now = new Date()): PersonalSearch {
  const text = raw.trim()
  const literal = literalSearch(text)
  const chat = conversation.test(text)
  const date = text.match(datePattern)?.[0]
  const latest = /上次|上一次|最近一次|最新/.test(text)
  const explicit = question.test(text) || latest || date || open.test(text) || pending.test(text) || /未读/.test(text)
  if (!explicit || (!chat && !work.test(text) && !delegation.test(text) && !open.test(text))) return literal
  // Unsupported dates should not silently turn into a different calendar filter.
  if (/(?:\d+年|\d+月|\d+[日号]|去年|明天|下周|下月|上上|最近(?:半|几|两|三|四|五|六|七|八|九|十))/.test(text)) return literal
  let rest = text.replace(/最近一次/, '上次')
  const when = rest.match(datePattern)?.[0]
  const assigned = rest.search(delegation)
  const byDelegation = !chat && !!when && assigned > rest.indexOf(when)
    && !/(?:更新|变更|进展|办结|完成|汇报)/.test(rest.slice(rest.indexOf(when), assigned))
  if (when) rest = rest.replace(when, '')
  if (datePattern.test(rest)) return literal
  const search: PersonalSearch = {
    interpreted: true, scope: chat ? 'chat' : 'work', labels: [chat ? '我的对话' : '我的工作'],
    keyword: '', ...(when ? rangeFor(when, now, byDelegation) : {}),
  }
  if (latest) search.labels.push('最近更新优先')

  if (chat) {
    const topic = clean(rest.replace(conversation, '')).replace(/^(?:讨论|分析|聊聊|聊过|聊|询问|包含|含有)(?:一下|过)?(?:的)?\s*/, '')
      .replace(/(?:的)?(?:情况|相关)$/, '').replace(/[「」“”"]/g, '').trim()
    // Keep the topic meaningful if the user asks for the region and the subject in different turns.
    const terms = topic.replace(/(华东|华南|华北|华中|西南|西北|东北)(?:大区|地区|区)(?=\S)/g, '$1 ').split(/\s+/)
    search.matchAll = terms.length > 1 && terms.length <= 5
    search.keyword = search.matchAll ? terms.join(' ') : topic
    return search
  }

  if (delegation.test(rest)) {
    search.kind = 'delegation'
    search.labels.push('委托给 AI 的任务')
    rest = rest.replace(delegation, '')
  }
  if (when && !byDelegation) rest = rest.replace(/更新过?|变更过?/, '')
  if (approval.test(rest)) {
    search.searchMode = 'approvals'
    search.labels.push('审批与审核')
    if (pending.test(rest) || open.test(rest)) {
      search.tab = 'todo'
      search.labels.push('待我处理')
      rest = rest.replace(open, '').replace(pending, '')
    }
    rest = rest.replace(/审批|审核/g, '')
  } else if (open.test(rest)) {
    search.searchMode = 'open'
    search.labels.push('待处理或跟进中')
    rest = rest.replace(open, '')
  } else if (results.test(rest)) {
    search.searchMode = 'results'
    search.labels.push('汇报及已结束事项（含异常）')
    rest = rest.replace(results, '')
  } else if (/汇报|报告|未读/.test(rest)) {
    search.tab = 'report'
    if (/未读|没看/.test(rest)) search.searchMode = 'unreadReports'
    search.labels.push(search.searchMode ? '未读汇报' : 'AI 汇报')
    rest = rest.replace(/汇报|报告|未读|没看/g, '')
  } else if (pending.test(rest)) {
    search.tab = 'todo'
    search.labels.push('待我处理')
    rest = rest.replace(pending, '')
  } else if (/跟进|进行中|处理中/.test(rest)) {
    search.tab = 'follow'
    search.labels.push('我在跟进')
    rest = rest.replace(/跟进中?|进行中|处理中|我在/g, '')
  } else if (/已(?:经)?(?:完成|办结|结束|办完)/.test(rest)) {
    search.tab = 'done'
    search.labels.push('已结束（含异常）')
    rest = rest.replace(/已(?:经)?(?:完成|办结|结束|办完)/, '')
  }
  search.keyword = clean(rest.replace(/工作|任务|事项|事情|待办|\bAI\b/gi, ''))
  return search
}
