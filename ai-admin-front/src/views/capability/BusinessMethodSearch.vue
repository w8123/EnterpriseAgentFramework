<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Search } from '@element-plus/icons-vue'
import { getBusinessMethods } from '@/api/businessMethod'
import { hasPlatformGlobalPermissionGrant, PLATFORM_PERMISSION_READ } from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { isBusinessMethodCatalogPage, type BusinessMethodInfo } from '@/types/businessMethod'
import { businessMethodReadiness } from './businessMethodDetail'

const props = defineProps<{ initialKeyword?: string }>()
const emit = defineEmits<{ select: [method: BusinessMethodInfo] }>()
const router = useRouter()
const allowed = computed(() => !!platformSessionId.value &&
  hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_READ))
const keyword = ref(props.initialKeyword || '')
const applied = ref(keyword.value)
const enabled = ref('')
const page = ref(1)
const total = ref(0)
const methods = shallowRef<BusinessMethodInfo[]>([])
const error = ref(false)
const loading = ref(false)
const revision = ref(0)
function submit() {
  applied.value = keyword.value.trim()
  page.value = 1
  revision.value++
}
watch([allowed, platformSessionId, applied, enabled, page, revision], async (_, __, cleanup) => {
  let active = true
  cleanup(() => { active = false })
  methods.value = []
  loading.value = false
  error.value = false
  if (!allowed.value) return
  loading.value = true
  try {
    const query = { keyword: applied.value || undefined,
      enabled: enabled.value ? enabled.value === 'true' : undefined, current: page.value, size: 10 }
    const { data } = await getBusinessMethods(query)
    if (!active) return
    if (!isBusinessMethodCatalogPage(data, query)) throw new Error('Invalid results')
    methods.value = data.records
    total.value = data.total
  } catch {
    if (active) { total.value = 0; error.value = true }
  }
  finally { if (active) loading.value = false }
}, { immediate: true })
function select(row: BusinessMethodInfo) {
  if (!allowed.value) return
  emit('select', row)
}
</script>

<template>
  <section class="method-search" aria-label="跨项目检索业务方法">
    <template v-if="allowed">
      <form @submit.prevent="submit">
        <LiquidGlassInput v-model="keyword" clearable :prefix-icon="Search" placeholder="搜索方法名称、标识或说明"
          aria-label="跨项目搜索关键词" @clear="submit" />
        <LiquidGlassSelect v-model="enabled" clearable placeholder="全部状态" aria-label="启用状态" @change="page = 1">
          <el-option value="true" label="已启用" /><el-option value="false" label="已停用" />
        </LiquidGlassSelect>
        <LiquidGlassButton native-type="submit" type="primary">搜索</LiquidGlassButton>
      </form>
      <p v-if="loading" role="status">正在检索…</p>
      <p v-else-if="error" role="alert">读取业务方法失败。<LiquidGlassButton link @click="submit">重试</LiquidGlassButton></p>
      <p v-else-if="!methods.length">没有匹配的业务方法。</p>
      <template v-else>
        <div class="results">
          <button v-for="row in methods" :key="row.assetId" type="button" @click="select(row)">
            <span>{{ row.title || row.name }}<small>{{ row.qualifiedName }}</small></span>
            <span>{{ row.sourceProjectName || row.projectCode }}</span>
            <small>{{ businessMethodReadiness(row).label }}</small>
          </button>
        </div>
        <el-pagination v-if="total > 10" v-model:current-page="page" layout="prev, pager, next"
          :page-size="10" :total="total" :pager-count="5" />
      </template>
    </template>
    <p v-else>当前账号没有跨项目检索权限。<LiquidGlassButton link @click="router.push('/registry/projects')">选择项目</LiquidGlassButton></p>
  </section>
</template>

<style scoped>
.method-search { display: grid; grid-template-columns: minmax(0, 1fr); gap: var(--layout-section-gap); }
form { display: flex; flex-wrap: wrap; gap: var(--layout-control-gap); }
form > :first-child { flex: 1 1 210px; min-width: 0; }
form .liquid-glass-select { width: 118px; }
.results { max-height: clamp(156px, 80dvh - 288px, 480px); overflow: auto; }
.results button { display: grid; width: 100%; grid-template-columns: minmax(0, 2fr) minmax(0, 1fr) auto; gap: 12px;
  background: transparent; border: none; border-bottom: 1px solid var(--border-divider); text-align: start; align-items: center;
  cursor: pointer; padding: 11px 8px; color: var(--text-primary); font-size: 14px; line-height: 1.6; overflow-wrap: anywhere; }
.results button:hover { background: var(--surface-hover); }
small { color: var(--text-secondary); display: block; font-size: 12px; }
@media (max-width: 600px) { .results button { grid-template-columns: 1fr auto; } .results span:first-child { grid-column: 1 / -1; } }
</style>
