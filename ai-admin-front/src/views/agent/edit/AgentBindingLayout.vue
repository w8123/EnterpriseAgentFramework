<template>
  <AgentSplit v-if="items.length > 1">
    <template #left>
      <WorkbenchPanel :title="'已绑定的 ' + label" density="compact">
        <template #actions><slot name="add" /></template>
        <div class="bindings">
          <button v-for="item in items" :key="item.id" type="button"
            :aria-pressed="item.id === current" @click="selection = item.id">
            <el-icon><Share v-if="label === 'Workflow'" /><Link v-else /></el-icon>
            <span><strong>{{ item.title }}</strong><small>{{ item.description }}</small></span>
          </button>
        </div>
      </WorkbenchPanel>
    </template>
    <slot :selected="current" />
  </AgentSplit>
  <slot v-else :selected="undefined" />
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Link, Share } from '@element-plus/icons-vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import AgentSplit from './AgentSplit.vue'

const props = defineProps<{ label: string; items: { id: string; title: string; description: string }[] }>()
const selection = ref('')
const current = computed(() => props.items.find(item => item.id === selection.value)?.id ?? props.items[0]?.id)
</script>

<style scoped>
.bindings { display:grid; gap:10px; }
button { display:flex; align-items:center; gap:12px; padding:14px; text-align:left; border-radius:10px; cursor:pointer; font:inherit; background:var(--surface-glass-inset); color:var(--text-primary); border:1px solid var(--border-divider); }
button:hover, button[aria-pressed=true] { border-color:var(--brand-primary); background:var(--brand-selected-bg); }
.el-icon { color:var(--brand-active); }
span { display:grid; gap:5px; overflow-wrap:anywhere; }
small { color:var(--text-secondary); }
</style>
