<template>
  <div v-if="renderer" v-show="!showTable" ref="host" class="reachai-result-host" />
  <section v-if="documentView && !showTable" class="reachai-slip" :aria-label="request.title">
    <dl v-for="(line, n) in table.rows" :key="n">
      <div v-for="(cell, i) in line" :key="i"><dt>{{ table.headers[i] }}</dt><dd>{{ cell }}</dd></div>
    </dl>
    <strong v-if="table.total">{{ table.total }}</strong>
  </section>
  <A2uiResultTable
    v-if="(!rendered && !documentView) || showTable"
    :table="table"
    :title="request.title"
    :chart-disabled="request.extension?.chartDisabled === true"
    :chart="chart?.type"
    :label-index="chart?.labelIndex"
    :value-index="chart?.valueIndex"
  />
  <button v-if="rendered || documentView" type="button" class="reachai-result-toggle" @click="showTable = !showTable">
    {{ showTable ? '返回业务视图' : '查看表格' }}
  </button>
</template>

<script setup lang="ts">
import { computed, inject, ref, watch } from 'vue'
import type { UiRequestV1 } from '../core/conversationTypes'
import type { displayTable } from '../renderers/a2ui'
import { resultComponents, resultView } from '../renderers/resultView'
import A2uiResultTable from './A2uiResultTable.vue'

const props = defineProps<{ request: UiRequestV1; table: NonNullable<ReturnType<typeof displayTable>> }>()
const local = inject(resultComponents, undefined)
const workflow = computed(() => props.request.type === 'PRESENT_OUTPUT'
  && props.request.component === 'table' && props.request.extension?.interactionType === 'PRESENT_OUTPUT')
const preferred = computed(() => {
  const ext = props.request.extension
  const schema = ext?.renderSchema as Record<string, unknown> | undefined
  return resultView(workflow.value ? schema?.resultView : ext?.resultView, props.table.headers.length)
})
const documentView = computed(() => preferred.value?.type === 'document')
const chart = computed(() => preferred.value?.type === 'bar' || preferred.value?.type === 'line' ? preferred.value : undefined)
const agentCatalog = computed(() => props.request.type === 'AGENT_DISPLAY' && props.request.component === 'a2ui'
  && props.request.extension?.resultCatalog === 'urn:reachai:result-view:1')
const renderer = computed(() => (workflow.value || agentCatalog.value) && preferred.value?.type === 'component'
  ? local?.get(preferred.value.key) : undefined)
const host = ref<HTMLDivElement>()
const rendered = ref(false)
const showTable = ref(false)

// Give the host an isolated copy of the validated display projection. No workflow
// context, hidden source columns, action dispatcher or page bridge is passed in.
watch([host, renderer, () => props.table, () => props.request.title], ([target, render, table, title], _, cleanup) => {
  rendered.value = false
  showTable.value = false
  if (!target || !render) return
  try {
    const dispose = render(target, Object.freeze({
      title: title || '',
      headers: Object.freeze([...table.headers]),
      rows: Object.freeze(table.rows.map(row => Object.freeze([...row]))),
    }))
    cleanup(() => {
      try { if (typeof dispose === 'function') dispose() } catch { /* isolate host teardown */ }
      target.replaceChildren()
    })
    rendered.value = target.hasChildNodes()
  } catch {
    target.replaceChildren()
  }
}, { flush: 'post' })
</script>

<style scoped>
.reachai-slip {
  border: 1px solid var(--reachai-chat-border, color-mix(in srgb, currentColor 14%, transparent));
  border-radius: calc(var(--reachai-chat-card-radius, 12px) - 2px);
  background: var(--reachai-chat-surface, #ffffff);
  padding: 4px 12px;
  font-size: 12.5px;
}
.reachai-slip dl {
  border-block-end: 1px solid var(--reachai-chat-border, color-mix(in srgb, currentColor 12%, transparent));
  padding-block: 7px;
  margin: 0;
}
.reachai-slip dl:last-of-type { border-block-end: none; }
.reachai-slip dl > div {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.8fr);
  gap: 10px;
  padding-block: 3px;
  overflow-wrap: anywhere;
}
.reachai-slip dt { color: var(--reachai-chat-text-muted, #64748b); }
.reachai-slip dd { margin: 0; font-variant-numeric: tabular-nums; font-weight: 600; text-align: end; }
.reachai-slip strong {
  display: block;
  padding: 7px 0 5px;
  border-top: 1px solid var(--reachai-chat-border, color-mix(in srgb, currentColor 12%, transparent));
  color: var(--reachai-chat-primary, currentColor);
  font-size: 13px;
}
.reachai-result-host { min-width: 0; overflow-x: auto; }
.reachai-result-toggle {
  display: inline-flex;
  align-items: center;
  margin-top: 6px;
  cursor: pointer;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  color: var(--reachai-chat-primary, currentColor);
  padding: 4px 8px;
  border-radius: 6px;
  background: rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.08);
  border: 1px solid rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.18);
}
.reachai-result-toggle:hover {
  background: rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.14);
}
</style>
