<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Search, Share } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import { displayStatuses } from './displayInventory'
import type { DisplayPath } from './displayPath'
import { matchesItem } from './useCatalogItems'

const props = defineProps<{ owner: BusinessResource; paths: DisplayPath[]; workspace: ResourceWorkspace; scope: string }>()
const router = useRouter()
const route = useRoute()
const query = ref('')
const filtered = computed(() => {
  const words = query.value.toLowerCase().trim().split(/\s+/)
  return props.paths.filter(path => matchesItem(path, words, props.owner))
})
function open(key: string) {
  void router.push({ name: 'ProjectBusinessResources', params: { projectCode: props.workspace.projectCode },
    query: { projectId: String(props.workspace.projectId), tab: 'graph', displayKey: key, moduleKey: props.scope || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined } })
}
function describe(path: DisplayPath) {
  const fields = path.sources.filter(source => props.owner.subjectType === 'PAGE' || source.capability === props.owner)
    .map(source => source.binding.path).filter(Boolean)
  return [props.owner.subjectType === 'PAGE' ? '' : path.pageTitle, path.term?.term, ...new Set(fields)].filter(Boolean).join(' · ')
}
</script>

<template>
  <section v-if="paths.length" class="linked-items" aria-label="关联的页面数据项">
    <header><strong>页面数据项 · {{ paths.length }}</strong>
      <LiquidGlassButton link type="primary" :icon="Share" :disabled="!filtered.length"
        @click="open(filtered[0].row.key)">查看关系图</LiquidGlassButton>
    </header>
    <LiquidGlassInput v-if="paths.length > 1" v-model="query" clearable :prefix-icon="Search"
      placeholder="搜索数据项、业务词条或返回字段" aria-label="搜索关联的页面数据项" />
    <div class="items">
      <button v-for="path in filtered" :key="path.row.key" type="button" @click="open(path.row.key)">
        <span>{{ path.row.title }}<small>{{ describe(path) }}</small></span>
        <span>{{ displayStatuses[path.row.status] }}</span>
      </button>
      <span v-if="!filtered.length">没有匹配的数据项。</span>
    </div>
  </section>
</template>

<style scoped>
.linked-items { display: grid; gap: 8px; min-width: 0; font-size: 14px; color: var(--text-primary); }
.items { max-height: 220px; overflow: auto; }
header, button { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.items button { padding: 9px 4px; background: transparent; width: 100%; text-align: start; border: 0; border-bottom: 1px solid var(--border-divider); font: inherit; color: inherit; cursor: pointer; }
.items button:hover { color: var(--brand-on-surface); background: var(--surface-hover); }
.items span:first-child { overflow-wrap: anywhere; }
small, .items span:last-child { display: block; flex: none; color: var(--text-secondary); font-size: 12px; }
</style>
