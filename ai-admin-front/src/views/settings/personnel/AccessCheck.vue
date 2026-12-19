<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useProjectStore } from '@/store/project'
import { listPlatformPermissions, type PlatformPermissionView } from '@/api/platformAuth'
import { loadAccess, type Access } from './directory'

const props = defineProps<{ userId: number }>()
const store = useProjectStore()
const access = ref<Access>()
const permissions = ref<PlatformPermissionView[]>([])
const filter = ref('')
const project = ref('')
const failed = ref(false)
const names = computed(() => new Map(permissions.value.map(p => [p.permissionCode,p.permissionName])))
const matched = computed(() => access.value?.grants.filter(g => !project.value || g.scope === 'GLOBAL' || g.project === project.value)
  .map(g => ({ ...g, permissions: g.permissions.filter(p => !filter.value || p === '*' ||
    (p + names.value.get(p)).toLowerCase().includes(filter.value.toLowerCase())) }))
  .filter(g => g.permissions.length) || [])
onMounted(async () => {
  try {
    const [result, catalog] = await Promise.all([loadAccess(props.userId), listPlatformPermissions()])
    access.value = result.data
    permissions.value = catalog.data
  } catch { failed.value = true }
})
</script>

<template>
  <section class="access-check">
    <el-alert v-if="failed" type="error" title="权限检查失败，请重新加载" :closable="false" />
    <el-skeleton v-else-if="!access" animated :rows="4" />
    <template v-else>
      <div class="filters">
        <el-select v-model="project" clearable filterable placeholder="全部项目" aria-label="查看项目权限">
          <el-option v-for="p in store.projects" :key="p.id" :value="p.projectCode" :label="p.name || p.projectCode" />
        </el-select>
        <el-input v-model.trim="filter" placeholder="搜索操作或权限码" clearable />
      </div>
      <el-alert v-if="access.suspended.length" type="warning" :closable="false"
        :title="'项目授权已暂停（全局授权仍有效） · ' + access.suspended.join('、')" />
      <div v-for="grant in matched" :key="grant.role + grant.project" class="grant">
        <strong>{{ grant.scope === 'GLOBAL' ? '全局' : grant.project }} · {{ grant.role }}</strong>
        <div class="tags">
          <el-tag v-for="p in grant.permissions" :key="p" :title="p" effect="plain">{{ names.get(p) || p }}</el-tag>
        </div>
      </div>
      <el-empty v-if="!matched.length" description="没有符合条件的生效权限" :image-size="70" />
      <template v-if="access.derived.length">
        <strong>自动授权来源</strong>
        <div v-for="(r,i) in access.derived" :key="i" class="rule">{{ r.project }} · {{ r.rule }} → {{ r.role }}</div>
      </template>
    </template>
  </section>
</template>

<style scoped>
.access-check,.grant { display:grid; gap:14px; margin-top:16px; }
.grant { padding:16px; border-radius:16px; background:rgb(var(--brand-primary-rgb) / .065); margin:0; }
.filters,.tags { display:flex; gap:8px; }
.tags { flex-wrap:wrap; }
.rule { color:var(--text-secondary); }
</style>
