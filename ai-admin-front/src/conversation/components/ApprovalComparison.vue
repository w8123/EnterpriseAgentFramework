<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ args: unknown; comparisonKeys?: unknown; flattened?: boolean; english?: boolean }>()
const text = (zh: string, en: string) => props.english ? en : zh
type Row = { key: string; before: string; after: string }
function record(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}
function scalar(value: unknown) {
  return value === null || typeof value === 'boolean' || typeof value === 'number' && Number.isFinite(value)
    || typeof value === 'string' && value.length <= 200 && !/[\u202a-\u202e\u2066-\u2069]/u.test(value)
}
function visibleKey(key: string) {
  return /^[\p{L}_][\p{L}\p{N}_-]{0,63}$/u.test(key) && !(key in Object.prototype)
    && !/secret|token|password|authorization|credential|api[_-]?key|cookie/i.test(key)
}
function changes(before: Record<string, unknown>, after: Record<string, unknown>, out: Row[], path: string[] = []) {
  if (path.length >= 4) return
  for (const [name, next] of Object.entries(after)) {
    if (out.length > 30) return
    if (!visibleKey(name) || !Object.prototype.hasOwnProperty.call(before, name)) continue
    const previous = before[name]
    const field = [...path, name]
    if (record(next) && record(previous)) changes(previous, next, out, field)
    else if (scalar(previous) && scalar(next) && previous !== next)
      out.push({ key: field.join('.'), before: JSON.stringify(previous), after: JSON.stringify(next) })
  }
}

// Use only the approved display payload. Never fill in an absent value from the conversation.
const rows = computed<Row[]>(() => {
  const args = props.args
  if (!record(args)) return []
  const out: Row[] = []
  if (props.flattened) {
    const keys = props.comparisonKeys
    if (!Array.isArray(keys) || keys.length > 30 || new Set(keys).size !== keys.length) return []
    for (const key of keys) {
      if (typeof key !== 'string' || key.split('.').length > 4 || !key.split('.').every(visibleKey)) return []
      const before = args['before.' + key], after = args['after.' + key]
      if (typeof before !== 'string' || typeof after !== 'string' || !scalar(before) || !scalar(after) || before === after)
        return []
      out.push({ key, before, after })
    }
  } else if (record(args.before) && record(args.after)) changes(args.before, args.after, out)
  return out.length > 30 ? [] : out
})
</script>

<template>
  <div v-if="rows.length" class="approval-comparison" data-reachai-part="approval-comparison">
    <table>
      <caption>{{ text('申请中的变更对照', 'Proposed changes') }}</caption>
      <thead><tr>
        <th scope="col">{{ text('字段', 'Field') }}</th>
        <th scope="col">{{ text('修改前', 'Before') }}</th>
        <th scope="col">{{ text('拟修改为', 'Proposed') }}</th>
      </tr></thead>
      <tbody><tr v-for="row in rows" :key="row.key">
        <th scope="row">{{ row.key }}</th><td>{{ row.before }}</td><td>{{ row.after }}</td>
      </tr></tbody>
    </table>
    <small>{{ text('仅对照申请中同时提供的新旧值。请结合完整参数核实原值。', 'Only paired values from the request are shown. Verify them against the full inputs.') }}</small>
  </div>
</template>

<style scoped>
.approval-comparison { margin-block: 10px; overflow-wrap: anywhere; font-size: 13px; line-height: 1.55; }
.approval-comparison table { width: 100%; border-collapse: collapse; table-layout: fixed; color: inherit; }
.approval-comparison caption { text-align: start; padding-block-end: 4px; font-weight: 600; }
.approval-comparison td, .approval-comparison th {
  padding: 5px; vertical-align: top; text-align: start; white-space: pre-wrap; unicode-bidi: isolate;
  border-bottom: 1px solid color-mix(in srgb, currentColor 17%, transparent);
}
.approval-comparison tbody th { font-weight: 400; }
.approval-comparison td:last-child { font-weight: 600; background: color-mix(in srgb, currentColor 5%, transparent); }
.approval-comparison small { display: block; margin-block-start: 5px; font-size: 12px; }
</style>
