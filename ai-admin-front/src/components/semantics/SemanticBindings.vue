<script setup lang="ts">
import type { BusinessObject, ObjectReference, SemanticCard } from '@/api/projectSemantics'

const props = defineProps<{
  source: Pick<SemanticCard, 'accepts' | 'provides'>
  objects: ReadonlyMap<string, BusinessObject>
  cardParameters?: ReadonlySet<string>
}>()

function describe(ref: ObjectReference) {
  const object = props.objects.get(ref.object)
  if (!object) return '未登记业务对象 ' + ref.object + '.' + ref.identifier
  const id = object.identifiers.find(item => item.key === ref.identifier)
  return object.name + ' · ' + (id ? id.name : '未登记标识 ' + ref.identifier)
}
</script>

<template>
  <div v-if="source.accepts?.length || source.provides?.length" class="bindings">
    <div v-for="input in source.accepts" :key="input.parameter" class="binding">
      <span>输入参数</span>
      <div>
        <code>{{ input.parameter }}</code> · {{ describe(input) }}
        <el-tag v-if="cardParameters?.has(input.parameter)" size="small" effect="plain">覆盖同名输入</el-tag>
        <el-tag v-if="input.multiple" size="small" effect="plain">数组</el-tag>
        <el-tag v-if="input.relation === 'SCOPED_LINK'" size="small" type="info" effect="plain">局部关联</el-tag>
        <p v-if="input.condition">{{ input.condition }}</p>
      </div>
    </div>
    <div v-for="(output, index) in source.provides" :key="index" class="binding">
      <span>返回路径</span>
      <div>
        <code>{{ output.path }}</code> · {{ describe(output) }}
        <p v-if="output.whenField">仅当 <code>{{ output.whenField }}={{ JSON.stringify(output.whenValue) }}</code></p>
        <p v-if="output.labelPath">候选名称取自 <code>{{ output.labelPath }}</code></p>
      </div>
    </div>
  </div>
</template>

<style scoped>
.bindings { display: grid; gap: 8px; margin-top: 6px; }
.binding { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 12px; }
.binding > span, p { margin: 0; color: var(--text-secondary); }
p { font-size: 13px; }
code { color: var(--brand-on-surface); }
.el-tag { margin-inline-start: 6px; }
</style>
