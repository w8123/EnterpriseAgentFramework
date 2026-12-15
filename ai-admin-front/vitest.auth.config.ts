import { resolve } from 'path'
import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [vue({ template: { transformAssetUrls: { includeAbsolute: false } } })],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  test: {
    environment: 'happy-dom',
    css: false,
    include: [
      'src/auth/**/*.test.ts',
      'src/api/requestAuthFailure.test.ts',
      'src/components/common/sidebarMenu.test.ts',
      'src/components/common/LiquidGlassLayer.test.ts',
      'src/components/common/LiquidGlassControls.test.ts',
      'src/components/common/PageHeader.test.ts',
      'src/components/common/PageProjectScopeSelect.test.ts',
      'src/components/common/AppSidebar.keyboard.test.ts',
      'src/components/common/AppSidebar.groups.test.ts',
      'src/components/common/useSidebarMenuGroups.test.ts',
      'src/components/common/useSidebarFooterPopover.test.ts',
      'src/store/project.test.ts',
      'src/views/layout/MainLayout.test.ts',
      'src/views/me/AiToolAccess.test.ts',
      'src/components/ai-access/**/*.test.ts',
      'src/views/me/AiApprovals.test.ts',
      'src/views/me/MyWorkbench.test.ts',
      'src/views/me/components/WorkbenchAssistant.test.ts',
      'src/composables/usePageProjectScope.test.ts',
      'src/composables/useTheme.test.ts',
      'src/composables/useSidebarWorkspace.test.ts',
      'src/composables/liquidGlass.test.ts',
      'src/views/agent/AgentList.test.ts',
      'src/views/settings/ToolAclList.test.ts',
      'src/views/settings/MemoryIdentityAdmin.test.ts',
      'src/views/settings/platform-identity/RolePermissionPanel.test.ts',
      'src/views/registry/RegistryProjectList.test.ts',
      'src/views/sandbox/SandboxManagement.test.ts',
      'src/utils/platformAuth.test.ts',
      'src/utils/projectScope.test.ts',
      'src/utils/openapiDocument.test.ts',
      'src/utils/mobileShell.test.ts',
    ],
  },
})
