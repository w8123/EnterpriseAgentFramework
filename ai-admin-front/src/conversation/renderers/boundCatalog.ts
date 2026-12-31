import type { UiFieldPayload } from '../core/conversationTypes'
import { CATALOG } from './a2ui'

// Adapters for already-authorized controls. Bindings are positional, never a business
// path or a callable name. A local file remains exclusively in its owning uploader.
export function catalogInput(field: UiFieldPayload, index: number) {
  const id = 'field' + index
  const base = { id, label: field.label, value: { '@path': '/values/' + id } }
  if (field.type === 'file' || field.type === 'upload') return
  if (field.type === 'boolean') return { ...base, component: 'CheckBox' as const }
  if (field.type === 'date') return { ...base, component: 'DateTimeInput' as const, enableDate: true, enableTime: false }
  if (field.type === 'select' || field.type === 'multi_select' || field.options?.length) {
    const options = (field.options || []).map((option, i) => ({ label: option.label, value: 'option' + i }))
    return { ...base, component: 'ChoicePicker' as const, options,
      variant: field.type === 'multi_select' ? 'multipleSelection' : 'mutuallyExclusive' }
  }
  const variant = ['textarea', 'object', 'array'].includes(field.type) ? 'longText'
    : ['integer', 'number', 'int'].includes(field.type) ? 'number' : 'shortText'
  return { ...base, component: 'TextField' as const, variant }
}

export function catalogAction(index: number, label: string, primary = false) {
  const id = 'action' + index
  return [
    { id: id + 'Text', component: 'Text', text: label },
    { id, component: 'Button', child: id + 'Text', variant: primary ? 'primary' : 'default',
      action: { event: { name: 'activate', context: { ref: id } } } },
  ] as const
}

// Portable local snapshot for legacy forms. Never accepts model-supplied callbacks,
// upload bodies, approval grants or workflow target paths.
export function boundForm(surfaceId: string, fields: UiFieldPayload[], data: Record<string, unknown>) {
  const nodes = fields.map(catalogInput)
  const values: Record<string, string | string[] | boolean> = {}
  const children: string[] = []
  const controls = []
  for (const [index, node] of nodes.entries()) {
    if (!node) continue
    const field = fields[index]
    const current = data[field.key]
    if (node.component === 'ChoicePicker') {
      const selected = Array.isArray(current) ? current : [current]
      values[node.id] = node.options.filter((_, i) => selected.some(v => v != null
        && String(v) === String(field.options?.[i]?.value))).map(item => item.value)
    } else values[node.id] = node.component === 'CheckBox' ? current === true : String(current ?? '')
    children.push(node.id)
    controls.push(node)
  }
  const root = { id: 'root', component: 'Column' as const, children }
  return { version: '1.0', createSurface: { surfaceId, catalogId: CATALOG, components: [
    root, ...controls,
  ], dataModel: { values } } }
}
