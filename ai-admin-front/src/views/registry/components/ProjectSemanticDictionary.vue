<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { saveProjectGlossary, type BusinessDomain, type GlossaryEntry, type ProjectSemantics } from '@/api/projectSemantics'
import SemanticCodeEditor from '@/components/semantics/SemanticCodeEditor.vue'
import SemanticEvidence from '@/components/semantics/SemanticEvidence.vue'
import { metricSummaries } from '@/components/semantics/metricSemantics'
import { pageLabel } from '@/components/semantics/semanticReferences'
import { codeMapping, codeRows, lines, semanticError } from '@/components/semantics/semanticEditing'

const props = defineProps<{
  overview: ProjectSemantics; canWrite: boolean; refreshing: boolean
  initialRulesOnly?: boolean; initialTermKey?: string
}>()
const emit = defineEmits<{ editing: [value: boolean]; saving: [value: boolean]; refresh: [] }>()
const categories = { DIMENSION: '维度', METRIC: '指标', STATUS: '状态', RULE: '规则' }
const definitionLabels = { DIMENSION: '业务定义', METRIC: '统计口径', STATUS: '业务定义', RULE: '规则说明' }
const rulesOnly = ref(props.initialRulesOnly)
const availableCategories = computed(() => rulesOnly.value ? { METRIC: categories.METRIC, RULE: categories.RULE } : categories)
const focusedKey = ref(props.initialTermKey)
const registered = computed(() => new Map(props.overview.registeredPages?.map(page => [page.pageKey, pageLabel(page)])))
const metrics = computed(() => metricSummaries(props.overview))
const search = ref('')
const limit = ref(30)
const error = ref('')
const saving = ref(false)
const busy = computed(() => saving.value || props.refreshing)
const draft = ref<ReturnType<typeof makeDraft>>()
const matches = (value: string) => value.toLowerCase().includes(search.value.trim().toLowerCase())
const domains = computed(() => props.overview.domains.filter(row => matches([row.name, row.key, row.summary].join(' '))))
const terms = computed(() => props.overview.glossary.filter(row => {
  if (rulesOnly.value && row.category !== 'METRIC' && row.category !== 'RULE') return false
  if (focusedKey.value) return row.key === focusedKey.value
  return matches([row.term, row.key, row.definition, ...row.aliases ?? [], formatMapping(row), metrics.value.get(row.key)].join(' '))
}))
let active = true
onBeforeUnmount(() => { active = false })
watch([search, rulesOnly, focusedKey], () => { limit.value = 30 })
watch(draft, value => { emit('editing', !!value); error.value = '' })

function formatMapping(row: GlossaryEntry) {
  if (typeof row.codeMapping === 'string') return row.codeMapping
  return Object.entries(row.codeMapping ?? {}).map(([code, label]) => `${label} = ${code}`).join(' · ')
}

function makeDraft(kind: 'domain' | 'term', row?: BusinessDomain | GlossaryEntry, category: GlossaryEntry['category'] = 'DIMENSION') {
  const domain = row && 'name' in row ? row : undefined
  const term = row && 'term' in row ? row : undefined
  const mapping = term?.codeMapping
  return {
    kind, originalTerm: term, existing: !!row, revision: props.overview.revision, key: row?.key ?? '',
    name: domain?.name ?? term?.term ?? '', status: domain?.status ?? 'UNCONNECTED',
    category: term?.category ?? category, description: domain?.summary ?? term?.definition ?? '',
    entries: (domain?.pageRoutes ?? term?.aliases ?? []).join('\n'),
    pageKeys: [...domain?.pageKeys ?? []],
    codes: codeRows(typeof mapping === 'object' ? mapping : undefined),
    textMapping: typeof mapping === 'string' ? mapping : undefined,
  }
}

async function submit(patch: { domains?: BusinessDomain[]; glossary?: GlossaryEntry[] }) {
  if (!props.canWrite || busy.value) return
  error.value = ''
  saving.value = true
  emit('saving', true)
  try {
    await saveProjectGlossary(props.overview.projectCode, patch)
    if (active) {
      draft.value = undefined
      emit('refresh')
    }
  } catch (cause) {
    error.value = semanticError(cause, '保存结果未确认，请刷新核对后再操作。')
  } finally {
    saving.value = false
    emit('saving', false)
  }
}
function save() {
  const item = draft.value
  if (!item) return
  const key = item.key.trim()
  const name = item.name.trim()
  const isDomain = item.kind === 'domain'
  if (item.revision !== props.overview.revision) {
    error.value = '项目语义已更新，请核对新版本后重新编辑。'
    return
  }
  if (!/^[\p{L}\p{N}_:.@-]{1,96}$/u.test(key) || key === '.' || key === '..' || !name) {
    error.value = '请填写名称和标识。标识可使用文字、数字、下划线、点、冒号、@ 和短横线。'
    return
  }
  if (!item.existing && (isDomain ? props.overview.domains : props.overview.glossary).some(row => row.key === key)) {
    error.value = '标识已存在，请编辑原有记录或更换标识。'
    return
  }
  const description = item.description.trim() || undefined
  if (isDomain) {
    void submit({ domains: [{ key, name, status: item.status, summary: description, pageRoutes: lines(item.entries),
      pageKeys: item.pageKeys.length ? item.pageKeys : undefined }] })
    return
  }
  try {
    void submit({ glossary: [{ ...item.originalTerm, key, term: name, category: item.category, definition: description,
      aliases: lines(item.entries), codeMapping: item.textMapping?.trim() || codeMapping(item.codes), humanLocked: true }] })
  } catch (cause) {
    error.value = (cause as Error).message
  }
}
</script>

<template>
  <section class="dictionary">
    <LiquidGlassNotice v-if="error" type="error" :title="error">
      <template #actions><LiquidGlassButton :disabled="busy" @click="emit('refresh')">刷新核对</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <div v-if="draft" class="editor">
      <h3>{{ draft.existing ? '编辑' : '新增' }}{{ draft.kind === 'domain' ? '术语领域' : '词条' }}</h3>
      <div class="pair">
        <label>名称<LiquidGlassInput v-model="draft.name" aria-label="名称" maxlength="120" /></label>
        <label>唯一标识<LiquidGlassInput v-model="draft.key" aria-label="唯一标识" :disabled="draft.existing" maxlength="96" /></label>
      </div>
      <label v-if="draft.kind === 'domain'">数据源
        <LiquidGlassSelect v-model="draft.status" aria-label="数据源接入状态">
          <el-option label="已接入" value="CONNECTED" /><el-option label="未接入" value="UNCONNECTED" />
        </LiquidGlassSelect>
      </label>
      <label v-else>词条类型
        <LiquidGlassSelect v-model="draft.category" aria-label="词条类型"
          :disabled="!!draft.originalTerm && !!metrics.get(draft.key)">
          <el-option v-for="(name, id) in availableCategories" :key="id" :label="name" :value="id" />
        </LiquidGlassSelect>
      </label>
      <label>{{ draft.kind === 'domain' ? '领域说明' : definitionLabels[draft.category] }}
        <LiquidGlassInput v-model="draft.description" type="textarea" :maxlength="draft.kind === 'domain' ? 600 : 1200" />
      </label>
      <label v-if="draft.kind === 'domain'">关联登记页面
        <LiquidGlassSelect v-model="draft.pageKeys" aria-label="关联登记页面" multiple filterable clearable
          :multiple-limit="64" placeholder="选择页面，沿用最新名称和路由">
          <el-option v-for="page in overview.registeredPages" :key="page.pageKey" :value="page.pageKey" :label="pageLabel(page)" />
        </LiquidGlassSelect>
      </label>
      <label>{{ draft.kind === 'domain' ? '其他未登记页面路由' : '俗称与别名' }}（每行一项）
        <LiquidGlassInput v-model="draft.entries" type="textarea" :placeholder="draft.kind === 'domain' ? '/orders/list' : '常用叫法'" />
      </label>
      <template v-if="draft.kind === 'term'">
        <template v-if="draft.originalTerm">
          <small v-if="metrics.get(draft.key)">{{ metrics.get(draft.key) }}</small>
          <SemanticEvidence :items="draft.originalTerm.evidence" />
        </template>
        <label v-if="draft.textMapping !== undefined">编码含义
          <LiquidGlassInput v-model="draft.textMapping" maxlength="512" />
        </label>
        <SemanticCodeEditor v-else v-model="draft.codes" />
        <small>保存后人工锁定，AI 重扫会保留这个词条。</small>
      </template>
      <div class="actions">
        <LiquidGlassButton type="primary" :disabled="!canWrite || busy" :loading="saving" @click="save">
          {{ draft.kind === 'domain' ? '保存领域' : '保存并锁定词条' }}
        </LiquidGlassButton>
        <LiquidGlassButton :disabled="saving" @click="draft = undefined">取消</LiquidGlassButton>
      </div>
    </div>
    <template v-else>
      <div v-if="focusedKey" class="actions">
        <LiquidGlassButton link type="primary" @click="focusedKey = undefined">
          {{ rulesOnly ? '查看全部指标与规则' : '查看完整词典' }}
        </LiquidGlassButton>
      </div>
      <div v-else class="filters">
        <LiquidGlassInput v-model="search" clearable :placeholder="rulesOnly ? '搜索指标、规则、别名或编码' : '搜索领域、术语、别名或编码'" aria-label="搜索领域和词典" />
        <LiquidGlassSelect v-model="rulesOnly" aria-label="词典范围">
          <el-option label="全部词典" :value="false" />
          <el-option label="指标与规则" :value="true" />
        </LiquidGlassSelect>
      </div>
      <template v-if="!rulesOnly && !focusedKey">
        <header>
          <h3>术语领域 · {{ domains.length }}</h3>
          <LiquidGlassButton v-if="canWrite" :disabled="busy" @click="draft = makeDraft('domain')">新增领域</LiquidGlassButton>
        </header>
        <p v-if="!domains.length">{{ search ? '未找到匹配领域' : '尚未登记术语领域' }}</p>
        <article v-for="domain in domains" :key="domain.key">
          <div>
            <strong>{{ domain.name }}</strong>
            <el-tag size="small" :type="domain.status === 'CONNECTED' ? 'success' : 'info'">
              {{ domain.status === 'CONNECTED' ? '已接入' : '未接入数据源' }}
            </el-tag>
            <p v-if="domain.summary">{{ domain.summary }}</p>
            <small>{{ [domain.key, ...domain.pageRoutes ?? []].join(' · ') }}</small>
            <p v-for="key in domain.pageKeys" :key="key">{{ registered.get(key) || '未匹配到登记页面 ' + key }}</p>
          </div>
          <LiquidGlassButton v-if="canWrite" link type="primary" :disabled="busy" :aria-label="`编辑领域 ${domain.name}`"
            @click="draft = makeDraft('domain', domain)">编辑</LiquidGlassButton>
        </article>
      </template>
      <header>
        <h3>{{ rulesOnly ? '业务口径与计算规则' : '术语词典' }} · {{ terms.length }}</h3>
        <div v-if="canWrite && !focusedKey" class="actions">
          <template v-if="rulesOnly">
            <LiquidGlassButton :disabled="busy" @click="draft = makeDraft('term', undefined, 'METRIC')">新增指标</LiquidGlassButton>
            <LiquidGlassButton :disabled="busy" @click="draft = makeDraft('term', undefined, 'RULE')">新增规则</LiquidGlassButton>
          </template>
          <LiquidGlassButton v-else :disabled="busy" @click="draft = makeDraft('term')">新增词条</LiquidGlassButton>
        </div>
      </header>
      <p v-if="!terms.length">{{ search || focusedKey ? '未找到匹配词条' : rulesOnly ? '尚未登记指标与规则' : '尚未登记业务词条' }}</p>
      <article v-for="term in terms.slice(0, limit)" :key="term.key">
        <div>
          <strong>{{ term.term }}</strong><small>{{ categories[term.category] }} · {{ term.key }}</small>
          <el-tag v-if="term.humanLocked" size="small" type="success">人工已锁定</el-tag>
          <p v-if="term.aliases?.length">也叫 {{ term.aliases.join('、') }}</p>
          <p v-if="term.definition">{{ term.definition }}</p>
          <p v-if="metrics.get(term.key)">{{ metrics.get(term.key) }}</p>
          <SemanticEvidence :items="term.evidence" />
          <small v-if="term.codeMapping">{{ formatMapping(term) }}</small>
        </div>
        <div v-if="canWrite" class="actions">
          <LiquidGlassButton link type="primary" :disabled="busy" :aria-label="`编辑词条 ${term.term}`"
            @click="draft = makeDraft('term', term)">编辑</LiquidGlassButton>
          <LiquidGlassButton v-if="term.humanLocked" link :disabled="busy" :aria-label="`解锁词条 ${term.term}`"
            title="解锁后 AI 可再次更新这个词条" @click="submit({ glossary: [{ ...term, humanLocked: false }] })">解锁</LiquidGlassButton>
        </div>
      </article>
      <LiquidGlassButton v-if="terms.length > limit" link type="primary" @click="limit += 30">显示更多词条</LiquidGlassButton>
    </template>
  </section>
</template>

<style scoped>
.dictionary, .editor, label { display: grid; gap: 12px; min-width: 0; font-size: 14px; }
label { gap: 6px; }
header, article, .actions { display: flex; gap: 10px; align-items: center; justify-content: space-between; flex-wrap: wrap; }
header { margin-top: 10px; }
article { padding-bottom: 12px; border-bottom: 1px solid var(--border-divider); overflow-wrap: anywhere; }
article > :first-child { flex: 1 1 230px; }
.actions { justify-content: flex-start; }
.filters { display: flex; gap: 10px; flex-wrap: wrap; }
.filters > :first-child { flex: 1 1 240px; min-width: 0; }
.filters > :last-child { flex: 0 1 150px; }
h3 { margin: 0; font-size: 15px; }
strong, small { margin-right: 8px; line-height: 1.8; }
p, small { color: var(--text-secondary); line-height: 1.65; margin-block: 4px; }
.pair { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 200px), 1fr)); gap: 12px; }
</style>
