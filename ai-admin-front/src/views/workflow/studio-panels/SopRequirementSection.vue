<template>
  <ConfigSection title="智能执行约束" :description="requirementNames[level]" collapsible>
    <div class="node-specific-panel contract-panel sop-requirement">
      <el-form-item label="节点要求">
        <el-select :model-value="level" :disabled="!!locked || data.source === 'SDK'" aria-label="节点要求"
          @update:model-value="changeRequirement">
          <el-option v-for="(label, value) in requirementNames" :key="value" :value="value" :label="label" />
        </el-select>
      </el-form-item>
      <p aria-live="polite">{{ locked || descriptions[level] }}</p>
      <p>仅在智能体使用「智能执行」时生效。运行时还会核对步骤依赖、写入和审批限制。</p>
    </div>
  </ConfigSection>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { BusinessMethodInfo } from '@/types/businessMethod'
import type { CanvasNodeData } from '@/types/studio'
import { requirementNames, sopLockReason } from '@/utils/studio/sopRequirement'
import ConfigSection from './ConfigSection.vue'

const props = defineProps<{ data: CanvasNodeData; tools: BusinessMethodInfo[]; loading?: boolean }>()
const locked = computed(() => sopLockReason(props.data, props.tools, props.loading))
const level = computed(() => locked.value ? 'FIXED' : props.data.sopRequirement ?? 'RECOMMENDED')
const descriptions = {
  RECOMMENDED: '允许重试、提前执行或调整安全输入。其他步骤不依赖本节点时，可跳过。',
  REQUIRED: '必须执行，允许重试或调整安全输入。',
  FIXED: '不允许智能体跳过、改序、更改参数或自行重试。',
}

function changeRequirement(value: keyof typeof requirementNames) {
  if (!locked.value && props.data.source !== 'SDK') props.data.sopRequirement = value
}
</script>

<style scoped>
.sop-requirement p { margin:0; color:var(--text-secondary); font-size:12px; line-height:1.65; }
</style>
