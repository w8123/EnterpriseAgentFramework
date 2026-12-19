<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AUTOMATION_READ,
  PLATFORM_PERMISSION_AUTOMATION_WRITE,
} from '@/auth/platformAccess'
import type { AutomationTargetType } from '@/types/automation'

const props = defineProps<{
  projectCode?: string | null
  type: AutomationTargetType
  targetId: string
  versionId?: number | null
}>()
const router = useRouter()
const allowed = (permission: string) =>
  !!props.projectCode &&
  hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    permission,
    'PROJECT',
    null,
    props.projectCode,
  )
const canCreate = computed(() => !!props.versionId && allowed(PLATFORM_PERMISSION_AUTOMATION_WRITE))
function go(command: string) {
  if (!allowed(PLATFORM_PERMISSION_AUTOMATION_READ) || (command === 'create' && !canCreate.value)) return
  void router.push({
    path: '/automations',
    query: {
      projectCode: props.projectCode,
      targetType: props.type,
      targetId: props.targetId,
      versionId: props.versionId || undefined,
      create: command === 'create' ? '1' : undefined,
    },
  })
}
</script>

<template>
  <el-dropdown v-if="allowed(PLATFORM_PERMISSION_AUTOMATION_READ)" trigger="click" @command="go">
    <el-button type="primary" link size="small">自动化</el-button>
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item v-if="canCreate" command="create">为当前发布版新建计划</el-dropdown-item>
        <el-dropdown-item command="list">查看引用计划</el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>
