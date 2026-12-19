<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Setting } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { getActivitySetting, updateActivitySetting } from '@/api/mcp'
import type { ActivitySetting } from '@/types/mcp'
import { usageError } from './useUsageReport'

const props = defineProps<{
  projectCode: string
  systemName: string
  setting?: ActivitySetting | null
  loading: boolean
}>()
const emit = defineEmits<{ saved: [] }>()
const settingsOpen = ref(false)
const settingDraft = ref<ActivitySetting | null>(null)
const savingSetting = ref(false)
const reading = ref(false)
const error = ref('')
const retentionOptions = [7, 30, 90, 180, 365]
let disposed = false
onBeforeUnmount(() => {
  disposed = true
})

async function openSettings() {
  if (props.loading || reading.value || savingSetting.value) return
  error.value = ''
  reading.value = true
  try {
    const current = props.setting ?? (await getActivitySetting(props.projectCode)).data
    if (disposed || current.projectCode !== props.projectCode) return
    settingDraft.value = { ...current }
    settingsOpen.value = true
  } catch (failure) {
    if (!disposed) error.value = usageError(failure)
  } finally {
    reading.value = false
  }
}

async function saveSettings() {
  if (disposed || savingSetting.value || settingDraft.value?.projectCode !== props.projectCode) return
  savingSetting.value = true
  error.value = ''
  try {
    const { enabled, captureSearch, hideUserNames, retentionDays } = settingDraft.value
    await updateActivitySetting(props.projectCode, { enabled, captureSearch, hideUserNames, retentionDays })
    if (disposed) return
    settingsOpen.value = false
    ElMessage.success('采集设置已保存，业务系统下次上报时生效')
    emit('saved')
  } catch (failure) {
    if (!disposed) error.value = usageError(failure)
  } finally {
    savingSetting.value = false
  }
}
</script>

<template>
  <LiquidGlassButton :icon="Setting" :disabled="loading || savingSetting" :loading="reading" @click="openSettings">
    采集设置
  </LiquidGlassButton>
  <LiquidGlassNotice v-if="error && !settingsOpen" title="采集设置操作失败" :description="error" type="error" />
  <AppDrawer v-model="settingsOpen" title="采集设置" :description="systemName" size="min(420px, 96vw)">
    <div v-if="settingDraft" class="setting-form">
      <label class="setting-row">
        <span>
          <strong>接收操作记录</strong>
          <small>关闭后业务系统会自动停止上报。</small>
        </span>
        <el-switch :disabled="savingSetting" v-model="settingDraft.enabled" />
      </label>
      <label class="setting-row">
        <span>
          <strong>记录搜索词</strong>
          <small>手机号、邮箱、证件号等会打码。</small>
        </span>
        <el-switch :disabled="savingSetting" v-model="settingDraft.captureSearch" />
      </label>
      <label class="setting-row">
        <span>
          <strong>隐藏员工姓名</strong>
          <small>只保存无法还原的员工编号，之后收到的记录生效。</small>
        </span>
        <el-switch :disabled="savingSetting" v-model="settingDraft.hideUserNames" />
      </label>
      <label class="setting-row">
        <span>
          <strong>保留天数</strong>
          <small>过期的记录每天凌晨自动删除。</small>
        </span>
        <LiquidGlassSelect
          :disabled="savingSetting"
          v-model="settingDraft.retentionDays"
          class="setting-retention"
          aria-label="保留天数"
        >
          <el-option v-for="value in retentionOptions" :key="value" :label="`${value} 天`" :value="value" />
        </LiquidGlassSelect>
      </label>
      <LiquidGlassNotice v-if="error" title="保存失败" :description="error" type="error" />
      <div class="setting-actions">
        <LiquidGlassButton @click="settingsOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="savingSetting" @click="saveSettings">保存</LiquidGlassButton>
      </div>
    </div>
  </AppDrawer>
</template>

<style scoped lang="scss">
.setting-form {
  display: grid;
  gap: 16px;
}
.setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  span {
    display: grid;
    gap: 2px;
  }
  strong {
    color: var(--text-primary);
    font-size: 14px;
  }
  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}
.setting-retention {
  width: 120px;
}
.setting-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
