<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { getSemanticCards, type ProjectSemantics, type SemanticCard } from '@/api/projectSemantics'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { termLabel } from '@/components/semantics/semanticReferences'

const props = defineProps<{ overview: ProjectSemantics; conclusion: string; disabled: boolean }>()
const links = defineModel<{ termKey: string; names: string[]; approved: boolean }>({ required: true })
const term = computed(() => props.overview.glossary.find(row => row.key === links.value.termKey))
const expanded = ref(false)
const keyword = ref('')
const page = ref(1)
const total = ref(0)
const pageSize = 12
const loading = ref(false)
const error = ref('')
const retry = ref(0)
const cards = ref<SemanticCard[]>([])
watch(keyword, () => { page.value = 1 }, { flush: 'sync' })
watch([() => props.conclusion, () => links.value.termKey, () => links.value.names, () => props.overview.revision],
  () => { links.value.approved = false }, { deep: true, flush: 'sync' })
watch([expanded, keyword, page, retry, () => props.overview], (_, __, cleanup) => {
  cards.value = []
  total.value = 0
  error.value = ''
  if (!expanded.value || !props.overview.cardCount) return
  loading.value = true
  let active = true
  const timer = setTimeout(async () => {
    try {
      const { projectCode, projectId, revision } = props.overview
      const { data } = await getSemanticCards(projectCode, {
        projection: 'directory', page: page.value, pageSize, keyword: keyword.value.trim() || undefined,
      })
      if (!active) return
      if (data.projectId !== projectId || data.projectCode !== projectCode || data.revision !== revision ||
          !Array.isArray(data.cards) || data.page !== page.value || data.pageSize !== pageSize ||
          data.cards.some(card => !card.qualifiedName || typeof card.humanLocked !== 'boolean')) {
        error.value = '项目语义已变化，请刷新核对后再选择。'
        return
      }
      cards.value = data.cards
      total.value = data.total
    } catch { if (active) error.value = '无法读取可选能力，请重试。' }
    finally { if (active) loading.value = false }
  }, keyword.value ? 250 : 0)
  cleanup(() => { active = false; clearTimeout(timer) })
})
</script>

<template>
  <section>
    <LiquidGlassButton link type="primary" :disabled="disabled" :aria-expanded="expanded" @click="expanded = !expanded">
      {{ expanded ? '收起联动设置' : '联动词典与能力（可选）' }}
    </LiquidGlassButton>
    <div v-if="expanded" class="options">
      <label>用裁决结论替换词条定义
        <LiquidGlassSelect v-model="links.termKey" filterable clearable value-on-clear="" :disabled="disabled"
          aria-label="联动词条" placeholder="不修改项目词典">
          <el-option v-for="item in overview.glossary" :key="item.key" :value="item.key" :disabled="item.humanLocked"
            :label="termLabel(item) + (item.humanLocked ? ' · 已锁定' : '')" />
        </LiquidGlassSelect>
      </label>
      <label>追加到能力注意事项（已选 {{ links.names.length }} / 150）
        <LiquidGlassInput v-model="keyword" clearable :disabled="disabled" maxlength="120"
          placeholder="搜索能力标识或语义内容" aria-label="搜索联动能力" />
      </label>
      <p v-if="error" role="alert">{{ error }} <LiquidGlassButton link @click="retry++">重试</LiquidGlassButton></p>
      <p v-else-if="loading">正在读取可选能力…</p>
      <p v-else-if="!cards.length">没有匹配的能力语义。</p>
      <el-checkbox-group v-else v-model="links.names" :disabled="disabled" :max="150" aria-label="联动能力">
        <el-checkbox v-for="card in cards" :key="card.qualifiedName" :value="card.qualifiedName" :disabled="card.humanLocked">
          {{ card.summary || card.domainName }} · {{ card.qualifiedName }} {{ card.humanLocked ? '（已锁定）' : '' }}
        </el-checkbox>
      </el-checkbox-group>
      <div v-if="total > pageSize">
        <LiquidGlassButton link :disabled="page === 1 || disabled" @click="page--">上一页</LiquidGlassButton>
        {{ page }} / {{ Math.ceil(total / pageSize) }}
        <LiquidGlassButton link :disabled="page * pageSize >= total || disabled" @click="page++">下一页</LiquidGlassButton>
      </div>
      <small>已锁定的词条和能力需先到相应详情解锁。</small>
    </div>
    <div v-if="term || links.names.length" class="preview">
      <strong>变更预览</strong>
      <p v-if="term">词条「{{ term.term }}」原定义　{{ term.definition || '未填写' }}</p>
      <p v-if="links.names.length">追加注意事项　{{ links.names.join('、') }}</p>
      <p>写入内容　{{ conclusion }}</p>
      <el-checkbox v-model="links.approved" :disabled="disabled">已核对变更，确认同步更新并锁定所选项</el-checkbox>
    </div>
    <small v-else>仅记录本次裁决，词条和能力保持原样。</small>
  </section>
</template>

<style scoped>
section, label, .preview, .options, .el-checkbox-group { display: grid; gap: 8px; min-width: 0; }
section { margin-top: 10px; }
section > button { justify-self: start; }
.options, .preview { background: var(--surface-glass-inset); border-radius: var(--glass-control-radius); padding: 12px; }
small, p, label { margin: 0; font-size: 13px; line-height: 1.6; color: var(--text-secondary); }
.el-checkbox { height: auto; margin: 0; white-space: normal; }
.el-checkbox :deep(.el-checkbox__label) { overflow-wrap: anywhere; min-width: 0; line-height: 1.6; }
</style>
