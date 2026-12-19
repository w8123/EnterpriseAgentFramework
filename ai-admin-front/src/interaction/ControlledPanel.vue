<script setup lang="ts">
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
      <label v-else-if="item.key"
        >{{ item.label }}
        <select v-if="item.type === 'select'" v-model="fields[item.key]" :disabled="disabled">
          <option v-for="v in item.options" :key="v">{{ v }}</option>
        </select>
        <input
          v-else-if="item.type === 'checkbox'"
          v-model="fields[item.key]"
          type="checkbox"
          :disabled="disabled"
        />
        <input v-else v-model="fields[item.key]" maxlength="1024" :disabled="disabled" />
      </label>
      <button
        v-else-if="item.type === 'button'"
        type="button"
        :disabled="disabled"
        @click="emit('reply', { message: String(item.value), values: { ...fields } })"
      >
        {{ item.label }}
      </button>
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
input:not([type='checkbox']),
select,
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
