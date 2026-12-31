<script setup lang="ts">
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'

const rows = defineModel<Array<{ code: string; label: string }>>({ required: true })
</script>

<template>
  <div class="codes">
    <div v-for="(row, index) in rows" :key="index" class="code-row">
      <LiquidGlassInput v-model="row.code" maxlength="120" placeholder="编码" :aria-label="`编码 ${index + 1}`" />
      <span aria-hidden="true">＝</span>
      <LiquidGlassInput v-model="row.label" maxlength="300" placeholder="业务含义" :aria-label="`业务含义 ${index + 1}`" />
      <LiquidGlassButton link :aria-label="`移除编码 ${index + 1}`" @click="rows.splice(index, 1)">移除</LiquidGlassButton>
    </div>
    <LiquidGlassButton link type="primary" :disabled="rows.length >= 200" @click="rows.push({ code: '', label: '' })">添加码值映射</LiquidGlassButton>
  </div>
</template>

<style scoped>
.codes { display: grid; gap: 8px; justify-items: start; }
.code-row { display: grid; grid-template-columns: minmax(0, 2fr) auto minmax(0, 3fr) auto; align-items: center; gap: 6px; width: 100%; }
</style>
