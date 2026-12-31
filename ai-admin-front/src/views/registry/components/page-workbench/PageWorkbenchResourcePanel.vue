<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { ArrowDown, CopyDocument } from '@element-plus/icons-vue'
import type { ProjectPage } from '@/types/pageWorkbench'
import {
  pageWorkbenchResourceName,
} from '@/utils/pageWorkbenchPresentation'

const props = defineProps<{
  page: ProjectPage
}>()

const expandedByType = reactive<Record<string, boolean>>({})

const resourceGroups = computed(() => {
  const groups = new Map<string, ProjectPage['resources']>()
  for (const resource of props.page.resources) {
    const current = groups.get(resource.resourceType) || []
    current.push(resource)
    groups.set(resource.resourceType, current)
  }
  const order = ['API', 'COMPONENT', 'ROUTE', 'STORE', 'CONFIG', 'PERMISSION', 'STYLE', 'TEST']
  return [...groups.entries()].sort(([left], [right]) => {
    const leftIndex = order.indexOf(left)
    const rightIndex = order.indexOf(right)
    return (leftIndex < 0 ? order.length : leftIndex)
      - (rightIndex < 0 ? order.length : rightIndex)
  })
})

watch(
  () => props.page.id,
  () => {
    for (const key of Object.keys(expandedByType)) {
      delete expandedByType[key]
    }
  },
)

function isGroupExpanded(type: string) {
  return expandedByType[type] === true
}

function toggleGroup(type: string) {
  expandedByType[type] = !isGroupExpanded(type)
}

function resourceTypeLabel(type: string) {
  return ({
    ROUTE: '路由',
    COMPONENT: '组件',
    API: 'API',
    CONFIG: '配置',
    PERMISSION: '权限',
    STORE: 'Store',
    STYLE: '样式',
    TEST: '测试',
  }[type] || type)
}

function resourceLocationText(resource: ProjectPage['resources'][number]) {
  return resource.location || resource.resourceKey
}

function httpMethodTone(method?: string | null) {
  const normalized = method?.trim().toUpperCase()
  if (!normalized) return ''
  if (normalized === 'GET' || normalized === 'HEAD' || normalized === 'OPTIONS') return 'is-read'
  if (normalized === 'DELETE') return 'is-danger'
  return 'is-write'
}
</script>

<template>
  <section
    class="page-resource-inline foundation-section-card"
    aria-labelledby="page-resource-inline-title"
  >
    <header class="foundation-section-heading">
      <span class="foundation-section-heading__icon"><el-icon><CopyDocument /></el-icon></span>
      <div>
        <small>页面实现依据</small>
        <h3 id="page-resource-inline-title">页面资源</h3>
        <p>集中查看页面实现所依赖的接口、组件、路由和其他代码资源。</p>
      </div>
      <span class="foundation-section-count"><strong>{{ page.resources.length }}</strong> 项资源</span>
    </header>

    <div v-if="resourceGroups.length" class="resource-directory-list">
      <article
        v-for="[type, resources] in resourceGroups"
        :key="type"
        :class="[
          'resource-directory-group',
          `is-type-${type.toLowerCase()}`,
          { 'is-collapsed': !isGroupExpanded(type) },
        ]"
      >
        <button
          type="button"
          class="resource-directory-group__toggle"
          :aria-expanded="isGroupExpanded(type)"
          :aria-controls="`resource-group-${type}`"
          :title="isGroupExpanded(type) ? '收起' : '展开'"
          @click="toggleGroup(type)"
        >
          <b>{{ resourceTypeLabel(type) }}</b>
          <small>{{ resources.length }} 项</small>
          <el-icon class="resource-directory-group__chevron"><ArrowDown /></el-icon>
        </button>
        <div
          v-show="isGroupExpanded(type)"
          :id="`resource-group-${type}`"
          class="resource-directory-items"
        >
          <span v-for="resource in resources" :key="resource.id" class="resource-directory-item">
            <span>
              <strong>
                <code
                  v-if="resource.httpMethod"
                  :class="['resource-http-method', httpMethodTone(resource.httpMethod)]"
                >{{ resource.httpMethod }}</code>
                {{ pageWorkbenchResourceName(resource, resourceTypeLabel(type)) }}
              </strong>
              <small :title="resourceLocationText(resource)">
                {{ resourceLocationText(resource) }}
              </small>
            </span>
            <em :class="{ 'is-write': resource.accessMode === 'READ_WRITE' }">
              {{ resource.accessMode === 'READ_WRITE' ? '可写' : '只读' }}
            </em>
          </span>
        </div>
      </article>
    </div>
    <div v-else class="foundation-section-empty">
      <span><el-icon><CopyDocument /></el-icon></span>
      <div><strong>当前页面还没有同步实现资源</strong><p>完成页面扫描或手动登记后，资源会显示在这里。</p></div>
    </div>
  </section>
</template>

<style scoped src="./PagePanelSection.css"></style>
<style scoped>
.page-resource-inline {
  min-width: 0;
  min-height: 0;
  flex: 0 0 auto;
}

.resource-directory-list {
  display: grid;
  padding: 14px;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  align-items: start;
}

.resource-directory-group {
  display: flex;
  min-width: 0;
  min-height: 0;
  box-sizing: border-box;
  flex-direction: column;
  gap: 0;
  overflow: hidden;
  border: 1px solid color-mix(in srgb, var(--border-subtle) 88%, var(--brand-primary));
  border-radius: 12px;
  background: var(--surface-solid-panel);
}

.resource-directory-group__toggle {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 10px;
  padding: 11px 14px;
  border: 0;
  border-bottom: 1px solid var(--border-divider);
  background: color-mix(in srgb, var(--brand-primary) 4%, transparent);
  color: inherit;
  cursor: pointer;
  font: inherit;
  text-align: left;
}

.resource-directory-group.is-collapsed > .resource-directory-group__toggle {
  border-bottom: 0;
}

.resource-directory-group__toggle:hover,
.resource-directory-group__toggle:focus-visible {
  background: color-mix(in srgb, var(--brand-primary) 8%, transparent);
  outline: none;
}

.resource-directory-group__toggle > b {
  display: inline-flex;
  min-height: 24px;
  align-items: center;
  padding: 0 9px;
  border-radius: 8px;
  background: color-mix(
    in srgb,
    var(--brand-primary) 12%,
    var(--surface-fallback-overlay)
  );
  color: var(--brand-active);
  font-size: 11px;
  font-weight: 780;
  letter-spacing: 0.02em;
}

.resource-directory-group__toggle > small {
  margin-right: auto;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 650;
}

.resource-directory-group__chevron {
  flex: 0 0 auto;
  color: var(--text-muted);
  font-size: 14px;
  transition: transform var(--motion-duration-fast) ease;
}

.resource-directory-group.is-collapsed .resource-directory-group__chevron {
  transform: rotate(-90deg);
}

.resource-directory-group.is-type-api > .resource-directory-group__toggle {
  background: color-mix(in srgb, var(--status-info) 7%, transparent);
}

.resource-directory-group.is-type-api > .resource-directory-group__toggle > b {
  background: color-mix(in srgb, var(--status-info) 14%, transparent);
  color: var(--status-info);
}

.resource-directory-group.is-type-component > .resource-directory-group__toggle {
  background: color-mix(in srgb, var(--brand-primary) 7%, transparent);
}

.resource-directory-group.is-type-route > .resource-directory-group__toggle {
  background: color-mix(in srgb, var(--status-success) 7%, transparent);
}

.resource-directory-group.is-type-route > .resource-directory-group__toggle > b {
  background: color-mix(in srgb, var(--status-success) 14%, transparent);
  color: var(--status-success);
}

.resource-directory-items {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 0;
  padding: 4px 6px 6px;
}

.resource-directory-item {
  display: flex;
  min-width: 0;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 10px;
  border-radius: 10px;
  transition: background var(--motion-duration-fast) ease;
}

.resource-directory-item:hover {
  background: color-mix(in srgb, var(--brand-primary) 4%, transparent);
}

.resource-directory-item + .resource-directory-item {
  border-top: 1px solid color-mix(in srgb, var(--border-divider) 70%, transparent);
  border-radius: 0;
}

.resource-directory-item + .resource-directory-item:hover {
  border-radius: 10px;
}

.resource-directory-list strong,
.resource-directory-list small {
  display: block;
  min-width: 0;
}

.resource-directory-list strong {
  display: flex;
  align-items: center;
  gap: 7px;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 700;
  line-height: 18px;
  letter-spacing: -0.01em;
}

.resource-http-method {
  display: inline-flex;
  min-width: 34px;
  height: 18px;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  padding: 0 5px;
  border-radius: 5px;
  background: color-mix(in srgb, var(--status-info) 12%, transparent);
  color: var(--status-info);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 10px;
  font-weight: 780;
  letter-spacing: 0.02em;
}

.resource-http-method.is-read {
  background: color-mix(in srgb, var(--status-success) 12%, transparent);
  color: var(--status-success);
}

.resource-http-method.is-write {
  background: color-mix(in srgb, var(--status-warning) 14%, transparent);
  color: var(--status-warning);
}

.resource-http-method.is-danger {
  background: color-mix(in srgb, var(--status-danger) 12%, transparent);
  color: var(--status-danger);
}

.resource-directory-list small {
  margin-top: 4px;
  overflow: hidden;
  color: var(--text-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  line-height: 15px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resource-directory-list em {
  display: inline-flex;
  height: 22px;
  flex: 0 0 auto;
  align-items: center;
  margin-top: 1px;
  padding: 0 8px;
  border-radius: 999px;
  background: var(--status-success-soft);
  color: var(--status-success);
  font-size: 11px;
  font-style: normal;
  font-weight: 720;
  white-space: nowrap;
}

.resource-directory-list em.is-write {
  background: var(--status-danger-soft);
  color: var(--status-danger);
}
</style>
