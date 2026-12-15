<template>
  <el-input-tag
    :model-value="modelValue"
    aria-label="允许使用的角色"
    title="输入角色后按回车添加，留空不限角色"
    @update:model-value="updateRoles"
  />
</template>

<script setup lang="ts">
defineProps<{ modelValue?: string[] }>()
const emit = defineEmits<{ 'update:modelValue': [roles: string[]] }>()

function updateRoles(values?: string[]) {
  emit('update:modelValue', [...new Set((values || []).map(value => value.trim()).filter(Boolean))])
}
</script>
