<script setup lang="ts">
import { Check, Close, MagicStick } from '@element-plus/icons-vue'
import type { ReviewIssue } from './types'
defineProps<{
  item: ReviewIssue
  position: string
  editable: boolean
  linked: boolean
  floating?: boolean
  canAsk: boolean
}>()
defineEmits<{
  reveal: [item: ReviewIssue]
  decide: [ids: string[], accept: boolean]
  comment: [item: ReviewIssue]
  note: [id: string, action: 'reply' | 'resolve' | 'delete']
  ask: [item: ReviewIssue]
  close: []
}>()
const status = { accepted: '已采纳', rejected: '已拒绝', stale: '原文已变化', pending: '待处理' }
</script>
<template>
  <div class="review-card">
    <header>
      <b>{{ 'status' in item ? item.title || '修改建议' : item.author + ' · 批注' }}</b>
      <small v-if="'status' in item && item.level && item.level !== 'info'" :class="item.level">
        {{ item.level === 'high' ? '高风险' : '中风险' }}
      </small>
      <button v-if="floating" title="关闭详情" @click="$emit('close')"><Close /></button>
    </header>
    <div class="meta">
      <button :disabled="!linked" @click="$emit('reveal', item)">{{ linked ? position : '原文已变化' }}</button>
      <small v-if="'status' in item">{{ item.author ? item.author + ' · ' : '' }}{{ status[item.status] }}</small>
      <small v-else>{{ item.resolved ? '已解决' : '未解决' }}</small>
    </div>
    <template v-if="'status' in item">
      <div class="change"><del>{{ item.quote }}</del> <ins v-if="item.replacement">{{ item.replacement }}</ins></div>
      <p v-if="item.reason">{{ item.reason }}</p>
      <small v-if="item.source">依据　{{ item.source }}</small>
    </template>
    <template v-else>
      <blockquote>{{ item.quote }}</blockquote>
      <p>{{ item.text }}</p>
      <p v-for="(reply, i) in item.replies" :key="i">↳ {{ reply }}</p>
    </template>
    <div class="actions">
      <template v-if="'status' in item">
        <template v-if="editable && item.status === 'pending' && linked">
          <button class="primary" @click="$emit('decide', [item.id], true)"><Check />采纳</button>
          <button @click="$emit('decide', [item.id], false)">拒绝</button>
          <button @click="$emit('comment', item)">批注</button>
        </template>
      </template>
      <template v-else-if="editable">
        <button @click="$emit('note', item.id, 'reply')">回复</button>
        <button @click="$emit('note', item.id, 'resolve')">{{ item.resolved ? '重新打开' : '解决' }}</button>
        <button @click="$emit('note', item.id, 'delete')">删除</button>
      </template>
      <button v-if="canAsk && linked" class="ask" @click="$emit('ask', item)"><MagicStick />追问 AI</button>
    </div>
  </div>
</template>
<style scoped>
.review-card { font-size: 13px; overflow-wrap: anywhere; line-height: 1.6 }
header, .meta, .actions, button { display: flex; align-items: center; gap: 5px }
header b { flex: 1; font-size: 14px }
small { font-size: 12px; color: var(--muted) }
.high, .medium { flex: none; color: #ce4145 }
.medium { color: #af6508 }
button {
  font: inherit;
  cursor: pointer;
  color: var(--muted);
  border: none;
  border-radius: 7px;
  background: none;
  padding: 4px 7px;
}
button:hover:enabled { background: var(--soft); color: var(--iris) }
button:disabled { cursor: default }
svg { width: 15px; height: 15px }
.meta { flex-wrap: wrap; margin: 4px 0 8px }
.meta button { padding: 0; font-size: 12px }
.meta button:enabled, .ask { color: var(--iris) }
.primary { color: white; background: var(--iris) }
.actions { flex-wrap: wrap; gap: 2px; margin-top: 9px }
.ask { margin-left: auto }
p { white-space: pre-wrap; margin: 8px 0 }
.change, blockquote { background: var(--tint); border-radius: 8px; padding: 9px 10px; margin: 6px 0; white-space: pre-wrap }
del { color: #cc424e; background: #f23b4815 }
ins { text-decoration: none; color: #06856b; background: #32cfa727 }
</style>
