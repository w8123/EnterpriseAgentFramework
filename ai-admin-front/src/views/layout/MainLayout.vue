<template>
  <el-container
    class="main-layout"
    :class="[`layout-${layoutMode}`, { 'is-dark': theme === 'dark', 'is-mobile-shell': isMobileShell }]"
  >
    <template v-if="isPlatformWorkspaceReady">
      <PersonalWorkHost />
      <AppPageBackground v-if="!isStudioPage || isMobileShell" />

      <el-aside v-if="!isStudioPage && !isMobileShell" v-show="!workspaceFocused" :width="sidebarWidth" class="sidebar-aside">
        <AppSidebar
          :collapsed="isSidebarCollapsed"
          @toggle-collapse="toggleSidebar"
        />
      </el-aside>

      <el-container class="layout-workspace">
        <MobileTopBar v-if="isMobileShell && !workspaceFocused" :display-name="mobileDisplayName" :im-client="imClient" />
        <div v-else-if="!workspaceFocused && !isStudioPage && !hideBreadcrumb" class="breadcrumb-rail">
          <AppBreadcrumb />
          <div v-if="route.meta.breadcrumbActions" id="breadcrumb-actions" />
        </div>

        <el-main ref="mainContent" class="main-content">
          <MobileDesktopOnlyGate v-if="isMobileShell && !mobileRouteAllowed" />
          <router-view v-else v-slot="{ Component }">
            <component :is="Component" :key="contentViewKey" class="main-content-page" />
          </router-view>
        </el-main>

        <MobileTabBar v-if="isMobileShell && !workspaceFocused" :items="mobileNavItems" />
      </el-container>
    </template>

    <ExplorationStageDialog v-if="isPlatformAuthenticated" />
  </el-container>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useTheme } from '@/composables/useTheme'
import { useAppStore } from '@/store/app'
import {
  isPlatformAuthenticated,
  isPlatformWorkspaceReady,
  platformSessionUser,
} from '@/auth/platformSession'
import AppBreadcrumb from '@/components/common/AppBreadcrumb.vue'
import ExplorationStageDialog from '@/components/common/ExplorationStageDialog.vue'
import AppPageBackground from '@/components/common/AppPageBackground.vue'
import AppSidebar from '@/components/common/AppSidebar.vue'
import MobileDesktopOnlyGate from '@/components/mobile/MobileDesktopOnlyGate.vue'
import MobileTabBar from '@/components/mobile/MobileTabBar.vue'
import PersonalWorkHost from '@/components/personal-work/PersonalWorkHost.vue'
import MobileTopBar from '@/components/mobile/MobileTopBar.vue'
import { providePageProjectScope } from '@/composables/usePageProjectScope'
import {
  detectImClient,
  isMobileShellForced,
  isMobileUserAgent,
  provideMobileShell,
  resolveMobileNavItems,
} from '@/utils/mobileShell'
import { provideWorkspaceFocus } from '@/composables/useWorkspaceFocus'
import { useResponsiveSidebar } from './useResponsiveSidebar'

const { theme } = useTheme()
const appStore = useAppStore()
const workspaceFocused = provideWorkspaceFocus()
providePageProjectScope()

const route = useRoute()
const mainContent = ref<{ $el: HTMLElement } | null>(null)
const contentViewKey = computed(() => route.path)

watch(contentViewKey, () => {
  const element = mainContent.value?.$el
  if (element) {
    element.scrollTop = 0
    element.scrollLeft = 0
  }
}, { flush: 'post' })

type LayoutMode = 'standard' | 'project-workbench' | 'edge-to-edge' | 'studio'

const layoutMode = computed<LayoutMode>(
  () => (route.meta.layoutMode as LayoutMode | undefined) ?? 'standard',
)
const isStudioPage = computed(() => layoutMode.value === 'studio')
const { isSidebarCollapsed, isNarrowViewport, toggleSidebar } = useResponsiveSidebar({
  compactByDefault: () => route.meta.compactSidebar === true,
  collapsedPreference: () => appStore.sidebarCollapsed,
  togglePreference: () => appStore.toggleSidebar(),
})
const imClient = computed(() => detectImClient())
const isMobileShell = computed(
  () => (isMobileUserAgent() && isNarrowViewport.value) || route.query?.mobile === '1' || isMobileShellForced(),
)
provideMobileShell(isMobileShell)
// Shell reads route.meta only (never route.path / route.name).
const mobileRouteAllowed = computed(() => Boolean(route.meta.mobileSupported))
const mobileDisplayName = computed(
  () => platformSessionUser?.value?.displayName || platformSessionUser?.value?.username || '用户',
)
const mobileNavItems = computed(() =>
  resolveMobileNavItems(
    platformSessionUser?.value?.roles ?? [],
    platformSessionUser?.value?.permissions ?? [],
  ),
)
const sidebarWidth = computed(() =>
  isSidebarCollapsed.value
    ? 'var(--layout-sidebar-collapsed-width)'
    : 'var(--layout-sidebar-expanded-width)',
)
const hideBreadcrumb = computed(() => Boolean(route.meta.hideBreadcrumb))

</script>

<style scoped lang="scss">
.main-layout {
  height: 100vh;
  height: 100dvh;
  position: relative;
  overflow: hidden;
  background: var(--surface-page-canvas);
}

.main-layout.is-mobile-shell {
  flex-direction: column;
}

.layout-workspace {
  position: relative;
  z-index: 1;
  flex-direction: column;
  min-width: 0;
  height: 100%;
}

/* 侧栏容器：浮动玻璃卡的呼吸边距（Glass Workbench v2）。 */
.sidebar-aside {
  overflow: hidden;
  position: relative;
  z-index: 10;
  box-sizing: border-box;
  padding: var(--layout-sidebar-inset-block) var(--layout-sidebar-inset-end)
    var(--layout-sidebar-inset-block) var(--layout-sidebar-inset-start);
  transition: width var(--motion-duration-normal) var(--motion-easing-standard);
}

#breadcrumb-actions { margin-left: auto; min-width: 0; }

.breadcrumb-rail {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: flex-start;
  min-height: var(--layout-breadcrumb-height);
  padding: 0 var(--layout-content-inline);
  padding-top: var(--layout-heading-spacing);
  background: transparent;
}

.main-content {
  background: transparent;
  overflow-y: auto;
  position: relative;
  isolation: isolate;
  padding: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
}

.main-content-page {
  position: relative;
  z-index: 1;
  flex: 1 0 auto;
  width: 100%;
}

.layout-studio {
  background: var(--bg-primary);

  .main-content {
    background: var(--bg-primary);

    &::before {
      display: none;
    }
  }
}
</style>
