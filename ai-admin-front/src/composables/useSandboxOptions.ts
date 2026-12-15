import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { getSandboxOptions } from '@/api/sandbox'
import {
  hasPlatformGlobalPermissionGrant,
  hasPlatformPermission,
  PLATFORM_PERMISSION_ADMIN,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'
import type { SandboxOptions } from '@/types/sandbox'

export const PLATFORM_PERMISSION_SKILL_SCRIPT_APPROVE = 'skill:script:approve'

export function hasGlobalPlatformPermission(code: string): boolean {
  const user = platformSessionUser.value
  if (!user) return false
  if (Array.isArray(user.permissionGrants) && user.permissionGrants.length > 0) {
    return hasPlatformGlobalPermissionGrant(user.permissionGrants, code)
  }
  return hasPlatformPermission(user.permissions, code)
}

export function useSandboxOptions(config: { immediate?: boolean } = {}) {
  const immediate = config.immediate ?? true
  const options = ref<SandboxOptions | null>(null)
  const loading = ref(false)
  const errorMessage = ref('')
  let activeController: AbortController | null = null
  let requestSeq = 0

  const isPlatformAdmin = computed(() => hasGlobalPlatformPermission(PLATFORM_PERMISSION_ADMIN))
  const fallbackScriptApprover = computed(() => (
    isPlatformAdmin.value || hasGlobalPlatformPermission(PLATFORM_PERMISSION_SKILL_SCRIPT_APPROVE)
  ))

  const canSelect = computed(() => (
    options.value ? Boolean(options.value.canSelect) : fallbackScriptApprover.value
  ))
  const canApprove = computed(() => (
    options.value ? Boolean(options.value.canApprove) : fallbackScriptApprover.value
  ))
  const canGenerate = computed(() => (
    options.value ? Boolean(options.value.canGenerate) : isPlatformAdmin.value
  ))

  async function reload() {
    activeController?.abort()
    const controller = new AbortController()
    activeController = controller
    const seq = ++requestSeq
    loading.value = true
    errorMessage.value = ''
    try {
      const res = await getSandboxOptions(controller.signal)
      if (seq !== requestSeq) return
      options.value = res.data ?? {
        environments: [],
        canSelect: fallbackScriptApprover.value,
        canApprove: fallbackScriptApprover.value,
        canGenerate: isPlatformAdmin.value,
      }
    } catch (error: unknown) {
      if (controller.signal.aborted || seq !== requestSeq) return
      const err = error as { name?: string; code?: string; message?: string }
      if (err?.name === 'CanceledError' || err?.code === 'ERR_CANCELED') return
      options.value = null
      errorMessage.value = err?.message || '读取沙箱环境选项失败'
    } finally {
      if (seq === requestSeq) {
        loading.value = false
      }
    }
  }

  if (immediate) {
    onMounted(() => {
      void reload()
    })
  }

  onBeforeUnmount(() => {
    activeController?.abort()
  })

  return {
    options,
    loading,
    errorMessage,
    isPlatformAdmin,
    canSelect,
    canApprove,
    canGenerate,
    reload,
  }
}
