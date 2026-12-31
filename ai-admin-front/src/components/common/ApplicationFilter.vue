<script setup lang="ts">
import { LiquidGlassSelect } from './liquid-glass'
const value = defineModel<string>({ required: true })
</script>
<template>
  <LiquidGlassSelect v-model="value" clearable aria-label="应用范围" placeholder="应用范围">
    <el-option label="独立应用" value="INDEPENDENT" />
    <el-option label="项目应用" value="PROJECT" />
    <el-option label="我管理的独立应用" value="MANAGE" />
    <el-option label="我协作的独立应用" value="COLLABORATION" />
    <el-option label="我可使用的独立应用" value="USE" />
  </LiquidGlassSelect>
</template>
