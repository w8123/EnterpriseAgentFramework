import { resolve } from 'path'
import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  define: {
    __REACHAI_EMBED_SDK__: false,
  },
  plugins: [vue({ template: { transformAssetUrls: { includeAbsolute: false } } })],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  test: {
    environment: 'happy-dom',
    include: [
      'src/components/ai-coding/**/*.test.ts',
      'src/composables/useAiCodingTask.test.ts',
      'src/utils/aiCoding*.test.ts',
      'src/utils/pageWorkbenchPresentation.test.ts',
      'src/views/registry/components/page-workbench/PageActionEffectReviewDialog.test.ts',
      'src/views/registry/components/SdkBusinessHeartbeatSignal.test.ts',
      'src/views/registry/components/SdkArtifactInstall.test.ts',
      'src/views/registry/components/ProjectCodeAgentNotice.test.ts',
      'src/views/registry/SdkAccessWizard.test.ts',
      'src/views/registry/composables/useSdkAccessCapabilityModules.test.ts',
      'src/views/registry/components/SdkAgentReadinessPanel.test.ts',
      'src/views/registry/components/OnboardingModuleClosedLoopPanel.test.ts',
      'src/views/registry/components/OnboardingCapabilityReport.test.ts',
      'src/views/registry/components/OnboardingEmployeeChecks.test.ts',
      'src/views/registry/components/OnboardingPageReads.test.ts',
      'src/views/registry/components/ProjectResourceGrantsDrawer.test.ts',
      'src/views/registry/components/MethodRevisionCoverage.test.ts',
      'src/views/registry/composables/useRegistryProjectAiCodingAccess.test.ts',
      'src/views/registry/composables/useRegistryProjectDetailData.test.ts',
      'src/views/registry/composables/useSdkAccessWizardData.test.ts',
      'src/views/registry/composables/useSdkAccessWizardTaskRefresh.test.ts',
      'src/views/registry/composables/useSdkAccessWizardProgress.test.ts',
      'src/views/registry/composables/useSdkAccessWizardSnippets.test.ts',
      'src/views/registry/composables/useSdkAccessWizardLanguage.test.ts',
      'src/views/registry/capabilityRetrofitViewModel.test.ts',
      'src/views/registry/CapabilityRetrofitWorkbench.test.ts',
      'src/views/registry/sdkAccessWizardViewModel.test.ts',
    ],
    css: false,
  },
})
