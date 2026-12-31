<script setup lang="ts">
import A2uiBoundField from '../conversation/components/A2uiBoundField.vue'
import A2uiBoundButton from '../conversation/components/A2uiBoundButton.vue'
import A2uiResultTable from '../conversation/components/A2uiResultTable.vue'
import { ref, watch } from 'vue'
import { inputValues, type UiNode, type UiReply } from './controlledUi'
const props = defineProps<{ items: UiNode[]; state?: UiReply['values']; disabled?: boolean }>()
const emit = defineEmits<{ reply: [reply: UiReply] }>()
const fields = ref<UiReply['values']>({})
watch(
  () => [props.items, props.state],
  () => {
    fields.value = props.state ?? inputValues(props.items)
  },
  { immediate: true },
)
</script>
<template>
  <div class="reach-panel">
    <template v-for="(item, i) of items" :key="i">
      <ControlledPanel
        v-if="item.type === 'group' && item.children"
        :items="item.children"
        :state="fields"
        :disabled="disabled"
        @reply="emit('reply', $event)"
      />
      <h4 v-else-if="item.type === 'heading'">{{ item.text }}</h4>
      <p v-else-if="item.type === 'text' || item.type === 'notice'" :class="item.type">{{ item.text }}</p>
      <div v-else-if="item.type === 'metric'">
        {{ item.label }}　<strong>{{ item.value }}</strong>
      </div>
      <label v-else-if="item.type === 'progress'"
        >{{ item.label }} <progress max="100" :value="Number(item.value)"
      /></label>
      <A2uiResultTable
        v-else-if="item.type === 'table' && item.columns && item.rows?.length && item.columns.length <= 6
          && item.rows.length <= 48 && item.rows.every(row => row.length === item.columns?.length)"
        chart-disabled
        :table="{ headers: item.columns, rows: item.rows, numeric: item.columns.map(() => false), total: undefined }"
      />
      <div v-else-if="item.type === 'table'" class="grid">
        <table>
          <thead>
            <tr>
              <th v-for="(c, j) of item.columns" :key="j">{{ c }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, k) of item.rows" :key="k">
              <td v-for="(v, l) of row" :key="l">{{ v }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <A2uiBoundField
        v-else-if="item.key" :index="i" :disabled="disabled" :maxlength="1024"
        :field="{ key: item.key, label: item.label || '', type: item.type === 'checkbox' ? 'boolean' : item.type,
          options: item.options?.map(value => ({ label: value, value })) }"
        :model-value="fields[item.key]"
        @update:model-value="value => { if (item.key && !Array.isArray(value)) fields[item.key] = value }"
      />
      <A2uiBoundButton
        v-else-if="item.type === 'button'" :label="item.label || ''" :index="i" :disabled="disabled"
        @activate="emit('reply', { message: String(item.value), values: { ...fields } })"
      />
    </template>
  </div>
</template>
<style scoped>
.reach-panel {
  display: grid;
  gap: 10px;
  min-width: 0;
  overflow-wrap: anywhere;
}
h4,
p {
  margin: 0;
  white-space: pre-wrap;
}
.grid {
  overflow: auto;
}
table {
  border-collapse: collapse;
  width: 100%;
}
th,
td {
  border: 1px solid var(--border-light, #dfe4ef);
  padding: 6px;
  text-align: left;
}
label {
  display: flex;
  gap: 5px;
  align-items: center;
  flex-wrap: wrap;
}
button,
.notice {
  font: inherit;
  color: inherit;
  border: 1px solid var(--border-light, #dfe4ef);
  border-radius: 8px;
  padding: 8px;
  background: var(--bg-primary, #fff);
  width: 100%;
  min-width: 0;
}
button {
  cursor: pointer;
  color: var(--brand-primary, #5954db);
}
button:disabled {
  opacity: 0.6;
  cursor: default;
}
</style>
