<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getProviderAccounts, getModelInstances, updateProviderAccount } from '@/api/model'
import type { ModelProviderAccount, ModelInstance } from '@/types/model'
import { normalizeListPayload, providerDisplayName } from './modelCenterUi'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import ModelProviderIcon from './components/ModelProviderIcon.vue'
import { LiquidGlassPage, LiquidGlassButton } from '@/components/common/liquid-glass'
const list = ref<ModelProviderAccount[]>([])
const instances = ref<ModelInstance[]>([])
const current = ref<ModelProviderAccount>()
const error = ref('')
const key = ref('')
const address = ref('')
const busy = ref(false)
const editing = ref(false)
async function load() {
  error.value = ''
  try {
    const [a, b] = await Promise.all([getProviderAccounts(), getModelInstances()])
    list.value = normalizeListPayload(a.data)
    instances.value = normalizeListPayload(b.data)
  } catch {
    error.value = '无法加载账号。请检查全局模型权限和服务状态。'
  }
}
function edit(item: ModelProviderAccount) {
  key.value = ''
  address.value = item.connection.baseUrl || ''
  current.value = item
  editing.value = true
}
async function save() {
  const item = current.value
  if (!item || busy.value) return
  busy.value = true
  try {
    await updateProviderAccount(item.id, {
      name: item.name,
      connection: {
        ...item.connection,
        baseUrl: address.value.trim(),
        apiKey: key.value.trim() || undefined,
      },
    })
    editing.value = false
    key.value = ''
    await load()
  } finally {
    busy.value = false
  }
}
onMounted(load)
</script>
<template>
  <LiquidGlassPage class="accounts">
    <PageHeader
      title="厂商账号"
      description="按账号维护服务地址和密钥，保存前核对关联实例。"
      domain="platform"
      variant="overview"
      presentation="plain"
    >
      <template #actions
        ><LiquidGlassButton @click="load">刷新</LiquidGlassButton
        ><LiquidGlassButton type="primary" @click="$router.push('/model/instances?create=1')"
          >接入模型</LiquidGlassButton
        ></template
      >
    </PageHeader>
    <section class="records">
      <p v-if="error" role="alert">{{ error }}</p>
      <el-empty v-else-if="!list.length" description="还没有共享厂商账号，请从接入模型创建。" />
      <article v-for="a in list" :key="a.id">
        <ModelProviderIcon :provider="a.provider" :size="40" />
        <div>
          <strong>{{ a.name }}</strong>
          <p>{{ providerDisplayName(a.provider) }} · {{ a.connection.baseUrl }}</p>
        </div>
        <span>{{ a.apiKeyConfigured ? '密钥已配置' : '未配置密钥' }}</span>
        <span>{{ a.instanceCount }} 个实例</span>
        <LiquidGlassButton @click="edit(a)">管理连接</LiquidGlassButton>
      </article>
    </section>
    <AppDrawer
      v-model="editing"
      title="管理连接"
      size="min(480px, 100vw)"
      :before-close="(done: () => void) => !busy && done()"
      @closed="key = ''"
    >
      <template v-if="current">
        <h3>{{ current.name }}</h3>
        <el-form label-position="top" :disabled="busy" @submit.prevent>
          <el-form-item label="服务地址"><el-input v-model="address" /></el-form-item>
          <el-form-item label="新密钥"
            ><el-input
              v-model="key"
              type="password"
              autocomplete="new-password"
              placeholder="地址不变时留空保留原密钥"
          /></el-form-item>
        </el-form>
        <p>保存后以下实例将使用新连接，请逐个重新测试。</p>
        <p v-for="i in instances.filter((i) => i.providerAccountId === current?.id)" :key="i.id">
          {{ i.name }} · {{ i.modelName }}
        </p>
        <LiquidGlassButton :loading="busy" type="primary" :disabled="!address.trim()" @click="save"
          >保存账号连接</LiquidGlassButton
        >
      </template>
    </AppDrawer>
  </LiquidGlassPage>
</template>
<style scoped>
.records {
  overflow: auto;
  min-height: 0;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-frost);
}
article {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 20px;
  flex-wrap: wrap;
  border-bottom: 1px solid var(--border-glass-edge);
}
article div {
  flex: 1 1 250px;
  overflow-wrap: anywhere;
}
p,
span {
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}
</style>
