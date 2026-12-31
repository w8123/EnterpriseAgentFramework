<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { ArrowRight, Collection, Delete, Document, EditPen, FolderAdd, FolderOpened, MoreFilled, Plus, Star, User, Files, View } from '@element-plus/icons-vue'
import { LiquidGlassDropdown, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { PersonalMemoryGroup, PersonalMemoryGroupKind, PersonalMemoryLayerView, PersonalMemoryTree } from '@/types/memory'
import { visibleGroups } from './memoryDirectory'

const props = defineProps<{
  tree: PersonalMemoryTree
  scope: string | null
  groupId: number | null
  systemScoped?: boolean
  adding: boolean
}>()
const emit = defineEmits<{
  select: [scope: string | null, id: number | null]
  create: [layer: PersonalMemoryLayerView, kind: PersonalMemoryGroupKind]
  newGroup: [layer: PersonalMemoryLayerView]
  edit: [group: PersonalMemoryGroup]
  remove: [group: PersonalMemoryGroup]
  addProject: [code: string]
  trigger: [event: Event]
}>()
const folded = reactive(new Set<string>())
const showEmpty = reactive(new Set<string>())
function shownGroups(layer: PersonalMemoryLayerView) {
  return showEmpty.has(layer.scope) ? layer.groups : visibleGroups(layer)
}
function toggle(scope: string) {
  if (folded.has(scope)) folded.delete(scope)
  else folded.add(scope)
}
watch(() => [props.scope, props.groupId], () => {
  if (props.scope) folded.delete(props.scope)
  if (props.scope?.startsWith('project:')) folded.delete('project')
})

const projects = computed(() => props.tree.layers.filter(l => l.layer === 'PROJECT'))
const showProjects = computed(() => projects.value.length || props.tree.addableProjects.length)
const branches = computed(() => {
  const personal = props.tree.layers.filter(l => l.layer === 'PERSONAL')
  if (!showProjects.value) return personal
  const root: PersonalMemoryLayerView = {
    layer: 'PROJECT', scope: 'project', name: '项目记忆', groups: [],
    count: projects.value.reduce((sum, l) => sum + l.count, 0),
  }
  return [...personal, root, ...(folded.has('project') ? [] : projects.value)]
})

function command(layer: PersonalMemoryLayerView, action: 'group' | 'empty' | PersonalMemoryGroupKind) {
  if (action === 'empty') {
    folded.delete(layer.scope)
    if (showEmpty.has(layer.scope)) {
      showEmpty.delete(layer.scope)
      if (props.scope === layer.scope && props.groupId && !visibleGroups(layer).some(g => g.id === props.groupId)) {
        emit('select', layer.scope, null)
      }
    } else showEmpty.add(layer.scope)
    return
  }
  if (action === 'group') emit('newGroup', layer)
  else emit('create', layer, action)
}
</script>

<template>
  <nav class="directory" aria-label="记忆分组">
    <div class="branch" :class="{ active: !scope }">
      <button class="label" type="button" :aria-current="!scope ? 'true' : undefined" @click="emit('select', null, null)">
        <el-icon><Collection /></el-icon>
        <span>{{ systemScoped ? '本系统记忆' : '全部记忆' }}</span><small>{{ tree.total }}</small>
      </button>
    </div>
    <section v-for="layer in branches" :key="layer.scope" :class="{ nested: layer.projectCode }">
      <div class="branch" :class="{ active: scope === layer.scope && !groupId }">
        <button
          v-if="layer.scope === 'project' || shownGroups(layer).length"
          type="button" class="icon toggle"
          :aria-expanded="!folded.has(layer.scope)"
          :aria-label="(folded.has(layer.scope) ? '展开' : '收起') + layer.name"
          @click="toggle(layer.scope)"
        ><el-icon><ArrowRight /></el-icon></button>
        <span v-else class="toggle" />
        <button
          type="button" class="label" :aria-current="scope === layer.scope && !groupId ? 'true' : undefined"
          @click="folded.delete(layer.scope); emit('select', layer.scope, null)"
        >
          <el-icon><component :is="layer.scope === 'project' ? Files : layer.projectCode ? FolderOpened : User" /></el-icon>
          <span :title="layer.name">{{ layer.name }}</span><small>{{ layer.count }}</small>
        </button>
        <LiquidGlassDropdown
          v-if="layer.scope !== 'project'" source="backdrop" trigger="click" :persistent="false" placement="bottom-end"
          @command="value => command(layer, value)"
        >
          <button type="button" class="icon" :aria-label="`在${layer.name}下新增`" title="新增记忆或分组" @click="emit('trigger', $event)" @focus="emit('trigger', $event)">
            <el-icon><Plus /></el-icon>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="PREFERENCE" :icon="Star">新增偏好</el-dropdown-item>
              <el-dropdown-item command="NOTE" :icon="Document">新增笔记</el-dropdown-item>
              <el-dropdown-item command="group" :icon="FolderAdd" divided>新建分组</el-dropdown-item>
              <el-dropdown-item v-if="visibleGroups(layer).length < layer.groups.length" command="empty" :icon="View">
                {{ showEmpty.has(layer.scope) ? '隐藏空分组' : '显示空分组' }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </LiquidGlassDropdown>
      </div>
      <div v-if="!folded.has(layer.scope) && shownGroups(layer).length" class="children">
        <div v-for="group in shownGroups(layer)" :key="group.id" class="branch" :class="{ active: groupId === group.id }">
          <button type="button" class="label" :aria-current="groupId === group.id ? 'true' : undefined" @click="emit('select', layer.scope, group.id)">
            <el-icon><component :is="group.kind === 'PREFERENCE' ? Star : Document" /></el-icon>
            <span :title="group.name">{{ group.name }}</span><small>{{ group.count }}</small>
          </button>
          <LiquidGlassDropdown source="backdrop" trigger="click" :persistent="false" placement="bottom-end" @command="value => {
            if (value === 'edit') emit('edit', group)
            else if (value === 'delete') emit('remove', group)
          }">
            <button type="button" class="icon" :aria-label="`管理分组：${group.name}`" @click="emit('trigger', $event)" @focus="emit('trigger', $event)">
              <el-icon><MoreFilled /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="edit" :icon="EditPen">编辑分组</el-dropdown-item>
                <el-dropdown-item command="delete" :icon="Delete">删除分组</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </LiquidGlassDropdown>
        </div>
      </div>
    </section>
    <LiquidGlassSelect
      v-if="tree.addableProjects.length && !folded.has('project')" class="project-picker"
      model-value="" source="backdrop" placeholder="＋ 添加项目记忆" dropdown-title="选择项目"
      aria-label="添加项目记忆" filterable :disabled="adding" @change="emit('addProject', $event)"
    >
      <el-option v-for="item in tree.addableProjects" :key="item.projectCode" :label="item.name" :value="item.projectCode" />
    </LiquidGlassSelect>
  </nav>
</template>

<style scoped lang="scss">
.directory { min-width: 0; font-size: 14px; color: var(--text-primary); }
section:not(.nested) { padding-top: 12px; margin-top: 14px; border-top: 1px solid var(--border-divider); }
.branch {
  display: flex;
  position: relative;
  align-items: center;
  border-radius: var(--radius-md);
  min-height: 40px;
  padding-inline-end: 3px;
  &:hover { background: var(--surface-reading-hover); }
  &.active {
    color: var(--brand-on-surface);
    background: var(--surface-reading-current);
    .label, small { color: inherit; font-weight: 600; }
    &::before { content: ''; position: absolute; inset: 10px auto 10px 0; width: 3px; background: currentColor; border-radius: var(--radius-pill); }
  }
}
button {
  border: none;
  background: transparent;
  color: inherit;
  font: inherit;
  padding: 0;
  cursor: pointer;
  display: flex;
  align-items: center;
  &:focus-visible { outline: 2px solid var(--border-focus); border-radius: var(--radius-sm); }
}
.label {
  min-width: 0;
  flex: 1;
  text-align: left;
  font-weight: 600;
  gap: 8px;
  padding: 9px 5px 9px 2px;
  > span { flex: 1; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  > .el-icon { font-size: 16px; flex: none; }
  &:first-child { padding-inline-start: 11px; }
  &:last-child { padding-inline-end: 12px; }
}
small { color: var(--text-muted); font-size: 12px; font-weight: 500; font-variant-numeric: tabular-nums; }
.icon {
  justify-content: center;
  color: var(--text-muted);
  width: 28px;
  height: 32px;
  border-radius: var(--radius-sm);
  &:hover { background: var(--surface-reading-hover); color: var(--brand-on-surface); }
}
.toggle { flex: 0 0 22px; font-size: 12px; }
.toggle[aria-expanded=true] .el-icon { transform: rotate(90deg); }
.nested, .children { padding-left: 10px; margin-left: 11px; position: relative; border-left: 1px solid var(--border-divider); }
.nested { padding-left: 5px; }
.nested .branch, .children .branch {
  font-size: 13px;
  &::after { content: ''; position: absolute; top: 50%; right: 100%; width: 10px; border-top: 1px solid var(--border-divider); }
}
.nested > .branch::after { width: 5px; }
.children .label { color: var(--text-secondary); font-weight: 400; }
.project-picker { width: 100%; margin-top: 16px; }
@media (pointer: coarse) { .icon { width: 36px; height: 40px; } .toggle { flex-basis: 30px; } .branch { min-height: 44px; } }
</style>
