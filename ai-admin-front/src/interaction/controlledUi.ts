// A minimal declarative view shared by conversation and workspace surfaces.
// The only response channel is text + field values. No executable markup, URL or tool names.
export interface UiNode {
  type:
    | 'heading'
    | 'text'
    | 'notice'
    | 'progress'
    | 'metric'
    | 'table'
    | 'input'
    | 'select'
    | 'checkbox'
    | 'button'
    | 'group'
  text?: string
  key?: string
  label?: string
  value?: string | boolean | number
  options?: string[]
  columns?: string[]
  rows?: string[][]
  children?: UiNode[]
}
export interface UiReply {
  message: string
  values: Record<string, string | boolean | number>
}
export function readPanel(raw: unknown): UiNode[] {
  let remaining = 80,
    chars = 30000
  const fields = new Set<string>()
  const reject = (): never => {
    throw new Error('智能体返回了不支持的交互内容')
  }
  function str(s: unknown, max = 1024): string {
    if (typeof s !== 'string' || s.length > max || (chars -= s.length) < 0) return reject()
    return s
  }
  function strings(a: unknown, limit: number) {
    if (!Array.isArray(a) || a.length > limit) return reject()
    return a.map((s) => str(s))
  }
  function nodes(a: unknown, level: number): UiNode[] {
    if (!Array.isArray(a) || a.length > remaining || level > 4) return reject()
    return a.map((o): UiNode => {
      if (!o || typeof o !== 'object' || --remaining < 0) return reject()
      const type = o.type
      switch (type) {
        case 'group':
          return { type, children: nodes(o.children, level + 1) }
        case 'heading':
        case 'text':
        case 'notice':
          return { type, text: str(o.text, 4096) }
        case 'metric':
          return {
            type,
            label: str(o.label, 100),
            value: typeof o.value === 'number' ? o.value : str(o.value),
          }
        case 'progress':
          if (typeof o.value !== 'number' || !Number.isFinite(o.value) || o.value < 0 || o.value > 100)
            return reject()
          return { type, label: str(o.label, 100), value: o.value }
        case 'input':
        case 'select':
        case 'checkbox': {
          const key = str(o.key, 50)
          if (!/^[a-zA-Z][a-zA-Z0-9_]*$/.test(key) || key in Object.prototype || fields.has(key))
            return reject()
          fields.add(key)
          const options = type === 'select' ? strings(o.options, 60) : undefined
          if (options && !options.length) return reject()
          const value = type === 'checkbox' ? o.value === true : str(o.value ?? options?.[0] ?? '')
          if (options && !options.includes(String(value))) return reject()
          return { type, key, label: str(o.label, 100), value, options }
        }
        case 'table': {
          const columns = strings(o.columns, 16)
          if (!columns.length || !Array.isArray(o.rows) || o.rows.length > 80) return reject()
          const rows = o.rows.map((row: unknown) => strings(row, columns.length))
          return { type, columns, rows }
        }
        case 'button':
          return { type, label: str(o.label, 80), value: str(o.value, 400) }
        default:
          return reject()
      }
    })
  }
  return nodes(raw, 0)
}
export function inputValues(items: UiNode[]): UiReply['values'] {
  const values: UiReply['values'] = Object.create(null)
  for (const item of items) {
    if (item.key) values[item.key] = item.value ?? ''
    if (item.children) Object.assign(values, inputValues(item.children))
  }
  return values
}
