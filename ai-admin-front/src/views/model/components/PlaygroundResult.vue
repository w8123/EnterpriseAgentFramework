<script setup lang="ts">
import { computed, ref } from 'vue'
import { CopyDocument } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { copyResult, type ProbeResponse } from '../playground'

const props = defineProps<{ body: ProbeResponse, documents: string[] }>()
const text = computed(() => props.body.content || props.body.text)
const raw = ref(false)
const json = computed(() => JSON.stringify(props.body, null, 2))
</script>

<template>
  <div class="result-body">
    <ol v-if="body.results" class="ranked">
      <li v-for="row in body.results" :key="row.index">
        <strong>{{ row.score.toFixed(4) }}</strong> {{ row.document || documents[row.index] }}
      </li>
    </ol>
    <template v-else-if="body.embeddings">
      <strong>{{ body.embeddings.length }} 条向量 · {{ body.dimension || body.embeddings[0]?.length }} 维</strong>
      <ol>
        <li v-for="(row,i) in body.embeddings" :key="i">
          <span>{{ documents[i] }}</span>
          <code>{{ row.slice(0, 5).map(value => value.toFixed(4)).join(', ') }}{{ row.length > 5 ? ' …' : '' }}</code>
        </li>
      </ol>
    </template>
    <pre v-else-if="text">{{ text }}</pre>
    <div class="result-actions">
      <LiquidGlassButton link :icon="CopyDocument" @click="copyResult(text || json)">复制结果</LiquidGlassButton>
      <LiquidGlassButton link :aria-expanded="raw" @click="raw = !raw">{{ raw ? '收起原文' : '原始响应' }}</LiquidGlassButton>
    </div>
    <pre v-if="raw || !(text || body.results || body.embeddings)" class="raw">{{ json }}</pre>
  </div>
</template>

<style scoped>
.result-body { font-size: 14px; line-height: 1.75; overflow-wrap: anywhere; }
pre { white-space: pre-wrap; font: inherit; }
.raw, code { display: block; font: 12px/1.65 var(--font-family-mono); color: var(--text-secondary); }
.result-actions { display: flex; gap: 14px; flex-wrap: wrap; margin-block: 14px; }
ol { padding-left: 22px; }
li { margin-bottom: 10px; }
.ranked strong { font-variant-numeric: tabular-nums; color: var(--brand-on-surface); margin-right: 6px; }
</style>
