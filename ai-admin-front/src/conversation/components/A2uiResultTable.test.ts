import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import type { ConversationMessage, UiRequestV1 } from '../core/conversationTypes'
import ConversationMessageItem from './ConversationMessageItem.vue'
import A2uiResultTable from './A2uiResultTable.vue'

const title = '区域用电量'
const answer = '两片区域的**总用电量**为 4.5 千瓦时。'

function report(data: string[][], total?: string): UiRequestV1 {
  const children = ['heading']
  const components: object[] = [
    { id: 'root', component: 'Card', child: 'body' },
    { id: 'body', component: 'Column', children },
    { id: 'heading', component: 'Text', text: title },
  ]
  const dataModel: Record<string, string> = {}
  data.forEach((values, i) => {
    const id = i ? 'row' + (i - 1) : 'tableHead'
    children.push(id)
    components.push({ id, component: 'Row', children: values.map((value, j) => {
      const cell = id + '_' + j
      dataModel[cell] = value
      components.push({ id: cell, component: 'Text', text: { '@path': '/' + cell } })
      return cell
    }) })
  })
  if (total) {
    children.push('tableTotal')
    components.push({ id: 'tableTotal', component: 'Text', text: total })
  }
  return {
    component: 'a2ui', type: 'AGENT_DISPLAY', title, message: title, schemaVersion: '1.0',
    interactionId: 'display', behavior: { blocking: false },
    extension: { a2ui: { messages: [{ version: '1.0', createSurface: {
      surfaceId: 'display', catalogId: 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json',
      components, dataModel,
    } }] } },
  }
}

function message(request: UiRequestV1): ConversationMessage {
  return {
    id: 'm', role: 'assistant', createdAt: '', status: 'completed',
    blocks: [
      { id: 'text', type: 'text', text: answer },
      { id: 'card', type: 'interaction', state: 'resolved', request },
      { id: 'note', type: 'notice', text: '仅包含可见区域' },
    ],
  }
}

const rows = [['区域', '用电量'], ['西区', '1.2'], ['东区', '3.3']]

describe('read results in chat', () => {
  it.each(['embed', 'admin'] as const)('renders the authorized rows once in %s, keeping Markdown as an optional fallback', async surface => {
    const completed = message(report(rows, '所示合计　4.5 千瓦时'))
    const snapshot = JSON.stringify(completed)
    const wrapper = mount(ConversationMessageItem, { props: { surface, message: { ...completed, status: 'streaming' } } })
    expect(wrapper.find('details').exists()).toBe(false)
    expect(wrapper.text()).toContain('总用电量')
    await wrapper.setProps({ message: completed })
    expect(wrapper.findAll('th').map(el => el.text())).toEqual(rows[0])
    expect(wrapper.findAll('td').map(el => el.text())).toEqual(rows.slice(1).flat())
    expect(wrapper.findAll('td.numeric').map(el => el.text())).toEqual(['1.2', '3.3'])
    expect(wrapper.get('.reachai-results__value').text()).toBe('4.5 千瓦时')
    expect(wrapper.get('details:not([open]) summary').text()).toBe('文字版')
    expect(wrapper.get('details strong').text()).toBe('总用电量')
    expect(wrapper.find('details .reachai-block__notice').exists()).toBe(false)
    expect(wrapper.text()).toContain('仅包含可见区域')
    expect(JSON.stringify(completed)).toBe(snapshot)
  })

  it('does not invent a sum or interpret cell contents as HTML, even for a numeric column', () => {
    const wrapper = mount(ConversationMessageItem, { props: { message: message(report([
      ['站点', '编号'], ['<b>南</b>', '001'], ['北', '002'],
    ])) } })
    expect(wrapper.get('td').text()).toBe('<b>南</b>')
    expect(wrapper.find('td b, .reachai-results__total').exists()).toBe(false)
  })

  it('fits exactly 12 records with 6 columns and a total, falling back for non-rectangular rows', async () => {
    const data = Array.from({ length: 13 }, (_, index) => ['a' + index, 'b', 'c', 'd', 'e', 'f'])
    const wrapper = mount(ConversationMessageItem, { props: { message: message(report(data, '合计')) } })
    const table = wrapper.getComponent(A2uiResultTable)
    expect(table.get('[role="region"]').attributes('tabindex')).toBe('0')
    const first = wrapper.findAll('tbody td').map(td => td.text())
    expect(first).toHaveLength(36)
    expect(table.get('[role="status"]').text()).toBe('1–6 / 12 条')
    expect(table.get('.reachai-results__total').text()).toContain('本表 12 条')
    await table.get('.reachai-results__pager button:last-child').trigger('click')
    expect([...first, ...wrapper.findAll('tbody td').map(td => td.text())]).toEqual(data.slice(1).flat())
    expect(table.get('[role="status"]').text()).toBe('7–12 / 12 条')
    expect(table.get('.reachai-results__pager button:last-child').attributes('disabled')).toBeDefined()
    await wrapper.setProps({ message: message(report([['名称'], ['一'], ['二', '额外内容']])) })
    expect(wrapper.find('table').exists()).toBe(false)
    expect(wrapper.text()).toContain('额外内容')
  })

  it('keeps the original text visible when the surface is unavailable or the turn failed', async () => {
    const ui = report(rows)
    const wrapper = mount(ConversationMessageItem, { props: { message: { ...message(ui), status: 'failed' } } })
    for (const next of [
      { ...message(ui), status: 'failed' as const },
      message({ ...ui, extension: {} }),
      message({ ...ui, extension: { a2ui: { messages: [
        ...(ui.extension!.a2ui as { messages: object[] }).messages,
        { version: '1.0', deleteSurface: { surfaceId: 'display' } },
      ] } } }),
    ]) {
      await wrapper.setProps({ message: next })
      expect(wrapper.find('details').exists()).toBe(false)
      expect(wrapper.text()).toContain('总用电量')
    }
  })
})

function dataset(data: string[][], headers = ['名称', '数量'], total?: string) {
  return { rows: data, headers, total, numeric: headers.map((_, col) => data.every(row => /^[-+]?\d+(?:\.\d+)?$/.test(row[col]))) }
}

describe('local result controls', () => {
  it('preserves warehouse quantities and the zero row across both charts and the sorted table', async () => {
    const stock = [['北仓', '7'], ['南仓', '24'], ['西仓', '0']]
    const table = dataset(stock, ['仓库', '可用库存'], '合计　31')
    const wrapper = mount(A2uiResultTable, { props: { table, chart: 'bar' } })
    const [grid, , line] = wrapper.findAll('.reachai-results__views button')
    const points = () => wrapper.findAll('figure button').map(b => [b.get('span').text(), b.get('strong').text()])
    expect(points()).toEqual(stock)
    expect(wrapper.get('.reachai-results__value').text()).toBe('31')
    await line.trigger('click')
    expect(points()).toEqual(stock)
    await grid.trigger('click')
    await wrapper.get('[aria-label="按可用库存升序排列"]').trigger('click')
    expect(wrapper.findAll('tbody tr').map(tr => tr.findAll('td').map(cell => cell.text())))
      .toEqual([['西仓', '0'], ['北仓', '7'], ['南仓', '24']])
  })

  it('orders precise negative balances even when Number would round them to the same value', async () => {
    const table = dataset([['甲', '-1.00000000000000001'], ['乙', '-1.00000000000000002'], ['丙', '0'],
      ['丁', '-0.0'], ['戊', '00.90'], ['己', '+0.09']])
    const wrapper = mount(A2uiResultTable, { props: { table } })
    await wrapper.get('[aria-label="按数量升序排列"]').trigger('click')
    expect(wrapper.findAll('td.numeric').map(el => el.text()))
      .toEqual(['-1.00000000000000002', '-1.00000000000000001', '0', '-0.0', '+0.09', '00.90'])
  })

  it('keeps a compact table, sorts in both directions and restores the original order without mutating the answer', async () => {
    const table = dataset([['C', '2'], ['A', '10'], ['B', '-1.2']])
    const original = JSON.stringify(table)
    const wrapper = mount(A2uiResultTable, { props: { table } })
    expect(wrapper.find('input,figure,.reachai-results__pager').exists()).toBe(false)
    const values = () => wrapper.findAll('td.numeric').map(el => el.text())
    const heading = wrapper.get('th.numeric')
    await heading.get('button').trigger('click')
    expect(heading.attributes('aria-sort')).toBe('ascending')
    expect(values()).toEqual(['-1.2', '2', '10'])
    await heading.get('button').trigger('click')
    expect(heading.attributes('aria-sort')).toBe('descending')
    expect(values()).toEqual(['10', '2', '-1.2'])
    await heading.get('button').trigger('click')
    expect(heading.attributes('aria-sort')).toBeUndefined()
    expect(values()).toEqual(['2', '10', '-1.2'])
    await wrapper.get('[aria-label="按名称升序排列"]').trigger('click')
    expect(values()).toEqual(['10', '-1.2', '2'])
    expect(JSON.stringify(table)).toBe(original)
  })

  it('filters all rows locally, resets paging and suppresses the original total until cleared', async () => {
    const data = Array.from({ length: 9 }, (_, i) => [i ? '组' + i : 'A组', String(i)])
    const table = dataset(data, undefined, '所示合计　36')
    const wrapper = mount(A2uiResultTable, { props: { table } })
    await wrapper.get('.reachai-results__pager button:last-child').trigger('click')
    const field = wrapper.get('input[type=search]')
    await field.setValue(' a组 ')
    expect(wrapper.findAll('td').map(cell => cell.text())).toEqual(['A组', '0'])
    expect(wrapper.get('[role=status]').text()).toContain('匹配 1 / 9 条')
    expect(wrapper.find('.reachai-results__total,.reachai-results__pager').exists()).toBe(false)
    await field.setValue('8')
    expect(wrapper.get('td').text()).toBe('组8')
    await field.setValue('.*')
    expect(wrapper.text()).toContain('没有匹配的记录')
    expect(wrapper.find('td').exists()).toBe(false)
    await wrapper.get('.reachai-results__matches button').trigger('click')
    expect(wrapper.get('.reachai-results__value').text()).toBe('36')
    expect(wrapper.get('[role=status]').text()).toContain('1–6 / 9 条')
    await field.setValue('8')
    await wrapper.setProps({ table: dataset([['新一', '1'], ['新二', '2']]) })
    expect(wrapper.find('input,.reachai-results__total').exists()).toBe(false)
    expect(wrapper.get('td').text()).toBe('新一')
  })

  it('can switch a simple series manually, focus the search field, and return keyboard focus on Escape', async () => {
    const wrapper = mount(A2uiResultTable, { attachTo: document.body, props: { table: dataset(rows.slice(1)) } })
    try {
      await wrapper.get('[aria-label="筛选或切换视图"]').trigger('click')
      expect(document.activeElement).toBe(wrapper.get('input').element)
      const [tabular, bar, line] = wrapper.findAll('.reachai-results__views button')
      await line.trigger('click')
      expect(line.attributes('aria-pressed')).toBe('true')
      expect(wrapper.get('figure').attributes('aria-label')).toContain('折线图')
      expect(wrapper.findAll('figure .segment')).toHaveLength(1)
      await bar.trigger('click')
      expect(wrapper.findAll('figure rect')).toHaveLength(2)
      await tabular.trigger('click')
      await wrapper.get('input').setValue('东')
      await wrapper.get('input').trigger('keydown', { key: 'Escape' })
      expect(wrapper.findAll('tbody tr')).toHaveLength(2)
      await wrapper.get('input').trigger('keydown', { key: 'Escape' })
      expect(document.activeElement).toBe(wrapper.get('.reachai-results__open').element)
      expect(wrapper.find('input,figure').exists()).toBe(false)
    } finally {
      wrapper.unmount()
    }
  })

  it('respects explicit columns, draws from zero and keeps all original labels and values accessible', async () => {
    const long = '<em>' + '一个很长的标签'.repeat(16)
    const table = dataset([['a', '-2.50', long], ['b', '0', '中'], ['c', '10', '后']], ['代码', '差值', '分组'])
    const wrapper = mount(A2uiResultTable, { props: { table, chart: 'bar', labelIndex: 2, valueIndex: 1 } })
    expect(wrapper.get('figure').attributes('aria-label')).toBe('分组 · 差值柱状图')
    expect(wrapper.find('table,em').exists()).toBe(false)
    const baseline = Number(wrapper.get('.baseline').attributes('y1'))
    const [negative, positive] = wrapper.findAll('rect')
    expect(Number(negative.attributes('y'))).toBe(baseline)
    expect(Number(positive.attributes('y'))).toBeLessThan(baseline)
    expect(Number(positive.attributes('height'))).toBeCloseTo(4 * Number(negative.attributes('height')))
    expect(Number(wrapper.get('circle').attributes('cy'))).toBe(baseline)
    await wrapper.get('figure button').trigger('click')
    expect(wrapper.get('figure [role=status]').text()).toBe(long + ' · -2.50')
    await wrapper.get('input').setValue('中')
    expect(wrapper.findAll('figure button')).toHaveLength(1)
    expect(wrapper.get('figure [role=status]').text()).toBe('')
    await wrapper.get('input').setValue('未匹配')
    expect(wrapper.find('figure').exists()).toBe(false)
    await wrapper.get('input').setValue('')
    await wrapper.get('.reachai-results__views button').trigger('click')
    expect(wrapper.findAll('td').map(cell => cell.text())).toEqual(table.rows.flat())
    expect(wrapper.emitted('submit')).toBeUndefined()
  })

  it('keeps an all-zero line finite and preserves numeric labels only when specifically bound', () => {
    const table = dataset([['2024', '0'], ['2025', '0.00']])
    const wrapper = mount(A2uiResultTable, { props: { table, chart: 'line', labelIndex: 0, valueIndex: 1 } })
    const chart = wrapper.get('figure')
    expect(chart.html()).not.toMatch(/NaN|Infinity/)
    expect(chart.findAll('circle').map(c => c.attributes('cy'))).toEqual(['72', '72'])
    expect(chart.get('.segment').attributes('x1')).toBe('25%')
    expect(chart.text()).toContain('0.00')
  })

  it('plots all sorted records across pages and names the active order when switching views', async () => {
    const table = dataset(Array.from({ length: 12 }, (_, index) => ['项目' + index, String(12 - index)]))
    const wrapper = mount(A2uiResultTable, { props: { table } })
    await wrapper.get('[aria-label="按数量升序排列"]').trigger('click')
    await wrapper.get('.reachai-results__pager button:last-child').trigger('click')
    await wrapper.get('.reachai-results__views button:last-child').trigger('click')
    expect(wrapper.get('figcaption').text()).toContain('12 条 · 按数量升序')
    expect(wrapper.findAll('figure button strong').map(el => el.text())).toEqual(Array.from({ length: 12 }, (_, i) => String(i + 1)))
    expect(wrapper.find('.reachai-results__pager').exists()).toBe(false)
    await wrapper.get('.reachai-results__views button').trigger('click')
    expect(wrapper.get('td.numeric').text()).toBe('7')
  })

  it.each(['001', '', ' ', 'NaN', 'Infinity', '0xff', '1e6', '12 元', '9007199254740992', '1.0000000000000001'])(
    'falls back to text for unsuitable chart data %s', value => {
      const table = dataset([['甲', value], ['乙', '10']])
      const wrapper = mount(A2uiResultTable, { props: { table, chart: 'bar', labelIndex: 0, valueIndex: 1 } })
      expect(wrapper.find('figure').exists()).toBe(false)
      expect(wrapper.get('table').text()).toContain(value.trim())
      expect(wrapper.get('.reachai-results__open').attributes('aria-label')).toBe('筛选当前结果')
    },
  )

  it('refuses duplicate or empty labels, malformed bindings and ambiguous measures', async () => {
    const wrapper = mount(A2uiResultTable, { props: {
      chart: 'line', table: dataset([['甲', '1'], ['甲 ', '2']]), labelIndex: 0, valueIndex: 1,
    } })
    expect(wrapper.find('figure').exists()).toBe(false)
    for (const props of [
      { table: dataset([['', '1'], ['乙', '2']]), labelIndex: 0, valueIndex: 1 },
      { table: dataset(rows.slice(1)), labelIndex: 1, valueIndex: 1 },
      { table: dataset(rows.slice(1)), labelIndex: -1, valueIndex: 1 },
      { table: dataset(rows.slice(1)), labelIndex: 0, valueIndex: 0.5 },
      { table: dataset([['10', '1'], ['20', '2']]), labelIndex: undefined, valueIndex: undefined },
      { table: dataset([['甲', '1', '2'], ['乙', '2', '3']], ['组', '数一', '数二']), labelIndex: undefined, valueIndex: undefined },
    ]) {
      await wrapper.setProps(props)
      expect(wrapper.find('figure').exists()).toBe(false)
      expect(wrapper.find('table').exists()).toBe(true)
    }
  })
})
