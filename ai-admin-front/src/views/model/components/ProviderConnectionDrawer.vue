<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { updateProviderAccount } from '@/api/model'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice } from '@/components/common/liquid-glass'
import type { ModelInstance, ModelProviderAccount } from '@/types/model'
import { hasBaseUrlAuthorityChanged, isMaskedApiKey, providerDisplayName } from '../modelCenterUi'
import ModelProviderIcon from './ModelProviderIcon.vue'

const props = defineProps<{ account: ModelProviderAccount, instances: ModelInstance[] }>()
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{ saved: [] }>()
const address = ref('')
const apiKey = ref('')
const saving = ref(false)
const error = ref('')
const original = computed(() => props.account.connection.baseUrl || '')
const changed = computed(() => visible.value && (address.value.trim() !== original.value || !!apiKey.value.trim()))
const addressError = computed(() => {
  const raw = address.value.trim()
  if (!raw) return '请填写服务地址'
  try {
    const url = new URL(raw)
    if (/^https?:\/\//i.test(raw) && !/\s/.test(raw)) {
      return url.username || url.password || /[?#]/.test(raw) ? '请移除地址中的凭据、查询参数和片段' : ''
    }
  } catch { /* Show the same hint for a missing host or scheme. */ }
  return '请输入完整的 HTTP 或 HTTPS 地址'
})
const needsKey = computed(() => props.account.apiKeyConfigured && !addressError.value
  && hasBaseUrlAuthorityChanged(original.value, address.value))
const keyError = computed(() => {
  if (isMaskedApiKey(apiKey.value)) return '请输入完整密钥，不能使用掩码'
  if (needsKey.value && !apiKey.value.trim()) return '协议、域名或端口已变更，请重新填写密钥'
  return ''
})
const canSave = computed(() => changed.value && !saving.value && !addressError.value && !keyError.value)

watch([visible, () => props.account.id], () => {
  address.value = original.value
  apiKey.value = ''
  error.value = ''
}, { immediate: true })
watch([apiKey, address], () => { error.value = '' })

function beforeUnload(event: BeforeUnloadEvent) {
  event.preventDefault()
  event.returnValue = ''
}
watch(changed, (dirty, _, onCleanup) => {
  if (!dirty) return
  window.addEventListener('beforeunload', beforeUnload)
  onCleanup(() => window.removeEventListener('beforeunload', beforeUnload))
})

async function canLeave() {
  if (saving.value) return false
  if (!changed.value) return true
  try {
    await ElMessageBox.confirm('服务地址或密钥有未保存的修改。', '放弃修改？', {
      confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning',
    })
    return true
  } catch {
    return false
  }
}
onBeforeRouteLeave(canLeave)
async function close(done?: () => void) {
  if (!await canLeave()) return
  if (done) done()
  else visible.value = false
}

async function save() {
  if (!canSave.value) return
  saving.value = true
  error.value = ''
  try {
    const key = apiKey.value.trim()
    await updateProviderAccount(props.account.id, {
      connection: { baseUrl: address.value.trim(), ...(key ? { apiKey: key } : {}) },
    })
    apiKey.value = ''
    ElMessage.success(props.account.instanceCount ? '连接已保存，请重新测试关联实例。' : '连接已保存')
    emit('saved')
  } catch (reason) {
    error.value = (reason as { response?: { status?: number } })?.response?.status === 403
      ? '没有修改此账号的权限，请联系平台管理员。'
      : '未能确认保存结果，请核对地址、密钥和服务状态。'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <AppDrawer v-model="visible" title="编辑连接" size="min(488px, 100vw)" :before-close="close" destroy-on-close>
    <div class="drawer-account">
      <ModelProviderIcon :provider="account.provider" :size="40" aria-hidden="true" />
      <div>
        <strong>{{ account.name }}</strong>
        <p>{{ providerDisplayName(account.provider) }}</p>
      </div>
    </div>
    <el-form label-position="top" :disabled="saving" @submit.prevent>
      <el-form-item label="服务地址" required>
        <LiquidGlassInput v-model="address" aria-label="服务地址" autocomplete="off" spellcheck="false" />
        <p v-if="addressError" role="alert" class="hint invalid">{{ addressError }}</p>
      </el-form-item>
      <el-form-item label="新密钥" :required="needsKey">
        <LiquidGlassInput v-model="apiKey" type="password" aria-label="新密钥" autocomplete="new-password"
          :placeholder="needsKey || !account.apiKeyConfigured ? '输入 API Key' : '留空保留原密钥'" />
        <p v-if="keyError" role="alert" class="hint invalid">{{ keyError }}</p>
        <p v-else class="hint">{{ account.apiKeyConfigured ? '已配置密钥，输入新值将替换原密钥。' : '当前未配置密钥。' }}</p>
      </el-form-item>
    </el-form>
    <LiquidGlassNotice v-if="error" type="error" :title="error" />
    <section class="impact" aria-label="影响范围">
      <h3>影响范围 · {{ account.instanceCount }} 个实例</h3>
      <p v-if="account.instanceCount">连接变更后，所有关联实例的测试结果将重置为「未测试」，请逐个重新测试。</p>
      <p v-else>此账号尚未关联实例。</p>
      <p v-if="account.instanceCount !== instances.length">当前可见 {{ instances.length }} 个实例。</p>
      <ul v-if="instances.length">
        <li v-for="item in instances" :key="item.id">
          {{ item.name }}
          <code v-if="item.name !== item.modelName">{{ item.modelName }}</code>
        </li>
      </ul>
    </section>
    <template #footer>
      <div class="drawer-actions">
        <LiquidGlassButton :disabled="saving" @click="close()">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" :disabled="!canSave" @click="save">保存连接</LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
</template>

<style scoped lang="scss">
.drawer-account, .drawer-actions { display: flex; align-items: center; gap: 12px; }
.drawer-account { margin-bottom: 24px; overflow-wrap: anywhere; }
.drawer-actions { justify-content: end; }
.drawer-account p, .impact p, .hint {
  margin: 4px 0 0;
  line-height: 1.6;
  font-size: 13px;
  color: var(--text-secondary);
}
.hint.invalid { color: var(--status-danger); }
.impact {
  margin-top: 22px;
  border-top: 1px solid var(--border-divider);
  padding-top: 18px;
  h3 { margin: 0 0 8px; font-size: 15px; }
  ul { list-style: none; margin: 12px 0 0; padding: 0; }
  li {
    display: flex;
    flex-wrap: wrap;
    justify-content: space-between;
    gap: 4px 10px;
    padding: 10px 0;
    border-bottom: 1px solid var(--border-divider);
    font-size: 13px;
    overflow-wrap: anywhere;
    line-height: 1.5;
  }
  code { font: 12px/1.6 var(--font-family-mono); color: var(--text-secondary); }
}
</style>
