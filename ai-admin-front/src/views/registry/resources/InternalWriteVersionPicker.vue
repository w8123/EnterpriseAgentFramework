<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { getAgentDraftEditContext } from '@/api/workflow'

const props = defineProps<{ agentId: string; disabled: boolean }>()
const version = defineModel<string>({ required: true })
const choice = ref<{ id: string; versionNo: number }>()
const error = ref('')
const searching = ref(false)
let revision = 0
watch(() => props.agentId, () => {
  ++revision
  version.value = ''
  choice.value = undefined
  searching.value = false
  error.value = ''
}, { flush: 'sync' })
onBeforeUnmount(() => { ++revision })

async function findDraft() {
  const agentId = props.agentId
  if (!agentId || searching.value || props.disabled) return
  const request = ++revision
  searching.value = true
  choice.value = undefined
  error.value = ''
  try {
    const { data } = await getAgentDraftEditContext(agentId)
    if (revision !== request) return
    const draft = data.base
    if (data.agentId !== agentId || draft && draft.agentId !== agentId) throw new Error()
    if (!draft || draft.status !== 'DRAFT') {
      error.value = '没有可选草稿，请让编辑者保存声明了该写操作的新草稿。'
      return
    }
    // JSON numbers outside the safe range cannot identify an exact version. Keep the manual path lossless.
    if ((typeof draft.id !== 'string' && !Number.isSafeInteger(draft.id))
      || !/^[1-9][0-9]{0,18}$/.test(String(draft.id)) || !Number.isSafeInteger(draft.versionNo)) throw new Error()
    choice.value = { id: String(draft.id), versionNo: draft.versionNo }
  } catch {
    if (revision === request) error.value = '无法读取准确的草稿编号。可向编辑者索取候选版本 ID，填入后再核对。'
  } finally {
    if (revision === request) searching.value = false
  }
}
</script>

<template>
  <div class="candidate">
    <label>助手草稿版本号
      <el-input v-model.trim="version" aria-label="候选版本 ID" aria-required="true" maxlength="19"
        placeholder="点下方查找草稿或填入编号" :disabled="disabled || !agentId" />
    </label>
    <el-button link type="primary" :loading="searching" :disabled="disabled || !agentId" @click="findDraft">查找草稿</el-button>
    <span v-if="error" role="alert">{{ error }}</span>
    <el-button v-if="choice" link type="primary" :disabled="disabled" @click="version = choice.id">
      选择草稿 v{{ choice.versionNo }} · {{ choice.id }}
    </el-button>
  </div>
</template>

<style scoped>
.candidate { display: grid; gap: 6px; min-width: 0; align-content: start; }
.candidate label { display: grid; gap: 4px; color: var(--text-secondary); font-size: 13px; }
.candidate .el-button { margin: 0; justify-self: start; white-space: normal; overflow-wrap: anywhere; }
.candidate [role=alert] { font-size: 13px; color: var(--status-warning); }
</style>
