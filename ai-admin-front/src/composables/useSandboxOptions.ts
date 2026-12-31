import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { getSandboxOptions } from '@/api/sandbox'
import {
  hasPlatformGlobalPermissionGrant,
  PLATFORM_PERMISSION_ADMIN,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'
import type { SandboxOptions } from '@/types/sandbox'

export function hasGlobalPlatformPermission(code: string): boolean {
  return hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, code)
}

export function useSandboxOptions(config: { immediate?: boolean } = {}) {
  const immediate = config.immediate ?? true
  const options = ref<SandboxOptions | null>(null)
  const loading = ref(false)
  const errorMessage = ref('')
  let activeController: AbortController | null = null
  let requestSeq = 0

  const isPlatformAdmin = computed(() => hasGlobalPlatformPermission(PLATFORM_PERMISSION_ADMIN))
  const canSelect = computed(() => options.value?.canSelect === true)
  const canApprove = computed(() => options.value?.canApprove === true)
  const canGenerate = computed(() => options.value?.canGenerate === true)

  async function reload() {
    activeController?.abort()
    const controller = new AbortController()
    activeController = controller
    const seq = ++requestSeq
    options.value = null
    loading.value = true
    errorMessage.value = ''
    try {
      const res = await getSandboxOptions(controller.signal)
      if (seq !== requestSeq) return
      if (!res.data) throw new Error('未返回沙箱环境选项')
      options.value = res.data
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
