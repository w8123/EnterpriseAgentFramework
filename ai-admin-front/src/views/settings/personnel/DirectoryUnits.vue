<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Folder, OfficeBuilding, Plus, Search, Setting, UserFilled, ArrowRight } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassTable } from '@/components/common/liquid-glass'
import ResourceImpactPanel from './ResourceImpactPanel.vue'
import { platformSessionId } from '@/auth/platformSession'
import AppDialog from '@/components/common/AppDialog.vue'
import { controlRequest } from '@/api/request'
import { directoryIndex, kinds, root, type Directory, type Kind, type Unit } from './directory'

const props = defineProps<{ modelValue: number; directory: Directory; kind: Kind; tree?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [number]; changed: []; manage: [] }>()
const index = computed(() => directoryIndex(props.directory))
const collapsed = ref<number[]>([])
const keyword = ref('')
const open = ref(false)
const saving = ref(false)
const teamToRemove = ref<Unit>()
const teamClear = ref(false)
const removeError = ref('')
watch([platformSessionId, () => props.kind, () => props.directory.revision], () => {
  teamToRemove.value = undefined
  open.value = false
}, { flush: 'sync' })
function checkRemoval(unit: Unit) {
  if (unit.kind !== 'TEAM') return save(unit)
  teamClear.value = false
  removeError.value = ''
  teamToRemove.value = unit
}
const form = reactive<{ id?: number; name: string; parentId: number | null }>({ name: '', parentId: null })
const label = computed(() => kinds[props.kind])
const items = computed(() => props.directory.units.filter(u => u.kind === props.kind)
  .sort((a,b) => index.value.paths.get(a.id)!.localeCompare(index.value.paths.get(b.id)!, 'zh-CN')))
const visible = computed(() => items.value.filter(u => keyword.value
  ? index.value.paths.get(u.id)?.toLowerCase().includes(keyword.value.toLowerCase())
  : !props.tree || !index.value.parents(u.id).slice(0,-1).some(id => collapsed.value.includes(id))))
const parents = computed(() => items.value.filter(u => !form.id || !index.value.parents(u.id).includes(form.id)))
const branches = computed(() => new Set(items.value.map(u => u.parentId)))
function toggle(id: number) {
  collapsed.value = collapsed.value.includes(id) ? collapsed.value.filter(x => x !== id) : [...collapsed.value, id]
}
function edit(unit?: Unit, parent?: number) {
  Object.assign(form, { id: unit?.id, name: unit?.name || '', parentId: unit?.parentId ?? (parent || null) })
  open.value = true
}
function select(id: number) {
  emit('update:modelValue', id)
  if (!props.tree) emit('manage')
}
async function save(remove?: Unit) {
  if (saving.value) return
  const revision = props.directory.revision
  const session = platformSessionId.value
  const kind = props.kind
  const current = () => session === platformSessionId.value && revision === props.directory.revision && props.kind === kind
  if (!remove && !form.name.trim()) return ElMessage.warning('请填写名称')
  if (remove?.kind === 'TEAM') {
    if (!teamClear.value || teamToRemove.value?.id !== remove.id || kind !== 'TEAM') return
  } else if (remove) {
    try { await ElMessageBox.confirm('确认删除「' + remove.name + '」？有成员或规则引用时不能删除。', '删除' + label.value, { type: 'warning' }) } catch { return }
  }
  if (!current() || saving.value) return
  saving.value = true
  try {
    await controlRequest.post(root + '/units', { revision: props.directory.revision, unit: remove || { ...form, kind: props.kind }, remove: !!remove })
    if (!current()) return
    teamToRemove.value = undefined
    open.value = false
    ElMessage.success(remove ? '已删除' : '已保存')
    emit('changed')
  } catch {
    if (remove?.kind === 'TEAM' && current()) {
      teamClear.value = false
      removeError.value = '无法确认删除结果，请刷新团队列表，核对成员、自动规则及资源授权。'
    }
  } finally { saving.value = false }
}
</script>

<template>
  <LiquidGlassCard v-if="tree" class="org-tree">
    <div class="tree-head"><strong>组织架构</strong><el-button text circle :icon="Setting" aria-label="管理组织" @click="emit('manage')" /></div>
    <LiquidGlassInput v-model.trim="keyword" clearable :prefix-icon="Search" placeholder="搜索组织" aria-label="搜索组织" />
    <div class="tree-scroll">
      <button class="branch" :class="{ current: !modelValue }" @click="select(0)">
        <el-icon><UserFilled /></el-icon>全部人员<small>{{ directory.people.length }}</small>
      </button>
      <div v-for="unit in visible" :key="unit.id" class="branch" :class="{ current: modelValue === unit.id }"
        :style="{ paddingLeft: (index.parents(unit.id).length - 1) * 16 + 7 + 'px' }">
        <button v-if="branches.has(unit.id)" class="expander" :aria-expanded="!collapsed.includes(unit.id)" :aria-label="'展开或收起' + unit.name" @click="toggle(unit.id)">
          <el-icon :class="{ down: !collapsed.includes(unit.id) }"><ArrowRight /></el-icon>
        </button>
        <span v-else class="spacer" />
        <el-icon><Folder v-if="unit.parentId" /><OfficeBuilding v-else /></el-icon>
        <button class="node" :title="index.paths.get(unit.id)" @click="select(unit.id)">{{ unit.name }}</button>
        <small>{{ index.affiliations.get(unit.id)?.size || 0 }}</small>
      </div>
      <el-empty v-if="!visible.length" :image-size="55" :description="keyword ? '未匹配到组织' : '暂无组织，可直接新建人员'" />
    </div>
    <LiquidGlassButton :icon="Plus" class="tree-add" @click="edit(undefined, index.byId.get(modelValue)?.kind === 'ORG' ? modelValue : 0)">
      {{ index.byId.get(modelValue)?.kind === 'ORG' ? '新建下级组织' : '新建组织' }}
    </LiquidGlassButton>
  </LiquidGlassCard>
  <LiquidGlassTable v-else :show-pagination="false" :total="visible.length">
    <template #toolbar>
      <div class="tree-head">
        <LiquidGlassInput v-model.trim="keyword" clearable :prefix-icon="Search" :placeholder="'搜索' + label" :aria-label="'搜索' + label" style="max-width: 330px" />
        <LiquidGlassButton :icon="Plus" type="primary" @click="edit()">新建{{ label }}</LiquidGlassButton>
      </div>
    </template>
    <el-table :data="visible" row-key="id" :empty-text="'暂无' + label">
      <el-table-column :label="label + '名称'" min-width="185" prop="name" />
      <el-table-column v-if="kind === 'ORG'" label="上级组织" min-width="175"><template #default="{row}">{{ index.paths.get(row.parentId) || '顶级组织' }}</template></el-table-column>
      <el-table-column :label="kind === 'ORG' ? '人员（含下级）' : '人员'" width="150">
        <template #default="{row}"><el-button link type="primary" @click="select(row.id)">{{ index.affiliations.get(row.id)?.size || 0 }} 人</el-button></template>
      </el-table-column>
      <el-table-column label="操作" width="224" fixed="right">
        <template #default="{row}">
          <el-button v-if="kind === 'ORG'" link type="primary" @click="edit(undefined, row.id)">新增下级</el-button>
          <el-button link type="primary" @click="edit(row)">编辑</el-button>
          <el-button link type="danger" @click="checkRemoval(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
  </LiquidGlassTable>
  <AppDialog v-if="teamToRemove" :model-value="true" title="删除团队" width="min(620px, 94vw)"
    :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving"
    @update:model-value="!$event && !saving && (teamToRemove = undefined)">
    <p>确认删除「{{ teamToRemove.name }}」#{{ teamToRemove.id }}？有成员、规则或独立资源授权时不能删除。</p>
    <ResourceImpactPanel subject-type="TEAM" :subject-id="teamToRemove.id" @checked="teamClear = $event" />
    <el-alert v-if="removeError" type="warning" :closable="false" :title="removeError" />
    <template #footer>
      <LiquidGlassButton :disabled="saving" @click="teamToRemove = undefined">取消</LiquidGlassButton>
      <LiquidGlassButton type="danger" :loading="saving" :disabled="!teamClear || saving" @click="save(teamToRemove)">确认删除</LiquidGlassButton>
    </template>
  </AppDialog>
  <AppDialog v-model="open" :title="(form.id ? '编辑' : '新建') + label" width="460px">
    <el-form label-position="top">
      <el-form-item v-if="kind === 'ORG'" label="上级组织">
        <el-select v-model="form.parentId" clearable filterable placeholder="顶级组织">
          <el-option v-for="u in parents" :key="u.id" :label="index.paths.get(u.id)" :value="u.id" />
        </el-select>
      </el-form-item>
      <el-form-item :label="label + '名称'" required><el-input v-model.trim="form.name" maxlength="96" @keyup.enter="save()" /></el-form-item>
    </el-form>
    <el-alert v-if="kind === 'ORG' && form.id" type="info" :closable="false" title="调整上级会重新计算本组织及下级人员的自动授权。" />
    <template #footer>
      <LiquidGlassButton @click="open = false">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="saving" @click="save()">保存</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.tree-head,.branch { display:flex; align-items:center; gap:8px; width:100%; justify-content:space-between; }
.org-tree { min-width:0; }
.tree-head { margin-bottom:12px; font-size:15px; }
.tree-scroll { margin:12px 0; min-height:280px; max-height:56vh; overflow:auto; }
button { appearance:none; background:none; border:none; color:inherit; font:inherit; cursor:pointer; padding:0; }
.branch { justify-content:flex-start; padding:0 10px; color:var(--text-secondary); font-size:13px; min-height:40px; border-radius:12px; margin:2px 0; }
.branch:hover,.current { background:rgb(var(--brand-primary-rgb) / 0.1); color:var(--brand-active); }
.current { font-weight:700; }
.branch small { margin-left:auto; font-size:12px; }
.node { flex:1; min-width:0; line-height:38px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; text-align:left; }
.expander,.spacer { width:12px; display:flex; }
.down { transform:rotate(90deg); }
.tree-add { width:100%; }
@media(max-width:1000px){ .tree-scroll { min-height:0; max-height:170px; } }
</style>
