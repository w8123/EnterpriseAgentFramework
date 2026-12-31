<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import { platformSessionId } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { getSemanticCards, saveSemanticCard, type SemanticCard, type BusinessDomain,
  type GlossaryEntry, type RegisteredPage, type ArgumentHint, type BusinessObject } from '@/api/projectSemantics'
import { pageReferences, pageLabel, termLabel } from './semanticReferences'
import { describeEvidence, semanticError } from './semanticEditing'
import { fieldSummary, metricSummary } from './metricSemantics'
import SemanticEvidence from './SemanticEvidence.vue'
import { buildSemanticCard, cardDraft } from './semanticCardDraft'
import SemanticCardEditor from './SemanticCardEditor.vue'
import SemanticBindings from './SemanticBindings.vue'

const props = defineProps<{
  projectCode: string
  qualifiedName: string
  assetKind: SemanticCard['assetKind']
  canWrite: boolean
}>()
const emit = defineEmits<{ navigate: [target: RouteLocationRaw]; 'dirty-change': [value: boolean]; saved: [] }>()
const card = ref<SemanticCard>()
const domains = ref<BusinessDomain[]>([])
const glossary = ref<GlossaryEntry[]>([])
const objects = shallowRef(new Map<string, BusinessObject>())
const suspended = ref(false)
const cardParameters = computed(() => new Set(card.value?.accepts?.map(input => input.parameter)))
const registeredPages = ref<RegisteredPage[]>([])
const terms = computed(() => new Map(glossary.value.map(item => [item.key, item])))
const referencedKeys = computed(() => [...new Set([
  ...card.value?.termKeys ?? [],
  ...card.value?.fieldSemantics?.flatMap(field => field.termKey ? [field.termKey] : []) ?? [],
])])
const locations = computed(() => {
  const resolve = pageReferences(registeredPages.value)
  return card.value?.pageLocations?.map(location => ({ location, ...resolve(location) })) ?? []
})
function termDescription(key: string) {
  const term = terms.value.get(key)
  return term ? [termLabel(term), term.definition, metricSummary(term, objects.value, terms.value)].filter(Boolean).join('　') : '未找到词条 ' + key
}
function codes(hint: ArgumentHint) {
  const inherited = hint.termKey && terms.value.get(hint.termKey)?.codeMapping
  return hint.codeMap ?? (typeof inherited === 'object' ? inherited : undefined)
}
const draft = ref(cardDraft())
const domainName = computed(() => domains.value.find(domain => domain.key === card.value?.domainKey)?.name
  || card.value?.domainName || card.value?.domainKey)
const loading = ref(false)
const saving = ref(false)
const editing = ref(false)
const error = ref('')
const loadError = ref('')
let sequence = 0

function edit(enabled: boolean) {
  draft.value = cardDraft(card.value)
  editing.value = enabled
  error.value = ''
  emit('dirty-change', enabled)
}

async function load() {
  const request = ++sequence
  card.value = undefined
  domains.value = []
  glossary.value = []
  objects.value = new Map()
  suspended.value = false
  registeredPages.value = []
  loadError.value = ''
  saving.value = false
  edit(false)
  if (!props.projectCode || !props.qualifiedName) {
    loading.value = false
    loadError.value = '缺少所属项目或能力标识，无法读取业务语义。'
    return
  }
  loading.value = true
  try {
    const { data } = await getSemanticCards(props.projectCode, { qualifiedName: props.qualifiedName, pageSize: 1 })
    if (request !== sequence) return
    const match = data.cards[0]
    if (data.projectCode !== props.projectCode || (match &&
      (match.qualifiedName !== props.qualifiedName || match.assetKind !== props.assetKind))) throw new Error('Owner mismatch')
    domains.value = data.domains
    glossary.value = data.glossary ?? []
    objects.value = new Map((data.objects ?? []).map(object => [object.key, object]))
    suspended.value = !!data.disputes?.some(item => item.status === 'OPEN' && item.qualifiedNames?.includes(props.qualifiedName))
    registeredPages.value = data.registeredPages ?? []
    card.value = match
  } catch (cause) {
    if (request === sequence) loadError.value = semanticError(cause, '业务语义读取失败，请重试。')
  } finally {
    if (request === sequence) loading.value = false
  }
}

async function save(lock: boolean) {
  if (saving.value || loading.value || !props.canWrite || loadError.value) return
  const request = sequence
  const owner = { qualifiedName: props.qualifiedName, assetKind: props.assetKind }
  let payload: SemanticCard
  try {
    payload = lock ? buildSemanticCard(draft.value, owner, domains.value, card.value, registeredPages.value)
      : { ...owner, humanLocked: false }
  } catch (cause) {
    error.value = (cause as Error).message
    return
  }
  saving.value = true
  error.value = ''
  try {
    await saveSemanticCard(props.projectCode, payload)
    if (request !== sequence) return
    emit('saved')
    await load()
  } catch (cause) {
    if (request === sequence) error.value = semanticError(cause, '保存结果未确认。请保留输入，核对项目权限和网络后重试。')
  } finally {
    if (request === sequence) saving.value = false
  }
}

function pages(pageKey?: string, routePath?: string) {
  emit('navigate', { name: 'ProjectBusinessResources', params: { projectCode: props.projectCode },
    query: { tab: 'pages', ...(pageKey ? { pageKey } : routePath ? { keyword: routePath } : {}) } })
}
watch([() => props.projectCode, () => props.qualifiedName, () => props.assetKind, platformSessionId], load,
  { immediate: true })
onBeforeUnmount(() => { sequence++ })
</script>

<template>
  <section class="semantic-panel" aria-label="业务语义">
    <p v-if="loading" role="status">正在读取业务语义…</p>
    <LiquidGlassNotice v-else-if="loadError" type="error" :title="loadError">
      <template #actions><LiquidGlassButton @click="load">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <template v-else>
      <header>
        <strong v-if="editing">编辑业务语义 · 未保存</strong>
        <el-tag v-else-if="card?.humanLocked" type="success" effect="plain">人工已锁定（AI 重扫不覆盖）</el-tag>
        <el-tag v-else-if="card" type="info" effect="plain">AI 可更新</el-tag>
        <strong v-else>尚未登记业务语义</strong>
        <div v-if="!editing && canWrite" class="actions">
          <LiquidGlassButton v-if="card?.humanLocked" :loading="saving" @click="save(false)">解锁</LiquidGlassButton>
          <LiquidGlassButton type="primary" :disabled="saving" @click="edit(true)">{{ card ? '编辑语义' : '添加语义' }}</LiquidGlassButton>
        </div>
      </header>
      <p v-if="!canWrite" role="status">当前项目为只读，无法保存或解锁。</p>
      <template v-if="editing">
        <fieldset :disabled="saving || !canWrite">
          <SemanticCardEditor v-model="draft" :domains="domains" :glossary="glossary" :registered-pages="registeredPages" />
        </fieldset>
        <p>保存后 AI 重扫不会覆盖这张卡片。请勿填写凭据、密钥或业务明细。</p>
        <p v-if="card?.usages?.length || card?.accepts?.length || card?.provides?.length">保存会保留已提取的业务用法和对象关联。</p>
        <div class="actions">
          <LiquidGlassButton type="primary" :disabled="!canWrite || saving" :loading="saving" @click="save(true)">保存并锁定</LiquidGlassButton>
          <LiquidGlassButton :disabled="saving" @click="edit(false)">取消</LiquidGlassButton>
        </div>
      </template>
      <template v-else>
        <template v-if="card">
          <dl>
            <dt>所属板块</dt><dd>{{ domainName || '未指定板块' }}</dd>
            <dt>业务摘要</dt><dd>{{ card.summary || '暂无摘要' }}</dd>
            <template v-if="referencedKeys.length">
              <dt>项目词条</dt><dd><div v-for="key in referencedKeys" :key="key">{{ termDescription(key) }}</div></dd>
            </template>
            <template v-if="card.coveredMetrics?.length || !referencedKeys.length">
              <dt>覆盖指标与俗称</dt><dd>{{ card.coveredMetrics?.join('、') || '未登记' }}</dd>
            </template>
          </dl>
          <LiquidGlassNotice v-if="suspended" type="warning" title="此能力存在未裁决分歧，已暂停自动绑定。以下仅展示已登记的关联。" />
          <section v-if="card.accepts?.length || card.provides?.length">
            <h4>业务对象关联</h4>
            <SemanticBindings :source="card" :objects="objects" />
          </section>
          <section v-if="card.usages?.length">
            <h4>业务用法</h4>
            <article v-for="usage in card.usages" :key="usage.key" class="usage">
              <strong>{{ usage.title }}</strong> <code>{{ usage.key }}</code>
              <p v-if="usage.aliases?.length">又称 {{ usage.aliases.join('、') }}</p>
              <p v-if="usage.description">{{ usage.description }}</p>
              <div v-if="usage.fixedArgs && Object.keys(usage.fixedArgs).length">
                固定条件 <code v-for="(value, key) in usage.fixedArgs" :key="key" class="code">{{ key }}={{ JSON.stringify(value) }}</code>
              </div>
              <div v-if="usage.requiredArgs?.length">待补参数 <code>{{ usage.requiredArgs.join('、') }}</code></div>
              <SemanticBindings :source="usage" :objects="objects" :card-parameters="cardParameters" />
            </article>
          </section>
          <section v-if="card.argHints?.length">
            <h4>参数码值提示</h4>
            <article v-for="(arg, index) in card.argHints" :key="index">
              <code>{{ arg.name }}</code>
              <span v-if="arg.required != null"> · {{ arg.required ? '必填' : '选填' }}</span>
              <span v-if="arg.fixedValue != null"> · 固定值 {{ arg.fixedValue }}</span>
              <p v-if="arg.description">{{ arg.description }}</p>
              <p v-if="arg.termKey">{{ termDescription(arg.termKey) }}{{ arg.codeMap ? ' · 使用接口专用编码' : '' }}</p>
              <span v-for="(label, key) in codes(arg)" :key="key" class="code">{{ label }} = {{ key }}</span>
            </article>
          </section>
          <section v-if="card.fieldSemantics?.length">
            <h4>返回字段口径</h4>
            <article v-for="(field, index) in card.fieldSemantics" :key="index">
              <strong>{{ field.label }}</strong> <code>{{ field.path }}</code> {{ field.unit }}
              <p v-if="field.termKey">{{ fieldSummary(field, terms) }}</p>
              <div v-if="field.object || field.granularity" class="field-tags">
                <el-tag v-if="field.object" size="small" effect="plain">{{ objects.get(field.object)?.name || '未登记业务对象 ' + field.object }}</el-tag>
                <el-tag v-if="field.granularity" size="small" type="info" effect="plain">{{ field.granularity }}</el-tag>
              </div>
              <p v-if="field.note">{{ field.note }}</p>
              <SemanticEvidence :items="field.evidence" />
            </article>
          </section>
          <section v-if="card.caveats?.length">
            <h4>注意事项与边界</h4>
            <ul><li v-for="(text, index) in card.caveats" :key="index">{{ text }}</li></ul>
          </section>
        </template>
        <header>
          <h4>关联前端页面位置</h4>
          <LiquidGlassButton link type="primary" @click="pages()">页面管理</LiquidGlassButton>
        </header>
        <article v-for="({ location, page, warning }, index) in locations" :key="index">
          <strong>{{ page ? pageLabel(page) : [location.pageKey, location.routePath].filter(Boolean).join(' · ') }}</strong>
          <p>{{ Array.isArray(location.breadcrumb) ? location.breadcrumb.join(' → ') : location.breadcrumb }} {{ location.cardTitle }}</p>
          <p v-if="warning" class="warning">{{ warning }}</p>
          <p v-if="location.operationGuide">{{ location.operationGuide }}</p>
          <LiquidGlassButton v-if="location.pageKey || location.routePath" link type="primary"
            @click="pages(page?.pageKey || location.pageKey, location.routePath)">在页面管理中查看</LiquidGlassButton>
        </article>
        <p v-if="!card?.pageLocations?.length">暂未关联页面。</p>
        <section v-if="card?.evidence?.length">
          <h4>源码证据</h4>
          <p v-for="(item, index) in card.evidence" :key="index">{{ describeEvidence(item) }}</p>
        </section>
      </template>
      <LiquidGlassNotice v-if="error" type="error" :title="error" />
    </template>
  </section>
</template>

<style scoped>
.semantic-panel { display: grid; min-width: 0; gap: 14px; font-size: 14px; line-height: 1.65; overflow-wrap: anywhere; }
header, .actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
header { justify-content: space-between; }
fieldset { min-width: 0; border: 0; padding: 0; margin: 0; }
dl { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 10px 18px; }
dl, dd, h4, ul, p { margin: 0; }
ul { padding-inline-start: 20px; }
dt, p { color: var(--text-secondary); }
article { padding-block: 6px; }
.usage + .usage { border-top: 1px solid var(--border-divider); margin-top: 6px; padding-top: 12px; }
.field-tags { display: flex; flex-wrap: wrap; gap: 6px; margin-block: 4px; }
.field-tags .el-tag { white-space: normal; height: auto; line-height: 1.6; }
section > section, section > header:not(:first-child) { border-top: 1px solid var(--border-divider); padding-top: 12px; }
.code { display: inline-block; margin-right: 14px; color: var(--brand-on-surface); }
.warning { color: var(--el-color-warning-dark-2); }
@media (max-width: 560px) { dl { grid-template-columns: 1fr; gap: 6px; } }
</style>
