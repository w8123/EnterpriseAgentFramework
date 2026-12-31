export const STATE_REDUCER_OPTIONS = [
  { label: '列表追加 (append)', value: 'append' },
  { label: '消息归并 (add_messages)', value: 'add_messages' },
  { label: '数值累加 (sum)', value: 'sum' },
  { label: '取最小值 (min)', value: 'min' },
  { label: '取最大值 (max)', value: 'max' },
  { label: '字典浅合并 (merge_dict)', value: 'merge_dict' },
  { label: '字典深合并 (deep_merge)', value: 'deep_merge' },
  { label: '列表拼接 (concat_list)', value: 'concat_list' },
  { label: '后写覆盖 (last_value)', value: 'last_value' },
]

export const NAME = /^[A-Za-z_][A-Za-z0-9_]{0,63}$/
export const RESERVED = new Set([
  'input', 'message', 'params', 'sys', 'env', 'conversation', 'var',
  'nodeOutput', 'lastOutput', 'previousOutput', 'route', 'lastRoute',
])

export function parseStateReducers(rows: { field: string; strategy: string }[]) {
  const values: Record<string, string> = {}
  for (const row of rows) {
    if (!row.field.trim()) continue
    const field = row.field.trim().replace(/^var\./, '')
    if (!NAME.test(field) || RESERVED.has(field) || field === '__proto__') {
      return { error: '状态归约变量名「' + field + '」不合法或使用了保留字', values }
    }
    if (Object.prototype.hasOwnProperty.call(values, field)) return { error: '状态归约变量名「' + field + '」重复了', values }
    values[field] = row.strategy || 'append'
  }
  return { error: '', values }
}
