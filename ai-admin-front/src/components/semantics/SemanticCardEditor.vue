<script setup lang="ts">
import { computed } from 'vue'
import type { BusinessDomain, GlossaryEntry, RegisteredPage } from '@/api/projectSemantics'
import { pageLabel, pageReferences, termLabel } from './semanticReferences'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import SemanticCodeEditor from './SemanticCodeEditor.vue'
import SemanticEvidence from './SemanticEvidence.vue'
import { fieldSummary } from './metricSemantics'
import type { cardDraft } from './semanticCardDraft'

const props = defineProps<{ domains: BusinessDomain[]; glossary: GlossaryEntry[]; registeredPages: RegisteredPage[] }>()
const resolve = computed(() => pageReferences(props.registeredPages))
const terms = computed(() => new Map(props.glossary.map(item => [item.key, item])))
const draft = defineModel<ReturnType<typeof cardDraft>>({ required: true })
</script>

<template>
  <div class="semantic-editor">
    <label>所属板块
      <LiquidGlassSelect v-model="draft.domainKey" filterable clearable value-on-clear="" aria-label="所属板块"
        :placeholder="domains.length ? '选择业务板块' : '请先在项目详情登记业务板块'">
        <el-option v-for="domain in domains" :key="domain.key" :value="domain.key"
          :label="domain.name + (domain.status === 'CONNECTED' ? '' : ' · 未接入数据源')" />
      </LiquidGlassSelect>
    </label>
    <label>业务摘要
      <LiquidGlassInput v-model="draft.summary" aria-label="业务摘要" type="textarea" maxlength="1000" :rows="3" />
    </label>
    <label>引用项目词条
      <LiquidGlassSelect v-model="draft.termKeys" multiple filterable clearable :multiple-limit="200"
        aria-label="引用项目词条" placeholder="按名称、别名或标识搜索，词典变更自动生效">
        <el-option v-for="term in glossary" :key="term.key" :value="term.key" :label="termLabel(term)" />
      </LiquidGlassSelect>
    </label>
    <label>接口特有指标与俗称（每行一项）
      <LiquidGlassInput v-model="draft.metrics" aria-label="覆盖指标与俗称" placeholder="已引用的项目词条无需重复填写" type="textarea" />
    </label>
    <section>
      <header><strong>参数码值提示</strong>
        <LiquidGlassButton link type="primary" :disabled="draft.args.length >= 100"
          @click="draft.args.push({ name: '', codes: [] })">添加参数</LiquidGlassButton>
      </header>
      <article v-for="(arg, index) in draft.args" :key="index">
        <div class="fields">
          <label>参数名<LiquidGlassInput v-model="arg.name" maxlength="160" aria-label="参数名" /></label>
          <label>固定值<LiquidGlassInput v-model="arg.fixedValue" maxlength="256" aria-label="固定值" /></label>
          <label>是否必填
            <LiquidGlassSelect v-model="arg.required" clearable placeholder="未说明" aria-label="是否必填">
              <el-option label="必填" :value="true" /><el-option label="选填" :value="false" />
            </LiquidGlassSelect>
          </label>
        </div>
        <label>参数含义<LiquidGlassInput v-model="arg.description" maxlength="600" /></label>
        <label>关联词条
          <LiquidGlassSelect v-model="arg.termKey" filterable clearable aria-label="参数关联词条" placeholder="可选，沿用词典中的编码映射">
            <el-option v-for="term in glossary" :key="term.key" :value="term.key" :label="termLabel(term)" />
          </LiquidGlassSelect>
        </label>
        <small v-if="arg.termKey">下方如填写接口专用编码，将覆盖该参数的词典编码。</small>
        <SemanticCodeEditor v-model="arg.codes" />
        <LiquidGlassButton link @click="draft.args.splice(index, 1)">移除参数</LiquidGlassButton>
      </article>
    </section>
    <section>
      <header><strong>返回字段口径</strong>
        <LiquidGlassButton link type="primary" :disabled="draft.fields.length >= 200"
          @click="draft.fields.push({ path: '' })">添加字段</LiquidGlassButton>
      </header>
      <article v-for="(field, index) in draft.fields" :key="index">
        <small v-if="field.termKey">{{ fieldSummary(field, terms) }}</small>
        <SemanticEvidence :items="field.evidence" />
        <div class="fields">
          <label>字段路径<LiquidGlassInput v-model="field.path" maxlength="300" aria-label="字段路径" /></label>
          <label>业务名称<LiquidGlassInput v-model="field.label" maxlength="160" /></label>
          <label>单位<LiquidGlassInput v-model="field.unit" maxlength="160" placeholder="如百分点" /></label>
        </div>
        <label>计算口径<LiquidGlassInput v-model="field.note" maxlength="800" type="textarea" /></label>
        <LiquidGlassButton link @click="draft.fields.splice(index, 1)">移除字段</LiquidGlassButton>
      </article>
    </section>
    <section>
      <header><strong>注意事项与边界</strong>
        <LiquidGlassButton link type="primary" :disabled="draft.caveats.length >= 40"
          @click="draft.caveats.push('')">添加注意事项</LiquidGlassButton>
      </header>
      <article v-for="(_, index) in draft.caveats" :key="index">
        <LiquidGlassInput v-model="draft.caveats[index]" type="textarea" maxlength="1200" :aria-label="`注意事项 ${index + 1}`" />
        <LiquidGlassButton link @click="draft.caveats.splice(index, 1)">移除注意事项</LiquidGlassButton>
      </article>
    </section>
    <section>
      <header><strong>关联前端页面位置</strong>
        <LiquidGlassButton link type="primary" :disabled="draft.pages.length >= 40"
          @click="draft.pages.push({ breadcrumb: '' })">添加页面</LiquidGlassButton>
      </header>
      <article v-for="(page, index) in draft.pages" :key="index">
        <label>登记页面
          <LiquidGlassSelect v-model="page.pageKey" filterable clearable aria-label="登记页面" placeholder="选择项目页面，自动沿用当前名称和路由"
            @change="page.routePath = undefined">
            <el-option v-for="item in registeredPages" :key="item.pageKey" :value="item.pageKey" :label="pageLabel(item)" />
          </LiquidGlassSelect>
        </label>
        <small v-if="resolve(page).warning">{{ resolve(page).warning }}</small>
        <label v-if="!page.pageKey">未登记页面路由<LiquidGlassInput v-model="page.routePath" maxlength="300" aria-label="页面路由" /></label>
        <label>导航路径<LiquidGlassInput v-model="page.breadcrumb" maxlength="500" placeholder="如 经营 → 销售统计" /></label>
        <label>卡片标题<LiquidGlassInput v-model="page.cardTitle" maxlength="300" /></label>
        <label>操作指引<LiquidGlassInput v-model="page.operationGuide" maxlength="1000" type="textarea" /></label>
        <LiquidGlassButton link @click="draft.pages.splice(index, 1)">移除页面</LiquidGlassButton>
      </article>
    </section>
    <section>
      <header><strong>源码证据</strong>
        <LiquidGlassButton link type="primary" :disabled="draft.evidence.length >= 40"
          @click="draft.evidence.push({ path: '', lines: '' })">添加证据</LiquidGlassButton>
      </header>
      <article v-for="(source, index) in draft.evidence" :key="index">
        <label v-if="'text' in source">证据说明<LiquidGlassInput v-model="source.text" maxlength="600" /></label>
        <template v-else>
          <label>源码路径<LiquidGlassInput v-model="source.path" maxlength="512" aria-label="源码路径" placeholder="仓库相对路径" /></label>
          <div class="fields">
            <label>仓库<LiquidGlassInput v-model="source.repo" maxlength="300" /></label>
            <label>方法或符号<LiquidGlassInput v-model="source.symbol" maxlength="300" /></label>
            <label>行号<LiquidGlassInput v-model="source.lines" maxlength="120" /></label>
          </div>
        </template>
        <LiquidGlassButton link @click="draft.evidence.splice(index, 1)">移除证据</LiquidGlassButton>
      </article>
    </section>
  </div>
</template>

<style scoped>
.semantic-editor, section, article, label { display: grid; gap: 12px; min-width: 0; }
.semantic-editor { font-size: 14px; gap: 18px; }
section { border-top: 1px solid var(--border-divider); padding-top: 12px; }
header { display: flex; align-items: center; flex-wrap: wrap; justify-content: space-between; gap: 6px; }
article { padding: 14px; background: var(--surface-glass-inset); border-radius: var(--glass-control-radius); }
article > :last-child { justify-self: end; }
label { gap: 6px; color: var(--text-secondary); font-size: 13px; }
.fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 150px), 1fr)); gap: 12px; }
</style>
