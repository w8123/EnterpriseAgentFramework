<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, computed } from 'vue'
import type { PendingPdf } from './model'

const props = defineProps<{ pending: PendingPdf; busy: boolean }>()
const emit = defineEmits<{ confirm: []; cancel: [] }>()
const proof = computed(() => props.pending.preview)
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => dialog.value?.close())
</script>

<template>
  <dialog ref="dialog" aria-label="确认 PDF 修改" @cancel.prevent="!busy && emit('cancel')" @keydown.esc.stop>
    <header>
      <strong>确认 PDF 修改</strong> <span>第 {{ proof.page }} 页 · V{{ pending.edit.baseRevision }}</span>
    </header>
    <div class="proof">
      <section v-for="side in ['before', 'after'] as const" :key="side">
        <div class="label">
          <b>{{ side === 'before' ? '原文' : '修改后' }}</b>
          <span>{{ side === 'before' ? pending.edit.anchor.quote : pending.edit.replacement }}</span>
        </div>
        <img
          :src="'data:image/png;base64,' + proof[side]"
          :alt="side === 'before' ? '原件局部' : '修改后同位置局部'"
        />
      </section>
      <p>文字回读一致 · 起点偏移 {{ proof.offset }} pt · 选区外未检出像素变化</p>
      <p>{{ proof.font }} {{ proof.size }} pt → {{ proof.resultFont }} {{ proof.resultSize }} pt</p>
      <p v-if="proof.embedded || proof.font !== proof.resultFont" class="notice">
        已补入字体或字体名称有变化，请放大检查字形、字重及对齐。
      </p>
    </div>
    <footer>
      <span>确认后保存为新版本，原版本保留</span>
      <button :disabled="busy" autofocus @click="emit('cancel')">返回修改</button>
      <button class="confirm" :disabled="busy" @click="emit('confirm')">
        {{ busy ? '重新核验中…' : '确认并保存' }}
      </button>
    </footer>
  </dialog>
</template>

<style scoped>
dialog {
  color: var(--ink);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: 14px;
  padding: 0;
  margin: auto;
  width: min(590px, 92vw);
  box-shadow: 0 16px 52px rgb(13 23 46 / 18%);
  max-height: 90dvh;
  overflow: auto;
  font-size: 14px;
}
dialog::backdrop {
  background: rgb(13 23 46 / 42%);
}
header,
footer,
.label {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
header,
footer {
  padding: 16px 20px;
  border-bottom: 1px solid var(--line);
}
footer {
  border-bottom: 0;
  border-top: 1px solid var(--line);
}
header strong {
  font-size: 17px;
}
header span,
footer span,
p {
  color: var(--muted);
  font-size: 13px;
}
header span {
  margin-left: auto;
}
footer span {
  margin-right: auto;
}
.proof {
  padding: 16px 20px;
}
section {
  border: 1px solid var(--line);
  border-radius: 9px;
  margin-bottom: 14px;
  overflow: hidden;
  background: var(--paper);
}
.label {
  padding: 7px 12px;
  background: var(--tint);
  font-size: 13px;
  overflow-wrap: anywhere;
}
section + section .label {
  background: var(--soft);
  color: var(--iris);
}
img {
  width: 100%;
  display: block;
  max-height: 25vh;
  object-fit: contain;
  background: white;
}
p {
  margin: 5px 0;
}
.notice {
  color: var(--ink);
  background: var(--soft);
  padding: 8px 10px;
  border-radius: 6px;
}
button {
  font: inherit;
  cursor: pointer;
  padding: 7px 12px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: none;
  color: inherit;
}
.confirm {
  background: var(--iris);
  color: white;
  border-color: transparent;
}
button:disabled {
  opacity: 0.65;
  cursor: wait;
}
</style>
