<script setup lang="ts">
import { ref } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import { LiquidGlassSelect } from '@/components/common/liquid-glass'
import { sdkAccessLanguageOptions, type SdkAccessLanguage } from '../composables/useSdkAccessWizardUiState'
import { useSdkAccessWizardActions } from '../composables/useSdkAccessWizardActions'
import { sdkGuideUrls } from '../sdkAccessWizardViewModel'
import { sdkMethodExamples } from './sdkMethodExamples'

defineEmits<{ close: [] }>()
const language = ref<SdkAccessLanguage>('java')
const { copyText } = useSdkAccessWizardActions()
</script>

<template>
  <AppDialog :model-value="true" title="声明 SDK 业务方法" width="min(740px, 94vw)" @update:model-value="!$event && $emit('close')">
    <LiquidGlassSelect v-model="language" aria-label="业务系统语言">
      <el-option v-for="option in sdkAccessLanguageOptions" :key="option.value" v-bind="option" />
    </LiquidGlassSelect>
    <p>在已接入 SDK 的业务服务中声明真实方法，核对输入、返回字段、副作用和调用身份。保留原系统的租户和数据权限校验。</p>
    <p v-if="language === 'java'">在 Spring Bean 的公开方法上添加注解。使用 ANNOTATED_ONLY 模式，按需限定扫描包。</p>
    <p v-if="language === 'python'">先声明方法，再将仅用于首次接入的 onboarding=True 改为普通挂载。</p>
    <p v-if="language === 'node' || language === 'go'">移除空清单确认，在挂载路由前登记完整的方法清单。</p>
    <CodeSnippetBlock variant="guide" title="声明示例" :code="sdkMethodExamples[language]" @copy="copyText" />
    <p>重新启动业务服务，回到「业务能力」点击「同步 SDK」，在「待确认变更」核对契约。接纳后再按需要配置开放范围。</p>
    <el-link :href="sdkGuideUrls[language]" type="primary" target="_blank" rel="noopener noreferrer">查看当前语言的 SDK 文档</el-link>
  </AppDialog>
</template>
