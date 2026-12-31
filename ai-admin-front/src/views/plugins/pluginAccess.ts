import { computed } from 'vue'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformGlobalPermissionGrant, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_ADMIN } from '@/auth/platformAccess'

// Project readers can browse the enabled catalog, but content and pages are global assets.
export const canReadPluginContent = computed(() =>
  [PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_ADMIN].some(permission =>
    hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, permission)))
