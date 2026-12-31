<template>
  <section class="examples">
    <header>
      <div class="languages" role="group" aria-label="SDK 语言">
        <button v-for="item in languages" :key="item" type="button" :aria-pressed="language === item" @click="language = item">{{ item }}</button>
      </div>
      <AiHandoffButton scenario="biz-index-manage" :context="{ projectCode: index.projectCode, tenantId: index.tenantId, indexCode: index.indexCode, language }" />
    </header>

    <LiquidGlassNotice v-if="!index.sdkWriteEnabled || !index.sdkSearchEnabled || index.status === 'PENDING'" type="warning"
      :title="index.status === 'PENDING' ? '等待管理员激活索引' : '请核对项目授权'"
      :description="index.status === 'PENDING' ? '点击「配置并激活」选择向量模型。激活时默认开通本项目 SDK 同步和搜索。'
        : `SDK 同步${index.sdkWriteEnabled ? '已开通' : '未开通'}，搜索${index.sdkSearchEnabled ? '已开通' : '未开通'}。可在「编辑索引 → 检索设置 → 高级设置」调整。`" />
    <div class="guide">
      <aside>
        <h3>接入示例</h3>
        <div class="tasks" role="group" aria-label="示例用途">
          <button v-for="(block, i) in blocks" :key="block.title" type="button" :aria-pressed="selected === i" @click="selected = i">
            <el-icon><component :is="block.icon" /></el-icon>{{ block.label }}
          </button>
        </div>
        <p>在 {{ index.projectCode }} 的业务后端使用已配置项目凭据的 SDK 客户端。运行前请替换示例值。</p>
      </aside>
      <article>
        <h3>{{ current.title }}</h3>
        <p>{{ current.help }}</p>
        <CodeSnippetBlock variant="guide" :title="language" :code="current.code" copy-label="复制代码" @copy="copy" />
      </article>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Delete, RefreshRight, Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import type { BizIndex, IndexField } from '@/types/bizIndex'
import { languages, sdkExamples, type Language } from './sdkExamples'

const props = defineProps<{ index: BizIndex; fields: IndexField[]; active: boolean }>()
const language = ref<Language>('Java')
const selected = ref(0)
watch(() => props.active, active => { if (!active) selected.value = 0 })
const blocks = computed(() => {
  const snippets = sdkExamples(language.value, props.index.indexCode, props.fields)
  return [
    { icon: RefreshRight, label: '同步记录', title: '同步记录并查询状态', code: snippets.sync, help: '同一业务 ID 的 revision 必须为递增正整数。批量同步每批最多 500 条。请求被接受后，等待记录状态变为 READY 再检索。' },
    { icon: Search, label: '搜索记录', title: '搜索与相似记录', code: snippets.search, help: '沿用「同步记录」中的索引客户端。普通搜索与相似检索只返回候选。可见性回调需按真实员工身份和租户读取可见记录，返回以业务 ID 为键的映射。' },
    { icon: Delete, label: '删除记录', title: '删除索引记录', code: snippets.remove, help: '沿用「同步记录」中的索引客户端。仅在业务记录已删除时调用。删除也需要更高的 revision，避免过期事件令记录重新出现。' },
  ]
})

const current = computed(() => blocks.value[selected.value])

async function copy(code: string) {
  if ((await copyAiCodingText(code)).copied) ElMessage.success('已复制代码')
  else ElMessage.warning('浏览器未允许复制，请选中代码手动复制。')
}
</script>

<style scoped lang="scss">
.examples { container-type: inline-size; font-size: 14px; }
header, .languages, button { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
header { justify-content: space-between; margin-bottom: 18px; }
.languages { padding: 3px; gap: 2px; border-radius: 10px; background: var(--surface-reading-stripe); }
button { border: 0; background: none; color: var(--text-secondary); padding: 8px 14px; font: inherit; font-size: 13px; cursor: pointer; border-radius: 7px; }
button:hover { background: var(--surface-reading-hover); }
button:focus-visible { outline: 2px solid var(--border-focus); }
button[aria-pressed=true] { color: var(--brand-on-surface); background: var(--surface-reading-current); font-weight: 600; }
.guide { display: grid; grid-template-columns: minmax(218px, 23%) minmax(0, 1fr); gap: 24px; align-items: start; margin-top: 16px; }
aside { padding: 16px; border: 1px solid var(--border-divider); border-radius: 12px; background: var(--surface-reading-header); }
h3 { margin: 0; font-size: 16px; font-weight: 620; }
p { font-size: 13px; line-height: 1.7; color: var(--text-secondary); overflow-wrap: anywhere; margin: 8px 0 12px; }
aside p { border-top: 1px solid var(--border-divider); padding-top: 12px; margin: 14px 0 0; }
.tasks { display: grid; gap: 4px; margin-top: 14px; }
.tasks button { padding: 10px 12px; font-size: 14px; }
.el-icon { font-size: 16px; }
@container (max-width: 690px) {
  .guide { grid-template-columns: minmax(0, 1fr); gap: 14px; }
  .tasks { grid-template-columns: repeat(3, minmax(0, 1fr)); margin: 0; }
  .tasks button { justify-content: center; padding-inline: 0; font-size: 13px; }
  aside { padding: 10px; }
  aside h3, .el-icon { display: none; }
  .languages button { flex: auto; justify-content: center; padding-inline: 8px; }
}
@container (max-width: 400px) {
  .languages { display: grid; width: 100%; grid-template-columns: repeat(3, minmax(0, 1fr)); }
}
</style>
